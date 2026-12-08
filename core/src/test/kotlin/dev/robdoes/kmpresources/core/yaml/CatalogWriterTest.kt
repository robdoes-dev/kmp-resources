package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CatalogWriterTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de),
        entries = sortedMapOf(
            "weekdays" to CatalogEntry(
                id = "weekdays",
                type = ResourceType.ARRAY,
                modules = listOf(ModulePath.parse(":androidApp")),
                values = mapOf(en to ResourceValue.StringArray(listOf("Mon", "Tue"))),
                translatable = false,
            ),
            "generic_button_save" to CatalogEntry(
                id = "generic_button_save",
                type = ResourceType.STRING,
                modules = listOf(ModulePath.parse(":feature:b"), ModulePath.parse(":feature:a")),
                values = mapOf(de to ResourceValue.Text("Speichern"), en to ResourceValue.Text("Save \"now\"\n")),
                context = "Save buttons",
                xmlComment = true,
            ),
            ":feature:a/title" to CatalogEntry(
                id = ":feature:a/title",
                type = ResourceType.STRING,
                modules = listOf(ModulePath.parse(":feature:a")),
                values = mapOf(en to ResourceValue.Text("Title")),
                name = "screen_title",
                duplicates = listOf("generic_button_save"),
                resolution = dev.robdoes.kmpresources.core.model.ClashResolution.SEPARATE,
            ),
            "days" to CatalogEntry(
                id = "days",
                type = ResourceType.PLURAL,
                modules = emptyList(),
                values = mapOf(
                    en to ResourceValue.Plural(mapOf(PluralCategory.OTHER to "%d days", PluralCategory.ONE to "%d day")),
                    de to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Tag", PluralCategory.OTHER to "%d Tage")),
                ),
            ),
        ),
    )

    @Test
    fun `inline output is stable and readable`() {
        val files = CatalogWriter().write(catalog, CatalogLayout.INLINE)
        assertEquals(setOf("kmp-resources.yml"), files.keys)
        assertEquals(
            """
            # KMP Resources catalog – single source of truth for string resources. Edit via the KMP Resources IDE plugin.
            schemaVersion: 1
            defaultLocale: en-US
            locales:
              - en-US
              - de-DE
            settings:
              layout: auto
              splitThreshold:
                maxEntries: 500
                maxLocales: 4
              defaultFileName: "strings.xml"
            strings:
              ":feature:a/title":
                type: string
                name: "screen_title"
                resolution: separate
                duplicates:
                  - "generic_button_save"
                modules:
                  - ":feature:a"
                values:
                  en-US: "Title"
              days:
                type: plural
                modules: []
                values:
                  en-US:
                    one: "%d day"
                    other: "%d days"
                  de-DE:
                    one: "%d Tag"
                    other: "%d Tage"
              generic_button_save:
                type: string
                context: "Save buttons"
                xmlComment: true
                modules:
                  - ":feature:a"
                  - ":feature:b"
                values:
                  en-US: "Save \"now\"\n"
                  de-DE: "Speichern"
              weekdays:
                type: array
                translatable: false
                modules:
                  - ":androidApp"
                values:
                  en-US:
                    - "Mon"
                    - "Tue"

            """.trimIndent(),
            files.getValue("kmp-resources.yml"),
        )
    }

    @Test
    fun `inline and split layouts round-trip to the same catalog`() {
        val writer = CatalogWriter()
        val parser = CatalogParser()
        for (layout in CatalogLayout.entries) {
            val files = writer.write(catalog, layout)
            val base = CatalogSource("kmp-resources.yml", files.getValue("kmp-resources.yml"))
            val locales = files.filterKeys { it != "kmp-resources.yml" }.map { CatalogSource(it.key, it.value) }
            val parsed = assertIs<CatalogParseResult.Success>(parser.parse(base, locales), "layout $layout").catalog
            assertEquals(catalog.entries.mapValues { it.value.copy(modules = it.value.modules.sorted()) }, parsed.entries, "layout $layout")
            assertEquals(files, writer.write(parsed, layout), "writing again must be byte-identical ($layout)")
        }
    }

    @Test
    fun `split layout keeps only the default locale in the base file`() {
        val files = CatalogWriter().write(catalog, CatalogLayout.SPLIT)
        assertEquals(setOf("kmp-resources.yml", "kmp-resources.de-DE.yml"), files.keys)
        val de = files.getValue("kmp-resources.de-DE.yml")
        assertEquals(
            """
            strings:
              days:
                one: "%d Tag"
                other: "%d Tage"
              generic_button_save: "Speichern"

            """.trimIndent(),
            de.substringAfter('\n'),
        )
    }

    @Test
    fun `texts that read as YAML null are quoted and round-trip as text`() {
        val nullish = listOf("~", "null", "Null", "NULL")
        val catalog = Catalog(
            defaultLocale = en,
            locales = listOf(en, de),
            entries = nullish.withIndex().associateTo(sortedMapOf()) { (i, text) ->
                "text_$i" to CatalogEntry(
                    id = "text_$i",
                    type = ResourceType.STRING,
                    modules = listOf(ModulePath.parse(":app")),
                    values = mapOf(en to ResourceValue.Text(text), de to ResourceValue.Text(text)),
                )
            },
        )
        for (layout in CatalogLayout.entries) {
            val files = CatalogWriter().write(catalog, layout)
            nullish.forEach { text ->
                assertTrue(files.values.none { file -> file.lines().any { it.trimEnd().endsWith(": $text") } }, "'$text' written bare ($layout)")
            }
            val base = CatalogSource("kmp-resources.yml", files.getValue("kmp-resources.yml"))
            val locales = files.filterKeys { it != "kmp-resources.yml" }.map { CatalogSource(it.key, it.value) }
            val parsed = assertIs<CatalogParseResult.Success>(CatalogParser().parse(base, locales), "layout $layout").catalog
            assertEquals(catalog.entries, parsed.entries, "layout $layout")
        }
    }

    @Test
    fun `quote escapes control characters`() {
        assertEquals("\"a\\\\b \\\"c\\\" \\t \\u0007 ü\"", CatalogWriter.quote("a\\b \"c\" \t \u0007 ü"))
    }
}
