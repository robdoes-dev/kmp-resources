package dev.robdoes.kmpresources.catalog.edit

import dev.robdoes.kmpresources.catalog.edit.ManualEdits.Kind
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.XmlResourceFile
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
    fun renamedElementRenamesTheEntryAndKeepsItsTranslations() {
        // A rename that touched only the generated XML: same value, new name.
        val changes = ManualEdits.compute(catalog, app, "commonMain", en, xml("headline" to "Title", "save" to "Save", "gone" to "Gone", "shared_gone" to "Shared"))
        val rename = changes.single()
        assertEquals(Kind.RENAMED, rename.kind)
        assertEquals(":app/title", rename.before!!.id)
        assertEquals(":app/headline", rename.after!!.id)
        assertEquals("headline", rename.after!!.name)
        assertEquals("translations survive", rename.before!!.values, rename.after!!.values)
    }

    @Test
    fun renameInATranslationFileIsRecognisedToo() {
        val changes = ManualEdits.compute(catalog, app, "commonMain", de, xml("headline" to "Titel", "save" to "Speichern", "gone" to "Weg"))
        val rename = changes.single()
        assertEquals(Kind.RENAMED, rename.kind)
        assertEquals("headline", rename.after!!.name)
        assertEquals(setOf(en, de), rename.after!!.values.keys)
    }

    @Test
    fun ambiguousOrSharedRenamesStayAddAndDelete() {
        val twins = catalog.copy(entries = (catalog.entries + (":app/copy" to entry(":app/copy", "copy", listOf(app), en to "Title"))).toSortedMap())
        val ambiguous = ManualEdits.compute(twins, app, "commonMain", en, xml("headline" to "Title", "save" to "Save", "gone" to "Gone", "shared_gone" to "Shared"))
        assertEquals(setOf(Kind.ADDED, Kind.DELETED), ambiguous.map { it.kind }.toSet())

        val shared = ManualEdits.compute(catalog, app, "commonMain", en, xml("title" to "Title", "store" to "Save", "gone" to "Gone", "shared_gone" to "Shared"))
            .associateBy { it.kind }
        assertEquals("a shared entry is not renamed from one module's file", "store", shared.getValue(Kind.ADDED).name)
        assertEquals(Kind.REMOVED_FROM_MODULE, shared.keys.single { it != Kind.ADDED })
    }

    @Test
    fun folderToLocaleUsesThePlatformQualifiers() {
        assertEquals(en, ManualEdits.localeOf(catalog, ResourcePlatform.COMPOSE, "values"))
        assertEquals(de, ManualEdits.localeOf(catalog, ResourcePlatform.ANDROID, "values-de"))
        assertNull(ManualEdits.localeOf(catalog, ResourcePlatform.COMPOSE, "values-fr"))
    }

    /** The default-locale file of :app as generated from [source], with [edit] applied to its text. */
    private fun generatedFile(source: Catalog, edit: (String) -> String): XmlResourceFile {
        val planned = ResourceGenerator.plan(source, app, ResourcePlatform.ANDROID).files.single { it.locale == en }
        return ResourceXml.read(edit(planned.render(ResourcePlatform.ANDROID, "kmp-resources.yml")), ResourcePlatform.ANDROID)
    }

    @Test
    fun addedAttributesAreTakenOverWithTheirNamespace() {
        val file = generatedFile(catalog) {
            it.replace("<resources>", "<resources xmlns:tools=\"http://schemas.android.com/tools\" xmlns:my=\"urn:example\">")
                .replace("<string name=\"title\">", "<string name=\"title\" formatted=\"false\" tools:ignore=\"MissingTranslation\" my:hint=\"x\">")
                .replace("</resources>", "<string name=\"fresh\" formatted=\"false\" product=\"tablet\">New</string></resources>")
        }

        val changes = ManualEdits.compute(catalog, app, "main", en, file).associateBy { it.name }

        val title = changes.getValue("title")
        assertEquals(Kind.CHANGED, title.kind)
        assertEquals(false, title.after!!.formatted)
        assertEquals(mapOf("my:hint" to "x", "tools:ignore" to "MissingTranslation"), title.after!!.xmlAttributes)
        assertEquals("the value itself is unchanged", title.before!!.values, title.after!!.values)
        assertEquals(
            listOf(
                ManualEdits.AttributeChange("formatted", null, "false"),
                ManualEdits.AttributeChange("my:hint", null, "x"),
                ManualEdits.AttributeChange("tools:ignore", null, "MissingTranslation"),
            ),
            title.attributes,
        )
        val fresh = changes.getValue("fresh")
        assertEquals(Kind.ADDED, fresh.kind)
        assertEquals(false, fresh.after!!.formatted)
        assertEquals(mapOf("product" to "tablet"), fresh.after!!.xmlAttributes)
        assertEquals(listOf("formatted", "product"), fresh.attributes.map { it.name })
        // tools is predefined, only the custom prefix needs a catalog declaration.
        assertEquals(
            listOf(ManualEdits.NamespaceChange("my", null, "urn:example")),
            ManualEdits.namespaceChanges(catalog, app, "main", en, file, changes.values.toList()),
        )
    }

    @Test
    fun changedAttributesAndNamespaceUrisAreTakenOver() {
        val source = catalog.copy(
            entries = (catalog.entries + (":app/title" to catalog.entries.getValue(":app/title").copy(xmlAttributes = mapOf("my:hint" to "x", "product" to "phone")))).toSortedMap(),
            xmlNamespaces = mapOf("my" to "urn:old"),
        )
        val file = generatedFile(source) { it.replace("urn:old", "urn:new").replace("product=\"phone\"", "product=\"tablet\"") }

        val changes = ManualEdits.compute(source, app, "main", en, file)

        val title = changes.single()
        assertEquals(Kind.CHANGED, title.kind)
        assertEquals(mapOf("my:hint" to "x", "product" to "tablet"), title.after!!.xmlAttributes)
        assertEquals(listOf(ManualEdits.AttributeChange("product", "phone", "tablet")), title.attributes)
        assertEquals(
            listOf(ManualEdits.NamespaceChange("my", "urn:old", "urn:new")),
            ManualEdits.namespaceChanges(source, app, "main", en, file, changes),
        )
    }

    @Test
    fun removedAttributesAndUnusedNamespacesAreRemoved() {
        val title = catalog.entries.getValue(":app/title").copy(formatted = false, xmlAttributes = mapOf("my:hint" to "x", "tools:ignore" to "MissingTranslation"))
        val source = catalog.copy(entries = (catalog.entries + (title.id to title)).toSortedMap(), xmlNamespaces = mapOf("my" to "urn:example", "unrelated" to "urn:other"))
        val file = generatedFile(source) {
            it.replace(" formatted=\"false\"", "").replace(" my:hint=\"x\"", "").replace(" xmlns:my=\"urn:example\"", "")
        }

        val changes = ManualEdits.compute(source, app, "main", en, file)

        val change = changes.single()
        assertEquals(true, change.after!!.formatted)
        assertEquals(mapOf("tools:ignore" to "MissingTranslation"), change.after!!.xmlAttributes)
        assertEquals(
            listOf(ManualEdits.AttributeChange("formatted", "false", null), ManualEdits.AttributeChange("my:hint", "x", null)),
            change.attributes,
        )
        assertEquals(
            "a prefix no entry uses any more is removed; declarations this file never had stay",
            listOf(ManualEdits.NamespaceChange("my", "urn:example", null)),
            ManualEdits.namespaceChanges(source, app, "main", en, file, changes),
        )
    }

    @Test
    fun namespaceStillUsedByAnotherEntryIsKept() {
        val title = catalog.entries.getValue(":app/title").copy(xmlAttributes = mapOf("my:hint" to "x"))
        val label = entry(":lib/label", "label", listOf(lib), en to "Label").copy(xmlAttributes = mapOf("my:hint" to "y"))
        val source = catalog.copy(entries = (catalog.entries + (title.id to title) + (label.id to label)).toSortedMap(), xmlNamespaces = mapOf("my" to "urn:example"))
        val file = generatedFile(source) { it.replace(" my:hint=\"x\"", "").replace(" xmlns:my=\"urn:example\"", "") }

        val changes = ManualEdits.compute(source, app, "main", en, file)

        assertEquals(emptyList<ManualEdits.NamespaceChange>(), ManualEdits.namespaceChanges(source, app, "main", en, file, changes))
    }

    @Test
    fun unchangedGeneratedFileHasNoChanges() {
        val title = catalog.entries.getValue(":app/title").copy(formatted = false, xmlAttributes = mapOf("tools:ignore" to "MissingTranslation"))
        val source = catalog.copy(entries = (catalog.entries + (title.id to title)).toSortedMap())
        val file = generatedFile(source) { it }

        val changes = ManualEdits.compute(source, app, "main", en, file)

        assertEquals(emptyList<ManualEdits.Change>(), changes)
        assertEquals(emptyList<ManualEdits.NamespaceChange>(), ManualEdits.namespaceChanges(source, app, "main", en, file, changes))
    }
}
