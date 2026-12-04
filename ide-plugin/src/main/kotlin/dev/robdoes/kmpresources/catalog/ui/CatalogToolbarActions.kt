package dev.robdoes.kmpresources.catalog.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.CatalogNavigation
import dev.robdoes.kmpresources.catalog.edit.GradleResourceSync

/** Main toolbar / Tools menu: opens the catalog table in the KMP Resources tool window. */
internal class OpenCatalogAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        CatalogNavigation.show(e.project ?: return)
    }

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }
}

/** Main toolbar / Tools menu: regenerates all modules from the catalog (`kmpResourcesSync`). */
internal class SyncCatalogAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        GradleResourceSync.syncAll(e.project ?: return)
    }

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isVisible = project != null
        e.presentation.isEnabled = project != null && CatalogLookup.loaded(project) != null
    }
}
