package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.core.yaml.CatalogProblem.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins validator rules that follow from how Compose Multiplatform resolves strings at runtime, as opposed to
 * Android: the rows `compose-unsupported-placeholder` and `region-without-base-language` of docs/catalog/validation.md
 * ("Catalog problems"). The placeholder tests require exactly the documented code as a warning, so an unrelated
 * problem for the same entry cannot make them pass.
 */
class ComposePlatformRulesTest {

    private val enUs = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val deDe = LocaleTag.parse("de-DE")
    private val compose = ModulePath.parse(":shared")
    private val android = ModulePath.parse(":app")
    private val validator = CatalogValidator()

    private val composeOnly = ValidationContext(modulePlatforms = mapOf(compose to ResourcePlatform.COMPOSE, android to ResourcePlatform.ANDROID))
    private val bothPlatforms = composeOnly

    /** String entry whose text is identical in every given locale, so no translation or format-mismatch problem arises. */
    private fun text(key: String, value: String, module: ModulePath, locales: List<LocaleTag> = listOf(enUs, de)) =
        CatalogEntry(key, ResourceType.STRING, listOf(module), locales.associateWith { ResourceValue.Text(value) })

    private fun plural(key: String, one: String, other: String, module: ModulePath, locales: List<LocaleTag> = listOf(enUs, de)) =
        CatalogEntry(
            key, ResourceType.PLURAL, listOf(module),
            locales.associateWith { ResourceValue.Plural(mapOf(PluralCategory.ONE to one, PluralCategory.OTHER to other)) },
        )

    private fun array(key: String, items: List<String>, module: ModulePath, locales: List<LocaleTag> = listOf(enUs, de)) =
        CatalogEntry(key, ResourceType.ARRAY, listOf(module), locales.associateWith { ResourceValue.StringArray(items) })

    private fun catalog(vararg entries: CatalogEntry, locales: List<LocaleTag> = listOf(enUs, de)) =
        Catalog(enUs, locales, entries.associateBy { it.id }.toSortedMap())

    private fun List<CatalogProblem>.forKey(key: String) = filter { it.key == key }

    /** The documented `compose-unsupported-placeholder` warnings (validation.md:44) for [key]. */
    private fun List<CatalogProblem>.placeholderWarnings(key: String) =
        forKey(key).filter { it.code == "compose-unsupported-placeholder" && it.severity == Severity.WARNING }

    // ---------------------------------------------------------------------------------------------------------
    // Placeholders
    // ---------------------------------------------------------------------------------------------------------

    /** Texts that Compose shows literally because they are not of the form `%<n>$s` / `%<n>$d`. */
    private val composeUnsupported = listOf(
        "Hello %s",
        "%d items",
        "%.2f km",
        "%1\$.2f km",
        "%1\$f km",
        "100%% sure",
    )

    @Test
    fun `compose module warns about every placeholder compose does not replace`() {
        // F1: Compose replaces only %<n>$s and %<n>$d (regex %(\d+)\$[ds] in replaceWithArgs); %s, %d, %.2f,
        // %1$.2f, %1$f and even %% stay literally in the UI.
        composeUnsupported.forEachIndexed { index, value ->
            val key = "entry_$index"
            val problems = validator.validate(catalog(text(key, value, compose)), composeOnly)
            assertEquals(
                1,
                problems.placeholderWarnings(key).size,
                "expected one compose-unsupported-placeholder warning for '$value' in a Compose module, got $problems",
            )
        }
    }

    @Test
    fun `android module accepts all java format specifiers`() {
        // F1: Android getString/String.format supports every Java format specifier, so none of these is a problem.
        composeUnsupported.forEachIndexed { index, value ->
            val problems = validator.validate(catalog(text("entry_$index", value, android)), composeOnly)
            assertEquals(emptyList(), problems, "no problem expected for '$value' in an Android module")
        }
    }

    @Test
    fun `compose module with positional s and d placeholders has no problem`() {
        // F1: %1$s and %2$d match %(\d+)\$[ds] and are replaced by Compose.
        val problems = validator.validate(catalog(text("greeting", "Hi %1\$s, you have %2\$d tasks", compose)), composeOnly)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `compose module with plain text has no placeholder problem`() {
        // F1: a text without any % is unaffected; a lone percent sign in running text is not a placeholder either.
        val problems = validator.validate(catalog(text("plain", "Save", compose), text("ratio", "50 % done", compose)), composeOnly)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `plurals in a compose module follow the placeholder rule`() {
        // F1 applied to plurals (rule 3): plural texts go through the same replaceWithArgs.
        val bad = validator.validate(catalog(plural("days", "%d day", "%d days", compose)), composeOnly)
        assertEquals(1, bad.placeholderWarnings("days").size, bad.toString())

        val good = validator.validate(catalog(plural("days", "%1\$d day", "%1\$d days", compose)), composeOnly)
        assertEquals(emptyList(), good)

        val android = validator.validate(catalog(plural("days", "%d day", "%d days", android)), bothPlatforms)
        assertEquals(emptyList(), android, "Android plurals support %d")
    }

    @Test
    fun `string arrays in a compose module follow the placeholder rule`() {
        // F1 applied to string arrays (rule 3).
        val bad = validator.validate(catalog(array("sizes", listOf("%.1f MB", "%1\$s GB"), compose)), composeOnly)
        assertEquals(1, bad.placeholderWarnings("sizes").size, bad.toString())

        val good = validator.validate(catalog(array("sizes", listOf("%1\$s MB", "%1\$d GB"), compose)), composeOnly)
        assertEquals(emptyList(), good)

        val android = validator.validate(catalog(array("sizes", listOf("%.1f MB", "%1\$s GB"), android)), bothPlatforms)
        assertEquals(emptyList(), android, "Android arrays support %.1f")
    }

    @Test
    fun `entry shared by a compose and an android module still gets the compose warning`() {
        // F1: the Compose copy of the text shows the placeholder literally, regardless of the Android copy.
        val shared = CatalogEntry(
            "count", ResourceType.STRING, listOf(android, compose),
            listOf(enUs, de).associateWith { ResourceValue.Text("%d items") },
        )
        val problems = validator.validate(catalog(shared), bothPlatforms)
        assertEquals(1, problems.placeholderWarnings("count").size, problems.toString())
    }

    // ---------------------------------------------------------------------------------------------------------
    // Region locales
    // ---------------------------------------------------------------------------------------------------------

    @Test
    fun `compose module with a region locale but no base language warns about that locale`() {
        // F2: Compose falls back from de-AT to plain de, then to the default values, never to de-DE; with only
        // de-DE a de-AT device gets the default (English) texts.
        val locales = listOf(enUs, deDe)
        val problems = validator.validate(catalog(text("save", "Save", compose, locales), locales = locales), composeOnly)
        assertTrue(
            problems.any { it.code == "region-without-base-language" && it.severity == Severity.WARNING && "de-DE" in it.message },
            "expected a warning mentioning de-DE, got $problems",
        )
    }

    @Test
    fun `compose module with region locale and its base language has no locale warning`() {
        // F2: plain de catches every other German region, so de-DE alone is not a gap.
        val locales = listOf(enUs, de, deDe)
        val problems = validator.validate(catalog(text("save", "Save", compose, locales), locales = locales), composeOnly)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `android only modules with a region locale but no base language have no locale warning`() {
        // F2: Android 7+ falls back from de-AT to de-DE, so the gap only exists for Compose.
        val locales = listOf(enUs, deDe)
        val problems = validator.validate(catalog(text("save", "Save", android, locales), locales = locales), composeOnly)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `region on the default locale is fine for compose`() {
        // F2 / rule 5: the default locale is written to unqualified values, which is the final fallback, so en-US
        // as default needs no plain en.
        val locales = listOf(enUs, de)
        val problems = validator.validate(catalog(text("save", "Save", compose, locales), locales = locales), composeOnly)
        assertEquals(emptyList(), problems)
        assertTrue(problems.none { "en-US" in it.message })
    }

    @Test
    fun `a region of the default locale's language is not reported`() {
        // validation.md:45 region-without-base-language: "Not reported for the default locale's language." With
        // en-US as default, en-GB has no plain en, but the unqualified default values are English already, so
        // en-AU falls back to English texts anyway.
        val enGb = LocaleTag.parse("en-GB")
        val locales = listOf(enUs, enGb, de)
        val problems = validator.validate(catalog(text("save", "Save", compose, locales), locales = locales), composeOnly)
        assertEquals(emptyList(), problems.filter { it.code == "region-without-base-language" }, problems.toString())

        // Counter-check: the same catalog with de-DE instead of de is reported, so the rule is active here.
        val withRegion = listOf(enUs, enGb, deDe)
        val reported = validator.validate(catalog(text("save", "Save", compose, withRegion), locales = withRegion), composeOnly)
        assertEquals(
            listOf(true),
            reported.filter { it.code == "region-without-base-language" }.map { "de-DE" in it.message && "en-GB" !in it.message },
            reported.toString(),
        )
    }
}
