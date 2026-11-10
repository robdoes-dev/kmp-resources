package dev.robdoes.kmpresources.ide.documentation

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogTestSupport

internal class CatalogDocumentationTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    fun testCatalogEntryIsDocumentedFromTheCatalog() {
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de-DE, fr-FR]
            strings:
              ":app/doc_key":
                modules: [":app"]
                context: "Shown on <the> start screen"
                values: { en-US: "Hello & welcome", de-DE: "Hallo" }
            """,
        )
        runInEdtAndWait { myFixture.configureByText("Main.kt", "val s = Res.string.doc_<caret>key") }

        val target = runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
            KmpDocumentationTargetProvider().documentationTarget(element, element)
        }
        assertTrue(target is CatalogDocumentationTarget)

        val html = runReadAction { target!!.computeDocumentation() }.toString()
        assertTrue(html, html.contains("Hello &amp; welcome"))
        assertTrue(html, html.contains("Hallo"))
        assertTrue("context is escaped", html.contains("Shown on &lt;the&gt; start screen"))
        assertTrue("missing translation is marked", html.contains("fr-FR"))
        assertTrue(html, html.contains(CatalogDocumentationTarget.OPEN_IN_CATALOG))

        // The link closes the popup and opens the catalog; it never resolves to another popup target.
        assertNull(KmpDocumentationLinkHandler().resolveLink(target!!, CatalogDocumentationTarget.OPEN_IN_CATALOG))
    }
}
