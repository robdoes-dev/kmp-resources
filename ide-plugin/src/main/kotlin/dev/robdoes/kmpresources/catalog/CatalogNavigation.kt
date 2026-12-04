package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager

/**
 * Opens the catalog table in the KMP Resources tool window, optionally with one entry selected. Used by
 * Go to Declaration, the documentation popup, the create-resource intention and the toolbar.
 */
internal object CatalogNavigation {

    /** Id of the tool window as registered in `plugin.xml`. */
    const val TOOL_WINDOW_ID = "KMP Resources"

    /** Shows the catalog and, if [entryId] is given, selects and scrolls to that entry. Must be called on the EDT. */
    fun show(project: Project, entryId: String? = null, requestFocus: Boolean = true) {
        entryId?.let { KmpCatalogService.getInstance(project).requestSelection(it) }
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        toolWindow.activate({
            toolWindow.contentManager.contents.firstOrNull()?.let { toolWindow.contentManager.setSelectedContent(it, requestFocus) }
        }, requestFocus)
    }
}
