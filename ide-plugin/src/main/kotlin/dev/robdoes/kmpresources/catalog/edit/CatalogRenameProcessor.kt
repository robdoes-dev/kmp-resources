package dev.robdoes.kmpresources.catalog.edit

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pass
import com.intellij.psi.PsiElement
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.domain.model.ComposeMultiplatformSystem
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Routes Rename (Shift+F6) on a `Res.<type>.<name>` reference in Kotlin to the catalog.
 *
 * Compose's own rename processor renames the generated accessor and the `name` attributes in the generated XML only.
 * The catalog keeps the old key, so applying the edited XML afterwards turns the rename into "delete + add" and loses
 * the translations. This processor claims the accessors of catalog entries before Compose does, cancels the platform
 * rename and opens the catalog entry dialog with the name selected instead. Saving it renames the key in the catalog
 * and all code references and imports in one undoable command, then regenerates the XML.
 *
 * Resources without a catalog entry (no catalog, or excluded by `.kmpresourcesignore`) are left to the platform.
 */
internal class CatalogRenameProcessor : RenamePsiElementProcessor() {

    override fun canProcessElement(element: PsiElement): Boolean = entryOf(element) != null

    /** Dialog-based rename: starts the catalog rename and cancels the platform rename by returning `null`. */
    override fun substituteElementToRename(element: PsiElement, editor: Editor?): PsiElement? {
        entryOf(element)?.let { start(element.project, it) }
        return null
    }

    /** In-place rename: starts the catalog rename and cancels the platform rename by never calling [renameCallback]. */
    override fun substituteElementToRename(element: PsiElement, editor: Editor, renameCallback: Pass<in PsiElement>) {
        entryOf(element)?.let { start(element.project, it) }
    }

    /** The catalog entry behind a generated Compose accessor (`val Res.string.<name>: StringResource`), if any. */
    private fun entryOf(element: PsiElement): CatalogEntry? {
        val property = element as? KtProperty ?: return null
        val receiver = property.receiverTypeReference?.text ?: return null
        val name = property.name ?: return null
        val resolved = KmpResourceResolver.parseAccessor("$receiver.$name") ?: return null
        if (resolved.system != ComposeMultiplatformSystem) return null
        return CatalogLookup.find(element.project, resolved.key, resolved.xmlTag, property.containingFile?.virtualFile)
    }

    private fun start(project: Project, entry: CatalogEntry) {
        val service = KmpCatalogService.getInstance(project)
        service.launch(service) {
            val modules = ProjectModules.resourceModules(project)
            val catalog = CatalogLookup.loaded(project)?.catalog ?: return@launch
            // The entry as it is now; it may have changed since the reference was resolved.
            val current = catalog.entries[entry.id] ?: return@launch
            val renamed = withContext(Dispatchers.EDT) {
                val dialog = CatalogEntryDialog(project, catalog, current, modules, focusName = true)
                if (dialog.showAndGet()) dialog.result else null
            } ?: return@launch
            if (renamed == current) return@launch
            val result = CatalogEditor(project).apply(CatalogEdit.Upsert(current, renamed))
            val (text, type) = when (result) {
                is EditResult.Rejected -> result.reason to NotificationType.WARNING
                is EditResult.Applied -> {
                    val sync = KmpResourcesSettings.getInstance().state.autoSyncAfterSave
                    val synced = if (sync) message("catalog.saved.synced", result.affectedModules.size) else message("catalog.saved.not.synced")
                    message("catalog.saved", result.renamedReferences, synced) to NotificationType.INFORMATION
                }
            }
            NotificationGroupManager.getInstance().getNotificationGroup("KMP Resources").createNotification(text, type).notify(project)
        }
    }
}
