package dev.robdoes.kmpresources.ide.folding

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.ide.documentation.CatalogDocumentationTarget
import dev.robdoes.kmpresources.settings.KmpResourcesSettings

internal class ResourceFoldingBuilderTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private val settings get() = KmpResourcesSettings.getInstance().state
    private var saved: Triple<Boolean, String?, Boolean>? = null

    override fun setUp() {
        super.setUp()
        saved = Triple(settings.foldResourceReferences, settings.previewLocale, settings.showTranslationsOnHover)
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de, fr]
            strings:
              ":app/greeting": { modules: [":app"], values: { en-US: "Hello", de: "Hallo", fr: "Bonjour" } }
              ":app/items": { type: plural, modules: [":app"], values: { en-US: { one: "%d item", other: "%d items" } } }
              ":app/list": { type: array, modules: [":app"], values: { en-US: ["a", "b"] } }
            """,
        )
    }

    override fun tearDown() {
        try {
            saved?.let { (fold, locale, hover) ->
                settings.foldResourceReferences = fold; settings.previewLocale = locale; settings.showTranslationsOnHover = hover
            }
        } finally {
            super.tearDown()
        }
    }

    private fun placeholders(code: String): List<String> {
        runInEdtAndWait { myFixture.configureByText("Screen.kt", code) }
        return runReadAction {
            ResourceFoldingBuilder().buildFoldRegions(myFixture.file, myFixture.editor.document, false).map { it.placeholderText!! }
        }
    }

    fun testFoldsStringsAndPluralsToThePreviewLocale() {
        settings.foldResourceReferences = true
        settings.previewLocale = "de-DE" // matched to the catalog locale "de"
        val folds = placeholders("val a = Res.string.greeting\nval b = R.plurals.items\nval c = Res.array.list\nval d = android.R.string.ok")
        assertEquals(listOf("\"Hallo\"", "\"%d items\""), folds)
    }

    fun testFallsBackToTheDefaultLocaleAndIsOffByDefault() {
        settings.foldResourceReferences = true
        settings.previewLocale = "it"
        assertEquals(listOf("\"Hello\""), placeholders("val a = Res.string.greeting"))
        settings.foldResourceReferences = false
        assertEquals(emptyList<String>(), placeholders("val a = Res.string.greeting"))
    }

    fun testCompactQuickDocumentationShowsOnlyDefaultAndPreviewLocale() {
        settings.previewLocale = "fr"
        assertEquals("fr", CatalogLookup.previewLocale(CatalogLookup.loaded(project)!!).value)
        settings.showTranslationsOnHover = false
        val html = runReadAction { CatalogDocumentationTarget(project, ":app/greeting").computeDocumentation() }.toString()
        assertTrue(html, html.contains("Bonjour") && html.contains("Hello"))
        assertFalse("de is hidden in compact mode", html.contains("Hallo"))
    }
}
