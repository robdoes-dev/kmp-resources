package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Imports real `strings.xml` files from open-source apps (see `fixtures/real/SOURCES.md`) and checks the doc
 * promise, whatever the importer decides about each file:
 *
 * - D1 (docs/gradle/import.md "Verification", docs/migration-from-v1.md step 4): if the report says
 *   "Safe to apply", regenerating from the catalog reproduces every original file, so every original string
 *   resource reappears with all its attributes. Otherwise the report must not be safe to apply.
 * - F4: one of the dropped attributes could be `formatted="false"`, which AAPT2 needs for texts with several
 *   non-positional placeholders (barcodeeye, synthetic).
 * - F5: `tools:ignore` only affects Lint (tetherfusenet, synthetic); still covered by D1.
 */
class RealFixtureImportTest {

    private val en = LocaleTag.parse("en-US")

    /** Reads every `res/values*\/strings.xml` of one fixture project as Android sources of one module. */
    private fun sourcesOf(project: String): List<ImportSource> {
        val url = javaClass.classLoader.getResource("fixtures/real/$project/res")
            ?: error("fixture project '$project' not found on the test classpath")
        val res = File(url.toURI())
        val module = ModulePath.parse(":$project")
        return res.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values") }
            .sortedBy { it.name }
            .mapNotNull { dir -> File(dir, "strings.xml").takeIf { it.isFile } }
            .map { ImportRoundTrip.android(module, it.parentFile.name, it.readText()) }
            .also { check(it.isNotEmpty()) { "no strings.xml in fixture project '$project'" } }
    }

    private fun assertReproducedOrBlocked(project: String, defaultLocale: LocaleTag = en) {
        val sources = sourcesOf(project)
        val outcome = ImportRoundTrip.run(sources, defaultLocale)
        val lost = ImportRoundTrip.lostAttributes(sources, outcome)
        if (lost.isNotEmpty() && outcome.report.isSafeToApply) {
            fail(
                "D1 ($project): 'Safe to apply' but regenerating does not reproduce these resources " +
                    "(missing, or attributes differ):\n" +
                    lost.entries.joinToString("\n") { (path, elements) ->
                        "  $path:\n" + elements.joinToString("\n") { "    $it" }
                    },
            )
        }
    }

    // F4 + D1: formatted="false" on "Substitutions: %s = contents, %f = format, %t = type".
    @Test
    fun `barcodeeye is reproduced or blocked`() = assertReproducedOrBlocked("barcodeeye")

    // F4 + D1: formatted="false" together with translatable="false", plus a values-de translation.
    @Test
    fun `dictionary is reproduced or blocked`() = assertReproducedOrBlocked("dictionary")

    // D1: xliff:g markup (must be blocked rather than dropped), product= variants, <skip />, plurals, arrays and
    // a non-locale qualifier folder (values-mcc262).
    @Test
    fun `aosp calendar is reproduced or blocked`() = assertReproducedOrBlocked("aosp-calendar")

    // D1: CDATA section inside a quoted text.
    @Test
    fun `thunderbird openpgp is reproduced or blocked`() = assertReproducedOrBlocked("thunderbird-openpgp")

    // F5 + D1: element-level tools:ignore on four strings, multi-line start tags.
    @Test
    fun `tetherfusenet is reproduced or blocked`() = assertReproducedOrBlocked("tetherfusenet")

    // F4 + F5 + D1: synthetic file with "%s von %s" formatted="false", tools:ignore and a values-night folder.
    @Test
    fun `synthetic fixture is reproduced or blocked`() = assertReproducedOrBlocked("synthetic")

    // D1: tools:ignore on a plural item (next to quantity) and on a string-array item; the catalog has no place for
    // attributes on items, so they must be blocked rather than dropped.
    @Test
    fun `synthetic item attributes fixture is reproduced or blocked`() = assertReproducedOrBlocked("synthetic-item-attributes")

    // docs/gradle/import.md "Blocking findings": an attribute on an <item> other than quantity blocks, naming file,
    // entry and attribute.
    @Test
    fun `synthetic item attributes fixture is not safe to apply and names every item attribute`() {
        val report = ImportRoundTrip.run(sourcesOf("synthetic-item-attributes"), en).report
        val file = ":synthetic-item-attributes/src/main/res/values/strings.xml"
        assertTrue(!report.isSafeToApply, "an attribute on an <item> must block the import")
        assertTrue(
            "$file: 'tasks_left' has the attribute 'tools:ignore' on an <item>, which the catalog cannot represent yet" in report.blocking &&
                "$file: 'sizes' has the attribute 'tools:ignore' on an <item>, which the catalog cannot represent yet" in report.blocking,
            report.blocking.joinToString("\n"),
        )
    }

    // D1: a plural item with an unknown quantity or without quantity has no place in the catalog, so it must be
    // blocked rather than dropped.
    @Test
    fun `synthetic plural quantity fixture is reproduced or blocked`() = assertReproducedOrBlocked("synthetic-plural-quantity")

    // docs/gradle/import.md "Blocking findings": an invalid quantity blocks, naming file, entry and the quantity.
    @Test
    fun `synthetic plural quantity fixture is not safe to apply and names every invalid quantity`() {
        val report = ImportRoundTrip.run(sourcesOf("synthetic-plural-quantity"), en).report
        val file = ":synthetic-plural-quantity/src/main/res/values/strings.xml"
        assertTrue(!report.isSafeToApply, "an invalid quantity must block the import")
        assertTrue(
            "$file: 'tasks_left' has an <item> with an invalid quantity ('ones'); use one of zero, one, two, few, many, other" in report.blocking &&
                "$file: 'files' has an <item> with an invalid quantity (missing); use one of zero, one, two, few, many, other" in report.blocking,
            report.blocking.joinToString("\n"),
        )
    }

    // D1: a duplicate quantity and elements other than <item> inside <plurals> / <string-array> are blocked rather
    // than dropped.
    @Test
    fun `synthetic item children fixture is reproduced or blocked`() = assertReproducedOrBlocked("synthetic-item-children")

    // docs/gradle/import.md "Blocking findings": duplicate quantities and unknown child elements block, naming file,
    // entry and the quantity or element.
    @Test
    fun `synthetic item children fixture is not safe to apply and names every duplicate and unknown element`() {
        val report = ImportRoundTrip.run(sourcesOf("synthetic-item-children"), en).report
        val file = ":synthetic-item-children/src/main/res/values/strings.xml"
        assertTrue(!report.isSafeToApply, "a duplicate quantity or an unknown child element must block the import")
        assertTrue(
            "$file: 'tasks_left' has more than one <item> with the quantity 'one'; keep one" in report.blocking &&
                "$file: 'files' contains <b> next to its items; only <item> (and <skip>, <eat-comment>) can be imported" in report.blocking &&
                "$file: 'sizes' contains <string> next to its items; only <item> (and <skip>, <eat-comment>) can be imported" in report.blocking,
            report.blocking.joinToString("\n"),
        )
    }

    // D1: markup is blocked rather than dropped. The calendar file has <xliff:g> in many strings, so the import
    // must not be safe to apply (the docs list markup as a blocking finding).
    @Test
    fun `aosp calendar with xliff markup is not safe to apply`() {
        val outcome = ImportRoundTrip.run(sourcesOf("aosp-calendar"), en)
        assertTrue(!outcome.report.isSafeToApply, "D1: <xliff:g> markup must block the import")
    }

    // D1: the qualifier folders values-mcc262 and values-night are not locales; the docs say they are listed
    // under "Not imported", so the user sees them.
    @Test
    fun `non-locale qualifier folders are reported as not imported`() {
        val calendar = ImportRoundTrip.run(sourcesOf("aosp-calendar"), en).report
        assertTrue(calendar.skipped.any { "values-mcc262" in it }, "skipped: ${calendar.skipped}")
        val synthetic = ImportRoundTrip.run(sourcesOf("synthetic"), en).report
        assertTrue(synthetic.skipped.any { "values-night" in it }, "skipped: ${synthetic.skipped}")
    }
}
