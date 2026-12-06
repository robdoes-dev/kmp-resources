package dev.robdoes.kmpresources.ide.linter

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogTestSupport

internal class KmpFormatInspectionCatalogTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    /** The light project is shared between test classes: leave it without a catalog for the next ones. */
    override fun tearDown() {
        try {
            CatalogTestSupport.useNoCatalog(project)
        } finally {
            super.tearDown()
        }
    }

    fun testArgumentsAreCheckedAgainstTheCatalogWithoutXmlFiles() {
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US]
            strings:
              ":app/greeting": { modules: [":app"], values: { en-US: "Hello %1${'$'}s, you have %2${'$'}d tasks" } }
            """,
        )
        val problems = runInEdtAndGet {
            myFixture.enableInspections(KmpFormatInspection())
            myFixture.configureByText(
                "Screen.kt",
                """
                fun ok() = stringResource(Res.string.greeting, "Ada", 3)
                fun missing() = stringResource(Res.string.greeting, "Ada")
                """.trimIndent(),
            )
            myFixture.doHighlighting().filter { it.description?.startsWith("KMP Resource:") == true }
        }
        assertEquals("only the call with one argument too few is flagged", 1, problems.size)
        runInEdtAndWait { assertTrue(myFixture.editor.document.getLineNumber(problems.single().startOffset) == 1) }
    }
}
