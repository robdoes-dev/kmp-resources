package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.indexing.FileBasedIndex
import dev.robdoes.kmpresources.core.infrastructure.index.KMP_RESOURCE_USAGE_INDEX_NAME
import dev.robdoes.kmpresources.core.model.Catalog

/**
 * Finds catalog entries whose resource is not referenced as `Res.<type>.<name>` (or `R.<type>.<name>`) in any
 * Kotlin file of the project.
 *
 * Uses the lexer-based usage index, waits for smart mode and runs in a cancellable read action, so it never blocks
 * the EDT or indexing. The check is by resource name; a name used in one module counts for all entries with that name.
 */
internal object CatalogUsageFinder {

    /** Returns the ids of entries without any usage. */
    suspend fun unusedEntryIds(project: Project, catalog: Catalog): Set<String> = smartReadAction(project) {
        val index = FileBasedIndex.getInstance()
        val scope = GlobalSearchScope.projectScope(project)
        val usedNames = HashMap<String, Boolean>()
        catalog.entries.values.filterTo(mutableListOf()) { entry ->
            ProgressManager.checkCanceled()
            val accessor = entry.name.replace('.', '_')
            val used = usedNames.getOrPut(accessor) {
                var found = false
                index.processValues(KMP_RESOURCE_USAGE_INDEX_NAME, accessor, null, { _, _ -> found = true; false }, scope)
                found
            }
            !used
        }.mapTo(HashSet()) { it.id }
    }
}
