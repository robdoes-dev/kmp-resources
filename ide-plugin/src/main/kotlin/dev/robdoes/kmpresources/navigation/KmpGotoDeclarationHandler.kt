package dev.robdoes.kmpresources.navigation

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandlerBase
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.KmpResourcesBundle
import dev.robdoes.kmpresources.index.KmpResourceResolver

/**
 * Go to Declaration for `Res.<type>.<name>` references.
 *
 * - With a catalog: opens the catalog table at the entry (the XML is generated and must not be edited).
 * - Without a catalog, or for resources from files excluded by `.kmpresourcesignore`: jumps to the XML definition
 *   in the default `values` directory.
 */
internal class KmpGotoDeclarationHandler : GotoDeclarationHandlerBase() {

    override fun getGotoDeclarationTarget(sourceElement: PsiElement?, editor: Editor): PsiElement? {
        if (sourceElement == null) return null
        val project = sourceElement.project
        val resolved = KmpResourceResolver.resolveReference(sourceElement) ?: return null

        CatalogLookup.loaded(project)?.let { state ->
            val module = ProjectModules.moduleOf(project, sourceElement.containingFile?.originalFile?.virtualFile)
            CatalogLookup.find(state, resolved.key, resolved.xmlTag, module)?.let { entry ->
                val anchor = PsiManager.getInstance(project).findFile(state.baseFile) ?: sourceElement
                return CatalogEntryTarget(anchor, entry, state.baseFile.name)
            }
        }

        val tags = KmpResourceResolver.findXmlTags(project, resolved)
        if (tags.isEmpty()) return null
        return tags.find { tag -> tag.containingFile?.virtualFile?.parent?.name == ResourcePlatform.VALUES } ?: tags.first()
    }

    override fun getActionText(context: DataContext): String =
        KmpResourcesBundle.message("action.goto.kmp.resource.text")
}
