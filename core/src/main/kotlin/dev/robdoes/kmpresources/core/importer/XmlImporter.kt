package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.ResourceXmlException
import dev.robdoes.kmpresources.core.xml.SemanticHash
import dev.robdoes.kmpresources.core.xml.XmlResourceElement

/**
 * One existing resource XML file to import.
 *
 * @property module the Gradle module the file belongs to.
 * @property platform the module's resource platform (decides how escapes are decoded).
 * @property sourceSet the source set directory, e.g. `commonMain` or `main`.
 * @property folder the `values*` folder name, e.g. `values-de-rDE`.
 * @property fileName the file name, e.g. `strings.xml`.
 * @property text the file content.
 */
public data class ImportSource(
    val module: ModulePath,
    val platform: ResourcePlatform,
    val sourceSet: String,
    val folder: String,
    val fileName: String,
    val text: String,
) {
    /** Path used in reports, e.g. `:feature:timer/src/commonMain/composeResources/values/strings.xml`. */
    val displayPath: String get() = "$module/${platform.valuesDir(sourceSet, folder)}/$fileName"
}

/**
 * A key that is defined differently in several modules. The catalog can hold only one definition per key, so the
 * import keeps the most common variant and reports the others; applying the import would change those modules.
 *
 * @property key the resource key.
 * @property keptFrom modules whose definition was kept.
 * @property differingModules modules with a different definition.
 */
public data class KeyConflict(val key: String, val keptFrom: List<ModulePath>, val differingModules: List<ModulePath>)

/**
 * Several keys with exactly the same type and default value, e.g. `save` and `button_save` both being "Save".
 * They are candidates for merging into one key; the import never merges them on its own because that would
 * require renaming code references.
 */
public data class DuplicateValueGroup(val type: ResourceType, val defaultValue: ResourceValue, val keys: List<String>)

/**
 * Findings of an import run.
 *
 * @property conflicts keys with different definitions across modules.
 * @property duplicates merge suggestions.
 * @property skipped files or elements that were not imported, with the reason.
 * @property blocking human-readable reasons why the import must not be applied as-is (data would be lost).
 */
public data class ImportReport(
    val conflicts: List<KeyConflict>,
    val duplicates: List<DuplicateValueGroup>,
    val skipped: List<String>,
    val blocking: List<String>,
) {
    /** Whether the import can be applied without losing or changing any resource. */
    val isSafeToApply: Boolean get() = blocking.isEmpty()
}

/**
 * The outcome of [XmlImporter.import].
 *
 * @property catalog the catalog built from all sources.
 * @property report findings; check [ImportReport.isSafeToApply] before replacing the original files.
 */
public data class ImportResult(val catalog: Catalog, val report: ImportReport)

/**
 * Builds a [Catalog] from existing `strings.xml` files of many modules and verifies that generating from that
 * catalog reproduces every original file (semantically). This is the safety net of the migration: the Gradle
 * import task only replaces originals when [ImportReport.isSafeToApply] is `true`.
 *
 * Stateless and thread-safe.
 */
public object XmlImporter {

    /**
     * @param sources all files to import (files without string resources are ignored).
     * @param defaultLocale the language of the unqualified `values/` folders.
     */
    public fun import(sources: List<ImportSource>, defaultLocale: LocaleTag): ImportResult {
        val skipped = mutableListOf<String>()
        val blocking = mutableListOf<String>()
        // key → module → collected definition
        val definitions = sortedMapOf<String, MutableMap<ModulePath, Definition>>()
        val locales = linkedSetOf(defaultLocale)
        val parsedFiles = mutableListOf<Pair<ImportSource, List<XmlResourceElement>>>()

        for (source in sources.sortedBy { it.displayPath }) {
            val locale = if (source.folder == ResourcePlatform.VALUES) defaultLocale else ResourcePlatform.localeOfFolder(source.folder)
            if (locale == null) {
                skipped += "${source.displayPath}: folder '${source.folder}' has no locale qualifier (e.g. night mode or API level); not imported"
                continue
            }
            val file = try {
                ResourceXml.read(source.text, source.platform)
            } catch (e: ResourceXmlException) {
                blocking += "${source.displayPath}: ${e.message}"
                continue
            }
            if (!file.hasStringResources) continue
            if (file.otherElementCount > 0) {
                skipped += "${source.displayPath}: contains ${file.otherElementCount} non-string resource(s); they stay in a separate file"
            }
            locales += locale
            parsedFiles += source to file.elements

            for (element in file.elements) {
                if (element.hasMarkup) {
                    blocking += "${source.displayPath}: '${element.name}' contains markup (e.g. <b>, <xliff:g>), which the catalog cannot represent yet"
                }
                val definition = definitions.getOrPut(element.name) { linkedMapOf() }
                    .getOrPut(source.module) { Definition(element.type, source.sourceSet, source.platform) }
                if (definition.type != element.type) {
                    blocking += "${source.displayPath}: '${element.name}' is a ${element.type.yamlName} here but a ${definition.type.yamlName} elsewhere in ${source.module}"
                    continue
                }
                if (locale in definition.values && definition.values[locale] != element.value) {
                    blocking += "${source.displayPath}: '${element.name}' is defined twice for '$locale' in ${source.module} with different values"
                    continue
                }
                definition.values[locale] = element.value
                if (!element.translatable) definition.translatable = false
            }
        }

        val conflicts = mutableListOf<KeyConflict>()
        val entries = sortedMapOf<String, CatalogEntry>()
        for ((key, byModule) in definitions) {
            // Group identical definitions; the largest group wins, ties are broken by module path for stability.
            val variants = byModule.entries.groupBy({ it.value.signature() }, { it.key })
                .entries.sortedWith(compareByDescending<Map.Entry<Any, List<ModulePath>>> { it.value.size }.thenBy { it.value.min() })
            val keptModules = variants.first().value.sorted()
            val kept = byModule.getValue(keptModules.first())
            if (variants.size > 1) {
                conflicts += KeyConflict(key, keptModules, variants.drop(1).flatMap { it.value }.sorted())
            }
            val sourceSets = keptModules.map { byModule.getValue(it) }.map { it.sourceSet to it.platform }.distinct()
            val sourceSet = sourceSets.singleOrNull()?.let { (set, platform) -> set.takeIf { it != platform.defaultSourceSet } }
            entries[key] = CatalogEntry(
                key = key,
                type = kept.type,
                modules = byModule.keys.sorted(),
                values = locales.filter { it in kept.values }.associateWith { kept.values.getValue(it) },
                translatable = kept.translatable,
                sourceSet = sourceSet,
            )
        }

        val orderedLocales = listOf(defaultLocale) + (locales - defaultLocale).sorted()
        val catalog = Catalog(defaultLocale, orderedLocales, entries)
        conflicts.forEach { blocking += "'${it.key}' differs between ${it.keptFrom.joinToString()} and ${it.differingModules.joinToString()}" }
        blocking += verify(catalog, parsedFiles)

        return ImportResult(
            catalog,
            ImportReport(conflicts, findDuplicates(catalog), skipped, blocking.distinct()),
        )
    }

    /**
     * Regenerates every imported directory from [catalog] and compares it with the original elements.
     * Returns one message per directory whose content would change.
     */
    private fun verify(catalog: Catalog, parsedFiles: List<Pair<ImportSource, List<XmlResourceElement>>>): List<String> {
        val originalByDir = parsedFiles.groupBy({ (source, _) -> Triple(source.module, source.platform, source.platform.valuesDir(source.sourceSet, source.folder)) }, { it.second })
            .mapValues { (_, lists) -> lists.flatten() }
        val problems = mutableListOf<String>()
        originalByDir.keys.map { it.first to it.second }.distinct().forEach { (module, platform) ->
            val planned = ResourceGenerator.plan(catalog, module, platform).files.associateBy { it.relativeDir }
            originalByDir.filterKeys { it.first == module && it.second == platform }.forEach { (dirKey, original) ->
                val dir = dirKey.third
                val generated = planned[dir]?.elements.orEmpty()
                if (SemanticHash.of(generated) != SemanticHash.of(original)) {
                    val originalNames = original.map { it.name }.toSet()
                    val generatedNames = generated.map { it.name }.toSet()
                    val lost = (originalNames - generatedNames).sorted()
                    val changed = original.filter { o -> generated.any { it.name == o.name && it != o.copy(hasMarkup = false) } }.map { it.name }.sorted()
                    problems += buildString {
                        append("$module/$dir would change after regeneration")
                        if (lost.isNotEmpty()) append("; missing: ${lost.joinToString()}")
                        if (changed.isNotEmpty()) append("; changed: ${changed.joinToString()}")
                    }
                }
            }
        }
        return problems
    }

    private fun findDuplicates(catalog: Catalog): List<DuplicateValueGroup> =
        catalog.entries.values
            .mapNotNull { entry -> entry.values[catalog.defaultLocale]?.let { (entry.type to it) to entry.key } }
            .groupBy({ it.first }, { it.second })
            .filterValues { it.size > 1 }
            .map { (typeAndValue, keys) -> DuplicateValueGroup(typeAndValue.first, typeAndValue.second, keys.sorted()) }
            .sortedBy { it.keys.first() }

    /** Mutable accumulator for one key in one module. */
    private class Definition(val type: ResourceType, val sourceSet: String, val platform: ResourcePlatform) {
        val values: MutableMap<LocaleTag, ResourceValue> = linkedMapOf()
        var translatable: Boolean = true

        fun signature(): Any = listOf(type, translatable, values.toSortedMap())
    }
}
