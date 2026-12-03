package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ExistingXmlFile
import dev.robdoes.kmpresources.core.generate.ModuleGenerationPlan
import dev.robdoes.kmpresources.core.generate.TargetDecision
import dev.robdoes.kmpresources.core.generate.XmlTargetResolver
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import java.io.File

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
 * Safety rules:
 * - only files carrying the KMP Resources marker are written or deleted ([XmlTargetResolver]),
 * - files edited by hand since generation are left alone unless [overwriteModified] is set,
 * - every file is copied to [backupDir] before it is overwritten or deleted,
 * - files are only rewritten when their semantic content changes, so Compose / AGP tasks stay up to date.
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
        val targeted = mutableSetOf<File>()

        for (planned in plan.files) {
            val dir = File(moduleDir, planned.relativeDir)
            val (ignoredFiles, managedFiles) = xmlFiles(dir).partition { ignore?.isIgnored(it) == true }
            val duplicates = duplicatesWithIgnored(planned.elements, ignoredFiles)
            if (duplicates.isNotEmpty()) {
                skipped += "${relative(dir)}: ${duplicates.joinToString()} also exist in ignored file(s) " +
                    "${ignoredFiles.joinToString { it.name }} (${dev.robdoes.kmpresources.core.ignore.IgnoreRules.FILE_NAME}); " +
                    "the directory is not generated to avoid duplicate resources"
                targeted += managedFiles
                continue
            }
            val existing = managedFiles.map { ExistingXmlFile(it.name, it.readText()) }
            val decision = XmlTargetResolver.resolve(existing, platform, defaultFileName, adoptExisting)
            // A skipped directory is left exactly as it is: its generated files must not be cleaned up as orphans below.
            if (decision !is TargetDecision.Create && decision !is TargetDecision.Update) targeted += managedFiles
            when (decision) {
                is TargetDecision.Create -> {
                    val file = File(dir, decision.fileName)
                    write(file, planned.render(platform, catalogFileName))
                    written += relative(file)
                    targeted += file
                }
                is TargetDecision.Update -> {
                    val file = File(dir, decision.fileName)
                    targeted += file
                    val currentMarker = ResourceXml.readMarker(file.readText())
                    when {
                        // A hand edit that has meanwhile been moved into the catalog matches the plan: rewrite to refresh the marker.
                        decision.modifiedByHand && !overwriteModified && decision.currentHash != planned.hash -> skipped +=
                            "${relative(file)} was edited by hand since it was generated. Move the change into the catalog " +
                            "(KMP Resources tool window in the IDE) or rerun with -PkmpResources.overwriteModified=true to discard it."
                        decision.currentHash == planned.hash && currentMarker?.hash == planned.hash -> unchanged += relative(file)
                        else -> {
                            backup(file)
                            write(file, planned.render(platform, catalogFileName))
                            written += relative(file)
                        }
                    }
                }
                is TargetDecision.AdoptionRequired -> skipped +=
                    "${relative(File(dir, decision.fileName))} contains hand-written string resources. Run " +
                    "'./gradlew kmpResourcesImport' to move them into the catalog; the file is not touched until then."
                is TargetDecision.Conflict -> skipped +=
                    "${relative(dir)} contains several string resource files (${decision.fileNames.joinToString()}). " +
                    "Keep string resources in a single file per directory to avoid duplicate resources."
                is TargetDecision.Unreadable -> skipped +=
                    "${relative(File(dir, decision.fileName))} could not be parsed: ${decision.reason}"
            }
        }

        // Generated files that the catalog no longer produces (removed locale, module removed from an entry, …).
        for (file in generatedFiles()) {
            if (file in targeted || ignore?.isIgnored(file) == true) continue
            val content = runCatching { ResourceXml.read(file.readText(), platform) }.getOrNull()
            if (content == null || (content.isModifiedSinceGeneration && !overwriteModified)) {
                skipped += "${relative(file)} is no longer produced by the catalog but was edited by hand; delete it manually."
                continue
            }
            backup(file)
            file.delete()
            deleted += relative(file)
        }
        return ModuleWriteReport(written, unchanged, deleted, skipped)
    }

    /** All generated (marker-carrying) XML files in the module's `values*` directories of this platform. */
    private fun generatedFiles(): List<File> =
        File(moduleDir, "src").listFiles { f -> f.isDirectory }.orEmpty()
            .map { File(it, platform.resourceDirName) }
            .flatMap { resDir -> resDir.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty().toList() }
            .flatMap(::xmlFiles)
            .filter { ResourceXml.readMarker(it.readText()) != null }

    /** Names of planned elements that also exist (same type) in one of [ignoredFiles]. */
    private fun duplicatesWithIgnored(planned: List<dev.robdoes.kmpresources.core.xml.XmlResourceElement>, ignoredFiles: List<File>): List<String> {
        if (ignoredFiles.isEmpty()) return emptyList()
        val ignoredKeys = ignoredFiles.flatMap { file ->
            runCatching { ResourceXml.read(file.readText(), platform).elements }.getOrDefault(emptyList())
        }.map { it.type to it.name.replace('.', '_') }.toSet()
        return planned.filter { (it.type to it.name.replace('.', '_')) in ignoredKeys }.map { it.name }.sorted()
    }

    private fun xmlFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }

    private fun write(file: File, content: String) {
        file.parentFile.mkdirs()
        // Write to a temporary file first so an interrupted build never leaves a half-written resource file.
        val tmp = File(file.parentFile, ".${file.name}.kmpres.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(file)) {
            file.writeText(content)
            tmp.delete()
        }
    }

    private fun backup(file: File) {
        if (!file.isFile) return
        val target = File(backupDir, relative(file))
        target.parentFile.mkdirs()
        file.copyTo(target, overwrite = true)
    }

    private fun relative(file: File): String = file.relativeTo(moduleDir).invariantSeparatorsPath
}
