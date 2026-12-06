package dev.robdoes.kmpresources.catalog.edit

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.XmlResourceFile

/**
 * Turns the hand edits of one generated XML file into catalog changes ("apply manual changes to the catalog").
 *
 * The file is compared with the catalog entries that are generated into it (same module, locale and source set):
 * - a changed value updates the entry's value for that locale,
 * - a new element becomes a new module-qualified entry,
 * - a removed element removes the translation (other locales) or, in the default locale, removes the module from
 *   the entry; an entry without modules is deleted.
 */
internal object ManualEdits {

    /** What happens to one entry. */
    enum class Kind { CHANGED, ADDED, RENAMED, TRANSLATION_REMOVED, REMOVED_FROM_MODULE, DELETED }

    /**
     * One catalog change.
     *
     * @property otherModules modules besides the edited one that also get the change (shared entries).
     */
    data class Change(val kind: Kind, val name: String, val before: CatalogEntry?, val after: CatalogEntry?, val otherModules: List<ModulePath>)

    /** The locale of the `values*` folder [folder] for [platform], or `null` if the catalog has no such locale. */
    fun localeOf(catalog: Catalog, platform: ResourcePlatform, folder: String): LocaleTag? =
        catalog.locales.firstOrNull { platform.valuesFolder(it, isDefault = it == catalog.defaultLocale) == folder }

    /**
     * @param sourceSet the source set directory the file is in (e.g. `commonMain`).
     */
    fun compute(catalog: Catalog, module: ModulePath, sourceSet: String, locale: LocaleTag, file: XmlResourceFile): List<Change> {
        val isDefault = locale == catalog.defaultLocale
        // The entries the generator writes into this very file.
        val generated = catalog.entries.values.filter { entry ->
            module in entry.modules && (entry.sourceSet == null || entry.sourceSet == sourceSet) &&
                catalog.defaultLocale in entry.values && (isDefault || entry.translatable) && locale in entry.values
        }
        val inModule = catalog.entries.values.filter { module in it.modules }.associateBy { it.name }
        val inFile = file.elements.associateBy { it.name }
        val changes = mutableListOf<Change>()

        for (element in file.elements) {
            val entry = inModule[element.name]
            when {
                entry == null -> changes += Change(
                    Kind.ADDED, element.name, null,
                    CatalogEntry(
                        id = EntryIds.qualified(module, element.name), type = element.type, modules = listOf(module),
                        values = mapOf(locale to element.value), name = element.name, translatable = element.translatable,
                    ),
                    emptyList(),
                )
                entry.type != element.type -> Unit // a changed element type cannot be expressed; left to the user
                entry.values[locale] != element.value -> changes += Change(
                    Kind.CHANGED, entry.name, entry, entry.copy(values = entry.values + (locale to element.value)), entry.modules - module,
                )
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
            Change(Kind.RENAMED, "${before.name} → $newName", before, before.copy(id = id, name = newName), emptyList())
        }
    }
}
