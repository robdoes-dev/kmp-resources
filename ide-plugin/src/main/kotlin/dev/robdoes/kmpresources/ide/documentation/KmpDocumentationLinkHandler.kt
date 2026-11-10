package dev.robdoes.kmpresources.ide.documentation

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.backend.documentation.DocumentationLinkHandler
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.LinkResolveResult
import dev.robdoes.kmpresources.catalog.CatalogNavigation
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.domain.model.ResourceType

/**
 * Handles the links in the KMP Resources documentation popups:
 *
 * - [CatalogDocumentationTarget.OPEN_IN_CATALOG]: closes the popup and opens the entry in the catalog table.
 * - `locale_<dir>` in the XML fallback popup: switches to the translation in that `values-*` directory.
 */
internal class KmpDocumentationLinkHandler : DocumentationLinkHandler {

    override fun resolveLink(target: DocumentationTarget, url: String): LinkResolveResult? {
        if (target is CatalogDocumentationTarget && url == CatalogDocumentationTarget.OPEN_IN_CATALOG) {
            val project = target.project
            ApplicationManager.getApplication().invokeLater({
                WindowManager.getInstance().getFrame(project)?.let { frame ->
                    JBPopupFactory.getInstance().getChildPopups(frame).forEach { it.cancel() }
                }
                CatalogNavigation.show(project, target.entryId)
            }, project.disposed)
            return null
        }

        if (target is KmpDocumentationTarget && url.startsWith("locale_")) {
            val targetDirName = url.substringAfter("locale_")
            val resourceType = ResourceType.fromXmlTag(target.xmlTag.name) ?: return null
            val resolved = KmpResourceResolver.ResolvedResource(target.keyName, resourceType)
            val newTag = KmpResourceResolver.findXmlTags(target.xmlTag.project, resolved)
                .find { it.containingFile.virtualFile?.parent?.name == targetDirName } ?: return null
            return LinkResolveResult.resolvedTarget(KmpDocumentationTarget(newTag, target.keyName))
        }
        return null
    }
}
