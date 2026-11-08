package dev.robdoes.kmpresources.catalog.ui

import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.core.ignore.IgnoredResources
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogLayout

internal class CatalogTableModelTest : BasePlatformTestCase() {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val settings = ModulePath.parse(":feature:settings")

    private fun state(): CatalogState.Loaded {
        val city = CatalogEntry(":feature:settings/city_vienna", ResourceType.STRING, listOf(settings), mapOf(en to ResourceValue.Text("Vienna")))
        val ignored = IgnoredResources.read(
            settings, ResourcePlatform.COMPOSE, "values", "feature/settings/src/commonMain/composeResources/values/timezones.xml",
            "timezones.xml", """<resources><string name="tz_europe_vienna">Vienna</string></resources>""",
        ) + IgnoredResources.read(
            settings, ResourcePlatform.COMPOSE, "values-de", "feature/settings/src/commonMain/composeResources/values-de/timezones.xml",
            "timezones.xml", """<resources><string name="tz_europe_vienna">Wien</string></resources>""",
        )
        return CatalogState.Loaded(
            Catalog(en, listOf(en, de), mapOf(city.id to city)), emptyList(), LightVirtualFile("kmp-resources.yml"), emptyList(),
            CatalogLayout.INLINE, ignored,
        )
    }

    fun testIgnoredResourcesBecomeReadOnlyRowsWithMergedLocales() {
        val model = CatalogTableModel().apply { setState(state()) }
        assertEquals(2, model.rowCount)

        model.setFilter(CatalogFilter.IGNORED, "")
        assertEquals(1, model.rowCount)
        val row = model.rowAt(0)
        assertEquals(RowStatus.IGNORED, row.status)
        assertEquals("timezones.xml", row.ignored!!.rule)
        assertEquals(mapOf(en to ResourceValue.Text("Vienna"), de to ResourceValue.Text("Wien")), row.entry.values)
    }

    fun testDuplicatesIncludeIgnoredResources() {
        val model = CatalogTableModel().apply { setState(state()) }
        model.setFilter(CatalogFilter.DUPLICATES, "")
        assertEquals(2, model.rowCount)
        assertEquals("both rows are one group", model.groupOf(0), model.groupOf(1))

        val html = CatalogEntryHtml.render(model.rowAt(0).takeIf { it.ignored != null } ?: model.rowAt(1), model.locales, links = true)!!
        assertTrue(html, html.contains("timezones.xml"))
    }
}
