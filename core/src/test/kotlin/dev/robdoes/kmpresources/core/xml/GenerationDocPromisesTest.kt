package dev.robdoes.kmpresources.core.xml

import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Pins docs/gradle/generation.md: the semantic hash (lines 69-74) and the escaping table (lines 119-130).
 */
class GenerationDocPromisesTest {

    private fun hash(xml: String, platform: ResourcePlatform = ResourcePlatform.ANDROID) = ResourceXml.read(xml, platform).semanticHash

    // generation.md:71 "It ignores comments, whitespace and line breaks between elements, attribute order ..."
    @Test
    fun `comments do not change the semantic hash`() {
        val plain = """<resources><string name="a">A</string><string name="b">B</string></resources>"""
        val commented = """<resources><!-- header --><string name="a">A</string><!-- about b --><string name="b">B</string></resources>"""
        assertEquals(hash(plain), hash(commented))
    }

    // generation.md:71-72 "It ignores ... attribute order".
    @Test
    fun `attribute order does not change the semantic hash`() {
        val one = """<resources xmlns:tools="http://schemas.android.com/tools"><string name="a" translatable="false" formatted="false" tools:ignore="X">%s %s</string></resources>"""
        val two = """<resources xmlns:tools="http://schemas.android.com/tools"><string tools:ignore="X" formatted="false" translatable="false" name="a">%s %s</string></resources>"""
        assertEquals(hash(one), hash(two))
    }

    // generation.md:69 "The hash is a semantic hash over the string resources: type, name, translatable, ...".
    @Test
    fun `flipping translatable changes the semantic hash`() {
        val translatable = """<resources><string name="a">A</string></resources>"""
        val notTranslatable = """<resources><string name="a" translatable="false">A</string></resources>"""
        assertNotEquals(hash(translatable), hash(notTranslatable))
    }

    // generation.md:79 a generated file whose content no longer matches the hash counts as edited by hand.
    @Test
    fun `a translatable flip in a generated file counts as a manual edit, a comment does not`() {
        val generated = ResourceXml.render(
            listOf(XmlResourceElement(ResourceType.STRING, "a", ResourceValue.Text("A"))),
            ResourcePlatform.ANDROID,
            "kmp-resources.yml",
        )
        val withComment = generated.replace("<string name=\"a\">", "<!-- note -->\n    <string name=\"a\">")
        assertTrue(withComment != generated, "precondition: element rendered as <string name=\"a\">")
        assertFalse(ResourceXml.read(withComment, ResourcePlatform.ANDROID).isModifiedSinceGeneration)
        val flipped = generated.replace("<string name=\"a\">", "<string name=\"a\" translatable=\"false\">")
        assertTrue(ResourceXml.read(flipped, ResourcePlatform.ANDROID).isModifiedSinceGeneration)
    }

    /** Renders [text] as a single `<string>` and returns the raw XML between the tags. */
    private fun rendered(text: String, platform: ResourcePlatform): String {
        val xml = ResourceXml.render(listOf(XmlResourceElement(ResourceType.STRING, "a", ResourceValue.Text(text))), platform, "kmp-resources.yml")
        return Regex("""<string name="a">(.*)</string>""", RegexOption.DOT_MATCHES_ALL).find(xml)!!.groupValues[1]
    }

    // generation.md:123 "| \ | \\ | \\ |"
    @Test
    fun `a backslash is doubled on both platforms`() {
        assertEquals("""C:\\temp""", rendered("""C:\temp""", ResourcePlatform.ANDROID))
        assertEquals("""C:\\temp""", rendered("""C:\temp""", ResourcePlatform.COMPOSE))
    }

    // generation.md:125 "| line break / tab | \n / \t | \n / \t |"
    @Test
    fun `line break and tab are written as escapes on both platforms`() {
        assertEquals("""a\nb\tc""", rendered("a\nb\tc", ResourcePlatform.ANDROID))
        assertEquals("""a\nb\tc""", rendered("a\nb\tc", ResourcePlatform.COMPOSE))
    }

    // generation.md:126 "| @ or ? at the start | \@ / \? (not read as a reference) | unchanged |"
    @Test
    fun `at sign and question mark at the start are escaped for Android only`() {
        assertEquals("""\@home""", rendered("@home", ResourcePlatform.ANDROID))
        assertEquals("""\?why""", rendered("?why", ResourcePlatform.ANDROID))
        assertEquals("@home", rendered("@home", ResourcePlatform.COMPOSE))
        assertEquals("?why", rendered("?why", ResourcePlatform.COMPOSE))
        // Only "at the start": in the middle of a text they are no reference.
        assertEquals("a@b?c", rendered("a@b?c", ResourcePlatform.ANDROID))
    }

    // generation.md:124 "| ' and " | \' and \" | unchanged |"
    @Test
    fun `quotes are escaped for Android only`() {
        assertEquals("""Don\'t say \"no\"""", rendered("Don't say \"no\"", ResourcePlatform.ANDROID))
        assertEquals("Don't say \"no\"", rendered("Don't say \"no\"", ResourcePlatform.COMPOSE))
    }

    // generation.md:128 "| &, <, > | XML entities | XML entities |"
    @Test
    fun `ampersand and angle brackets are written as XML entities on both platforms`() {
        for (platform in ResourcePlatform.entries) {
            assertEquals("a &amp; b &lt; c &gt; d", rendered("a & b < c > d", platform), platform.name)
        }
    }

    // generation.md:127 "| leading, trailing or repeated spaces | ` ` (AAPT2 would collapse them) | unchanged |"
    // The Android cell is an empty code span in the docs; the test only pins what the row promises unambiguously:
    // Android output keeps the spaces from being collapsed (no plain leading/trailing/double ASCII space), Compose
    // writes them unchanged.
    @Test
    fun `leading, trailing and repeated spaces are protected for Android and unchanged for Compose`() {
        val android = rendered(" a  b ", ResourcePlatform.ANDROID)
        assertFalse(android.startsWith(" ") || android.endsWith(" ") || "  " in android, "Android output: '$android'")
        assertEquals(" a  b ", XmlTextEscaper.Android.unescape(android), "AAPT2 reading the escaped text sees the spaces")
        assertEquals(" a  b ", rendered(" a  b ", ResourcePlatform.COMPOSE))
    }
}
