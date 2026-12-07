package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Pins documented promises of what [ResourceGenerator.plan] puts into which file:
 *
 * - docs/catalog/format.md, "Entry fields": `context` is written as an XML comment only with `xmlComment: true`
 *   (rows `context` and `xmlComment`), and `sourceSet` generates the entry into another source set of the module;
 * - docs/catalog/format.md, "XML attributes": each generated file declares only the namespaces its elements use;
 * - docs/gradle/generation.md, "Which entries go into a module": entries without a default value are not generated,
 *   and elements are sorted by type and name; "Where files go": a single entry can override the source set.
 */
class GenerationPlanDocPromisesTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")

    private fun text(
        id: String,
        vararg values: Pair<LocaleTag, String>,
        modules: List<ModulePath> = listOf(app),
        context: String? = null,
        xmlComment: Boolean = false,
        sourceSet: String? = null,
        xmlAttributes: Map<String, String> = emptyMap(),
    ) = CatalogEntry(
        id = id,
        type = ResourceType.STRING,
        modules = modules,
        values = values.associate { it.first to ResourceValue.Text(it.second) },
        context = context,
        xmlComment = xmlComment,
        sourceSet = sourceSet,
        xmlAttributes = xmlAttributes,
    )

    private fun catalog(vararg entries: CatalogEntry, xmlNamespaces: Map<String, String> = emptyMap()) =
        Catalog(en, listOf(en, de), entries.associateBy { it.id }, xmlNamespaces = xmlNamespaces)

    // format.md:160 "context | Free text for translators ... Not written to XML unless xmlComment: true."
    // format.md:161 "xmlComment | false | Also write context as an XML comment above the generated element."
    @Test
    fun `context becomes an XML comment above the element only with xmlComment true`() {
        val catalog = catalog(
            text("with_comment", en to "Save", de to "Speichern", context = "Label of every save button", xmlComment = true),
            text("without_comment", en to "Cancel", de to "Abbrechen", context = "Only for translators"),
        )

        for (platform in ResourcePlatform.entries) {
            val plan = ResourceGenerator.plan(catalog, app, platform)
            for (file in plan.files) {
                val xml = file.render(platform, "kmp-resources.yml")
                val withComment = Regex("""<!--\s*Label of every save button\s*-->\s*<string name="with_comment"""")
                assertTrue(withComment.containsMatchIn(xml), "$platform ${file.relativeDir}: comment above the element expected\n$xml")
                assertFalse("Only for translators" in xml, "$platform ${file.relativeDir}: context without xmlComment leaked\n$xml")
            }
        }
    }

    // format.md:164 "sourceSet | module default | Generate into another source set of the module, e.g. androidMain."
    // generation.md:40-41 "A single entry can override this with sourceSet:."
    @Test
    fun `an entry with sourceSet is generated into that source set of the module`() {
        val catalog = catalog(
            text("title", en to "Title", de to "Titel"),
            text("android_only", en to "Back", de to "Zurück", sourceSet = "androidMain"),
        )

        val plan = ResourceGenerator.plan(catalog, app, ResourcePlatform.ANDROID)

        val namesByDir = plan.files.associate { it.relativeDir to it.elements.map { element -> element.name } }
        assertEquals(
            mapOf(
                "src/androidMain/res/values" to listOf("android_only"),
                "src/androidMain/res/values-de" to listOf("android_only"),
                "src/main/res/values" to listOf("title"),
                "src/main/res/values-de" to listOf("title"),
            ),
            namesByDir,
        )

        // ModuleSync (shared by Gradle and the IDE) writes the override's files into that source set as well.
        val written = ModuleSync.decide(plan, emptyList(), "kmp-resources.yml").filterIsInstance<SyncAction.Write>()
        val androidMain = written.single { it.path == "src/androidMain/res/values/strings.xml" }
        assertEquals(listOf("android_only"), ResourceXml.read(androidMain.content, ResourcePlatform.ANDROID).elements.map { it.name })
        assertEquals(
            listOf(
                "src/androidMain/res/values-de/strings.xml",
                "src/androidMain/res/values/strings.xml",
                "src/main/res/values-de/strings.xml",
                "src/main/res/values/strings.xml",
            ),
            written.map { it.path }.sorted(),
        )
    }

    // format.md:206 "Each generated file declares only the namespaces its elements use, on <resources>."
    @Test
    fun `each generated file declares only the namespaces its own elements use`() {
        val custom = "urn:example:custom"
        val catalog = catalog(
            // Only a default value: values/ of :app uses my:, values-de/ of :app does not.
            text("brand", en to "Acme", xmlAttributes = mapOf("my:origin" to "crowdin")),
            // Translated and in both modules, without prefixed attributes.
            text("save", en to "Save", de to "Speichern", modules = listOf(app, lib)),
            xmlNamespaces = mapOf("my" to custom),
        )

        fun declarations(module: ModulePath): Map<String, Map<String, String>> {
            val plan = ResourceGenerator.plan(catalog, module, ResourcePlatform.ANDROID)
            return plan.files.associate { file ->
                file.relativeDir to ResourceXml.read(file.render(ResourcePlatform.ANDROID, "kmp-resources.yml"), ResourcePlatform.ANDROID).namespaces
            }
        }

        assertEquals(
            mapOf("src/main/res/values" to mapOf("my" to custom), "src/main/res/values-de" to emptyMap()),
            declarations(app),
        )
        assertEquals(
            mapOf("src/main/res/values" to emptyMap(), "src/main/res/values-de" to emptyMap<String, String>()),
            declarations(lib),
        )
    }

    // generation.md:14 "entries without a default value are not generated (and reported as missing-default-value)".
    @Test
    fun `an entry without a default value is not generated in any locale`() {
        val catalog = catalog(
            text("complete", en to "Done", de to "Fertig"),
            text("only_german", de to "Nur Deutsch"),
        )

        for (platform in ResourcePlatform.entries) {
            val plan = ResourceGenerator.plan(catalog, app, platform)
            assertEquals(2, plan.files.size, "$platform: one file for values/ and one for values-de/")
            plan.files.forEach { file ->
                assertEquals(listOf("complete"), file.elements.map { it.name }, "$platform ${file.relativeDir}")
            }
        }
    }

    // generation.md:20 "elements are sorted by type and name".
    @Test
    fun `elements are sorted by type and then by name, whatever order the catalog has`() {
        val plural = { id: String -> CatalogEntry(id, ResourceType.PLURAL, listOf(app), mapOf(en to ResourceValue.Plural(mapOf(PluralCategory.OTHER to id)))) }
        val array = { id: String -> CatalogEntry(id, ResourceType.ARRAY, listOf(app), mapOf(en to ResourceValue.StringArray(listOf(id)))) }
        // Names interleave across the types, so sorting by name alone would mix the types.
        val entries = listOf(
            text("b_string", en to "b"),
            plural("a_plural"),
            array("c_array"),
            text("d_string", en to "d"),
            plural("e_plural"),
            array("a_array"),
            text("a_string", en to "a"),
        )

        val orders = listOf(entries, entries.reversed()).map { ordered ->
            val catalog = Catalog(en, listOf(en), ordered.associateBy { it.id })
            ResourceGenerator.plan(catalog, app, ResourcePlatform.ANDROID).files.single().elements.map { it.type to it.name }
        }

        assertEquals(orders[0], orders[1], "the order must not depend on the catalog's order")
        val elements = orders[0]
        // Grouped by type: every type forms one contiguous block ...
        val typeBlocks = elements.map { it.first }.fold(emptyList<ResourceType>()) { blocks, type -> if (blocks.lastOrNull() == type) blocks else blocks + type }
        assertEquals(typeBlocks.distinct(), typeBlocks, "types are not grouped: $elements")
        assertEquals(3, typeBlocks.size)
        // ... and sorted by name inside the block.
        elements.groupBy({ it.first }, { it.second }).forEach { (type, names) ->
            assertEquals(names.sorted(), names, "$type elements are not sorted by name: $elements")
        }
        val written = ResourceXml.read(
            ResourceGenerator.plan(Catalog(en, listOf(en), entries.associateBy { it.id }), app, ResourcePlatform.ANDROID)
                .files.single().render(ResourcePlatform.ANDROID, "kmp-resources.yml"),
            ResourcePlatform.ANDROID,
        )
        assertEquals(elements, written.elements.map { it.type to it.name }, "the file has the same order as the plan")
        assertIs<ResourceValue.Plural>(written.elements.first { it.name == "a_plural" }.value)
    }
}
