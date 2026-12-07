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

/**
 * Write/skip/delete decisions of [ModuleSync] in directories that also hold files KMP Resources does not own, and the
 * source set choice without files. Complements [ModuleSyncTest]; found by mutation testing (`./gradlew :core:pitest`).
 */
class ModuleSyncEdgeCaseTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val platform = ResourcePlatform.COMPOSE
    private val values = "src/commonMain/composeResources/values"
    private val valuesDe = "src/commonMain/composeResources/values-de"

    private fun catalog(vararg texts: Pair<LocaleTag, String>) = Catalog(
        en,
        listOf(en, de),
        mapOf("title" to CatalogEntry("title", ResourceType.STRING, listOf(app), texts.associate { it.first to ResourceValue.Text(it.second) })),
    )

    private val plan = ResourceGenerator.plan(catalog(en to "Title", de to "Titel"), app, platform)

    private fun generated(dir: String, plan: ModuleGenerationPlan = this.plan, name: String = "strings.xml") =
        ModuleXmlFile("$dir/$name", plan.files.first { it.relativeDir == dir }.render(platform, "kmp-resources.yml"))

    @Test
    fun `the generated file is updated, not a non-string file that sorts before it`() {
        val colors = ModuleXmlFile("$values/a_colors.xml", """<resources><color name="red">#f00</color></resources>""")
        val old = ResourceGenerator.plan(catalog(en to "Old", de to "Titel"), app, platform)

        val unchanged = ModuleSync.decide(plan, listOf(colors, generated(values), generated(valuesDe)), "kmp-resources.yml")
        assertEquals(SyncAction.Unchanged("$values/strings.xml"), unchanged.first())

        val outdated = ModuleSync.decide(plan, listOf(colors, generated(values, old), generated(valuesDe)), "kmp-resources.yml")
        assertEquals("$values/strings.xml", outdated.first().path, "the colors file must never be overwritten")
    }

    @Test
    fun `a generated file that is no longer produced and cannot be parsed is left alone`() {
        val withoutDe = ResourceGenerator.plan(catalog(en to "Title"), app, platform)
        val broken = ModuleXmlFile("$valuesDe/strings.xml", generated(valuesDe).text.substringBefore("</resources>"))

        val actions = ModuleSync.decide(withoutDe, listOf(generated(values), broken), "kmp-resources.yml")

        assertEquals(SyncAction.OrphanModified(broken.path), actions.last())
    }

    @Test
    fun `source sets without XML files do not count`() {
        assertEquals(
            "main",
            ModuleSync.chooseSourceSet(ResourcePlatform.ANDROID, listOf("main", "androidMain"), mapOf("androidMain" to 0)),
        )
    }

    @Test
    fun `an Android module without androidMain and main uses main`() {
        assertEquals("main", ModuleSync.chooseSourceSet(ResourcePlatform.ANDROID, emptyList(), emptyMap()))
        assertEquals("main", ModuleSync.chooseSourceSet(ResourcePlatform.ANDROID, listOf("debug"), emptyMap()))
    }
}
