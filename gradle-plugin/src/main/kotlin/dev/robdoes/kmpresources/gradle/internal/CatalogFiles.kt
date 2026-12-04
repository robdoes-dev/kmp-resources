package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import java.io.File

/**
 * Reads the catalog from disk: the base file and all matching locale files in the same directory.
 *
 * @property baseFile the base catalog file, e.g. `<root>/kmp-resources.yml`.
 */
internal class CatalogFiles(val baseFile: File) {

    val fileNames: CatalogFileNames = CatalogFileNames(baseFile.name.removeSuffix(".${CatalogFileNames.EXTENSION}"))

    /** Locale files next to the base file, sorted by name. */
    val localeFiles: List<File>
        get() = baseFile.parentFile?.listFiles { file -> file.isFile && fileNames.localeOf(file.name) != null }
            .orEmpty().sortedBy { it.name }

    /** All catalog files (base + locales). */
    val allFiles: List<File> get() = listOf(baseFile) + localeFiles

    /** The layout the catalog is currently stored in. */
    val layout: CatalogLayout get() = if (localeFiles.isEmpty()) CatalogLayout.INLINE else CatalogLayout.SPLIT

    fun exists(): Boolean = baseFile.isFile

    /** Parses the catalog; returns the result including all syntax problems. */
    fun parse(): CatalogParseResult {
        if (!exists()) {
            return CatalogParseResult.Failure(listOf(CatalogProblem(baseFile.name, null, "Catalog file ${baseFile.path} does not exist")))
        }
        return CatalogParser(fileNames).parse(
            CatalogSource(baseFile.name, baseFile.readText()),
            localeFiles.map { CatalogSource(it.name, it.readText()) },
        )
    }

    /** Parses the catalog or throws with a readable list of problems. */
    fun parseOrThrow(): Catalog = when (val result = parse()) {
        is CatalogParseResult.Success -> result.catalog
        is CatalogParseResult.Failure -> throw org.gradle.api.GradleException(
            "KMP Resources catalog is invalid:\n" + result.problems.joinToString("\n") { "  $it" },
        )
    }
}
