package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** BCP 47 folders (`values-b+…`) depend on the Compose Multiplatform version (1.12.0+, PR JetBrains/compose-multiplatform#5582). */
class ComposeVersionsTest {

    @Test
    fun `versions before 1_12_0 do not read BCP 47 folders`() {
        listOf("1.7.3", "1.9.3", "1.11.0", "1.11.1", "1.12.0-alpha03", "0.4.0").forEach {
            assertEquals(false, ComposeVersions.supportsBcpFolders(it), it)
        }
    }

    @Test
    fun `1_12_0-beta01 and later read them`() {
        listOf("1.12.0-beta01", "1.12.0", "1.12.2", "1.13.0-beta01", "1.13.0", "1.20", "2.0.0").forEach {
            assertEquals(true, ComposeVersions.supportsBcpFolders(it), it)
        }
    }

    @Test
    fun `unknown or unparseable versions are null`() {
        assertNull(ComposeVersions.supportsBcpFolders(null))
        assertNull(ComposeVersions.supportsBcpFolders(""))
        assertNull(ComposeVersions.supportsBcpFolders("latest"))
    }

    @Test
    fun `without BCP 47 support a Compose plan skips script and numeric-region locales, Android is unaffected`() {
        val en = LocaleTag.parse("en")
        val de = LocaleTag.parse("de-DE")
        val zhHant = LocaleTag.parse("zh-Hant")
        val es419 = LocaleTag.parse("es-419")
        val app = ModulePath.parse(":app")
        val catalog = Catalog(
            en, listOf(en, de, zhHant, es419),
            listOf(
                CatalogEntry(":app/save", ResourceType.STRING, listOf(app), listOf(en, de, zhHant, es419).associateWith { ResourceValue.Text("x") }),
            ).associateBy { it.id },
        )

        val old = ResourceGenerator.plan(catalog, app, ResourcePlatform.COMPOSE, composeSupportsScripts = false)
        assertEquals(listOf("values", "values-de-rDE"), old.files.map { it.relativeDir.substringAfterLast('/') })
        assertEquals(listOf(zhHant, es419), old.unsupportedLocales)

        val current = ResourceGenerator.plan(catalog, app, ResourcePlatform.COMPOSE)
        assertEquals(listOf("values", "values-b+es+419", "values-b+zh+Hant", "values-de-rDE"), current.files.map { it.relativeDir.substringAfterLast('/') })

        val android = ResourceGenerator.plan(catalog, app, ResourcePlatform.ANDROID, composeSupportsScripts = false)
        assertEquals(4, android.files.size)
        assertEquals(emptyList(), android.unsupportedLocales)
    }
}
