package dev.robdoes.kmpresources.core.xml

import kotlin.test.Test
import kotlin.test.assertEquals

class XmlTextEscaperTest {

    private val samples = listOf(
        "Don't stop",
        "Say \"hi\"",
        "Line 1\nLine 2\ttabbed",
        "C:\\path\\n is not a newline",
        "@string/not_a_reference",
        "?attr",
        "  padded  ",
        "double  space",
        "a < b & c > d",
        "Ümlaut ✓ 日本語",
        "bell\u0007",
        "100% %1\$s",
        "",
    )

    @Test
    fun `compose does not escape apostrophes or quotes`() {
        assertEquals("Don't stop", XmlTextEscaper.Compose.escape("Don't stop"))
        assertEquals("Say \"hi\"", XmlTextEscaper.Compose.escape("Say \"hi\""))
        assertEquals("a\\nb\\tc \\\\ &amp; &lt;", XmlTextEscaper.Compose.escape("a\nb\tc \\ & <"))
    }

    @Test
    fun `android escapes apostrophes, quotes, references and collapsible spaces`() {
        assertEquals("Don\\'t stop", XmlTextEscaper.Android.escape("Don't stop"))
        assertEquals("Say \\\"hi\\\"", XmlTextEscaper.Android.escape("Say \"hi\""))
        assertEquals("\\@string/x", XmlTextEscaper.Android.escape("@string/x"))
        assertEquals("\\u0020x\\u0020", XmlTextEscaper.Android.escape(" x "))
        assertEquals("a\\u0020\\u0020b", XmlTextEscaper.Android.escape("a  b"))
        assertEquals("a b", XmlTextEscaper.Android.escape("a b"))
    }

    @Test
    fun `escape and unescape round-trip on both platforms`() {
        for (escaper in listOf(XmlTextEscaper.Compose, XmlTextEscaper.Android)) {
            for (sample in samples) {
                val xmlDecoded = escaper.escape(sample).replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
                assertEquals(sample, escaper.unescape(xmlDecoded), "$escaper: '$sample'")
            }
        }
    }

    @Test
    fun `android unescape follows aapt2 whitespace and quote rules`() {
        assertEquals("a b", XmlTextEscaper.Android.unescape("  a \n   b  "))
        assertEquals("  keep  ", XmlTextEscaper.Android.unescape("\"  keep  \""))
        assertEquals("it's", XmlTextEscaper.Android.unescape("\"it's\""))
    }
}
