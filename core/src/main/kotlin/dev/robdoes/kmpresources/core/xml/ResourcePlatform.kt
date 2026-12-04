package dev.robdoes.kmpresources.core.xml

import dev.robdoes.kmpresources.core.model.LocaleTag

/**
 * The resource system a module uses. It decides the directory layout, the locale qualifiers and the
 * escaping rules of generated XML.
 *
 * @property defaultSourceSet source set used when an entry does not override it.
 * @property resourceDirName directory below `src/<sourceSet>/` that contains the `values*` folders.
 * @property escaper text escaping rules of this platform.
 */
public enum class ResourcePlatform(
    public val defaultSourceSet: String,
    public val resourceDirName: String,
    public val escaper: XmlTextEscaper,
) {
    /** Compose Multiplatform resources (`src/commonMain/composeResources/values*`). */
    COMPOSE("commonMain", "composeResources", XmlTextEscaper.Compose),

    /** Android resources processed by AAPT2 (`src/main/res/values*`). */
    ANDROID("main", "res", XmlTextEscaper.Android),
    ;

    /**
     * Returns the `values*` folder name for [locale], or `values` for the default locale.
     *
     * - Android: `values-de`, `values-de-rDE`, otherwise the BCP 47 form `values-b+zh+Hant+TW`.
     * - Compose: only `values-<language>` and `values-<language>-r<REGION>` are supported by the Compose
     *   resource qualifiers; for other tags (scripts, numeric regions) `null` is returned and the validator
     *   reports an error.
     */
    public fun valuesFolder(locale: LocaleTag, isDefault: Boolean): String? {
        if (isDefault) return VALUES
        val parts = locale.value.split('-')
        val language = parts[0]
        return when {
            parts.size == 1 -> "$VALUES-$language"
            parts.size == 2 && parts[1].length == 2 && parts[1].all(Char::isLetter) -> "$VALUES-$language-r${parts[1]}"
            this == ANDROID -> "$VALUES-b+${parts.joinToString("+")}"
            else -> null
        }
    }

    /** Relative path of the `values*` folder inside the module, e.g. `src/commonMain/composeResources/values-de`. */
    public fun valuesDir(sourceSet: String?, folder: String): String =
        "src/${sourceSet ?: defaultSourceSet}/$resourceDirName/$folder"

    public companion object {
        /** Name of the unqualified values folder. */
        public const val VALUES: String = "values"

        /**
         * Parses a `values*` folder name back into a locale. Returns `null` for `values` itself and for folders
         * with non-locale qualifiers (e.g. `values-night`, `values-v31`), which are ignored by the importer.
         */
        public fun localeOfFolder(folder: String): LocaleTag? {
            if (!folder.startsWith("$VALUES-")) return null
            val qualifier = folder.removePrefix("$VALUES-")
            val tag = when {
                qualifier.startsWith("b+") -> qualifier.removePrefix("b+").replace('+', '-')
                Regex("^[a-z]{2,3}-r[A-Z]{2}$").matches(qualifier) -> qualifier.replace("-r", "-")
                Regex("^[a-z]{2,3}$").matches(qualifier) -> qualifier
                else -> return null
            }
            return LocaleTag.parseOrNull(tag)
        }
    }
}
