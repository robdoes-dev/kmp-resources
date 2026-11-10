package dev.robdoes.kmpresources.ide.linter

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.psi.PsiElementVisitor
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.domain.model.ResourceType
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * An inspection tool for validating the usage of string and plural resource formatting in Kotlin Multiplatform.
 *
 * This inspection verifies that the number of provided format arguments in calls to `stringResource`
 * and `pluralStringResource` matches the expected number of arguments based on the corresponding
 * resource definitions in the project's XML files.
 *
 * The inspection ensures proper resource usage to prevent runtime errors due to mismatch in format arguments.
 *
 * The validation process involves:
 * - Resolving the reference to the resource being accessed.
 * - Locating the corresponding XML tag for the resource in the project files.
 * - Determining the expected number of formatting arguments from the XML tag.
 * - Comparing the expected and actual arguments provided in the code.
 *
 * If a mismatch is found, a problem is reported to the user with a descriptive message.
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

                if (functionName != "stringResource" && functionName != "pluralStringResource") return

                val valueArguments = expression.valueArguments
                if (valueArguments.isEmpty()) return

                val resourceArg = valueArguments[0].getArgumentExpression() ?: return

                val resolved = KmpResourceResolver.resolveReference(resourceArg) ?: return
                val expectedArgsCount = expectedArguments(expression, resolved) ?: return

                val providedArgsCount = if (functionName == "pluralStringResource") {
                    valueArguments.size - 2
                } else {
                    valueArguments.size - 1
                }

                val actualProvided = maxOf(0, providedArgsCount)

                if (expectedArgsCount != actualProvided) {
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
     * The number of format arguments the resource expects, or `null` if it is unknown.
     *
     * With a catalog this is a map lookup in the published catalog state (cheap on every keystroke, also in very large
     * projects). Only without a catalog, for names from files excluded by `.kmpresourcesignore` or for names the
     * catalog does not know, the XML definitions are read.
     */
    private fun expectedArguments(expression: KtCallExpression, resolved: KmpResourceResolver.ResolvedResource): Int? {
        val project = expression.project
        val state = CatalogLookup.loaded(project)
        if (state != null && !CatalogLookup.isIgnored(state, resolved.key, resolved.xmlTag)) {
            val module = ProjectModules.moduleOf(project, expression.containingFile?.originalFile?.virtualFile)
            val entry = CatalogLookup.find(state, resolved.key, resolved.xmlTag, module)
            // Names the catalog does not know (resources outside the catalog) fall back to their XML definition.
            if (entry != null) {
                return when (val value = entry.values[state.catalog.defaultLocale] ?: return null) {
                    is ResourceValue.Text -> FormatArgumentAnalyzer.countRequiredArguments(value.text)
                    is ResourceValue.Plural -> value.forms.values.maxOfOrNull(FormatArgumentAnalyzer::countRequiredArguments) ?: 0
                    is ResourceValue.StringArray -> null
                }
            }
        }
        val xmlTag = KmpResourceResolver.findXmlTags(project, resolved).firstOrNull() ?: return null
        return if (resolved.type == ResourceType.Plural) {
            xmlTag.findSubTags("item").maxOfOrNull { FormatArgumentAnalyzer.countRequiredArguments(it.value.text) } ?: 0
        } else {
            FormatArgumentAnalyzer.countRequiredArguments(xmlTag.value.text)
        }
    }
}