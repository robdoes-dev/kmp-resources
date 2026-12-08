package dev.robdoes.kmpresources.core.xml

/**
 * Converts between plain texts (as stored in the catalog) and the text content of resource XML elements.
 *
 * XML entity escaping (`&`, `<`, `>`) is applied on top of the platform-specific rules by [escape];
 * [unescape] expects already entity-decoded text (e.g. DOM `textContent`).
 */
public sealed interface XmlTextEscaper {

    /** Escapes [text] for use as element content in a resource file of this platform. */
    public fun escape(text: String): String

    /** Reverses the platform escaping of entity-decoded element content [raw]. */
    public fun unescape(raw: String): String

    /**
     * Compose Multiplatform rules, mirroring `handleSpecialCharacters` of the Compose Gradle plugin:
     * only `\n`, `\t`, `\uXXXX` and `\\` are interpreted. Apostrophes and quotes must NOT be escaped,
     * otherwise the backslash would show up in the UI.
     */
    public data object Compose : XmlTextEscaper {
        override fun escape(text: String): String = buildString(text.length + 8) {
            for (c in text) {
                when {
                    c == '\\' -> append("\\\\")
                    c == '\n' -> append("\\n")
                    c == '\t' -> append("\\t")
                    c.isControlOrSeparator() -> appendUnicodeEscape(c)
                    else -> appendXmlChar(c)
                }
            }
        }

        override fun unescape(raw: String): String = buildString(raw.length) {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    val next = raw[i + 1]
                    when {
                        next == '\\' -> { append('\\'); i += 2; continue }
                        next == 'n' -> { append('\n'); i += 2; continue }
                        next == 't' -> { append('\t'); i += 2; continue }
                        next == 'u' && raw.isHex(i + 2, 4) -> {
                            append(raw.substring(i + 2, i + 6).toInt(16).toChar()); i += 6; continue
                        }
                    }
                }
                append(c)
                i++
            }
        }
    }

    /**
     * Android / AAPT2 rules: backslash, quotes and apostrophes are escaped, `@` and `?` at the start are escaped
     * so the value is not read as a reference, and spaces that AAPT2 would trim or collapse (leading, trailing,
     * repeated) are written as ` `.
     */
    public data object Android : XmlTextEscaper {
        override fun escape(text: String): String = buildString(text.length + 8) {
            text.forEachIndexed { index, c ->
                when {
                    c == '\\' -> append("\\\\")
                    c == '\'' -> append("\\'")
                    c == '"' -> append("\\\"")
                    c == '\n' -> append("\\n")
                    c == '\t' -> append("\\t")
                    index == 0 && (c == '@' || c == '?') -> append('\\').append(c)
                    c == ' ' && text.isCollapsibleSpace(index) -> append("\\u0020")
                    c.isControlOrSeparator() -> appendUnicodeEscape(c)
                    else -> appendXmlChar(c)
                }
            }
        }

        override fun unescape(raw: String): String {
            // AAPT2 semantics: unquoted whitespace runs collapse to one space and are trimmed; "…" keeps it verbatim.
            // Only ASCII whitespace collapses (AAPT2 uses C isspace on UTF-8 bytes); U+00A0 and other Unicode
            // spaces are kept as they are.
            val out = StringBuilder(raw.length)
            var quoted = false
            var pendingSpace = false
            var i = 0
            fun flushSpace() {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                pendingSpace = false
            }
            while (i < raw.length) {
                val c = raw[i]
                when {
                    c == '\\' && i + 1 < raw.length -> {
                        flushSpace()
                        val next = raw[i + 1]
                        when {
                            next == 'n' -> out.append('\n')
                            next == 't' -> out.append('\t')
                            next == 'u' && raw.isHex(i + 2, 4) -> {
                                out.append(raw.substring(i + 2, i + 6).toInt(16).toChar()); i += 6; continue
                            }
                            else -> out.append(next) // \\ \' \" \@ \? and unknown escapes
                        }
                        i += 2
                        continue
                    }
                    c == '"' -> quoted = !quoted
                    !quoted && c.isAaptWhitespace() -> pendingSpace = true
                    else -> { flushSpace(); out.append(c) }
                }
                i++
            }
            return out.toString()
        }

        private fun String.isCollapsibleSpace(index: Int): Boolean =
            index == 0 || index == lastIndex || this[index - 1] == ' ' || this[index + 1] == ' ' ||
                this[index - 1] == '\n' || this[index + 1] == '\n'
    }
}

/** The whitespace AAPT2 collapses and trims: the ASCII characters C `isspace` accepts, nothing beyond U+007F. */
private fun Char.isAaptWhitespace(): Boolean =
    this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000B' || this == '\u000C'

private fun Char.isControlOrSeparator(): Boolean =
    code < 0x20 || code == 0x7F || this == '\u0085' || this == ' ' || this == ' '

private fun StringBuilder.appendUnicodeEscape(c: Char) {
    append("\\u").append(c.code.toString(16).padStart(4, '0'))
}

private fun StringBuilder.appendXmlChar(c: Char) {
    when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        else -> append(c)
    }
}

/**
 * Whether [length] characters from [start] are ASCII hex digits. Both AAPT2 (`AppendUnicodeEscapeSequence` in
 * frameworks/base/tools/aapt2/ResourceUtils.cpp) and Compose (`\\u[a-fA-F\d]{4}` in `handleSpecialCharacters`) accept
 * only `0-9`, `a-f` and `A-F`; `Char.isDigit()` would also accept other Unicode digits such as U+0660.
 */
private fun String.isHex(start: Int, length: Int): Boolean =
    start + length <= this.length && (start until start + length).all { this[it] in '0'..'9' || this[it] in 'a'..'f' || this[it] in 'A'..'F' }
