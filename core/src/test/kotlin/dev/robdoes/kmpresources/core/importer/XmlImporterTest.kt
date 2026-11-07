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
        assertEquals(listOf(hashtag, timer), save.modules, "identical definitions are merged into one shared entry")
        assertEquals(setOf("save", ":feature:timer/timer", ":feature:hashtag/button_save", ":androidApp/app_name", ":androidApp/dont"), catalog.entries.keys)
        assertEquals(mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern")), save.values)
        assertEquals(false, catalog.entries.getValue(":androidApp/app_name").translatable)
        assertEquals(ResourceValue.Text("Don't"), catalog.entries.getValue(":androidApp/dont").values[en])

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
        assertEquals(listOf(":feature:hashtag/button_save", "save"), result.report.duplicates.single().keys)
        assertEquals(listOf("save"), catalog.entries.getValue(":feature:hashtag/button_save").duplicates)
        assertEquals(listOf(":feature:hashtag/button_save"), save.duplicates)
        assertTrue(result.report.skipped.single().contains("values-night"))
        assertEquals(emptyList(), result.report.legacyEscapes, "\\' in Android files is correct escaping")
    }

    @Test
    fun `reports old escapes in compose files without changing them`() {
        val result = XmlImporter.import(listOf(compose(timer, "values", """<string name="dont">Don\'t</string>""")), en)
        assertEquals(ResourceValue.Text("Don\\'t"), result.catalog.entries.getValue(":feature:timer/dont").values[en])
        assertTrue(result.report.legacyEscapes.single().contains("'dont'"))
        assertTrue(result.report.isSafeToApply)
    }

    @Test
    fun `different definitions of the same name become module-qualified entries without blocking`() {
        val result = XmlImporter.import(
            listOf(
                compose(timer, "values", """<string name="title">Timer</string>"""),
                compose(hashtag, "values", """<string name="title">Hashtags</string>"""),
                compose(app, "values", """<string name="title">Timer</string>"""),
            ),
            en,
        )
        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
        assertEquals(NameClash("title", listOf(":androidApp/title", ":feature:hashtag/title")), result.report.clashes.single())
        val shared = result.catalog.entries.getValue(":androidApp/title")
        assertEquals(listOf(app, timer), shared.modules)
        assertEquals("title", shared.name)
        assertEquals(ResourceValue.Text("Hashtags"), result.catalog.entries.getValue(":feature:hashtag/title").values[en])

        val problems = dev.robdoes.kmpresources.core.validate.CatalogValidator().validate(result.catalog)
        assertEquals(setOf(":androidApp/title", ":feature:hashtag/title"), problems.filter { it.code == "name-clash" }.map { it.key }.toSet())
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

    @Test
    fun `shared entries respect each module's own source set`() {
        val infra = ModulePath.parse(":core:infra")
        val sources = listOf(
            ImportSource(app, ResourcePlatform.ANDROID, "main", "values", "strings.xml", """<resources><string name="channel">Timers</string><string name="app">App</string></resources>"""),
            ImportSource(infra, ResourcePlatform.ANDROID, "androidMain", "values", "strings.xml", """<resources><string name="channel">Timers</string></resources>"""),
        )
        val result = XmlImporter.import(sources, en)
        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
        val channel = result.catalog.entries.getValue("channel")
        assertEquals(listOf(app, infra), channel.modules)
        assertEquals(null, channel.sourceSet, "the source set belongs to the module, not to the entry")
        assertEquals(mapOf(app to "main", infra to "androidMain"), XmlImporter.moduleSourceSets(sources))
    }
}
