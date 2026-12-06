package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.importer.ImportRoundTrip.android
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.XmlResourceElement
import dev.robdoes.kmpresources.core.xml.XmlTextEscaper
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * `formatted="false"` and further element attributes (`tools:ignore`, `product`, custom namespaces) from the
 * catalog fields `formatted` and `xmlAttributes` through import, YAML and generation.
 */
class XmlAttributesTest {

    private val en = LocaleTag.parse("en-US")
    private val app = ModulePath.parse(":app")
    private val parser = CatalogParser()

    private fun parse(text: String): CatalogParseResult = parser.parse(CatalogSource("kmp-resources.yml", text.trimIndent()))

    @Test
    fun `imported attributes survive the YAML round trip and regenerate the same file`() {
        val sources = listOf(
            android(
                app,
                "values",
                """<resources xmlns:tools="http://schemas.android.com/tools" xmlns:my="urn:example:custom">
                  |<string name="page_of" formatted="false">%s of %s</string>
                  |<string name="brand" tools:ignore="MissingTranslation" my:origin="crowdin">Acme</string>
                  |</resources>""".trimMargin(),
            ),
        )
        val result = XmlImporter.import(sources, en)
        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
        assertEquals(mapOf("my" to "urn:example:custom"), result.catalog.xmlNamespaces)

        val yaml = CatalogWriter().write(result.catalog).getValue("kmp-resources.yml")
        assertTrue("    formatted: false" in yaml, yaml)
        assertTrue("    xmlAttributes:\n      \"my:origin\": \"crowdin\"\n      \"tools:ignore\": \"MissingTranslation\"" in yaml, yaml)
        assertTrue("xmlNamespaces:\n  \"my\": \"urn:example:custom\"" in yaml, yaml)

        val reparsed = assertIs<CatalogParseResult.Success>(parse(yaml), "problems: ${parse(yaml).problems}").catalog
        assertEquals(result.catalog, reparsed)

        val file = ResourceGenerator.plan(reparsed, app, ResourcePlatform.ANDROID, "main").files.single()
        val xml = file.render(ResourcePlatform.ANDROID, "kmp-resources.yml")
        assertTrue("""<resources xmlns:my="urn:example:custom" xmlns:tools="http://schemas.android.com/tools">""" in xml, xml)
        assertTrue("""<string name="brand" my:origin="crowdin" tools:ignore="MissingTranslation">Acme</string>""" in xml, xml)
        assertTrue("""<string name="page_of" formatted="false">%s of %s</string>""" in xml, xml)
        assertFalse(ResourceXml.read(xml, ResourcePlatform.ANDROID).isModifiedSinceGeneration)
    }

    @Test
    fun `attributes that differ between locales block the import`() {
        val sources = listOf(
            android(app, "values", """<resources><string name="page_of" formatted="false">%s of %s</string></resources>"""),
            android(app, "values-de", """<resources><string name="page_of">%1${'$'}s von %2${'$'}s</string></resources>"""),
        )
        val report = XmlImporter.import(sources, en).report
        assertFalse(report.isSafeToApply)
        assertTrue(report.blocking.any { "'page_of' has different attributes per locale" in it && "values-de: no attributes" in it }, report.blocking.joinToString("\n"))
    }

    @Test
    fun `undeclared prefixes and element-level namespace declarations block the import`() {
        val undeclared = XmlImporter.import(
            listOf(android(app, "values", """<resources><string name="a" my:origin="x">A</string></resources>""")),
            en,
        )
        assertTrue(undeclared.report.blocking.any { "prefix 'my' is not declared" in it }, undeclared.report.blocking.joinToString("\n"))
        assertTrue(undeclared.catalog.entries.values.single().xmlAttributes.isEmpty(), "the catalog stays valid")

        val local = XmlImporter.import(
            listOf(android(app, "values", """<resources><string name="a" xmlns:my="urn:x" my:origin="x">A</string></resources>""")),
            en,
        ).report
        assertTrue(local.blocking.any { "declares the namespace 'xmlns:my' on the element" in it }, local.blocking.joinToString("\n"))
    }

    @Test
    fun `one prefix bound to two URIs blocks the import`() {
        val report = XmlImporter.import(
            listOf(
                android(app, "values", """<resources xmlns:my="urn:a"><string name="a" my:origin="x">A</string></resources>"""),
                android(ModulePath.parse(":lib"), "values", """<resources xmlns:my="urn:b"><string name="b" my:origin="y">B</string></resources>"""),
            ),
            en,
        ).report
        assertTrue(report.blocking.any { "'my' is bound to different URIs (urn:a, urn:b)" in it }, report.blocking.joinToString("\n"))
    }

    @Test
    fun `the parser rejects reserved, undeclared and malformed attributes and namespaces`() {
        val problems = assertIs<CatalogParseResult.Failure>(
            parse(
                """
                schemaVersion: 1
                defaultLocale: en-US
                xmlNamespaces:
                  tools: "urn:not-tools"
                  xml: "urn:x"
                strings:
                  a:
                    formatted: maybe
                    xmlAttributes:
                      "translatable": "false"
                      "my:origin": "x"
                      "xmlns:my": "urn:x"
                      "bad name": "x"
                    values: { en-US: "A" }
                """,
            ),
        ).problems.map { it.message }
        listOf(
            "predefined as 'http://schemas.android.com/tools'",
            "The prefix 'xml' is reserved",
            "'formatted' must be 'true' or 'false'",
            "'translatable' cannot be set in xmlAttributes",
            "The prefix 'my' of 'my:origin' is not declared",
            "Namespace declarations belong in 'xmlNamespaces'",
            "Invalid attribute name 'bad name'",
        ).forEach { expected -> assertTrue(problems.any { expected in it }, "missing '$expected' in $problems") }
    }

    @Test
    fun `tools attributes need no namespace declaration in the catalog`() {
        val catalog = assertIs<CatalogParseResult.Success>(
            parse(
                """
                schemaVersion: 1
                defaultLocale: en-US
                strings:
                  brand:
                    xmlAttributes: { "tools:ignore": "MissingTranslation", product: "tablet" }
                    modules: [":app"]
                    values: { en-US: "Acme" }
                """,
            ),
        ).catalog
        val xml = ResourceGenerator.plan(catalog, app, ResourcePlatform.COMPOSE).files.single().render(ResourcePlatform.COMPOSE, "kmp-resources.yml")
        assertTrue("""<resources xmlns:tools="http://schemas.android.com/tools">""" in xml, xml)
        assertTrue("""<string name="brand" product="tablet" tools:ignore="MissingTranslation">Acme</string>""" in xml, xml)
    }

    @Test
    fun `the hash sees preserved attributes and their namespace but stays unchanged for plain elements`() {
        val plain = XmlResourceElement(ResourceType.STRING, "a", ResourceValue.Text("A"))
        val ignored = plain.copy(attributes = mapOf("tools:ignore" to "MissingTranslation"))
        fun hash(vararg elements: XmlResourceElement, namespaces: Map<String, String> = emptyMap()) =
            dev.robdoes.kmpresources.core.xml.SemanticHash.of(elements.toList(), namespaces)

        assertNotEquals(hash(plain), hash(ignored))
        assertNotEquals(hash(ignored), hash(plain.copy(attributes = mapOf("tools:ignore" to "Other"))))
        assertNotEquals(hash(ignored, namespaces = mapOf("tools" to "urn:a")), hash(ignored, namespaces = mapOf("tools" to "urn:b")))
        // Unused declarations do not count, so a plain file hashes the same with or without xmlns:tools.
        assertEquals(hash(plain), hash(plain, namespaces = mapOf("tools" to "urn:a")))
        // The canonical form of plain elements is unchanged, so files generated by older versions stay "unmodified".
        val previousFormat = java.security.MessageDigest.getInstance("SHA-256")
            .digest("STRING\u0000a\u0000true\u0000A\n".toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        assertEquals(previousFormat, hash(plain))
    }

    @Test
    fun `android keeps non-breaking spaces where ascii spaces collapse`() {
        val raw = " a  b "
        assertEquals(raw, XmlTextEscaper.Android.unescape(raw))
        assertEquals("a b", XmlTextEscaper.Android.unescape("  a  b  "))
    }
}
