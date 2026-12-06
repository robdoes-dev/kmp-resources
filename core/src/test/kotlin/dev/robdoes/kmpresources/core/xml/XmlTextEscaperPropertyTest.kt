package dev.robdoes.kmpresources.core.xml

import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail
import org.xml.sax.InputSource

/**
 * Property-based round trips for the escapers, with a seeded [Random] so failures are reproducible.
 *
 * Promises pinned here:
 * - E1 (KDoc of [XmlTextEscaper]): [XmlTextEscaper.escape] produces element content (XML entities included);
 *   [XmlTextEscaper.unescape] reverses the platform escaping of the entity-decoded content. So for every text,
 *   `unescape(entityDecode(escape(text))) == text`.
 * - D2 (docs/gradle/import.md "How entries are formed"): the catalog contains plain text and the import
 *   verification compares decoded values, so render followed by read must give back the same value.
 */
class XmlTextEscaperPropertyTest {

    /** Characters with a special meaning for XML, AAPT2 or the Compose resource reader. */
    private val specials = listOf(
        "'", "\"", "\\", "@", "?", "%", "<", ">", "&", "\n", "\t", " ", "  ",
        "\\n", "\\t", "\\u0041", "%1\$s", "%%", "&amp;", "]]>", "<!--", "@string/x", "?attr/y",
        "😀", "👩‍💻", " ", " ", "​", "日本語", "Ümlaut",
    )

    /** A random code point that is allowed in XML 1.0 text: no C0 controls except tab and newline, no surrogates, no U+FFFE/U+FFFF. */
    private fun Random.xmlCodePoint(): Int {
        while (true) {
            val cp = when (nextInt(4)) {
                0 -> nextInt(0x20, 0x7F)
                1 -> nextInt(0xA0, 0x800)
                2 -> nextInt(0x800, 0x10000)
                else -> nextInt(0x10000, 0x110000)
            }
            if (cp in 0xD800..0xDFFF || cp == 0xFFFE || cp == 0xFFFF) continue
            return cp
        }
    }

    private fun Random.text(maxParts: Int = 12): String = buildString {
        repeat(nextInt(0, maxParts + 1)) {
            if (nextBoolean()) append(specials[nextInt(specials.size)]) else appendCodePoint(xmlCodePoint())
        }
    }

    /** Entity-decodes [content] the way a resource reader does: parse it as the text of one element. */
    private fun entityDecode(content: String): String {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader("<string>$content</string>")))
        return document.documentElement.textContent
    }

    private fun describe(text: String): String =
        text.codePoints().toArray().joinToString(" ") { cp ->
            if (cp in 0x21..0x7E) cp.toChar().toString() else "U+%04X".format(cp)
        }

    private fun checkEscaperRoundTrip(escaper: XmlTextEscaper, seed: Int, iterations: Int, generate: Random.() -> String) {
        val random = Random(seed)
        val failures = mutableListOf<String>()
        repeat(iterations) { i ->
            val text = random.generate()
            val escaped = escaper.escape(text)
            val back = try {
                escaper.unescape(entityDecode(escaped))
            } catch (e: Exception) {
                failures += "#$i not well-formed: ${e.message}\n    input:   ${describe(text)}\n    escaped: $escaped"
                return@repeat
            }
            if (back != text) {
                failures += "#$i changed\n    input:   ${describe(text)}\n    escaped: $escaped\n    back:    ${describe(back)}"
            }
        }
        if (failures.isNotEmpty()) {
            // Report the first few so different causes show up in one run.
            fail("$escaper seed=$seed: ${failures.size} of $iterations round trips failed\n  " + failures.take(5).joinToString("\n  "))
        }
    }

    // E1
    @Test
    fun `android escape then unescape returns the input for random unicode text`() =
        checkEscaperRoundTrip(XmlTextEscaper.Android, seed = 4711, iterations = 5_000) { text() }

    // E1
    @Test
    fun `compose escape then unescape returns the input for random unicode text`() =
        checkEscaperRoundTrip(XmlTextEscaper.Compose, seed = 4711, iterations = 5_000) { text() }

    // E1: carriage returns and other control characters. A literal CR in XML is normalised to LF by every
    // parser, so the escaper has to encode it; the same holds for C0 controls, which XML 1.0 forbids as text.
    @Test
    fun `android round trip keeps carriage returns and control characters`() =
        checkEscaperRoundTrip(XmlTextEscaper.Android, seed = 42, iterations = 2_000) { controlText() }

    // E1
    @Test
    fun `compose round trip keeps carriage returns and control characters`() =
        checkEscaperRoundTrip(XmlTextEscaper.Compose, seed = 42, iterations = 2_000) { controlText() }

    private fun Random.controlText(): String = buildString {
        repeat(nextInt(1, 8)) {
            when (nextInt(3)) {
                0 -> append('\r')
                1 -> append(nextInt(0x01, 0x20).toChar())
                else -> append(asciiSpecials[nextInt(asciiSpecials.size)])
            }
        }
    }

    /** ASCII-only specials, so failures of the control character tests are not caused by other characters. */
    private val asciiSpecials = listOf("'", "\"", "\\", "@", "?", "%", "<", "&", "\n", "\t", " ", "a")

    // D2: the full path the import verification uses (render a file, read it back) on both platforms.
    @Test
    fun `render then read returns the same random values on both platforms`() {
        val random = Random(2026)
        val failures = mutableListOf<String>()
        for (platform in ResourcePlatform.entries) {
            repeat(500) { i ->
                val elements = List(random.nextInt(1, 5)) { n ->
                    XmlResourceElement(ResourceType.STRING, "s$n", ResourceValue.Text(random.text()))
                }
                val read = try {
                    ResourceXml.read(ResourceXml.render(elements, platform, "kmp-resources.yml"), platform).elements
                } catch (e: ResourceXmlException) {
                    failures += "$platform #$i unreadable: ${e.message}"
                    return@repeat
                }
                elements.zip(read).filter { (a, b) -> a != b }.forEach { (a, b) ->
                    failures += "$platform #$i ${a.name}: ${describe((a.value as ResourceValue.Text).text)}\n" +
                        "    -> ${(b.value as? ResourceValue.Text)?.text?.let(::describe) ?: b.value}"
                }
                if (read.size != elements.size) failures += "$platform #$i: ${elements.size} elements rendered, ${read.size} read"
            }
        }
        if (failures.isNotEmpty()) {
            fail("render/read changed ${failures.size} value(s)\n  " + failures.take(6).joinToString("\n  "))
        }
    }
}
