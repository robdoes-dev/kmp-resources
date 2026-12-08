package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.PluralRules

/**
 * Options of [XliffExporter.export].
 *
 * @property untranslatedOnly only export translatable entries whose translation is missing or incomplete (a plural
 *   without a form the target language needs, an array with fewer items than the default locale).
 * @property original value of the `original` attribute of `<file>`, usually the catalog file name.
 */
public data class XliffExportOptions(
    val untranslatedOnly: Boolean = false,
    val original: String = "kmp-resources.yml",
)

/**
 * Writes the catalog as an XLIFF 1.2 document (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html) for
 * translation platforms and agencies.
 *
 * - `source-language` is the catalog's default locale, `target-language` the exported locale.
 * - Every unit carries the default-locale text as `<source>` and the existing translation as `<target state="translated">`,
 *   on a `trans-unit` with `approved="yes"`, or an empty `<target state="needs-translation"/>` if there is none (Weblate counts a unit without `state` as
 *   translated as soon as a `<target>` exists).
 * - The entry `context` becomes a `<note>` on every unit of the entry; `translatable: false` entries are exported with `translate="no"` and
 *   without a target, so translators see them but tools do not ask for a translation.
 * - Texts are plain text: placeholders such as `%1$s` stay literal, nothing is wrapped in `<x/>`/`<ph>`.
 *   Every unit has `xml:space="preserve"`.
 * - The unit layout is described in [XliffUnits].
 *
 * The output is deterministic (entries sorted by id). Stateless and thread-safe.
 */
public object XliffExporter {

    /** Namespace of XLIFF 1.2. */
    public const val NAMESPACE: String = "urn:oasis:names:tc:xliff:document:1.2"

    /**
     * Renders the XLIFF document for [targetLocale], or a source-only template (no `target-language`, no `<target>`)
     * if [targetLocale] is `null`.
     *
     * @throws IllegalArgumentException if [targetLocale] is the default locale, or a text contains a control
     *   character XML 1.0 cannot represent.
     */
    public fun export(catalog: Catalog, targetLocale: LocaleTag?, options: XliffExportOptions = XliffExportOptions()): String {
        require(targetLocale != catalog.defaultLocale) {
            "'$targetLocale' is the default locale (the source language) and cannot be exported as a translation"
        }
        val entries = catalog.entries.values.sortedBy { it.id }.filter { entry ->
            catalog.defaultLocale in entry.values &&
                (!options.untranslatedOnly || (targetLocale != null && entry.translatable && needsTranslation(entry, catalog.defaultLocale, targetLocale)))
        }
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<xliff version="1.2" xmlns="$NAMESPACE">""")
            append("""  <file original="${attr(options.original)}" datatype="plaintext" source-language="${catalog.defaultLocale}"""")
            if (targetLocale != null) append(""" target-language="$targetLocale"""")
            appendLine(">")
            appendLine("""    <header>""")
            appendLine("""      <tool tool-id="$TOOL_ID" tool-name="KMP Resources"/>""")
            appendLine("""    </header>""")
            appendLine("""    <body>""")
            entries.forEach { entry -> appendEntry(entry, catalog.defaultLocale, targetLocale) }
            appendLine("""    </body>""")
            appendLine("""  </file>""")
            appendLine("""</xliff>""")
        }
    }

    /** Whether [entry] has no complete translation for [locale]. */
    internal fun needsTranslation(entry: CatalogEntry, defaultLocale: LocaleTag, locale: LocaleTag): Boolean {
        val value = entry.values[locale] ?: return true
        val default = entry.values[defaultLocale]
        return when (value) {
            is ResourceValue.Text -> false
            is ResourceValue.Plural -> !value.forms.keys.containsAll(PluralRules.requiredCategories(locale))
            is ResourceValue.StringArray -> value.items.size < ((default as? ResourceValue.StringArray)?.items?.size ?: 0)
        }
    }

    private fun StringBuilder.appendEntry(entry: CatalogEntry, defaultLocale: LocaleTag, targetLocale: LocaleTag?) {
        val units = XliffUnits.of(entry, defaultLocale, targetLocale)
        val withTarget = targetLocale != null && entry.translatable
        val translate = if (entry.translatable) "" else """ translate="no""""
        if (XliffUnits.isGrouped(entry.type)) {
            val restype = if (entry.type == ResourceType.PLURAL) XliffUnits.PLURAL_RESTYPE else XliffUnits.ARRAY_RESTYPE
            appendLine("""      <group id="${attr(entry.id)}" resname="${attr(entry.id)}" restype="$restype"$translate>""")
            units.forEach { appendUnit("        ", it, withTarget, translate, entry.context, entry.id) }
            appendLine("""      </group>""")
        } else {
            units.forEach { appendUnit("      ", it, withTarget, translate, entry.context, entry.id) }
        }
    }

    private fun StringBuilder.appendUnit(indent: String, unit: XliffUnits.Unit, withTarget: Boolean, translate: String, note: String?, entryId: String) {
        // approved="yes" marks an existing translation as final; translate-toolkit (Weblate, Pootle) otherwise treats a
        // filled target as fuzzy (XLIFF 1.2 spec, trans-unit attribute "approved").
        val approved = if (withTarget && unit.target != null) """ approved="yes"""" else ""
        appendLine("""$indent<trans-unit id="${attr(unit.key)}" resname="${attr(unit.key)}" xml:space="preserve"$translate$approved>""")
        appendLine("$indent  <source>${text(unit.source, entryId)}</source>")
        if (withTarget) {
            if (unit.target == null) {
                appendLine("""$indent  <target state="needs-translation"></target>""")
            } else {
                appendLine("""$indent  <target state="translated">${text(unit.target, entryId)}</target>""")
            }
        }
        note?.let { appendLine("$indent  <note>${text(it, entryId)}</note>") }
        appendLine("$indent</trans-unit>")
    }

    /** Escapes element content; CR becomes a character reference because XML parsers normalize a literal CR to LF. */
    private fun text(value: String, entryId: String): String = buildString(value.length) {
        for (c in value) {
            when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '\r' -> append("&#13;")
                c == '\n' || c == '\t' -> append(c)
                c.code < 0x20 || c == '￾' || c == '￿' -> throw IllegalArgumentException(
                    "'$entryId' contains the control character U+${c.code.toString(16).padStart(4, '0').uppercase()}, which XML 1.0 cannot represent",
                )
                else -> append(c)
            }
        }
    }

    /** Escapes an attribute value (ids and file names never contain control characters). */
    private fun attr(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")

    /** `tool-id` written to the header. */
    public const val TOOL_ID: String = "kmp-resources"
}
