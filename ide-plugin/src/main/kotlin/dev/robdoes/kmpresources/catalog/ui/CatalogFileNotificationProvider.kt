package dev.robdoes.kmpresources.catalog.ui

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import dev.robdoes.kmpresources.catalog.CatalogNavigation
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import java.util.function.Function
import javax.swing.JComponent

/**
 * Banner on the catalog YAML files: the catalog is edited in the KMP Resources table, which validates while typing
 * and renames code references. Editing the YAML by hand bypasses both. The banner can be dismissed per file for
 * the session; the file itself stays writable because the IDE plugin writes it through its document.
 */
internal class CatalogFileNotificationProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (file.getUserData(DISMISSED) == true || !KmpCatalogService.getInstance(project).isCatalogFile(file)) return null
        return Function { editor ->
            EditorNotificationPanel(editor, EditorNotificationPanel.Status.Info).apply {
                text = message("catalog.yaml.banner")
                createActionLabel(message("catalog.yaml.banner.open")) { CatalogNavigation.show(project) }
                createActionLabel(message("catalog.yaml.banner.dismiss")) {
                    file.putUserData(DISMISSED, true)
                    EditorNotifications.getInstance(project).updateNotifications(file)
                }
            }
        }
    }

    private companion object {
        val DISMISSED = Key.create<Boolean>("kmpResources.catalogBannerDismissed")
    }
}
