package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins [CatalogValidator.composeProblems], the entry point Gradle uses because a module task only knows its own
 * platform. docs/catalog/validation.md: "The same validator runs in Gradle and in the IDE, so both report the same
 * problems" – so the Compose warnings must equal those of [CatalogValidator.validate] with all platforms known, and
 * each must name the Compose modules it concerns.
 */
class ComposeProblemsTest {

    private val en = LocaleTag.parse("en")
    private val deDe = LocaleTag.parse("de-DE")
    private val shared = ModulePath.parse(":shared")
    private val other = ModulePath.parse(":other")
    private val app = ModulePath.parse(":app")
    private val validator = CatalogValidator()

    private val catalog = Catalog(
        en, listOf(en, deDe),
        sortedMapOf(
            "greeting" to CatalogEntry("greeting", ResourceType.STRING, listOf(shared, app), mapOf(en to ResourceValue.Text("Hello %s"), deDe to ResourceValue.Text("Hallo %s"))),
            "title" to CatalogEntry("title", ResourceType.STRING, listOf(shared, other), mapOf(en to ResourceValue.Text("Title"), deDe to ResourceValue.Text("Titel"))),
        ),
    )

    private val composeCodes = setOf(Codes.COMPOSE_UNSUPPORTED_PLACEHOLDER, Codes.REGION_WITHOUT_LANGUAGE)

    @Test
    fun `reports the same Compose warnings as a full validation with all platforms`() {
        val full = validator.validate(
            catalog,
            ValidationContext(modulePlatforms = mapOf(shared to ResourcePlatform.COMPOSE, other to ResourcePlatform.COMPOSE, app to ResourcePlatform.ANDROID)),
        ).filter { it.code in composeCodes }

        val partial = validator.composeProblems(catalog, listOf(shared, other))

        assertEquals(full.map { it.code to it.message }.toSet(), partial.map { it.code to it.message }.toSet())
        assertEquals(composeCodes, partial.map { it.code }.toSet())
    }

    @Test
    fun `every problem is scoped to the Compose modules it concerns`() {
        val problems = validator.composeProblems(catalog, listOf(shared, other))

        assertEquals(listOf(shared), problems.single { it.code == Codes.COMPOSE_UNSUPPORTED_PLACEHOLDER }.modules)
        assertEquals(listOf(other, shared), problems.single { it.code == Codes.REGION_WITHOUT_LANGUAGE }.modules)
    }

    @Test
    fun `no Compose modules gives no problems`() {
        assertTrue(validator.composeProblems(catalog, emptyList()).isEmpty())
        assertTrue(validator.composeProblems(catalog, listOf(ModulePath.parse(":gone"))).isEmpty())
    }

    @Test
    fun `unsupported locales are left to the caller`() {
        val withLongLanguage = catalog.copy(locales = catalog.locales + LocaleTag.parse("abcde"))

        assertTrue(validator.composeProblems(withLongLanguage, listOf(shared)).none { it.code == Codes.UNSUPPORTED_LOCALE })
    }
}
