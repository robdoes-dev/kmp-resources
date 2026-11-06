package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class XmlImporterTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")
    private val timer = ModulePath.parse(":feature:timer")
    private val hashtag = ModulePath.parse(":feature:hashtag")
    private val app = ModulePath.parse(":androidApp")

    private fun compose(module: ModulePath, folder: String, xml: String, fileName: String = "strings.xml") =
        ImportSource(module, ResourcePlatform.COMPOSE, "commonMain", folder, fileName, "<resources>$xml</resources>")

    private fun android(module: ModulePath, folder: String, xml: String) =
        ImportSource(module, ResourcePlatform.ANDROID, "main", folder, "strings.xml", "<resources>$xml</resources>")

    @Test
    fun `merges identical keys of several modules into one entry`() {
        val result = XmlImporter.import(
            listOf(
                compose(timer, "values", """<string name="save">Save</string><string name="timer">Timer</string>"""),
                compose(timer, "values-de-rDE", """<string name="save">Speichern</string>"""),
                compose(hashtag, "values", """<string name="save">Save</string><string name="button_save">Save</string>""", fileName = "string.xml"),
                compose(hashtag, "values-de-rDE", """<string name="save">Speichern</string>"""),
                android(app, "values", """<string name="app_name" translatable="false">Momentum</string><string name="dont">Don\'t</string>"""),
                android(app, "values-night", """<string name="x">y</string>"""),
            ),
            en,
        )
        val catalog = result.catalog
        assertEquals(listOf(en, de), catalog.locales)
        val save = catalog.entries.getValue("save")
        assertEquals(listOf(hashtag, timer), save.modules)
        assertEquals(mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern")), save.values)
        assertEquals(false, catalog.entries.getValue("app_name").translatable)
        assertEquals(ResourceValue.Text("Don't"), catalog.entries.getValue("dont").values[en])

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
        assertEquals(listOf("button_save", "save"), result.report.duplicates.single().keys)
        assertTrue(result.report.skipped.single().contains("values-night"))
    }

    @Test
    fun `different definitions of the same key block the import`() {
        val result = XmlImporter.import(
            listOf(
                compose(timer, "values", """<string name="title">Timer</string>"""),
                compose(hashtag, "values", """<string name="title">Hashtags</string>"""),
                compose(app, "values", """<string name="title">Timer</string>"""),
            ),
            en,
        )
        assertEquals(KeyConflict("title", listOf(app, timer), listOf(hashtag)), result.report.conflicts.single())
        assertFalse(result.report.isSafeToApply)
        assertTrue(result.report.blocking.any { ":feature:hashtag" in it && "would change" in it }, result.report.blocking.joinToString("\n"))
    }

    @Test
    fun `markup and translation-only keys block the import`() {
        val result = XmlImporter.import(
            listOf(
                android(app, "values", """<string name="bold">Hello <b>World</b></string>"""),
                android(app, "values-de-rDE", """<string name="only_de">Nur Deutsch</string>"""),
            ),
            en,
        )
        assertFalse(result.report.isSafeToApply)
        assertTrue(result.report.blocking.any { "markup" in it })
        assertTrue(result.report.blocking.any { "missing: only_de" in it }, result.report.blocking.joinToString("\n"))
    }

    @Test
    fun `imported catalog survives a YAML round trip`() {
        val result = XmlImporter.import(
            listOf(
                compose(timer, "values", """<string name="save">Save "it"</string><plurals name="days"><item quantity="one">%d day</item><item quantity="other">%d days</item></plurals>"""),
                compose(timer, "values-de-rDE", """<string name="save">Speichern</string>"""),
            ),
            en,
        )
        val files = CatalogWriter().write(result.catalog, CatalogLayout.INLINE)
        val parsed = assertIs<CatalogParseResult.Success>(CatalogParser().parse(CatalogSource("kmp-resources.yml", files.values.single())))
        assertEquals(result.catalog, parsed.catalog)
    }
}
