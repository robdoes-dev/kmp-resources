package dev.robdoes.kmpresources.catalog.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle
import dev.robdoes.kmpresources.settings.KmpResourcesConfigurable

/**
 * Creates the KMP Resources tool window. Its only content is the catalog table ([CatalogPanel]); the catalog is the
 * single source of truth, the generated XML files are never edited in the IDE. A gear in the title bar opens
 * Settings → Tools → KMP Resources.
 */
internal class KmpResourcesToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val content = ContentFactory.getInstance().createContent(null, KmpResourcesBundle.message("catalog.tab.title"), false)
        // Disposed together with its content.
        content.component = CatalogPanel(project, content)
        toolWindow.contentManager.addContent(content)
        toolWindow.setTitleActions(listOf(OpenSettingsAction()))
    }

    /** Opens the plugin's settings page, the same one as Settings → Tools → KMP Resources. */
    private class OpenSettingsAction : DumbAwareAction(
        KmpResourcesBundle.message("action.toolwindow.settings.text"),
        KmpResourcesBundle.message("action.toolwindow.settings.description"),
        AllIcons.General.GearPlain,
    ) {
        override fun actionPerformed(e: AnActionEvent) {
            ShowSettingsUtil.getInstance().showSettingsDialog(e.project, KmpResourcesConfigurable::class.java)
        }
    }
}
