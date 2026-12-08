package dev.robdoes.kmpresources.catalog.edit

import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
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

    // docs/ide/overview.md: "With settings.composeResourcesOutput: build, the IDE does not write the XML of Compose
    // modules; it runs kmpResourcesSync for them" (Android modules are still written by the IDE).
    fun testComposeModulesWithBuildOutputFallBackToGradle() {
        Files.writeString(catalogFile, Files.readString(catalogFile).replace("locales: [en, de]\n", "locales: [en, de]\nsettings:\n  composeResourcesOutput: build\n"))
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(catalogFile)!!.refresh(false, false)
        val catalog = loaded { it.catalog.settings.composeResourcesOutput == ComposeResourcesOutput.BUILD }.catalog
        val appBefore = Files.readString(appValuesDe)
        val title = catalog.entries.getValue(":app/title")
        val label = catalog.entries.getValue(":lib/label")
        val de = LocaleTag.parse("de")

        val compose = apply(CatalogEdit.Upsert(title, title.copy(values = title.values + (de to ResourceValue.Text("Überschrift"))))).generation!!
        assertEquals(listOf(app), compose.gradleFallback)
        assertEquals(emptyList<String>(), compose.written)
        assertEquals("the IDE does not write src/ of a Compose module", appBefore, Files.readString(appValuesDe))

        val android = apply(CatalogEdit.Upsert(label, label.copy(values = label.values + (LocaleTag.parse("en") to ResourceValue.Text("Name"))))).generation!!
        assertEquals(emptyList<ModulePath>(), android.gradleFallback)
        assertTrue(Files.readString(libValues), Files.readString(libValues).contains(">Name</string>"))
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
