package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator

/**
 * Options of [XliffImporter.import].
 *
 * @property locale the locale the translations belong to; `null` takes the file's `target-language`.
 * @property addLocale add the locale to the catalog if it is not declared yet; otherwise an unknown locale is an error.
 * @property acceptIdentical also apply every target that equals its source text without a confirming state (see
 *   [XliffImportReport.identicalToSource]), for texts that really are the same in both languages ("OK", brand names).
 * @property acceptIdenticalIds apply such targets only for these ids. An id is a unit key exactly as the file's
 *   `resname` (or `id`) carries it, e.g. `ok_button`, `:feature:auth/brand_name` or `items[one]`; the id of a plural
 *   or array entry (`items`) also covers all of its units. There is no matching by bare name: `brand_name` does not
 *   match `:feature:auth/brand_name`. Ids that match no unit in the file are reported in
 *   [XliffImportReport.unknownAcceptIds]. Ignored when [acceptIdentical] is set.
 */
public data class XliffImportOptions(
    val locale: LocaleTag? = null,
    val addLocale: Boolean = false,
    val acceptIdentical: Boolean = false,
    val acceptIdenticalIds: Set<String> = emptySet(),
) {
    /** Whether a unit with [key] whose target equals its source is applied without a confirming state. */
    internal fun acceptsIdentical(key: String): Boolean = acceptIdentical || key in acceptIdenticalIds ||
        XliffUnits.parse(key).let { it.suffix != null && it.entryId in acceptIdenticalIds }
}

/**
 * What an import would change, per entry id unless noted otherwise.
 *
 * @property added entries that get a translation for the locale for the first time.
 * @property changed entries whose translation changes.
 * @property unchanged entries whose translation stays the same.
 * @property untranslated unit keys with an empty or missing `<target>`, or whose `state` says the text is not translated
 *   yet (`new`, `needs-translation`, `needs-l10n`; see [XliffTargetState]); they never change a translation.
 * @property unknownIds unit keys that match no catalog entry, plural form or array item.
 * @property sourceChanged entries whose `<source>` differs from the current default-locale text, i.e. the text
 *   changed after the export; not applied, the translation must be checked first.
 * @property formatMismatches entries whose translation uses other format arguments than the default locale
 *   (reported by [CatalogValidator]); not applied.
 * @property notTranslatable entries marked `translatable: false` that have a target in the file; not applied.
 * @property incomplete arrays whose items are not all translated (neither in the file nor in the catalog); not applied.
 * @property unsupportedMarkup entries whose target uses inline codes (`<x/>`, `<bx/>`, `<ex/>`) that cannot be turned
 *   back into text; not applied.
 * @property duplicateUnits unit keys that occur more than once; only the first occurrence is used.
 * @property needsReview unit keys whose target is marked as translated but not reviewed (`needs-review-translation`,
 *   `needs-review-l10n`); applied, listed so the user can check them.
 * @property identicalToSource unit keys whose target equals the source text without a confirming state
 *   (`translated`, `final`, `signed-off` or `approved="yes"`); probably filled with the source by the tool, not
 *   applied unless [XliffImportOptions.acceptIdentical] is set or the unit is listed in
 *   [XliffImportOptions.acceptIdenticalIds].
 * @property localeAdded whether the locale is added to the catalog.
 * @property acceptedIdentical unit keys whose target equals the source without a confirming state and that were
 *   accepted because of [XliffImportOptions.acceptIdentical] or [XliffImportOptions.acceptIdenticalIds]; they still go
 *   through every other check (source changed, format arguments, ...).
 * @property acceptedAllIdentical whether [XliffImportOptions.acceptIdentical] accepted every such target.
 * @property unknownAcceptIds ids of [XliffImportOptions.acceptIdenticalIds] that match no unit in the file.
 */
public data class XliffImportReport(
    val added: List<String> = emptyList(),
    val changed: List<String> = emptyList(),
    val unchanged: List<String> = emptyList(),
    val untranslated: List<String> = emptyList(),
    val unknownIds: List<String> = emptyList(),
    val sourceChanged: List<String> = emptyList(),
    val formatMismatches: List<String> = emptyList(),
    val notTranslatable: List<String> = emptyList(),
    val incomplete: List<String> = emptyList(),
    val unsupportedMarkup: List<String> = emptyList(),
    val duplicateUnits: List<String> = emptyList(),
    val needsReview: List<String> = emptyList(),
    val identicalToSource: List<String> = emptyList(),
    val localeAdded: Boolean = false,
    val acceptedIdentical: List<String> = emptyList(),
    val acceptedAllIdentical: Boolean = false,
    val unknownAcceptIds: List<String> = emptyList(),
) {
    /** Whether applying the import changes the catalog. */
    val hasChanges: Boolean get() = added.isNotEmpty() || changed.isNotEmpty() || localeAdded

    /** Entries or units that were found but not applied. */
    val skippedCount: Int
        get() = unknownIds.size + sourceChanged.size + formatMismatches.size + notTranslatable.size + incomplete.size + unsupportedMarkup.size +
            identicalToSource.size
}

/**
 * Result of [XliffImporter.import].
 *
 * @property catalog the catalog with all accepted translations applied; equal to the input if nothing changes.
 * @property locale the locale the translations were imported into.
 * @property report what changed and what was skipped.
 */
public data class XliffImportResult(val catalog: Catalog, val locale: LocaleTag, val report: XliffImportReport)

/**
 * Merges the targets of an XLIFF 1.2 document (as written by [XliffExporter] and returned by a translation tool) into
 * the catalog.
 *
 * Only translations of one non-default locale are changed; ids, metadata and the default locale are never touched.
 * Units are matched by `resname`, falling back to `id` (see [XliffUnit.key] and [XliffUnits]). An empty target is
 * "not translated yet" and never deletes a translation; so is a target whose XLIFF 1.2 `state` says the text is not
 * translated yet, and a target that equals its source without a confirming state is held back as probably filled by
 * the tool (see [XliffTargetState] for the mapping of every state value). These rules apply per unit, so per plural
 * form and per array item. A plural keeps forms the file does not contain, an array takes missing items from the
 * existing translation. Entries are skipped (and reported) when their source text changed
 * since the export, their format arguments do not match the default locale, or they are not translatable.
 *
 * Stateless and thread-safe.
 */
public object XliffImporter {

    /**
     * Plans the import of [document] into [catalog].
     *
     * @throws XliffException if the locale is missing, is the default locale, is not declared in the catalog (and
     *   [XliffImportOptions.addLocale] is not set), differs between `<file>` elements, or the file's source language
     *   is another language than the catalog's default locale.
     */
    public fun import(catalog: Catalog, document: XliffDocument, options: XliffImportOptions = XliffImportOptions()): XliffImportResult {
        val locale = resolveLocale(catalog, document, options)
        document.files.forEach { file ->
            val source = LocaleTag.parseOrNull(file.sourceLanguage)
            if (source == null || source.language != catalog.defaultLocale.language) {
                throw XliffException(
                    "The file's source-language '${file.sourceLanguage}' does not match the catalog's default locale '${catalog.defaultLocale}'",
                )
            }
        }
        val localeAdded = locale !in catalog.locales
        if (localeAdded && !options.addLocale) {
            throw XliffException("Locale '$locale' is not declared in the catalog (locales: ${catalog.locales.joinToString()}). Use --add-locale to add it.")
        }

        val seen = mutableSetOf<String>()
        val duplicates = mutableListOf<String>()
        val untranslated = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        val identical = mutableListOf<String>()
        val acceptedIdentical = mutableListOf<String>()
        // Units with a usable target, grouped by entry id, with their parsed suffix.
        val byEntry = linkedMapOf<String, MutableList<Pair<String?, XliffUnit>>>()
        document.files.flatMap { it.units }.forEach { unit ->
            if (!seen.add(unit.key)) {
                duplicates += unit.key
                return@forEach
            }
            val address = resolve(catalog, unit.key, locale)
            val state = XliffTargetState.of(unit)
            when {
                address == null -> unknown += unit.key
                unit.target.isNullOrEmpty() || state == XliffTargetState.NOT_TRANSLATED -> if (unit.translate) untranslated += unit.key
                // Tools fill untranslated units with the source text (Crowdin does by default); only a confirming state
                // or the user's --accept-identical(-ids) makes such a target a translation. Inline codes that cannot be restored
                // are not part of the compared text, so those units are left to the unsupported-markup report.
                unit.target == unit.source && unit.unsupportedMarkup.isEmpty() && state != XliffTargetState.CONFIRMED -> {
                    if (options.acceptsIdentical(unit.key)) {
                        acceptedIdentical += unit.key
                        byEntry.getOrPut(address.entryId) { mutableListOf() } += address.suffix to unit
                    } else {
                        identical += unit.key
                    }
                }
                else -> byEntry.getOrPut(address.entryId) { mutableListOf() } += address.suffix to unit
            }
        }
        // A listed id that matches no unit is most likely a typo; report it instead of ignoring it.
        val unitKeys = document.files.flatMap { it.units }.map { it.key }
        val unknownAcceptIds = if (options.acceptIdentical) {
            emptyList()
        } else {
            options.acceptIdenticalIds.filter { id -> unitKeys.none { it == id || XliffUnits.parse(it).let { a -> a.suffix != null && a.entryId == id } } }
        }

        val added = mutableListOf<String>()
        val changed = mutableListOf<String>()
        val unchanged = mutableListOf<String>()
        val sourceChanged = mutableListOf<String>()
        val formatMismatches = mutableListOf<String>()
        val notTranslatable = mutableListOf<String>()
        val incomplete = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        val needsReview = mutableListOf<String>()
        val newValues = linkedMapOf<String, ResourceValue>()

        byEntry.forEach { (id, units) ->
            val entry = catalog.entries.getValue(id)
            val default = entry.values.getValue(catalog.defaultLocale)
            when {
                !entry.translatable -> notTranslatable += id
                units.any { it.second.unsupportedMarkup.isNotEmpty() } ->
                    unsupported += "$id (${units.flatMap { it.second.unsupportedMarkup }.distinct().joinToString()})"
                else -> {
                    val stale = units.filter { (suffix, unit) -> expectedSource(default, suffix, locale) != unit.source }
                    if (stale.isNotEmpty()) {
                        sourceChanged += stale.joinToString { (suffix, unit) ->
                            "${unit.key}: exported \"${unit.source}\", now \"${expectedSource(default, suffix, locale)}\""
                        }
                        return@forEach
                    }
                    val value = merge(default, entry.values[locale], units, locale)
                    when {
                        value == null -> incomplete += id
                        else -> {
                            val mismatch = formatMismatch(catalog, entry, locale, value)
                            when {
                                mismatch != null -> formatMismatches += mismatch
                                entry.values[locale] == null -> { added += id; newValues[id] = value }
                                entry.values[locale] != value -> { changed += id; newValues[id] = value }
                                else -> unchanged += id
                            }
                            if (mismatch == null) {
                                needsReview += units.map { it.second }.filter { XliffTargetState.of(it) == XliffTargetState.NEEDS_REVIEW }.map { it.key }
                            }
                        }
                    }
                }
            }
        }

        val updatedEntries = catalog.entries.mapValues { (id, entry) ->
            newValues[id]?.let { entry.copy(values = entry.values + (locale to it)) } ?: entry
        }
        val updated = catalog.copy(
            locales = if (localeAdded) catalog.locales + locale else catalog.locales,
            entries = updatedEntries,
        )
        val report = XliffImportReport(
            added = added, changed = changed, unchanged = unchanged, untranslated = untranslated, unknownIds = unknown,
            sourceChanged = sourceChanged, formatMismatches = formatMismatches, notTranslatable = notTranslatable,
            incomplete = incomplete, unsupportedMarkup = unsupported, duplicateUnits = duplicates, needsReview = needsReview,
            identicalToSource = identical, acceptedIdentical = acceptedIdentical, acceptedAllIdentical = options.acceptIdentical,
            unknownAcceptIds = unknownAcceptIds, localeAdded = localeAdded,
        )
        return XliffImportResult(if (report.hasChanges) updated else catalog, locale, report)
    }

    private fun resolveLocale(catalog: Catalog, document: XliffDocument, options: XliffImportOptions): LocaleTag {
        val locale = options.locale ?: run {
            val raw = document.files.mapNotNull { it.targetLanguage }.distinct()
            when {
                raw.isEmpty() -> throw XliffException("The file has no target-language; pass the locale explicitly (--locale=de)")
                raw.size > 1 -> throw XliffException("The file contains several target languages (${raw.joinToString()}); import one language per file")
                else -> LocaleTag.parseOrNull(raw.single())
                    ?: throw XliffException("target-language '${raw.single()}' is not a valid BCP 47 tag; pass the locale explicitly (--locale=de)")
            }
        }
        if (locale == catalog.defaultLocale) {
            throw XliffException("'$locale' is the catalog's default locale; translations never change the default locale")
        }
        return locale
    }

    /** The entry and suffix [key] addresses, or `null` if it matches nothing in the catalog. */
    private fun resolve(catalog: Catalog, key: String, locale: LocaleTag): XliffUnits.Address? {
        catalog.entries[key]?.let { entry ->
            return if (entry.values[catalog.defaultLocale] is ResourceValue.Text) XliffUnits.Address(key, null) else null
        }
        val address = XliffUnits.parse(key)
        val suffix = address.suffix ?: return null
        val entry = catalog.entries[address.entryId] ?: return null
        return when (val default = entry.values[catalog.defaultLocale]) {
            is ResourceValue.Plural -> address.takeIf { XliffUnits.pluralCategory(suffix, locale) != null }
            is ResourceValue.StringArray -> address.takeIf { suffix.toIntOrNull()?.let { it < default.items.size } == true }
            else -> null
        }
    }

    /** The source text the exporter writes for the unit with [suffix]; see [XliffUnits.of]. */
    private fun expectedSource(default: ResourceValue, suffix: String?, locale: LocaleTag): String? = when (default) {
        is ResourceValue.Text -> default.text
        is ResourceValue.Plural -> suffix?.let { XliffUnits.pluralCategory(it, locale) }?.let { XliffUnits.pluralSource(default, it) }
        is ResourceValue.StringArray -> suffix?.toIntOrNull()?.let { default.items.getOrNull(it) }
    }

    /** The new value for the locale, or `null` for an array that would still miss items. */
    private fun merge(default: ResourceValue, existing: ResourceValue?, units: List<Pair<String?, XliffUnit>>, locale: LocaleTag): ResourceValue? =
        when (default) {
            is ResourceValue.Text -> ResourceValue.Text(units.single().second.target!!)
            is ResourceValue.Plural -> {
                val forms = (existing as? ResourceValue.Plural)?.forms.orEmpty().toMutableMap()
                units.forEach { (suffix, unit) -> forms[XliffUnits.pluralCategory(suffix!!, locale)!!] = unit.target!! }
                ResourceValue.Plural(forms.toList().sortedBy { it.first.ordinal }.toMap())
            }
            is ResourceValue.StringArray -> {
                val existingItems = (existing as? ResourceValue.StringArray)?.items.orEmpty()
                val imported = units.associate { (suffix, unit) -> suffix!!.toInt() to unit.target!! }
                val items = default.items.indices.map { imported[it] ?: existingItems.getOrNull(it) }
                if (items.any { it == null }) null else ResourceValue.StringArray(items.map { it!! })
            }
        }

    /** The validator's format-argument error for [value], checked against the default locale only. */
    private fun formatMismatch(catalog: Catalog, entry: CatalogEntry, locale: LocaleTag, value: ResourceValue): String? {
        val probe = catalog.copy(
            locales = listOf(catalog.defaultLocale, locale),
            entries = mapOf(entry.id to entry.copy(values = mapOf(catalog.defaultLocale to entry.values.getValue(catalog.defaultLocale), locale to value))),
        )
        return CatalogValidator().validate(probe)
            .firstOrNull { it.code == CatalogValidator.Codes.FORMAT_MISMATCH }
            ?.message
    }
}
