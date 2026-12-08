package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.ignore.IgnoredResources
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.CatalogSettings
import dev.robdoes.kmpresources.core.model.LayoutMode
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.model.SplitThreshold
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.core.yaml.CatalogProblem.Severity
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins the severity column of the problem table in docs/catalog/validation.md:27-47 ("Catalog problems"): every
 * documented code is triggered once and must be reported with exactly the documented severity. The list of codes is
 * read from the documentation file, so a new row in the docs needs a scenario here.
 *
 * The scenarios are built from the "Meaning" column of the table, not from the validator's implementation.
 */
class ValidationSeverityTableTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val deDE = LocaleTag.parse("de-DE")
    private val pl = LocaleTag.parse("pl")
    private val app = ModulePath.parse(":app")
    private val auth = ModulePath.parse(":auth")
    private val task = ModulePath.parse(":task")
    private val validator = CatalogValidator()

    private val androidApp = ValidationContext(modulePlatforms = mapOf(app to ResourcePlatform.ANDROID))
    private val composeApp = ValidationContext(modulePlatforms = mapOf(app to ResourcePlatform.COMPOSE))

    private fun text(id: String, vararg values: Pair<LocaleTag, String>, modules: List<ModulePath> = listOf(app), translatable: Boolean = true) =
        CatalogEntry(id, ResourceType.STRING, modules, values.associate { it.first to ResourceValue.Text(it.second) }, translatable = translatable)

    private fun plural(id: String, vararg values: Pair<LocaleTag, Map<PluralCategory, String>>) =
        CatalogEntry(id, ResourceType.PLURAL, listOf(app), values.associate { it.first to ResourceValue.Plural(it.second) })

    private fun array(id: String, vararg values: Pair<LocaleTag, List<String>>) =
        CatalogEntry(id, ResourceType.ARRAY, listOf(app), values.associate { it.first to ResourceValue.StringArray(it.second) })

    private fun catalog(vararg entries: CatalogEntry, locales: List<LocaleTag> = listOf(en, de), settings: CatalogSettings = CatalogSettings()) =
        Catalog(en, locales, entries.associateBy { it.id }.toSortedMap(), settings = settings)

    /** One row of the documented table: the code, its documented severity and a catalog that triggers it. */
    private class Row(val code: String, val severity: Severity, val problems: () -> List<CatalogProblem>)

    private val rows: List<Row> = listOf(
        // validation.md:29 "missing-default-value | error | The entry has no value for the default locale"
        Row("missing-default-value", Severity.ERROR) { validator.validate(catalog(text("a", de to "Nur Deutsch"))) },
        // validation.md:30 "format-argument-mismatch | error | A translation uses other format arguments"
        Row("format-argument-mismatch", Severity.ERROR) {
            validator.validate(catalog(text("a", en to "Hi %1\$s, %2\$d left", de to "Hallo %1\$s")))
        },
        // validation.md:31 "plural-other-missing | error | A plural value has no `other` form"
        Row("plural-other-missing", Severity.ERROR) {
            validator.validate(catalog(plural("a", en to mapOf(PluralCategory.ONE to "One"), de to mapOf(PluralCategory.ONE to "Eins", PluralCategory.OTHER to "Viele"))))
        },
        // validation.md:32 "name-conflict-in-module | error | ... same name, or names that only differ by `.` vs `_`"
        Row("name-conflict-in-module", Severity.ERROR) {
            validator.validate(catalog(text("a.b", en to "x", de to "x"), text("a_b", en to "y", de to "y")))
        },
        // validation.md:33 "duplicate-with-ignored-file | error | An entry is generated into a module and locale that
        // already define the same resource in a file excluded by .kmpresourcesignore"
        Row("duplicate-with-ignored-file", Severity.ERROR) {
            val ignored = IgnoredResources.read(
                app, ResourcePlatform.ANDROID, "values", "app/src/main/res/values/legacy.xml", "legacy.xml",
                """<resources><string name="a">Legacy</string></resources>""",
            )
            IgnoredResources.conflicts(catalog(text("a", en to "x", de to "x")), ignored, "kmp-resources.yml")
        },
        // validation.md:34 "missing-translation | warning | A translatable entry has no value for a locale"
        Row("missing-translation", Severity.WARNING) { validator.validate(catalog(text("a", en to "Only English"))) },
        // validation.md:35 "plural-category-missing | warning | ... e.g. few/many for Polish"
        Row("plural-category-missing", Severity.WARNING) {
            validator.validate(
                catalog(
                    plural("a", en to mapOf(PluralCategory.ONE to "%d file", PluralCategory.OTHER to "%d files"), pl to mapOf(PluralCategory.ONE to "%d plik", PluralCategory.OTHER to "%d plików")),
                    locales = listOf(en, pl),
                ),
            )
        },
        // validation.md:36 "array-size-mismatch | warning | An array has a different number of items in a translation"
        Row("array-size-mismatch", Severity.WARNING) {
            validator.validate(catalog(array("a", en to listOf("Low", "High"), de to listOf("Niedrig"))))
        },
        // validation.md:37 "no-modules | warning | The entry is not assigned to any module"
        Row("no-modules", Severity.WARNING) { validator.validate(catalog(text("a", en to "x", de to "x", modules = emptyList()))) },
        // validation.md:38 "name-clash | warning | The same name with different texts in different modules"
        Row("name-clash", Severity.WARNING) {
            validator.validate(
                catalog(
                    text(":auth/save", en to "Save", de to "Speichern", modules = listOf(auth)),
                    text(":task/save", en to "Save", de to "Sichern", modules = listOf(task)),
                ),
            )
        },
        // validation.md:39 "mergeable-entries | warning | The same name with identical content in several entries"
        Row("mergeable-entries", Severity.WARNING) {
            validator.validate(
                catalog(
                    text(":auth/save", en to "Save", de to "Speichern", modules = listOf(auth)),
                    text(":task/save", en to "Save", de to "Speichern", modules = listOf(task)),
                ),
            )
        },
        // validation.md:40 "non-translatable-has-translations | warning | translatable: false, but translations exist"
        Row("non-translatable-has-translations", Severity.WARNING) {
            validator.validate(catalog(text("a", en to "Momentum", de to "Momentum", translatable = false)))
        },
        // validation.md:41 "literal-escape | warning | A text contains \' or \""
        Row("literal-escape", Severity.WARNING) { validator.validate(catalog(text("a", en to "Don\\'t", de to "Nicht"))) },
        // validation.md:42 "unknown-module | error | IDE only. The entry targets a module the IDE does not know"
        Row("unknown-module", Severity.ERROR) {
            validator.validate(catalog(text("a", en to "x", de to "x", modules = listOf(ModulePath.parse(":gone")))), androidApp)
        },
        // validation.md:43 "unsupported-locale | warning | ... Compose accepts only two- or three-letter language subtags"
        Row("unsupported-locale", Severity.WARNING) {
            val long = LocaleTag.parse("abcde")
            validator.validate(catalog(text("a", en to "x", long to "y"), locales = listOf(en, long)), composeApp)
        },
        // validation.md:44 "compose-unsupported-placeholder | warning | ... %s, %d, %.2f, %1$.2f and %% are shown literally"
        Row("compose-unsupported-placeholder", Severity.WARNING) {
            validator.validate(catalog(text("a", en to "Hello %s", de to "Hallo %s")), composeApp)
        },
        // validation.md:45 "region-without-base-language | warning | A Compose Multiplatform module exists and a locale
        // has a region (de-DE) but the catalog has no locale without that region (de)"
        Row("region-without-base-language", Severity.WARNING) {
            validator.validate(catalog(text("a", en to "x", deDE to "y"), locales = listOf(en, deDE)), composeApp)
        },
        // validation.md:46 "split-recommended | warning | The catalog is stored in one file (layout: inline or auto) and
        // exceeds the split threshold."
        Row("split-recommended", Severity.WARNING) {
            val inline = CatalogSettings(layout = LayoutMode.INLINE, splitThreshold = SplitThreshold(maxEntries = 1))
            validator.validate(catalog(text("a", en to "a", de to "a"), text("b", en to "b", de to "b"), settings = inline))
        },
        // validation.md:47 "merge-recommended | warning | The catalog is stored in one file per locale with layout: auto
        // and fits the split threshold again."
        Row("merge-recommended", Severity.WARNING) {
            val auto = CatalogSettings(layout = LayoutMode.AUTO)
            validator.validate(catalog(text("a", en to "a", de to "a"), settings = auto), ValidationContext(layout = CatalogLayout.SPLIT))
        },
    )

    /**
     * The codes of the "Catalog problems" table, read from docs/catalog/validation.md itself, so a row added to the
     * docs without a scenario here fails the test. Gradle runs the tests in the module directory, so the docs are one
     * level up.
     */
    private fun documentedCodes(): List<String> {
        val doc = File("../docs/catalog/validation.md")
        assertTrue(doc.isFile, "docs not found at ${doc.absolutePath}")
        val section = doc.readLines()
            .dropWhile { it.trim() != "## Catalog problems" }
            .drop(1)
            .takeWhile { !it.startsWith("#") }
        return section.mapNotNull { Regex("""^\|\s*`([a-z-]+)`\s*\|""").find(it)?.groupValues?.get(1) }
    }

    @Test
    fun `the table covers every documented code exactly once`() {
        val documented = documentedCodes()
        // Guard against a parser that silently finds nothing: validation.md:27-47 lists 19 codes.
        assertEquals(19, documented.size, "codes read from validation.md: $documented")
        assertEquals(documented, rows.map { it.code })
    }

    @Test
    fun `every documented code is reported with its documented severity`() {
        val failures = rows.mapNotNull { row ->
            val problems = row.problems()
            val matching = problems.filter { it.code == row.code }
            when {
                matching.isEmpty() -> "${row.code}: not reported at all (got ${problems.map { it.code }})"
                matching.any { it.severity != row.severity } ->
                    "${row.code}: documented as ${row.severity}, reported as ${matching.map { it.severity }.distinct()}"
                else -> null
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    // validation.md:36 – an array with the same number of items is not reported (counter-check for the row above).
    @Test
    fun `arrays with the same size are not reported`() {
        val problems = validator.validate(catalog(array("a", en to listOf("Low", "High"), de to listOf("Niedrig", "Hoch"))))
        assertEquals(emptyList(), problems.filter { it.code == "array-size-mismatch" })
    }

    // validation.md:30 "Plural forms are compared as a union, because a form may legitimately omit an argument."
    @Test
    fun `plural forms that omit an argument in one form are compatible as a union`() {
        val problems = validator.validate(
            catalog(
                plural(
                    "files",
                    en to mapOf(PluralCategory.ONE to "One file", PluralCategory.OTHER to "%d files"),
                    de to mapOf(PluralCategory.ONE to "%d Datei", PluralCategory.OTHER to "%d Dateien"),
                ),
            ),
        )
        assertEquals(emptyList(), problems.filter { it.code == "format-argument-mismatch" }, problems.toString())
    }

    // validation.md:30, counter-check: if no form of the translation uses the argument, the union differs.
    @Test
    fun `plural translations whose union lacks an argument are a mismatch`() {
        val problems = validator.validate(
            catalog(
                plural(
                    "files",
                    en to mapOf(PluralCategory.ONE to "One file", PluralCategory.OTHER to "%d files"),
                    de to mapOf(PluralCategory.ONE to "Eine Datei", PluralCategory.OTHER to "Dateien"),
                ),
            ),
        )
        val mismatch = problems.filter { it.code == "format-argument-mismatch" }
        assertEquals(listOf("files"), mismatch.map { it.key }, problems.toString())
        assertEquals(Severity.ERROR, mismatch.single().severity)
    }
}
