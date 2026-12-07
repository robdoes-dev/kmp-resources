package dev.robdoes.kmpresources.core.validate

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
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogProblem.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatalogValidatorTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")
    private val ru = LocaleTag.parse("ru")
    private val app = ModulePath.parse(":app")
    private val validator = CatalogValidator()

    private fun text(key: String, vararg values: Pair<LocaleTag, String>, modules: List<ModulePath> = listOf(app), translatable: Boolean = true) =
        CatalogEntry(key, ResourceType.STRING, modules, values.associate { it.first to ResourceValue.Text(it.second) }, translatable = translatable)

    private fun catalog(vararg entries: CatalogEntry, locales: List<LocaleTag> = listOf(en, de)) =
        Catalog(en, locales, entries.associateBy { it.id }.toSortedMap())

    private fun codes(catalog: Catalog, context: ValidationContext = ValidationContext()) =
        validator.validate(catalog, context).map { it.key to it.code }.toSet()

    @Test
    fun `clean catalog has no problems`() {
        assertEquals(emptyList(), validator.validate(catalog(text("save", en to "Save %1\$s", de to "%1\$s speichern"))))
    }

    @Test
    fun `reports missing default values, translations and modules`() {
        val result = codes(
            catalog(
                text("no_default", de to "Nur Deutsch"),
                text("untranslated", en to "Only English"),
                text("brand", en to "Momentum", de to "Momentum", translatable = false),
                text("unassigned", en to "x", de to "x", modules = emptyList()),
            ),
        )
        assertEquals(
            setOf(
                "no_default" to Codes.MISSING_DEFAULT,
                "untranslated" to Codes.MISSING_TRANSLATION,
                "brand" to Codes.NON_TRANSLATABLE_TRANSLATED,
                "unassigned" to Codes.NO_MODULES,
            ),
            result,
        )
    }

    @Test
    fun `format argument mismatches are errors, string conversions are compatible`() {
        val problems = validator.validate(
            catalog(
                text("count", en to "%1\$d items", de to "%1\$s Elemente"),
                text("missing", en to "Hi %1\$s, you have %2\$d", de to "Hallo %1\$s"),
                text("typed", en to "%.2f km", de to "%d km"),
                text("literal", en to "100%% sure", de to "100%% sicher"),
            ),
        )
        assertEquals(setOf("missing", "typed"), problems.filter { it.code == Codes.FORMAT_MISMATCH }.map { it.key }.toSet())
        assertTrue(problems.all { it.code != Codes.FORMAT_MISMATCH || it.severity == Severity.ERROR })
        assertTrue(problems.single { it.key == "missing" }.message.contains("missing argument(s) #2"))
    }

    @Test
    fun `plural checks use CLDR categories`() {
        val plural = CatalogEntry(
            "days", ResourceType.PLURAL, listOf(app),
            mapOf(
                en to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d day", PluralCategory.OTHER to "%d days")),
                ru to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d день", PluralCategory.OTHER to "%d дней")),
                de to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Tag")),
            ),
        )
        val problems = validator.validate(catalog(plural, locales = listOf(en, de, ru)))
        assertTrue(problems.any { it.code == Codes.PLURAL_OTHER_MISSING && "de-DE" in it.message && it.severity == Severity.ERROR })
        assertTrue(problems.any { it.code == Codes.PLURAL_CATEGORY_MISSING && "'few', 'many'" in it.message })
    }

    @Test
    fun `accessor collisions, unknown modules and compose-incompatible locales`() {
        // A five-letter language subtag is valid BCP 47 but Compose only accepts two or three letters.
        val zh = LocaleTag.parse("abcde")
        val result = codes(
            catalog(
                text("a.b", en to "x", de to "x", zh to "x"),
                text("a_b", en to "y", de to "y", zh to "y"),
                text("other", en to "z", de to "z", zh to "z", modules = listOf(ModulePath.parse(":missing"))),
                locales = listOf(en, de, zh),
            ),
            ValidationContext(modulePlatforms = mapOf(app to ResourcePlatform.COMPOSE)),
        )
        assertTrue("a.b" to Codes.NAME_CONFLICT_IN_MODULE in result, result.toString())
        assertTrue("a_b" to Codes.NAME_CONFLICT_IN_MODULE in result)
        assertTrue("other" to Codes.UNKNOWN_MODULE in result)
        assertTrue(null to Codes.UNSUPPORTED_LOCALE in result)
    }

    @Test
    fun `script and numeric region locales are expressible in compose`() {
        val composeOnly = ValidationContext(modulePlatforms = mapOf(app to ResourcePlatform.COMPOSE))
        val tags = listOf("zh-Hant-TW", "zh-Hant", "sr-Latn", "es-419").map(LocaleTag::parse)
        val problems = validator.validate(catalog(text("a", en to "x"), locales = listOf(en) + tags), composeOnly)
        assertTrue(problems.none { it.code == Codes.UNSUPPORTED_LOCALE }, problems.toString())
    }

    @Test
    fun `region without region-less parent is reported per script`() {
        val composeOnly = ValidationContext(modulePlatforms = mapOf(app to ResourcePlatform.COMPOSE))
        fun regionWarnings(vararg tags: String) =
            validator.validate(catalog(text("a", en to "x"), locales = listOf(en) + tags.map(LocaleTag::parse)), composeOnly)
                .filter { it.code == Codes.REGION_WITHOUT_LANGUAGE }
                .map { it.message }

        val zhTw = regionWarnings("zh-Hant-TW").single()
        assertTrue("Locale 'zh-Hant-TW' has a region but the catalog has no plain 'zh-Hant' or 'zh'" in zhTw, zhTw)
        assertTrue("Add the locale 'zh-Hant'." in zhTw, zhTw)
        // Compose falls back from zh-Hant-HK to zh-Hant, or to zh without script (ResourceEnvironment.filterByLocale).
        assertEquals(emptyList(), regionWarnings("zh-Hant-TW", "zh-Hant"))
        assertEquals(emptyList(), regionWarnings("zh-Hant-TW", "zh"))
        // A script without region is no region locale.
        assertEquals(emptyList(), regionWarnings("sr-Latn"))
        assertTrue("no plain 'es'" in regionWarnings("es-419").single())
        assertEquals(emptyList(), regionWarnings("es-419", "es"))
        assertTrue("no plain 'de'." in regionWarnings("de-AT").single())
    }

    @Test
    fun `same name with different values in different modules is a clash scoped to those modules`() {
        val auth = ModulePath.parse(":auth")
        val task = ModulePath.parse(":task")
        val authSave = CatalogEntry(":auth/save", ResourceType.STRING, listOf(auth), mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern")))
        val taskSave = CatalogEntry(":task/save", ResourceType.STRING, listOf(task), mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Sichern")))

        val clash = validator.validate(catalog(authSave, taskSave))
        assertEquals(listOf(":auth/save", ":task/save"), clash.filter { it.code == Codes.NAME_CLASH }.mapNotNull { it.key }.sorted())
        assertTrue(clash.all { it.code != Codes.NAME_CLASH || it.severity == Severity.WARNING }, "a clash never blocks generation")
        assertEquals(listOf(listOf(auth), listOf(task)), clash.filter { it.code == Codes.NAME_CLASH }.sortedBy { it.key }.map { it.modules })

        val separate = validator.validate(
            catalog(
                authSave.copy(resolution = dev.robdoes.kmpresources.core.model.ClashResolution.SEPARATE),
                taskSave.copy(resolution = dev.robdoes.kmpresources.core.model.ClashResolution.SEPARATE),
            ),
        )
        assertEquals(emptyList(), separate)

        val identical = validator.validate(catalog(authSave, taskSave.copy(values = authSave.values)))
        assertEquals(setOf(Codes.MERGEABLE), identical.map { it.code }.toSet())
    }

    @Test
    fun `entry problems are scoped to the entry modules`() {
        val problem = validator.validate(catalog(text("untranslated", en to "x"))).single()
        assertEquals(listOf(app), problem.modules)
    }

    @Test
    fun `warns about literal backslash quotes`() {
        val problems = validator.validate(catalog(text("dont", en to "Don\\'t", de to "Nicht")))
        assertEquals(listOf(Codes.LITERAL_ESCAPE), problems.map { it.code })
        assertEquals(emptyList(), validator.validate(catalog(text("ok", en to "Don't say \"no\"", de to "x"))))
    }

    /** Two entries, two locales, so `maxEntries = 1` is exceeded and the defaults are not. */
    private fun twoEntries(layout: LayoutMode, threshold: SplitThreshold) =
        catalog(text("a", en to "a", de to "a"), text("b", en to "b", de to "b"))
            .copy(settings = CatalogSettings(layout = layout, splitThreshold = threshold))

    private fun layoutCodes(catalog: Catalog, stored: CatalogLayout) =
        validator.validate(catalog, ValidationContext(layout = stored)).map { it.code }

    @Test
    fun `recommends splitting an inline catalog above the threshold for explicit inline and auto`() {
        val above = SplitThreshold(maxEntries = 1)
        assertEquals(listOf(Codes.SPLIT_RECOMMENDED), layoutCodes(twoEntries(LayoutMode.INLINE, above), CatalogLayout.INLINE))
        // `auto` used to split by itself and got no warning; now the layout stays and the warning names the task.
        val problem = validator.validate(twoEntries(LayoutMode.AUTO, above), ValidationContext(layout = CatalogLayout.INLINE)).single()
        assertEquals(Codes.SPLIT_RECOMMENDED, problem.code)
        assertEquals(Severity.WARNING, problem.severity)
        assertTrue("./gradlew kmpResourcesSplit" in problem.message, problem.message)
        // Already split, or explicitly split: nothing to recommend.
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.AUTO, above), CatalogLayout.SPLIT))
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.SPLIT, above), CatalogLayout.SPLIT))
    }

    @Test
    fun `recommends merging a split auto catalog within the threshold`() {
        val within = SplitThreshold(maxEntries = 2, maxLocales = 2)
        val problem = validator.validate(twoEntries(LayoutMode.AUTO, within), ValidationContext(layout = CatalogLayout.SPLIT)).single()
        assertEquals(Codes.MERGE_RECOMMENDED, problem.code)
        assertEquals(Severity.WARNING, problem.severity)
        assertTrue("./gradlew kmpResourcesMerge" in problem.message, problem.message)
        // An explicit `layout: split` is a deliberate choice; an inline catalog within the threshold is fine.
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.SPLIT, within), CatalogLayout.SPLIT))
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.AUTO, within), CatalogLayout.INLINE))
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.INLINE, within), CatalogLayout.INLINE))
    }

    @Test
    fun `layout recommendations use at most semantics for entries and locales`() {
        // Exactly at the limit still fits one file: no split recommendation, but a merge recommendation when split.
        val atLimit = SplitThreshold(maxEntries = 2, maxLocales = 2)
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.AUTO, atLimit), CatalogLayout.INLINE))
        assertEquals(listOf(Codes.MERGE_RECOMMENDED), layoutCodes(twoEntries(LayoutMode.AUTO, atLimit), CatalogLayout.SPLIT))
        // One entry over the limit.
        assertEquals(listOf(Codes.SPLIT_RECOMMENDED), layoutCodes(twoEntries(LayoutMode.AUTO, SplitThreshold(maxEntries = 1, maxLocales = 2)), CatalogLayout.INLINE))
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.AUTO, SplitThreshold(maxEntries = 1, maxLocales = 2)), CatalogLayout.SPLIT))
        // One locale over the limit.
        assertEquals(listOf(Codes.SPLIT_RECOMMENDED), layoutCodes(twoEntries(LayoutMode.AUTO, SplitThreshold(maxEntries = 2, maxLocales = 1)), CatalogLayout.INLINE))
        assertEquals(emptyList(), layoutCodes(twoEntries(LayoutMode.AUTO, SplitThreshold(maxEntries = 2, maxLocales = 1)), CatalogLayout.SPLIT))
    }

    @Test
    fun `detects renames with identical content`() {
        val before = catalog(text("generic_button_save", en to "Save", de to "Speichern"), text("x", en to "x", de to "x"))
        val after = catalog(text("generic_button_save_description", en to "Save", de to "Speichern"), text("x", en to "x", de to "x"))
        assertEquals(listOf("generic_button_save" to "generic_button_save_description"), validator.detectRenames(before, after))

        val changed = catalog(text("generic_button_save_description", en to "Save!", de to "Speichern"))
        assertEquals(emptyList(), validator.detectRenames(before, changed))
    }
}

class FormatArgsTest {

    @Test
    fun `parses positional, implicit and literal placeholders`() {
        assertEquals(2, FormatArgs.requiredArgumentCount("%1\$s and %2\$d"))
        assertEquals(2, FormatArgs.requiredArgumentCount("%s and %d"))
        assertEquals(0, FormatArgs.requiredArgumentCount("100%% done%n"))
        assertEquals(3, FormatArgs.requiredArgumentCount("%3\$s first"))
        assertEquals(mapOf(1 to 'f'), FormatArgs.signature("%.2f km"))
    }

    @Test
    fun `percent signs in running text are not placeholders`() {
        assertEquals(0, FormatArgs.requiredArgumentCount("Fokuskapazität auf 100 % zurück"))
        assertEquals(0, FormatArgs.requiredArgumentCount("50 % der Zeit"))
        assertEquals(0, FormatArgs.requiredArgumentCount("100%ig sicher"))
        assertEquals(1, FormatArgs.requiredArgumentCount("%1\$d %% erledigt"))
        assertEquals(0, FormatArgs.requiredArgumentCount("Progress: 50%%s"))
        assertEquals(1, FormatArgs.requiredArgumentCount("Progress %%s is %d"))
    }

    @Test
    fun `android counts every java formatter specifier`() {
        assertEquals(1, FormatArgs.requiredArgumentCount("Total: %1\$.2f €", ResourcePlatform.ANDROID))
        assertEquals(3, FormatArgs.requiredArgumentCount("%3\$s %1\$d %2\$s", ResourcePlatform.ANDROID))
        assertEquals(emptyList(), FormatArgs.unsupportedSpecifiers("%.2f %s %%", ResourcePlatform.ANDROID))
    }

    @Test
    fun `compose counts only positional s and d`() {
        assertEquals(2, FormatArgs.requiredArgumentCount("Hi %1\$s, you have %2\$d tasks", ResourcePlatform.COMPOSE))
        assertEquals(0, FormatArgs.requiredArgumentCount("Hello %s, %d, %.2f, %1\$.2f, 100%%", ResourcePlatform.COMPOSE))
        assertEquals(
            listOf("%s", "%d", "%.2f", "%1\$.2f", "%%"),
            FormatArgs.unsupportedSpecifiers("Hello %s, %d, %.2f, %1\$.2f, 100%% and %1\$s", ResourcePlatform.COMPOSE),
        )
        assertEquals(emptyList(), FormatArgs.unsupportedSpecifiers("50 % done", ResourcePlatform.COMPOSE))
    }
}
