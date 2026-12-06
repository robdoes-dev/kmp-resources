package dev.robdoes.kmpresources.core.ignore

/**
 * Exclude rules from `.kmpresourcesignore` in the project root, using `.gitignore` syntax.
 *
 * Matching files (typically resource XMLs written by other tools, e.g. generated time zone names) are never
 * imported, written or deleted by KMP Resources and do not count as a second string file in their directory.
 *
 * Supported syntax, matched against the path relative to the project root with `/` separators:
 * - `#` comments and blank lines,
 * - `*` (any characters except `/`), `**` (any number of directories), `?` (one character),
 * - a leading `/` anchors the pattern at the root; otherwise a pattern without `/` matches at any depth,
 * - a trailing `/` matches a directory and everything below it,
 * - `!pattern` re-includes files excluded by an earlier pattern; the last matching rule wins.
 *
 * Instances are immutable and thread-safe.
 */
public class IgnoreRules private constructor(private val rules: List<Rule>) {

    /** One parsed line. */
    public data class Rule(val pattern: String, val negated: Boolean, internal val regex: Regex)

    /** The patterns in file order (for display). */
    public val patterns: List<Rule> get() = rules

    /** Whether there are no rules. */
    public val isEmpty: Boolean get() = rules.isEmpty()

    /** Whether [relativePath] (e.g. `feature/settings/src/commonMain/composeResources/values/timezones.xml`) is ignored. */
    public fun isIgnored(relativePath: String): Boolean = matchingRule(relativePath)?.negated == false

    /** The last rule matching [relativePath], or `null`; a negated rule means "explicitly included". */
    public fun matchingRule(relativePath: String): Rule? {
        val path = relativePath.replace('\\', '/').trimStart('/')
        return rules.lastOrNull { it.regex.matches(path) }
    }

    public companion object {
        /** File name in the project root. */
        public const val FILE_NAME: String = ".kmpresourcesignore"

        /** No rules. */
        public val NONE: IgnoreRules = IgnoreRules(emptyList())

        /** Parses the content of a `.kmpresourcesignore` file. Invalid lines are skipped. */
        public fun parse(text: String): IgnoreRules = IgnoreRules(
            text.lineSequence()
                .map { it.trimEnd() }
                .filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
                .mapNotNull { line ->
                    val negated = line.startsWith("!")
                    val pattern = line.removePrefix("!").trim().replace("\\#", "#")
                    if (pattern.isEmpty()) null else Rule(line.trim(), negated, toRegex(pattern))
                }
                .toList(),
        )

        /** Converts one gitignore pattern into a regex over the full relative path. */
        internal fun toRegex(pattern: String): Regex {
            var glob = pattern
            val directory = glob.endsWith("/")
            glob = glob.trimEnd('/')
            val anchored = glob.startsWith("/") || glob.contains('/')
            glob = glob.trimStart('/')
            val body = buildString {
                var i = 0
                while (i < glob.length) {
                    val c = glob[i]
                    when {
                        glob.startsWith("**/", i) -> { append("(?:.*/)?"); i += 3; continue }
                        glob.startsWith("/**", i) && i + 3 == glob.length -> { append("(?:/.*)?"); i += 3; continue }
                        glob.startsWith("**", i) -> { append(".*"); i += 2; continue }
                        c == '*' -> append("[^/]*")
                        c == '?' -> append("[^/]")
                        else -> append(Regex.escape(c.toString()))
                    }
                    i++
                }
            }
            val prefix = if (anchored) "" else "(?:.*/)?"
            // A pattern also matches everything below a matching directory.
            val suffix = if (directory) "/.*" else "(?:/.*)?"
            return Regex("^$prefix$body$suffix$")
        }
    }
}
