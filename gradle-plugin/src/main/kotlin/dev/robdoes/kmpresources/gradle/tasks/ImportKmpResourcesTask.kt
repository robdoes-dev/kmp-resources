package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.importer.ImportResult
import dev.robdoes.kmpresources.core.importer.ImportSource
import dev.robdoes.kmpresources.core.importer.XmlImporter
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.gradle.internal.BackupPaths
import dev.robdoes.kmpresources.gradle.internal.CatalogFiles
import dev.robdoes.kmpresources.gradle.internal.IgnoreSupport
import dev.robdoes.kmpresources.gradle.internal.ModuleWriter
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Migrates existing `strings.xml` files of all modules into the catalog.
 *
 * Without `--apply` this is a dry run: it prints a report (and writes it to `build/kmpResources/import-report.md`)
 * but changes nothing. With `--apply` it writes the catalog and takes over the string resource files, after
 * backing every touched file up to `build/kmpResources/backup/import-<timestamp>`. The import is only applied when
 * regenerating from the new catalog reproduces every original file (see [XmlImporter]).
 *
 * ```
 * ./gradlew kmpResourcesImport --default-locale=en-US          # dry run
 * ./gradlew kmpResourcesImport --default-locale=en-US --apply  # migrate
 * ```
 */
@UntrackedTask(because = "Reads and writes source directories of all modules")
public abstract class ImportKmpResourcesTask : DefaultTask() {

    /** Target catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** All modules of the build: Gradle path → project directory. */
    @get:Input
    public abstract val modules: MapProperty<String, String>

    /** Locale of the unqualified `values/` directories. */
    @get:Input
    @get:Optional
    @get:Option(option = "default-locale", description = "BCP 47 locale of the unqualified values/ directories, e.g. en-US")
    public abstract val defaultLocale: Property<String>

    /** Apply the import instead of only reporting. */
    @get:Input
    @get:Option(option = "apply", description = "Write the catalog and take over the string resource files")
    public abstract val applyImport: Property<Boolean>

    /** Replace an existing catalog. */
    @get:Input
    @get:Option(option = "overwrite-catalog", description = "Replace an existing catalog file")
    public abstract val overwriteCatalog: Property<Boolean>

    /** Root directory of the build (location of `.kmpresourcesignore`). */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    /** Directory for the report and backups (`build/kmpResources`). */
    @get:Internal
    public abstract val workDir: DirectoryProperty

    @TaskAction
    public fun import() {
        val locale = defaultLocale.orNull?.let { raw ->
            LocaleTag.parseOrNull(raw) ?: throw GradleException("--default-locale='$raw' is not a valid BCP 47 tag (e.g. en-US)")
        } ?: throw GradleException(
            "Please tell KMP Resources which language your unqualified values/ directories contain, e.g.\n" +
                "  ./gradlew kmpResourcesImport --default-locale=en-US",
        )
        val catalogFiles = CatalogFiles(catalogFile.get().asFile)
        val ignore = IgnoreSupport(rootDir.get().asFile)
        val (ignoredSources, sources) = scanSources().partition { ignore.isIgnored(sourceFile(modules.get(), it)) }
        val ignoredLines = ignoredSources.map { "${it.displayPath} (${ignore.ruleFor(sourceFile(modules.get(), it))})" }
        // Modules with strings in both res and composeResources are left out and reported by the core import itself.
        val result = XmlImporter.import(sources, locale)
        val extraBlocking = mixedFiles(sources)

        val report = renderReport(result, sources, extraBlocking, ignoredLines)
        val reportFile = workDir.get().asFile.resolve("import-report.md").apply { parentFile.mkdirs(); writeText(report) }
        logger.lifecycle(report)
        logger.lifecycle("Report written to {}", reportFile)

        if (!applyImport.get()) {
            logger.lifecycle("Dry run only. Rerun with --apply to write {} and take over the resource files.", catalogFiles.baseFile.name)
            return
        }
        val blocking = result.report.blocking + extraBlocking
        if (blocking.isNotEmpty()) {
            throw GradleException("The import was not applied because data would be lost or changed:\n" + blocking.joinToString("\n") { "  - $it" })
        }
        if (catalogFiles.exists() && !overwriteCatalog.get()) {
            throw GradleException("${catalogFiles.baseFile} already exists. Use --overwrite-catalog to replace it.")
        }
        applyResult(result, sources, catalogFiles)
    }

    /** Collects all `*.xml` files of `src/<sourceSet>/{composeResources,res}/values*` of every module. */
    private fun scanSources(): List<ImportSource> = modules.get().toSortedMap().flatMap { (path, dir) ->
        val module = ModulePath.parse(path)
        File(dir, "src").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.flatMap { sourceSetDir ->
            ResourcePlatform.entries.flatMap { platform ->
                File(sourceSetDir, platform.resourceDirName)
                    .listFiles { f -> f.isDirectory && (f.name == ResourcePlatform.VALUES || f.name.startsWith("${ResourcePlatform.VALUES}-")) }
                    .orEmpty().sortedBy { it.name }
                    .flatMap { valuesDir ->
                        valuesDir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }.map { file ->
                            ImportSource(module, platform, sourceSetDir.name, valuesDir.name, file.name, file.readText())
                        }
                    }
            }
        }
    }.filter { source -> runCatching { ResourceXml.read(source.text, source.platform).hasStringResources }.getOrDefault(true) }

    /** Files that mix string resources with other resources cannot be taken over without editing them. */
    private fun mixedFiles(sources: List<ImportSource>): List<String> = sources.mapNotNull { source ->
        val content = runCatching { ResourceXml.read(source.text, source.platform) }.getOrNull() ?: return@mapNotNull null
        if (content.hasStringResources && content.otherElementCount > 0) {
            "${source.displayPath} mixes string resources with ${content.otherElementCount} other resource(s) " +
                "(colors, dimens, …); move those into a separate file first"
        } else {
            null
        }
    }

    private fun applyResult(result: ImportResult, sources: List<ImportSource>, catalogFiles: CatalogFiles) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val backupRoot = workDir.get().asFile.resolve("backup/import-$timestamp")
        val moduleDirs = modules.get()

        // 1. Back up every source file that will be touched, and the old catalog if any.
        sources.forEach { source ->
            val file = sourceFile(moduleDirs, source)
            val relative = "${source.platform.valuesDir(source.sourceSet, source.folder)}/${source.fileName}"
            // The root project `:` goes to `_root/`; the target is checked to stay inside backupRoot.
            val moduleBackup = BackupPaths.moduleDir(backupRoot, source.module)
            file.copyTo(BackupPaths.resolveInside(moduleBackup, relative), overwrite = true)
        }
        catalogFiles.allFiles.filter { it.isFile }.forEach { it.copyTo(BackupPaths.resolveInside(backupRoot, "catalog/${it.name}"), overwrite = true) }

        // 2. Write the catalog. A new catalog picks its layout from the split threshold (`layout: auto`); one replaced
        //    with --overwrite-catalog keeps the layout it is stored in, so the switch stays an explicit step.
        val existingLayout = if (catalogFiles.exists()) catalogFiles.layout else null
        val written = CatalogWriter(catalogFiles.fileNames).write(result.catalog, CatalogLayout.resolve(result.catalog, existingLayout))
        catalogFiles.localeFiles.forEach { it.delete() }
        written.forEach { (name, content) -> File(catalogFiles.baseFile.parentFile, name).writeText(content) }
        logger.lifecycle("KMP Resources: wrote {}", catalogFiles.baseFile)

        // 3. Consolidate directories with several string files into one, then take the remaining file over.
        sources.groupBy { Triple(it.module, it.platform, it.platform.valuesDir(it.sourceSet, it.folder)) }.forEach { (_, inDir) ->
            if (inDir.size > 1) {
                val keep = inDir.firstOrNull { it.fileName == "strings.xml" } ?: inDir.first()
                (inDir - keep).forEach { sourceFile(moduleDirs, it).delete() }
            }
        }
        val moduleSourceSets = XmlImporter.moduleSourceSets(sources)
        sources.map { it.module to it.platform }.distinct().forEach { (module, platform) ->
            val moduleDir = File(moduleDirs.getValue(module.value))
            val report = ModuleWriter(
                moduleDir = moduleDir,
                platform = platform,
                catalogFileName = catalogFiles.baseFile.name,
                defaultFileName = result.catalog.settings.defaultFileName,
                backupDir = BackupPaths.moduleDir(BackupPaths.resolveInside(backupRoot, "regenerated"), module),
                adoptExisting = true,
                ignore = IgnoreSupport(rootDir.get().asFile),
            ).apply(ResourceGenerator.plan(result.catalog, module, platform, moduleSourceSets.getValue(module)))
            report.skipped.forEach { logger.warn("KMP Resources: {}: {}", module, it) }
            logger.lifecycle("KMP Resources: {} – {} file(s) taken over", module, report.written.size + report.unchanged.size)
        }
        logger.lifecycle("KMP Resources: import applied. Backups are in {}", backupRoot)
    }

    private fun sourceFile(moduleDirs: Map<String, String>, source: ImportSource): File =
        File(moduleDirs.getValue(source.module.value), "${source.platform.valuesDir(source.sourceSet, source.folder)}/${source.fileName}")

    private fun renderReport(
        result: ImportResult,
        sources: List<ImportSource>,
        extraBlocking: List<String>,
        ignored: List<String>,
    ): String = buildString {
        val report = result.report
        val catalog = result.catalog
        appendLine("# KMP Resources import report")
        appendLine()
        appendLine("- Files read: ${sources.size} in ${sources.map { it.module }.distinct().size} module(s)")
        appendLine("- Entries: ${catalog.entries.size} (${catalog.entries.values.count { it.modules.size > 1 }} shared by several modules)")
        appendLine("- Locales: ${catalog.locales.joinToString()} (default ${catalog.defaultLocale})")
        appendLine()
        section("Blocking – the import cannot be applied until these are fixed", report.blocking + extraBlocking)
        section(
            "Name clashes – same name, different texts; kept as separate entries, resolve them in the IDE",
            report.clashes.map { "'${it.name}': ${it.entryIds.joinToString()}" },
        )
        section(
            "Duplicate values – different names, same text; candidates for merging in the IDE",
            report.duplicates.map { "${it.keys.joinToString()} = ${it.defaultValue.display()}" },
        )
        section(
            "Old escapes – \\' or \\\" in Compose files is shown literally in the app; imported unchanged, fix the text in the catalog",
            report.legacyEscapes,
        )
        section("Ignored via ${dev.robdoes.kmpresources.core.ignore.IgnoreRules.FILE_NAME} – never imported or touched", ignored)
        section(
            "Warning – tools:* attributes differ per locale; the default locale's ones are kept and written into every values folder",
            report.toolsAttributeWarnings,
        )
        section("Not imported", report.skipped)
        if (report.blocking.isEmpty() && extraBlocking.isEmpty()) {
            if (report.toolsAttributeWarnings.isEmpty()) {
                appendLine("✔ Safe to apply: regenerating from the catalog reproduces every original file.")
            } else {
                appendLine("✔ Safe to apply: regenerating from the catalog reproduces every original file, except the tools:* attributes listed above.")
            }
        }
    }

    private fun StringBuilder.section(title: String, lines: List<String>) {
        if (lines.isEmpty()) return
        appendLine("## $title (${lines.size})")
        lines.forEach { appendLine("- $it") }
        appendLine()
    }

    private fun dev.robdoes.kmpresources.core.model.ResourceValue.display(): String = when (this) {
        is dev.robdoes.kmpresources.core.model.ResourceValue.Text -> "\"$text\""
        is dev.robdoes.kmpresources.core.model.ResourceValue.Plural -> forms.entries.joinToString(prefix = "{", postfix = "}") { "${it.key.yamlName}: \"${it.value}\"" }
        is dev.robdoes.kmpresources.core.model.ResourceValue.StringArray -> items.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
    }
}
