package demo.runtimecheck

import demo.designsystem.res.generic_button_save
import demo.runtimecheck.res.Res
import demo.runtimecheck.res.format_mixed
import demo.runtimecheck.res.format_positional
import demo.runtimecheck.res.greeting_language
import demo.runtimecheck.res.greeting_numeric_region
import demo.runtimecheck.res.greeting_region
import demo.runtimecheck.res.greeting_script
import demo.runtimecheck.res.greeting_script_region
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import demo.designsystem.res.Res as DesignSystemRes

/**
 * Runs the real Compose Multiplatform resources runtime (desktop/JVM) against compiled resources, to verify the
 * behaviour KMP Resources relies on and warns about:
 *
 * - locale fallback: a device locale de-AT gets `values-de`, but NOT `values-de-rDE` (falls back to `values`),
 * - formatting: only `%<n>$s` and `%<n>$d` are replaced; every other specifier stays literally in the text.
 *
 * The public API has no way to build a [org.jetbrains.compose.resources.ResourceEnvironment] for a given locale, but
 * on desktop [getSystemResourceEnvironment] reads [Locale.getDefault], so the tests switch the JVM default locale.
 */
class ComposeResourcesRuntimeTest {

    private val originalLocale: Locale = Locale.getDefault()

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(originalLocale)
    }

    private fun resolve(languageTag: String, resource: StringResource, vararg args: Any): String {
        Locale.setDefault(Locale.forLanguageTag(languageTag))
        return runBlocking { getString(getSystemResourceEnvironment(), resource, *args) }
    }

    @Test
    fun deAtFallsBackToLanguageOnlyFolder() {
        assertEquals("Hallo", resolve("de-AT", Res.string.greeting_language))
    }

    @Test
    fun deAtDoesNotUseRegionFolderOfAnotherRegion() {
        // Only values-de-rDE has a German text: an Austrian device shows the default text, not German.
        assertEquals("Hello", resolve("de-AT", Res.string.greeting_region))
    }

    @Test
    fun deDeUsesRegionFolder() {
        // Control for the test above: the de-rDE text is there and is picked for an exact match.
        assertEquals("Hallo", resolve("de-DE", Res.string.greeting_region))
    }

    // Script and numeric region folders use the BCP 47 form `values-b+…`, read by Compose 1.12+
    // (https://github.com/JetBrains/compose-multiplatform/pull/5582, issue #4571).

    @Test
    fun zhHantTwUsesFullTagFolder() {
        assertEquals("臺灣", resolve("zh-Hant-TW", Res.string.greeting_script_region))
    }

    @Test
    fun zhHantTwFallsBackToScriptFolder() {
        // No values-b+zh+Hant+TW text for this key: the region-less values-b+zh+Hant is used.
        assertEquals("繁體", resolve("zh-Hant-TW", Res.string.greeting_script))
        assertEquals("繁體", resolve("zh-Hant-HK", Res.string.greeting_script))
    }

    @Test
    fun zhHantHkDoesNotUseFolderOfAnotherRegion() {
        // Only values-b+zh+Hant+TW has this key: zh-Hant-HK shows the default text (region-without-base-language).
        assertEquals("Hello", resolve("zh-Hant-HK", Res.string.greeting_script_region))
    }

    @Test
    fun scriptsAreNotCrossed() {
        assertEquals("简体", resolve("zh-Hans-CN", Res.string.greeting_script))
        // Only a Traditional Chinese text exists for this key: a Simplified Chinese device gets the default text.
        assertEquals("Hello", resolve("zh-Hans-CN", Res.string.greeting_script_region))
    }

    @Test
    fun numericRegionFolderResolves() {
        assertEquals("Hola", resolve("es-419", Res.string.greeting_numeric_region))
        // 419 (Latin America) is matched literally; es-MX is not treated as part of it.
        assertEquals("Hello", resolve("es-MX", Res.string.greeting_numeric_region))
    }

    @Test
    fun generatedDemoResourcesResolveForDeAt() {
        // values-de/ of :core:designsystem is written by KMP Resources from catalog locale "de".
        assertEquals("Speichern", resolve("de-AT", DesignSystemRes.string.generic_button_save))
        assertEquals("Save", resolve("en-US", DesignSystemRes.string.generic_button_save))
        // No values-it/: default texts.
        assertEquals("Save", resolve("it-IT", DesignSystemRes.string.generic_button_save))
    }

    @Test
    fun positionalPlaceholdersAreReplaced() {
        assertEquals(
            "Hello Anna, you have 3 new messages",
            resolve("en-US", Res.string.format_positional, "Anna", 3),
        )
    }

    @Test
    fun otherSpecifiersStayLiteral() {
        // %.2f, non-positional %s / %d and the escaped %% are not touched by Compose (unlike String.format on Android).
        assertEquals(
            "Anna ran %.2f km in 42 min (%s, %d, 100%%)",
            resolve("en-US", Res.string.format_mixed, "Anna", 42),
        )
    }
}
