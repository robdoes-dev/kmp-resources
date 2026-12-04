package dev.robdoes.kmpresources.core.model

import java.util.IllformedLocaleException
import java.util.Locale

/**
 * A validated, canonical BCP 47 language tag such as `en-US`, `de` or `zh-Hant-TW`.
 *
 * The tag is normalized with [Locale.Builder] so that `de-de` and `de-DE` are the same value.
 * Only language, script and region subtags are accepted. Variants and extensions are rejected
 * because neither Android nor Compose Multiplatform resource qualifiers can express them reliably.
 *
 * @property value the canonical tag, e.g. `de-DE`.
 */
@JvmInline
public value class LocaleTag private constructor(public val value: String) : Comparable<LocaleTag> {

    /** The primary language subtag, e.g. `de` for `de-DE`. */
    public val language: String get() = value.substringBefore('-')

    override fun compareTo(other: LocaleTag): Int = value.compareTo(other.value)

    override fun toString(): String = value

    public companion object {

        /**
         * Parses [raw] into a canonical [LocaleTag].
         *
         * Underscores are accepted as separators (`de_DE`) for convenience, but the result always uses hyphens.
         *
         * @throws IllegalArgumentException if [raw] is not a supported BCP 47 tag.
         */
        public fun parse(raw: String): LocaleTag =
            parseOrNull(raw) ?: throw IllegalArgumentException("'$raw' is not a valid BCP 47 language tag (expected e.g. 'en', 'de-DE', 'zh-Hant-TW')")

        /** Like [parse] but returns `null` for invalid input. */
        public fun parseOrNull(raw: String): LocaleTag? {
            val candidate = raw.trim().replace('_', '-')
            if (candidate.isEmpty()) return null
            val locale = try {
                Locale.Builder().setLanguageTag(candidate).build()
            } catch (_: IllformedLocaleException) {
                return null
            }
            if (locale.language.isEmpty() || locale.variant.isNotEmpty() || locale.extensionKeys.isNotEmpty()) return null
            val canonical = locale.toLanguageTag()
            // Locale.Builder silently drops nothing for well-formed tags; guard against lossy round trips anyway.
            if (!canonical.equals(candidate, ignoreCase = true)) return null
            return LocaleTag(canonical)
        }
    }
}
