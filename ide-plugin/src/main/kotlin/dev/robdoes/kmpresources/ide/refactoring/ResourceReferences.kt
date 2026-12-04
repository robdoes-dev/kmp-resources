package dev.robdoes.kmpresources.ide.refactoring

import com.intellij.ide.highlighter.XmlFileType
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ModulePath
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import kotlin.coroutines.cancellation.CancellationException
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * The places in code that refer to one catalog entry and have to follow a rename:
 *
 * - Kotlin `Res.<type>.<name>` (Compose Multiplatform) and `R.<type>.<name>` (Android) usages, also fully qualified,
 * - Kotlin imports of Compose accessors (`import my.app.res.<name>`),
 * - `@string/<name>`, `@plurals/<name>`, `@array/<name>` in the XML files (layouts, manifest, …) of the entry's modules.
 *
 * [find] runs in a (smart) read action and resolves every candidate, [rename] only replaces text in the write action:
 * resolving Kotlin references is not allowed during a write action.
 */
internal object ResourceReferences {

    /** A place to rename, kept as a smart pointer so it survives the commit between finding and renaming. */
    sealed interface Reference {
        /** The accessor name in a Kotlin usage or import. */
        class Kotlin(val pointer: SmartPsiElementPointer<KtNameReferenceExpression>) : Reference

        /** An XML attribute value or tag text that is exactly `@<type>/<name>`. */
        class Xml(val pointer: SmartPsiElementPointer<PsiElement>) : Reference
    }

    /**
     * Finds the references to [entry]. Must run in a smart read action.
     *
     * A Kotlin reference belongs to [entry] if it resolves to a declaration (generated accessor, `R` field) in one of
     * the entry's modules; this also covers usages from modules that depend on them (a design-system string used in a
     * feature). If it cannot be resolved (index not ready, light `R` classes), it counts when the referencing file
     * itself is in one of the entry's modules.
     *
     * @param kotlinScope where to look for Kotlin candidates (the whole project in production).
     * @param xmlScope where to look for Android XML references (the entry's module directories in production).
     */
    fun find(project: Project, entry: CatalogEntry, kotlinScope: GlobalSearchScope, xmlScope: GlobalSearchScope): List<Reference> =
        findKotlin(project, entry, kotlinScope) + findXml(project, entry, xmlScope)

    /** Must run inside a write command. Returns the number of references renamed. */
    fun rename(project: Project, references: List<Reference>, old: CatalogEntry, newName: String): Int {
        val factory = KtPsiFactory(project)
        val newAccessor = CatalogLookup.accessorOf(newName)
        val oldXmlReference = xmlReference(old, old.name)
        val newXmlReference = xmlReference(old, newName)
        var renamed = 0
        for (reference in references) {
            when (reference) {
                is Reference.Kotlin -> reference.pointer.element?.let { ref ->
                    ref.getReferencedNameElement().replace(factory.createNameIdentifier(newAccessor))
                    renamed++
                }
                is Reference.Xml -> when (val element = reference.pointer.element) {
                    is XmlAttributeValue -> (element.parent as? XmlAttribute)?.takeIf { it.value?.trim() == oldXmlReference }?.let {
                        it.setValue(newXmlReference)
                        renamed++
                    }
                    is XmlTag -> if (element.value.trimmedText == oldXmlReference) {
                        element.value.text = newXmlReference
                        renamed++
                    }
                    else -> Unit
                }
            }
        }
        return renamed
    }

    // ---------------------------------------------------------------------------------------------------------
    // Kotlin

    private fun findKotlin(project: Project, entry: CatalogEntry, scope: GlobalSearchScope): List<Reference> {
        val accessor = CatalogLookup.accessorOf(entry.name)
        val psiManager = PsiManager.getInstance(project)
        val pointers = SmartPointerManager.getInstance(project)
        val result = mutableListOf<Reference>()
        PsiSearchHelper.getInstance(project).processAllFilesWithWord(accessor, scope, { candidate ->
            ProgressManager.checkCanceled()
            val file = candidate.virtualFile
            // Generated accessors (build/generated/...) are rewritten by the next Gradle run, never by us.
            if (candidate.fileType != KotlinFileType.INSTANCE || ProjectModules.isGenerated(project, file)) return@processAllFilesWithWord true
            val ktFile = psiManager.findFile(file) as? KtFile ?: return@processAllFilesWithWord true
            val fileModule = ProjectModules.moduleOf(project, file)
            ktFile.collectDescendantsOfType<KtNameReferenceExpression> { it.getReferencedName() == accessor }
                .filter { isAccessorOf(it, entry) && belongsTo(project, it, entry.modules, fileModule) }
                .forEach { result += Reference.Kotlin(pointers.createSmartPsiElementPointer(it)) }
            true
        }, true)
        return result
    }

    /** Whether [ref] is the name of a `Res`/`R` accessor of the entry's type, or of an accessor import. */
    private fun isAccessorOf(ref: KtNameReferenceExpression, entry: CatalogEntry): Boolean {
        val import = PsiTreeUtil.getParentOfType(ref, KtImportDirective::class.java)
        if (import != null) {
            // Only the last segment of `import my.app.res.<name>`; `R` fields are never imported one by one.
            return import.importedFqName?.shortName()?.asString() == ref.getReferencedName() &&
                import.importedReference?.let { it == ref || (it as? KtDotQualifiedExpression)?.selectorExpression == ref } == true
        }
        val qualified = ref.parent as? KtDotQualifiedExpression ?: return false
        if (qualified.selectorExpression != ref) return false
        val resolved = KmpResourceResolver.parseAccessor(qualified.text) ?: return false
        return resolved.xmlTag == entry.type.xmlTag
    }

    private fun belongsTo(project: Project, ref: KtNameReferenceExpression, modules: List<ModulePath>, fileModule: ModulePath?): Boolean {
        val declarationModule = ref.references.firstNotNullOfOrNull { resolveOrNull(it) }
            ?.let { declarationFile(it) }
            ?.let { ProjectModules.moduleOf(project, it) }
        val module = declarationModule ?: fileModule
        // Unknown module (e.g. files outside any Gradle project) keeps the textual match.
        return module == null || module in modules
    }

    /**
     * Resolves [reference], or null if resolving fails (e.g. broken code in the file).
     * Cancellation is rethrown: swallowing it would keep a cancelled search running.
     */
    private fun resolveOrNull(reference: PsiReference): PsiElement? = try {
        reference.resolve()
    } catch (e: Exception) {
        if (e is ControlFlowException || e is CancellationException) throw e
        null
    }

    /** The file that declares [target]; for classes from a jar (`R.jar`), the jar file itself. */
    private fun declarationFile(target: PsiElement): VirtualFile? {
        val file = (target.navigationElement ?: target).containingFile?.virtualFile ?: target.containingFile?.virtualFile ?: return null
        return if (file.fileSystem is JarFileSystem) VfsUtilCore.getVirtualFileForJar(file) else file
    }

    // ---------------------------------------------------------------------------------------------------------
    // XML

    private fun findXml(project: Project, entry: CatalogEntry, scope: GlobalSearchScope): List<Reference> {
        val target = xmlReference(entry, entry.name)
        val pointers = SmartPointerManager.getInstance(project)
        val psiManager = PsiManager.getInstance(project)
        val result = mutableListOf<Reference>()
        val files = FileTypeIndex.getFiles(XmlFileType.INSTANCE, scope)
        for (file in files) {
            ProgressManager.checkCanceled()
            if (!isAndroidXml(file) || ProjectModules.isGenerated(project, file)) continue
            val xml = psiManager.findFile(file) as? XmlFile ?: continue
            if (!xml.text.contains(target)) continue
            // The generated strings files are rewritten from the catalog anyway.
            if (xml.text.contains(GENERATED_MARKER)) continue
            PsiTreeUtil.collectElementsOfType(xml, XmlAttributeValue::class.java)
                .filter { it.value.trim() == target }
                .forEach { result += Reference.Xml(pointers.createSmartPsiElementPointer(it)) }
            PsiTreeUtil.collectElementsOfType(xml, XmlTag::class.java)
                .filter { it.subTags.isEmpty() && it.value.trimmedText == target }
                .forEach { result += Reference.Xml(pointers.createSmartPsiElementPointer(it)) }
        }
        return result
    }

    /** Layouts, menus, other resources and the manifest of Android source sets. */
    private fun isAndroidXml(file: VirtualFile): Boolean =
        file.name == "AndroidManifest.xml" || file.path.contains("/res/")

    /** `@string/name`, `@plurals/name` or `@array/name` (Android XML references use the name, dots included). */
    private fun xmlReference(entry: CatalogEntry, name: String): String {
        val folder = when (entry.type.xmlTag) {
            "plurals" -> "plurals"
            "string-array" -> "array"
            else -> "string"
        }
        return "@$folder/$name"
    }

    /** Header comment the Gradle generator writes into the files it owns. */
    private const val GENERATED_MARKER = "Generated by KMP Resources"
}
