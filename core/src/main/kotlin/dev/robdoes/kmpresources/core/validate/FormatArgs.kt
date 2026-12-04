package dev.robdoes.kmpresources.core.validate

/**
 * Analyzes `java.util.Formatter` style placeholders (`%s`, `%1$d`, `%.2f`) as used by Android `getString(…)`
 * and Compose Multiplatform `stringResource(…, args)`.
 *
 * `%%` (literal percent) and `%n` (line separator) are not arguments.
 */
public object FormatArgs {

    /** One placeholder: [index] is 1-based (explicit or implicit position), [conversion] the conversion character. */
    public data class Placeholder(val index: Int, val conversion: Char)

    /**
     * Valid `java.util.Formatter` conversions only. The space flag is deliberately not supported: it is practically
     * never used in resources, but `100 % sicher` or `50 % der Zeit` (German / French typography) would otherwise be
     * read as placeholders.
     */
    private val PATTERN = Regex("""%(?:(\d+)\$)?[-#+0,(<]*\d*(?:\.\d+)?([bBhHsScCdoxXeEfgGaAtTn%])""")

    /** Returns all argument placeholders of [text] in order of appearance. */
    public fun placeholders(text: String): List<Placeholder> {
        var implicit = 0
        return PATTERN.findAll(text).mapNotNull { match ->
            val conversion = match.groupValues[2].single()
            if (conversion == '%' || conversion == 'n') return@mapNotNull null
            val explicit = match.groupValues[1].toIntOrNull()
            Placeholder(explicit ?: ++implicit, conversion.lowercaseChar())
        }.toList()
    }

    /** Number of arguments a caller must pass: the highest position used. */
    public fun requiredArgumentCount(text: String): Int = placeholders(text).maxOfOrNull { it.index } ?: 0

    /**
     * The argument signature of [text]: position → conversion kind. Used to compare translations; `s` accepts any
     * argument, so a mismatch is only reported between concrete kinds (e.g. `d` vs `f`) or for missing positions.
     */
    public fun signature(text: String): Map<Int, Char> =
        placeholders(text).groupBy { it.index }.mapValues { (_, list) -> list.first().conversion }

    /** Coarse kind used for comparisons: integers, floats, chars, strings/other. */
    internal fun kind(conversion: Char): Char = when (conversion) {
        'd', 'o', 'x' -> 'd'
        'e', 'f', 'g', 'a' -> 'f'
        'c' -> 'c'
        else -> 's'
    }
}
