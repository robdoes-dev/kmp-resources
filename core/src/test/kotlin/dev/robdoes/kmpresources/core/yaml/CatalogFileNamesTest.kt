package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.LocaleTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogFileNamesTest {

    private val names = CatalogFileNames()

    @Test
    fun `detects locale files but never the base file`() {
        assertNull(names.localeOf("kmp-resources.yml"))
        assertEquals(LocaleTag.parse("de-DE"), names.localeOf("kmp-resources.de-DE.yml"))
        assertEquals(LocaleTag.parse("fil"), names.localeOf("kmp-resources.fil.yml"))
        assertNull(names.localeOf("kmp-resources.de_DE.yml"), "only canonical tags are accepted in file names")
        assertNull(names.localeOf("other.de-DE.yml"))
        assertTrue(names.isCatalogFile("kmp-resources.yml"))
        assertFalse(names.isCatalogFile("kmp-resources.yaml"))
        assertEquals("kmp-resources.de-DE.yml", names.localeFileName(LocaleTag.parse("de-DE")))
    }
}
