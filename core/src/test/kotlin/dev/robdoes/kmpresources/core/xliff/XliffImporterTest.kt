package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class XliffImporterTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val module = ModulePath.parse(":app")

    private fun entry(id: String, value: ResourceValue, vararg more: Pair<LocaleTag, ResourceValue>, translatable: Boolean = true) =
        CatalogEntry(id, value.type, listOf(module), mapOf(en to value) + more, translatable = translatable)

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de),
        entries = sortedMapOf(
            "save" to entry("save", ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern")),
            "greeting" to entry("greeting", ResourceValue.Text("Hello %1\$s")),
            "brand" to entry("brand", ResourceValue.Text("Momentum"), translatable = false),
            "items" to entry("items", ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item", PluralCategory.OTHER to "%d items"))),
            "days" to entry("days", ResourceValue.StringArray(listOf("Mon", "Tue")), de to ResourceValue.StringArray(listOf("Mo", "Di"))),
        ),
    )

    private fun xliff(units: String, target: String? = "de", source: String = "en") = """
        <?xml version="1.0" encoding="UTF-8"?>
        <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
          <file original="x" datatype="plaintext" source-language="$source"${target?.let { " target-language=\"$it\"" } ?: ""}>
            <body>$units</body>
          </file>
        </xliff>
    """.trimIndent()

    private fun unit(key: String, source: String, target: String?) =
        """<trans-unit id="$key" resname="$key"><source>$source</source>${target?.let { "<target>$it</target>" } ?: ""}</trans-unit>"""

    private fun import(units: String, options: XliffImportOptions = XliffImportOptions()) =
        XliffImporter.import(catalog, XliffReader.read(xliff(units)), options)

    @Test
    fun `reports new, changed and unchanged translations`() {
        val result = import(
            unit("save", "Save", "Sichern") + unit("greeting", "Hello %1\$s", "Hallo %1\$s") +
                unit("days[0]", "Mon", "Mo") + unit("days[1]", "Tue", "Di"),
        )
        assertEquals(listOf("greeting"), result.report.added)
        assertEquals(listOf("save"), result.report.changed)
        assertEquals(listOf("days"), result.report.unchanged)
        assertEquals(ResourceValue.Text("Sichern"), result.catalog.entries.getValue("save").values[de])
        assertEquals(ResourceValue.Text("Save"), result.catalog.entries.getValue("save").values[en])
    }

    @Test
    fun `a source text that changed since the export is flagged and not applied`() {
        val result = import(unit("save", "Store", "Ablegen"))
        assertEquals(1, result.report.sourceChanged.size)
        assertContains(result.report.sourceChanged.single(), "exported \"Store\", now \"Save\"")
        assertSame(catalog, result.catalog)
    }

    @Test
    fun `format argument mismatches found by the validator are not applied`() {
        val result = import(unit("greeting", "Hello %1\$s", "Hallo %1\$d %2\$s"))
        assertEquals(1, result.report.formatMismatches.size)
        assertContains(result.report.formatMismatches.single(), "unexpected argument(s) #2")
        assertFalse(result.report.hasChanges)
    }

    @Test
    fun `unknown ids, non-translatable entries and empty targets are reported, never applied`() {
        val result = import(unit("nope", "x", "y") + unit("brand", "Momentum", "Schwung") + unit("save", "Save", "") + unit("greeting", "Hello %1\$s", null))
        assertEquals(listOf("nope"), result.report.unknownIds)
        assertEquals(listOf("brand"), result.report.notTranslatable)
        assertEquals(listOf("save", "greeting"), result.report.untranslated)
        assertSame(catalog, result.catalog)
    }

    @Test
    fun `plural forms are merged by CLDR keyword or gettext index`() {
        val byKeyword = import(unit("items[one]", "%d item", "%d Element"))
        assertEquals(ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Element")), byKeyword.catalog.entries.getValue("items").values[de])

        // German uses one, other: index 1 is "other", whose source is the English "other" form.
        val byIndex = XliffImporter.import(byKeyword.catalog, XliffReader.read(xliff(unit("items[1]", "%d items", "%d Elemente"))))
        assertEquals(
            ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Element", PluralCategory.OTHER to "%d Elemente")),
            byIndex.catalog.entries.getValue("items").values[de],
        )
    }

    @Test
    fun `a plural form the default language lacks uses the default other form as source`() {
        val pl = LocaleTag.parse("pl")
        val exported = XliffReader.read(XliffExporter.export(catalog.copy(locales = catalog.locales + pl), pl)).files.single().units
        assertEquals(
            listOf("items[one]" to "%d item", "items[few]" to "%d items", "items[many]" to "%d items", "items[other]" to "%d items"),
            exported.filter { it.key.startsWith("items") }.map { it.key to it.source },
        )
    }

    @Test
    fun `array items missing in the file are taken from the existing translation, otherwise the array is incomplete`() {
        val partial = import(unit("days[1]", "Tue", "Die"))
        assertEquals(ResourceValue.StringArray(listOf("Mo", "Die")), partial.catalog.entries.getValue("days").values[de])

        val noTranslation = XliffImporter.import(
            catalog.copy(entries = catalog.entries + ("days" to entry("days", ResourceValue.StringArray(listOf("Mon", "Tue"))))),
            XliffReader.read(xliff(unit("days[0]", "Mon", "Mo"))),
        )
        assertEquals(listOf("days"), noTranslation.report.incomplete)
    }

    @Test
    fun `module-qualified ids are matched by resname`() {
        val id = ":feature:auth/save"
        val qualified = catalog.copy(entries = catalog.entries + (id to entry(id, ResourceValue.Text("Save"))))
        val result = XliffImporter.import(qualified, XliffReader.read(xliff("""<trans-unit id="u1" resname="$id"><source>Save</source><target>Sichern</target></trans-unit>""")))
        assertEquals(listOf(id), result.report.added)
    }

    @Test
    fun `inline codes without text are rejected, placeholder elements contribute their native code`() {
        val result = import(
            """<trans-unit id="greeting"><source>Hello <ph id="1">%1${'$'}s</ph></source><target>Hallo <ph id="1">%1${'$'}s</ph></target></trans-unit>""" +
                """<trans-unit id="save"><source>Save</source><target>Sichern<x id="1"/></target></trans-unit>""",
        )
        assertEquals(listOf("greeting"), result.report.added)
        assertEquals(ResourceValue.Text("Hallo %1\$s"), result.catalog.entries.getValue("greeting").values[de])
        assertEquals(listOf("save (<x/>)"), result.report.unsupportedMarkup)
    }

    @Test
    fun `locale errors`() {
        assertContains(assertFailsWith<XliffException> { import("", XliffImportOptions(locale = en)) }.message!!, "default locale")
        assertContains(
            assertFailsWith<XliffException> { XliffImporter.import(catalog, XliffReader.read(xliff("", target = null))) }.message!!,
            "no target-language",
        )
        val fr = XliffReader.read(xliff(unit("save", "Save", "Enregistrer"), target = "fr"))
        assertContains(assertFailsWith<XliffException> { XliffImporter.import(catalog, fr) }.message!!, "--add-locale")
        assertContains(
            assertFailsWith<XliffException> { XliffImporter.import(catalog, XliffReader.read(xliff("", source = "es"))) }.message!!,
            "source-language",
        )

        val added = XliffImporter.import(catalog, fr, XliffImportOptions(addLocale = true))
        assertTrue(added.report.localeAdded)
        assertEquals(listOf(en, de, LocaleTag.parse("fr")), added.catalog.locales)
        assertEquals(ResourceValue.Text("Enregistrer"), added.catalog.entries.getValue("save").values[LocaleTag.parse("fr")])
    }

    @Test
    fun `malformed input and DTDs are rejected`() {
        assertFailsWith<XliffException> { XliffReader.read("<xliff") }
        assertFailsWith<XliffException> { XliffReader.read("""<!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><xliff version="1.2"/>""") }
        assertFailsWith<XliffException> { XliffReader.read("""<xliff version="2.0" xmlns="urn:oasis:names:tc:xliff:document:2.0"><file id="f"/></xliff>""") }
    }

    @Test
    fun `imports a real XLIFF 1_2 file written by Symfony's XliffFileDumper`() {
        val text = javaClass.classLoader.getResource("fixtures/xliff/symfony-resources-clean.xlf")!!.readText()
        val fr = LocaleTag.parse("fr-FR")
        val us = LocaleTag.parse("en-US")
        val symfony = Catalog(
            defaultLocale = fr,
            locales = listOf(fr, us),
            entries = listOf("foo", "key", "key.with.cdata").associateWith {
                CatalogEntry(it, ResourceType.STRING, listOf(module), mapOf(fr to ResourceValue.Text(it)))
            }.toSortedMap(),
        )

        val result = XliffImporter.import(symfony, XliffReader.read(text))

        assertEquals(us, result.locale)
        assertEquals(listOf("foo", "key.with.cdata"), result.report.added)
        assertEquals(listOf("key"), result.report.untranslated)
        assertEquals(ResourceValue.Text("bar"), result.catalog.entries.getValue("foo").values[us])
        assertEquals(ResourceValue.Text("<source> & <target>"), result.catalog.entries.getValue("key.with.cdata").values[us])
    }
}
