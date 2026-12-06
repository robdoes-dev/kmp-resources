package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.EntryIds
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
 * A resource name that has different definitions in several modules (e.g. `save` = "Speichern" in `:auth` but
 * "Sichern" in `:task`). The import keeps every variant as its own module-qualified entry, so nothing changes in
 * the build; the validator reports the clash so it can be resolved in the IDE.
 *
 * @property name the resource name.
 * @property entryIds ids of the created entries, one per variant.
 */
public data class NameClash(val name: String, val entryIds: List<String>)

/**
 * Several entries with different names but the same type and default value, e.g. `save` and `button_save` both
 * being "Save".
 * They are candidates for merging into one key; the import never merges them on its own because that would
 * require renaming code references.
 */
public data class DuplicateValueGroup(val type: ResourceType, val defaultValue: ResourceValue, val keys: List<String>)

/**
 * Findings of an import run.
 *
 * @property clashes names with different definitions across modules (not blocking, resolved in the IDE).
 * @property duplicates merge suggestions (also stored as `duplicates:` in the catalog).
 * @property skipped files or elements that were not imported, with the reason.
 * @property legacyEscapes texts from Compose Multiplatform files that contain `\'` or `\"`. Compose shows the
 *   backslash in the UI, so these are almost always old escapes; they are imported unchanged and only reported.
 * @property blocking human-readable reasons why the import must not be applied as-is (data would be lost).
 */
public data class ImportReport(
    val clashes: List<NameClash>,
    val duplicates: List<DuplicateValueGroup>,
    val skipped: List<String>,
    val blocking: List<String>,
    val legacyEscapes: List<String> = emptyList(),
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
        val legacyEscapes = mutableListOf<String>()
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
                if (source.platform == ResourcePlatform.COMPOSE && element.value.texts().any { "\\'" in it || "\\\"" in it }) {
                    legacyEscapes += "${source.displayPath}: '${element.name}' contains \\' or \\\", which Compose shows literally"
                }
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

        val moduleSourceSets = moduleSourceSets(parsedFiles.map { it.first })
        val clashes = mutableListOf<NameClash>()
        val entries = sortedMapOf<String, CatalogEntry>()
        for ((name, byModule) in definitions) {
            // Modules with identical definitions share one entry. A single shared variant gets the plain name as id;
            // module-specific entries and clashing variants get ":module/name" ids, so ids never collide.
            val variants = byModule.entries.groupBy({ it.value.signature() }, { it.key })
                .values.map { it.sorted() }.sortedBy { it.first() }
            val ids = variants.map { modules ->
                val id = if (variants.size == 1 && modules.size > 1) name else EntryIds.qualified(modules.first(), name)
                val definition = byModule.getValue(modules.first())
                // Only record a source set when it deviates from where the module keeps its other resources.
                val sourceSet = modules.map { module -> byModule.getValue(module).sourceSet.takeIf { it != moduleSourceSets.getValue(module) } }
                    .distinct().singleOrNull()
                entries[id] = CatalogEntry(
                    id = id,
                    type = definition.type,
                    modules = modules,
                    values = locales.filter { it in definition.values }.associateWith { definition.values.getValue(it) },
                    name = name,
                    translatable = definition.translatable,
                    sourceSet = sourceSet,
                )
                id
            }
            if (variants.size > 1) clashes += NameClash(name, ids.sorted())
        }

        val orderedLocales = listOf(defaultLocale) + (locales - defaultLocale).sorted()
        val duplicates = findDuplicates(entries.values, defaultLocale)
        duplicates.forEach { group ->
            group.keys.forEach { id -> entries[id] = entries.getValue(id).copy(duplicates = group.keys - id) }
        }
        val catalog = Catalog(defaultLocale, orderedLocales, entries)
        blocking += verify(catalog, parsedFiles, moduleSourceSets)

        return ImportResult(
            catalog,
            ImportReport(clashes, duplicates, skipped, blocking.distinct(), legacyEscapes),
        )
    }

    /**
     * Regenerates every imported directory from [catalog] and compares it with the original elements.
     * Returns one message per directory whose content would change.
     */
    private fun verify(
        catalog: Catalog,
        parsedFiles: List<Pair<ImportSource, List<XmlResourceElement>>>,
        moduleSourceSets: Map<ModulePath, String>,
    ): List<String> {
        val originalByDir = parsedFiles.groupBy({ (source, _) -> Triple(source.module, source.platform, source.platform.valuesDir(source.sourceSet, source.folder)) }, { it.second })
            .mapValues { (_, lists) -> lists.flatten() }
        val problems = mutableListOf<String>()
        originalByDir.keys.map { it.first to it.second }.distinct().forEach { (module, platform) ->
            val planned = ResourceGenerator.plan(catalog, module, platform, moduleSourceSets.getValue(module)).files.associateBy { it.relativeDir }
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

    /**
     * The source set each module keeps its string resources in: the one with the most string files, e.g. `androidMain`
     * for a Kotlin Multiplatform library with Android resources, `main` for a plain Android module.
     * Callers that generate for an imported module must pass the same value to [ResourceGenerator.plan].
     */
    public fun moduleSourceSets(sources: List<ImportSource>): Map<ModulePath, String> =
        sources.groupBy { it.module }.mapValues { (_, files) ->
            files.groupingBy { it.sourceSet }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).first().key
        }

    /** Groups entries with different names but the same type and default value (merge candidates). */
    private fun findDuplicates(entries: Collection<CatalogEntry>, defaultLocale: LocaleTag): List<DuplicateValueGroup> =
        entries
            .mapNotNull { entry -> entry.values[defaultLocale]?.let { (entry.type to it) to entry } }
            .groupBy({ it.first }, { it.second })
            .filterValues { group -> group.map { it.name }.distinct().size > 1 }
            .map { (typeAndValue, group) -> DuplicateValueGroup(typeAndValue.first, typeAndValue.second, group.map { it.id }.sorted()) }
            .sortedBy { it.keys.first() }

    /** Mutable accumulator for one key in one module. */
    private class Definition(val type: ResourceType, val sourceSet: String, val platform: ResourcePlatform) {
        val values: MutableMap<LocaleTag, ResourceValue> = linkedMapOf()
        var translatable: Boolean = true

        fun signature(): Any = listOf(type, translatable, values.toSortedMap())
    }

    private fun ResourceValue.texts(): List<String> = when (this) {
        is ResourceValue.Text -> listOf(text)
        is ResourceValue.Plural -> forms.values.toList()
        is ResourceValue.StringArray -> items
    }
}
