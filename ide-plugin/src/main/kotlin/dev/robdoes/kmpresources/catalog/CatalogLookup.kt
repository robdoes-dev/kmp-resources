package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType

/**
 * Maps `Res.<type>.<accessor>` references in code to catalog entries.
 *
 * Works on the last published [CatalogState] only, so it never blocks and is safe to call from navigation, hover
 * and intentions (any thread, no read action needed).
 */
internal object CatalogLookup {

    /** The current catalog, or `null` if it is missing, invalid or still loading. */
    fun loaded(project: Project): CatalogState.Loaded? =
        KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded

    /** The accessor name Compose generates for a resource name (`settings.title` → `settings_title`). */
    fun accessorOf(name: String): String = name.replace('.', '_')

    /**
     * The entry referenced as [accessor] of the XML kind [xmlTag] from code in [module].
     *
     * Several entries may share a name in different modules (name clashes kept separate); the one generated into
     * [module] wins. If none is, any matching entry is returned, so navigation still lands somewhere sensible.
     */
    fun find(state: CatalogState.Loaded, accessor: String, xmlTag: String, module: ModulePath?): CatalogEntry? {
        val type = ResourceType.fromXmlTag(xmlTag) ?: return null
        val candidates = state.catalog.entries.values.filter { it.type == type && accessorOf(it.name) == accessor }
        return candidates.firstOrNull { module != null && module in it.modules } ?: candidates.firstOrNull()
    }

    /**
     * The locale used for folding and the short quick documentation: the configured preview locale if the catalog
     * has it (also matching `de-DE` to a catalog locale `de` or vice versa), otherwise the default locale.
     */
    fun previewLocale(state: CatalogState.Loaded): LocaleTag {
        val catalog = state.catalog
        val wanted = KmpResourcesSettings.getInstance().state.previewLocale?.trim()?.takeIf { it.isNotEmpty() } ?: return catalog.defaultLocale
        val language = wanted.substringBefore('-').lowercase()
        return catalog.locales.firstOrNull { it.value.equals(wanted, ignoreCase = true) }
            ?: catalog.locales.firstOrNull { it.value.substringBefore('-').lowercase() == language }
            ?: catalog.defaultLocale
    }

    /** Whether a file excluded by `.kmpresourcesignore` defines [accessor] of the XML kind [xmlTag]. */
    fun isIgnored(state: CatalogState.Loaded, accessor: String, xmlTag: String): Boolean =
        state.ignored.any { it.element.type.xmlTag == xmlTag && accessorOf(it.element.name) == accessor }

    /** Convenience for [find] with the module of the file the reference is in. */
    fun find(project: Project, accessor: String, xmlTag: String, contextFile: VirtualFile?): CatalogEntry? {
        val state = loaded(project) ?: return null
        return find(state, accessor, xmlTag, ProjectModules.moduleOf(project, contextFile))
    }
}
