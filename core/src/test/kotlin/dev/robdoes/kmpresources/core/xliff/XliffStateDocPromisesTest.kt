package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the table in docs/translation.md, section "Which targets are imported": every row is read from the
 * documentation file and checked against [XliffImporter], once with a target that differs from the source and once
 * with a target equal to the source. The table must list every predefined `state` value of XLIFF 1.2
 * (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html#state), so a value cannot be left undocumented.
 *
 * Also pins the sentence of the same section that an empty `<target>` never deletes a translation, whatever its state.
 */
class XliffStateDocPromisesTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")

    private val catalog = Catalog(
        en,
        listOf(en, de),
        sortedMapOf(
            "save" to CatalogEntry("save", ResourceType.STRING, listOf(app), mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern"))),
        ),
    )

    /** The ten predefined values of the spec's state table, in spec order. */
    private val specStates = listOf(
        "final", "needs-adaptation", "needs-l10n", "needs-review-adaptation", "needs-review-l10n",
        "needs-review-translation", "needs-translation", "new", "signed-off", "translated",
    )

    /** The documented behaviour of one table row, in the words the "Import" column uses. */
    private enum class Behaviour(val text: String) {
        UNTRANSLATED("not imported, counted as untranslated"),
        REVIEW("imported, listed under *needs review*"),
        GUARDED("imported, unless the target equals the source"),
        CONFIRMED("imported, also when the target equals the source"),
    }

    /** One row: how a unit is written (state attribute and approved attribute) and the documented behaviour. */
    private data class Row(val label: String, val state: String?, val approved: Boolean, val behaviour: Behaviour)

    private fun section(): String {
        val doc = File("../docs/translation.md").readText()
        val start = doc.indexOf("### Which targets are imported")
        assertTrue(start >= 0, "section missing in docs/translation.md")
        val end = doc.indexOf("\n#", start + 1).takeIf { it > 0 } ?: doc.length
        return doc.substring(start, end)
    }

    /** The body rows of the first table in the section (the lines after the `|---|` separator). */
    private fun rows(): List<Row> = section().lines()
        .dropWhile { !it.startsWith("|---") }.drop(1)
        .takeWhile { it.startsWith("|") }
        .flatMap { line ->
            val cells = line.trim('|').split('|').map { it.trim() }
            val behaviour = Behaviour.entries.singleOrNull { cells.last() == it.text }
                ?: error("unknown behaviour '${cells.last()}' in: $line")
            val first = cells.first()
            when {
                first.startsWith("`approved=\"yes\"`") -> listOf(Row(first, null, true, behaviour))
                first.startsWith("no `state`") -> listOf(Row(first, null, false, behaviour), Row(first, "x-custom", false, behaviour))
                else -> Regex("`([a-z0-9-]+)`").findAll(first).map { Row(first, it.groupValues[1], false, behaviour) }.toList()
            }
        }

    private fun import(target: String, row: Row): XliffImportReport {
        val approved = if (row.approved) " approved=\"yes\"" else ""
        val state = row.state?.let { " state=\"$it\"" } ?: ""
        val xliff = """
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="x" datatype="plaintext" source-language="en" target-language="de"><body>
                <trans-unit id="save" resname="save"$approved><source>Save</source><target$state>$target</target></trans-unit>
              </body></file>
            </xliff>
        """.trimIndent()
        return XliffImporter.import(catalog, XliffReader.read(xliff)).report
    }

    @Test
    fun `the table lists every state value of the spec`() {
        val documented = rows().mapNotNull { it.state }.toSet()
        specStates.forEach { assertContains(documented, it, "state '$it' is not in the table") }
        assertTrue(rows().any { it.approved }, "approved=\"yes\" row missing")
        assertTrue(rows().any { it.state == null && !it.approved }, "row for a missing state missing")
    }

    @Test
    fun `every row behaves as documented`() {
        val rows = rows()
        assertTrue(rows.size >= specStates.size + 2, "$rows")
        rows.forEach { row ->
            val different = import("Sichern", row)
            val identical = import("Save", row)
            val label = "${row.label} (state=${row.state}, approved=${row.approved})"
            when (row.behaviour) {
                Behaviour.UNTRANSLATED -> {
                    assertEquals(listOf("save"), different.untranslated, label)
                    assertEquals(listOf("save"), identical.untranslated, label)
                    assertFalse(different.hasChanges || identical.hasChanges, label)
                }
                Behaviour.REVIEW -> {
                    assertEquals(listOf("save"), different.changed, label)
                    assertEquals(listOf("save"), different.needsReview, label)
                    assertEquals(listOf("save"), identical.identicalToSource, label)
                }
                Behaviour.GUARDED -> {
                    assertEquals(listOf("save"), different.changed, label)
                    assertTrue(different.needsReview.isEmpty(), label)
                    assertEquals(listOf("save"), identical.identicalToSource, label)
                    assertFalse(identical.hasChanges, label)
                }
                Behaviour.CONFIRMED -> {
                    assertEquals(listOf("save"), different.changed, label)
                    assertEquals(listOf("save"), identical.changed, label)
                    assertTrue(identical.identicalToSource.isEmpty(), label)
                }
            }
        }
    }

    @Test
    fun `an empty target never deletes a translation, whatever its state`() {
        assertContains(section().replace(Regex("\\s+"), " "), "An empty `<target>` never deletes a translation, whatever its state.")
        (specStates + listOf("x-custom")).forEach { state ->
            val report = import("", Row(state, state, false, Behaviour.UNTRANSLATED))
            assertEquals(listOf("save"), report.untranslated, state)
            assertFalse(report.hasChanges, state)
        }
    }
}
