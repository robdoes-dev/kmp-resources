package dev.robdoes.kmpresources.ide.linter

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElementVisitor
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.FormatArgs
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.domain.model.AndroidNativeSystem
import dev.robdoes.kmpresources.domain.model.ResourceType
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * An inspection tool for validating the usage of string and plural resource formatting in Kotlin Multiplatform.
 *
 * This inspection verifies that the number of provided format arguments in calls to `stringResource`,
 * `pluralStringResource` and `getString` (Compose `getString(Res.string.x, …)` and Android
 * `context.getString(R.string.x, …)`) matches the expected number of arguments based on the corresponding
 * resource definitions in the catalog or the project's XML files.
 *
 * The expected count follows the platform of the reference ([FormatArgs]): `Res.*` uses the Compose Multiplatform
 * rules (only `%<n>$s` / `%<n>$d` take an argument), `R.*` uses `java.util.Formatter`. Calls whose argument count is
 * unknown at the call site (spread arguments, `formatArgs` arrays of unknown size) are not reported.
 *
 * This class extends `LocalInspectionTool` and functions within IntelliJ-based IDEs
 * to provide real-time inspection feedback in the editor.
 */
internal class KmpFormatInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        return object : KtVisitorVoid() {

            override fun visitCallExpression(expression: KtCallExpression) {
                super.visitCallExpression(expression)

                val callee = expression.calleeExpression ?: return
                val functionName = callee.text
                val fixedParameters = FIXED_PARAMETERS[functionName] ?: return

                val valueArguments = expression.valueArguments
                if (valueArguments.isEmpty()) return

                val resourceArg = (valueArguments.firstOrNull { it.name() in RESOURCE_PARAMETERS } ?: valueArguments.firstOrNull { !it.isNamed() })
                    ?.getArgumentExpression() as? KtDotQualifiedExpression ?: return

                val resolved = KmpResourceResolver.resolveReference(resourceArg) ?: return
                val texts = formatTexts(expression, resolved) ?: return
                val actualProvided = providedArguments(valueArguments, fixedParameters) ?: return

                val platform = if (resolved.system == AndroidNativeSystem) ResourcePlatform.ANDROID else ResourcePlatform.COMPOSE
                val expectedArgsCount = texts.maxOfOrNull { FormatArgs.requiredArgumentCount(it, platform) } ?: 0
                // Compose shows unsupported specifiers such as `%1$.2f` literally and ignores their argument; passing the
                // argument the `java.util.Formatter` reading expects is therefore not a mistake at the call site. The
                // catalog validator warns about the specifier itself.
                val tolerated = texts.maxOfOrNull { FormatArgs.requiredArgumentCount(it, ResourcePlatform.ANDROID) } ?: 0

                if (actualProvided != expectedArgsCount && !(platform == ResourcePlatform.COMPOSE && actualProvided == tolerated)) {
                    val message = KmpResourcesBundle.message(
                        "inspection.format.args.mismatch",
                        functionName,
                        expectedArgsCount,
                        actualProvided
                    )

                    holder.registerProblem(callee, message)
                }
            }
        }
    }

    /**
     * The number of format arguments passed in [arguments], or `null` if it is unknown at the call site (spread
     * arguments, or a named `formatArgs` that is not a literal `arrayOf(…)` without spread elements).
     *
     * @param fixedParameters how many leading parameters (resource, quantity) precede the format arguments.
     */
    private fun providedArguments(arguments: List<KtValueArgument>, fixedParameters: Int): Int? {
        var count = 0
        var positional = 0
        arguments.forEach { argument ->
            val name = argument.name()
            when {
                name == FORMAT_ARGS -> {
                    val array = argument.getArgumentExpression() as? KtCallExpression ?: return null
                    if (array.calleeExpression?.text != "arrayOf" || array.valueArguments.any { it.getSpreadElement() != null }) return null
                    count += array.valueArguments.size
                }
                argument.getSpreadElement() != null -> return null
                name != null -> Unit
                else -> positional++
            }
        }
        val namedFixed = arguments.count { it.name() in RESOURCE_PARAMETERS || it.name() == QUANTITY }
        return count + maxOf(0, positional - (fixedParameters - namedFixed))
    }

    private fun KtValueArgument.name(): String? = getArgumentName()?.asName?.asString()

    /**
     * The texts whose placeholders define the expected argument count (one text, or all plural forms), or `null` if
     * they are unknown.
     *
     * With a catalog this is a map lookup in the published catalog state (cheap on every keystroke, also in very large
     * projects). Only without a catalog, for names from files excluded by `.kmpresourcesignore` or for names the
     * catalog does not know, the XML definitions are read.
     */
    private fun formatTexts(expression: KtCallExpression, resolved: KmpResourceResolver.ResolvedResource): List<String>? {
        val project = expression.project
        val state = CatalogLookup.loaded(project)
        if (state != null && !CatalogLookup.isIgnored(state, resolved.key, resolved.xmlTag)) {
            val module = ProjectModules.moduleOf(project, expression.containingFile?.originalFile?.virtualFile)
            val entry = CatalogLookup.find(state, resolved.key, resolved.xmlTag, module)
            // Names the catalog does not know (resources outside the catalog) fall back to their XML definition.
            if (entry != null) {
                return when (val value = entry.values[state.catalog.defaultLocale] ?: return null) {
                    is ResourceValue.Text -> listOf(value.text)
                    is ResourceValue.Plural -> value.forms.values.toList()
                    is ResourceValue.StringArray -> null
                }
            }
        }
        val xmlTag = KmpResourceResolver.findXmlTags(project, resolved).firstOrNull() ?: return null
        return if (resolved.type == ResourceType.Plural) {
            xmlTag.findSubTags("item").map { it.value.text }
        } else {
            listOf(xmlTag.value.text)
        }
    }

    private companion object {
        /** Inspected functions → number of leading parameters before the format arguments. */
        val FIXED_PARAMETERS = mapOf("stringResource" to 1, "getString" to 1, "pluralStringResource" to 2)

        /** Parameter names of the resource argument (Compose `resource`, Android `resId` / `id`). */
        val RESOURCE_PARAMETERS = setOf("resource", "resId", "id")

        /** Parameter name of the plural quantity. */
        const val QUANTITY = "quantity"

        /** Parameter name of the vararg format arguments. */
        const val FORMAT_ARGS = "formatArgs"
    }
}
