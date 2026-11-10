package dev.robdoes.kmpresources.catalog.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle

/**
 * Creates the KMP Resources tool window. Its only content is the catalog table ([CatalogPanel]); the catalog is the
 * single source of truth, the generated XML files are never edited in the IDE.
 */
internal class KmpResourcesToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val content = ContentFactory.getInstance().createContent(null, KmpResourcesBundle.message("catalog.tab.title"), false)
        // Disposed together with its content.
        content.component = CatalogPanel(project, content)
        toolWindow.contentManager.addContent(content)
    }
}
