package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.validate.ValidationContext
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import org.gradle.api.logging.Logger
import org.gradle.api.logging.Logging
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Build service that parses and validates the catalog once per build instead of once per module.
 *
 * Registered once by the settings plugin and shared by the generate and check tasks of all modules. Results are kept
 * per base catalog file. Every request reads the catalog files again and reuses the cached result only if their
 * content is unchanged, so a catalog written earlier in the same build (for example by `kmpResourcesImport --apply`
 * or `kmpResourcesSplit`) is never served stale. Gradle creates a new instance for every build, also when the
 * configuration cache is reused, so nothing is carried over between builds.
 *
 * Thread-safe: tasks of different modules may ask in parallel; a catalog is parsed by one of them while the others
 * wait for the result.
 */
public abstract class CatalogService : BuildService<BuildServiceParameters.None> {

    private val slots = ConcurrentHashMap<String, Slot>()

    /**
     * The catalog stored at [baseFile] (plus its locale files), parsed and validated; `null` if [baseFile] does not
     * exist.
     */
    internal fun load(baseFile: File): LoadedCatalog? {
        val files = CatalogFiles(baseFile)
        if (!files.exists()) return null
        val sources = files.readSources()
        val slot = slots.computeIfAbsent(baseFile.absoluteFile.normalize().path) { Slot() }
        return synchronized(slot) {
            slot.cached?.takeIf { it.sources == sources } ?: run {
                val start = System.nanoTime()
                LoadedCatalog.of(files, sources).also {
                    slot.cached = it
                    LOGGER.info(
                        "KMP Resources: parsed and validated {} ({} file(s)) in {} ms",
                        baseFile, sources.size, (System.nanoTime() - start) / 1_000_000,
                    )
                }
            }
        }
    }

    /** Holder of the latest result for one catalog; also the lock that serializes parsing of that catalog. */
    private class Slot {
        var cached: LoadedCatalog? = null
    }

    private companion object {
        val LOGGER: Logger = Logging.getLogger(CatalogService::class.java)
    }
}

/**
 * A catalog as read from disk: the parse result and, if it could be read, its validation problems.
 *
 * @property files the catalog files the result was read from.
 * @property sources the file contents the result was parsed from (base file first).
 * @property layout the layout the catalog was stored in when it was read.
 * @property parseResult the result of parsing [sources].
 * @property validation problems of [CatalogValidator] for a readable catalog; empty for an unreadable one.
 */
internal class LoadedCatalog private constructor(
    val files: CatalogFiles,
    val sources: List<CatalogSource>,
    val layout: CatalogLayout,
    val parseResult: CatalogParseResult,
    val validation: List<CatalogProblem>,
) {

    /** The parsed catalog, or `null` if it cannot be read. */
    val catalog: Catalog? get() = (parseResult as? CatalogParseResult.Success)?.catalog

    /** Problems that make the catalog unreadable; empty if it was parsed. */
    val readProblems: List<CatalogProblem> get() = (parseResult as? CatalogParseResult.Failure)?.problems.orEmpty()

    internal companion object {
        /** Parses and validates [sources] read from [files]. */
        fun of(files: CatalogFiles, sources: List<CatalogSource>): LoadedCatalog {
            val layout = if (sources.size > 1) CatalogLayout.SPLIT else CatalogLayout.INLINE
            val result = files.parse(sources)
            val validation = (result as? CatalogParseResult.Success)?.let {
                CatalogValidator(files.fileNames).validate(it.catalog, ValidationContext(layout = layout))
            }.orEmpty()
            return LoadedCatalog(files, sources, layout, result, validation)
        }
    }
}
