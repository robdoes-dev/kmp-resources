package dev.robdoes.kmpresources.core

import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.generate.ModuleXmlFile
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.generate.SyncAction
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xliff.XliffExporter
import dev.robdoes.kmpresources.core.xliff.XliffImporter
import dev.robdoes.kmpresources.core.xliff.XliffReader
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A Windows checkout with `core.autocrlf=true` (the Git for Windows default) has CRLF line endings in every text file:
 * catalog, `strings.xml`, XLIFF files and `.kmpresourcesignore`. Such a file must parse, hash and regenerate exactly
 * like its LF original, otherwise every generated file would count as edited by hand or out of date on Windows.
 *
 * Why this holds: XML processors turn `\r\n` into `\n` before parsing (XML 1.0, section 2.11 "End-of-Line Handling"),
 * YAML processors do the same for line breaks inside scalars (YAML 1.2.2, section 5.4 "Line Break Characters"), and
 * the ignore file is split with [lineSequence], which accepts `\r\n`. These tests pin that for the formats as used.
 */
class CrlfLineEndingsTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")

    private fun String.crlf(): String = replace("\r\n", "\n").replace("\n", "\r\n")

    /** Covers flow and block mappings, comments, plurals, arrays, a literal block scalar and a folded quoted scalar. */
    private val base = """
        # KMP Resources catalog
        schemaVersion: 1
        defaultLocale: en
        locales: [en, de]
        strings:
          save:
            modules: [":app"]
            context: "Label of the save button"
            values:
              en: "Save"
          intro:
            modules: [":app"]
            values:
              en: |
                First line
                Second line
          folded:
            modules: [":app"]
            values:
              en: "one
                two"
          days:
            type: plural
            modules: [":app"]
            values:
              en: { one: "%d day", other: "%d days" }
          weekdays:
            type: array
            modules: [":app"]
            values:
              en: [Mon, Tue]
    """.trimIndent() + "\n"

    private val germanFile = """
        strings:
          save: "Speichern"
          intro: |
            Erste Zeile
            Zweite Zeile
    """.trimIndent() + "\n"

    private fun parse(base: String, german: String): Catalog {
        val result = CatalogParser().parse(CatalogSource("kmp-resources.yml", base), listOf(CatalogSource("kmp-resources.de.yml", german)))
        return assertIs<CatalogParseResult.Success>(result, "parse problems: ${result.problems}").catalog
    }

    @Test
    fun `a CRLF catalog parses to the same catalog as the LF original`() {
        val lf = parse(base, germanFile)
        val crlf = parse(base.crlf(), germanFile.crlf())

        assertEquals(lf, crlf)
        // Line breaks inside values are LF, never CRLF, so the generated resources do not depend on the checkout.
        assertEquals(ResourceValue.Text("First line\nSecond line\n"), crlf.entries.getValue("intro").values[en])
        assertEquals(ResourceValue.Text("Erste Zeile\nZweite Zeile\n"), crlf.entries.getValue("intro").values[de])
        assertEquals(ResourceValue.Text("one two"), crlf.entries.getValue("folded").values[en])
    }

    @Test
    fun `a CRLF catalog is written back with LF line endings, like the LF original`() {
        val writer = CatalogWriter(CatalogFileNames())
        val fromLf = writer.write(parse(base, germanFile), CatalogLayout.SPLIT)
        val fromCrlf = writer.write(parse(base.crlf(), germanFile.crlf()), CatalogLayout.SPLIT)

        assertEquals(fromLf, fromCrlf)
        fromCrlf.values.forEach { assertFalse('\r' in it, "written catalog contains CR:\n$it") }
    }

    @Test
    fun `a generated strings xml checked out with CRLF is unchanged, not edited by hand`() {
        val catalog = parse(base, germanFile)
        for (platform in ResourcePlatform.entries) {
            val plan = ResourceGenerator.plan(catalog, app, platform)
            val files = plan.files.map { planned ->
                ModuleXmlFile("${planned.relativeDir}/strings.xml", planned.render(platform, "kmp-resources.yml").crlf())
            }
            files.forEach { assertTrue("\r\n" in it.text, "test setup: CRLF file") }

            val actions = ModuleSync.decide(plan, files, "kmp-resources.yml")

            assertEquals(files.map { SyncAction.Unchanged(it.path) }, actions, "$platform")
        }
    }

    @Test
    fun `a hand-written strings xml hashes the same with CRLF and LF`() {
        val lf = """
            <?xml version="1.0" encoding="utf-8"?>
            <resources xmlns:tools="http://schemas.android.com/tools">
                <!-- Shown on the start screen -->
                <string name="intro" tools:ignore="MissingTranslation">First line
            second line</string>
                <plurals name="days">
                    <item quantity="one">%d day</item>
                    <item quantity="other">%d days</item>
                </plurals>
                <string-array name="weekdays">
                    <item>Mon</item>
                    <item>Tue</item>
                </string-array>
            </resources>
        """.trimIndent() + "\n"

        val fromLf = ResourceXml.read(lf, ResourcePlatform.ANDROID)
        val fromCrlf = ResourceXml.read(lf.crlf(), ResourcePlatform.ANDROID)

        assertEquals(fromLf.elements, fromCrlf.elements)
        assertEquals(fromLf.semanticHash, fromCrlf.semanticHash)
        // Control: a real change of the text changes the hash, so the equality above is not trivially true.
        assertNotEquals(fromLf.semanticHash, ResourceXml.read(lf.replace("second line", "Second line"), ResourcePlatform.ANDROID).semanticHash)
    }

    @Test
    fun `an XLIFF file with CRLF imports the same translations as with LF`() {
        val catalog = parse(base, "strings: {}\n")
        // A translation tool returns the file; a multi-line target keeps its line break as a raw newline.
        val translated = XliffExporter.export(catalog, de)
            .replace("<source>Save</source>", "<source>Save</source><target state=\"translated\">Speichern</target>")
            .replace(Regex("(<source>First line\nSecond line\n</source>)"), "$1<target state=\"translated\">Erste Zeile\nZweite Zeile\n</target>")
        assertTrue("Zweite Zeile" in translated, "test setup: multi-line target inserted")

        val fromLf = XliffImporter.import(catalog, XliffReader.read(translated))
        val fromCrlf = XliffImporter.import(catalog, XliffReader.read(translated.crlf()))

        assertEquals(fromLf.catalog, fromCrlf.catalog)
        assertEquals(ResourceValue.Text("Erste Zeile\nZweite Zeile\n"), fromCrlf.catalog.entries.getValue("intro").values[de])
        assertEquals(ResourceValue.Text("Speichern"), fromCrlf.catalog.entries.getValue("save").values[de])
    }

    @Test
    fun `a CRLF ignore file matches the same paths as the LF original`() {
        val text = "# generated elsewhere\nsrc/main/res/values/legacy.xml\nthird-party/\n!third-party/keep.xml\n"
        val paths = listOf("src/main/res/values/legacy.xml", "third-party/a.xml", "third-party/keep.xml", "src/main/res/values/strings.xml")

        val lf = IgnoreRules.parse(text)
        val crlf = IgnoreRules.parse(text.crlf())

        assertEquals(listOf(true, true, false, false), paths.map { lf.isIgnored(it) }, "test setup: LF rules")
        assertEquals(paths.map { lf.isIgnored(it) }, paths.map { crlf.isIgnored(it) })
    }
}
