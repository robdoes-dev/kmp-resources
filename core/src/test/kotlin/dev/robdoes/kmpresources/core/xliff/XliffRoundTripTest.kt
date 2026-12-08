package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Round-trip property: export → a "translator" fills every target with awkward text and the file is rewritten by a
 * different XML serializer (the JDK transformer, standing in for a translation tool) → import → the catalog holds
 * exactly the translations the translator wrote, also after writing and parsing the YAML catalog again.
 */
class XliffRoundTripTest {

    private val en = LocaleTag.parse("en")
    private val pl = LocaleTag.parse("pl")
    private val auth = ModulePath.parse(":feature:auth")

    /** Characters that break naive XML, YAML or format handling. */
    private val pieces = listOf(
        "'", "\"", "<", ">", "&", "&amp;", "]]>", "\n", "\r\n", "\t", "  ", " ", "😀", "👩‍👩‍👧", "%1\$s", "%2\$d", "%%",
        "\\", "\\n", "@", "?", "{", "}", "#", ": ", "- ", "ü", "ß", "中文", " ", "<b>", "</b>", "<![CDATA[",
    )

    private fun catalog(): Catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, pl),
        entries = sortedMapOf(
            "save" to CatalogEntry("save", ResourceType.STRING, listOf(auth), mapOf(en to ResourceValue.Text("Save")), context = "Button <label> & \"more\""),
            ":feature:auth/greeting" to CatalogEntry(
                ":feature:auth/greeting", ResourceType.STRING, listOf(auth),
                mapOf(en to ResourceValue.Text("Hello %1\$s, you have %2\$d messages")),
            ),
            "items" to CatalogEntry(
                "items", ResourceType.PLURAL, listOf(auth),
                mapOf(en to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%1\$d item", PluralCategory.OTHER to "%1\$d items"))),
            ),
            ":feature:auth/days" to CatalogEntry(
                ":feature:auth/days", ResourceType.ARRAY, listOf(auth),
                mapOf(en to ResourceValue.StringArray(listOf("Mon", "Tue", "Wed"))),
            ),
            "brand" to CatalogEntry("brand", ResourceType.STRING, listOf(auth), mapOf(en to ResourceValue.Text("Momentum")), translatable = false),
        ),
    )

    private fun randomText(random: Random, placeholders: String): String =
        (0 until random.nextInt(1, 8)).joinToString("") { pieces[random.nextInt(pieces.size)].replace("%", "") } + " " + placeholders

    @Test
    fun `translations survive export, a foreign serializer and import unchanged`() {
        repeat(50) { seed ->
            val random = Random(seed)
            val catalog = catalog()
            val exported = XliffExporter.export(catalog, pl)
            val written = mutableMapOf<String, String>()
            val translated = fillTargets(exported) { key, source ->
                val placeholders = Regex("""%\d+\$[sd]""").findAll(source).joinToString(" ") { it.value }
                randomText(random, placeholders).also { written[key] = it }
            }

            val result = XliffImporter.import(catalog, XliffReader.read(translated))

            val report = result.report
            assertTrue(report.sourceChanged.isEmpty() && report.formatMismatches.isEmpty() && report.unknownIds.isEmpty(), "seed $seed: $report")
            val expected = mapOf(
                "save" to ResourceValue.Text(written.getValue("save")),
                ":feature:auth/greeting" to ResourceValue.Text(written.getValue(":feature:auth/greeting")),
                "items" to ResourceValue.Plural(
                    listOf(PluralCategory.ONE, PluralCategory.FEW, PluralCategory.MANY, PluralCategory.OTHER)
                        .associateWith { written.getValue("items[${it.yamlName}]") },
                ),
                ":feature:auth/days" to ResourceValue.StringArray((0..2).map { written.getValue(":feature:auth/days[$it]") }),
            )
            expected.forEach { (id, value) -> assertEquals(value, result.catalog.entries.getValue(id).values[pl], "seed $seed, $id") }
            assertEquals(null, result.catalog.entries.getValue("brand").values[pl])
            assertEquals(catalog.entries.mapValues { it.value.values[en] }, result.catalog.entries.mapValues { it.value.values[en] })

            // The YAML catalog keeps the imported texts byte for byte.
            val files = CatalogWriter().write(result.catalog)
            val reparsed = CatalogParser().parse(CatalogSource("kmp-resources.yml", files.getValue("kmp-resources.yml")), emptyList())
            assertIs<CatalogParseResult.Success>(reparsed)
            assertEquals(result.catalog.entries, reparsed.catalog.entries)

            // A second import of the same file changes nothing.
            val again = XliffImporter.import(result.catalog, XliffReader.read(translated))
            assertTrue(again.report.added.isEmpty() && again.report.changed.isEmpty(), "seed $seed: ${again.report}")
            assertEquals(4, again.report.unchanged.size)
        }
    }

    @Test
    fun `exporting an imported catalog writes the same targets again`() {
        val catalog = catalog()
        val translated = fillTargets(XliffExporter.export(catalog, pl)) { key, source -> "PL($key) " + Regex("""%\d+\$[sd]""").findAll(source).joinToString(" ") { it.value } }
        val imported = XliffImporter.import(catalog, XliffReader.read(translated)).catalog

        val units = XliffReader.read(XliffExporter.export(imported, pl)).files.single().units
        units.filter { it.translate }.forEach { assertTrue(it.target!!.startsWith("PL(${it.key})"), it.toString()) }
    }

    /** Parses [xliff], sets every translatable target via [translate] (key, source) and serializes it again. */
    private fun fillTargets(xliff: String, translate: (String, String) -> String): String {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xliff)))
        val units = document.getElementsByTagNameNS(XliffExporter.NAMESPACE, "trans-unit")
        for (i in 0 until units.length) {
            val unit = units.item(i) as Element
            if (unit.getAttribute("translate") == "no") continue
            val target = unit.getElementsByTagNameNS(XliffExporter.NAMESPACE, "target").item(0) as Element
            val source = unit.getElementsByTagNameNS(XliffExporter.NAMESPACE, "source").item(0).textContent
            target.textContent = translate(unit.getAttribute("resname"), source)
            target.setAttribute("state", "translated")
        }
        val writer = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply { setOutputProperty(OutputKeys.ENCODING, "UTF-8") }
            .transform(DOMSource(document), StreamResult(writer))
        return writer.toString()
    }
}
