package dev.robdoes.kmpresources.ide.intentions

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.codeInsight.intention.PsiElementBaseIntentionAction
import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Iconable
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.util.concurrency.annotations.RequiresReadLock
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.catalog.edit.CatalogEdit
import dev.robdoes.kmpresources.catalog.edit.CatalogEditor
import dev.robdoes.kmpresources.catalog.edit.CatalogEntryDialog
import dev.robdoes.kmpresources.catalog.edit.EditResult
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.domain.model.ComposeMultiplatformSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import javax.swing.Icon

/**
 * Alt+Enter on a `Res.<type>.<name>` reference that has no catalog entry in the current module: opens the catalog
 * dialog with name, type and module prefilled and, after saving, adds the accessor import to the Kotlin file.
 *
 * Only offered when the project has a valid catalog; the XML files are generated from it and never edited here.
 */
internal class KmpCreateResourceIntention : PsiElementBaseIntentionAction(), PriorityAction, Iconable {

    override fun getPriority(): PriorityAction.Priority = PriorityAction.Priority.TOP

    override fun getIcon(flags: Int): Icon = AllIcons.General.Add

    override fun getFamilyName(): String = KmpResourcesBundle.message("intention.create.resource.family")

    override fun startInWriteAction(): Boolean = false

    @RequiresReadLock
    override fun isAvailable(project: Project, editor: Editor?, element: PsiElement): Boolean {
        val resolved = KmpResourceResolver.resolveReference(element) ?: return false
        val state = CatalogLookup.loaded(project) ?: return false
        if (CatalogLookup.isIgnored(state, resolved.key, resolved.xmlTag)) return false
        val module = ProjectModules.moduleOf(project, element.containingFile?.originalFile?.virtualFile)
        val existing = CatalogLookup.find(state, resolved.key, resolved.xmlTag, module)
        // An entry of another module does not help this module's code; offer to create one (the dialog then warns
        // about the name clash / merge candidate).
        if (existing != null && (module == null || module in existing.modules)) return false
        text = KmpResourcesBundle.message("intention.create.resource.text", resolved.xmlTag, resolved.key)
        return true
    }

    override fun invoke(project: Project, editor: Editor?, element: PsiElement) {
        val resolved = KmpResourceResolver.resolveReference(element) ?: return
        val state = CatalogLookup.loaded(project) ?: return
        val ktFile = element.containingFile as? KtFile
        val module = ProjectModules.moduleOf(project, ktFile?.originalFile?.virtualFile)
        val filePointer = ktFile?.let { SmartPointerManager.getInstance(project).createSmartPsiElementPointer(it) }
        // Compose accessors are extension properties and need an import; Android R fields do not.
        val basePackage = ktFile?.takeIf { resolved.system == ComposeMultiplatformSystem }?.let(::baseResourcePackage)

        val service = KmpCatalogService.getInstance(project)
        service.launch(service) {
            val modules = ProjectModules.resourceModules(project)
            val entry = withContext(Dispatchers.EDT) {
                val dialog = CatalogEntryDialog(
                    project, state.catalog, original = null, availableModules = modules, preselectedModules = listOfNotNull(module),
                    initialName = resolved.key, initialType = ResourceType.fromXmlTag(resolved.xmlTag),
                )
                if (dialog.showAndGet()) dialog.result else null
            } ?: return@launch

            when (val result = CatalogEditor(project).apply(CatalogEdit.Upsert(null, entry))) {
                is EditResult.Rejected -> notify(project, result.reason)
                is EditResult.Applied -> if (basePackage != null) {
                    // The PSI is read and changed inside the write command, after the catalog edit finished.
                    writeCommandAction(project, KmpResourcesBundle.message("command.create.resource.name")) {
                        val file = filePointer?.element?.takeIf { it.isValid } ?: return@writeCommandAction
                        addImport(file, "$basePackage.${CatalogLookup.accessorOf(entry.name)}", basePackage)
                    }
                }
            }
        }
    }

    /** The package of the generated accessors, taken from an existing `Res` or accessor import of [ktFile]. */
    private fun baseResourcePackage(ktFile: KtFile): String? =
        ktFile.importDirectives
            .mapNotNull { it.importedFqName?.asString() }
            .find { it.endsWith(".Res") || it.contains(".generated.resources.") }
            ?.substringBeforeLast(".")

    /** Adds `import [fqName]` unless it or a star import of [basePackage] already exists. */
    private fun addImport(ktFile: KtFile, fqName: String, basePackage: String) {
        val importList = ktFile.importList ?: return
        val present = ktFile.importDirectives.any {
            it.importedFqName?.asString() == fqName || (it.isAllUnder && it.importedFqName?.asString() == basePackage)
        }
        if (present) return
        val factory = KtPsiFactory(ktFile.project)
        importList.add(factory.createNewLine())
        importList.add(factory.createFile("import $fqName").importDirectives.first())
    }

    private fun notify(project: Project, text: String) {
        NotificationGroupManager.getInstance().getNotificationGroup("KMP Resources")
            .createNotification(text, NotificationType.WARNING).notify(project)
    }
}
