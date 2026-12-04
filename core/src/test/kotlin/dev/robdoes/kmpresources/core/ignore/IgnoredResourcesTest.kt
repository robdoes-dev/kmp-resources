package dev.robdoes.kmpresources.core.ignore

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import kotlin.test.Test
import kotlin.test.assertEquals

class IgnoredResourcesTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val settings = ModulePath.parse(":feature:settings")

    private val ignored = IgnoredResources.read(
        settings, ResourcePlatform.COMPOSE, "values", "feature/settings/src/commonMain/composeResources/values/timezones.xml",
        "timezones.xml", """<resources><string name="tz_europe_vienna">Vienna</string></resources>""",
    )

    private fun catalog(modules: List<ModulePath>) = Catalog(
        en, listOf(en, de),
        mapOf("tz_europe_vienna" to CatalogEntry("tz_europe_vienna", ResourceType.STRING, modules, mapOf(en to ResourceValue.Text("Wien")))),
    )

    @Test
    fun `reports catalog entries that collide with ignored resources in the same module`() {
        val problems = IgnoredResources.conflicts(catalog(listOf(settings)), ignored, "kmp-resources.yml")
        assertEquals(listOf("tz_europe_vienna"), problems.map { it.key })
        assertEquals(listOf(settings), problems.single().modules)
    }

    @Test
    fun `no conflict in other modules or other locales`() {
        assertEquals(emptyList(), IgnoredResources.conflicts(catalog(listOf(ModulePath.parse(":app"))), ignored, "kmp-resources.yml"))
        val germanOnly = IgnoredResources.read(settings, ResourcePlatform.COMPOSE, "values-de", "x/values-de/timezones.xml", "timezones.xml",
            """<resources><string name="other">Andere</string></resources>""")
        assertEquals(emptyList(), IgnoredResources.conflicts(catalog(listOf(settings)), germanOnly, "kmp-resources.yml"))
    }
}
