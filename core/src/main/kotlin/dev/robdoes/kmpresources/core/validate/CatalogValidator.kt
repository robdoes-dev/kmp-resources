package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ClashResolution
import dev.robdoes.kmpresources.core.model.LayoutMode
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.core.yaml.CatalogProblem.Severity.ERROR
import dev.robdoes.kmpresources.core.yaml.CatalogProblem.Severity.WARNING

/**
 * Project information the validator can use when available (from Gradle or the IDE).
 *
 * @property modulePlatforms the resource platform of every module of the build; `null` if unknown, in which case
 *   module existence and platform-specific checks are skipped.
 * @property layout the layout the catalog is stored in, used for the split and merge recommendations.
 */
public data class ValidationContext(
    val modulePlatforms: Map<ModulePath, ResourcePlatform>? = null,
    val layout: CatalogLayout = CatalogLayout.INLINE,
)

/**
 * Semantic checks on a parsed [Catalog]. Syntax problems are already reported by the parser.
 *
 * Errors block generation because the result would not build or would crash at runtime; warnings point to
 * incomplete or suspicious content. Every problem carries a stable [CatalogProblem.code].
 *
 * Stateless and thread-safe.
 */
public class CatalogValidator(
    private val fileNames: CatalogFileNames = CatalogFileNames(),
) {

    /** Stable problem codes. */
    public object Codes {
        public const val MISSING_DEFAULT: String = "missing-default-value"
        public const val MISSING_TRANSLATION: String = "missing-translation"
        public const val FORMAT_MISMATCH: String = "format-argument-mismatch"
        public const val PLURAL_OTHER_MISSING: String = "plural-other-missing"
        public const val PLURAL_CATEGORY_MISSING: String = "plural-category-missing"
        public const val ARRAY_SIZE_MISMATCH: String = "array-size-mismatch"
        public const val NO_MODULES: String = "no-modules"
        public const val UNKNOWN_MODULE: String = "unknown-module"
        public const val NAME_CONFLICT_IN_MODULE: String = "name-conflict-in-module"
        public const val NAME_CLASH: String = "name-clash"
        public const val MERGEABLE: String = "mergeable-entries"
        public const val UNSUPPORTED_LOCALE: String = "unsupported-locale"
        public const val NON_TRANSLATABLE_TRANSLATED: String = "non-translatable-has-translations"
        public const val SPLIT_RECOMMENDED: String = "split-recommended"
        public const val MERGE_RECOMMENDED: String = "merge-recommended"
        public const val SUSPECTED_RENAME: String = "suspected-rename"
        public const val LITERAL_ESCAPE: String = "literal-escape"
        public const val COMPOSE_UNSUPPORTED_PLACEHOLDER: String = "compose-unsupported-placeholder"
        public const val REGION_WITHOUT_LANGUAGE: String = "region-without-base-language"
    }

    private companion object {
        /** Gradle task that rewrites the catalog with one file per locale (named in `split-recommended`). */
        const val SPLIT_TASK = "kmpResourcesSplit"

        /** Gradle task that rewrites the catalog into the base file (named in `merge-recommended`). */
        const val MERGE_TASK = "kmpResourcesMerge"
    }

    /** Runs all checks on [catalog]. */
    public fun validate(catalog: Catalog, context: ValidationContext = ValidationContext()): List<CatalogProblem> {
        val problems = mutableListOf<CatalogProblem>()
        catalog.entries.values.forEach { entry -> checkEntry(entry, catalog, context, problems) }
        checkNamesWithinModules(catalog, problems)
        checkNameClashes(catalog, problems)
        checkLocalesPerPlatform(catalog, context, problems)
        checkSplit(catalog, context, problems)
        // Entry-level problems without an explicit scope affect the modules of that entry.
        return problems.map { problem ->
            if (problem.modules.isEmpty() && problem.key != null) {
                problem.copy(modules = catalog.entries[problem.key]?.modules.orEmpty())
            } else {
                problem
            }
        }
    }

    /**
     * The Compose-specific warnings ([Codes.COMPOSE_UNSUPPORTED_PLACEHOLDER], [Codes.REGION_WITHOUT_LANGUAGE]) for
     * [composeModules], the modules known to use Compose Multiplatform resources.
     *
     * For callers that know the platform of some modules only, such as a Gradle task that sees just its own project.
     * [validate] reports the same problems when it gets the platforms of all modules. Every problem is scoped to the
     * Compose modules it concerns, so a per-module report can filter by module. [Codes.UNSUPPORTED_LOCALE] is not
     * included: a Gradle task reports it itself with the module's Compose version.
     */
    public fun composeProblems(catalog: Catalog, composeModules: Collection<ModulePath>): List<CatalogProblem> {
        val modules = catalog.modules.filter { it in composeModules }
        if (modules.isEmpty()) return emptyList()
        val context = ValidationContext(modulePlatforms = modules.associateWith { ResourcePlatform.COMPOSE })
        val problems = mutableListOf<CatalogProblem>()
        catalog.entries.values.forEach { checkComposePlaceholders(it, context, problems) }
        checkRegionsWithoutLanguage(catalog, modules, problems)
        return problems.map { if (it.modules.isEmpty()) it.copy(modules = modules) else it }
    }

    /**
     * Detects keys that were probably renamed by an external edit: a key that disappeared and a new key with
     * identical type, modules and values. The IDE offers to apply them as a refactoring so that `Res.string.*`
     * usages follow.
     *
     * @return pairs of old key → new key.
     */
    public fun detectRenames(previous: Catalog, current: Catalog): List<Pair<String, String>> {
        val removed = previous.entries.keys - current.entries.keys
        val added = (current.entries.keys - previous.entries.keys).toMutableSet()
        return removed.sorted().mapNotNull { oldKey ->
            val old = previous.entries.getValue(oldKey)
            val match = added.sorted().firstOrNull { newKey ->
                val new = current.entries.getValue(newKey)
                new.type == old.type && new.modules == old.modules && new.values == old.values
            }
            match?.let { added -= it; oldKey to it }
        }
    }

    /** Converts [detectRenames] results into warnings. */
    public fun renameProblems(renames: List<Pair<String, String>>): List<CatalogProblem> = renames.map { (old, new) ->
        problem(WARNING, Codes.SUSPECTED_RENAME, new, "Key '$old' seems to have been renamed to '$new'. Apply the rename in the IDE so that Res.* usages and imports are updated.")
    }

    // ---------------------------------------------------------------------------------------------------------

    private fun checkEntry(entry: CatalogEntry, catalog: Catalog, context: ValidationContext, problems: MutableList<CatalogProblem>) {
        val key = entry.id
        val default = entry.values[catalog.defaultLocale]
        if (default == null) {
            problems += problem(ERROR, Codes.MISSING_DEFAULT, key, "'$key' has no value for the default locale '${catalog.defaultLocale}' and cannot be generated")
        }

        if (entry.modules.isEmpty()) {
            problems += problem(WARNING, Codes.NO_MODULES, key, "'$key' is not assigned to any module and will not be generated")
        }
        context.modulePlatforms?.let { known ->
            entry.modules.filter { it !in known }.forEach {
                problems += problem(ERROR, Codes.UNKNOWN_MODULE, key, "'$key' targets module '$it', which does not exist or does not use Android / Compose resources")
            }
        }

        if (!entry.translatable) {
            val translated = entry.values.keys - catalog.defaultLocale
            if (translated.isNotEmpty()) {
                problems += problem(WARNING, Codes.NON_TRANSLATABLE_TRANSLATED, key, "'$key' is not translatable; values for ${translated.joinToString()} are ignored")
            }
        } else {
            catalog.locales.filter { it != catalog.defaultLocale && it !in entry.values }.forEach { locale ->
                problems += problem(WARNING, Codes.MISSING_TRANSLATION, key, "'$key' is not translated to '$locale' (the default value is used)")
            }
        }

        entry.values.forEach { (locale, value) ->
            if (value is ResourceValue.Plural) checkPlural(key, locale, value, problems)
            if (value.texts().any { "\\'" in it || "\\\"" in it }) {
                problems += problem(
                    WARNING, Codes.LITERAL_ESCAPE, key,
                    "'$key' ($locale) contains a literal \\' or \\\" (usually an old escape). Catalog texts are plain text: write ' and \" " +
                        "without backslash, the plugin escapes them for Android automatically. Compose Multiplatform shows the backslash in the UI.",
                )
            }
        }
        if (default != null) checkConsistency(key, catalog.defaultLocale, default, entry.values, problems)
        checkComposePlaceholders(entry, context, problems)
    }

    /**
     * Compose Multiplatform replaces only `%<n>$s` and `%<n>$d` (`replaceWithArgs` in
     * https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/StringResourcesUtils.kt);
     * any other specifier (`%s`, `%d`, `%.2f`, `%1$.2f`, `%%`) is shown literally in modules that use Compose
     * resources. Android supports them all, so only the Compose modules of the entry are affected.
     */
    private fun checkComposePlaceholders(entry: CatalogEntry, context: ValidationContext, problems: MutableList<CatalogProblem>) {
        val platforms = context.modulePlatforms ?: return
        val composeModules = entry.modules.filter { platforms[it] == ResourcePlatform.COMPOSE }
        if (composeModules.isEmpty()) return
        val unsupported = entry.values.values
            .flatMap { value -> value.texts().flatMap { FormatArgs.unsupportedSpecifiers(it, ResourcePlatform.COMPOSE) } }
            .distinct()
        if (unsupported.isEmpty()) return
        problems += problem(
            WARNING, Codes.COMPOSE_UNSUPPORTED_PLACEHOLDER, entry.id,
            "'${entry.id}' uses ${unsupported.joinToString { "'$it'" }}, which Compose Multiplatform does not replace and shows " +
                "literally in ${composeModules.joinToString()}. Compose supports only positional %1\$s and %1\$d.",
            composeModules,
        )
    }

    private fun checkPlural(key: String, locale: LocaleTag, value: ResourceValue.Plural, problems: MutableList<CatalogProblem>) {
        if (PluralCategory.OTHER !in value.forms) {
            problems += problem(ERROR, Codes.PLURAL_OTHER_MISSING, key, "Plural '$key' ($locale) has no 'other' form, which is required as fallback")
        }
        val missing = PluralRules.requiredCategories(locale) - value.forms.keys
        if (missing.isNotEmpty()) {
            problems += problem(
                WARNING, Codes.PLURAL_CATEGORY_MISSING, key,
                "Plural '$key' ($locale) is missing ${missing.sortedBy { it.ordinal }.joinToString { "'${it.yamlName}'" }}, which '${locale.language}' uses",
            )
        }
    }

    /** Compares format arguments (and array sizes) of every translation with the default value. */
    private fun checkConsistency(
        key: String,
        defaultLocale: LocaleTag,
        default: ResourceValue,
        values: Map<LocaleTag, ResourceValue>,
        problems: MutableList<CatalogProblem>,
    ) {
        val reference = signatureOf(default)
        values.filterKeys { it != defaultLocale }.forEach { (locale, value) ->
            val signature = signatureOf(value)
            val mismatch = describeMismatch(reference, signature)
            if (mismatch != null) {
                problems += problem(ERROR, Codes.FORMAT_MISMATCH, key, "'$key' ($locale) uses different format arguments than '$defaultLocale': $mismatch")
            }
            if (default is ResourceValue.StringArray && value is ResourceValue.StringArray && default.items.size != value.items.size) {
                problems += problem(WARNING, Codes.ARRAY_SIZE_MISMATCH, key, "Array '$key' has ${value.items.size} items in '$locale' but ${default.items.size} in '$defaultLocale'")
            }
        }
    }

    /** Union of the argument signatures of all texts of [value]; plural forms may legitimately omit arguments. */
    private fun signatureOf(value: ResourceValue): Map<Int, Char> = when (value) {
        is ResourceValue.Text -> FormatArgs.signature(value.text)
        is ResourceValue.Plural -> value.forms.values.map(FormatArgs::signature).fold(emptyMap()) { acc, s -> acc + s }
        is ResourceValue.StringArray -> emptyMap()
    }.mapValues { FormatArgs.kind(it.value) }

    private fun describeMismatch(reference: Map<Int, Char>, actual: Map<Int, Char>): String? {
        val missing = reference.keys - actual.keys
        val extra = actual.keys - reference.keys
        val differentKind = reference.keys.intersect(actual.keys).filter {
            val a = reference.getValue(it)
            val b = actual.getValue(it)
            a != b && a != 's' && b != 's'
        }
        if (missing.isEmpty() && extra.isEmpty() && differentKind.isEmpty()) return null
        return buildList {
            if (missing.isNotEmpty()) add("missing argument(s) ${missing.sorted().joinToString { "#$it" }}")
            if (extra.isNotEmpty()) add("unexpected argument(s) ${extra.sorted().joinToString { "#$it" }}")
            differentKind.sorted().forEach { add("argument #$it has a different type") }
        }.joinToString("; ")
    }

    /**
     * Two entries that end up as the same resource in one module (same name, or names that only differ by `.` vs
     * `_` and therefore produce the same accessor) would break the build of that module.
     */
    private fun checkNamesWithinModules(catalog: Catalog, problems: MutableList<CatalogProblem>) {
        catalog.modules.forEach { module ->
            catalog.entries.values.filter { module in it.modules }
                .groupBy { it.type to it.name.replace('.', '_') }
                .filterValues { it.size > 1 }
                .forEach { (_, conflicting) ->
                    val ids = conflicting.map { it.id }.sorted()
                    ids.forEach { id ->
                        problems += problem(
                            ERROR, Codes.NAME_CONFLICT_IN_MODULE, id,
                            "${ids.joinToString { "'$it'" }} generate the same resource '${conflicting.first().name}' in module '$module'; merge or rename them",
                            listOf(module),
                        )
                    }
                }
        }
    }

    /**
     * The same resource name with different texts in different modules (e.g. `:auth/save` = "Speichern" and
     * `:task/save` = "Sichern") builds fine but is usually unintended, so it is reported as a warning until it is
     * resolved (merged, renamed or marked `resolution: separate`). Generation is not blocked: every variant is its
     * own entry, so the generated XML keeps exactly the current texts. Entries with the same name and identical
     * content are reported as mergeable.
     */
    private fun checkNameClashes(catalog: Catalog, problems: MutableList<CatalogProblem>) {
        catalog.entries.values.groupBy { it.type to it.name }
            .filterValues { group -> group.size > 1 }
            .forEach { (typeAndName, group) ->
                val name = typeAndName.second
                val ids = group.map { it.id }.sorted()
                val modules = group.flatMap { it.modules }.distinct().sorted()
                val identical = group.map { it.values to it.translatable }.distinct().size == 1
                when {
                    identical -> ids.forEach { id ->
                        problems += problem(
                            WARNING, Codes.MERGEABLE, id,
                            "${ids.joinToString { "'$it'" }} have the same name '$name' and identical values; they can be merged into one shared entry",
                        )
                    }
                    group.all { it.resolution == ClashResolution.SEPARATE } -> Unit
                    else -> group.forEach { entry ->
                        problems += problem(
                            WARNING, Codes.NAME_CLASH, entry.id,
                            "Resource '$name' has different values in ${ids.joinToString { "'$it'" }} (modules ${modules.joinToString()}). " +
                                "Merge them, rename one, or mark them 'resolution: separate'.",
                            entry.modules,
                        )
                    }
                }
            }
    }

    private fun checkLocalesPerPlatform(catalog: Catalog, context: ValidationContext, problems: MutableList<CatalogProblem>) {
        val platforms = context.modulePlatforms ?: return
        val composeModules = catalog.modules.filter { platforms[it] == ResourcePlatform.COMPOSE }
        if (composeModules.isEmpty()) return
        catalog.locales.filter { it != catalog.defaultLocale && ResourcePlatform.COMPOSE.valuesFolder(it, isDefault = false) == null }
            .forEach { locale ->
                problems += CatalogProblem(
                    fileNames.baseFileName, null,
                    "Locale '$locale' cannot be expressed as a Compose Multiplatform resource qualifier (the language must have 2 or 3 letters); it is skipped for ${composeModules.joinToString()}, which show the default text instead",
                    WARNING, code = Codes.UNSUPPORTED_LOCALE,
                )
            }
        checkRegionsWithoutLanguage(catalog, composeModules, problems)
    }

    /**
     * Compose Multiplatform resolves a locale as exact language (+ script) + region, else the same language (+ script)
     * without region, else the unqualified default values. It never falls back from one region to another and never
     * crosses scripts (`filterByLocales` / `filterByLocale` in
     * https://github.com/JetBrains/compose-multiplatform/blob/master/components/resources/library/src/commonMain/kotlin/org/jetbrains/compose/resources/ResourceEnvironment.kt).
     * A region locale (`de-DE`, `zh-Hant-TW`) without a region-less parent (`de`; `zh-Hant` or `zh`) therefore gives
     * other regions (`de-AT`, `zh-Hant-HK`) the default texts. No warning when the language equals the default
     * locale's language: the default values already are it.
     */
    private fun checkRegionsWithoutLanguage(catalog: Catalog, composeModules: List<ModulePath>, problems: MutableList<CatalogProblem>) {
        val tags = catalog.locales.map { it.value }.toSet()
        catalog.locales
            .filter { it != catalog.defaultLocale && hasRegion(it) }
            .filter { ResourcePlatform.COMPOSE.valuesFolder(it, isDefault = false) != null }
            .filter { it.language != catalog.defaultLocale.language && fallbackParents(it).none { parent -> parent in tags } }
            .forEach { locale ->
                val parents = fallbackParents(locale)
                problems += CatalogProblem(
                    fileNames.baseFileName, null,
                    "Locale '$locale' has a region but the catalog has no plain '${parents.joinToString("' or '")}'. Compose " +
                        "Multiplatform does not fall back between regions, so other '${parents.first()}' regions show the default " +
                        "text in ${composeModules.joinToString()}. Add the locale '${parents.first()}'.",
                    WARNING, code = Codes.REGION_WITHOUT_LANGUAGE,
                )
            }
    }

    /** `true` if [locale] ends with a region subtag (two letters or three digits), e.g. `de-DE`, `zh-Hant-TW`, `es-419`. */
    private fun hasRegion(locale: LocaleTag): Boolean {
        val parts = locale.value.split('-')
        val last = parts.last()
        return parts.size > 1 && (last.length == 2 || (last.length == 3 && last.all(Char::isDigit)))
    }

    /**
     * Region-less locales Compose falls back to for [locale] (which has a region), most specific first: `zh-Hant` and
     * `zh` for `zh-Hant-TW`, `de` for `de-DE`.
     */
    private fun fallbackParents(locale: LocaleTag): List<String> {
        val parts = locale.value.split('-').dropLast(1)
        return if (parts.size == 2) listOf(parts.joinToString("-"), parts[0]) else listOf(parts[0])
    }

    /**
     * Recommends switching the on-disk layout when the split threshold says the other layout fits better. The layout
     * is never switched automatically (that would produce unexpected diffs), so the warning names the Gradle task that
     * does it:
     * - stored inline (with `layout: inline` or `auto`) and above the threshold → `split-recommended`;
     * - stored split with `layout: auto` and within the threshold → `merge-recommended`. An explicit `layout: split`
     *   is a deliberate choice and gets no recommendation.
     */
    private fun checkSplit(catalog: Catalog, context: ValidationContext, problems: MutableList<CatalogProblem>) {
        val mode = catalog.settings.layout
        val threshold = catalog.settings.splitThreshold
        val exceeded = threshold.isExceededBy(catalog)
        val size = "The catalog has ${catalog.entries.size} keys and ${catalog.locales.size} locales " +
            "(split threshold: at most ${threshold.maxEntries} keys and ${threshold.maxLocales} locales per file)"
        when {
            context.layout == CatalogLayout.INLINE && mode != LayoutMode.SPLIT && exceeded -> problems += CatalogProblem(
                fileNames.baseFileName, null,
                "$size; one file per locale is recommended. Run './gradlew $SPLIT_TASK' to split it",
                WARNING, code = Codes.SPLIT_RECOMMENDED,
            )
            context.layout == CatalogLayout.SPLIT && mode == LayoutMode.AUTO && !exceeded -> problems += CatalogProblem(
                fileNames.baseFileName, null,
                "$size; a single file is recommended. Run './gradlew $MERGE_TASK' to merge the locale files",
                WARNING, code = Codes.MERGE_RECOMMENDED,
            )
        }
    }

    private fun problem(
        severity: CatalogProblem.Severity,
        code: String,
        id: String,
        message: String,
        modules: List<ModulePath>? = null,
    ) = CatalogProblem(fileNames.baseFileName, null, message, severity, id, code, modules.orEmpty())

    private fun ResourceValue.texts(): List<String> = when (this) {
        is ResourceValue.Text -> listOf(text)
        is ResourceValue.Plural -> forms.values.toList()
        is ResourceValue.StringArray -> items
    }
}
