package dev.robdoes.kmpresources.catalog.edit

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.XmlNamespaces
import dev.robdoes.kmpresources.core.xml.XmlResourceFile

/**
 * Turns the hand edits of one generated XML file into catalog changes ("apply manual changes to the catalog").
 *
 * The file is compared with the catalog entries that are generated into it (same module, locale and source set):
 * - a changed value updates the entry's value for that locale,
 * - a changed `formatted="false"` or other attribute (e.g. `tools:ignore`) updates the entry's `formatted` /
 *   `xmlAttributes`; these apply to every locale, as the generator writes them into every locale,
 * - a new element becomes a new module-qualified entry, with its attributes,
 * - a removed element removes the translation (other locales) or, in the default locale, removes the module from
 *   the entry; an entry without modules is deleted,
 * - namespace declarations for prefixed attributes that were added, changed or are no longer used update the
 *   catalog's `xmlNamespaces` ([namespaceChanges]).
 */
internal object ManualEdits {

    /** What happens to one entry. */
    enum class Kind { CHANGED, ADDED, RENAMED, TRANSLATION_REMOVED, REMOVED_FROM_MODULE, DELETED }

    /**
     * One catalog change.
     *
     * @property otherModules modules besides the edited one that also get the change (shared entries).
     * @property attributes attribute differences between [before] and [after], for the preview.
     */
    data class Change(
        val kind: Kind,
        val name: String,
        val before: CatalogEntry?,
        val after: CatalogEntry?,
        val otherModules: List<ModulePath>,
        val attributes: List<AttributeChange> = emptyList(),
    )

    /**
     * An added ([before] `null`), removed ([after] `null`) or changed attribute of an element, by its qualified name.
     * `formatted="false"` is reported as attribute `formatted` with value `false`.
     */
    data class AttributeChange(val name: String, val before: String?, val after: String?)

    /**
     * A namespace declaration of the catalog (`xmlNamespaces`) to add ([before] `null`), change or remove ([after]
     * `null`). [before] is the catalog's current value, so a stale change can be detected.
     */
    data class NamespaceChange(val prefix: String, val before: String?, val after: String?)

    /** The locale of the `values*` folder [folder] for [platform], or `null` if the catalog has no such locale. */
    fun localeOf(catalog: Catalog, platform: ResourcePlatform, folder: String): LocaleTag? =
        catalog.locales.firstOrNull { platform.valuesFolder(it, isDefault = it == catalog.defaultLocale) == folder }

    /**
     * @param sourceSet the source set directory the file is in (e.g. `commonMain`).
     */
    fun compute(catalog: Catalog, module: ModulePath, sourceSet: String, locale: LocaleTag, file: XmlResourceFile): List<Change> {
        val isDefault = locale == catalog.defaultLocale
        // The entries the generator writes into this very file.
        val generated = generatedEntries(catalog, module, sourceSet, locale)
        val inModule = catalog.entries.values.filter { module in it.modules }.associateBy { it.name }
        val inFile = file.elements.associateBy { it.name }
        val changes = mutableListOf<Change>()

        for (element in file.elements) {
            val entry = inModule[element.name]
            when {
                entry == null -> {
                    val added = CatalogEntry(
                        id = EntryIds.qualified(module, element.name), type = element.type, modules = listOf(module),
                        values = mapOf(locale to element.value), name = element.name, translatable = element.translatable,
                        formatted = element.formatted, xmlAttributes = element.attributes,
                    )
                    changes += Change(Kind.ADDED, element.name, null, added, emptyList(), attributeChanges(null, added))
                }
                entry.type != element.type -> Unit // a changed element type cannot be expressed; left to the user
                else -> {
                    val after = entry.copy(
                        values = entry.values + (locale to element.value),
                        formatted = element.formatted,
                        xmlAttributes = element.attributes,
                    )
                    if (after != entry) changes += Change(Kind.CHANGED, entry.name, entry, after, entry.modules - module, attributeChanges(entry, after))
                }
            }
        }
        for (entry in generated) {
            if (entry.name in inFile) continue
            changes += when {
                !isDefault -> Change(Kind.TRANSLATION_REMOVED, entry.name, entry, entry.copy(values = entry.values - locale), entry.modules - module)
                entry.modules.size > 1 -> Change(Kind.REMOVED_FROM_MODULE, entry.name, entry, entry.copy(modules = entry.modules - module), emptyList())
                else -> Change(Kind.DELETED, entry.name, entry, null, emptyList())
            }
        }
        return pairRenames(changes, locale).sortedBy { it.name }
    }

    /**
     * Pairs a removed entry with a new element of the same type and value in [locale] into one rename. Only pairs
     * that are unambiguous on both sides are joined; entries shared with other modules are never renamed from here.
     */
    private fun pairRenames(changes: List<Change>, locale: LocaleTag): List<Change> {
        val removed = changes.filter { it.kind == Kind.DELETED || it.kind == Kind.TRANSLATION_REMOVED }
        val added = changes.filter { it.kind == Kind.ADDED }
        fun matches(gone: Change, new: Change): Boolean {
            val before = gone.before ?: return false
            val after = new.after ?: return false
            return before.modules.size == 1 && before.type == after.type && before.values[locale] == after.values[locale]
        }
        val pairs = added.mapNotNull { new ->
            removed.singleOrNull { matches(it, new) }?.takeIf { gone -> added.count { matches(gone, it) } == 1 }?.let { it to new }
        }
        if (pairs.isEmpty()) return changes
        val joined = pairs.flatMap { (gone, new) -> listOf(gone, new) }.toSet()
        return changes.filterNot { it in joined } + pairs.map { (gone, new) ->
            val before = gone.before!!
            val newName = new.after!!.name
            val module = EntryIds.moduleOf(before.id)
            val id = if (module != null) EntryIds.qualified(module, newName) else newName
            val added = new.after!!
            val after = before.copy(id = id, name = newName, formatted = added.formatted, xmlAttributes = added.xmlAttributes)
            Change(Kind.RENAMED, "${before.name} → $newName", before, after, emptyList(), attributeChanges(before, after))
        }
    }

    /** The differences in `formatted` and `xmlAttributes` between [before] (`null` = new entry) and [after]. */
    private fun attributeChanges(before: CatalogEntry?, after: CatalogEntry): List<AttributeChange> {
        fun attributes(entry: CatalogEntry?): Map<String, String> =
            entry?.let { it.xmlAttributes + if (it.formatted) emptyMap() else mapOf(FORMATTED to "false") }.orEmpty()
        val old = attributes(before)
        val new = attributes(after)
        return (old.keys + new.keys).sorted().filter { old[it] != new[it] }.map { AttributeChange(it, old[it], new[it]) }
    }

    private const val FORMATTED = "formatted"

    /**
     * The changes to the catalog's `xmlNamespaces` that the hand edits of [file] need, given the entry [changes] from
     * [compute]:
     * - a prefix used by an attribute in the file and declared there with another URI than the catalog knows (or
     *   [XmlNamespaces.PREDEFINED] provides) is added or changed,
     * - a catalog prefix that the generated file declared before, that the file no longer uses and that no entry uses
     *   after the change is removed.
     * Declarations that no attribute uses are ignored, as they do not count as an edit (see the semantic hash).
     */
    fun namespaceChanges(catalog: Catalog, module: ModulePath, sourceSet: String, locale: LocaleTag, file: XmlResourceFile, changes: List<Change>): List<NamespaceChange> {
        val usedInFile = XmlNamespaces.usedPrefixes(file.elements)
        val result = mutableListOf<NamespaceChange>()
        for (prefix in usedInFile) {
            val uri = file.namespaces[prefix] ?: continue
            val known = catalog.xmlNamespaces[prefix] ?: XmlNamespaces.PREDEFINED[prefix]
            if (uri != known) result += NamespaceChange(prefix, catalog.xmlNamespaces[prefix], uri)
        }
        val entriesAfter = changes.fold(catalog.entries) { entries, change ->
            val without = change.before?.let { entries - it.id } ?: entries
            change.after?.let { without + (it.id to it) } ?: without
        }
        val usedAfter = entriesAfter.values.flatMap { it.xmlAttributes.keys }.mapNotNull(XmlNamespaces::prefixOf).toSet()
        val declaredBefore = generatedEntries(catalog, module, sourceSet, locale).flatMap { it.xmlAttributes.keys }.mapNotNull(XmlNamespaces::prefixOf).toSet()
        for (prefix in declaredBefore.sorted()) {
            val uri = catalog.xmlNamespaces[prefix] ?: continue
            if (prefix !in usedInFile && prefix !in usedAfter) result += NamespaceChange(prefix, uri, null)
        }
        return result.sortedBy { it.prefix }
    }

    /** The entries the generator writes into the file of [module], [sourceSet] and [locale]. */
    private fun generatedEntries(catalog: Catalog, module: ModulePath, sourceSet: String, locale: LocaleTag): List<CatalogEntry> {
        val isDefault = locale == catalog.defaultLocale
        return catalog.entries.values.filter { entry ->
            module in entry.modules && (entry.sourceSet == null || entry.sourceSet == sourceSet) &&
                catalog.defaultLocale in entry.values && (isDefault || entry.translatable) && locale in entry.values
        }
    }
}
