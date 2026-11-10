package dev.robdoes.kmpresources.ide.refactoring

import com.intellij.openapi.components.service
import dev.robdoes.kmpresources.core.application.service.ResourceSystemDetectionService
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

// PSI updaters used by the catalog rename (CatalogEditor) to rewrite `Res.*` references and their imports.

/**
 * Provides functionality to update usage references of resource keys in Kotlin files.
 *
 * This object is responsible for identifying and replacing references to an old resource key with a new one
 * in a given Kotlin file. It uses the detected resource system and import contexts to ensure accurate
 * updates within the file's scope.
 */
internal object KotlinUsageUpdater {

    /**
     * Updates all usages of a resource key in the given Kotlin file.
     *
     * This method identifies and replaces all references to the specified old resource key
     * within the provided Kotlin file, using the new resource key. It handles cases where
     * the old key is explicitly imported or referenced through a fully qualified name.
     *
     * @param ktFile The Kotlin file where usages of the resource key need to be updated.
     * @param psiFactory A factory instance for creating Kotlin PSI elements.
     * @param resourceType The type of the resource (e.g., "string", "string-array").
     * @param oldKey The name of the resource key to be replaced.
     * @param newKey The new name of the resource key to replace the old one.
     */
    fun updateUsages(ktFile: KtFile, psiFactory: KtPsiFactory, resourceType: String, oldKey: String, newKey: String) {
        val detectionService = ktFile.project.service<ResourceSystemDetectionService>()
        val system = detectionService.detectSystem(ktFile.virtualFile)

        val ktType = if (resourceType == "string-array") "array" else resourceType

        val fullOldReference = "${system.kotlinReferenceClass}.$ktType.$oldKey"

        val isImported = ktFile.importDirectives.any { it.importedName?.asString() == oldKey }

        val references = ktFile.collectDescendantsOfType<KtNameReferenceExpression> {
            if (it.text != oldKey) return@collectDescendantsOfType false
            if (it.parent is KtImportDirective) return@collectDescendantsOfType false
            it.parent.text == fullOldReference || isImported
        }

        for (ref in references) {
            ref.replace(psiFactory.createNameIdentifier(newKey))
        }
    }
}

/**
 * Utility object for updating import statements in Kotlin files.
 *
 * This object provides functionality for replacing occurrences of an old import key
 * with a new import key in a Kotlin file. It is designed to work as part
 * of a larger resource renaming operation, ensuring that import directives
 * and relevant references in the file are updated consistently.
 */
internal object KotlinImportUpdater {
    /**
     * Updates the import directives in the given Kotlin file by replacing occurrences of the old key with the new key.
     *
     * This method searches for all import directives in the specified Kotlin file that reference the given old key.
     * Any matching import directives are updated by replacing the corresponding key with the new key. Only the
     * last occurrence of the old key in each matching directive is replaced.
     *
     * @param ktFile The Kotlin file whose import directives are to be updated.
     * @param psiFactory A factory instance used to create new PSI elements, such as the updated key.
     * @param oldKey The existing resource key to be replaced in the import directives.
     * @param newKey The new resource key to replace the old key.
     */
    fun updateImports(ktFile: KtFile, psiFactory: KtPsiFactory, oldKey: String, newKey: String) {
        val imports = ktFile.importDirectives.filter { it.importedName?.asString() == oldKey }
        for (import in imports) {
            val importedRef = import.importedReference ?: continue
            val nameExpressions = importedRef.collectDescendantsOfType<KtNameReferenceExpression> { it.text == oldKey }
            nameExpressions.lastOrNull()?.replace(psiFactory.createNameIdentifier(newKey))
        }
    }
}
