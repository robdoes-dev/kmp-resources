package dev.robdoes.kmpresources.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LocaleTagTest {

    @Test
    fun `canonicalizes case and underscores`() {
        assertEquals("de-DE", LocaleTag.parse("de_de").value)
        assertEquals("zh-Hant-TW", LocaleTag.parse("zh-hant-tw").value)
        assertEquals("es-419", LocaleTag.parse("es-419").value)
        assertEquals("de", LocaleTag.parse("de").language)
    }

    @Test
    fun `rejects invalid tags, variants and extensions`() {
        listOf("", "x", "en-US-x-private", "de-DE-1996", "123", "en--US").forEach {
            assertNull(LocaleTag.parseOrNull(it), "expected '$it' to be rejected")
        }
        assertFailsWith<IllegalArgumentException> { LocaleTag.parse("not a locale") }
    }
}

class ModulePathTest {

    @Test
    fun `adds leading colon and validates`() {
        assertEquals(":feature:timer", ModulePath.parse("feature:timer").value)
        assertEquals(":androidApp", ModulePath.parse(":androidApp").value)
        assertNull(ModulePath.parseOrNull(":feature::timer"))
        assertNull(ModulePath.parseOrNull(":feature/timer"))
        assertNull(ModulePath.parseOrNull(""))
        assertEquals(":", ModulePath.parse(":").value)
        assertEquals(true, dev.robdoes.kmpresources.core.model.EntryIds.isValid(":/app_name"))
        assertEquals(ModulePath.parse(":"), dev.robdoes.kmpresources.core.model.EntryIds.moduleOf(":/app_name"))
    }
}
