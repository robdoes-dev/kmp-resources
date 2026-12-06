package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.validate.ValidationContext
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogProblem

/**
 * Validates [catalog] and returns the problems that concern [module]: problems scoped to the module plus
 * catalog-wide problems (those without module scope).
 */
internal fun moduleProblems(catalog: Catalog, module: ModulePath, layout: CatalogLayout, fileNames: dev.robdoes.kmpresources.core.yaml.CatalogFileNames): List<CatalogProblem> =
    CatalogValidator(fileNames).validate(catalog, ValidationContext(layout = layout))
        .filter { it.modules.isEmpty() || module in it.modules }

/** Formats problems for Gradle output, one per line, errors first. */
internal fun List<CatalogProblem>.format(indent: String = "  "): String =
    sortedBy { it.severity.ordinal }.joinToString("\n") { problem ->
        val key = problem.key?.let { " [$it]" }.orEmpty()
        "$indent${problem.severity.name.lowercase()}$key: ${problem.message}"
    }
