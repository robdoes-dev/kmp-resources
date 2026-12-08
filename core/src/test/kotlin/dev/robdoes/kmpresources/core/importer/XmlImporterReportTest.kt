package dev.robdoes.kmpresources.core.importer

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The safety net of the import ([ImportReport.blocking], verification by regeneration) and the other findings of
 * the report, for inputs the main tests do not cover. Found by mutation testing (`./gradlew :core:pitest`).
 */
class XmlImporterReportTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")

    private fun android(folder: String, xml: String, fileName: String = "strings.xml", sourceSet: String = "main", module: ModulePath = app) =
        ImportSource(module, ResourcePlatform.ANDROID, sourceSet, folder, fileName, "<resources>$xml</resources>")

    private fun compose(folder: String, xml: String) =
        ImportSource(app, ResourcePlatform.COMPOSE, "commonMain", folder, "strings.xml", "<resources>$xml</resources>")

    private fun import(vararg sources: ImportSource) = XmlImporter.import(sources.toList(), en)

    @Test
    fun `files without string resources add no locale`() {
        val result = import(
            android("values", """<string name="a">A</string>"""),
            android("values-fr", """<color name="red">#f00</color>""", fileName = "colors.xml"),
        )

        assertEquals(listOf(en), result.catalog.locales)
        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString())
    }

    @Test
    fun `a file that mixes strings with other resources is reported`() {
        val result = import(android("values", """<string name="a">A</string><color name="red">#f00</color>"""))

        assertEquals(listOf(":app/src/main/res/values/strings.xml: contains 1 non-string resource(s); they stay in a separate file"), result.report.skipped)
    }

    @Test
    fun `two string files in one directory are verified together`() {
        val result = import(
            android("values", """<string name="a">A</string>""", fileName = "more.xml"),
            android("values", """<string name="b">B</string>"""),
        )

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString())
        assertEquals(setOf("a", "b"), result.catalog.entries.keys.map { it.substringAfter('/') }.toSet())
    }

    @Test
    fun `the same name as string and plural in one module blocks`() {
        val result = import(
            android("values", """<string name="a">A</string>"""),
            android("values", """<plurals name="a"><item quantity="other">n</item></plurals>""", fileName = "plurals.xml"),
        )

        assertEquals(":app/src/main/res/values/strings.xml: 'a' is a string here but a plural elsewhere in :app", result.report.blocking.first())
    }

    @Test
    fun `the same name twice for one locale blocks when the values or attributes differ`() {
        val values = import(
            android("values", """<string name="a">A</string>""", fileName = "a.xml"),
            android("values", """<string name="a">B</string>""", fileName = "b.xml"),
        )
        assertEquals(":app/src/main/res/values/b.xml: 'a' is defined twice for 'en' in :app with different values", values.report.blocking.first())

        val attributes = import(
            android("values", """<string name="a">A</string>""", fileName = "a.xml"),
            android("values", """<string name="a" formatted="false">A</string>""", fileName = "b.xml"),
        )
        assertEquals(
            ":app/src/main/res/values/b.xml: 'a' is defined twice for 'en' in :app with different attributes (no attributes and formatted=\"false\")",
            attributes.report.blocking.first(),
        )
    }

    @Test
    fun `identical duplicates are not reported as different values or attributes`() {
        val result = import(
            android("values", """<string name="a" formatted="false">%s %s</string>""", fileName = "a.xml"),
            android("values", """<string name="a" formatted="false">%s %s</string>""", fileName = "b.xml"),
        )

        // docs/gradle/import.md "Blocking findings": the same name with the same text twice in one directory blocks
        // and names both files; regenerating writes the resource once, so the verification blocks too.
        assertEquals(
            listOf(
                ":app/src/main/res/values/b.xml: 'a' is defined twice for 'en' in :app (also in values/a.xml); remove one of the definitions",
                ":app/src/main/res/values would change after regeneration",
            ),
            result.report.blocking,
            "no 'different values' or 'different attributes' finding for identical duplicates",
        )
    }

    @Test
    fun `attributes that differ per locale block and the report names both sets`() {
        val result = import(
            android("values", """<string name="a" formatted="false" tools:ignore="X">%s %s</string>"""),
            android("values-de", """<string name="a">%s %s</string>"""),
        )

        assertTrue(
            ":app: 'a' has different attributes per locale (values-de: no attributes; values: formatted=\"false\" tools:ignore=\"X\")" in
                result.report.blocking.joinToString("\n"),
            result.report.blocking.joinToString("\n"),
        )
        assertTrue(":app/src/main/res/values-de would change after regeneration; changed: a" in result.report.blocking, result.report.blocking.joinToString("\n"))
    }

    @Test
    fun `a string without a default value is reported as missing after regeneration`() {
        val result = import(
            android("values", """<string name="a">A</string>"""),
            android("values-de", """<string name="a">A-de</string><string name="only_de">X</string><string name="only_de_too">X</string>"""),
        )

        assertEquals(
            listOf(":app/src/main/res/values-de would change after regeneration; missing: only_de, only_de_too"),
            result.report.blocking,
        )
        assertEquals(emptyList(), result.report.duplicates, "entries without a default value are no merge candidates")
    }

    @Test
    fun `an entry without a default value keeps the attributes of its first locale`() {
        val result = import(android("values-de", """<string name="a" formatted="false">%s %s</string>"""))

        assertFalse(result.catalog.entries.values.single().formatted)
    }

    @Test
    fun `legacy escapes are reported for Compose texts, plurals and arrays only`() {
        val result = import(
            compose("values", """<string name="t">It\'s</string><string name="q">Say \"hi\"</string><string name="ok">fine</string>""" +
                """<plurals name="p"><item quantity="other">It\'s</item></plurals>""" +
                """<string-array name="a"><item>Say \"hi\"</item></string-array>"""),
        )
        assertEquals(listOf("a", "p", "q", "t"), result.report.legacyEscapes.map { it.substringAfter("'").substringBefore("'") }.sorted())

        val androidResult = import(android("values", """<string name="t">It\\\'s</string>"""))
        assertEquals(emptyList(), androidResult.report.legacyEscapes, "Android decodes the escape; a literal \\' there is intended")
    }

    @Test
    fun `a predefined prefix bound to another URI blocks`() {
        val source = ImportSource(
            app, ResourcePlatform.ANDROID, "main", "values", "strings.xml",
            """<resources xmlns:tools="urn:other"><string name="a" tools:ignore="X">A</string></resources>""",
        )
        val result = XmlImporter.import(listOf(source), en)

        assertTrue(
            result.report.blocking.any { it.startsWith("The namespace prefix 'tools' is bound to urn:other instead of ") },
            result.report.blocking.joinToString("\n"),
        )
    }

    /**
     * docs/gradle/import.md lists "*:module has string resources in both composeResources and res directories*" as
     * blocking. The core import must block it itself, so every caller (Gradle task and IDE) is safe: the catalog
     * generates one platform per module, so regenerating would move or duplicate the other platform's strings.
     */
    @Test
    fun `a module with strings in both res and composeResources is not imported and blocks`() {
        val lib = ModulePath.parse(":lib")
        val result = import(
            android("values", """<string name="a">A</string>"""),
            compose("values", """<string name="b">B</string>"""),
            android("values", """<string name="c">C</string>""", module = lib),
        )

        assertEquals(
            listOf(":app has string resources in both composeResources and res directories; this is not supported yet, the module was not imported"),
            result.report.blocking,
        )
        assertEquals(setOf(":lib/c"), result.catalog.entries.keys, "only the other module is imported")
    }

    @Test
    fun `an unreadable file blocks with its parse error and counts as a string file for the mix check`() {
        val broken = ImportSource(app, ResourcePlatform.ANDROID, "main", "values", "strings.xml", "<resources><string name=\"a\">")

        val alone = XmlImporter.import(listOf(broken), en)
        assertTrue(alone.report.blocking.single().startsWith(":app/src/main/res/values/strings.xml: Malformed XML: "), alone.report.blocking.toString())

        val mixed = import(compose("values", """<string name="b">B</string>"""), broken)
        assertEquals(
            listOf(":app has string resources in both composeResources and res directories; this is not supported yet, the module was not imported"),
            mixed.report.blocking,
        )
    }

    @Test
    fun `a module with strings in res and only other resources in composeResources is no mix`() {
        val result = import(
            android("values", """<string name="a">A</string>"""),
            compose("values", """<color name="red">#f00</color>"""),
        )

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString())
        assertEquals(1, result.catalog.entries.size)
    }

    @Test
    fun `the result does not depend on the order of the sources`() {
        val sources = listOf(
            android("values", """<string name="a">A</string>"""),
            android("values-de", """<string name="a">B</string>"""),
            android("values-night", """<string name="a">N</string>"""),
            android("values-v21", """<string name="a">V</string>"""),
            android("values", """<string name="a">A</string><color name="c">#000</color>""", module = ModulePath.parse(":lib")),
            android("values", """<string name="a">A</string><dimen name="d">1dp</dimen>""", module = ModulePath.parse(":lib2")),
        )

        val forward = XmlImporter.import(sources, en)
        assertEquals(forward, XmlImporter.import(sources.reversed(), en))
        assertEquals(listOf(":app/src/main/res/values-night/strings.xml", ":app/src/main/res/values-v21/strings.xml", ":lib/src/main/res/values/strings.xml", ":lib2/src/main/res/values/strings.xml"), forward.report.skipped.map { it.substringBefore(": ") })
        assertEquals(listOf(en, de), forward.catalog.locales)
    }

    @Test
    fun `a module keeps its resources in the source set with the most files, ties alphabetically`() {
        val main = android("values", "", sourceSet = "main")
        val androidMain = android("values", "", sourceSet = "androidMain")

        assertEquals(mapOf(app to "main"), XmlImporter.moduleSourceSets(listOf(main, main.copy(folder = "values-de"), androidMain)))
        assertEquals(mapOf(app to "androidMain"), XmlImporter.moduleSourceSets(listOf(main, androidMain)))
        assertEquals(mapOf(app to "main"), XmlImporter.moduleSourceSets(listOf(androidMain, main, main.copy(folder = "values-de"))))
    }

    @Test
    fun `quantity on plural items alone does not block`() {
        val result = import(android("values", """<plurals name="p"><item quantity="one">One</item><item quantity="other">Many</item></plurals>"""))

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString())
    }

    @Test
    fun `an attribute next to quantity on a plural item blocks on both platforms`() {
        val plural = """<plurals name="p"><item quantity="one" tools:ignore="X">One</item><item quantity="other">Many</item></plurals>"""
        val androidResult = import(android("values", plural))
        val composeResult = import(compose("values", plural))

        assertTrue(
            ":app/src/main/res/values/strings.xml: 'p' has the attribute 'tools:ignore' on an <item>, which the catalog cannot represent yet" in
                androidResult.report.blocking,
            androidResult.report.blocking.joinToString("\n"),
        )
        assertTrue(
            ":app/src/commonMain/composeResources/values/strings.xml: 'p' has the attribute 'tools:ignore' on an <item>, which the catalog cannot represent yet" in
                composeResult.report.blocking,
            composeResult.report.blocking.joinToString("\n"),
        )
    }

    @Test
    fun `every attribute on a string-array item blocks, quantity too, and all names are listed once`() {
        val result = import(
            android("values", """<string-array name="a"><item quantity="one" b="1">A</item><item b="2" xmlns:x="urn:x">B</item></string-array>"""),
        )

        assertTrue(
            ":app/src/main/res/values/strings.xml: 'a' has the attributes 'b', 'quantity', 'xmlns:x' on an <item>, which the catalog cannot represent yet" in
                result.report.blocking,
            result.report.blocking.joinToString("\n"),
        )
    }

    @Test
    fun `quantities that are not exactly a plural category block in document order, empty counts as missing`() {
        val result = import(
            compose(
                "values",
                """<plurals name="p"><item quantity="One">A</item><item quantity=" few ">B</item><item quantity="">C</item><item quantity="other">D</item></plurals>""",
            ),
        )

        assertEquals(
            listOf(":app/src/commonMain/composeResources/values/strings.xml: 'p' has an <item> with an invalid quantity ('One', ' few ', missing); use one of zero, one, two, few, many, other"),
            result.report.blocking,
        )
    }

    @Test
    fun `every duplicated quantity is listed once, on both platforms`() {
        val plural = """<plurals name="p"><item quantity="few">A</item><item quantity="one">B</item><item quantity="few">C</item>""" +
            """<item quantity="one">D</item><item quantity="one">E</item><item quantity="other">F</item></plurals>"""

        assertEquals(
            listOf(":app/src/main/res/values/strings.xml: 'p' has more than one <item> with the quantities 'few', 'one'; keep one"),
            import(android("values", plural)).report.blocking,
        )
        assertEquals(
            listOf(":app/src/commonMain/composeResources/values/strings.xml: 'p' has more than one <item> with the quantities 'few', 'one'; keep one"),
            import(compose("values", plural)).report.blocking,
        )
    }

    @Test
    fun `skip and eat-comment inside plurals and arrays are ignored like AAPT2 does`() {
        val result = import(
            android(
                "values",
                """<plurals name="p"><skip/><item quantity="other">A</item><eat-comment/></plurals>""" +
                    """<string-array name="a"><eat-comment/><item>A</item><skip/></string-array>""",
            ),
        )

        assertTrue(result.report.isSafeToApply, result.report.blocking.joinToString())
    }

    @Test
    fun `other child elements of plurals and arrays block, prefixed ones too, each named once in document order`() {
        val result = import(
            compose(
                "values",
                """<plurals name="p"><item quantity="other">A</item><x:item/><b>B</b><x:item/></plurals>""" +
                    """<string-array name="a"><item>A</item><string>B</string></string-array>""",
            ),
        )

        val file = ":app/src/commonMain/composeResources/values/strings.xml"
        assertEquals(
            listOf(
                "$file: 'p' contains <x:item>, <b> next to its items; only <item> (and <skip>, <eat-comment>) can be imported",
                "$file: 'a' contains <string> next to its items; only <item> (and <skip>, <eat-comment>) can be imported",
            ),
            result.report.blocking,
        )
    }

    @Test
    fun `an item attribute in a translation blocks with the path of that file`() {
        val result = import(
            android("values", """<string-array name="a"><item>A</item></string-array>"""),
            android("values-de", """<string-array name="a"><item tools:ignore="Typos">A-de</item></string-array>"""),
        )

        assertEquals(
            listOf(":app/src/main/res/values-de/strings.xml: 'a' has the attribute 'tools:ignore' on an <item>, which the catalog cannot represent yet"),
            result.report.blocking,
        )
    }
}
