package dev.robdoes.kmpresources.core.ignore

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The syntax table of docs/ignore-files.md ("Syntax") row by row, and the `duplicate-with-ignored-file` check
 * ("What ignoring does"). Complements [IgnoreRulesTest] and [IgnoredResourcesTest]; found by mutation testing
 * (`./gradlew :core:pitest`).
 */
class IgnoreSyntaxDocTest {

    @Test
    fun `comments, indented comments and blank lines are no rules`() {
        assertTrue(IgnoreRules.NONE.isEmpty)
        assertTrue(IgnoreRules.parse("# comment\n   # indented comment\n\n   \n").isEmpty)
        assertFalse(IgnoreRules.parse("x.xml").isEmpty)
    }

    @Test
    fun `escaped hash is a literal hash`() {
        val rules = IgnoreRules.parse("\\#legacy.xml")

        assertTrue(rules.isIgnored("app/src/main/res/values/#legacy.xml"))
        assertFalse(rules.isIgnored("app/src/main/res/values/legacy.xml"))
    }

    @Test
    fun `a lone exclamation mark is skipped`() {
        assertTrue(IgnoreRules.parse("!\n!   ").isEmpty)
    }

    @Test
    fun `patterns are kept trimmed in file order for display`() {
        val rules = IgnoreRules.parse("  timezones.xml  \n!  /app/x.xml")

        assertEquals(listOf("timezones.xml" to false, "!  /app/x.xml" to true), rules.patterns.map { it.pattern to it.negated })
    }

    @Test
    fun `a pattern containing a slash is anchored at the project root`() {
        val rules = IgnoreRules.parse("values/x.xml")

        assertTrue(rules.isIgnored("values/x.xml"))
        assertFalse(rules.isIgnored("app/src/main/res/values/x.xml"))
    }

    @Test
    fun `double star as a directory part, at the end and inside a name`() {
        val middle = IgnoreRules.parse("feature/**/countries.xml")
        assertTrue(middle.isIgnored("feature/countries.xml"))
        assertTrue(middle.isIgnored("feature/a/b/countries.xml"))
        assertFalse(middle.isIgnored("app/feature/countries.xml"))

        val end = IgnoreRules.parse("/feature/legal/**")
        assertTrue(end.isIgnored("feature/legal/src/main/res/values/strings.xml"))
        assertTrue(end.isIgnored("feature/legal"), "a trailing /** also matches the directory itself")
        assertFalse(end.isIgnored("feature/legally/strings.xml"))

        val notAtEnd = IgnoreRules.parse("a/**b")
        assertTrue(notAtEnd.isIgnored("a/x/yb"))
        assertFalse(notAtEnd.isIgnored("ab"), "/** followed by more text is not the trailing form")

        val inName = IgnoreRules.parse("feature/a**z.xml")
        assertTrue(inName.isIgnored("feature/a/b/z.xml"))
        assertFalse(inName.isIgnored("feature/b/z.xml"))
    }

    @Test
    fun `a trailing slash matches a directory and everything below it, not a file of that name`() {
        val rules = IgnoreRules.parse("vendor/")

        assertTrue(rules.isIgnored("vendor/values/strings.xml"))
        assertTrue(rules.isIgnored("app/vendor/values/strings.xml"), "without another '/' the pattern matches at any depth")
        assertFalse(rules.isIgnored("app/vendor"))
        assertFalse(IgnoreRules.parse("vendor").isIgnored("app/vendors/strings.xml"))
        assertTrue(IgnoreRules.parse("vendor").isIgnored("app/vendor"))
    }

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val settings = ModulePath.parse(":feature:settings")

    private fun ignored(folder: String, xml: String) = IgnoredResources.read(
        settings, ResourcePlatform.ANDROID, folder, "feature/settings/src/main/res/$folder/legacy.xml", "**/legacy.xml", "<resources>$xml</resources>",
    )

    private fun catalog(vararg entries: CatalogEntry) = Catalog(en, listOf(en, de), entries.associateBy { it.id })

    private fun entry(name: String, type: ResourceType = ResourceType.STRING, values: Map<LocaleTag, ResourceValue> = mapOf(en to ResourceValue.Text("x"))) =
        CatalogEntry(name, type, listOf(settings), values, name = name)

    @Test
    fun `a duplicate names the file and the rule, once per entry`() {
        val resources = ignored("values", """<string name="title">T</string>""") + ignored("values", """<string name="title">T</string>""")

        val problems = IgnoredResources.conflicts(catalog(entry("title")), resources, "kmp-resources.yml")

        assertEquals(
            listOf(
                CatalogProblem(
                    "kmp-resources.yml", null,
                    "'title' is also defined in feature/settings/src/main/res/values/legacy.xml (excluded by '**/legacy.xml' in " +
                        ".kmpresourcesignore); the module would contain the resource twice. Rename one of them or remove the entry from the catalog.",
                    CatalogProblem.Severity.ERROR, "title", IgnoredResources.CODE_DUPLICATE, listOf(settings),
                ),
            ),
            problems,
        )
    }

    @Test
    fun `names that differ only by dot and underscore collide, other types and locales do not`() {
        assertEquals(1, IgnoredResources.conflicts(catalog(entry("a.b")), ignored("values", """<string name="a_b">x</string>"""), "f").size)
        val plural = entry("a", ResourceType.PLURAL, mapOf(en to ResourceValue.Plural(mapOf())))
        assertEquals(emptyList(), IgnoredResources.conflicts(catalog(plural), ignored("values", """<string name="a">x</string>"""), "f"))
        assertEquals(emptyList(), IgnoredResources.conflicts(catalog(entry("a")), ignored("values-de", """<string name="a">x</string>"""), "f"))
        assertEquals(1, IgnoredResources.conflicts(catalog(entry("a", values = mapOf(de to ResourceValue.Text("x")))), ignored("values-de", """<string name="a">x</string>"""), "f").size)
    }

    @Test
    fun `an unreadable ignored file yields no resources`() {
        assertEquals(emptyList(), ignored("values", "<string name=\"a\">"))
        assertEquals("values-de", ignored("values-de", """<string name="a">x</string>""").single().folder)
    }
}
