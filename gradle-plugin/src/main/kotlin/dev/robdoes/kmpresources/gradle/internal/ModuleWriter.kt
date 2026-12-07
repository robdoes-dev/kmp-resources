package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ModuleGenerationPlan
import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.generate.ModuleXmlFile
import dev.robdoes.kmpresources.core.generate.SyncAction
import dev.robdoes.kmpresources.core.generate.SyncOptions
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Outcome of [ModuleWriter.apply] for one module.
 *
 * @property written files created or rewritten, relative to the module directory.
 * @property unchanged files whose content was already up to date.
 * @property deleted generated files removed because the catalog no longer produces them.
 * @property skipped human-readable reasons for directories that were left untouched.
 */
internal data class ModuleWriteReport(
    val written: List<String> = emptyList(),
    val unchanged: List<String> = emptyList(),
    val deleted: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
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
) {

    fun apply(plan: ModuleGenerationPlan): ModuleWriteReport {
        val written = mutableListOf<String>()
        val unchanged = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val files = moduleXmlFiles(moduleDir, platform, ignore)
        val options = SyncOptions(defaultFileName, overwriteModified, adoptExisting)

        for (action in ModuleSync.decide(plan, files, catalogFileName, options)) {
            val file = File(moduleDir, action.path)
            when (action) {
                is SyncAction.Write -> {
                    if (action.replacesExisting) backup(file)
                    write(file, action.content)
                    written += action.path
                }
                is SyncAction.Unchanged -> unchanged += action.path
                is SyncAction.Delete -> {
                    backup(file)
                    file.delete()
                    deleted += action.path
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
        return ModuleWriteReport(written, unchanged, deleted, skipped)
    }

    private fun write(file: File, content: String) {
        file.parentFile.mkdirs()
        // Write to a temporary file first so an interrupted build never leaves a half-written resource file.
        // The temporary file lives in the same directory, so the move is a rename on the same file system. It replaces
        // an existing file atomically, also on Windows (where File.renameTo cannot replace one).
        val tmp = File(file.parentFile, ".${file.name}.kmpres.tmp")
        try {
            tmp.writeText(content)
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                // Only file systems without atomic rename (rare); the content is complete in tmp, so this is still safe
                // from half-written files, only not from a crash between delete and move.
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
}

/**
 * All `*.xml` files in the `src/<sourceSet>/<resourceDir>/values*` directories of [platform] in [moduleDir], read for
 * [ModuleSync]. Files excluded by [ignore] are marked as ignored.
 */
internal fun moduleXmlFiles(moduleDir: File, platform: ResourcePlatform, ignore: IgnoreSupport?): List<ModuleXmlFile> =
    File(moduleDir, "src").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }
        .map { File(it, platform.resourceDirName) }
        .flatMap { resDir -> resDir.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty().sortedBy { it.name } }
        .flatMap { dir -> dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name } }
        .map { ModuleXmlFile(it.relativeTo(moduleDir).invariantSeparatorsPath, it.readText(), ignore?.isIgnored(it) == true) }
