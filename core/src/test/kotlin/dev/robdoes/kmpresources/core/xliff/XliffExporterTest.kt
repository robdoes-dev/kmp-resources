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

class XliffExporterTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val module = ModulePath.parse(":app")

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de),
        entries = sortedMapOf(
            ":app/save" to CatalogEntry(
                ":app/save", ResourceType.STRING, listOf(module),
                mapOf(en to ResourceValue.Text("Save & <close>\r\n"), de to ResourceValue.Text("Speichern")), context = "Toolbar \"save\"",
            ),
            "brand" to CatalogEntry("brand", ResourceType.STRING, listOf(module), mapOf(en to ResourceValue.Text("Momentum")), translatable = false),
            "items" to CatalogEntry(
                "items", ResourceType.PLURAL, listOf(module),
                mapOf(en to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item", PluralCategory.OTHER to "%d items"))),
            ),
        ),
    )

    @Test
    fun `writes XLIFF 1_2 with plural groups, notes, translate=no and escaped plain text`() {
        val expected = """
            <?xml version="1.0" encoding="UTF-8"?>
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="kmp-resources.yml" datatype="plaintext" source-language="en" target-language="de">
                <header>
                  <tool tool-id="kmp-resources" tool-name="KMP Resources"/>
                </header>
                <body>
                  <trans-unit id=":app/save" resname=":app/save" xml:space="preserve" approved="yes">
                    <source>Save &amp; &lt;close&gt;&#13;
            </source>
                    <target state="translated">Speichern</target>
                    <note>Toolbar "save"</note>
                  </trans-unit>
                  <trans-unit id="brand" resname="brand" xml:space="preserve" translate="no">
                    <source>Momentum</source>
                  </trans-unit>
                  <group id="items" resname="items" restype="x-gettext-plurals">
                    <trans-unit id="items[one]" resname="items[one]" xml:space="preserve">
                      <source>%d item</source>
                      <target state="needs-translation"></target>
                    </trans-unit>
                    <trans-unit id="items[other]" resname="items[other]" xml:space="preserve">
                      <source>%d items</source>
                      <target state="needs-translation"></target>
                    </trans-unit>
                  </group>
                </body>
              </file>
            </xliff>
        """.trimIndent() + "\n"
        assertEquals(expected, XliffExporter.export(catalog, de))
    }

    @Test
    fun `the source template has no target language and no targets`() {
        val template = XliffExporter.export(catalog, null)
        assertFalse("target-language" in template)
        assertFalse("<target" in template)
        assertContains(template, """id="items[one]"""")
    }

    @Test
    fun `untranslated-only skips complete and non-translatable entries`() {
        val units = XliffReader.read(XliffExporter.export(catalog, de, XliffExportOptions(untranslatedOnly = true))).files.single().units
        assertEquals(listOf("items[one]", "items[other]"), units.map { it.key })
    }

    @Test
    fun `the default locale cannot be exported as a translation`() {
        assertFailsWith<IllegalArgumentException> { XliffExporter.export(catalog, en) }
    }

    @Test
    fun `CR survives the XML parser`() {
        val unit = XliffReader.read(XliffExporter.export(catalog, de)).files.single().units.first()
        assertEquals("Save & <close>\r\n", unit.source)
    }
}
