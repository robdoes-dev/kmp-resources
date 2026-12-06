package dev.robdoes.kmpresources.catalog

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.catalog.ui.CatalogEntryHtml
import dev.robdoes.kmpresources.catalog.ui.CatalogRow
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlinx.coroutines.runBlocking

internal class CatalogUsageFinderTest : BasePlatformTestCase() {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")

    private fun entry(id: String, en: String, de: String, module: String = ":app") = CatalogEntry(
        id, ResourceType.STRING, listOf(ModulePath.parse(module)),
        mapOf(this.en to ResourceValue.Text(en), this.de to ResourceValue.Text(de)),
    )

    fun testFindsUnusedEntries() {
        myFixture.addFileToProject(
            "app/src/commonMain/kotlin/Screen.kt",
            """
            import androidx.compose.runtime.Composable
            fun screen() { stringResource(Res.string.save); Res.plurals.days }
            """.trimIndent(),
        )
        val catalog = Catalog(
            en, listOf(en, de),
            listOf(entry("save", "Save", "Speichern"), entry(":app/unused_text", "Old", "Alt")).associateBy { it.id },
        )
        val unused = runBlocking { CatalogUsageFinder.unusedEntryIds(project, catalog) }
        assertEquals(setOf(":app/unused_text"), unused)
    }

    fun testDetailHtmlShowsClashVariantsWithHighlightedDifferences() {
        val auth = entry(":auth/save", "Save", "Speichern", ":auth")
        val task = entry(":task/save", "Save", "Sichern", ":task")
        val row = CatalogRow(auth, emptyList(), clashVariants = listOf(task), duplicateEntries = emptyList(), unused = false)

        val html = CatalogEntryHtml.render(row, listOf(en, de), links = true)!!

        assertTrue(html.contains("<b>:auth/save</b>"))
        assertTrue(html.contains("href='entry::task/save'"))
        assertTrue("differing German cell is highlighted", Regex("<td style='background:#[0-9a-fA-F]+'>Sichern</td>").containsMatchIn(html))
        assertFalse("identical English cell is not highlighted", Regex("<td style='background:#[0-9a-fA-F]+'>Save</td>").containsMatchIn(html))
        assertTrue(html.contains("<td>Save</td>"))
    }
}
