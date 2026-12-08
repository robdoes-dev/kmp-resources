package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Edge cases of the XLIFF 1.2 round trip (docs/translation.md): what [XliffReader] takes from a file, which entries
 * `--untranslated-only` exports, and which units [XliffImporter] rejects as unknown. Complements [XliffImporterTest]
 * and [XliffExporterTest]; found by mutation testing (`./gradlew :core:pitest`).
 */
class XliffEdgeCaseTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val fr = LocaleTag.parse("fr")
    private val module = ModulePath.parse(":app")

    private fun entry(id: String, value: ResourceValue?, vararg more: Pair<LocaleTag, ResourceValue>, translatable: Boolean = true) =
        CatalogEntry(id, (value ?: more.first().second).type, listOf(module), (value?.let { mapOf(en to it) } ?: emptyMap()) + more, translatable = translatable)

    private fun catalog(vararg entries: CatalogEntry, locales: List<LocaleTag> = listOf(en, de)) =
        Catalog(en, locales, entries.associateBy { it.id })

    private fun document(body: String, file: String = """source-language="en" target-language="de"""") = """
        <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
          <file original="x" datatype="plaintext" $file><body>$body</body></file>
        </xliff>
    """.trimIndent()

    private fun unit(key: String, source: String, target: String?, attributes: String = "") =
        """<trans-unit id="$key" resname="$key"$attributes><source>$source</source>${target?.let { "<target>$it</target>" } ?: ""}</trans-unit>"""

    // --- XliffReader -----------------------------------------------------------------------------------------------

    @Test
    fun `reader takes resname, falls back to id for a missing or empty resname, and reads the target state`() {
        val units = XliffReader.read(
            document(
                """<trans-unit id="a"><source>A</source><target state="final">X</target></trans-unit>""" +
                    """<trans-unit id="b" resname=""><source>B</source><target state="">Y</target></trans-unit>""" +
                    """<trans-unit id="c" resname="real"><source>C</source></trans-unit>""",
            ),
        ).files.single().units

        assertEquals(listOf("a", "b", "real"), units.map { it.key })
        assertEquals(listOf(null, "", "real"), units.map { it.resname })
        assertEquals(listOf("final", null, null), units.map { it.state })
        assertEquals(listOf("X", "Y", null), units.map { it.target })
    }

    @Test
    fun `reader flattens nested inline elements and CDATA and reports every empty code once`() {
        val unit = XliffReader.read(
            document(
                """<trans-unit id="a"><source><g id="1">A<mrk mtype="x"><![CDATA[ & B]]></mrk></g></source>""" +
                    """<target>T<bx id="1"/>U<ex id="1"/><bx id="2"/></target></trans-unit>""",
            ),
        ).files.single().units.single()

        assertEquals("A & B", unit.source)
        assertEquals("TU", unit.target)
        assertEquals(listOf("<bx/>", "<ex/>"), unit.unsupportedMarkup)
    }

    @Test
    fun `reader inherits translate=no from enclosing groups`() {
        val units = XliffReader.read(
            document(
                """<group id="g" translate="no"><group id="inner">${unit("a", "A", null)}</group></group>""" +
                    """<group id="h">${unit("b", "B", null)}${unit("c", "C", null, """ translate="no"""")}</group>""",
            ),
        ).files.single().units

        assertEquals(listOf(false, true, false), units.map { it.translate })
    }

    @Test
    fun `reader rejects documents without file, units without source and other roots`() {
        assertContains(
            assertFailsWith<XliffException> { XliffReader.read("""<xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2"/>""") }.message!!,
            "no <file>",
        )
        assertContains(
            assertFailsWith<XliffException> { XliffReader.read(document("""<trans-unit id="a"><target>X</target></trans-unit>""")) }.message!!,
            """<trans-unit id="a"> has no <source>""",
        )
        assertContains(assertFailsWith<XliffException> { XliffReader.read("<resources/>") }.message!!, "Root element must be <xliff>")
    }

    @Test
    fun `reader accepts any 1_x version or none, and treats a blank target-language as absent`() {
        val noVersion = """<xliff xmlns="urn:oasis:names:tc:xliff:document:1.2"><file source-language="en" target-language=" "><body/></file></xliff>"""
        assertNull(XliffReader.read(noVersion).files.single().targetLanguage)
        assertEquals("de", XliffReader.read(document("").replace("version=\"1.2\"", "version=\"1.1\"")).files.single().targetLanguage)
    }

    // --- XliffExporter ---------------------------------------------------------------------------------------------

    private val complete = catalog(
        entry("text", ResourceValue.Text("T"), de to ResourceValue.Text("D")),
        entry("text_missing", ResourceValue.Text("T")),
        entry("plural_complete", ResourceValue.Plural(mapOf(PluralCategory.ONE to "1", PluralCategory.OTHER to "n")),
            de to ResourceValue.Plural(mapOf(PluralCategory.ONE to "1", PluralCategory.OTHER to "n"))),
        entry("plural_partial", ResourceValue.Plural(mapOf(PluralCategory.ONE to "1", PluralCategory.OTHER to "n")),
            de to ResourceValue.Plural(mapOf(PluralCategory.OTHER to "n"))),
        entry("array_complete", ResourceValue.StringArray(listOf("a", "b")), de to ResourceValue.StringArray(listOf("A", "B"))),
        entry("array_short", ResourceValue.StringArray(listOf("a", "b")), de to ResourceValue.StringArray(listOf("A"))),
        entry("fixed", ResourceValue.Text("F"), translatable = false),
        entry("no_default", null, de to ResourceValue.Text("nur deutsch")),
    )

    private fun exportedKeys(catalog: Catalog, locale: LocaleTag?, options: XliffExportOptions = XliffExportOptions()) =
        XliffReader.read(XliffExporter.export(catalog, locale, options)).files.single().units.map { it.key }

    @Test
    fun `untranslated-only exports entries with a missing text, plural form or array item`() {
        assertEquals(
            listOf("array_short[0]", "array_short[1]", "plural_partial[one]", "plural_partial[other]", "text_missing"),
            exportedKeys(complete, de, XliffExportOptions(untranslatedOnly = true)),
        )
    }

    @Test
    fun `entries without a default value are never exported, and units follow the entry ids`() {
        val keys = exportedKeys(complete, de)

        assertFalse(keys.any { it.startsWith("no_default") }, keys.toString())
        assertEquals(keys.map { it.substringBefore('[') }.distinct().sorted(), keys.map { it.substringBefore('[') }.distinct())
    }

    @Test
    fun `arrays are grouped with the array restype, and a template marks nothing as approved`() {
        val translation = XliffExporter.export(complete, de)
        assertContains(translation, """<group id="array_complete" resname="array_complete" restype="${XliffUnits.ARRAY_RESTYPE}">""")
        assertContains(translation, """<trans-unit id="text" resname="text" xml:space="preserve" approved="yes">""")

        val template = XliffExporter.export(complete, null)
        assertFalse("approved" in template, template)
        assertFalse(" target-language" in template)
    }

    @Test
    fun `line breaks and tabs are written as they are, characters XML 1_0 cannot hold are rejected`() {
        val unit = XliffReader.read(XliffExporter.export(catalog(entry("t", ResourceValue.Text("a\nb\tc"))), de)).files.single().units.single()
        assertEquals("a\nb\tc", unit.source)

        for (bad in listOf("\u0001", "￾", "￿")) {
            val error = assertFailsWith<IllegalArgumentException> { XliffExporter.export(catalog(entry("bad", ResourceValue.Text("x${bad}y"))), de) }
            assertEquals(
                "'bad' contains the control character U+${bad[0].code.toString(16).padStart(4, '0').uppercase()}, which XML 1.0 cannot represent",
                error.message,
            )
        }
    }

    @Test
    fun `the default locale is refused with a message`() {
        assertContains(assertFailsWith<IllegalArgumentException> { XliffExporter.export(complete, en) }.message!!, "'en' is the default locale")
    }

    @Test
    fun `existing plural forms outside the required categories are exported in CLDR order`() {
        val withZero = catalog(
            entry("items", ResourceValue.Plural(mapOf(PluralCategory.ONE to "1", PluralCategory.OTHER to "n")),
                de to ResourceValue.Plural(linkedMapOf(PluralCategory.OTHER to "N", PluralCategory.ZERO to "0", PluralCategory.ONE to "1"))),
        )

        assertEquals(listOf("items[zero]", "items[one]", "items[other]"), exportedKeys(withZero, de))
    }

    @Test
    fun `units of an entry without a default value are empty, a template has no targets`() {
        assertEquals(emptyList(), XliffUnits.of(entry("x", null, de to ResourceValue.Text("D")), en, de))
        assertEquals(listOf(XliffUnits.Unit("text", "T", null)), XliffUnits.of(complete.entries.getValue("text"), en, null))
        assertEquals(
            listOf(XliffUnits.Unit("array_short[0]", "a", "A"), XliffUnits.Unit("array_short[1]", "b", null)),
            XliffUnits.of(complete.entries.getValue("array_short"), en, de),
        )
    }

    // --- XliffImporter ---------------------------------------------------------------------------------------------

    private val importCatalog = catalog(
        entry("save", ResourceValue.Text("Save")),
        entry("items", ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item", PluralCategory.OTHER to "%d items"))),
        entry("days", ResourceValue.StringArray(listOf("Mon", "Tue"))),
    )

    private fun import(body: String, file: String = """source-language="en" target-language="de"""", options: XliffImportOptions = XliffImportOptions()) =
        XliffImporter.import(importCatalog, XliffReader.read(document(body, file)), options)

    @Test
    fun `units that address nothing are unknown`() {
        val result = import(
            unit("items", "%d items", "x") + unit("days", "Mon", "x") + unit("save[0]", "Save", "x") + unit("nope[0]", "x", "y") +
                unit("items[bogus]", "x", "y") + unit("items[2]", "x", "y") + unit("days[2]", "x", "y") + unit("days[x]", "x", "y"),
        )

        assertEquals(
            listOf("items", "days", "save[0]", "nope[0]", "items[bogus]", "items[2]", "days[2]", "days[x]"),
            result.report.unknownIds,
        )
        assertEquals(8, result.report.skippedCount)
        assertFalse(result.report.hasChanges)
    }

    @Test
    fun `every kind of skipped unit counts once`() {
        val catalog = catalog(
            entry("save", ResourceValue.Text("Save")),
            entry("greeting", ResourceValue.Text("Hi %1\$d")),
            entry("brand", ResourceValue.Text("B"), translatable = false),
            entry("days", ResourceValue.StringArray(listOf("Mon", "Tue"))),
            entry("markup", ResourceValue.Text("M")),
            entry("ok", ResourceValue.Text("OK")),
        )
        val body = unit("ok", "OK", "OK") + unit("nope", "x", "y") + unit("save", "Store", "Ablegen") + unit("greeting", "Hi %1\$d", "Hallo %1\$.1f") +
            unit("brand", "B", "Marke") + unit("days[0]", "Mon", "Mo") +
            """<trans-unit id="markup"><source>M</source><target>M<x id="1"/></target></trans-unit>"""

        val report = XliffImporter.import(catalog, XliffReader.read(document(body))).report

        assertEquals(
            listOf(1, 1, 1, 1, 1, 1, 1),
            listOf(report.unknownIds, report.sourceChanged, report.formatMismatches, report.notTranslatable, report.incomplete, report.unsupportedMarkup, report.identicalToSource).map { it.size },
        )
        assertEquals(7, report.skippedCount)
    }

    @Test
    fun `a translation of a non-translatable entry is not exported as approved`() {
        val text = XliffExporter.export(catalog(entry("brand", ResourceValue.Text("B"), de to ResourceValue.Text("Marke"), translatable = false)), de)

        assertContains(text, """<trans-unit id="brand" resname="brand" xml:space="preserve" translate="no">""")
        assertFalse("approved" in text, text)
    }

    @Test
    fun `a duplicate unit is reported and only its first occurrence is used`() {
        val result = import(unit("save", "Save", "Sichern") + unit("save", "Save", "Speichern"))

        assertEquals(listOf("save"), result.report.duplicateUnits)
        assertEquals(ResourceValue.Text("Sichern"), result.catalog.entries.getValue("save").values[de])
    }

    @Test
    fun `an empty target of a unit marked translate=no is not reported as untranslated`() {
        val result = import(unit("save", "Save", "", """ translate="no"""") + unit("items[one]", "%d item", null))

        assertEquals(listOf("items[one]"), result.report.untranslated)
    }

    @Test
    fun `adding a locale is a change even without translations`() {
        val result = import("", """source-language="en" target-language="fr"""", XliffImportOptions(addLocale = true))

        assertTrue(result.report.hasChanges)
        assertEquals(listOf(en, de, fr), result.catalog.locales)
        assertFalse(import("").report.localeAdded)
    }

    @Test
    fun `target languages must be one valid tag`() {
        val two = XliffReader.read(
            """<xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">""" +
                """<file source-language="en" target-language="de"><body/></file><file source-language="en" target-language="fr"><body/></file></xliff>""",
        )
        assertContains(assertFailsWith<XliffException> { XliffImporter.import(importCatalog, two) }.message!!, "several target languages (de, fr)")
        assertContains(
            assertFailsWith<XliffException> { import("", """source-language="en" target-language="not a tag"""") }.message!!,
            "target-language 'not a tag' is not a valid BCP 47 tag",
        )
        assertContains(
            assertFailsWith<XliffException> { import("", """source-language="??" target-language="de"""") }.message!!,
            "source-language '??'",
        )
        assertEquals(de, import("", """source-language="en-GB" target-language="de"""").locale, "only the language of the source must match")
    }

    @Test
    fun `merged plural forms are kept in CLDR order`() {
        val result = import(unit("items[other]", "%d items", "%d Elemente") + unit("items[one]", "%d item", "%d Element"))

        val plural = result.catalog.entries.getValue("items").values.getValue(de) as ResourceValue.Plural
        assertEquals(listOf(PluralCategory.ONE, PluralCategory.OTHER), plural.forms.keys.toList())
    }

    @Test
    fun `entries the file does not touch stay as they are`() {
        val result = import(unit("save", "Save", "Sichern"))

        assertEquals(importCatalog.entries.getValue("items"), result.catalog.entries.getValue("items"))
        assertEquals(importCatalog.entries.getValue("days"), result.catalog.entries.getValue("days"))
    }
}
