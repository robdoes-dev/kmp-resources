package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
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
        val zh = LocaleTag.parse("zh-Hant-TW")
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

    @Test
    fun `recommends splitting only for explicit inline layout`() {
        val settings = dev.robdoes.kmpresources.core.model.CatalogSettings(
            layout = dev.robdoes.kmpresources.core.model.LayoutMode.INLINE,
            splitThreshold = dev.robdoes.kmpresources.core.model.SplitThreshold(maxEntries = 1),
        )
        val big = catalog(text("a", en to "a", de to "a"), text("b", en to "b", de to "b")).copy(settings = settings)
        assertEquals(listOf(Codes.SPLIT_RECOMMENDED), validator.validate(big).map { it.code })

        val auto = big.copy(settings = settings.copy(layout = dev.robdoes.kmpresources.core.model.LayoutMode.AUTO))
        assertEquals(emptyList(), validator.validate(auto), "auto splits by itself")
        assertEquals(dev.robdoes.kmpresources.core.yaml.CatalogLayout.SPLIT, dev.robdoes.kmpresources.core.yaml.CatalogLayout.of(auto))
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
