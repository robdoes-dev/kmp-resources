package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.xliff.XliffExportOptions
import dev.robdoes.kmpresources.core.xliff.XliffExporter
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

/**
 * Exports the catalog as XLIFF 1.2 files for translation platforms and agencies: one `<locale>.xlf` per target locale
 * (see [XliffExporter]). The catalog is only read.
 *
 * ```
 * ./gradlew kmpResourcesExport                                  # every non-default locale → build/kmpResources/xliff/
 * ./gradlew kmpResourcesExport --locale=de --locale=fr          # selected locales
 * ./gradlew kmpResourcesExport --locale=de --output=l10n/de.xlf # one file at a chosen path
 * ./gradlew kmpResourcesExport --untranslated-only              # only what still needs a translation
 * ./gradlew kmpResourcesExport --source-template                # also <default locale>.xlf without targets
 * ```
 */
@UntrackedTask(because = "Writes translation exchange files on request")
public abstract class ExportXliffTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** Locales to export; empty exports every non-default locale. */
    @get:Input
    @get:Option(option = "locale", description = "Locale to export, e.g. de (repeatable; default: every non-default locale)")
    public abstract val locales: ListProperty<String>

    /** Output directory, or a `.xlf`/`.xliff` file when exactly one file is written; relative to the root project. */
    @get:Input
    @get:Optional
    @get:Option(option = "output", description = "Output directory, or the .xlf file when exporting one locale")
    public abstract val output: Property<String>

    /** Only export entries whose translation is missing or incomplete. */
    @get:Input
    @get:Option(option = "untranslated-only", description = "Only export entries that still need a translation")
    public abstract val untranslatedOnly: Property<Boolean>

    /** Also write a source-only file (no target language), e.g. as the source file of a Crowdin project. */
    @get:Input
    @get:Option(option = "source-template", description = "Also write <default locale>.xlf with source texts only")
    public abstract val sourceTemplate: Property<Boolean>

    /** Default output directory (`build/kmpResources/xliff`). */
    @get:Internal
    public abstract val defaultOutputDir: DirectoryProperty

    /** Root directory of the build; relative `--output` paths are resolved against it. */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    @TaskAction
    public fun export() {
        val catalogFiles = CatalogFiles(catalogFile.get().asFile)
        val catalog = catalogFiles.parseOrThrow()
        val requested = locales.get().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.map { raw ->
            val locale = LocaleTag.parseOrNull(raw) ?: throw GradleException("--locale=$raw is not a valid BCP 47 tag (e.g. de or de-DE)")
            when {
                locale == catalog.defaultLocale -> throw GradleException(
                    "'$locale' is the default locale (the source language). Use --source-template for a file with the source texts only.",
                )
                locale !in catalog.locales -> throw GradleException(
                    "Locale '$locale' is not declared in the catalog (locales: ${catalog.locales.joinToString()})",
                )
                else -> locale
            }
        }.distinct()
        val targets: List<LocaleTag?> = requested.ifEmpty { catalog.locales.filter { it != catalog.defaultLocale } } +
            (if (sourceTemplate.get()) listOf(null) else emptyList())
        if (targets.isEmpty()) throw GradleException("The catalog has no locale besides the default locale '${catalog.defaultLocale}'; nothing to export")

        val options = XliffExportOptions(untranslatedOnly = untranslatedOnly.get(), original = catalogFiles.baseFile.name)
        val destination = output.orNull?.let { File(it).let { f -> if (f.isAbsolute) f else rootDir.get().asFile.resolve(it) } }
        val singleFile = destination != null && (destination.name.endsWith(".xlf") || destination.name.endsWith(".xliff"))
        if (singleFile && targets.size != 1) {
            throw GradleException("--output=${output.get()} names a file, but ${targets.size} files would be written; pass a directory or one --locale")
        }
        val directory = destination ?: defaultOutputDir.get().asFile
        targets.forEach { locale ->
            val file = if (singleFile) directory else directory.resolve("${locale ?: catalog.defaultLocale}.xlf")
            file.parentFile.mkdirs()
            file.writeText(XliffExporter.export(catalog, locale, options))
            logger.lifecycle("KMP Resources: wrote {}", file)
        }
    }
}
