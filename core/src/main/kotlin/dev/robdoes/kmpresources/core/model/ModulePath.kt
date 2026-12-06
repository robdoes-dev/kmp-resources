package dev.robdoes.kmpresources.core.model

/**
 * A Gradle project path such as `:feature:timer:presentation`, or `:` for the root project
 * (single-module apps keep their resources there).
 *
 * @property value the path including the leading colon.
 */
@JvmInline
public value class ModulePath private constructor(public val value: String) : Comparable<ModulePath> {

    override fun compareTo(other: ModulePath): Int = value.compareTo(other.value)

    override fun toString(): String = value

    public companion object {
        /** Path of the root project. */
        public const val ROOT: String = ":"

        private val PATTERN = Regex("""^(:[A-Za-z0-9_][A-Za-z0-9_.\-]*)+$""")

        /**
         * Parses [raw] into a [ModulePath]. A missing leading colon is added (`feature:timer` → `:feature:timer`).
         *
         * @throws IllegalArgumentException if [raw] is not a valid Gradle project path.
         */
        public fun parse(raw: String): ModulePath =
            parseOrNull(raw) ?: throw IllegalArgumentException("'$raw' is not a valid Gradle project path (expected e.g. ':feature:timer')")

        /** Like [parse] but returns `null` for invalid input. */
        public fun parseOrNull(raw: String): ModulePath? {
            val trimmed = raw.trim()
            if (trimmed == ROOT) return ModulePath(ROOT)
            val candidate = if (trimmed.startsWith(":")) trimmed else ":$trimmed"
            return if (PATTERN.matches(candidate)) ModulePath(candidate) else null
        }
    }
}
