package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.LayoutMode
import dev.robdoes.kmpresources.core.model.LocaleTag

/**
 * The textual content of one catalog file, independent of where it comes from
 * (disk, VFS document, test fixture).
 *
 * @property fileName the file name only (no directories), used for locale detection and error messages.
 * @property text the full file content.
 */
public data class CatalogSource(val fileName: String, val text: String)

/**
 * How the catalog is distributed over files.
 */
public enum class CatalogLayout {
    /** Everything in the base file; all translations live under `values:` of each entry. */
    INLINE,

    /** Metadata and default-locale values in the base file, one `<base>.<locale>.yml` file per other locale. */
    SPLIT,
    ;

    public companion object {
        /**
         * The layout [catalog] is written in.
         *
         * An explicit `layout: inline` or `layout: split` always wins. With `layout: auto` an existing catalog keeps
         * the layout it is stored in ([existing]), so crossing the split threshold never creates or deletes locale
         * files on its own; the validator recommends the switch instead (`split-recommended` / `merge-recommended`).
         * Only a catalog without files yet ([existing] `== null`, e.g. created by the import) picks its layout from
         * the threshold ([bySize]).
         *
         * @param existing the layout the catalog is currently stored in, or `null` if it has no files yet.
         */
        public fun resolve(catalog: Catalog, existing: CatalogLayout?): CatalogLayout = when (catalog.settings.layout) {
            LayoutMode.INLINE -> INLINE
            LayoutMode.SPLIT -> SPLIT
            LayoutMode.AUTO -> existing ?: bySize(catalog)
        }

        /** The layout of a catalog that has no files yet: [resolve] without an existing layout. */
        public fun initial(catalog: Catalog): CatalogLayout = resolve(catalog, existing = null)

        /**
         * The layout that fits the size of [catalog] according to its split threshold: [SPLIT] above it, [INLINE]
         * otherwise. Ignores the `layout` setting.
         */
        public fun bySize(catalog: Catalog): CatalogLayout =
            if (catalog.settings.splitThreshold.isExceededBy(catalog)) SPLIT else INLINE
    }
}

/**
 * Naming rules for the catalog files: `<baseName>.yml` and `<baseName>.<BCP 47 tag>.yml`.
 *
 * @property baseName file name without extension, `kmp-resources` by default.
 */
public data class CatalogFileNames(val baseName: String = DEFAULT_BASE_NAME) {

    init {
        require(baseName.isNotBlank() && '/' !in baseName && '\\' !in baseName) { "Invalid catalog base name '$baseName'" }
    }

    /** The base file name, e.g. `kmp-resources.yml`. */
    val baseFileName: String get() = "$baseName.$EXTENSION"

    /** The locale file name for [locale], e.g. `kmp-resources.de-DE.yml`. */
    public fun localeFileName(locale: LocaleTag): String = "$baseName.${locale.value}.$EXTENSION"

    /** Whether [fileName] is the base file or one of its locale files. */
    public fun isCatalogFile(fileName: String): Boolean = fileName == baseFileName || localeOf(fileName) != null

    /**
     * Extracts the locale from a locale file name, e.g. `de-DE` from `kmp-resources.de-DE.yml`.
     * Returns `null` for the base file and unrelated files.
     */
    public fun localeOf(fileName: String): LocaleTag? {
        val prefix = "$baseName."
        val suffix = ".$EXTENSION"
        // The base file itself ("kmp-resources.yml") must not be read as locale "yml".
        if (fileName.length <= prefix.length + suffix.length - 1) return null
        if (!fileName.startsWith(prefix) || !fileName.endsWith(suffix)) return null
        val middle = fileName.removePrefix(prefix).removeSuffix(suffix)
        if (middle.isEmpty()) return null
        return LocaleTag.parseOrNull(middle)?.takeIf { it.value == middle }
    }

    public companion object {
        /** Default base name of the catalog files. */
        public const val DEFAULT_BASE_NAME: String = "kmp-resources"

        /** File extension of catalog files. */
        public const val EXTENSION: String = "yml"
    }
}
