package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.xliff.XliffException
import dev.robdoes.kmpresources.core.xliff.XliffImportOptions
import dev.robdoes.kmpresources.core.xliff.XliffImportReport
import dev.robdoes.kmpresources.core.xliff.XliffImporter
import dev.robdoes.kmpresources.core.xliff.XliffReader
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.gradle.internal.CatalogFiles
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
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
 * Imports translations from an XLIFF 1.2 file (see [XliffImporter]) into the catalog.
 *
 * Without `--apply` this is a dry run that prints a report (also written to
 * `build/kmpResources/translation-import-report.md`). With `--apply` the accepted translations are written to the
 * catalog in its current layout, after backing the catalog files up to
 * `build/kmpResources/backup/translation-import-<timestamp>`. Ids and the default locale are never changed.
 *
 * ```
 * ./gradlew kmpResourcesTranslationImport --file=de.xlf               # dry run
 * ./gradlew kmpResourcesTranslationImport --file=de.xlf --apply       # write the catalog
 * ./gradlew kmpResourcesTranslationImport --file=fr.xlf --add-locale --apply
 * ./gradlew kmpResourcesTranslationImport --file=de.xlf --accept-identical-ids=ok_button,:feature:auth/brand_name --apply
 * ```
 */
@UntrackedTask(because = "Rewrites the catalog files in place")
public abstract class ImportXliffTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** The XLIFF file to import; relative to the root project. */
    @get:Input
    @get:Optional
    @get:Option(option = "file", description = "XLIFF 1.2 file to import, e.g. de.xlf")
    public abstract val file: Property<String>

    /** Write the catalog instead of only reporting. */
    @get:Input
    @get:Option(option = "apply", description = "Write the accepted translations to the catalog")
    public abstract val applyImport: Property<Boolean>

    /** Add the file's locale to the catalog if it is not declared yet. */
    @get:Input
    @get:Option(option = "add-locale", description = "Add the file's target language to the catalog if it is new")
    public abstract val addLocale: Property<Boolean>

    /** Also apply every target that equals its source text without a confirming state (see [XliffImportOptions.acceptIdentical]). */
    @get:Input
    @get:Option(option = "accept-identical", description = "Also apply every target that equals the source text; prefer --accept-identical-ids")
    public abstract val acceptIdentical: Property<Boolean>

    /**
     * Ids whose targets may equal their source text (see [XliffImportOptions.acceptIdenticalIds]). Gradle passes a
     * list option as repeated declarations; each value may also hold several ids separated by commas.
     */
    @get:Input
    @get:Option(option = "accept-identical-ids", description = "Ids whose target may equal the source text, comma separated, e.g. ok_button,:feature:auth/brand_name")
    public abstract val acceptIdenticalIds: ListProperty<String>

    /** Locale override for files without (or with a differently spelled) `target-language`. */
    @get:Input
    @get:Optional
    @get:Option(option = "locale", description = "Locale of the translations, overrides the file's target-language")
    public abstract val locale: Property<String>

    /** Root directory of the build; a relative `--file` is resolved against it. */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    /** Directory for the report and backups (`build/kmpResources`). */
    @get:Internal
    public abstract val workDir: DirectoryProperty

    @TaskAction
    public fun import() {
        val raw = file.orNull ?: throw GradleException("Please name the XLIFF file: ./gradlew kmpResourcesTranslationImport --file=de.xlf")
        val input = File(raw).let { if (it.isAbsolute) it else rootDir.get().asFile.resolve(raw) }
        if (!input.isFile) throw GradleException("XLIFF file $input does not exist")
        val override = locale.orNull?.let { LocaleTag.parseOrNull(it) ?: throw GradleException("--locale=$it is not a valid BCP 47 tag (e.g. de-DE)") }

        val ids = acceptIdenticalIds.get().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (acceptIdentical.get() && ids.isNotEmpty()) {
            throw GradleException("--accept-identical accepts every identical target; use either it or --accept-identical-ids, not both")
        }
        if (acceptIdentical.get()) {
            logger.warn(
                "KMP Resources: --accept-identical applies every target that equals its source text, also those the tool filled in " +
                    "for untranslated strings. Prefer --accept-identical-ids=<id>,<id> to name the texts that really are the same.",
            )
        }

        val catalogFiles = CatalogFiles(catalogFile.get().asFile)
        val catalog = catalogFiles.parseOrThrow()
        val result = try {
            XliffImporter.import(catalog, XliffReader.read(input.readText()), XliffImportOptions(locale = override, addLocale = addLocale.get(), acceptIdentical = acceptIdentical.get(), acceptIdenticalIds = ids))
        } catch (e: XliffException) {
            throw GradleException("Cannot import $input: ${e.message}", e)
        }

        val report = renderReport(input, result.locale, result.report)
        val reportFile = workDir.get().asFile.resolve("translation-import-report.md").apply { parentFile.mkdirs(); writeText(report) }
        logger.lifecycle(report)
        logger.lifecycle("Report written to {}", reportFile)

        if (!result.report.hasChanges) {
            logger.lifecycle("KMP Resources: nothing to apply.")
            return
        }
        if (!applyImport.get()) {
            logger.lifecycle("Dry run only. Rerun with --apply to write the translations to {}.", catalogFiles.baseFile.name)
            return
        }

        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val backupDir = workDir.get().asFile.resolve("backup/translation-import-$timestamp")
        catalogFiles.allFiles.filter { it.isFile }.forEach { it.copyTo(backupDir.resolve(it.name), overwrite = true) }
        // Keep the layout the catalog is stored in; a new locale gets its own file in a split catalog.
        val written = CatalogWriter(catalogFiles.fileNames).write(result.catalog, CatalogLayout.resolve(result.catalog, catalogFiles.layout))
        written.forEach { (name, content) ->
            val target = File(catalogFiles.baseFile.parentFile, name)
            // A CRLF checkout (Windows, core.autocrlf) of an unchanged file is not a change: leave it untouched.
            if (!target.isFile || target.readText().replace("\r\n", "\n") != content) {
                target.writeText(content)
                logger.lifecycle("KMP Resources: wrote {}", target)
            }
        }
        logger.lifecycle("KMP Resources: translation import applied. Backups are in {}", backupDir)
    }

    private fun renderReport(input: File, locale: LocaleTag, report: XliffImportReport): String = buildString {
        appendLine("# KMP Resources translation import report")
        appendLine()
        appendLine("- File: $input")
        appendLine("- Locale: $locale${if (report.localeAdded) " (new, will be added to the catalog)" else ""}")
        appendLine("- New: ${report.added.size}, changed: ${report.changed.size}, unchanged: ${report.unchanged.size}, untranslated units: ${report.untranslated.size}")
        appendLine()
        section("New translations", report.added)
        section("Changed translations", report.changed)
        section("Needs review – translated but not reviewed in the tool (state needs-review-…), imported, check them", report.needsReview)
        section(
            "Target equals source (probably filled by the tool) – not applied; rerun with --accept-identical-ids=<id>,… if the text really is the same",
            report.identicalToSource,
        )
        section(
            if (report.acceptedAllIdentical) {
                "Target equals source, accepted by --accept-identical – ALL identical targets were accepted, check them"
            } else {
                "Target equals source, accepted by --accept-identical-ids"
            },
            report.acceptedIdentical,
        )
        if (report.acceptedAllIdentical && report.acceptedIdentical.isEmpty()) {
            appendLine("--accept-identical was given: all identical targets would have been accepted; the file has none.")
            appendLine()
        }
        section("Unknown ids in --accept-identical-ids – no unit in the file has them, ignored", report.unknownAcceptIds)
        section("Source text changed since the export – not applied, check the translation and export again", report.sourceChanged)
        section("Format arguments differ from the default locale – not applied", report.formatMismatches)
        section("Unknown ids – not in the catalog, ignored", report.unknownIds)
        section("Not translatable (translatable: false) – ignored", report.notTranslatable)
        section("Incomplete arrays – not every item is translated, not applied", report.incomplete)
        section("Inline codes that cannot be converted back to text – not applied", report.unsupportedMarkup)
        section("Duplicate units – only the first one is used", report.duplicateUnits)
    }

    private fun StringBuilder.section(title: String, lines: List<String>) {
        if (lines.isEmpty()) return
        appendLine("## $title (${lines.size})")
        lines.forEach { appendLine("- $it") }
        appendLine()
    }
}
