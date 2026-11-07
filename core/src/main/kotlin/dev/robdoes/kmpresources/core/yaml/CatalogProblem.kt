package dev.robdoes.kmpresources.core.yaml

/**
 * A problem found while reading or validating catalog files.
 *
 * @property fileName the affected file.
 * @property line 1-based line number, or `null` if the problem is not tied to a line.
 * @property message human-readable description in English.
 * @property severity whether the problem prevents generation.
 * @property key the affected resource key, if any.
 * @property modules modules whose generation is affected; Gradle skips modules that have errors listed here.
 *   Empty for problems that concern the catalog as a whole (any error then stops generation).
 * @property code stable identifier of the check (e.g. `missing-translation`) for filtering and IDE quick fixes;
 *   `null` for syntax problems.
 */
public data class CatalogProblem(
    val fileName: String,
    val line: Int?,
    val message: String,
    val severity: Severity = Severity.ERROR,
    val key: String? = null,
    val code: String? = null,
    val modules: List<dev.robdoes.kmpresources.core.model.ModulePath> = emptyList(),
) {
    /** Problem severity. */
    public enum class Severity { ERROR, WARNING }

    override fun toString(): String = buildString {
        append(severity.name.lowercase()).append(": ").append(fileName)
        if (line != null) append(':').append(line)
        append(": ").append(message)
    }
}

/**
 * Result of [CatalogParser.parse].
 */
public sealed interface CatalogParseResult {

    /** All problems, errors and warnings. */
    public val problems: List<CatalogProblem>

    /** The catalog was read; [problems] contains warnings only. */
    public data class Success(
        val catalog: dev.robdoes.kmpresources.core.model.Catalog,
        override val problems: List<CatalogProblem>,
    ) : CatalogParseResult

    /** At least one error occurred; no catalog is produced to avoid generating from a broken source. */
    public data class Failure(override val problems: List<CatalogProblem>) : CatalogParseResult
}
