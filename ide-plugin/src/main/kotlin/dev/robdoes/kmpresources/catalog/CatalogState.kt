package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.vfs.VirtualFile
import dev.robdoes.kmpresources.core.ignore.IgnoredResource
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogProblem

/**
 * The state of the project's KMP Resources catalog as seen by the IDE. Published by [KmpCatalogService.state].
 */
internal sealed interface CatalogState {

    /** The catalog has not been read yet. */
    data object Loading : CatalogState

    /**
     * No catalog exists at [expectedPath]. The IDE plugin works in read-only legacy mode on the XML files and offers
     * to create the catalog via the Gradle import.
     */
    data class Missing(val expectedPath: String) : CatalogState

    /** The catalog exists but cannot be read; [problems] contains at least one error. */
    data class Invalid(val baseFile: VirtualFile, val problems: List<CatalogProblem>) : CatalogState

    /**
     * The catalog was read successfully.
     *
     * @property catalog the parsed catalog.
     * @property problems validation problems (errors and warnings), including parser warnings.
     * @property baseFile the base catalog file.
     * @property localeFiles locale files of a split catalog.
     * @property layout the layout the catalog is currently stored in.
     * @property ignored string resources from files excluded by `.kmpresourcesignore` (shown read-only).
     */
    data class Loaded(
        val catalog: Catalog,
        val problems: List<CatalogProblem>,
        val baseFile: VirtualFile,
        val localeFiles: List<VirtualFile>,
        val layout: CatalogLayout,
        val ignored: List<IgnoredResource> = emptyList(),
    ) : CatalogState {
        /** Problems grouped by entry id for fast lookup in the table. */
        val problemsById: Map<String, List<CatalogProblem>> by lazy { problems.filter { it.key != null }.groupBy { it.key!! } }

        /**
         * Entries by XML tag and accessor name (`string` to `settings_title`), for lookups from code. Built once per
         * catalog state, so folding, hover and inspections do not scan all entries for every reference.
         */
        val entriesByAccessor: Map<Pair<String, String>, List<CatalogEntry>> by lazy {
            catalog.entries.values.groupBy { it.type.xmlTag to it.name.replace('.', '_') }
        }
    }
}
