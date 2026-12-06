package dev.robdoes.kmpresources.ide.folding

import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiElement
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Folds `Res.string.<name>` / `R.string.<name>` (and plurals) in Kotlin code to the text of the preview locale, like
 * Android Studio does for `R.string.*`. Enabled in Settings → Tools → KMP Resources; arrays are not folded.
 *
 * Reads only the published catalog state (no index access), so it is dumb-aware and cheap.
 */
internal class ResourceFoldingBuilder : FoldingBuilderEx(), DumbAware {

    override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
        if (!KmpResourcesSettings.getInstance().state.foldResourceReferences) return FoldingDescriptor.EMPTY_ARRAY
        val file = root as? KtFile ?: return FoldingDescriptor.EMPTY_ARRAY
        val state = CatalogLookup.loaded(file.project) ?: return FoldingDescriptor.EMPTY_ARRAY
        val module = ProjectModules.moduleOf(file.project, file.virtualFile)
        val locale = CatalogLookup.previewLocale(state)
        return file.collectDescendantsOfType<KtDotQualifiedExpression>().mapNotNull { expression ->
            val resolved = KmpResourceResolver.parseAccessor(expression.text) ?: return@mapNotNull null
            val entry = CatalogLookup.find(state, resolved.key, resolved.xmlTag, module) ?: return@mapNotNull null
            val value = entry.values[locale] ?: entry.values[state.catalog.defaultLocale] ?: return@mapNotNull null
            val text = textOf(value) ?: return@mapNotNull null
            FoldingDescriptor(expression.node, expression.textRange, null, "\"${shorten(text)}\"")
        }.toTypedArray()
    }

    override fun getPlaceholderText(node: ASTNode): String = "…"

    override fun isCollapsedByDefault(node: ASTNode): Boolean = true

    /** The text shown for a value: the string itself or the `other` (else first) plural form. */
    private fun textOf(value: ResourceValue): String? = when (value) {
        is ResourceValue.Text -> value.text
        is ResourceValue.Plural -> value.forms[PluralCategory.OTHER] ?: value.forms.values.firstOrNull()
        is ResourceValue.StringArray -> null
    }

    private fun shorten(text: String): String {
        val singleLine = text.replace('\n', ' ')
        return if (singleLine.length <= MAX_LENGTH) singleLine else singleLine.take(MAX_LENGTH - 1) + "…"
    }

    private companion object {
        const val MAX_LENGTH = 60
    }
}
