package dev.robdoes.kmpresources.catalog.edit

import dev.robdoes.kmpresources.catalog.edit.ManualEdits.Kind
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class ManualEditsTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")

    private fun entry(id: String, name: String, modules: List<ModulePath>, vararg values: Pair<LocaleTag, String>) =
        CatalogEntry(id, ResourceType.STRING, modules, values.associate { (l, v) -> l to ResourceValue.Text(v) }, name = name)

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de),
        entries = listOf(
            entry(":app/title", "title", listOf(app), en to "Title", de to "Titel"),
            entry("save", "save", listOf(app, lib), en to "Save", de to "Speichern"),
            entry(":app/gone", "gone", listOf(app), en to "Gone", de to "Weg"),
            entry("shared_gone", "shared_gone", listOf(app, lib), en to "Shared"),
        ).associateBy { it.id }.toSortedMap(),
    )

    private fun xml(vararg elements: Pair<String, String>) = ResourceXml.read(
        "<resources>" + elements.joinToString("") { (n, v) -> "<string name=\"$n\">$v</string>" } + "</resources>",
        ResourcePlatform.COMPOSE,
    )

    @Test
    fun defaultLocaleEditsBecomeCatalogChanges() {
        val changes = ManualEdits.compute(catalog, app, "commonMain", en, xml("title" to "Headline", "save" to "Save", "fresh" to "New"))
            .associateBy { it.name }
        assertEquals(Kind.CHANGED, changes.getValue("title").kind)
        assertEquals(ResourceValue.Text("Headline"), changes.getValue("title").after!!.values[en])
        assertEquals(Kind.ADDED, changes.getValue("fresh").kind)
        assertEquals(":app/fresh", changes.getValue("fresh").after!!.id)
        assertEquals("removed element of a single-module entry deletes it", Kind.DELETED, changes.getValue("gone").kind)
        assertNull(changes.getValue("gone").after)
        assertEquals("shared entries only lose this module", Kind.REMOVED_FROM_MODULE, changes.getValue("shared_gone").kind)
        assertEquals(listOf(lib), changes.getValue("shared_gone").after!!.modules)
        assertEquals("unchanged values produce no change", null, changes["save"])
    }

    @Test
    fun translationEditsReportOtherModulesOfSharedEntries() {
        val changes = ManualEdits.compute(catalog, app, "commonMain", de, xml("title" to "Titel", "save" to "Sichern"))
            .associateBy { it.name }
        assertEquals(Kind.CHANGED, changes.getValue("save").kind)
        assertEquals(listOf(lib), changes.getValue("save").otherModules)
        assertEquals("removed translation", Kind.TRANSLATION_REMOVED, changes.getValue("gone").kind)
        assertEquals(setOf(en), changes.getValue("gone").after!!.values.keys)
        assertNull("shared_gone has no de value, so it was never in this file", changes["shared_gone"])
    }

    @Test
    fun folderToLocaleUsesThePlatformQualifiers() {
        assertEquals(en, ManualEdits.localeOf(catalog, ResourcePlatform.COMPOSE, "values"))
        assertEquals(de, ManualEdits.localeOf(catalog, ResourcePlatform.ANDROID, "values-de"))
        assertNull(ManualEdits.localeOf(catalog, ResourcePlatform.COMPOSE, "values-fr"))
    }
}
