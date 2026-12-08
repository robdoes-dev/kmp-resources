package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.ResourceXmlException
import dev.robdoes.kmpresources.core.xml.SemanticHash
import dev.robdoes.kmpresources.core.xml.XmlNamespaces
import dev.robdoes.kmpresources.core.xml.XmlResourceElement
import dev.robdoes.kmpresources.core.xml.XmlResourceFile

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
 * @property toolsAttributeWarnings entries whose `tools:*` attributes (namespace [XmlNamespaces.TOOLS_URI]) differ
 *   between `values*` folders while all other attributes agree. Not blocking: the catalog keeps the default locale's
 *   `tools:*` attributes, so the other folders' files change on regeneration in these attributes only. The Android
 *   build tools remove them when building the app (https://developer.android.com/studio/write/tool-attributes), so
 *   the built app does not change; Lint may report what a dropped `tools:ignore` suppressed.
 */
public data class ImportReport(
    val clashes: List<NameClash>,
    val duplicates: List<DuplicateValueGroup>,
    val skipped: List<String>,
    val blocking: List<String>,
    val legacyEscapes: List<String> = emptyList(),
    val toolsAttributeWarnings: List<String> = emptyList(),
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
     * Blocking message, after the module path, for a module with string resources in both `composeResources` and
     * `res` directories (docs/gradle/import.md). Such a module is left out of the catalog.
     */
    private const val MIXED_PLATFORM_MESSAGE: String =
        "has string resources in both composeResources and res directories; this is not supported yet, the module was not imported"

    /**
     * @param sources all files to import (files without string resources are ignored). A module with string files in
     *   both `res` and `composeResources` is left out and reported as blocking.
     * @param defaultLocale the language of the unqualified `values/` folders.
     */
    public fun import(sources: List<ImportSource>, defaultLocale: LocaleTag): ImportResult {
        val skipped = mutableListOf<String>()
        val legacyEscapes = mutableListOf<String>()
        val blocking = mutableListOf<String>()
        // key → module → collected definition
        val definitions = sortedMapOf<String, MutableMap<ModulePath, Definition>>()
        val locales = linkedSetOf(defaultLocale)
        val parsedFiles = mutableListOf<Pair<ImportSource, XmlResourceFile>>()
        // prefix → namespace URIs it is bound to in the imported files
        val namespaceUris = sortedMapOf<String, MutableSet<String>>()

        // Parse every file once; a file that cannot be parsed keeps its parse error.
        val read = sources.sortedBy { it.displayPath }.map { source ->
            source to try {
                Result.success(ResourceXml.read(source.text, source.platform))
            } catch (e: ResourceXmlException) {
                Result.failure(e)
            }
        }
        val mixedModules = mixedPlatformModules(read)

        for ((source, parsed) in read) {
            if (source.module in mixedModules) continue
            val locale = if (source.folder == ResourcePlatform.VALUES) defaultLocale else ResourcePlatform.localeOfFolder(source.folder)
            if (locale == null) {
                skipped += "${source.displayPath}: folder '${source.folder}' has no locale qualifier (e.g. night mode or API level); not imported"
                continue
            }
            val file = parsed.getOrNull()
            if (file == null) {
                blocking += "${source.displayPath}: ${parsed.exceptionOrNull()?.message}"
                continue
            }
            if (!file.hasStringResources) continue
            if (file.otherElementCount > 0) {
                skipped += "${source.displayPath}: contains ${file.otherElementCount} non-string resource(s); they stay in a separate file"
            }
            locales += locale
            parsedFiles += source to file

            for (element in file.elements) {
                blocking += checkAttributeNamespaces(source, file, element, namespaceUris)
                if (source.platform == ResourcePlatform.COMPOSE && element.value.texts().any { "\\'" in it || "\\\"" in it }) {
                    legacyEscapes += "${source.displayPath}: '${element.name}' contains \\' or \\\", which Compose shows literally"
                }
                if (element.hasMarkup) {
                    blocking += "${source.displayPath}: '${element.name}' contains markup (e.g. <b>, <xliff:g>), which the catalog cannot represent yet"
                }
                if (element.itemAttributes.isNotEmpty()) {
                    val names = element.itemAttributes.joinToString { "'$it'" }
                    val noun = if (element.itemAttributes.size == 1) "attribute" else "attributes"
                    blocking += "${source.displayPath}: '${element.name}' has the $noun $names on an <item>, which the catalog cannot represent yet"
                }
                if (element.invalidQuantities.isNotEmpty()) {
                    // Neither platform builds such an item as written: AAPT2 rejects a missing or unknown quantity
                    // ("<item> in <plurals> requires attribute 'quantity'", "<item> in <plural> has invalid value …",
                    // ResourceParser::ParsePlural, https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/tools/aapt2/ResourceParser.cpp),
                    // and Compose fails on a missing quantity while preparing resources and on an unknown one when
                    // loading the plural (PrepareComposeResources.kt getItemRecord, StringResourcesUtils.kt
                    // `PluralCategory.fromString(category)!!`, JetBrains/compose-multiplatform@efaaa127cd3dcbc1c684cbadb8be32bae5f3c905).
                    // Dropping the item would hide that, so the import blocks.
                    val quantities = element.invalidQuantities.joinToString { if (it.isEmpty()) "missing" else "'$it'" }
                    blocking += "${source.displayPath}: '${element.name}' has an <item> with an invalid quantity ($quantities); " +
                        "use one of ${PluralCategory.entries.joinToString { it.yamlName }}"
                }
                if (element.duplicateQuantities.isNotEmpty()) {
                    // AAPT2 rejects the plural ("duplicate quantity '…'", ResourceParser::ParsePlural, URL above);
                    // the catalog keeps one text per category, so the other items would be lost.
                    val noun = if (element.duplicateQuantities.size == 1) "quantity" else "quantities"
                    blocking += "${source.displayPath}: '${element.name}' has more than one <item> with the $noun " +
                        "${element.duplicateQuantities.joinToString { "'$it'" }}; keep one"
                }
                if (element.unknownChildren.isNotEmpty()) {
                    // AAPT2 rejects any child other than <item>, <skip> and <eat-comment> ("unknown tag <…>",
                    // ResourceParser::ParsePlural and ParseArrayImpl, URL above); the catalog keeps only the items.
                    blocking += "${source.displayPath}: '${element.name}' contains ${element.unknownChildren.joinToString { "<$it>" }} " +
                        "next to its items; only <item> (and <skip>, <eat-comment>) can be imported"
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
                val (toolsAttributes, otherAttributes) = element.attributes.entries.partition { (name, _) ->
                    XmlNamespaces.prefixOf(name)?.let { file.namespaces[it] } == XmlNamespaces.TOOLS_URI
                }
                val attributes = ElementAttributes(
                    element.formatted,
                    otherAttributes.associate { it.key to it.value },
                    toolsAttributes.associate { it.key to it.value },
                )
                if (locale in definition.attributes && definition.attributes[locale] != attributes) {
                    blocking += "${source.displayPath}: '${element.name}' is defined twice for '$locale' in ${source.module} with different attributes " +
                        "(${definition.attributes.getValue(locale)} and $attributes)"
                    continue
                }
                if (locale in definition.values) {
                    // Same value and attributes as before, so the checks above stay silent. The catalog keeps one
                    // definition, so regenerating removes the other one and the directory would change. Compose
                    // Multiplatform keeps both and fails when the string is loaded ("Resource with ID='…' has more
                    // than one file", getResourceItemByEnvironment in components/resources/library/src/commonMain/kotlin/
                    // org/jetbrains/compose/resources/ResourceEnvironment.kt, JetBrains/compose-multiplatform@v1.13.0).
                    blocking += "${source.displayPath}: '${element.name}' is defined twice for '$locale' in ${source.module} " +
                        "(also in ${definition.files.getValue(locale)}); remove one of the definitions"
                    continue
                }
                definition.values[locale] = element.value
                definition.attributes[locale] = attributes
                definition.folders[locale] = source.folder
                definition.files[locale] = "${source.folder}/${source.fileName}"
                if (!element.translatable) definition.translatable = false
            }
        }

        // The catalog keeps formatted and xmlAttributes once per entry, so they must be the same in every locale.
        // tools:* attributes are the exception: the Android build tools remove them (see ImportReport.toolsAttributeWarnings),
        // so a difference is reported and the default locale's set wins.
        val toolsAttributeWarnings = mutableListOf<String>()
        // module -> names whose tools:* attributes differ per locale; the verification ignores those attributes there.
        val toolsDiffer = mutableMapOf<ModulePath, MutableSet<String>>()
        for ((name, byModule) in definitions) {
            for ((module, definition) in byModule) {
                val perFolder by lazy {
                    definition.attributes.entries.joinToString("; ") { (locale, attributes) -> "${definition.folders[locale]}: $attributes" }
                }
                if (definition.attributes.values.map { it.withoutTools() }.distinct().size > 1) {
                    blocking += "$module: '$name' has different attributes per locale ($perFolder); the catalog keeps one set " +
                        "per entry, so regenerating would change some files. Make them the same in every values folder first"
                } else if (definition.attributes.values.map { it.toolsByLocalName }.distinct().size > 1) {
                    toolsDiffer.getOrPut(module) { mutableSetOf() } += name
                    val kept = definition.preferredAttributes(defaultLocale).toolsDisplay()
                    toolsAttributeWarnings += "$module: '$name' has different tools:* attributes per locale ($perFolder); the catalog keeps " +
                        "those of ${definition.preferredFolder(defaultLocale)} ($kept), so regenerating writes them into every values folder"
                }
            }
        }
        // Prefixes the catalog can express: declared somewhere, and predefined ones only with their standard URI.
        val keptPrefixes = mutableSetOf<String>()
        for ((prefix, uris) in namespaceUris) {
            if (uris.size > 1) {
                blocking += "The namespace prefix '$prefix' is bound to different URIs (${uris.joinToString()}); the catalog keeps one URI per prefix. Use one prefix per URI first"
            }
            val standard = XmlNamespaces.PREDEFINED[prefix]
            if (standard != null && uris.any { it != standard }) {
                blocking += "The namespace prefix '$prefix' is bound to ${uris.joinToString()} instead of $standard; the catalog cannot keep that"
            } else if (uris.isNotEmpty()) {
                keptPrefixes += prefix
            }
        }
        // For conflicting prefixes (already blocking) the first URI keeps the catalog consistent.
        val xmlNamespaces = namespaceUris.filterKeys { it in keptPrefixes && it !in XmlNamespaces.PREDEFINED }
            .mapValuesTo(sortedMapOf()) { it.value.first() }
        // Attributes that cannot be kept are already reported as blocking; leaving them out keeps the catalog valid.
        fun keepable(attributes: Map<String, String>): Map<String, String> = attributes.filterKeys { name ->
            val prefix = XmlNamespaces.prefixOf(name)
            name != "xmlns" && prefix != "xmlns" && (prefix == null || prefix == XmlNamespaces.XML_PREFIX || prefix in keptPrefixes)
        }

        val moduleSourceSets = moduleSourceSets(parsedFiles.map { it.first })
        val clashes = mutableListOf<NameClash>()
        val entries = sortedMapOf<String, CatalogEntry>()
        for ((name, byModule) in definitions) {
            // Modules with identical definitions share one entry. A single shared variant gets the plain name as id;
            // module-specific entries and clashing variants get ":module/name" ids, so ids never collide.
            val variants = byModule.entries.groupBy({ it.value.signature(defaultLocale) }, { it.key })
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
                    // Locales disagreeing is reported above; the default locale (or the first one found) wins.
                    formatted = definition.preferredAttributes(defaultLocale).formatted,
                    xmlAttributes = keepable(definition.preferredAttributes(defaultLocale).let { it.attributes + it.tools }),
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
        val catalog = Catalog(defaultLocale, orderedLocales, entries, xmlNamespaces = xmlNamespaces)
        blocking += verify(catalog, parsedFiles, moduleSourceSets, toolsDiffer)
        blocking += mixedModules.map { "$it $MIXED_PLATFORM_MESSAGE" }

        return ImportResult(
            catalog,
            ImportReport(clashes, duplicates, skipped, blocking.distinct(), legacyEscapes, toolsAttributeWarnings),
        )
    }

    /**
     * Modules that keep string resources in both resource systems (`res` and `composeResources`). The catalog
     * generates a module for one platform only, so such a module is not imported and blocks the import. A file that
     * cannot be parsed counts as a string file here, so a broken file cannot hide the mix.
     */
    private fun mixedPlatformModules(read: List<Pair<ImportSource, Result<XmlResourceFile>>>): Set<ModulePath> =
        read.filter { (_, parsed) -> parsed.getOrNull()?.hasStringResources ?: true }
            .groupBy({ it.first.module }, { it.first.platform })
            .filterValues { platforms -> platforms.distinct().size > 1 }
            .keys.toSortedSet()

    /**
     * Regenerates every imported directory from [catalog] and compares it with the original elements.
     * Returns one message per directory whose content would change. For the names in [toolsDiffer] (per module) the
     * `tools:*` attributes are left out of the comparison on both sides: their per-locale difference is reported as a
     * warning, and regeneration writes the default locale's set on purpose.
     */
    private fun verify(
        catalog: Catalog,
        parsedFiles: List<Pair<ImportSource, XmlResourceFile>>,
        moduleSourceSets: Map<ModulePath, String>,
        toolsDiffer: Map<ModulePath, Set<String>>,
    ): List<String> {
        val filesByDir = parsedFiles.groupBy({ (source, _) -> Triple(source.module, source.platform, source.platform.valuesDir(source.sourceSet, source.folder)) }, { it.second })
        val problems = mutableListOf<String>()
        filesByDir.keys.map { it.first to it.second }.distinct().forEach { (module, platform) ->
            val planned = ResourceGenerator.plan(catalog, module, platform, moduleSourceSets.getValue(module)).files.associateBy { it.relativeDir }
            filesByDir.filterKeys { it.first == module && it.second == platform }.forEach { (dirKey, files) ->
                val dir = dirKey.third
                val originalNamespaces = files.fold(emptyMap<String, String>()) { namespaces, file -> namespaces + file.namespaces }
                val plannedFile = planned[dir]
                val ignoreTools = toolsDiffer[module].orEmpty()
                val original = files.flatMap { it.elements }.map { it.withoutTools(ignoreTools, originalNamespaces) }
                val generated = plannedFile?.elements.orEmpty().map { it.withoutTools(ignoreTools, plannedFile?.namespaces.orEmpty()) }
                if (SemanticHash.of(generated, plannedFile?.namespaces.orEmpty()) != SemanticHash.of(original, originalNamespaces)) {
                    val originalNames = original.map { it.name }.toSet()
                    val generatedNames = generated.map { it.name }.toSet()
                    val lost = (originalNames - generatedNames).sorted()
                    // Markup and the other recorded-only findings are never generated, so they do not count as a change here.
                    val changed = original.filter { o ->
                        val comparable = o.copy(
                            hasMarkup = false,
                            itemAttributes = emptySet(),
                            invalidQuantities = emptyList(),
                            duplicateQuantities = emptySet(),
                            unknownChildren = emptyList(),
                        )
                        generated.any { it.name == o.name && it != comparable }
                    }.map { it.name }.sorted()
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

    /**
     * Blocking findings for the attribute namespaces of [element] in [file]; records the URI of every used prefix in
     * [namespaceUris]. Namespaces declared on the element itself and undeclared prefixes cannot be kept.
     */
    private fun checkAttributeNamespaces(
        source: ImportSource,
        file: XmlResourceFile,
        element: XmlResourceElement,
        namespaceUris: MutableMap<String, MutableSet<String>>,
    ): List<String> {
        val problems = mutableListOf<String>()
        for (name in element.attributes.keys) {
            val prefix = XmlNamespaces.prefixOf(name)
            when {
                name == "xmlns" || prefix == "xmlns" ->
                    problems += "${source.displayPath}: '${element.name}' declares the namespace '$name' on the element; " +
                        "the catalog keeps namespaces on <resources> only. Move the declaration there first"
                prefix == null || prefix == XmlNamespaces.XML_PREFIX -> Unit
                else -> {
                    // An undeclared prefix is recorded without a URI, so its attributes are left out of the catalog.
                    val uris = namespaceUris.getOrPut(prefix) { sortedSetOf() }
                    when (val uri = file.namespaces[prefix]) {
                        null -> problems += "${source.displayPath}: '${element.name}' uses the attribute '$name', but the prefix '$prefix' is not declared on <resources>"
                        else -> uris += uri
                    }
                }
            }
        }
        return problems
    }

    /**
     * [this] without its `tools:*` attributes if its name is in [names]; [namespaces] resolves the prefixes, with the
     * predefined `tools` prefix as fallback.
     */
    private fun XmlResourceElement.withoutTools(names: Set<String>, namespaces: Map<String, String>): XmlResourceElement {
        if (name !in names) return this
        return copy(
            attributes = attributes.filterKeys { attribute ->
                val prefix = XmlNamespaces.prefixOf(attribute) ?: return@filterKeys true
                (namespaces[prefix] ?: XmlNamespaces.PREDEFINED[prefix]) != XmlNamespaces.TOOLS_URI
            },
        )
    }

    /**
     * `formatted` and the other attributes of one element, compared across locales.
     *
     * @property attributes attributes outside the tools namespace, by qualified name as written.
     * @property tools attributes in the tools namespace ([XmlNamespaces.TOOLS_URI]), by qualified name as written.
     */
    private data class ElementAttributes(val formatted: Boolean, val attributes: Map<String, String>, val tools: Map<String, String> = emptyMap()) {

        /** [tools] by local name, so that `tools:ignore` and `t:ignore` bound to the same URI compare equal. */
        val toolsByLocalName: Map<String, String> get() = tools.mapKeys { it.key.substringAfter(':') }

        /** These attributes without the tools namespace; what must agree across locales. */
        fun withoutTools(): ElementAttributes = copy(tools = emptyMap())

        /** The tools attributes for a report, e.g. `tools:ignore="Typos"`, or `no tools:* attributes`. */
        fun toolsDisplay(): String = tools.entries.joinToString(" ") { (k, v) -> "$k=\"$v\"" }.ifEmpty { "no tools:* attributes" }

        override fun toString(): String =
            (listOfNotNull("formatted=\"false\"".takeUnless { formatted }) + (attributes + tools).toSortedMap().map { (k, v) -> "$k=\"$v\"" })
                .joinToString(" ").ifEmpty { "no attributes" }
    }

    /** Mutable accumulator for one key in one module. */
    private class Definition(val type: ResourceType, val sourceSet: String, val platform: ResourcePlatform) {
        val values: MutableMap<LocaleTag, ResourceValue> = linkedMapOf()
        val attributes: MutableMap<LocaleTag, ElementAttributes> = linkedMapOf()
        val folders: MutableMap<LocaleTag, String> = linkedMapOf()

        /** Where each locale's definition was found, as `folder/file`, e.g. `values-pt-rBR/strings.xml`. */
        val files: MutableMap<LocaleTag, String> = linkedMapOf()
        var translatable: Boolean = true

        /** The attributes of [defaultLocale], or of the first locale found if the default locale has none. */
        fun preferredAttributes(defaultLocale: LocaleTag): ElementAttributes =
            attributes[defaultLocale] ?: attributes.values.firstOrNull() ?: ElementAttributes(true, emptyMap())

        /** The folder [preferredAttributes] come from, e.g. `values`. */
        fun preferredFolder(defaultLocale: LocaleTag): String? = folders[defaultLocale] ?: folders.values.firstOrNull()

        /**
         * What makes two modules' definitions the same entry. tools:* attributes count only as the catalog keeps them
         * (those of [preferredAttributes]); a per-locale difference in them is reported, not kept.
         */
        fun signature(defaultLocale: LocaleTag): Any = listOf(
            type, translatable, values.toSortedMap(),
            attributes.mapValues { it.value.withoutTools() }.toSortedMap(), preferredAttributes(defaultLocale).tools,
        )
    }

    private fun ResourceValue.texts(): List<String> = when (this) {
        is ResourceValue.Text -> listOf(text)
        is ResourceValue.Plural -> forms.values.toList()
        is ResourceValue.StringArray -> items
    }
}
