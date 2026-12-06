package dev.robdoes.kmpresources.catalog

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.core.model.ModulePath

internal class CatalogLookupTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private fun state() = CatalogTestSupport.useCatalog(
        project,
        """
        schemaVersion: 1
        defaultLocale: en-US
        locales: [en-US, de-DE]
        strings:
          ":app/title": { modules: [":app"], values: { en-US: "App" } }
          ":feature:a/title": { modules: [":feature:a"], values: { en-US: "Feature" } }
          ":app/settings.header": { modules: [":app"], values: { en-US: "Settings" } }
        """,
    )

    fun testPrefersTheEntryOfTheReferencingModule() {
        val state = state()
        assertEquals(":feature:a/title", CatalogLookup.find(state, "title", "string", ModulePath.parse(":feature:a"))?.id)
        assertEquals(":app/title", CatalogLookup.find(state, "title", "string", ModulePath.parse(":app"))?.id)
    }

    fun testFallsBackToAnyEntryWhenTheModuleIsUnknown() {
        assertNotNull(CatalogLookup.find(state(), "title", "string", null))
    }

    fun testMatchesTheComposeAccessorOfDottedNames() {
        assertEquals(":app/settings.header", CatalogLookup.find(state(), "settings_header", "string", null)?.id)
    }

    fun testTypeAndUnknownNamesDoNotMatch() {
        val state = state()
        assertNull(CatalogLookup.find(state, "title", "plurals", null))
        assertNull(CatalogLookup.find(state, "nope", "string", null))
        assertNull(CatalogLookup.find(state, "title", "not-a-resource", null))
    }
}
