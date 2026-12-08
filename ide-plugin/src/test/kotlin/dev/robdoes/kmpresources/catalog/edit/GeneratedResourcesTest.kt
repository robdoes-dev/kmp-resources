package dev.robdoes.kmpresources.catalog.edit

import com.intellij.history.LocalHistory
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.settings.KmpResourcesProjectSettings
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path

/**
 * Catalog edits write the generated XML in the IDE ([GeneratedResources]), in the same undoable command as the
 * catalog. The module directories live in a temp directory on the local file system, with generated files rendered
 * by core exactly as the Gradle plugin writes them.
 */
internal class GeneratedResourcesTest : BasePlatformTestCase() {

    // Run off the EDT: CatalogEditor switches to the EDT for its write command.
    override fun runInDispatchThread(): Boolean = false

    private lateinit var root: Path
    private lateinit var catalogFile: Path
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")
    private val appValues get() = root.resolve("app/src/commonMain/composeResources/values/strings.xml")
    private val appValuesDe get() = root.resolve("app/src/commonMain/composeResources/values-de/strings.xml")
    private val libValues get() = root.resolve("lib/src/main/res/values/strings.xml")

    override fun setUp() {
        super.setUp()
        KmpResourcesSettings.getInstance().state.autoSyncAfterSave = true
        root = Files.createTempDirectory("kmpres-gen")
        catalogFile = root.resolve("kmp-resources.yml")
        Files.writeString(
            catalogFile,
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de]
            strings:
              ":app/title": { modules: [":app"], values: { en: "Title", de: "Titel" } }
              ":app/other": { modules: [":app"], values: { en: "Other", de: "Andere" } }
              ":lib/label": { modules: [":lib"], values: { en: "Label" } }
            """.trimIndent(),
        )
        // Existing generated files, rendered by core like the Gradle plugin's first sync.
        val catalog = loaded(waitForReload = false).catalog
        Files.createDirectories(root.resolve("lib/src/main/res"))
        Files.createDirectories(root.resolve("app/src/commonMain/composeResources"))
        listOf(app to ResourcePlatform.COMPOSE, lib to ResourcePlatform.ANDROID).forEach { (module, platform) ->
            ResourceGenerator.plan(catalog, module, platform).files.forEach { planned ->
                val file = root.resolve(module.value.removePrefix(":")).resolve(planned.relativeDir).resolve("strings.xml")
                Files.createDirectories(file.parent)
                Files.writeString(file, planned.render(platform, "kmp-resources.yml"))
            }
        }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!.refresh(false, true)
    }

    private fun loaded(waitForReload: Boolean = false, predicate: (CatalogState.Loaded) -> Boolean = { true }): CatalogState.Loaded {
        if (!waitForReload) {
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(catalogFile)
            KmpResourcesProjectSettings.getInstance(project).state.catalogPath = catalogFile.toString()
            KmpCatalogService.getInstance(project).requestReload()
        }
        return runBlocking {
            withTimeout(15_000) {
                KmpCatalogService.getInstance(project).state.first {
                    it is CatalogState.Loaded && it.baseFile.parent.name == root.fileName.toString() && predicate(it)
                } as CatalogState.Loaded
            }
        }
    }

    private fun editor() = CatalogEditor(
        project,
        referenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        xmlReferenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        generatedResources = GeneratedResources(project) { module ->
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(module.value.removePrefix(":").replace(':', '/')))
        },
    )

    private fun document(path: Path): String = runBlocking {
        readAction { FileDocumentManager.getInstance().getDocument(LocalFileSystem.getInstance().findFileByNioFile(path)!!)!!.text }
    }

    private fun apply(edit: CatalogEdit): EditResult.Applied = runBlocking { editor().apply(edit) } as EditResult.Applied

    fun testValueEditWritesTheXmlOfTheEntrysModuleOnly() {
        val libBefore = Files.readString(libValues)
        val title = loaded().catalog.entries.getValue(":app/title")
        val de = LocaleTag.parse("de")

        val result = apply(CatalogEdit.Upsert(title, title.copy(values = title.values + (de to ResourceValue.Text("Überschrift")))))

        val generation = result.generation!!
        assertEquals(listOf(":app/src/commonMain/composeResources/values-de/strings.xml"), generation.written)
        assertEquals(emptyList<ModulePath>(), generation.gradleFallback)
        assertEquals("a value change keeps the Res.* accessors", emptyList<ModulePath>(), generation.accessorsChanged)
        val written = Files.readString(appValuesDe)
        assertTrue(written, written.contains(">Überschrift</string>"))
        assertFalse("the new marker matches the content", ResourceXml.read(written, ResourcePlatform.COMPOSE).isModifiedSinceGeneration)
        assertTrue("the catalog changed in the same edit", Files.readString(catalogFile).contains("Überschrift"))
        assertEquals("other modules stay untouched", libBefore, Files.readString(libValues))
    }

    fun testAndroidModuleIsWrittenIntoItsResDirectoryAndNewKeysChangeNoComposeAccessors() {
        val label = loaded().catalog.entries.getValue(":lib/label")
        val fresh = label.copy(id = ":lib/fresh", name = "fresh", values = mapOf(LocaleTag.parse("en") to ResourceValue.Text("Fresh")))

        val generation = apply(CatalogEdit.Upsert(null, fresh)).generation!!

        assertEquals(listOf(":lib/src/main/res/values/strings.xml"), generation.written)
        assertEquals("R is updated by the IDE, only Compose needs Gradle", emptyList<ModulePath>(), generation.accessorsChanged)
        assertTrue(Files.readString(libValues).contains("<string name=\"fresh\">Fresh</string>"))
    }

    fun testNewComposeKeyAsksForTheAccessorsAndCreatesMissingLocaleFiles() {
        Files.delete(appValuesDe)
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(appValuesDe.parent)!!.refresh(false, true)
        val title = loaded().catalog.entries.getValue(":app/title")
        val fresh = title.copy(id = ":app/fresh", name = "fresh")

        val generation = apply(CatalogEdit.Upsert(null, fresh)).generation!!

        assertEquals(listOf(app), generation.accessorsChanged)
        assertTrue(generation.written.toString(), ":app/src/commonMain/composeResources/values-de/strings.xml" in generation.written)
        assertTrue(Files.readString(appValuesDe).contains("<string name=\"fresh\">Titel</string>"))
    }

    fun testHandEditedFileIsSkippedWithAVisibleNotice() {
        val handEdited = Files.readString(appValues).replace(">Title<", ">Hand edit<")
        Files.writeString(appValues, handEdited)
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(appValues)!!.refresh(false, false)
        val notices = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                notices += notification
            }
        })
        val other = loaded().catalog.entries.getValue(":app/other")

        val result = apply(CatalogEdit.Upsert(other, other.copy(values = other.values + (LocaleTag.parse("en") to ResourceValue.Text("More")))))

        assertEquals("the hand edit is kept", handEdited, Files.readString(appValues))
        val skipped = result.generation!!.skipped.single()
        assertTrue(skipped, skipped.startsWith(":app/src/commonMain/composeResources/values/strings.xml"))
        assertTrue("the catalog change itself is applied", Files.readString(catalogFile).contains("More"))
        runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }
        val notice = notices.single { it.groupId == "KMP Resources" }
        assertTrue(notice.content, notice.content.contains("values/strings.xml"))
    }

    fun testUndoRevertsCatalogAndXmlTogether() {
        val catalogBefore = Files.readString(catalogFile)
        val xmlBefore = Files.readString(appValues)
        val title = loaded().catalog.entries.getValue(":app/title")
        apply(CatalogEdit.Upsert(title, title.copy(values = title.values + (LocaleTag.parse("en") to ResourceValue.Text("Headline")))))
        assertTrue(Files.readString(appValues).contains(">Headline<"))

        runInEdtAndWait {
            val undo = UndoManager.getInstance(project)
            assertTrue(undo.isUndoAvailable(null))
            undo.undo(null)
        }

        assertEquals(xmlBefore, document(appValues))
        assertEquals(catalogBefore, document(catalogFile))
        // The undo hook saves the restored files, so Compose, Android and Gradle see them on disk.
        runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }
        assertEquals(xmlBefore, Files.readString(appValues))
        assertEquals(catalogBefore, Files.readString(catalogFile))
    }

    fun testModuleWithoutGeneratedFilesFallsBackToGradle() {
        val title = loaded().catalog.entries.getValue(":app/title")
        val elsewhere = title.copy(id = ":new/title", modules = listOf(ModulePath.parse(":new")))

        val generation = apply(CatalogEdit.Upsert(null, elsewhere)).generation!!

        assertEquals(listOf(ModulePath.parse(":new")), generation.gradleFallback)
        assertTrue(generation.written.isEmpty())
    }

    // ---------------------------------------------------------------------------------------------------------
    // settings.composeResourcesOutput: build (docs/ide/overview.md, "How the IDE keeps in sync")

    private val appOut get() = root.resolve("app/build/generated/kmpResources/commonMain/composeResources")
    private val outValues get() = appOut.resolve("values/strings.xml")
    private val outValuesDe get() = appOut.resolve("values-de/strings.xml")
    private val handWritten get() = root.resolve("app/src/commonMain/composeResources/values/colors.xml")

    /** Content roots added by [useBuildOutput]; removed in [tearDown] because the light project is shared. */
    private var contentRoot: VirtualFile? = null

    override fun tearDown() {
        try {
            contentRoot?.let { root -> runInEdtAndWait { PsiTestUtil.removeContentEntry(module, root) } }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /**
     * Switches the catalog to `composeResourcesOutput: build`. With [built], `:app` looks like after a Gradle build
     * with the setting: its generated XML is in `build/generated/kmpResources` (rendered by core, as the Gradle plugin
     * writes it), `src/` keeps only a hand-written `colors.xml`, whose copy lies next to the generated XML. The temp
     * directory becomes a content root with `build/` excluded, as after a Gradle import.
     */
    private fun useBuildOutput(built: Boolean = true): CatalogState.Loaded {
        Files.writeString(catalogFile, Files.readString(catalogFile).replace("locales: [en, de]\n", "locales: [en, de]\nsettings:\n  composeResourcesOutput: build\n"))
        val colors = """<resources><color name="red">#f00</color></resources>"""
        Files.writeString(handWritten, colors)
        if (built) {
            for (src in listOf(appValues, appValuesDe)) {
                val out = appOut.resolve(src.parent.fileName.toString()).resolve("strings.xml")
                Files.createDirectories(out.parent)
                Files.move(src, out)
            }
            Files.writeString(appOut.resolve("values/colors.xml"), colors)
        }
        Files.createDirectories(root.resolve("app/build"))
        val vRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
        vRoot.refresh(false, true)
        runInEdtAndWait {
            PsiTestUtil.addContentRoot(module, vRoot)
            contentRoot = vRoot
            PsiTestUtil.addExcludedRoot(module, vRoot.findFileByRelativePath("app/build")!!)
        }
        return loaded { it.catalog.settings.composeResourcesOutput == ComposeResourcesOutput.BUILD }
    }

    /** What the editor handed to [ResAccessorUpdates]. */
    private val accessorRequests = mutableListOf<Map<ModulePath, Set<String>>>()

    private fun buildEditor() = CatalogEditor(
        project,
        referenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        xmlReferenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        generatedResources = GeneratedResources(project, buildDirectory = { root.resolve(it.value.removePrefix(":")).resolve("build") }) { module ->
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(module.value.removePrefix(":").replace(':', '/')))
        },
        accessorUpdates = { accessorRequests += it },
    )

    private fun applyInBuildMode(edit: CatalogEdit): EditResult.Applied = runBlocking { buildEditor().apply(edit) } as EditResult.Applied

    private fun undoOrRedo(undo: Boolean) = runInEdtAndWait {
        val manager = UndoManager.getInstance(project)
        if (undo) {
            assertTrue(manager.isUndoAvailable(null))
            manager.undo(null)
        } else {
            assertTrue(manager.isRedoAvailable(null))
            manager.redo(null)
        }
        UIUtil.dispatchAllInvocationEvents()
    }

    // overview.md: "the IDE writes the XML of a built Compose module into its build directory itself … the same files,
    // content and marker as the Gradle plugin … Nothing in src/ is touched … Android modules are written into src/ as
    // before."
    fun testComposeModuleWithBuildOutputIsWrittenIntoTheBuildDirectory() {
        val catalog = useBuildOutput().catalog
        val title = catalog.entries.getValue(":app/title")
        val label = catalog.entries.getValue(":lib/label")
        val de = LocaleTag.parse("de")
        val handWrittenBefore = Files.readString(handWritten)

        val generation = applyInBuildMode(CatalogEdit.Upsert(title, title.copy(values = title.values + (de to ResourceValue.Text("Überschrift"))))).generation!!

        assertEquals(emptyList<ModulePath>(), generation.gradleFallback)
        assertEquals(listOf(":app/build/generated/kmpResources/commonMain/composeResources/values-de/strings.xml"), generation.written)
        val updated = loaded(waitForReload = true) { it.catalog.entries.getValue(":app/title").values[de] == ResourceValue.Text("Überschrift") }.catalog
        val expected = ResourceGenerator.plan(updated, app, ResourcePlatform.COMPOSE, "commonMain").files.single { it.relativeDir.endsWith("values-de") }
        assertEquals("the same bytes the Gradle plugin writes", expected.render(ResourcePlatform.COMPOSE, "kmp-resources.yml"), Files.readString(outValuesDe))
        assertFalse("no generated file in src/", Files.exists(appValuesDe))
        assertEquals("hand-written files in src/ are not touched", handWrittenBefore, Files.readString(handWritten))
        assertEquals("nor their copy in the build directory", handWrittenBefore, Files.readString(appOut.resolve("values/colors.xml")))

        val android = applyInBuildMode(CatalogEdit.Upsert(label, label.copy(values = label.values + (LocaleTag.parse("en") to ResourceValue.Text("Name"))))).generation!!
        assertEquals(emptyList<ModulePath>(), android.gradleFallback)
        assertTrue(Files.readString(libValues), Files.readString(libValues).contains(">Name</string>"))
    }

    // overview.md: "in the same undoable step as the catalog, and the accessor tasks run as above when names change …
    // Undo and redo restore them" – no kmpResourcesSync -Pmod; undo also reruns the accessor tasks.
    fun testRenameInBuildModeRunsTheAccessorTasksAndUndoRestoresTheBuildFile() {
        val title = useBuildOutput().catalog.entries.getValue(":app/title")
        val before = Files.readString(outValues)
        val catalogBefore = Files.readString(catalogFile)
        val outFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outValues)!!
        val srcFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(handWritten)!!
        runBlocking {
            readAction {
                assertFalse("build/ is excluded, so local history (and the IDE's file undo) does not cover it", LocalHistory.getInstance().isUnderControl(outFile))
                assertTrue("src/ is covered", LocalHistory.getInstance().isUnderControl(srcFile))
            }
        }

        val generation = applyInBuildMode(CatalogEdit.Upsert(title, title.copy(id = ":app/heading", name = "heading"))).generation!!

        assertEquals(emptyList<ModulePath>(), generation.gradleFallback)
        assertEquals(listOf(mapOf(app to setOf("commonMain"))), accessorRequests)
        assertTrue(Files.readString(outValues), Files.readString(outValues).contains("<string name=\"heading\">Title</string>"))

        undoOrRedo(undo = true)

        assertEquals("undo restores the build-directory file", before, Files.readString(outValues))
        assertEquals(catalogBefore, Files.readString(catalogFile))
        assertEquals("and reruns the accessor tasks", 2, accessorRequests.size)

        undoOrRedo(undo = false)

        assertTrue("redo writes it again", Files.readString(outValues).contains("<string name=\"heading\">Title</string>"))
        assertEquals(3, accessorRequests.size)
    }

    // editing-and-rename.md, "Locales": the files of a removed locale are deleted in the same step, undo restores them
    // – also in the build directory, where the IDE's own file undo does not reach.
    fun testRemovedLocaleDeletesTheBuildFileAndUndoRestoresIt() {
        useBuildOutput()
        val deBefore = Files.readString(outValuesDe)

        val generation = applyInBuildMode(CatalogEdit.ChangeLocales(add = emptyList(), remove = listOf(LocaleTag.parse("de")))).generation!!

        assertEquals(listOf(":app/build/generated/kmpResources/commonMain/composeResources/values-de/strings.xml"), generation.deleted)
        assertFalse(Files.exists(outValuesDe))

        undoOrRedo(undo = true)

        assertEquals(deBefore, Files.readString(outValuesDe))
    }

    // overview.md: "kmpResourcesSync -Pmod=… once for a Compose Multiplatform module that was never built with
    // composeResourcesOutput: build, that is, its build directory has no generated XML in generated/kmpResources yet".
    fun testComposeModuleNotBuiltWithTheSettingFallsBackToGradle() {
        val catalog = useBuildOutput(built = false).catalog
        val appBefore = Files.readString(appValuesDe)
        val title = catalog.entries.getValue(":app/title")

        val generation = applyInBuildMode(CatalogEdit.Upsert(title, title.copy(values = title.values + (LocaleTag.parse("de") to ResourceValue.Text("Überschrift"))))).generation!!

        assertEquals(listOf(app), generation.gradleFallback)
        assertEquals(emptyList<String>(), generation.written)
        assertEquals("the IDE does not write src/ of a Compose module", appBefore, Files.readString(appValuesDe))
        assertFalse("nor create the build output", Files.exists(appOut))
        assertEquals(emptyList<Map<ModulePath, Set<String>>>(), accessorRequests)
    }

    fun testRemovedLocaleDeletesUnchangedGeneratedFiles() {
        loaded()
        val generation = apply(CatalogEdit.ChangeLocales(add = emptyList(), remove = listOf(LocaleTag.parse("de")))).generation!!

        assertEquals(listOf(":app/src/commonMain/composeResources/values-de/strings.xml"), generation.deleted)
        assertFalse(Files.exists(appValuesDe))
    }

    fun testModuleWithoutEntriesLosesItsGeneratedFiles() {
        val label = loaded().catalog.entries.getValue(":lib/label")

        // docs/gradle/generation.md, "Which file is written": also when the module's last entry left it.
        val generation = apply(CatalogEdit.Delete(listOf(label))).generation!!

        assertEquals(listOf(":lib/src/main/res/values/strings.xml"), generation.deleted)
        assertFalse(Files.exists(libValues))
    }

    /** A script locale for both modules: Android gets `values-b+zh+Hant`, the Compose module (version unknown) does not. */
    private fun addZhHant(): GenerationReport {
        val zhHant = LocaleTag.parse("zh-Hant")
        apply(CatalogEdit.ChangeLocales(add = listOf(zhHant), remove = emptyList()))
        val catalog = loaded { zhHant in it.catalog.locales }.catalog
        val changes = listOf(":app/title", ":lib/label").map { id ->
            val entry = catalog.entries.getValue(id)
            entry to entry.copy(values = entry.values + (zhHant to ResourceValue.Text("標題")))
        }
        return apply(CatalogEdit.Replace(changes, "test")).generation!!
    }

    fun testScriptLocaleIsNotWrittenIntoAComposeModuleWithoutBcpFolder() {
        loaded()
        val generation = addZhHant()

        assertTrue(generation.written.toString(), ":lib/src/main/res/values-b+zh+Hant/strings.xml" in generation.written)
        assertFalse(Files.exists(root.resolve("app/src/commonMain/composeResources/values-b+zh+Hant")))
        assertTrue(generation.skipped.toString(), generation.skipped.any { it.contains("app/src/commonMain/composeResources/values-b+zh+Hant") && it.contains("1.12") })
    }

    fun testScriptLocaleIsWrittenIntoAComposeModuleThatAlreadyHasABcpFolder() {
        // A non-string file in a values-b+ folder proves that the module's Compose reads such folders.
        val colors = root.resolve("app/src/commonMain/composeResources/values-b+zh+Hant/colors.xml")
        Files.createDirectories(colors.parent)
        Files.writeString(colors, """<resources><color name="red">#f00</color></resources>""")
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!.refresh(false, true)
        loaded()

        val generation = addZhHant()

        assertTrue(generation.written.toString(), ":app/src/commonMain/composeResources/values-b+zh+Hant/strings.xml" in generation.written)
        assertFalse(generation.skipped.toString(), generation.skipped.any { it.contains("1.12") })
    }

    fun testNamespaceChangeOfReplaceIsWrittenToCatalogAndXml() {
        val title = loaded().catalog.entries.getValue(":app/title")
        val tagged = title.copy(xmlAttributes = mapOf("my:hint" to "x"))
        val namespace = ManualEdits.NamespaceChange("my", null, "urn:example")

        apply(CatalogEdit.Replace(listOf(title to tagged), "test", listOf(namespace)))

        val yaml = Files.readString(catalogFile)
        assertTrue(yaml, yaml.contains("xmlNamespaces:") && yaml.contains("urn:example"))
        val xml = Files.readString(appValues)
        assertTrue(xml, xml.contains("xmlns:my=\"urn:example\"") && xml.contains("my:hint=\"x\""))
    }
}
