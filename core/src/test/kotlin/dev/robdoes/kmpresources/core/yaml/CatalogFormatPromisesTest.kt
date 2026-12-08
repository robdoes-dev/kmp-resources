package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins documented promises of the YAML format (docs/catalog/format.md, docs/catalog/layout.md) on the parser.
 * Every test quotes the documentation line it is written from.
 */
class CatalogFormatPromisesTest {

    private val parser = CatalogParser()
    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")

    private fun base(text: String) = CatalogSource("kmp-resources.yml", text.trimIndent() + "\n")

    private fun parse(text: String, vararg localeFiles: CatalogSource) = parser.parse(base(text), localeFiles.toList())

    private fun success(result: CatalogParseResult) =
        assertIs<CatalogParseResult.Success>(result, "unexpected problems: ${result.problems}")

    private fun failure(result: CatalogParseResult) =
        assertIs<CatalogParseResult.Failure>(result, "expected the catalog to be rejected")

    // format.md:72 "defaultLocale | yes" (required); format.md:156 "... are errors with file name and line".
    @Test
    fun `a missing defaultLocale is an error with file and line`() {
        val problems = failure(parse("schemaVersion: 1\nstrings: {}")).problems
        val problem = problems.single { "defaultLocale" in it.message }
        assertEquals(CatalogProblem.Severity.ERROR, problem.severity)
        assertEquals("kmp-resources.yml", problem.fileName)
        assertNotNull(problem.line, "the problem must name a line: $problem")
    }

    // format.md:73 "The default locale is always included, even if it is missing from the list."
    @Test
    fun `the default locale is always part of locales`() {
        val catalog = success(parse("schemaVersion: 1\ndefaultLocale: en-US\nlocales: [de]")).catalog
        assertTrue(en in catalog.locales, "locales = ${catalog.locales}")
        assertTrue(de in catalog.locales)
    }

    // format.md:78 "Any other field is reported as an error."
    @Test
    fun `an unknown root field is an error`() {
        val problems = failure(parse("schemaVersion: 1\ndefaultLocale: en-US\ncolour: red")).problems
        assertTrue(problems.any { "colour" in it.message && it.line == 3 }, problems.joinToString("\n"))
    }

    // format.md:260-261 "maxEntries: 500  # positive integer", "maxLocales: 4  # positive integer".
    @Test
    fun `split thresholds must be positive integers`() {
        for (field in listOf("maxEntries", "maxLocales")) {
            for (value in listOf("0", "-1")) {
                val result = parse("schemaVersion: 1\ndefaultLocale: en-US\nsettings:\n  splitThreshold:\n    $field: $value")
                val problems = failure(result).problems
                assertTrue(problems.any { field in it.message }, "$field: $value -> ${problems.joinToString("\n")}")
            }
        }
        // Counter-check: 1 is a positive integer.
        success(parse("schemaVersion: 1\ndefaultLocale: en-US\nsettings:\n  splitThreshold:\n    maxEntries: 1\n    maxLocales: 1"))
    }

    // format.md:199-201 "a missing value means not translated yet ... An explicit null (or ~) means the same."
    // format.md:280-281 every text is a double-quoted string so that YAML coercion (null) cannot change a translation.
    @Test
    fun `null and tilde mean not translated, a quoted null is text`() {
        val catalog = success(
            parse(
                """
                schemaVersion: 1
                defaultLocale: en-US
                locales: [en-US, de]
                strings:
                  plain_null:
                    values:
                      en-US: "Hello"
                      de: null
                  tilde:
                    values:
                      en-US: "Hello"
                      de: ~
                  quoted:
                    values:
                      en-US: "Hello"
                      de: "null"
                """,
            ),
        ).catalog
        val values = listOf("plain_null", "tilde", "quoted").associateWith { catalog.entries.getValue(it).values[de] }
        assertEquals(mapOf("plain_null" to null, "tilde" to null, "quoted" to ResourceValue.Text("null")), values)
    }

    // CHANGELOG [Unreleased] Fixed: "A plain `~`, `null`, `Null` or `NULL` now means *not translated*, as documented;
    // quoted (`"~"`, `"null"`) it stays text."
    @Test
    fun `every plain YAML null spelling means not translated, quoted spellings are text`() {
        val spellings = listOf("null", "Null", "NULL", "~")
        val entries = spellings.withIndex().joinToString("\n") { (index, spelling) ->
            "  plain_$index: { values: { en-US: \"Hello\", de: $spelling } }\n" +
                "  quoted_$index: { values: { en-US: \"Hello\", de: \"$spelling\" } }"
        }
        val catalog = success(parse("schemaVersion: 1\ndefaultLocale: en-US\nlocales: [en-US, de]\nstrings:\n$entries")).catalog

        spellings.forEachIndexed { index, spelling ->
            val plain = catalog.entries.getValue("plain_$index")
            assertEquals(null, plain.values[de], "plain $spelling must mean not translated")
            assertEquals(ResourceValue.Text("Hello"), plain.values[en])
            assertEquals(ResourceValue.Text(spelling), catalog.entries.getValue("quoted_$index").values[de], "quoted $spelling")
        }
    }

    // format.md:71 "A higher version than the plugin supports is an error ("please update the plugin")."
    @Test
    fun `a newer schemaVersion is an error that asks to update the plugin`() {
        val problem = failure(parse("schemaVersion: 2\ndefaultLocale: en-US")).problems.single()
        assertEquals(CatalogProblem.Severity.ERROR, problem.severity)
        assertTrue("schemaVersion 2" in problem.message, problem.message)
        assertTrue("please update the plugin" in problem.message.lowercase(), problem.message)
        // Counter-check: the supported version is accepted.
        success(parse("schemaVersion: 1\ndefaultLocale: en-US"))
    }

    // format.md:130 "Names consist of letters, digits, _ and ., and start with a letter or _".
    @Test
    fun `entry names follow the documented character rules`() {
        val valid = mapOf("_a" to true, "a.b" to true, "a1_b" to true, "1a" to false, "a-b" to false)
        for ((name, expectedValid) in valid) {
            // As plain id (the name equals the id, format.md:121) ...
            val asId = parse("schemaVersion: 1\ndefaultLocale: en-US\nstrings:\n  \"$name\": { values: { en-US: \"x\" } }")
            // ... and as module-qualified id (the name is the part after the last '/', format.md:123).
            val qualified = parse("schemaVersion: 1\ndefaultLocale: en-US\nstrings:\n  \":app/$name\": { modules: [\":app\"], values: { en-US: \"x\" } }")
            // ... and as explicit name: field (format.md:125).
            val explicit = parse("schemaVersion: 1\ndefaultLocale: en-US\nstrings:\n  other: { name: \"$name\", values: { en-US: \"x\" } }")
            for ((form, result) in listOf("id" to asId, "qualified id" to qualified, "name:" to explicit)) {
                if (expectedValid) {
                    success(result)
                } else {
                    val problems = failure(result).problems
                    assertTrue(problems.any { name in it.message && it.line == 4 }, "'$name' as $form: ${problems.joinToString("\n")}")
                }
            }
        }
    }

    // layout.md:39 "the only allowed root field is `strings`, mapping entry ids to values of the entry's type".
    @Test
    fun `a locale file with another root key is an error`() {
        val result = parse(
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de]
            strings:
              save: { values: { en-US: "Save" } }
            """,
            CatalogSource("kmp-resources.de.yml", "strings:\n  save: \"Speichern\"\nsettings: {}\n"),
        )
        val problems = failure(result).problems
        assertTrue(problems.any { it.fileName == "kmp-resources.de.yml" && "settings" in it.message }, problems.joinToString("\n"))
    }

    // layout.md:83-84 "with catalogFile = file("texts.yml") the locale files are called texts.de-DE.yml".
    @Test
    fun `a custom base name derives the locale file names`() {
        val names = CatalogFileNames("texts")
        assertEquals("texts.de-DE.yml", names.localeFileName(LocaleTag.parse("de-DE")))
        assertEquals(LocaleTag.parse("de-DE"), names.localeOf("texts.de-DE.yml"))
        assertEquals(null, names.localeOf("kmp-resources.de-DE.yml"))
    }

    // format.md, Settings: "composeResourcesOutput | source | ... source or build"; unknown values are errors.
    @Test
    fun `composeResourcesOutput accepts source and build and rejects other values`() {
        assertEquals(
            dev.robdoes.kmpresources.core.model.ComposeResourcesOutput.SOURCE,
            success(parse("schemaVersion: 1\ndefaultLocale: en-US")).catalog.settings.composeResourcesOutput,
        )
        assertEquals(
            dev.robdoes.kmpresources.core.model.ComposeResourcesOutput.BUILD,
            success(parse("schemaVersion: 1\ndefaultLocale: en-US\nsettings:\n  composeResourcesOutput: build")).catalog.settings.composeResourcesOutput,
        )
        val problem = failure(parse("schemaVersion: 1\ndefaultLocale: en-US\nsettings:\n  composeResourcesOutput: target")).problems
            .single { "composeResourcesOutput" in it.message }
        assertNotNull(problem.line, "the problem must name a line: $problem")
    }

    // format.md, Settings: "written only when it is build, so catalogs that keep the default stay readable by older
    // plugin versions".
    @Test
    fun `composeResourcesOutput is written only when it is build and survives a round trip`() {
        val catalog = success(parse("schemaVersion: 1\ndefaultLocale: en-US\nsettings:\n  composeResourcesOutput: build")).catalog
        val written = CatalogWriter().write(catalog).getValue("kmp-resources.yml")
        assertTrue("  composeResourcesOutput: build\n" in written, written)
        assertEquals(catalog.settings, success(parser.parse(CatalogSource("kmp-resources.yml", written), emptyList())).catalog.settings)

        val plain = CatalogWriter().write(success(parse("schemaVersion: 1\ndefaultLocale: en-US")).catalog).getValue("kmp-resources.yml")
        assertTrue("composeResourcesOutput" !in plain, plain)
    }
}
