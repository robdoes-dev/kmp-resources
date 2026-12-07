package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins documented promises of the XML import and of non-breaking spaces:
 *
 * - docs/gradle/import.md, "Applying": XML comments of the original files are not carried over into the catalog
 *   (only `context:` with `xmlComment: true` ends up as a comment in the XML);
 * - docs/catalog/format.md, "Text rules": AAPT2 only collapses ASCII whitespace; a non-breaking space (U+00A0) is
 *   kept as it is, also at the start or end; and CHANGELOG [Unreleased], "Fixed": non-breaking spaces at the start or
 *   end of an Android string, or next to each other, no longer turn into normal spaces or vanish on import.
 */
class ImportDocPromisesTest {

    private val en = LocaleTag.parse("en-US")
    private val app = ModulePath.parse(":app")

    private fun android(xml: String) = ImportSource(app, ResourcePlatform.ANDROID, "main", "values", "strings.xml", xml)

    private fun compose(xml: String) = ImportSource(app, ResourcePlatform.COMPOSE, "commonMain", "values", "strings.xml", xml)

    // import.md:126-128 "XML comments of the original files are not carried over (use context: with xmlComment: true
    // if a comment should end up in the XML)".
    @Test
    fun `xml comments of the imported files are not carried over into the catalog`() {
        val xml = """
            <resources>
                <!-- Header comment of the file -->
                <!-- Label of every save button -->
                <string name="save">Save</string>
                <string name="cancel">Cancel<!-- inline comment --></string>
            </resources>
        """.trimIndent()

        for (source in listOf(android(xml), compose(xml))) {
            val result = XmlImporter.import(listOf(source), en)

            assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString("\n"))
            val entries = result.catalog.entries.values
            assertEquals(setOf("save", "cancel"), entries.map { it.name }.toSet(), "${source.platform}")
            entries.forEach { entry ->
                assertNull(entry.context, "${source.platform} ${entry.id}: comment became context")
                assertFalse(entry.xmlComment, "${source.platform} ${entry.id}")
            }
            assertEquals(ResourceValue.Text("Cancel"), entries.single { it.name == "cancel" }.values[en], "${source.platform}")

            // The taken-over file is the generated form of the catalog, so the comments are gone from the XML too.
            val generated = ResourceGenerator.plan(result.catalog, app, source.platform).files.single()
                .render(source.platform, "kmp-resources.yml")
            assertFalse("Header comment" in generated || "save button" in generated || "inline comment" in generated, generated)
        }
    }

    // format.md:253 "a non-breaking space (U+00A0) is kept as it is, also at the start or end".
    // CHANGELOG [Unreleased] Fixed: "Non-breaking spaces (U+00A0) at the start or end of an Android string, or next to
    // each other, turned into normal spaces or vanished on import."
    @Test
    fun `non-breaking spaces at the start, at the end and next to each other survive the android import`() {
        val nbsp = ' '
        val texts = mapOf(
            "edges" to "${nbsp}x$nbsp",
            "double" to "a$nbsp${nbsp}b",
            "only" to "$nbsp",
        )
        val xml = texts.entries.joinToString("", "<resources>", "</resources>") { (name, text) -> """<string name="$name">$text</string>""" }

        val catalog = XmlImporter.import(listOf(android(xml)), en).catalog

        assertEquals(
            texts.mapValues { ResourceValue.Text(it.value) },
            catalog.entries.values.associate { it.name to it.values.getValue(en) },
        )
    }

    // format.md:252-253 the generator protects spaces from AAPT2 collapsing; U+00A0 is kept, also at the start or end.
    @Test
    fun `non-breaking spaces at the start and end are generated so that reading the file gives them back`() {
        val nbsp = ' '
        val texts = listOf("${nbsp}x$nbsp", "$nbsp $nbsp", " ${nbsp}a$nbsp ")
        val catalog = Catalog(
            en,
            listOf(en),
            texts.mapIndexed { index, text -> CatalogEntry("t$index", ResourceType.STRING, listOf(app), mapOf(en to ResourceValue.Text(text))) }
                .associateBy { it.id },
        )

        for (platform in ResourcePlatform.entries) {
            val xml = ResourceGenerator.plan(catalog, app, platform).files.single().render(platform, "kmp-resources.yml")
            val read = ResourceXml.read(xml, platform).elements.associate { it.name to it.value }
            assertEquals(
                texts.mapIndexed { index, text -> "t$index" to ResourceValue.Text(text) }.toMap(),
                read,
                "$platform:\n$xml",
            )
        }
    }
}
