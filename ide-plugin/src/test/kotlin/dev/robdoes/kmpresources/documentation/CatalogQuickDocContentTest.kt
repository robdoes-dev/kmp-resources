package dev.robdoes.kmpresources.documentation

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.settings.KmpResourcesSettings

/**
 * Content of the quick documentation popup for catalog entries (docs/ide/code-insight.md:27-33):
 *
 * - "name, type and modules; the translator comment;"
 * - "the value in every locale – untranslated locales are marked *not translated*; for `translatable: false` only the
 *   default locale is shown;"
 * - "a link **Open in catalog →** that closes the popup and selects the entry in the table."
 */
internal class CatalogQuickDocContentTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private var showAll = true

    override fun setUp() {
        super.setUp()
        showAll = KmpResourcesSettings.getInstance().state.showTranslationsOnHover
        // The documented content is the default setting "Show all translations in the quick documentation: on".
        KmpResourcesSettings.getInstance().state.showTranslationsOnHover = true
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de, fr]
            strings:
              ":app/greeting": { modules: [":app"], context: "Start screen", values: { en: "Hello", de: "Hallo" } }
              ":app/brand": { modules: [":app"], translatable: false, values: { en: "Acme" } }
            """,
        )
    }

    override fun tearDown() {
        try {
            KmpResourcesSettings.getInstance().state.showTranslationsOnHover = showAll
        } finally {
            super.tearDown()
        }
    }

    private fun documentationOf(code: String): String {
        runInEdtAndWait { myFixture.configureByText("Main.kt", code) }
        return runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
            val target = KmpDocumentationTargetProvider().documentationTarget(element, element)
            assertTrue("catalog entries are documented from the catalog", target is CatalogDocumentationTarget)
            target!!.computeDocumentation().toString()
        }
    }

    /** The text between a locale's section header and the next section. */
    private fun section(html: String, locale: String): String? =
        Regex("""${Regex.escape(locale)}(?: \([^)]*\))?:?\s*</td>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)

    fun testShowsNameTypeModulesCommentAndEveryLocale() {
        val html = documentationOf("val s = Res.string.greet<caret>ing")
        assertTrue(html, html.contains("greeting"))
        assertTrue("type: $html", html.contains("string"))
        assertTrue("modules: $html", html.contains(":app"))
        assertTrue("translator comment: $html", html.contains("Start screen"))
        assertTrue(html, html.contains("Hello") && html.contains("Hallo"))
    }

    fun testUntranslatedLocaleIsMarkedNotTranslated() {
        val html = documentationOf("val s = Res.string.greet<caret>ing")
        val fr = section(html, "fr")
        assertNotNull("fr is listed: $html", fr)
        assertTrue("fr is marked as not translated: $fr", fr!!.contains("not translated"))
        assertFalse("translated locales are not marked: $html", section(html, "de")!!.contains("not translated"))
    }

    fun testNonTranslatableEntryShowsTheDefaultLocaleOnly() {
        val html = documentationOf("val s = Res.string.bra<caret>nd")
        assertTrue(html, html.contains("Acme"))
        assertNull("no de section: $html", section(html, "de"))
        assertNull("no fr section: $html", section(html, "fr"))
        assertFalse("no not-translated markers for a non-translatable entry: $html", html.contains("not translated"))
    }

    fun testHasOpenInCatalogLinkThatClosesThePopup() {
        val html = documentationOf("val s = Res.string.greet<caret>ing")
        assertTrue(html, Regex("""<a href='[^']+'>Open in catalog (→|&rarr;)</a>""").containsMatchIn(html))
        val link = Regex("""<a href='([^']+)'>Open in catalog""").find(html)!!.groupValues[1]
        val target = runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
            KmpDocumentationTargetProvider().documentationTarget(element, element)!!
        }
        // The link is handled by closing the popup and selecting the entry; it never opens another popup target.
        assertNull(KmpDocumentationLinkHandler().resolveLink(target, link))
    }
}
