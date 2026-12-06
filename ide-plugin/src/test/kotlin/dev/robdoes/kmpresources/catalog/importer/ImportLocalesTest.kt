package dev.robdoes.kmpresources.catalog.importer

import dev.robdoes.kmpresources.core.model.LocaleTag
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class ImportLocalesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun dir(path: String) = temp.newFolder(*path.split('/').toTypedArray())

    @Test
    fun `finds the locales of translated values folders in source sets`() {
        dir("app/src/main/res/values")
        dir("app/src/main/res/values-de")
        dir("app/src/main/res/values-night")
        dir("app/src/main/res/values-v31")
        dir("shared/src/commonMain/composeResources/values-pt-rBR")
        dir("shared/src/commonMain/composeResources/values-b+zh+Hant")
        dir("app/build/intermediates/res/values-fr") // build output: not a source
        dir("app/res/values-it") // not below src/<sourceSet>
        assertEquals(
            setOf("de", "pt-BR", "zh-Hant").map(LocaleTag::parse).toSet(),
            ImportLocales.translationsIn(temp.root.toPath()),
        )
    }

    @Test
    fun `a cancelled scan stops without visiting further folders`() {
        dir("app/src/main/res/values-de")
        var checks = 0
        assertEquals(emptySet(), ImportLocales.translationsIn(temp.root.toPath()) { checks++; true })
        assertEquals(1, checks, "stops at the first directory")
    }

    @Test
    fun `found translations are neither suggested nor accepted as default`() {
        val de = LocaleTag.parse("de")
        val suggestions = ImportLocales.suggestions(setOf(de))
        assertEquals("en", suggestions.first().value)
        assertFalse(de in suggestions)
        assertTrue(LocaleTag.parse("de-AT") in suggestions)

        assertEquals(ImportLocales.Problem.AlreadyTranslation(de), ImportLocales.problem("de", setOf(de)))
        assertEquals(ImportLocales.Problem.Invalid, ImportLocales.problem("en US", emptySet()))
        assertEquals(ImportLocales.Problem.Invalid, ImportLocales.problem("", emptySet()))
        assertNull(ImportLocales.problem(" en ", setOf(de)))
        assertNull(ImportLocales.problem("sr-Latn", setOf(de)), "any valid tag can be typed")
    }

    @Test
    fun `offers every known locale with the common ones first`() {
        val suggestions = ImportLocales.suggestions(emptySet())
        assertEquals(listOf("en", "en-US", "en-GB"), suggestions.take(3).map { it.value })
        assertTrue(suggestions.size > 300, "all Java locales, not only the common ones: ${suggestions.size}")
        listOf("gsw", "sr-Latn", "sw", "is").forEach { assertTrue(LocaleTag.parse(it) in suggestions, it) }
        assertEquals(suggestions.size, suggestions.toSet().size, "no duplicates")
    }

    @Test
    fun `typing filters by tag prefix first, then by english name`() {
        val all = ImportLocales.suggestions(emptySet())
        val de = ImportLocales.matching(all, "de").map { it.value }
        assertEquals(listOf("de", "de-DE", "de-AT", "de-CH"), de.take(4))
        assertTrue(de.all { it.startsWith("de") || ImportLocales.displayName(LocaleTag.parse(it)).contains("de", ignoreCase = true) })
        assertTrue("de-AT" in ImportLocales.matching(all, "austria").map { it.value })
        assertTrue("pt-BR" in ImportLocales.matching(all, "pt_br").map { it.value })
        assertEquals(all, ImportLocales.matching(all, " "))
        assertTrue(ImportLocales.matching(all, "xyzzy").isEmpty())
    }
}
