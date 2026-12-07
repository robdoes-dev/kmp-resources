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
     * Both platforms use the same names:
     * - `values-<language>` (`values-de`) and `values-<language>-r<REGION>` (`values-de-rDE`) for a language with an
     *   optional two-letter region,
     * - the BCP 47 form `values-b+<language>+<Script>+<REGION>` for everything else: a script (`values-b+zh+Hant+TW`,
     *   `values-b+sr+Latn`) or a numeric UN M.49 region (`values-b+es+419`).
     *
     * Compose Multiplatform reads the `b+` form since 1.12.0 (first in 1.12.0-beta01, PR
     * https://github.com/JetBrains/compose-multiplatform/pull/5582 for issue
     * https://github.com/JetBrains/compose-multiplatform/issues/4571): `addQualifiers` / `expandBcpQualifier` in
     * https://github.com/JetBrains/compose-multiplatform/blob/master/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/GeneratedResClassSpec.kt
     * accept language `[a-z]{2,3}`, script `[A-Z][a-z]{3}` and region `[A-Z]{2}` or `[0-9]{3}`. Older Compose versions
     * stop the build with "contains unknown qualifier" for such a folder. The `-r<NNN>` form is not used for numeric
     * regions: that code path keeps only the last two characters of the region (`q.takeLast(2)`), `r419` becomes `19`.
     *
     * Returns `null` only for Compose and a language subtag that is not two or three letters (BCP 47 allows up to
     * eight), which Compose cannot express; the validator then reports `unsupported-locale`.
     */
    public fun valuesFolder(locale: LocaleTag, isDefault: Boolean): String? {
        if (isDefault) return VALUES
        val parts = locale.value.split('-')
        val language = parts[0]
        return when {
            this == COMPOSE && !COMPOSE_LANGUAGE.matches(language) -> null
            parts.size == 1 -> "$VALUES-$language"
            parts.size == 2 && parts[1].length == 2 && parts[1].all(Char::isLetter) -> "$VALUES-$language-r${parts[1]}"
            else -> "$BCP_FOLDER_PREFIX${parts.joinToString("+")}"
        }
    }

    /** Relative path of the `values*` folder inside the module, e.g. `src/commonMain/composeResources/values-de`. */
    public fun valuesDir(sourceSet: String?, folder: String): String =
        "src/${sourceSet ?: defaultSourceSet}/$resourceDirName/$folder"

    public companion object {
        /** Name of the unqualified values folder. */
        public const val VALUES: String = "values"

        /** Prefix of a `values*` folder in the BCP 47 form (`values-b+zh+Hant`, `values-b+es+419`); see [valuesFolder]. */
        public const val BCP_FOLDER_PREFIX: String = "$VALUES-b+"

        /** Language subtags the Compose Multiplatform resource qualifiers accept (ISO 639, `languageRegex` in `GeneratedResClassSpec.kt`). */
        private val COMPOSE_LANGUAGE = Regex("[a-z]{2,3}")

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
