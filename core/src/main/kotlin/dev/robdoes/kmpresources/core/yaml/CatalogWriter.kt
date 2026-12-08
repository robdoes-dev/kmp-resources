package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ResourceValue

/**
 * Serializes a [Catalog] into YAML files.
 *
 * The output is fully deterministic so that diffs and merges stay minimal:
 * - entries are sorted by key, modules by path, locales in the order of [Catalog.locales],
 *   plural forms in CLDR order,
 * - fields always appear in the same order,
 * - every text is written as a double-quoted scalar, so no YAML type coercion (`yes`, `null`, `1.0`) can
 *   change a translation,
 * - line endings are `\n`, and the file ends with a newline.
 *
 * Writing and parsing again with [CatalogParser] yields an equal [Catalog] (round-trip safe).
 * The writer is stateless and thread-safe.
 *
 * @property fileNames naming rules for the produced files.
 */
public class CatalogWriter(private val fileNames: CatalogFileNames = CatalogFileNames()) {

    /**
     * Renders a catalog that has **no files yet** in its initial layout (see [CatalogLayout.initial]). To rewrite an
     * existing catalog, pass `CatalogLayout.resolve(catalog, existingLayout)` to the overload with a layout, so that
     * `layout: auto` keeps the layout on disk.
     */
    public fun write(catalog: Catalog): Map<String, String> = write(catalog, CatalogLayout.initial(catalog))

    /**
     * Renders [catalog] in the given [layout].
     *
     * @return file name → content. In [CatalogLayout.SPLIT] there is one file per non-default locale, even if it
     *   has no translations yet, so that translators and translation tools find a place to add them.
     */
    public fun write(catalog: Catalog, layout: CatalogLayout): Map<String, String> {
        val files = linkedMapOf<String, String>()
        files[fileNames.baseFileName] = writeBase(catalog, layout)
        if (layout == CatalogLayout.SPLIT) {
            catalog.locales.filter { it != catalog.defaultLocale }.forEach { locale ->
                files[fileNames.localeFileName(locale)] = writeLocaleFile(catalog, locale)
            }
        }
        return files
    }

    private fun writeBase(catalog: Catalog, layout: CatalogLayout): String = buildString {
        appendLine(BASE_HEADER)
        appendLine("schemaVersion: ${catalog.schemaVersion}")
        appendLine("defaultLocale: ${catalog.defaultLocale}")
        appendLine("locales:")
        catalog.locales.forEach { appendLine("  - $it") }
        appendLine("settings:")
        appendLine("  layout: ${catalog.settings.layout.yamlName}")
        appendLine("  splitThreshold:")
        appendLine("    maxEntries: ${catalog.settings.splitThreshold.maxEntries}")
        appendLine("    maxLocales: ${catalog.settings.splitThreshold.maxLocales}")
        appendLine("  defaultFileName: ${quote(catalog.settings.defaultFileName)}")
        // Only written when set: catalogs that do not use it stay readable by plugin versions without the setting.
        if (catalog.settings.composeResourcesOutput != ComposeResourcesOutput.SOURCE) {
            appendLine("  composeResourcesOutput: ${catalog.settings.composeResourcesOutput.yamlName}")
        }
        if (catalog.xmlNamespaces.isNotEmpty()) {
            appendLine("xmlNamespaces:")
            catalog.xmlNamespaces.toSortedMap().forEach { (prefix, uri) -> appendLine("  ${quote(prefix)}: ${quote(uri)}") }
        }
        if (catalog.entries.isEmpty()) {
            appendLine("strings: {}")
            return@buildString
        }
        appendLine("strings:")
        catalog.entries.values.sortedBy { it.id }.forEach { entry ->
            appendEntry(entry, catalog, layout)
        }
    }

    private fun StringBuilder.appendEntry(entry: CatalogEntry, catalog: Catalog, layout: CatalogLayout) {
        appendLine("  ${yamlKey(entry.id)}:")
        appendLine("    type: ${entry.type.yamlName}")
        if (entry.name != EntryIds.defaultName(entry.id)) appendLine("    name: ${quote(entry.name)}")
        entry.context?.let { appendLine("    context: ${quote(it)}") }
        if (!entry.translatable) appendLine("    translatable: false")
        if (!entry.formatted) appendLine("    formatted: false")
        entry.sourceSet?.let { appendLine("    sourceSet: ${quote(it)}") }
        if (entry.xmlComment) appendLine("    xmlComment: true")
        if (entry.xmlAttributes.isNotEmpty()) {
            appendLine("    xmlAttributes:")
            entry.xmlAttributes.toSortedMap().forEach { (name, value) -> appendLine("      ${quote(name)}: ${quote(value)}") }
        }
        entry.resolution?.let { appendLine("    resolution: ${it.yamlName}") }
        if (entry.duplicates.isNotEmpty()) {
            appendLine("    duplicates:")
            entry.duplicates.sorted().distinct().forEach { appendLine("      - ${quote(it)}") }
        }
        if (entry.modules.isEmpty()) {
            appendLine("    modules: []")
        } else {
            appendLine("    modules:")
            entry.modules.sorted().distinct().forEach { appendLine("      - ${quote(it.value)}") }
        }
        val locales = when (layout) {
            CatalogLayout.INLINE -> orderedLocales(entry, catalog)
            CatalogLayout.SPLIT -> listOf(catalog.defaultLocale).filter { it in entry.values }
        }
        if (locales.isEmpty()) {
            appendLine("    values: {}")
            return
        }
        appendLine("    values:")
        locales.forEach { locale -> appendValue("      ", locale.value, entry.values.getValue(locale)) }
    }

    private fun writeLocaleFile(catalog: Catalog, locale: LocaleTag): String = buildString {
        appendLine(localeHeader(locale))
        val entries = catalog.entries.values.filter { locale in it.values }.sortedBy { it.id }
        if (entries.isEmpty()) {
            appendLine("strings: {}")
            return@buildString
        }
        appendLine("strings:")
        entries.forEach { entry -> appendValue("  ", yamlKey(entry.id), entry.values.getValue(locale)) }
    }

    /** Appends `name: value` for any [ResourceValue] shape at the given [indent]. */
    private fun StringBuilder.appendValue(indent: String, name: String, value: ResourceValue) {
        when (value) {
            is ResourceValue.Text -> appendLine("$indent$name: ${quote(value.text)}")
            is ResourceValue.Plural -> {
                appendLine("$indent$name:")
                value.forms.entries.sortedBy { it.key.ordinal }.forEach { (category, text) ->
                    appendLine("$indent  ${category.yamlName}: ${quote(text)}")
                }
            }
            is ResourceValue.StringArray -> {
                if (value.items.isEmpty()) {
                    appendLine("$indent$name: []")
                } else {
                    appendLine("$indent$name:")
                    value.items.forEach { appendLine("$indent  - ${quote(it)}") }
                }
            }
        }
    }

    /** Locales of [entry] in catalog order; values for undeclared locales cannot exist after parsing. */
    private fun orderedLocales(entry: CatalogEntry, catalog: Catalog): List<LocaleTag> =
        catalog.locales.filter { it in entry.values } + entry.values.keys.filter { it !in catalog.locales }.sorted()

    /** Plain resource names are written as-is; module-qualified ids contain `:` and `/` and are quoted. */
    private fun yamlKey(id: String): String = if (EntryIds.isValidName(id)) id else quote(id)

    private fun localeHeader(locale: LocaleTag): String =
        "# KMP Resources – translations for '$locale'. Edit via the KMP Resources IDE plugin; keys are defined in ${fileNames.baseFileName}."

    public companion object {
        private const val BASE_HEADER =
            "# KMP Resources catalog – single source of truth for string resources. Edit via the KMP Resources IDE plugin."

        /**
         * Quotes [text] as a YAML double-quoted scalar. Escapes backslash, double quote and all control characters;
         * all other characters (including non-ASCII) are written as-is in UTF-8.
         */
        public fun quote(text: String): String = buildString(text.length + 2) {
            append('"')
            for (c in text) {
                when {
                    c == '\\' -> append("\\\\")
                    c == '"' -> append("\\\"")
                    c == '\n' -> append("\\n")
                    c == '\t' -> append("\\t")
                    c == '\r' -> append("\\r")
                    c.code < 0x20 || c.code == 0x7F || c == '\u0085' || c == ' ' || c == ' ' ->
                        append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else -> append(c)
                }
            }
            append('"')
        }
    }
}
