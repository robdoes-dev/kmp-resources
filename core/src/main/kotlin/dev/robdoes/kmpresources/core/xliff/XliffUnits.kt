package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.PluralRules

/**
 * How catalog entries map to XLIFF 1.2 translation units, shared by [XliffExporter] and [XliffImporter] so that both
 * sides agree on unit keys and source texts.
 *
 * - A string is one `<trans-unit>` whose key (`id` and `resname`) is the catalog id, e.g. `save` or
 *   `:feature:auth/save`. XLIFF 1.2 defines `id` and `resname` as free text, so `:` and `/` are allowed as they are.
 * - A plural is a `<group restype="x-gettext-plurals">` with one unit per CLDR category, keyed `<id>[<category>]`
 *   (`items[one]`). The group structure follows the OASIS "XLIFF 1.2 Representation Guide for Gettext PO"
 *   (https://docs.oasis-open.org/xliff/v1.2/xliff-profile-po/xliff-profile-po-1.2.html, section on plurals), which
 *   Crowdin and Weblate read as plurals; the CLDR keyword replaces the gettext form index so that the key does not
 *   depend on a language's plural formula. On import a numeric index (`items[0]`) is accepted as well and mapped to the
 *   target language's categories in CLDR order.
 * - An array is a group with one unit per item, keyed `<id>[<index>]` (`colors[0]`).
 *
 * Catalog ids never contain `[`, so the suffix is unambiguous.
 */
public object XliffUnits {

    /** `restype` of the group that holds the forms of a plural (OASIS gettext representation guide). */
    public const val PLURAL_RESTYPE: String = "x-gettext-plurals"

    /** `restype` of the group that holds the items of a string array (user-defined value, `x-` prefix per spec). */
    public const val ARRAY_RESTYPE: String = "x-kmp-resources-string-array"

    private val SUFFIX = Regex("""^(.+)\[([a-z]+|\d+)]$""")

    /**
     * One unit to export.
     *
     * @property key the unit key, used as `id` and `resname`.
     * @property source the default-locale text.
     * @property target the existing translation, or `null` if there is none.
     */
    public data class Unit(val key: String, val source: String, val target: String?)

    /**
     * The units of [entry] for [targetLocale], or for a source-only template if [targetLocale] is `null`.
     * Empty if the entry has no default-locale value.
     */
    public fun of(entry: CatalogEntry, defaultLocale: LocaleTag, targetLocale: LocaleTag?): List<Unit> {
        val default = entry.values[defaultLocale] ?: return emptyList()
        val existing = targetLocale?.let { entry.values[it] }
        return when (default) {
            is ResourceValue.Text -> listOf(Unit(entry.id, default.text, (existing as? ResourceValue.Text)?.text))
            is ResourceValue.Plural -> {
                val existingForms = (existing as? ResourceValue.Plural)?.forms.orEmpty()
                val categories = if (targetLocale == null) {
                    PluralRules.requiredCategories(defaultLocale) + default.forms.keys
                } else {
                    PluralRules.requiredCategories(targetLocale) + existingForms.keys
                }
                categories.sortedBy { it.ordinal }.mapNotNull { category ->
                    pluralSource(default, category)?.let { Unit(pluralKey(entry.id, category), it, existingForms[category]) }
                }
            }
            is ResourceValue.StringArray -> {
                val existingItems = (existing as? ResourceValue.StringArray)?.items.orEmpty()
                default.items.mapIndexed { index, item -> Unit(arrayKey(entry.id, index), item, existingItems.getOrNull(index)) }
            }
        }
    }

    /**
     * The source text of the plural form [category]: the default-locale form, or the default `other` form for
     * categories the default language does not use (as the gettext guide uses `msgid_plural` for extra forms).
     */
    internal fun pluralSource(default: ResourceValue.Plural, category: PluralCategory): String? =
        default.forms[category] ?: default.forms[PluralCategory.OTHER]

    /** Key of the plural form [category] of entry [id], e.g. `items[one]`. */
    public fun pluralKey(id: String, category: PluralCategory): String = "$id[${category.yamlName}]"

    /** Key of item [index] of array entry [id], e.g. `colors[0]`. */
    public fun arrayKey(id: String, index: Int): String = "$id[$index]"

    /**
     * Where an imported unit belongs.
     *
     * @property entryId the catalog id.
     * @property suffix the bracketed part (`one`, `0`), or `null` for a string unit.
     */
    public data class Address(val entryId: String, val suffix: String?)

    /** Splits a unit key into catalog id and optional suffix; ids are looked up by the caller. */
    public fun parse(key: String): Address {
        val match = SUFFIX.matchEntire(key) ?: return Address(key, null)
        return Address(match.groupValues[1], match.groupValues[2])
    }

    /**
     * The plural category addressed by [suffix] for [locale]: a CLDR keyword, or a 0-based index into the
     * categories [locale] uses (CLDR order). `null` if neither applies.
     */
    internal fun pluralCategory(suffix: String, locale: LocaleTag): PluralCategory? {
        PluralCategory.fromYamlName(suffix)?.let { return it }
        val index = suffix.toIntOrNull() ?: return null
        return PluralRules.requiredCategories(locale).sortedBy { it.ordinal }.getOrNull(index)
    }

    /** Whether [type] is exported as a group of units. */
    internal fun isGrouped(type: ResourceType): Boolean = type != ResourceType.STRING
}
