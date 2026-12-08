package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ModuleGenerationPlan
import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.generate.ModuleXmlFile
import dev.robdoes.kmpresources.core.generate.ReplacingMove
import dev.robdoes.kmpresources.core.generate.SyncAction
import dev.robdoes.kmpresources.core.generate.SyncOptions
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import org.gradle.api.GradleException
import java.io.File

/**
 * Outcome of [ModuleWriter.apply] for one module.
 *
 * @property written files created or rewritten, relative to the module directory.
 * @property unchanged files whose content was already up to date.
 * @property deleted generated files removed because the catalog no longer produces them.
 * @property skipped human-readable reasons for directories that were left untouched.
 * @property removedTempFiles leftover temporary files of an interrupted earlier write that were deleted, relative to the
 *   module directory (see [ModuleWriter.TEMP_PREFIX]).
 */
internal data class ModuleWriteReport(
    val written: List<String> = emptyList(),
    val unchanged: List<String> = emptyList(),
    val deleted: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val removedTempFiles: List<String> = emptyList(),
) {
    val hasChanges: Boolean get() = written.isNotEmpty() || deleted.isNotEmpty()
}

/**
 * Applies a [ModuleGenerationPlan] to a module directory on disk.
 *
 * What happens to each file is decided by core's [ModuleSync] (shared with the IDE); this class only reads the files
 * and carries the decision out with `java.io`:
 * - every file is copied to [backupDir] before it is overwritten or deleted,
 * - files are written to a temporary file first and then renamed (atomic write).
 *
 * @property moduleDir the module's project directory.
 * @property platform the module's resource platform.
 * @property catalogFileName catalog file name mentioned in the generated marker.
 * @property defaultFileName name for newly created files.
 * @property backupDir directory for backups of overwritten or deleted files (a timestamped sub directory is used).
 * @property overwriteModified overwrite generated files that were edited by hand.
 * @property adoptExisting take over a single hand-written string file per directory (only used by the import).
 * @property ignore `.kmpresourcesignore` rules; ignored files are never touched and do not count as string files.
 * @property composeBuildOutput set for a Compose Multiplatform module with `settings.composeResourcesOutput: build`:
 *   generated files go into its build directory instead of `src/` (no backups there, hand edits there are overwritten),
 *   and generated files left in `src/` are deleted after a backup unless they were edited by hand.
 */
internal class ModuleWriter(
    private val moduleDir: File,
    private val platform: ResourcePlatform,
    private val catalogFileName: String,
    private val defaultFileName: String,
    private val backupDir: File,
    private val overwriteModified: Boolean = false,
    private val adoptExisting: Boolean = false,
    private val ignore: IgnoreSupport? = null,
    private val composeBuildOutput: ComposeBuildOutput? = null,
) {

    /** Brings the module's generated files in line with [plan] and reports what was done. */
    fun apply(plan: ModuleGenerationPlan): ModuleWriteReport {
        val written = mutableListOf<String>()
        val unchanged = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val removedTempFiles = removeStaleTempFiles()
        val buildOutput = composeBuildOutput
        if (buildOutput != null) removeSourceLeftovers(buildOutput, deleted, skipped)
        val files = buildOutput?.syncFiles() ?: moduleXmlFiles(moduleDir, platform, ignore)
        // Generated files in the build directory are regenerated on every build, so hand edits there are not kept.
        val options = SyncOptions(defaultFileName, overwriteModified || buildOutput != null, adoptExisting)

        for (action in ModuleSync.decide(plan, files, catalogFileName, options)) {
            val file = buildOutput?.target(action.path) ?: File(moduleDir, action.path)
            when (action) {
                is SyncAction.Write -> {
                    if (action.replacesExisting && buildOutput == null) backup(file)
                    write(file, action.content)
                    written += displayPath(file)
                }
                is SyncAction.Unchanged -> unchanged += displayPath(file)
                is SyncAction.Delete -> {
                    if (buildOutput == null) backup(file)
                    file.delete()
                    deleted += displayPath(file)
                }
                is SyncAction.IgnoredDuplicates -> skipped +=
                    "${action.path}: ${action.names.joinToString()} also exist in ignored file(s) " +
                    "${action.ignoredFiles.joinToString()} (${IgnoreRules.FILE_NAME}); " +
                    "the directory is not generated to avoid duplicate resources"
                is SyncAction.ModifiedByHand -> skipped +=
                    "${action.path} was edited by hand since it was generated. Move the change into the catalog " +
                    "(KMP Resources tool window in the IDE) or rerun with -PkmpResources.overwriteModified=true to discard it."
                is SyncAction.AdoptionRequired -> skipped +=
                    "${action.path} contains hand-written string resources. Run " +
                    "'./gradlew kmpResourcesImport' to move them into the catalog; the file is not touched until then."
                is SyncAction.Conflict -> skipped +=
                    "${action.path} contains several string resource files (${action.fileNames.joinToString()}). " +
                    "Keep string resources in a single file per directory to avoid duplicate resources."
                is SyncAction.Unreadable -> skipped += "${action.path} could not be parsed: ${action.reason}"
                is SyncAction.OrphanModified -> skipped +=
                    "${action.path} is no longer produced by the catalog but was edited by hand; delete it manually."
            }
        }
        return ModuleWriteReport(written, unchanged, deleted, skipped, removedTempFiles)
    }

    /**
     * Deletes temporary files that a write killed between writing and renaming left behind (`.<name>.kmpres.tmp`, see
     * [write]) in the module's `values*` directories of [platform]. Such a file is never a resource: AAPT2 skips files
     * whose name starts with a dot, but Compose Multiplatform copies it into its prepared resources (docs/quality.md,
     * "Platform facts"). Only names this class creates are matched, so other dot files are left alone.
     *
     * @return the deleted files, relative to [moduleDir].
     */
    private fun removeStaleTempFiles(): List<String> =
        (valuesDirs(moduleDir, platform) + composeBuildOutput?.valuesDirs().orEmpty())
            .flatMap { dir -> dir.listFiles { f -> f.isFile && isTempFileName(f.name) }.orEmpty().sortedBy { it.name } }
            .filter { it.delete() }
            .map { displayPath(it) }

    /**
     * Deletes the generated files that [buildOutput] finds in `src/` (left over from source output), after a backup.
     * One edited by hand is kept and reported: its edit is not in the catalog, and Compose no longer reads it.
     */
    private fun removeSourceLeftovers(buildOutput: ComposeBuildOutput, deleted: MutableList<String>, skipped: MutableList<String>) {
        buildOutput.sourceLeftovers().forEach { file ->
            val path = displayPath(file)
            val modified = runCatching { ResourceXml.read(file.readText(), platform).isModifiedSinceGeneration }.getOrDefault(true)
            if (modified && !overwriteModified) {
                skipped += "$path is a generated file in src/, but settings.composeResourcesOutput is 'build', so Compose no longer " +
                    "reads it. It was edited by hand: move the change into the catalog, then delete the file (or rerun with " +
                    "-PkmpResources.overwriteModified=true to delete it)."
            } else {
                backup(file)
                file.delete()
                deleted += path
            }
        }
    }

    /** [file] relative to [moduleDir] (the build directory may be configured outside of it: then absolute). */
    private fun displayPath(file: File): String =
        if (file.absoluteFile.startsWith(moduleDir.absoluteFile)) file.relativeTo(moduleDir).invariantSeparatorsPath else file.absolutePath

    private fun write(file: File, content: String) {
        file.parentFile.mkdirs()
        // Write to a temporary file first so an interrupted build never leaves a half-written resource file.
        // The temporary file lives in the same directory, so the move is a rename on the same file system. It replaces
        // an existing file atomically, also on Windows (where File.renameTo cannot replace one).
        val tmp = File(file.parentFile, ".${file.name}.kmpres.tmp")
        try {
            tmp.writeText(content)
            // Retries while another program (IDE indexer, virus scanner) briefly holds the target open on Windows.
            try {
                ReplacingMove().replace(tmp.toPath(), file.toPath())
            } catch (e: ReplacingMove.TargetLockedException) {
                throw GradleException("${e.message} Close it or wait a moment, then rerun the task.", e)
            }
        } finally {
            tmp.delete()
        }
    }

    private fun backup(file: File) {
        if (!file.isFile) return
        val target = BackupPaths.resolveInside(backupDir, file.relativeTo(moduleDir).invariantSeparatorsPath)
        target.parentFile.mkdirs()
        file.copyTo(target, overwrite = true)
    }

    internal companion object {
        /** Prefix of the temporary file [write] creates next to its target (`.<name>.kmpres.tmp`); a dot, so AAPT2 skips it. */
        const val TEMP_PREFIX: String = "."

        /** Suffix of the temporary file [write] creates next to its target. */
        const val TEMP_SUFFIX: String = ".kmpres.tmp"

        /** Whether [name] is a temporary file name created by [write]. */
        fun isTempFileName(name: String): Boolean =
            name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX) && name.length > TEMP_PREFIX.length + TEMP_SUFFIX.length
    }
}

/**
 * All `*.xml` files in the `src/<sourceSet>/<resourceDir>/values*` directories of [platform] in [moduleDir], read for
 * [ModuleSync]. Files excluded by [ignore] are marked as ignored.
 */
internal fun moduleXmlFiles(moduleDir: File, platform: ResourcePlatform, ignore: IgnoreSupport?): List<ModuleXmlFile> =
    valuesDirs(moduleDir, platform)
        .flatMap { dir -> dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name } }
        .map { ModuleXmlFile(it.relativeTo(moduleDir).invariantSeparatorsPath, it.readText(), ignore?.isIgnored(it) == true) }

/** The `src/<sourceSet>/<resourceDir>/values*` directories of [platform] in [moduleDir], sorted by path. */
internal fun valuesDirs(moduleDir: File, platform: ResourcePlatform): List<File> =
    File(moduleDir, "src").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }
        .map { File(it, platform.resourceDirName) }
        .flatMap { resDir -> resDir.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty().sortedBy { it.name } }
