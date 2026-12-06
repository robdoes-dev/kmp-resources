package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.importer.ImportRoundTrip.android
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Attributes on `<string>` elements other than `name` and `translatable` must survive the import, or the import
 * must refuse to apply.
 *
 * Facts and promises pinned here:
 * - F4: AAPT2 fails on `<string name="x">%s von %s</string>` ("multiple substitutions specified in non-positional
 *   format"); with `formatted="false"` it compiles. Dropping the attribute breaks the Android build.
 * - F5: `tools:ignore` does not affect AAPT2, only Lint. Losing it is not a build break, but it is still a loss.
 * - D1 (docs/gradle/import.md, docs/migration-from-v1.md): the import is only applied ("Safe to apply") when
 *   regenerating from the new catalog reproduces every original file; nothing is lost silently; markup is
 *   blocked rather than dropped.
 */
class ImportAttributePreservationTest {

    private val en = LocaleTag.parse("en-US")
    private val app = ModulePath.parse(":app")

    private fun resources(body: String) =
        """<?xml version="1.0" encoding="utf-8"?>
           |<resources xmlns:tools="http://schemas.android.com/tools">
           |$body
           |</resources>""".trimMargin()

    /**
     * Passes if every original attribute is in the regenerated XML, or the report blocks the apply.
     * A safe-to-apply report with a lost attribute is the silent loss that D1 rules out.
     */
    private fun assertKeptOrBlocked(sources: List<ImportSource>, fact: String) {
        val outcome = ImportRoundTrip.run(sources, en)
        val lost = ImportRoundTrip.lostAttributes(sources, outcome)
        if (lost.isNotEmpty() && outcome.report.isSafeToApply) {
            fail(
                "$fact: the import reports 'Safe to apply' but regenerating loses attributes:\n" +
                    lost.entries.joinToString("\n") { (path, elements) -> "  $path: ${elements.joinToString()}" } +
                    "\nregenerated:\n" + outcome.regenerated.values.joinToString("\n"),
            )
        }
    }

    // F4 + D1
    @Test
    fun `formatted false is kept in the regenerated xml or the import blocks`() {
        val sources = listOf(
            android(app, "values", resources("""    <string name="page_of" formatted="false">%s von %s</string>""")),
        )
        assertKeptOrBlocked(sources, "F4")
    }

    // F4 + D1: the attribute also sits on translations; every locale file must keep it.
    @Test
    fun `formatted false on a translation is kept or the import blocks`() {
        val sources = listOf(
            android(app, "values", resources("""    <string name="page_of" formatted="false">%s of %s</string>""")),
            android(app, "values-de", resources("""    <string name="page_of" formatted="false">%s von %s</string>""")),
        )
        assertKeptOrBlocked(sources, "F4")
    }

    // F4 + D1: combined with translatable="false", which the catalog does model.
    @Test
    fun `formatted false next to translatable false is kept or the import blocks`() {
        val sources = listOf(
            android(app, "values", resources("""    <string name="pattern" translatable="false" formatted="false">%d%% of %s</string>""")),
        )
        assertKeptOrBlocked(sources, "F4")
    }

    // F5 + D1: tools:ignore is not a build input, but the doc promises nothing is lost silently.
    @Test
    fun `tools ignore on an element is kept or reported`() {
        val sources = listOf(
            android(app, "values", resources("""    <string name="brand" tools:ignore="MissingTranslation">Acme</string>""")),
        )
        val outcome = ImportRoundTrip.run(sources, en)
        val lost = ImportRoundTrip.lostAttributes(sources, outcome)
        val visible = !outcome.report.isSafeToApply || "tools:ignore" in ImportRoundTrip.reportText(outcome.report)
        assertTrue(
            lost.isEmpty() || visible,
            "F5/D1: tools:ignore was dropped without any trace in the report: $lost\n" +
                "report: ${ImportRoundTrip.reportText(outcome.report)}",
        )
    }

    // D1: product variants are two definitions of one name; keeping only one, or neither attribute, is a loss.
    @Test
    fun `product variants are kept or the import blocks`() {
        val sources = listOf(
            android(
                app,
                "values",
                resources(
                    """    <string name="custom" product="tablet">Custom (tablet)</string>
                      |    <string name="custom" product="default">Custom (phone)</string>""".trimMargin(),
                ),
            ),
        )
        assertKeptOrBlocked(sources, "D1 product")
    }

    // D1: a single product-qualified string; the attribute must not vanish without a trace.
    @Test
    fun `a single product attribute is kept or reported`() {
        val sources = listOf(
            android(app, "values", resources("""    <string name="device" product="tablet">Tablet</string>""")),
        )
        val outcome = ImportRoundTrip.run(sources, en)
        val lost = ImportRoundTrip.lostAttributes(sources, outcome)
        val visible = !outcome.report.isSafeToApply || "product" in ImportRoundTrip.reportText(outcome.report)
        assertTrue(lost.isEmpty() || visible, "D1: product=\"tablet\" was dropped silently: $lost")
    }

    // D1: an attribute the importer cannot know about at all (custom namespace) must not disappear silently.
    @Test
    fun `an unknown namespaced attribute is kept or reported`() {
        val sources = listOf(
            android(
                app,
                "values",
                """<resources xmlns:my="urn:example:custom"><string name="hello" my:origin="crowdin">Hello</string></resources>""",
            ),
        )
        val outcome = ImportRoundTrip.run(sources, en)
        val lost = ImportRoundTrip.lostAttributes(sources, outcome)
        val visible = !outcome.report.isSafeToApply || "my:origin" in ImportRoundTrip.reportText(outcome.report)
        assertTrue(lost.isEmpty() || visible, "D1: unknown attribute my:origin was dropped silently: $lost")
    }

    // Counter-check for the helper: plain strings without extra attributes round-trip and are safe to apply.
    // Guards against the tests above passing only because the helper sees every file as blocked or lost.
    @Test
    fun `plain strings round-trip without loss and are safe to apply`() {
        val sources = listOf(
            android(app, "values", resources("""    <string name="hello">Hello</string>""")),
            android(app, "values-de", resources("""    <string name="hello">Hallo</string>""")),
        )
        val outcome = ImportRoundTrip.run(sources, en)
        assertTrue(outcome.report.isSafeToApply, outcome.report.blocking.joinToString("\n"))
        assertTrue(ImportRoundTrip.lostAttributes(sources, outcome).isEmpty())
        assertTrue(outcome.regenerated.keys.map { it.second }.containsAll(listOf("values", "values-de")), "${outcome.regenerated.keys}")
    }

    // Counter-check for the helper: it must see a lost attribute when the regenerated file lacks one.
    @Test
    fun `the helper detects an attribute that is missing after regeneration`() {
        val plain = listOf(android(app, "values", resources("""    <string name="page_of">%1${'$'}s von %2${'$'}s</string>""")))
        val outcome = ImportRoundTrip.run(plain, en)
        val withAttribute = listOf(
            android(app, "values", resources("""    <string name="page_of" formatted="false">%1${'$'}s von %2${'$'}s</string>""")),
        )
        assertTrue(ImportRoundTrip.lostAttributes(withAttribute, outcome).isNotEmpty())
    }
}
