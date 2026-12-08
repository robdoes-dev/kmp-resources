package dev.robdoes.kmpresources.core.xml

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Edge cases of [XmlTextEscaper] that the round-trip property test cannot see, because they only occur in
 * hand-written files: a backslash at the very end, incomplete or invalid `\u` escapes, unknown escapes, quoted
 * whitespace and the ASCII whitespace characters AAPT2 collapses (C `isspace`, see the KDoc of
 * [XmlTextEscaper.Android.unescape]). Found by mutation testing (`./gradlew :core:pitest`).
 */
class XmlTextEscaperEdgeCaseTest {

    private val compose = XmlTextEscaper.Compose
    private val android = XmlTextEscaper.Android

    @Test
    fun `a trailing backslash is kept as it is`() {
        assertEquals("ends with \\", compose.unescape("ends with \\"))
        assertEquals("ends with \\", android.unescape("ends with \\"))
    }

    @Test
    fun `compose decodes unicode escapes with upper and lower case hex digits`() {
        assertEquals("é É", compose.unescape("\\u00e9 \\u00C9"))
        assertEquals("09AF", compose.unescape("\\u0030\\u0039\\u0041\\u0046"))
        assertEquals("꾯﫺", compose.unescape("\\uafAF\\ufaFA"), "a, f, A and F are hex digits")
    }

    @Test
    fun `compose keeps incomplete, invalid and unknown escapes literally`() {
        assertEquals("\\u00e", compose.unescape("\\u00e"), "fewer than four hex digits at the end")
        assertEquals("\\u00g1", compose.unescape("\\u00g1"), "g is not a hex digit")
        assertEquals("\\uZZZZ", compose.unescape("\\uZZZZ"))
        assertEquals("\\u00!1", compose.unescape("\\u00!1"), "only 0-9, a-f and A-F are hex digits")
        assertEquals("\\x0041", compose.unescape("\\x0041"), "only \\u starts a unicode escape")
        assertEquals("It\\'s", compose.unescape("It\\'s"), "Compose does not interpret \\'")
    }

    @Test
    fun `android drops the backslash of unknown escapes and of invalid unicode escapes`() {
        assertEquals("x0041", android.unescape("\\x0041"), "only \\u starts a unicode escape")
        assertEquals("uZZZZ", android.unescape("\\uZZZZ"))
        assertEquals("u00e", android.unescape("\\u00e"), "fewer than four hex digits at the end")
        assertEquals("é", android.unescape("\\u00E9"))
    }

    /**
     * Only ASCII hex digits start a unicode escape: Compose matches `\\u[a-fA-F\d]{4}` (`handleSpecialCharacters` in
     * gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/PrepareComposeResources.kt, where `\d`
     * is ASCII-only in java.util.regex), and AAPT2 accepts `0-9`, `a-f`, `A-F` only (see Aapt2CompatibilityTest).
     * Arabic-Indic digits (U+0660..U+0669) are digits for `Char.isDigit()` but must not be decoded.
     */
    @Test
    fun `unicode escapes with non-ASCII digits are not decoded`() {
        val arabicIndic = "\u0660\u0660\u0664\u0661" // looks like 0041 in Arabic-Indic digits
        assertEquals("\\u$arabicIndic", compose.unescape("\\u$arabicIndic"), "Compose shows it literally")
        assertEquals("u$arabicIndic", android.unescape("\\u$arabicIndic"), "like any other invalid \\u escape")
    }

    @Test
    fun `unicode escapes accept exactly the ASCII hex digits at every range boundary`() {
        // Boundaries of 0-9, a-f and A-F: each must decode (AAPT2 ResourceUtils.cpp AppendUnicodeEscapeSequence).
        for ((escape, char) in listOf("0030" to '0', "0039" to '9', "00aa" to '\u00aa', "00ff" to '\u00ff', "00AA" to '\u00aa', "00FF" to '\u00ff')) {
            assertEquals(char.toString(), android.unescape("\\u$escape"), "android \\u$escape")
            assertEquals(char.toString(), compose.unescape("\\u$escape"), "compose \\u$escape")
        }
        // The characters just outside each range are not hex: '/' ':' '`' 'g' '@' 'G'.
        for (bad in listOf('/', ':', '`', 'g', '@', 'G')) {
            assertEquals("\\u004$bad", compose.unescape("\\u004$bad"), "compose keeps \\u004$bad literally")
        }
    }

    @Test
    fun `android keeps whitespace inside double quotes verbatim`() {
        assertEquals("a  b ", android.unescape("\"a  b \""))
        assertEquals(" x y", android.unescape("\" x\"   y"), "outside the quotes whitespace still collapses")
    }

    @Test
    fun `android collapses every ASCII whitespace character AAPT2 collapses`() {
        assertEquals("a b c d", android.unescape("a\r\rb\u000Bc\u000C\u000C d"))
        assertEquals("a b", android.unescape("\t\n a \t\n b \r"))
    }

    @Test
    fun `control characters and unicode line separators are written as unicode escapes`() {
        for (escaper in listOf(compose, android)) {
            assertEquals("a\\u007fb", escaper.escape("a\u007Fb"))
            assertEquals("a\\u0085b", escaper.escape("a\u0085b"))
            assertEquals("a\\u2028b\\u2029c", escaper.escape("a b c"))
            assertEquals("a\u0084b c", escaper.escape("a\u0084b c"), "other characters stay as they are")
        }
    }
}
