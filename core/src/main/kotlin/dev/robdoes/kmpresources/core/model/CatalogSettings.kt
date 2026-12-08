package dev.robdoes.kmpresources.core.model

/**
 * Team-wide settings stored in the `settings:` block of the catalog, so Gradle and the IDE always agree.
 *
 * ```yaml
 * settings:
 *   layout: auto                 # inline | split | auto
 *   splitThreshold:
 *     maxEntries: 500
 *     maxLocales: 4
 *   defaultFileName: "strings.xml"
 *   composeResourcesOutput: source   # source | build
 * ```
 *
 * @property layout how the catalog is distributed over files.
 * @property splitThreshold which layout fits the catalog's size: the initial layout of a new catalog with
 *   [LayoutMode.AUTO], and the threshold for the split / merge recommendation.
 * @property defaultFileName file name for newly created string resource files; existing files keep their name.
 * @property composeResourcesOutput where the XML of Compose Multiplatform modules is generated: into the source tree
 *   (committed) or into the build directory (not committed). Android `res/` files always go into the source tree.
 */
public data class CatalogSettings(
    val layout: LayoutMode = LayoutMode.AUTO,
    val splitThreshold: SplitThreshold = SplitThreshold(),
    val defaultFileName: String = DEFAULT_FILE_NAME,
    val composeResourcesOutput: ComposeResourcesOutput = ComposeResourcesOutput.SOURCE,
) {
    public companion object {
        /** Default for [defaultFileName]. */
        public const val DEFAULT_FILE_NAME: String = "strings.xml"
    }
}

/**
 * Catalog file layout preference.
 *
 * @property yamlName the value used for `layout:`.
 */
public enum class LayoutMode(public val yamlName: String) {
    /** Always one file. */
    INLINE("inline"),

    /** Always one file per non-default locale. */
    SPLIT("split"),

    /**
     * A new catalog starts with one file per locale if it exceeds [SplitThreshold], otherwise with one file. An
     * existing catalog keeps the layout it is stored in; when the other layout would fit its size better, the
     * validator recommends switching.
     */
    AUTO("auto"),
    ;

    public companion object {
        /** Resolves a `layout:` value, or `null` if unknown. */
        public fun fromYamlName(name: String): LayoutMode? = entries.firstOrNull { it.yamlName == name }
    }
}

/**
 * Where the string resource XML of Compose Multiplatform modules is generated (`settings.composeResourcesOutput`).
 *
 * @property yamlName the value used for `composeResourcesOutput:`.
 */
public enum class ComposeResourcesOutput(public val yamlName: String) {
    /** Into `src/<sourceSet>/composeResources/values*`, committed with the code (default). */
    SOURCE("source"),

    /**
     * Into the module's build directory, registered with Compose Multiplatform as the source set's resource directory
     * (`compose.resources.customDirectory`, Compose 1.7.0+); the generated XML is not committed.
     */
    BUILD("build"),
    ;

    public companion object {
        /** Resolves a `composeResourcesOutput:` value, or `null` if unknown. */
        public fun fromYamlName(name: String): ComposeResourcesOutput? = entries.firstOrNull { it.yamlName == name }
    }
}

/**
 * Size limits of a single-file catalog.
 *
 * A catalog fits one file while it has **at most** [maxEntries] entries and **at most** [maxLocales] locales.
 *
 * @property maxEntries number of entries above which a split is used (new catalog) or recommended.
 * @property maxLocales number of locales above which a split is used (new catalog) or recommended.
 */
public data class SplitThreshold(val maxEntries: Int = 500, val maxLocales: Int = 4) {

    /** Whether [catalog] exceeds this threshold. */
    public fun isExceededBy(catalog: Catalog): Boolean = catalog.entries.size > maxEntries || catalog.locales.size > maxLocales
}
