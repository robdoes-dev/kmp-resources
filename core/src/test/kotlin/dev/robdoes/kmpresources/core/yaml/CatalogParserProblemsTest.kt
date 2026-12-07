package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.CatalogSettings
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every malformed catalog is rejected with a [CatalogParseResult.Failure] that names the problem, so nothing is ever
 * generated from a half-read catalog; explicit YAML nulls (`~`) mean "not set". Found by mutation testing
 * (`./gradlew :core:pitest`): before, most shape errors (a list where a mapping belongs, …) were not tested.
 */
class CatalogParserProblemsTest {

    private val parser = CatalogParser()
    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")

    private fun parse(base: String, vararg localeFiles: Pair<String, String>): CatalogParseResult =
        parser.parse(CatalogSource("kmp-resources.yml", base.trimIndent()), localeFiles.map { CatalogSource(it.first, it.second.trimIndent()) })

    private fun header(extra: String = "") = "schemaVersion: 1\ndefaultLocale: en\nlocales: [en, de]\n$extra"

    /** A catalog with one entry `a` whose fields are [fields] (each line indented by four spaces). */
    private fun entry(vararg fields: String) = header("strings:\n  a:\n" + fields.joinToString("") { "    $it\n" })

    private fun assertFails(expected: String, result: CatalogParseResult) {
        val failure = assertIs<CatalogParseResult.Failure>(result, "expected a failure with '$expected'")
        assertTrue(failure.problems.any { expected in it.message }, "expected '$expected' in ${failure.problems.map { it.message }}")
    }

    private fun success(result: CatalogParseResult) = assertIs<CatalogParseResult.Success>(result, "unexpected problems: ${result.problems}").catalog

    @Test
    fun `root problems`() {
        assertEquals(listOf("Catalog file is empty"), assertIs<CatalogParseResult.Failure>(parse("# only a comment")).problems.map { it.message })
        assertFails("Expected a mapping for catalog root", parse("- a"))
        assertFails("'schemaVersion' must be an integer", parse("defaultLocale: en"))
        assertFails("'schemaVersion' must be an integer", parse("schemaVersion: one\ndefaultLocale: en"))
        assertFails("Expected a single value for 'schemaVersion'", parse("schemaVersion: [1]\ndefaultLocale: en"))
        assertFails("Missing required field 'defaultLocale'", parse("schemaVersion: 1"))
        assertFails("Unknown field 'string' in catalog root", parse(header("string: {}")))
        assertFails("Duplicate key 'locales' in catalog root", parse(header("locales: [en]")))
    }

    @Test
    fun `a schemaVersion that is not an integer is reported at its own line, a missing one at the root`() {
        fun problem(text: String) = assertIs<CatalogParseResult.Failure>(parse(text)).problems.single()

        assertEquals(2, problem("defaultLocale: en\nschemaVersion: one").line)
        assertEquals(1, problem("defaultLocale: en\nlocales: [en]").line)
    }

    @Test
    fun `a field with the wrong shape is reported once`() {
        val problems = assertIs<CatalogParseResult.Failure>(parse(entry("translatable: [false]", "values:", "  en: A"))).problems

        assertEquals(listOf("Expected a single value for 'translatable'"), problems.map { it.message })
    }

    @Test
    fun `an invalid default locale is reported once, not also as missing`() {
        val problems = assertIs<CatalogParseResult.Failure>(parse("schemaVersion: 1\ndefaultLocale: 'not a locale'")).problems

        assertEquals(1, problems.size, problems.toString())
        assertTrue(problems.single().message.startsWith("Invalid locale 'not a locale'"), problems.toString())
    }

    @Test
    fun `locales and strings problems`() {
        assertFails("Expected a list for 'locales'", parse("schemaVersion: 1\ndefaultLocale: en\nlocales: en"))
        assertFails("Invalid locale 'x y'", parse("schemaVersion: 1\ndefaultLocale: en\nlocales: [en, 'x y']"))
        assertFails("Expected a single value for 'locale'", parse("schemaVersion: 1\ndefaultLocale: en\nlocales: [[en]]"))
        assertFails("Expected a mapping for strings", parse(header("strings: [a]")))
        assertFails("Invalid id '1a'", parse(header("strings:\n  1a: {}")))
        assertFails("Invalid YAML: Non scalar key", parse(header("strings:\n  ? [a]\n  : {}")))
        assertFails("Expected a mapping for entry 'a'", parse(header("strings:\n  a: text")))
    }

    @Test
    fun `xmlNamespaces problems`() {
        fun namespaces(body: String) = parse(header("xmlNamespaces:\n$body"))
        assertFails("Expected a mapping for xmlNamespaces", parse(header("xmlNamespaces: [a]")))
        assertFails("Invalid namespace prefix '1x'", namespaces("  1x: urn:a"))
        assertFails("The prefix 'xml' is reserved", namespaces("  xml: urn:a"))
        assertFails("The prefix 'xmlns' is reserved", namespaces("  xmlns: urn:a"))
        assertFails("The prefix 'tools' is predefined", namespaces("  tools: urn:a"))
        assertFails("The namespace URI of 'app' must not be empty", namespaces("  app: ' '"))
        assertFails("Expected a single value for 'namespace URI'", namespaces("  app: [urn:a]"))
        assertEquals(mapOf("app" to "urn:a", "tools" to "http://schemas.android.com/tools"), success(namespaces("  app: urn:a\n  tools: http://schemas.android.com/tools")).xmlNamespaces)
    }

    @Test
    fun `settings problems`() {
        fun settings(body: String) = parse(header("settings:\n$body"))
        assertFails("Expected a mapping for settings", parse(header("settings: [a]")))
        assertFails("Unknown layout 'wide'", settings("  layout: wide"))
        assertFails("Expected a single value for 'layout'", settings("  layout: [inline]"))
        assertFails("Expected a mapping for splitThreshold", settings("  splitThreshold: 5"))
        assertFails("'maxEntries' must be a positive integer", settings("  splitThreshold:\n    maxEntries: 0"))
        assertFails("'maxLocales' must be a positive integer", settings("  splitThreshold:\n    maxLocales: many"))
        assertFails("'defaultFileName' must be a file name ending in .xml", settings("  defaultFileName: strings.txt"))
        assertFails("Unknown field 'colour' in settings", settings("  colour: red"))
        assertEquals(CatalogSettings(), success(parse(header("settings: ~"))).settings)
        assertEquals(5, success(settings("  splitThreshold:\n    maxLocales: 5")).settings.splitThreshold.maxLocales)
        assertEquals(CatalogSettings().splitThreshold.maxEntries, success(settings("  splitThreshold:\n    maxLocales: 5")).settings.splitThreshold.maxEntries)
    }

    @Test
    fun `entry field problems`() {
        assertFails("Unknown type 'text'", parse(entry("type: text")))
        assertFails("Expected a single value for 'type'", parse(entry("type: [string]")))
        assertFails("Expected a list for 'modules'", parse(entry("modules: ':app'")))
        assertFails("Invalid module path 'a b'", parse(entry("modules: ['a b']")))
        assertFails("Expected a mapping for values of 'a'", parse(entry("values: [x]")))
        assertFails("Locale 'fr' is not declared in 'locales'", parse(entry("values:", "  fr: x")))
        assertFails("Invalid resource name '1a'", parse(entry("name: 1a")))
        assertFails("Expected a list for 'duplicates'", parse(entry("duplicates: b")))
        assertFails("Unknown resolution 'merge'", parse(entry("resolution: merge")))
        assertFails("'translatable' must be 'true' or 'false'", parse(entry("translatable: yes")))
        assertFails("'xmlComment' must be 'true' or 'false'", parse(entry("xmlComment: 1")))
        assertFails("'formatted' must be 'true' or 'false'", parse(entry("formatted: no")))
        assertFails("Expected a single value for 'formatted'", parse(entry("formatted: [false]")))
    }

    @Test
    fun `value shape problems`() {
        assertFails("'a' is a string; expected a single text value", parse(entry("values:", "  en: [x]")))
        assertFails("'a' is an array; expected a list of texts", parse(entry("type: array", "values:", "  en: x")))
        assertFails("Array items of 'a' must be texts", parse(entry("type: array", "values:", "  en: [x, [y]]")))
        assertFails("'a' is a plural; expected a mapping", parse(entry("type: plural", "values:", "  en: x")))
        assertFails("Unknown plural category 'many_more'", parse(entry("type: plural", "values:", "  en: { other: x, many_more: y }")))
        assertFails("Plural form 'other' of 'a' must be a text", parse(entry("type: plural", "values:", "  en: { other: [x] }")))
    }

    @Test
    fun `xmlAttributes problems`() {
        assertFails("Expected a mapping for xmlAttributes of 'a'", parse(entry("xmlAttributes: [x]")))
        assertFails("Invalid attribute name '1x'", parse(entry("xmlAttributes:", "  1x: v")))
        assertFails("'translatable' cannot be set in xmlAttributes", parse(entry("xmlAttributes:", "  translatable: 'false'")))
        assertFails("Namespace declarations belong in 'xmlNamespaces'", parse(entry("xmlAttributes:", "  xmlns:app: urn:a")))
        assertFails("The prefix 'app' of 'app:x' is not declared", parse(entry("xmlAttributes:", "  app:x: v")))
        assertFails("Expected a single value for 'attribute value'", parse(entry("xmlAttributes:", "  x: [v]")))
        assertEquals(
            mapOf("tools:ignore" to "MissingTranslation", "xml:space" to "preserve"),
            success(parse(entry("xmlAttributes:", "  tools:ignore: MissingTranslation", "  xml:space: preserve"))).entries.getValue("a").xmlAttributes,
        )
    }

    @Test
    fun `explicit nulls mean not set`() {
        val catalog = success(
            parse(
                header(
                    """
                    xmlNamespaces: ~
                    strings:
                      a:
                        name: ~
                        context: ~
                        sourceSet: ~
                        duplicates: ~
                        resolution: ~
                        xmlAttributes: ~
                        values: ~
                      b:
                        values:
                          en: B
                          de: ~
                    """.trimIndent(),
                ),
            ),
        )
        val a = catalog.entries.getValue("a")
        assertEquals("a", a.name)
        assertNull(a.context)
        assertNull(a.sourceSet)
        assertNull(a.resolution)
        assertEquals(emptyList(), a.duplicates)
        assertEquals(emptyMap(), a.xmlAttributes)
        assertEquals(emptyMap(), a.values)
        assertEquals(mapOf(en to ResourceValue.Text("B")), catalog.entries.getValue("b").values)
        assertEquals(emptyMap(), success(parse(header("strings: ~"))).entries)
    }

    @Test
    fun `a module listed twice is a warning, and the module is kept once`() {
        val result = parse(entry("modules: [':app', ':app']", "values:", "  en: A"))

        val success = assertIs<CatalogParseResult.Success>(result)
        assertEquals(listOf(ModulePath.parse(":app")), success.catalog.entries.getValue("a").modules)
        val warning = success.problems.single()
        assertEquals(CatalogProblem.Severity.WARNING, warning.severity)
        assertEquals("Module ':app' is listed more than once", warning.message)
        assertEquals("a", warning.key)
        assertEquals(6, warning.line)
    }

    @Test
    fun `modules listed once are no warning`() {
        assertEquals(emptyList(), assertIs<CatalogParseResult.Success>(parse(entry("modules: [':a', ':b']", "values:", "  en: A"))).problems)
    }

    @Test
    fun `syntax errors report their line`() {
        val problem = assertIs<CatalogParseResult.Failure>(parse("schemaVersion: 1\ndefaultLocale: en\nlocales: [en\nstrings: {}")).problems.single()

        assertTrue(problem.message.startsWith("Invalid YAML: "), problem.message)
        assertEquals(4, problem.line)
    }

    @Test
    fun `aliases of collections are rejected`() {
        assertFails("Invalid YAML", parse(header("strings:\n  a: &x { values: { en: A } }\n  b: *x")))
    }

    @Test
    fun `locale file problems`() {
        val base = entry("values:", "  en: A")
        assertFails("File name does not match 'kmp-resources.<BCP 47 tag>.yml'", parse(base, "kmp-resources.yml.bak" to "strings: {}"))
        assertFails("Expected a mapping for locale file root", parse(base, "kmp-resources.de.yml" to "- a"))
        assertFails("Unknown field 'string' in locale file root", parse(base, "kmp-resources.de.yml" to "string: {}"))
        assertFails("Expected a mapping for strings", parse(base, "kmp-resources.de.yml" to "strings: [a]"))
        assertFails("'a' is a string; expected a single text value", parse(base, "kmp-resources.de.yml" to "strings:\n  a: [x]"))

        assertEquals(mapOf(en to ResourceValue.Text("A")), success(parse(base, "kmp-resources.de.yml" to "")).entries.getValue("a").values)
        assertEquals(mapOf(en to ResourceValue.Text("A")), success(parse(base, "kmp-resources.de.yml" to "strings: ~")).entries.getValue("a").values)
        assertEquals(mapOf(en to ResourceValue.Text("A")), success(parse(base, "kmp-resources.de.yml" to "strings:\n  a: ~")).entries.getValue("a").values)
        assertEquals(
            mapOf(en to ResourceValue.Text("A"), de to ResourceValue.Text("D")),
            success(parse(base, "kmp-resources.de.yml" to "strings:\n  a: D")).entries.getValue("a").values,
        )
    }
}
