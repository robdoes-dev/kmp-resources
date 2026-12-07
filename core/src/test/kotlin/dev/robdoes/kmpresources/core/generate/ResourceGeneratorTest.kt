package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class ResourceGeneratorTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")
    private val zh = LocaleTag.parse("zh-Hant-TW")
    private val timer = ModulePath.parse(":feature:timer")
    private val hashtag = ModulePath.parse(":feature:hashtag")

    private fun entry(key: String, modules: List<ModulePath>, vararg values: Pair<LocaleTag, String>, translatable: Boolean = true) =
        CatalogEntry(key, ResourceType.STRING, modules, values.associate { it.first to ResourceValue.Text(it.second) }, translatable = translatable)

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de, zh),
        entries = listOf(
            entry("save", listOf(timer, hashtag), en to "Save", de to "Speichern", zh to "儲存"),
            entry("timer_title", listOf(timer), en to "Timer"),
            entry("brand", listOf(timer), en to "Momentum", de to "Momentum", translatable = false),
            entry("orphan", listOf(timer), de to "Nur Deutsch"),
        ).associateBy { it.id },
    )

    @Test
    fun `shared keys land in every module, untranslated values fall back to the default`() {
        val plan = ResourceGenerator.plan(catalog, timer, ResourcePlatform.COMPOSE)
        // Compose 1.12+ expresses the script locale with the BCP 47 folder, like Android.
        assertEquals(emptyList(), plan.unsupportedLocales)
        val byDir = plan.files.associateBy { it.relativeDir }
        assertEquals(
            setOf(
                "src/commonMain/composeResources/values",
                "src/commonMain/composeResources/values-b+zh+Hant+TW",
                "src/commonMain/composeResources/values-de-rDE",
            ),
            byDir.keys,
        )
        assertEquals(listOf("save"), byDir.getValue("src/commonMain/composeResources/values-b+zh+Hant+TW").elements.map { it.name })
        assertEquals(listOf("brand", "save", "timer_title"), byDir.getValue("src/commonMain/composeResources/values").elements.map { it.name })
        assertEquals(listOf("save"), byDir.getValue("src/commonMain/composeResources/values-de-rDE").elements.map { it.name })

        val hashtagPlan = ResourceGenerator.plan(catalog, hashtag, ResourcePlatform.ANDROID)
        assertEquals(
            listOf("src/main/res/values", "src/main/res/values-b+zh+Hant+TW", "src/main/res/values-de-rDE"),
            hashtagPlan.files.map { it.relativeDir },
        )
        assertEquals(emptyList(), hashtagPlan.unsupportedLocales)
    }

    @Test
    fun `fingerprint changes only for affected modules`() {
        val changed = catalog.copy(entries = catalog.entries + ("timer_title" to entry("timer_title", listOf(timer), en to "Stopwatch")))
        assertNotEquals(
            ResourceGenerator.plan(catalog, timer, ResourcePlatform.COMPOSE).fingerprint,
            ResourceGenerator.plan(changed, timer, ResourcePlatform.COMPOSE).fingerprint,
        )
        assertEquals(
            ResourceGenerator.plan(catalog, hashtag, ResourcePlatform.COMPOSE).fingerprint,
            ResourceGenerator.plan(changed, hashtag, ResourcePlatform.COMPOSE).fingerprint,
        )
    }

    @Test
    fun `target resolver protects hand-written files`() {
        val planned = ResourceGenerator.plan(catalog, timer, ResourcePlatform.COMPOSE).files.first()
        val generated = planned.render(ResourcePlatform.COMPOSE, "kmp-resources.yml")
        val handWritten = """<resources><string name="x">X</string></resources>"""
        val colors = """<resources><color name="c">#fff</color></resources>"""
        val p = ResourcePlatform.COMPOSE

        assertEquals(TargetDecision.Create("strings.xml"), XmlTargetResolver.resolve(emptyList(), p))
        assertEquals(TargetDecision.Create("strings_kmpres1.xml"), XmlTargetResolver.resolve(listOf(ExistingXmlFile("strings.xml", colors)), p))
        assertEquals(TargetDecision.AdoptionRequired("hanspeter.xml"), XmlTargetResolver.resolve(listOf(ExistingXmlFile("hanspeter.xml", handWritten)), p))
        assertIs<TargetDecision.Update>(XmlTargetResolver.resolve(listOf(ExistingXmlFile("hanspeter.xml", handWritten)), p, adoptExisting = true))

        val update = assertIs<TargetDecision.Update>(XmlTargetResolver.resolve(listOf(ExistingXmlFile("string.xml", generated), ExistingXmlFile("colors.xml", colors)), p))
        assertEquals("string.xml", update.fileName)
        assertEquals(false, update.modifiedByHand)
        assertEquals(planned.hash, ResourceXml.read(generated, p).marker?.hash)

        val edited = generated.replace(">Momentum<", ">Moment<")
        assertEquals(true, assertIs<TargetDecision.Update>(XmlTargetResolver.resolve(listOf(ExistingXmlFile("string.xml", edited)), p)).modifiedByHand)

        assertEquals(
            TargetDecision.Conflict(listOf("a.xml", "strings.xml")),
            XmlTargetResolver.resolve(listOf(ExistingXmlFile("strings.xml", generated), ExistingXmlFile("a.xml", handWritten)), p),
        )
        assertIs<TargetDecision.Unreadable>(XmlTargetResolver.resolve(listOf(ExistingXmlFile("broken.xml", "<resources>")), p))
    }
}
