package dev.robdoes.kmpresources.ide.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.psi.xml.XmlTag
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogTestSupport

internal class KmpGotoDeclarationHandlerTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        super.setUp()
        runInEdtAndWait {
            myFixture.addFileToProject(
                "composeResources/values/strings.xml",
                """<resources><string name="target_key">Target Value</string></resources>""",
            )
        }
    }

    private fun targetFor(code: String): PsiElement? {
        runInEdtAndWait { myFixture.configureByText("MainScreen.kt", code) }
        return runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)
            KmpGotoDeclarationHandler().getGotoDeclarationTargets(element, myFixture.caretOffset, myFixture.editor)?.firstOrNull()
        }
    }

    fun testCatalogEntryOpensTheCatalog() {
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US]
            strings:
              ":app/target_key": { modules: [":app"], values: { en-US: "Target Value" } }
            """,
        )
        val target = targetFor("val text = Res.string.tar<caret>get_key")
        assertTrue("catalog entries navigate to the catalog, not the generated XML", target is CatalogEntryTarget)
        assertEquals("target_key", (target as CatalogEntryTarget).name)
    }

    fun testWithoutCatalogJumpsToTheXmlDefinition() {
        CatalogTestSupport.useNoCatalog(project)
        val target = targetFor("val text = Res.string.tar<caret>get_key")
        assertTrue(target is XmlTag)
        assertEquals("target_key", runReadAction { (target as XmlTag).getAttributeValue("name") })
    }
}
