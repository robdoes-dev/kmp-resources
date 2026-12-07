package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Empty and optional parts of a catalog survive writing and parsing again (the round-trip promise of
 * [CatalogWriter]), and [CatalogWriter.quote] escapes every control character. Found by mutation testing
 * (`./gradlew :core:pitest`).
 */
class CatalogWriterEdgeCaseTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = listOf(ModulePath.parse(":app"))
    private val writer = CatalogWriter()

    private fun roundTrip(catalog: Catalog, layout: CatalogLayout): Catalog {
        val files = writer.write(catalog, layout)
        val base = CatalogSource("kmp-resources.yml", files.getValue("kmp-resources.yml"))
        val others = files.filterKeys { it != "kmp-resources.yml" }.map { (name, text) -> CatalogSource(name, text) }
        return assertIs<CatalogParseResult.Success>(CatalogParser().parse(base, others)).catalog
    }

    @Test
    fun `an empty catalog is written as an empty mapping and reads back`() {
        val catalog = Catalog(en, listOf(en, de), emptyMap())
        val files = writer.write(catalog, CatalogLayout.SPLIT)

        assertTrue(files.getValue("kmp-resources.yml").endsWith("strings: {}\n"), files.getValue("kmp-resources.yml"))
        assertEquals(
            "# KMP Resources – translations for 'de'. Edit via the KMP Resources IDE plugin; keys are defined in kmp-resources.yml.\nstrings: {}\n",
            files.getValue("kmp-resources.de.yml"),
        )
        assertEquals(catalog, roundTrip(catalog, CatalogLayout.SPLIT))
    }

    @Test
    fun `entries without values, with an empty array and with a source set read back unchanged`() {
        val catalog = Catalog(
            en,
            listOf(en, de),
            sortedMapOf(
                "empty" to CatalogEntry("empty", ResourceType.STRING, app, emptyMap()),
                "list" to CatalogEntry("list", ResourceType.ARRAY, app, mapOf(en to ResourceValue.StringArray(emptyList()))),
                "only_de" to CatalogEntry("only_de", ResourceType.STRING, app, mapOf(de to ResourceValue.Text("Nur deutsch"))),
                "unformatted" to CatalogEntry("unformatted", ResourceType.STRING, app, mapOf(en to ResourceValue.Text("%s %s")), formatted = false, sourceSet = "androidMain"),
            ),
        )

        for (layout in CatalogLayout.entries) {
            assertEquals(catalog, roundTrip(catalog, layout), "layout $layout")
        }
        val inline = writer.write(catalog, CatalogLayout.INLINE).getValue("kmp-resources.yml")
        assertTrue("  empty:\n    type: string\n    modules:\n      - \":app\"\n    values: {}\n" in inline, inline)
        assertTrue("      en: []\n" in inline, inline)
        assertTrue("    formatted: false\n    sourceSet: \"androidMain\"\n" in inline, inline)
    }

    @Test
    fun `values of locales the catalog does not declare are written after the declared ones`() {
        val catalog = Catalog(
            en,
            listOf(en),
            mapOf("hi" to CatalogEntry("hi", ResourceType.STRING, app, mapOf(LocaleTag.parse("fr") to ResourceValue.Text("Salut"), en to ResourceValue.Text("Hi")))),
        )

        val text = writer.write(catalog, CatalogLayout.INLINE).getValue("kmp-resources.yml")

        assertTrue("    values:\n      en: \"Hi\"\n      fr: \"Salut\"\n" in text, text)
    }

    @Test
    fun `quote escapes carriage return, DEL, NEL and the unicode line separators`() {
        assertEquals("\"a\\rb\\u007fc\\u0085d\\u2028e\\u2029f\"", CatalogWriter.quote("a\rb\u007Fc\u0085d e f"))
        assertEquals("\"\u0084 ü\"", CatalogWriter.quote("\u0084 ü"), "other characters are written as they are")
    }
}
