package dev.robdoes.kmpresources.ide.navigation

import com.intellij.icons.AllIcons
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.FakePsiElement
import dev.robdoes.kmpresources.catalog.CatalogNavigation
import dev.robdoes.kmpresources.core.model.CatalogEntry
import javax.swing.Icon

/**
 * Navigation target for a catalog entry: Go to Declaration on `Res.string.<name>` opens the catalog table with the
 * entry selected instead of the generated XML.
 *
 * @param anchor a real PSI element the fake element hangs off (the catalog file, or the reference itself).
 */
internal class CatalogEntryTarget(
    private val anchor: PsiElement,
    private val entry: CatalogEntry,
    private val catalogFileName: String,
) : FakePsiElement() {

    override fun getParent(): PsiElement = anchor
    override fun getName(): String = entry.name
    override fun getProject() = anchor.project
    override fun getContainingFile(): PsiFile? = anchor.containingFile
    override fun isValid() = anchor.isValid
    override fun getNavigationElement(): PsiElement = this
    override fun canNavigate(): Boolean = true
    override fun canNavigateToSource(): Boolean = true

    override fun navigate(requestFocus: Boolean) {
        val project = anchor.project
        ApplicationManager.getApplication().invokeLater({ CatalogNavigation.show(project, entry.id, requestFocus) }, project.disposed)
    }

    override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText() = entry.name
        override fun getLocationString() = "$catalogFileName (${entry.modules.joinToString()})"
        override fun getIcon(unused: Boolean): Icon = AllIcons.Nodes.ResourceBundle
    }
}
