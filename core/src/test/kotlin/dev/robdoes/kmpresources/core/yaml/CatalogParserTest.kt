package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CatalogParserTest {

    private val parser = CatalogParser()
    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")

    private fun base(text: String) = CatalogSource("kmp-resources.yml", text.trimIndent())

    private fun success(result: CatalogParseResult) =
        assertIs<CatalogParseResult.Success>(result, "unexpected problems: ${result.problems}")

    private fun failure(result: CatalogParseResult) = assertIs<CatalogParseResult.Failure>(result)

    @Test
    fun `parses inline catalog with all value types`() {
        val result = success(
            parser.parse(
                base(
                    """
                    schemaVersion: 1
                    defaultLocale: en-US
                    locales: [en-US, de-DE]
                    strings:
                      generic_button_save:
                        context: "Label of save buttons"
                        modules:
                          - :feature:timer:setup
                          - ":feature:hashtag:presentation"
                        values:
                          en-US: "Save"
                          de-DE: Speichern
                      timer_days_left:
                        type: plural
                        modules: [":feature:timer:presentation"]
                        values:
                          en-US: { other: "%d days left", one: "%d day left" }
                      weekdays:
                        type: array
                        translatable: false
                        modules: [":androidApp"] # flow lists need quotes around paths starting with ':'
                        values:
                          en-US: [Mon, Tue]
                    """,
                ),
            ),
        )
        val catalog = result.catalog
        assertEquals(en, catalog.defaultLocale)
        assertEquals(listOf(en, de), catalog.locales)
        assertEquals(listOf("generic_button_save", "timer_days_left", "weekdays"), catalog.entries.keys.toList())

        val save = catalog.entries.getValue("generic_button_save")
        assertEquals(ResourceType.STRING, save.type)
        assertEquals("Label of save buttons", save.context)
        assertEquals(listOf(":feature:hashtag:presentation", ":feature:timer:setup"), save.modules.map(ModulePath::value))
        assertEquals(ResourceValue.Text("Speichern"), save.values[de])

        val plural = assertIs<ResourceValue.Plural>(catalog.entries.getValue("timer_days_left").values[en])
        assertEquals(listOf(PluralCategory.ONE, PluralCategory.OTHER), plural.forms.keys.toList())

        val weekdays = catalog.entries.getValue("weekdays")
        assertEquals(false, weekdays.translatable)
        assertEquals(ResourceValue.StringArray(listOf("Mon", "Tue")), weekdays.values[en])
        assertEquals(listOf(":androidApp", ":feature:hashtag:presentation", ":feature:timer:presentation", ":feature:timer:setup"), catalog.modules.map { it.value })
    }

    @Test
    fun `parses module-qualified ids, names, duplicates and resolution`() {
        val catalog = success(
            parser.parse(
                base(
                    """
                    schemaVersion: 1
                    defaultLocale: en-US
                    strings:
                      ":feature:auth/save":
                        modules: [":feature:auth"]
                        resolution: separate
                        duplicates: ["generic_save"]
                        values: { en-US: "Save" }
                      ":feature:task/save_alt":
                        name: save
                        modules: [":feature:task"]
                        values: { en-US: "Store" }
                      generic_save: { values: { en-US: "Save" } }
                    """,
                ),
            ),
        ).catalog
        val auth = catalog.entries.getValue(":feature:auth/save")
        assertEquals("save", auth.name)
        assertEquals(dev.robdoes.kmpresources.core.model.ClashResolution.SEPARATE, auth.resolution)
        assertEquals(listOf("generic_save"), auth.duplicates)
        assertEquals("save", catalog.entries.getValue(":feature:task/save_alt").name)
        assertEquals("generic_save", catalog.entries.getValue("generic_save").name)

        val invalid = failure(parser.parse(base("schemaVersion: 1\ndefaultLocale: en-US\nstrings:\n  \":a::b/x\": {}\n  ok: { name: \"1bad\" }\n"))).problems
        assertEquals(listOf(4, 5), invalid.map { it.line })
    }

    @Test
    fun `parses settings and falls back to defaults`() {
        val custom = success(
            parser.parse(
                base(
                    """
                    schemaVersion: 1
                    defaultLocale: en-US
                    settings:
                      layout: split
                      splitThreshold: { maxEntries: 50 }
                      defaultFileName: "string.xml"
                    """,
                ),
            ),
        ).catalog.settings
        assertEquals(dev.robdoes.kmpresources.core.model.LayoutMode.SPLIT, custom.layout)
        assertEquals(dev.robdoes.kmpresources.core.model.SplitThreshold(50, 4), custom.splitThreshold)
        assertEquals("string.xml", custom.defaultFileName)

        assertEquals(dev.robdoes.kmpresources.core.model.CatalogSettings(), success(parser.parse(base("schemaVersion: 1\ndefaultLocale: en-US\n"))).catalog.settings)
        failure(parser.parse(base("schemaVersion: 1\ndefaultLocale: en-US\nsettings: { layout: sideways, defaultFileName: x.txt }\n")))
    }

    @Test
    fun `keeps YAML-looking texts verbatim`() {
        val catalog = success(
            parser.parse(
                base(
                    """
                    schemaVersion: 1
                    defaultLocale: en-US
                    strings:
                      a: { values: { en-US: yes } }
                      b: { values: { en-US: 1.10 } }
                      c: { values: { en-US: "Line 1\nLine \"2\"" } }
                      d: { values: { en-US: } }
                    """,
                ),
            ),
        ).catalog
        assertEquals(ResourceValue.Text("yes"), catalog.entries.getValue("a").values[en])
        assertEquals(ResourceValue.Text("1.10"), catalog.entries.getValue("b").values[en])
        assertEquals(ResourceValue.Text("Line 1\nLine \"2\""), catalog.entries.getValue("c").values[en])
        assertTrue(catalog.entries.getValue("d").values.isEmpty(), "empty value means 'not translated'")
    }

    @Test
    fun `merges split locale files`() {
        val catalog = success(
            parser.parse(
                base(
                    """
                    schemaVersion: 1
                    defaultLocale: en-US
                    locales: [en-US, de-DE]
                    strings:
                      save: { modules: [":app"], values: { en-US: "Save" } }
                      days: { type: plural, values: { en-US: { other: "days" } } }
                    """,
                ),
                listOf(
                    CatalogSource(
                        "kmp-resources.de-DE.yml",
                        """
                        strings:
                          save: "Speichern"
                          days:
                            one: "Tag"
                            other: "Tage"
                        """.trimIndent(),
                    ),
                ),
            ),
        ).catalog
        assertEquals(ResourceValue.Text("Speichern"), catalog.entries.getValue("save").values[de])
        assertEquals(
            ResourceValue.Plural(mapOf(PluralCategory.ONE to "Tag", PluralCategory.OTHER to "Tage")),
            catalog.entries.getValue("days").values[de],
        )
    }

    @Test
    fun `reports errors with file and line`() {
        val problems = failure(
            parser.parse(
                base(
                    """
                    schemaVersion: 1
                    defaultLocale: en-US
                    strings:
                      ok: { values: { en-US: "x" } }
                      bad-key: { values: { en-US: "x" } }
                      wrong_type: { type: list }
                      unknown_field: { colour: red }
                      bad_module: { modules: [":a/b"] }
                      undeclared: { values: { fr-FR: "x" } }
                      plural_as_text: { type: plural, values: { en-US: "x" } }
                      ok: { values: { en-US: "duplicate" } }
                    """,
                ),
            ),
        ).problems
        val byLine = problems.associate { it.line to it.message }
        assertEquals(setOf(5, 6, 7, 8, 9, 10, 11), byLine.keys, problems.joinToString("\n"))
        assertTrue(byLine.getValue(5).contains("Invalid id 'bad-key'"))
        assertTrue(byLine.getValue(11).contains("Duplicate key 'ok'"))
        assertTrue(problems.all { it.fileName == "kmp-resources.yml" })
    }

    @Test
    fun `rejects locale files for unknown keys, unknown locales and conflicting values`() {
        val baseFile = base(
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de-DE]
            strings:
              save: { values: { en-US: "Save", de-DE: "Speichern" } }
            """,
        )
        val problems = failure(
            parser.parse(
                baseFile,
                listOf(
                    CatalogSource("kmp-resources.de-DE.yml", "strings:\n  save: \"Sichern\"\n  missing: \"x\"\n"),
                    CatalogSource("kmp-resources.fr-FR.yml", "strings: {}\n"),
                    CatalogSource("kmp-resources.en-US.yml", "strings: {}\n"),
                ),
            ),
        ).problems.map { it.toString() }
        assertTrue(problems.any { "kmp-resources.de-DE.yml:2" in it && "both here and in" in it }, problems.joinToString("\n"))
        assertTrue(problems.any { "kmp-resources.de-DE.yml:3" in it && "does not exist" in it })
        assertTrue(problems.any { "kmp-resources.fr-FR.yml" in it && "not declared" in it })
        assertTrue(problems.any { "kmp-resources.en-US.yml" in it && "default locale" in it })
    }

    @Test
    fun `rejects newer schema versions and broken YAML`() {
        val newer = failure(parser.parse(base("schemaVersion: 2\ndefaultLocale: en-US\n"))).problems
        assertTrue(newer.single().message.contains("Unsupported schemaVersion 2"))

        val broken = failure(parser.parse(base("schemaVersion: 1\nstrings: [unclosed\n"))).problems
        assertTrue(broken.single().message.startsWith("Invalid YAML"))
        assertTrue(broken.single().line != null)
    }

    @Test
    fun `rejects aliases to prevent billion laughs`() {
        val text = "schemaVersion: 1\ndefaultLocale: en-US\nlocales: &l [en-US]\nstrings: { a: { modules: *l } }\n"
        failure(parser.parse(base(text)))
    }
}
