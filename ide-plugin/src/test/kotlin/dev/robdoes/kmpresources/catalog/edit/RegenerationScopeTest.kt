package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

/**
 * Which modules an edit regenerates, and what follows for Gradle:
 *
 * - docs/ide/editing-and-rename.md, "Choosing modules": "After saving, only the modules that were added or removed –
 *   plus the ones that already had the entry – are regenerated."
 * - editing-and-rename.md, "Locales": "the generated `values-<locale>` files of a removed locale are deleted in the
 *   same step (undo restores them)."
 * - docs/ide/overview.md, "How the IDE keeps in sync": "the Compose accessor tasks when the names of a Compose
 *   Multiplatform module change (new, renamed or removed entries). … Changed texts need no Gradle run. Android `R`
 *   fields follow without Gradle." – pinned here on the [GenerationReport.accessorsChanged] and on what the editor
 *   hands to [ResAccessorUpdates] (batching and fallbacks: AccessorUpdateQueueTest).
 *
 * Module directories live in a temp directory: `:app` (Compose, `en` + `de`), `:lib` and `:extra` (Android). The
 * generated file of `:extra` is up to date by its marker but older than the catalog, so regenerating `:extra` would
 * visibly rewrite it.
 */
internal class RegenerationScopeTest : BasePlatformTestCase() {

    // CatalogEditor switches to the EDT for its write command.
    override fun runInDispatchThread(): Boolean = false

    private lateinit var root: Path
    private lateinit var state: CatalogState.Loaded
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")
    private val extra = ModulePath.parse(":extra")
    private val de = LocaleTag.parse("de")
    private val appValues get() = root.resolve("app/src/commonMain/composeResources/values/strings.xml")
    private val appValuesDe get() = root.resolve("app/src/commonMain/composeResources/values-de/strings.xml")
    private val libValues get() = root.resolve("lib/src/main/res/values/strings.xml")
    private val extraValues get() = root.resolve("extra/src/main/res/values/strings.xml")

    override fun setUp() {
        super.setUp()
        KmpResourcesSettings.getInstance().state.autoSyncAfterSave = true
        root = Files.createTempDirectory("kmpres-scope")
        state = CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de]
            strings:
              ":app/title": { modules: [":app"], values: { en: "Title", de: "Titel" } }
              ":app/other": { modules: [":app"], values: { en: "Other", de: "Andere" } }
              ":lib/label": { modules: [":lib"], values: { en: "Label" } }
              ":extra/note": { modules: [":extra"], values: { en: "Note" } }
            """,
        )
        val catalog = state.catalog
        generate(catalog, app, ResourcePlatform.COMPOSE)
        generate(catalog, lib, ResourcePlatform.ANDROID)
        val older = catalog.copy(entries = catalog.entries.mapValues { (id, entry) -> if (id == ":extra/note") entry.copy(values = mapOf(LocaleTag.parse("en") to ResourceValue.Text("Old note"))) else entry }.toSortedMap())
        generate(older, extra, ResourcePlatform.ANDROID)
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!.refresh(false, true)
    }

    private fun generate(catalog: Catalog, module: ModulePath, platform: ResourcePlatform) {
        ResourceGenerator.plan(catalog, module, platform).files.forEach { planned ->
            val file = root.resolve(module.value.removePrefix(":")).resolve(planned.relativeDir).resolve("strings.xml")
            Files.createDirectories(file.parent)
            Files.writeString(file, planned.render(platform, state.baseFile.name))
        }
    }

    private fun editor() = CatalogEditor(
        project,
        referenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        xmlReferenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        generatedResources = GeneratedResources(project) { module ->
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(module.value.removePrefix(":").replace(':', '/')))
        },
        accessorUpdates = { accessorRequests += it },
    )

    /** What the editor handed to [ResAccessorUpdates]. */
    private val accessorRequests = mutableListOf<Map<ModulePath, Set<String>>>()

    private fun apply(edit: CatalogEdit): EditResult.Applied = runBlocking { editor().apply(edit) } as EditResult.Applied

    private fun entry(id: String) = state.catalog.entries.getValue(id)

    // ---------------------------------------------------------------------------------------------------------
    // Module changes

    fun testModuleChangeRegeneratesOnlyTheOldAndTheNewModules() {
        val extraBefore = Files.readString(extraValues)
        val title = entry(":app/title")

        val result = apply(CatalogEdit.Upsert(title, title.copy(modules = listOf(lib))))

        assertEquals(listOf(app, lib), result.affectedModules)
        val generation = result.generation!!
        assertFalse("the module that lost the entry is regenerated", Files.readString(appValues).contains("name=\"title\""))
        assertTrue("the module that got the entry is regenerated", Files.readString(libValues).contains("<string name=\"title\">Title</string>"))
        assertTrue(generation.written.toString(), generation.written.none { it.startsWith(":extra") })
        assertEquals("an unrelated module is not regenerated", extraBefore, Files.readString(extraValues))
    }

    fun testAddingAModuleKeepsTheExistingModuleAndWritesTheNewOne() {
        val extraBefore = Files.readString(extraValues)
        val label = entry(":lib/label")

        val result = apply(CatalogEdit.Upsert(label, label.copy(modules = listOf(app, lib))))

        assertEquals(listOf(app, lib), result.affectedModules)
        assertTrue(Files.readString(appValues).contains("<string name=\"label\">Label</string>"))
        assertTrue(Files.readString(libValues).contains("<string name=\"label\">Label</string>"))
        assertEquals(extraBefore, Files.readString(extraValues))
    }

    // ---------------------------------------------------------------------------------------------------------
    // Removing a locale

    fun testRemovingALocaleDeletesItsFilesAndUndoRestoresThem() {
        val deBefore = Files.readString(appValuesDe)

        val generation = apply(CatalogEdit.ChangeLocales(add = emptyList(), remove = listOf(de))).generation!!

        assertEquals(listOf(":app/src/commonMain/composeResources/values-de/strings.xml"), generation.deleted)
        assertFalse(Files.exists(appValuesDe))

        runInEdtAndWait {
            val undo = UndoManager.getInstance(project)
            assertTrue(undo.isUndoAvailable(null))
            undo.undo(null)
            UIUtil.dispatchAllInvocationEvents()
        }

        assertTrue("undo restores the deleted locale file", Files.exists(appValuesDe))
        assertEquals(deBefore, Files.readString(appValuesDe))
    }

    // ---------------------------------------------------------------------------------------------------------
    // What needs Gradle afterwards

    fun testRenameInAComposeModuleChangesItsAccessors() {
        val title = entry(":app/title")

        val generation = apply(CatalogEdit.Upsert(title, title.copy(id = ":app/heading", name = "heading"))).generation!!

        assertEquals("Res.string.heading must be generated by Gradle", listOf(app), generation.accessorsChanged)
        assertEquals(emptyList<ModulePath>(), generation.gradleFallback)
    }

    fun testDeleteInAComposeModuleChangesItsAccessors() {
        val generation = apply(CatalogEdit.Delete(listOf(entry(":app/other")))).generation!!

        assertEquals(listOf(app), generation.accessorsChanged)
    }

    fun testRenameInAnAndroidModuleNeedsNoGradle() {
        val label = entry(":lib/label")

        val generation = apply(CatalogEdit.Upsert(label, label.copy(id = ":lib/caption", name = "caption"))).generation!!

        assertEquals("R fields follow without Gradle", emptyList<ModulePath>(), generation.accessorsChanged)
        assertEquals(emptyList<ModulePath>(), generation.gradleFallback)
        assertTrue(Files.readString(libValues).contains("<string name=\"caption\">Label</string>"))
    }

    fun testTextChangeInAComposeModuleNeedsNoGradle() {
        val title = entry(":app/title")

        val generation = apply(CatalogEdit.Upsert(title, title.copy(values = title.values + (de to ResourceValue.Text("Überschrift"))))).generation!!

        assertEquals("changed texts need no sync", emptyList<ModulePath>(), generation.accessorsChanged)
        assertEquals(emptyList<ModulePath>(), generation.gradleFallback)
        assertEquals("no accessor run", emptyList<Map<ModulePath, Set<String>>>(), accessorRequests)
    }

    /**
     * overview.md: "Gradle runs only the accessor tasks of the changed modules (`generateResourceAccessorsFor<SourceSet>`)"
     * – the editor hands module and source set to [ResAccessorUpdates] instead of starting a Gradle project sync.
     */
    fun testRenameInAComposeModuleRequestsTheAccessorTasksOfItsSourceSet() {
        val title = entry(":app/title")

        val generation = apply(CatalogEdit.Upsert(title, title.copy(id = ":app/heading", name = "heading"))).generation!!

        assertEquals(mapOf(app to setOf("commonMain")), generation.accessorSourceSets)
        assertEquals(listOf(mapOf(app to setOf("commonMain"))), accessorRequests)
    }

    fun testRenameInAnAndroidModuleRequestsNoAccessorRun() {
        val label = entry(":lib/label")

        apply(CatalogEdit.Upsert(label, label.copy(id = ":lib/caption", name = "caption")))

        assertEquals(emptyList<Map<ModulePath, Set<String>>>(), accessorRequests)
    }
}
