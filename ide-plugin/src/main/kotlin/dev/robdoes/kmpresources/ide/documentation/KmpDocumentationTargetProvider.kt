package dev.robdoes.kmpresources.ide.documentation

import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.PsiDocumentationTargetProvider
import com.intellij.psi.PsiElement
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver

/**
 * Quick documentation for `Res.<type>.<name>` references.
 *
 * Catalog entries are documented from the catalog ([CatalogDocumentationTarget]). Without a catalog, or for
 * resources from files excluded by `.kmpresourcesignore`, the XML definition is shown ([KmpDocumentationTarget]).
 */
internal class KmpDocumentationTargetProvider : PsiDocumentationTargetProvider {

    override fun documentationTarget(element: PsiElement, originalElement: PsiElement?): DocumentationTarget? {
        val reference = originalElement ?: element
        val resolved = KmpResourceResolver.resolveReference(reference) ?: return null
        val project = element.project

        CatalogLookup.find(project, resolved.key, resolved.xmlTag, reference.containingFile?.originalFile?.virtualFile)
            ?.let { return CatalogDocumentationTarget(project, it.id) }

        val tags = KmpResourceResolver.findXmlTags(project, resolved)
        if (tags.isEmpty()) return null
        val defaultTag = tags.find { it.containingFile.virtualFile?.parent?.name == "values" } ?: tags.first()
        return KmpDocumentationTarget(defaultTag, resolved.key)
    }
}
