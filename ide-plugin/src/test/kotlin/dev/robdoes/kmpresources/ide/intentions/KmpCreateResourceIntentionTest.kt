package dev.robdoes.kmpresources.ide.intentions

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogTestSupport

internal class KmpCreateResourceIntentionTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private val catalog = """
        schemaVersion: 1
        defaultLocale: en-US
        locales: [en-US]
        strings:
          ":app/existing_key": { modules: [":app"], values: { en-US: "Existing" } }
        """

    private fun availableOn(code: String): Boolean {
        runInEdtAndWait { myFixture.configureByText("MainScreen.kt", code) }
        return runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
            KmpCreateResourceIntention().isAvailable(project, myFixture.editor, element)
        }
    }

    fun testAvailableForAReferenceWithoutCatalogEntry() {
        CatalogTestSupport.useCatalog(project, catalog)
        assertTrue(availableOn("val t = Res.string.missin<caret>g_key"))
    }

    fun testNotAvailableForAnExistingEntry() {
        CatalogTestSupport.useCatalog(project, catalog)
        assertFalse(availableOn("val t = Res.string.existin<caret>g_key"))
    }

    fun testNotAvailableWithoutCatalog() {
        // The XML files are generated from the catalog; without one there is nothing to create the entry in.
        CatalogTestSupport.useNoCatalog(project)
        assertFalse(availableOn("val t = Res.string.missin<caret>g_key"))
    }

    fun testNotAvailableOutsideResourceReferences() {
        CatalogTestSupport.useCatalog(project, catalog)
        assertFalse(availableOn("val t = some.other.ref<caret>erence"))
    }
}
