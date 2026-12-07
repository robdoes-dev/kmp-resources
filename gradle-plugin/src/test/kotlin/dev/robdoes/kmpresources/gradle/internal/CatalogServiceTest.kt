package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import org.gradle.api.services.BuildServiceParameters
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Caching of [CatalogService]: one parse per unchanged catalog, a new parse as soon as any catalog file changes. */
class CatalogServiceTest {

    @TempDir
    lateinit var root: File

    private val service = object : CatalogService() {
        override fun getParameters(): BuildServiceParameters.None = throw UnsupportedOperationException()
    }

    private val base get() = File(root, "kmp-resources.yml")

    private fun catalog(text: String) = """
        schemaVersion: 1
        defaultLocale: en-US
        locales: [en-US, de]
        strings:
          ":app/title":
            modules: [":app"]
            values:
              en-US: "$text"
    """.trimIndent()

    @Test
    fun `an unchanged catalog is parsed once`() {
        base.writeText(catalog("Hello"))

        assertSame(service.load(base), service.load(base))
    }

    @Test
    fun `a changed base file is parsed again`() {
        base.writeText(catalog("Hello"))
        val first = assertNotNull(service.load(base))
        base.writeText(catalog("Bye"))

        val second = assertNotNull(service.load(base))

        assertNotSame(first, second)
        assertTrue(second.sources.single().text.contains("Bye"))
    }

    @Test
    fun `a new locale file is parsed again and switches the layout`() {
        base.writeText(catalog("Hello"))
        assertEquals(CatalogLayout.INLINE, assertNotNull(service.load(base)).layout)
        File(root, "kmp-resources.de.yml").writeText("strings:\n  \":app/title\": \"Hallo\"\n")

        val loaded = assertNotNull(service.load(base))

        assertEquals(CatalogLayout.SPLIT, loaded.layout)
        assertEquals(2, loaded.sources.size)
        assertNotNull(loaded.catalog, "the split catalog must be readable")
    }

    @Test
    fun `an unreadable catalog is returned with its problems`() {
        base.writeText("schemaVersion: [unclosed\n")

        val loaded = assertNotNull(service.load(base))

        assertNull(loaded.catalog)
        assertTrue(loaded.readProblems.isNotEmpty())
        assertTrue(loaded.validation.isEmpty())
    }

    @Test
    fun `a missing catalog is null`() {
        assertNull(service.load(base))
    }
}
