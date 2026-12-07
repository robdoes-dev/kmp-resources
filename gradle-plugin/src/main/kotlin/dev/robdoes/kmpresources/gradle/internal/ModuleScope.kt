package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.yaml.CatalogProblem

/**
 * The problems of [validation] that concern [module]: problems scoped to the module plus catalog-wide problems
 * (those without module scope).
 */
internal fun moduleProblems(validation: List<CatalogProblem>, module: ModulePath): List<CatalogProblem> =
    validation.filter { it.modules.isEmpty() || module in it.modules }

/** Formats problems for Gradle output, one per line, errors first. */
internal fun List<CatalogProblem>.format(indent: String = "  "): String =
    sortedBy { it.severity.ordinal }.joinToString("\n") { problem ->
        val key = problem.key?.let { " [$it]" }.orEmpty()
        "$indent${problem.severity.name.lowercase()}$key: ${problem.message}"
    }
