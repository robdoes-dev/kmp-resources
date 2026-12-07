package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins docs/translation.md on the import side of [XliffImporter]:
 *
 * - "Placeholders and markup stay plain text": a target whose codes are wrapped in `<bpt>`/`<ept>` or `<it>` is
 *   imported with their text content (the original code); a target containing `<bx/>` or `<ex/>` is reported and
 *   skipped;
 * - "Import": the `state` attribute is not used, every non-empty target counts, also one marked
 *   `state="needs-translation"`.
 */
class XliffInlineCodesTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")

    private fun text(id: String, value: String) =
        CatalogEntry(id, ResourceType.STRING, listOf(app), mapOf(en to ResourceValue.Text(value)))

    private val catalog = Catalog(
        en,
        listOf(en, de),
        listOf(
            text("bold", "Tap <b>here</b>"),
            text("isolated", "Line<br/>break"),
            text("greeting", "Hello %1\$s"),
            text("paired", "A and B"),
            text("save", "Save"),
        ).associateBy { it.id },
    )

    private fun import(units: String) = XliffImporter.import(
        catalog,
        XliffReader.read(
            """
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="x" datatype="plaintext" source-language="en" target-language="de"><body>$units</body></file>
            </xliff>
            """.trimIndent(),
        ),
    )

    // translation.md:74-75 "If a tool wraps placeholders in <ph>, <bpt>/<ept>, <it>, <g> or <mrk>, the import takes
    // their text content (the original code)."
    @Test
    fun `bpt, ept and it codes are replaced by their text content`() {
        val result = import(
            """<trans-unit id="bold" resname="bold"><source>Tap &lt;b&gt;here&lt;/b&gt;</source>""" +
                """<target>Tippe <bpt id="1">&lt;b&gt;</bpt>hier<ept id="1">&lt;/b&gt;</ept></target></trans-unit>""" +
                """<trans-unit id="isolated" resname="isolated"><source>Line&lt;br/&gt;break</source>""" +
                """<target>Zeilen<it id="2" pos="open">&lt;br/&gt;</it>umbruch</target></trans-unit>""" +
                """<trans-unit id="greeting" resname="greeting"><source>Hello %1${'$'}s</source>""" +
                """<target>Hallo <it id="3" pos="open">%1${'$'}s</it></target></trans-unit>""",
        )

        assertEquals(emptyList(), result.report.unsupportedMarkup)
        assertEquals(listOf("bold", "greeting", "isolated"), result.report.added.sorted())
        assertEquals(
            mapOf(
                "bold" to ResourceValue.Text("Tippe <b>hier</b>"),
                "isolated" to ResourceValue.Text("Zeilen<br/>umbruch"),
                "greeting" to ResourceValue.Text("Hallo %1\$s"),
            ),
            listOf("bold", "isolated", "greeting").associateWith { result.catalog.entries.getValue(it).values[de] },
        )
    }

    // translation.md:75-76 "A target that contains <x/>, <bx/> or <ex/> cannot be turned back into text; that entry
    // is reported and skipped."
    @Test
    fun `a target with bx or ex is reported and skipped`() {
        val result = import(
            """<trans-unit id="paired" resname="paired"><source>A and B</source>""" +
                """<target>A <bx id="1"/>und<ex id="1"/> B</target></trans-unit>""" +
                """<trans-unit id="bold" resname="bold"><source>Tap &lt;b&gt;here&lt;/b&gt;</source>""" +
                """<target>Tippe <bx id="2"/>hier</target></trans-unit>""" +
                """<trans-unit id="save" resname="save"><source>Save</source><target>Speichern</target></trans-unit>""",
        )

        assertEquals(listOf("bold", "paired"), result.report.unsupportedMarkup.map { it.substringBefore(" (") }.sorted(), result.report.unsupportedMarkup.toString())
        assertEquals(listOf("save"), result.report.added)
        assertEquals(null, result.catalog.entries.getValue("paired").values[de])
        assertEquals(null, result.catalog.entries.getValue("bold").values[de])
    }

    // translation.md:103-104 "The state attribute is not used: every non-empty target counts."
    @Test
    fun `a non-empty target marked needs-translation is imported`() {
        val result = import(
            """<trans-unit id="save" resname="save"><source>Save</source>""" +
                """<target state="needs-translation">Speichern</target></trans-unit>""" +
                """<trans-unit id="paired" resname="paired"><source>A and B</source>""" +
                """<target state="new">A und B</target></trans-unit>""",
        )

        assertEquals(listOf("paired", "save"), result.report.added.sorted())
        assertEquals(ResourceValue.Text("Speichern"), result.catalog.entries.getValue("save").values[de])
        assertEquals(ResourceValue.Text("A und B"), result.catalog.entries.getValue("paired").values[de])
    }
}
