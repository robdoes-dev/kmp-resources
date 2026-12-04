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
 * ```
 *
 * @property layout how the catalog is distributed over files.
 * @property splitThreshold when [LayoutMode.AUTO] switches to one file per locale.
 * @property defaultFileName file name for newly created string resource files; existing files keep their name.
 */
public data class CatalogSettings(
    val layout: LayoutMode = LayoutMode.AUTO,
    val splitThreshold: SplitThreshold = SplitThreshold(),
    val defaultFileName: String = DEFAULT_FILE_NAME,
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

    /** One file until [SplitThreshold] is exceeded, then one file per locale. */
    AUTO("auto"),
    ;

    public companion object {
        /** Resolves a `layout:` value, or `null` if unknown. */
        public fun fromYamlName(name: String): LayoutMode? = entries.firstOrNull { it.yamlName == name }
    }
}

/**
 * Size limits of a single-file catalog.
 *
 * @property maxEntries number of entries above which a split is used / recommended.
 * @property maxLocales number of locales above which a split is used / recommended.
 */
public data class SplitThreshold(val maxEntries: Int = 500, val maxLocales: Int = 4) {

    /** Whether [catalog] exceeds this threshold. */
    public fun isExceededBy(catalog: Catalog): Boolean = catalog.entries.size > maxEntries || catalog.locales.size > maxLocales
}
