package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Which `<target>`s [XliffImporter] applies, by the XLIFF 1.2 `state` attribute
 * (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html#state), the `approved` attribute
 * (https://docs.oasis-open.org/xliff/v1.2/os/xliff-core.html#approved) and the comparison with `<source>`.
 *
 * The Crowdin case: "By default, when exporting translations, Crowdin fills untranslated strings with source text to
 * avoid exporting empty files." (https://support.crowdin.com/project-settings/export/). Such a target must not land in
 * the catalog as a translation.
 */
class XliffTargetStateTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")

    private fun entry(id: String, value: ResourceValue, vararg more: Pair<LocaleTag, ResourceValue>) =
        CatalogEntry(id, value.type, listOf(app), mapOf(en to value) + more)

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de),
        entries = sortedMapOf(
            "save" to entry("save", ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern")),
            "greeting" to entry("greeting", ResourceValue.Text("Hello")),
            "ok" to entry("ok", ResourceValue.Text("OK")),
            "items" to entry(
                "items",
                ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item", PluralCategory.OTHER to "%d items")),
                de to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Element", PluralCategory.OTHER to "%d Elemente")),
            ),
            "days" to entry("days", ResourceValue.StringArray(listOf("Mon", "Tue")), de to ResourceValue.StringArray(listOf("Mo", "Di"))),
            "months" to entry("months", ResourceValue.StringArray(listOf("Jan", "Feb"))),
        ),
    )

    private fun xliff(units: String) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
          <file original="x" datatype="plaintext" source-language="en" target-language="de">
            <body>$units</body>
          </file>
        </xliff>
    """.trimIndent()

    private fun unit(key: String, source: String, target: String, state: String? = null, approved: String? = null) =
        """<trans-unit id="$key" resname="$key"${approved?.let { " approved=\"$it\"" } ?: ""}><source>$source</source>""" +
            """<target${state?.let { " state=\"$it\"" } ?: ""}>$target</target></trans-unit>"""

    private fun import(units: String, options: XliffImportOptions = XliffImportOptions()) =
        XliffImporter.import(catalog, XliffReader.read(xliff(units)), options)

    @Test
    fun `source-filled targets of a Crowdin default export do not change the catalog and are listed`() {
        // Crowdin fills untranslated strings with the source text; with and without a state attribute.
        val result = import(
            unit("save", "Save", "Save", state = "needs-translation") +
                unit("greeting", "Hello", "Hello") +
                unit("ok", "OK", "OK", state = "needs-translation"),
        )

        assertEquals(listOf("save", "ok"), result.report.untranslated)
        assertEquals(listOf("greeting"), result.report.identicalToSource)
        assertFalse(result.report.hasChanges, result.report.toString())
        assertSame(catalog, result.catalog)
        assertEquals(ResourceValue.Text("Speichern"), result.catalog.entries.getValue("save").values[de])
        assertEquals(1, result.report.skippedCount, "identical targets count as skipped")
    }

    @Test
    fun `a target equal to its source is imported when a state or approved confirms it`() {
        for ((state, approved) in listOf("translated" to null, "final" to null, "signed-off" to null, null to "yes")) {
            val result = import(unit("ok", "OK", "OK", state = state, approved = approved))

            assertEquals(listOf("ok"), result.report.added, "state=$state approved=$approved")
            assertTrue(result.report.identicalToSource.isEmpty(), "state=$state approved=$approved")
            assertEquals(ResourceValue.Text("OK"), result.catalog.entries.getValue("ok").values[de])
        }
    }

    @Test
    fun `a target equal to its source without a confirming state is not applied`() {
        for ((state, approved) in listOf(null to null, null to "no", "x-custom" to null, "needs-adaptation" to null, "needs-review-adaptation" to null, "needs-review-translation" to null)) {
            val result = import(unit("ok", "OK", "OK", state = state, approved = approved))

            assertEquals(listOf("ok"), result.report.identicalToSource, "state=$state approved=$approved")
            assertTrue(result.report.added.isEmpty() && result.report.needsReview.isEmpty(), "state=$state: ${result.report}")
        }
    }

    /** Expected import outcome of a target that differs from its source. */
    private enum class Outcome { UNTRANSLATED, IMPORTED, NEEDS_REVIEW }

    @Test
    fun `every XLIFF 1_2 state value is mapped by its spec definition`() {
        val expected = mapOf(
            // "Indicates that the item is new. For example, translation units that were not in a previous version of the document."
            "new" to Outcome.UNTRANSLATED,
            // "Indicates that the item needs to be translated."
            "needs-translation" to Outcome.UNTRANSLATED,
            // "Indicates both text and non-textual information needs adaptation."
            "needs-l10n" to Outcome.UNTRANSLATED,
            // "Indicates that only the text of the item needs to be reviewed."
            "needs-review-translation" to Outcome.NEEDS_REVIEW,
            // "Indicates both text and non-textual information needs review."
            "needs-review-l10n" to Outcome.NEEDS_REVIEW,
            // "Indicates only non-textual information needs adaptation."
            "needs-adaptation" to Outcome.IMPORTED,
            // "Indicates only non-textual information needs review."
            "needs-review-adaptation" to Outcome.IMPORTED,
            // "Indicates that the item has been translated."
            "translated" to Outcome.IMPORTED,
            // "Indicates the terminating state."
            "final" to Outcome.IMPORTED,
            // "Indicates that changes are reviewed and approved."
            "signed-off" to Outcome.IMPORTED,
            // User-defined values "must start with an "x-" prefix"; no meaning is defined.
            "x-custom" to Outcome.IMPORTED,
            // Attribute missing: default "Undefined."
            null to Outcome.IMPORTED,
        )

        expected.forEach { (state, outcome) ->
            val result = import(unit("save", "Save", "Sichern", state = state))
            val report = result.report
            val label = "state=$state: $report"
            when (outcome) {
                Outcome.UNTRANSLATED -> {
                    assertEquals(listOf("save"), report.untranslated, label)
                    assertSame(catalog, result.catalog, label)
                }
                Outcome.IMPORTED, Outcome.NEEDS_REVIEW -> {
                    assertEquals(listOf("save"), report.changed, label)
                    assertTrue(report.untranslated.isEmpty(), label)
                    assertEquals(ResourceValue.Text("Sichern"), result.catalog.entries.getValue("save").values[de], label)
                    assertEquals(if (outcome == Outcome.NEEDS_REVIEW) listOf("save") else emptyList(), report.needsReview, label)
                }
            }
        }
    }

    @Test
    fun `approved yes overrides a state that says the text is not translated`() {
        // approved: "Indicates whether a translation is final or has passed its final review."
        val result = import(unit("save", "Save", "Sichern", state = "needs-translation", approved = "yes"))

        assertEquals(listOf("save"), result.report.changed)
        assertTrue(result.report.untranslated.isEmpty())

        val review = import(unit("save", "Save", "Sichern", state = "needs-review-translation", approved = "yes"))
        assertEquals(listOf("save"), review.report.changed)
        assertTrue(review.report.needsReview.isEmpty(), "approved units need no further review")
    }

    @Test
    fun `accept-identical applies targets equal to their source`() {
        val result = import(unit("ok", "OK", "OK") + unit("greeting", "Hello", "Hello", state = "needs-translation"), XliffImportOptions(acceptIdentical = true))

        assertEquals(listOf("ok"), result.report.added)
        assertTrue(result.report.identicalToSource.isEmpty())
        assertEquals(listOf("greeting"), result.report.untranslated, "accept-identical does not override a state that says not translated")
    }

    @Test
    fun `plural forms and array items are judged one by one`() {
        val result = import(
            unit("items[one]", "%d item", "%d item") +
                unit("items[other]", "%d items", "%d Einträge") +
                unit("days[0]", "Mon", "Mon") +
                unit("days[1]", "Tue", "Dienstag") +
                unit("months[0]", "Jan", "Januar") +
                unit("months[1]", "Feb", "Feb", state = "needs-translation"),
        )

        assertEquals(listOf("items[one]", "days[0]"), result.report.identicalToSource)
        assertEquals(listOf("months[1]"), result.report.untranslated)
        // The skipped form and item keep their existing translation.
        assertEquals(
            ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Element", PluralCategory.OTHER to "%d Einträge")),
            result.catalog.entries.getValue("items").values[de],
        )
        assertEquals(ResourceValue.StringArray(listOf("Mo", "Dienstag")), result.catalog.entries.getValue("days").values[de])
        // An array without an existing translation stays incomplete.
        assertEquals(listOf("months"), result.report.incomplete)
        assertEquals(null, result.catalog.entries.getValue("months").values[de])
    }

    @Test
    fun `needs review lists only units of applied entries`() {
        val result = import(
            unit("greeting", "Hello", "Hallo", state = "needs-review-translation") +
                unit("save", "Store", "Ablegen", state = "needs-review-translation") +
                unit("items[other]", "%d items", "%d %d Einträge", state = "needs-review-translation"),
        )

        assertEquals(listOf("greeting"), result.report.needsReview)
        assertEquals(1, result.report.sourceChanged.size)
        assertEquals(1, result.report.formatMismatches.size, result.report.toString())
    }

    @Test
    fun `the own export round-trips, also a translation equal to its source`() {
        val withOk = catalog.copy(
            entries = catalog.entries + ("ok" to catalog.entries.getValue("ok").copy(values = mapOf(en to ResourceValue.Text("OK"), de to ResourceValue.Text("OK")))),
        )
        val document = XliffReader.read(XliffExporter.export(withOk, de))

        val result = XliffImporter.import(withOk, document)

        assertEquals(listOf("days", "items", "ok", "save"), result.report.unchanged.sorted(), result.report.toString())
        assertTrue(result.report.identicalToSource.isEmpty(), result.report.toString())
        assertEquals(listOf("greeting", "months[0]", "months[1]"), result.report.untranslated.sorted())
        assertFalse(result.report.hasChanges)
    }

    @Test
    fun `the reader takes approved yes only`() {
        val units = XliffReader.read(
            xliff(unit("a", "A", "X", approved = "yes") + unit("b", "B", "Y", approved = "no") + unit("c", "C", "Z")),
        ).files.single().units

        assertEquals(listOf(true, false, false), units.map { it.approved })
    }
}
