package dev.robdoes.kmpresources.index

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.util.indexing.FileBasedIndex
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector

/**
 * The `KmpResourceResolver` object provides functionality for resolving and managing resource references
 * within a Kotlin Multiplatform Project, specifically targeting XML resources used by Compose UI.
 * It handles resource resolution and lookup based on Kotlin code references or XML declarations; declarations are
 * found through [KmpResourceDeclarationIndex].
 */
internal object KmpResourceResolver {


    /**
     * Represents a resolved resource with its key and type.
     *
     * This class is used to define the key and the type of a resource
     * that is resolved from a source reference, such as a Kotlin file or an XML resource.
     *
     * @property key The unique identifier of the resource.
     * @property type The type of the resource, defined as a `ResourceType`.
     * @property xmlTag A derived property providing the XML tag associated with the resource type.
     */
    data class ResolvedResource(
        val key: String,
        val type: ResourceType,
        /** Whether the reference is a Compose `Res.*` or an Android `R.*` accessor. */
        val system: ResourcePlatform = ResourcePlatform.COMPOSE,
    ) {
        val xmlTag: String get() = type.xmlTag
    }

    /**
     * Resolves a resource reference from the given PSI element.
     *
     * This method attempts to determine the resource key and type based on the context
     * of a Kotlin PSI element. The resolution process involves analyzing qualified expressions
     * and extracting the resource details by leveraging the resource system detection and
     * resource type matching logic.
     *
     * @param element The PSI element for which the resource reference is being resolved.
     * This is typically a Kotlin element that represents a reference to a resource in the project.
     * @return A `ResolvedResource` instance containing the resource key and type if the reference
     * could be resolved successfully, or `null` if resolution failed.
     */
    fun resolveReference(element: PsiElement): ResolvedResource? {
        var dotQualified: KtDotQualifiedExpression? = null
        if (element is KtNameReferenceExpression) {
            dotQualified = element.getQualifiedExpressionForSelector() as? KtDotQualifiedExpression
        }
        if (dotQualified == null) {
            dotQualified = generateSequence(element) { it.parent }
                .filterIsInstance<KtDotQualifiedExpression>()
                .firstOrNull()
        }

        val text = dotQualified?.text ?: return null
        return parseAccessor(text)
    }

    /**
     * Parses an accessor expression: `[package.]Res.<type>.<name>` (Compose Multiplatform) or `[package.]R.<type>.<name>`
     * (Android), with `<type>` one of `string`, `plurals`, `array`.
     *
     * The syntax decides the resource system, not the file location: Kotlin sources of Android modules live outside
     * `res/`, so a path-based guess would treat every `R.string.*` as Compose. `android.R.*` refers to platform
     * resources and is never ours.
     */
    fun parseAccessor(text: String): ResolvedResource? {
        val parts = text.filterNot(Char::isWhitespace).split('.')
        if (parts.size < 3) return null
        val name = parts[parts.size - 1]
        val typeName = parts[parts.size - 2]
        val system = when (parts[parts.size - 3]) {
            ResourcePlatform.COMPOSE.accessorClass -> ResourcePlatform.COMPOSE
            ResourcePlatform.ANDROID.accessorClass -> ResourcePlatform.ANDROID
            else -> return null
        }
        // Exactly `android.R.<type>.<name>`; an app package that merely ends in `android` (`demo.android.R`) is ours.
        if (system == ResourcePlatform.ANDROID && parts.size == 4 && parts[0] == "android") return null
        val type = ResourceType.entries.firstOrNull { it.accessorName == typeName }
            ?: return null
        if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' }) return null
        return ResolvedResource(name, type, system)
    }

    /**
     * Finds the XML tags in the project's resource files that declare [resolved] (same type, same normalized name),
     * in every module and locale.
     *
     * [KmpResourceDeclarationIndex] narrows the search to the files that declare the resource, so only those are
     * parsed; the platform keeps the index current, no project-wide cache has to be rebuilt after edits. The
     * resource system of [resolved] does not matter: `Res.string.x` and `R.string.x` find the same declarations.
     * Returns an empty list while the IDE is indexing.
     */
    fun findXmlTags(project: Project, resolved: ResolvedResource): List<XmlTag> {
        if (DumbService.isDumb(project)) return emptyList()
        val name = ResourceKeyNormalizer.normalize(resolved.key)
        val files = FileBasedIndex.getInstance().getContainingFiles(
            KMP_RESOURCE_DECLARATION_INDEX_NAME,
            KmpResourceDeclarationIndex.key(resolved.type, name),
            GlobalSearchScope.projectScope(project),
        )
        val psiManager = PsiManager.getInstance(project)
        return files.sortedBy { it.path }.flatMap { file ->
            val root = (psiManager.findFile(file) as? XmlFile)?.rootTag ?: return@flatMap emptyList()
            root.subTags.filter { tag ->
                tag.name == resolved.xmlTag && tag.getAttributeValue("name")?.let(ResourceKeyNormalizer::normalize) == name
            }
        }
    }
}
