package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.xml.ResourcePlatform

/**
 * Analyzes format placeholders as the target platform replaces them at runtime.
 *
 * - [ResourcePlatform.ANDROID] (`getString(…)`, `stringResource(R.string.x, …)`) follows `java.util.Formatter`:
 *   `%s`, `%1$d`, `%.2f`, `%1$.2f`, … each take an argument.
 * - [ResourcePlatform.COMPOSE] (`stringResource(Res.string.x, …)`, `getString(Res.string.x, …)`) replaces only
 *   `%<n>$s` and `%<n>$d`; every other specifier stays literally in the UI and takes no argument.
 *
 * `%%` (literal percent) and `%n` (line separator) are never arguments.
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

    /**
     * The only placeholders Compose Multiplatform replaces: regex `%(\d+)\$[ds]` in `replaceWithArgs`, see
     * https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/StringResourcesUtils.kt
     * and https://kotlinlang.org/docs/multiplatform/compose-multiplatform-resources-usage.html ("String templates").
     */
    private val COMPOSE_PATTERN = Regex("""%(\d+)\$([ds])""")

    /**
     * Returns all argument placeholders of [text] in order of appearance, as [platform] replaces them.
     * The default [ResourcePlatform.ANDROID] means `java.util.Formatter` semantics.
     */
    public fun placeholders(text: String, platform: ResourcePlatform = ResourcePlatform.ANDROID): List<Placeholder> {
        if (platform == ResourcePlatform.COMPOSE) {
            return COMPOSE_PATTERN.findAll(text).map { Placeholder(it.groupValues[1].toInt(), it.groupValues[2].single()) }.toList()
        }
        var implicit = 0
        return PATTERN.findAll(text).mapNotNull { match ->
            val conversion = match.groupValues[2].single()
            if (conversion == '%' || conversion == 'n') return@mapNotNull null
            val explicit = match.groupValues[1].toIntOrNull()
            Placeholder(explicit ?: ++implicit, conversion.lowercaseChar())
        }.toList()
    }

    /** Number of arguments a caller must pass on [platform]: the highest position used. */
    public fun requiredArgumentCount(text: String, platform: ResourcePlatform = ResourcePlatform.ANDROID): Int =
        placeholders(text, platform).maxOfOrNull { it.index } ?: 0

    /**
     * Format specifiers in [text] that [platform] does not replace and therefore shows literally, e.g. `%s`, `%.2f`,
     * `%1$.2f` or `%%` on Compose. Always empty for Android, which supports every `java.util.Formatter` specifier.
     */
    public fun unsupportedSpecifiers(text: String, platform: ResourcePlatform): List<String> {
        if (platform != ResourcePlatform.COMPOSE) return emptyList()
        return PATTERN.findAll(text).map { it.value }.filterNot { COMPOSE_PATTERN.matches(it) }.toList()
    }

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
