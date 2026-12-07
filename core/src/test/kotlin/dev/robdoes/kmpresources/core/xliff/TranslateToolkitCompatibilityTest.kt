package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Checks the XLIFF export and import against translate-toolkit (https://github.com/translate/translate), the
 * library Weblate and Pootle use to read and write XLIFF.
 *
 * The test exports a catalog, runs `tools/xliff-check/translate_toolkit_roundtrip.py`, which reads the file with
 * translate-toolkit, fills every target through its API and saves it, and then imports the files translate-toolkit
 * wrote. The Python interpreter comes from `KMPRES_XLIFF_TOOLKIT_PYTHON` (a virtualenv with the version pinned in
 * `tools/xliff-check/requirements.txt`), or `tools/xliff-check/.venv/bin/python` if it exists. Without either the
 * test is skipped, not failed; CI sets the variable.
 */
class TranslateToolkitCompatibilityTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var python: File
    private lateinit var script: File

    @BeforeEach
    fun locateToolkit() {
        val repo = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, SCRIPT).isFile }
        assumeTrue(repo != null, "$SCRIPT not found above ${System.getProperty("user.dir")}")
        script = File(repo!!, SCRIPT)
        val candidate = System.getenv(PYTHON_ENV)?.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(repo, "tools/xliff-check/.venv/bin/python")
        assumeTrue(
            candidate.canExecute(),
            "translate-toolkit not available: set $PYTHON_ENV to the python of a virtualenv with " +
                "`pip install -r tools/xliff-check/requirements.txt`",
        )
        python = candidate
    }

    private val en = LocaleTag.parse("en")
    private val pl = LocaleTag.parse("pl")
    private val auth = ModulePath.parse(":feature:auth")

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, pl),
        entries = sortedMapOf(
            "save" to CatalogEntry(
                "save", ResourceType.STRING, listOf(auth),
                mapOf(en to ResourceValue.Text("Save"), pl to ResourceValue.Text("Zapisz")),
                context = "Button <label> & \"more\"",
            ),
            ":feature:auth/greeting" to CatalogEntry(
                ":feature:auth/greeting", ResourceType.STRING, listOf(auth),
                mapOf(en to ResourceValue.Text("Hello %1\$s, you have %2\$d messages")),
                context = "Shown after login\nsecond line",
            ),
            "items" to CatalogEntry(
                "items", ResourceType.PLURAL, listOf(auth),
                mapOf(en to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%1\$d item", PluralCategory.OTHER to "%1\$d items"))),
                context = "Cart badge",
            ),
            ":feature:auth/days" to CatalogEntry(
                ":feature:auth/days", ResourceType.ARRAY, listOf(auth),
                mapOf(en to ResourceValue.StringArray(listOf("Mon", "Tue", "Wed"))),
                context = "Week days",
            ),
            "brand" to CatalogEntry(
                "brand", ResourceType.STRING, listOf(auth), mapOf(en to ResourceValue.Text("Momentum")), translatable = false,
            ),
            "brand_count" to CatalogEntry(
                "brand_count", ResourceType.PLURAL, listOf(auth),
                mapOf(en to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%1\$d Momentum", PluralCategory.OTHER to "%1\$d Momentums"))),
                translatable = false,
            ),
        ),
    )

    private val polishForms = listOf(PluralCategory.ONE, PluralCategory.FEW, PluralCategory.MANY, PluralCategory.OTHER)

    /** What the script writes for every translatable unit; same rule as `fill_target` in the script. */
    private fun fillTarget(key: String, source: String): String {
        val placeholders = Regex("""%\d+\$[sd]""").findAll(source).joinToString(" ") { it.value }
        return "T[$key] it's \"quoted\" <b> & </b> 😀\nline 2 $placeholders"
    }

    /** The translations the import must produce from a file the script filled. */
    private fun expectedTranslations(): Map<String, ResourceValue> = mapOf(
        "save" to ResourceValue.Text(fillTarget("save", "Save")),
        ":feature:auth/greeting" to ResourceValue.Text(fillTarget(":feature:auth/greeting", "Hello %1\$s, you have %2\$d messages")),
        "items" to ResourceValue.Plural(
            polishForms.associateWith { fillTarget("items[${it.yamlName}]", if (it == PluralCategory.ONE) "%1\$d item" else "%1\$d items") },
        ),
        ":feature:auth/days" to ResourceValue.StringArray(listOf("Mon", "Tue", "Wed").mapIndexed { i, s -> fillTarget(":feature:auth/days[$i]", s) }),
    )

    private val out by lazy { File(tempDir, "out") }

    /** Exports [catalog] for Polish and runs the script on it. */
    private fun runOnExport(): List<List<String>> =
        runScript(File(tempDir, "pl.xlf").apply { writeText(XliffExporter.export(catalog, pl)) }, out)

    @Test
    fun `translate-toolkit reads the export and its written files import into the expected catalog`() {
        val lines = runOnExport()
        assertEquals(listOf("VERSION", PINNED_VERSION), lines.first(), "translate-toolkit version differs from requirements.txt")

        // What translate-toolkit saw in plain XLIFF mode (factory.getobject / xliff.xlifffile): every trans-unit.
        val plain = lines.filter { it.first() == "PLAIN_UNIT" }.associate { it[1] to it.drop(2) }
        assertEquals(
            listOf(
                ":feature:auth/days[0]", ":feature:auth/days[1]", ":feature:auth/days[2]", ":feature:auth/greeting", "brand",
                "brand_count[one]", "brand_count[few]", "brand_count[many]", "brand_count[other]",
                "items[one]", "items[few]", "items[many]", "items[other]", "save",
            ),
            plain.keys.toList(),
        )
        assertEquals(listOf("Hello %1\$s, you have %2\$d messages", "true", "Shown after login\nsecond line"), plain.getValue(":feature:auth/greeting"))
        assertEquals(listOf("Momentum", "false", ""), plain.getValue("brand"))
        assertEquals(listOf("%1\$d Momentums", "false", ""), plain.getValue("brand_count[many]"))
        assertEquals(listOf("Save", "true", "Button <label> & \"more\""), plain.getValue("save"))

        // In gettext mode (poxliff.PoXliffFile) a plural group is one unit with one source per form, in file order.
        val plurals = lines.filter { it.first() == "PO_PLURAL" }.associate { it[1] to it.drop(2) }
        assertEquals(setOf("items", "brand_count"), plurals.keys)
        assertEquals(listOf("true", "Cart badge", "%1\$d item", "%1\$d items", "%1\$d items", "%1\$d items"), plurals.getValue("items"))
        assertEquals("false", plurals.getValue("brand_count").first())
        assertEquals(
            polishForms.map { "items[${it.yamlName}]" },
            lines.single { it.first() == "PO_PLURAL_CHILDREN" && it[1] == "items" }.drop(2),
        )
        // The array group is not a plural: its items stay separate units.
        val poUnits = lines.filter { it.first() == "PO_UNIT" }.map { it[1] }
        assertEquals(listOf(":feature:auth/days[0]", ":feature:auth/days[1]", ":feature:auth/days[2]", ":feature:auth/greeting", "brand", "save"), poUnits)

        // Both files translate-toolkit wrote import into exactly the texts it was given.
        for (name in listOf("plain.xlf", "poxliff.xlf")) {
            val result = XliffImporter.import(catalog, XliffReader.read(File(out, name).readText()))
            val report = result.report
            assertTrue(
                report.sourceChanged.isEmpty() && report.formatMismatches.isEmpty() && report.unknownIds.isEmpty(),
                "$name: $report",
            )
            expectedTranslations().forEach { (id, value) -> assertEquals(value, result.catalog.entries.getValue(id).values[pl], "$name: $id") }
            assertEquals(null, result.catalog.entries.getValue("brand").values[pl], name)
            assertEquals(null, result.catalog.entries.getValue("brand_count").values[pl], name)
        }
    }

    @Test
    fun `translate-toolkit reads the workflow state of the exported units`() {
        val states = runOnExport().filter { it.first() == "PLAIN_STATE" }.associate { it[1] to it.drop(2) }
        // state="needs-translation": neither fuzzy nor translated (values: isfuzzy, istranslated, isapproved).
        assertEquals(listOf("false", "false", "false"), states.getValue("items[many]"))
        assertEquals(listOf("false", "false", "false"), states.getValue(":feature:auth/greeting"))
        // An existing translation is exported with approved="yes": translate-toolkit's isfuzzy() is
        // `not approved and target`, so without it every existing translation would show as fuzzy.
        assertEquals(listOf("false", "true", "true"), states.getValue("save"))
    }

    @Test
    fun `the import follows the workflow states translate-toolkit writes`() {
        val lines = runOnExport()
        // What the toolkit wrote (action, state, approved), observed rather than assumed.
        val written = lines.filter { it.first() == "STATES_UNIT" }.associate { it[1] to it.drop(2) }
        assertEquals(listOf("fuzzy", "needs-translation", "no"), written.getValue("save"))
        assertEquals(listOf("review", "needs-review-translation", "no"), written.getValue(":feature:auth/greeting"))
        assertEquals(listOf("identical", "translated", "yes"), written.getValue(":feature:auth/days[0]"))

        val result = XliffImporter.import(catalog, XliffReader.read(File(out, "states.xlf").readText()))
        val report = result.report

        // A fuzzy unit ("needs-translation") is not a translation: the existing one stays.
        assertTrue("save" in report.untranslated, report.toString())
        assertEquals(ResourceValue.Text("Zapisz"), result.catalog.entries.getValue("save").values[pl])
        // "needs-review-translation": imported and listed.
        assertEquals(listOf(":feature:auth/greeting"), report.needsReview)
        assertEquals(
            ResourceValue.Text(fillTarget(":feature:auth/greeting", "Hello %1\$s, you have %2\$d messages")),
            result.catalog.entries.getValue(":feature:auth/greeting").values[pl],
        )
        // settarget() marks the unit translated and approved, so a target equal to its source counts.
        assertTrue(report.identicalToSource.isEmpty(), report.toString())
        assertEquals(ResourceValue.StringArray(listOf("Mon", "Tue", "Wed")), result.catalog.entries.getValue(":feature:auth/days").values[pl])
    }

    @Test
    fun `xliff2po and po2xliff do not round-trip the export`() {
        val lines = runOnExport()
        // xliff2po reads the file as plain XLIFF (datatype is not "po"): plural forms become separate msgids, never
        // msgid_plural, and units with the same source are merged (items[few], items[many] and items[other] all
        // have the source "%1$d items" and end up as one PO entry).
        assertEquals(listOf("PO_COUNT", "10", "0"), lines.single { it.first() == "PO_COUNT" })
        assertEquals(1, lines.count { it.first() == "PO_ENTRY" && it[2] == "%1\$d items" })
        // po2xliff writes new numeric ids without resname, so no unit maps back to a catalog entry: the 10 PO entries
        // plus the gettext header unit are all unknown.
        val back = XliffReader.read(File(out, "po2xliff.xlf").readText())
        val result = XliffImporter.import(catalog, back, XliffImportOptions(locale = pl))
        assertTrue(result.report.added.isEmpty() && result.report.changed.isEmpty(), result.report.toString())
        assertEquals((2..12).map { it.toString() }, result.report.unknownIds, result.report.toString())
    }

    /** Runs the script and returns its observation lines, each split into kind and JSON-decoded values. */
    private fun runScript(input: File, out: File): List<List<String>> {
        val process = ProcessBuilder(python.path, "-I", script.path, input.path, out.path)
            .redirectErrorStream(false)
            .start()
        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val stderr = process.errorStream.bufferedReader(Charsets.UTF_8).readText()
        assertTrue(process.waitFor(2, TimeUnit.MINUTES), "script timed out")
        assertEquals(0, process.exitValue(), "script failed:\n$stdout\n$stderr")
        val lines = stdout.lines().filter { it.isNotEmpty() }.map { line -> line.split('\t').let { listOf(it.first()) + it.drop(1).map(::jsonString) } }
        assertEquals("OK", lines.last().first(), stdout)
        return lines
    }

    /** Decodes a value the script printed with `json.dumps(..., ensure_ascii=False)`: a string, bool or number. */
    private fun jsonString(json: String): String {
        if (!json.startsWith('"')) return json
        val body = json.substring(1, json.length - 1)
        return buildString {
            var i = 0
            while (i < body.length) {
                val c = body[i]
                if (c != '\\') { append(c); i++; continue }
                when (val e = body[i + 1]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'b' -> append('\b')
                    'f' -> append('\u000C')
                    'u' -> { append(body.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> append(e)
                }
                i += 2
            }
        }
    }

    private companion object {
        const val SCRIPT = "tools/xliff-check/translate_toolkit_roundtrip.py"
        const val PYTHON_ENV = "KMPRES_XLIFF_TOOLKIT_PYTHON"

        /** Keep in sync with `tools/xliff-check/requirements.txt` and `docs/translation.md`. */
        const val PINNED_VERSION = "3.21.2"
    }
}
