package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.settings.KmpResourcesProjectSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path

internal class CatalogEditorTest : BasePlatformTestCase() {

    // Run off the EDT: CatalogEditor switches to the EDT for its write command.
    override fun runInDispatchThread(): Boolean = false

    private lateinit var catalogFile: Path

    override fun setUp() {
        super.setUp()
        catalogFile = Files.createTempDirectory("kmpres").resolve("kmp-resources.yml")
        Files.writeString(
            catalogFile,
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de-DE]
            strings:
              ":app/old_title": { modules: [":app"], values: { en-US: "Title", de-DE: "Titel" } }
              ":app/other": { modules: [":app"], values: { en-US: "Other", de-DE: "Andere" } }
            """.trimIndent(),
        )
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(catalogFile)
        KmpResourcesProjectSettings.getInstance(project).state.catalogPath = catalogFile.toString()
        KmpCatalogService.getInstance(project).requestReload()
    }

    private fun loaded(predicate: (CatalogState.Loaded) -> Boolean = { true }): CatalogState.Loaded = runBlocking {
        withTimeout(15_000) {
            // Light tests share one project: wait for *this* test's catalog, not the state left by a previous test.
            val dirName = catalogFile.parent.fileName.toString()
            KmpCatalogService.getInstance(project).state.first {
                it is CatalogState.Loaded && it.baseFile.parent.name == dirName && predicate(it)
            } as CatalogState.Loaded
        }
    }

    private fun editor() = CatalogEditor(
        project,
        referenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        xmlReferenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
    )

    fun testRenameUpdatesCatalogUsagesAndImportsInOneCommand() {
        lateinit var screenPath: String
        runInEdtAndWait {
            screenPath = myFixture.addFileToProject(
                "app/Screen.kt",
                """
                import app.generated.resources.old_title
                import app.generated.resources.Res

                fun title() = stringResource(Res.string.old_title)
                fun other() = Res.string.other
                """.trimIndent(),
            ).virtualFile.path
        }
        val old = loaded().catalog.entries.getValue(":app/old_title")

        val result = runBlocking { editor().apply(CatalogEdit.Upsert(old, old.copy(id = ":app/new_title", name = "new_title"))) }

        assertTrue(result is EditResult.Applied)
        assertEquals("usage + import", 2, (result as EditResult.Applied).renamedReferences)
        val yaml = Files.readString(catalogFile)
        assertTrue(yaml.contains("\":app/new_title\":"))
        assertFalse(yaml.contains("old_title"))
        val kotlin = runBlocking { readAction { myFixture.psiManager.findFile(myFixture.tempDirFixture.getFile("app/Screen.kt")!!)!!.text } }
        assertTrue(kotlin, kotlin.contains("import app.generated.resources.new_title"))
        assertTrue(kotlin, kotlin.contains("stringResource(Res.string.new_title)"))
        assertTrue("other references stay untouched", kotlin.contains("Res.string.other"))
        assertTrue(screenPath.isNotEmpty())

        assertTrue(loaded { ":app/new_title" in it.catalog.entries }.catalog.entries.containsKey(":app/new_title"))
    }

    fun testRenameUpdatesAndroidReferencesInKotlinAndXml() {
        val sources = mapOf(
            "app/src/main/kotlin/MainActivity.kt" to """
                fun a() = getString(R.string.old_title)
                fun b() = getString(demo.app.R.string.old_title)
                fun c() = getString(android.R.string.old_title)
                fun d() = resources.getQuantityString(R.plurals.old_title, 1)
            """.trimIndent(),
            "app/src/main/res/layout/main.xml" to """
                <TextView xmlns:android="http://schemas.android.com/apk/res/android"
                    android:text="@string/old_title" android:hint="@string/old_title_suffix" android:contentDescription="@plurals/old_title"/>
            """.trimIndent(),
            "app/src/main/AndroidManifest.xml" to """<manifest><application android:label="@string/old_title"/></manifest>""",
            "app/src/main/res/values/strings.xml" to """
                <!-- Generated by KMP Resources from kmp-resources.yml. -->
                <resources><string name="alias">@string/old_title</string></resources>
            """.trimIndent(),
        )
        runInEdtAndWait { sources.forEach { (path, text) -> myFixture.addFileToProject(path, text) } }
        val old = loaded().catalog.entries.getValue(":app/old_title")

        val result = runBlocking { editor().apply(CatalogEdit.Upsert(old, old.copy(id = ":app/new_title", name = "new_title"))) }

        assertEquals("2 Kotlin + 2 XML references", 4, (result as EditResult.Applied).renamedReferences)
        val text = sources.keys.associateWith { path ->
            runBlocking { readAction { FileDocumentManager.getInstance().getDocument(myFixture.tempDirFixture.getFile(path)!!)!!.text } }
        }
        val kotlin = text.getValue("app/src/main/kotlin/MainActivity.kt")
        assertTrue(kotlin, kotlin.contains("getString(R.string.new_title)"))
        assertTrue(kotlin, kotlin.contains("getString(demo.app.R.string.new_title)"))
        assertTrue("platform resources are not ours", kotlin.contains("android.R.string.old_title"))
        assertTrue("other resource types keep their name", kotlin.contains("R.plurals.old_title"))
        val layout = text.getValue("app/src/main/res/layout/main.xml")
        assertTrue(layout, layout.contains("android:text=\"@string/new_title\""))
        assertTrue(layout, layout.contains("@string/old_title_suffix"))
        assertTrue(layout, layout.contains("@plurals/old_title"))
        assertTrue(text.getValue("app/src/main/AndroidManifest.xml").contains("@string/new_title"))
        assertTrue("generated files are regenerated, not edited", text.getValue("app/src/main/res/values/strings.xml").contains("@string/old_title"))
    }

    fun testRenameSkipsGeneratedAccessorsInBuildDirectory() {
        val generatedSource = """
            package app.generated.resources

            val Res.string.old_title: StringResource get() = TODO()
        """.trimIndent()
        runInEdtAndWait {
            myFixture.addFileToProject("app/build.gradle.kts", "")
            myFixture.addFileToProject("app/build/generated/compose/resourceGenerator/kotlin/String0.commonMain.kt", generatedSource)
            myFixture.addFileToProject("app/src/build/Uses.kt", "fun t() = Res.string.old_title")
        }
        val old = loaded().catalog.entries.getValue(":app/old_title")

        val result = runBlocking { editor().apply(CatalogEdit.Upsert(old, old.copy(id = ":app/new_title", name = "new_title"))) }

        assertEquals("only the source file, not the generated one", 1, (result as EditResult.Applied).renamedReferences)
        val texts = runBlocking {
            readAction {
                listOf("app/build/generated/compose/resourceGenerator/kotlin/String0.commonMain.kt", "app/src/build/Uses.kt")
                    .map { myFixture.psiManager.findFile(myFixture.tempDirFixture.getFile(it)!!)!!.text }
            }
        }
        assertEquals("generated accessors stay untouched", generatedSource, texts[0])
        assertTrue("a source package named 'build' is still renamed", texts[1].contains("Res.string.new_title"))
    }

    fun testUndoRestoresCatalogAndCodeOfARename() {
        val screen = "fun title() = Res.string.old_title"
        runInEdtAndWait { myFixture.addFileToProject("app/Undo.kt", screen) }
        val old = loaded().catalog.entries.getValue(":app/old_title")
        runBlocking { editor().apply(CatalogEdit.Upsert(old, old.copy(id = ":app/new_title", name = "new_title"))) }

        runInEdtAndWait {
            val undo = UndoManager.getInstance(project)
            assertTrue(undo.isUndoAvailable(null))
            undo.undo(null)
        }

        val (yaml, kotlin) = runBlocking {
            readAction {
                val catalogDoc = FileDocumentManager.getInstance()
                    .getDocument(LocalFileSystem.getInstance().findFileByNioFile(catalogFile)!!)!!.text
                // Read the document, not the PSI: undo changes documents, PSI is only committed later.
                catalogDoc to FileDocumentManager.getInstance().getDocument(myFixture.tempDirFixture.getFile("app/Undo.kt")!!)!!.text
            }
        }
        assertTrue(yaml, yaml.contains("\":app/old_title\":"))
        assertFalse(yaml, yaml.contains("new_title"))
        assertEquals(screen, kotlin)
        // The undo hook saves the restored catalog so Gradle regenerates from it.
        runInEdtAndWait { com.intellij.util.ui.UIUtil.dispatchAllInvocationEvents() }
        assertTrue(Files.readString(catalogFile).contains("\":app/old_title\":"))
    }

    fun testMergeCombinesModulesAndRenamesReferencesOfTheOtherName() {
        runInEdtAndWait {
            myFixture.addFileToProject("app/Merge.kt", "fun a() = Res.string.old_title\nfun b() = Res.string.other")
        }
        val state = loaded()
        val title = state.catalog.entries.getValue(":app/old_title")
        val other = state.catalog.entries.getValue(":app/other")
        val merged = title.copy(id = ":app/old_title", modules = listOf(dev.robdoes.kmpresources.core.model.ModulePath.parse(":app")))

        val result = runBlocking { editor().apply(CatalogEdit.Merge(listOf(title, other), merged)) }

        assertEquals("only references to the other name are renamed", 1, (result as EditResult.Applied).renamedReferences)
        val yaml = Files.readString(catalogFile)
        assertTrue(yaml, yaml.contains("\":app/old_title\":"))
        assertFalse(yaml, yaml.contains("\":app/other\":"))
        val kotlin = runBlocking { readAction { FileDocumentManager.getInstance().getDocument(myFixture.tempDirFixture.getFile("app/Merge.kt")!!)!!.text } }
        assertEquals("fun a() = Res.string.old_title\nfun b() = Res.string.old_title", kotlin)
    }

    fun testMergeRejectsChangedSourcesAndMixedTypes() {
        val state = loaded()
        val title = state.catalog.entries.getValue(":app/old_title")
        val other = state.catalog.entries.getValue(":app/other")
        assertTrue(runBlocking { editor().apply(CatalogEdit.Merge(listOf(title, other.copy(context = "stale")), title)) } is EditResult.Rejected)
        val plural = other.copy(type = dev.robdoes.kmpresources.core.model.ResourceType.PLURAL)
        assertTrue(runBlocking { editor().apply(CatalogEdit.Merge(listOf(title, plural), title)) } is EditResult.Rejected)
    }

    fun testLocalesCanBeAddedAndRemovedButNotTheDefault() {
        loaded()
        val de = dev.robdoes.kmpresources.core.model.LocaleTag.parse("de-DE")
        val fr = dev.robdoes.kmpresources.core.model.LocaleTag.parse("fr")
        assertTrue(runBlocking { editor().apply(CatalogEdit.ChangeLocales(add = listOf(fr), remove = listOf(de))) } is EditResult.Applied)
        val yaml = Files.readString(catalogFile)
        assertTrue(yaml, yaml.contains("fr"))
        assertFalse("translations of the removed locale are gone", yaml.contains("de-DE") || yaml.contains("Titel"))

        val after = loaded { fr in it.catalog.locales }
        val en = after.catalog.defaultLocale
        assertTrue(runBlocking { editor().apply(CatalogEdit.ChangeLocales(add = emptyList(), remove = listOf(en))) } is EditResult.Rejected)
    }

    fun testReplaceAppliesSeveralChangesOrRejectsStaleOnes() {
        val state = loaded()
        val title = state.catalog.entries.getValue(":app/old_title")
        val other = state.catalog.entries.getValue(":app/other")
        val fresh = other.copy(id = ":app/fresh", name = "fresh")
        val changes = listOf(title to title.copy(context = "edited"), other to null, null to fresh)
        assertTrue(runBlocking { editor().apply(CatalogEdit.Replace(changes, "test")) } is EditResult.Applied)
        val yaml = Files.readString(catalogFile)
        assertTrue(yaml, yaml.contains("edited") && yaml.contains("\":app/fresh\":") && !yaml.contains("\":app/other\":"))
        loaded { ":app/fresh" in it.catalog.entries }
        assertTrue("same changes again are stale", runBlocking { editor().apply(CatalogEdit.Replace(changes, "test")) } is EditResult.Rejected)
    }

    fun testDefaultLocaleCanChangeAndFillsMissingTexts() {
        val state = loaded()
        val de = dev.robdoes.kmpresources.core.model.LocaleTag.parse("de-DE")
        val en = state.catalog.defaultLocale
        val fr = dev.robdoes.kmpresources.core.model.LocaleTag.parse("fr")
        assertTrue("new default cannot be removed",
            runBlocking { editor().apply(CatalogEdit.ChangeLocales(emptyList(), listOf(de), newDefault = de)) } is EditResult.Rejected)

        // Make the new (empty) locale fr the default and fill it from en-US.
        assertTrue(runBlocking { editor().apply(CatalogEdit.ChangeLocales(listOf(fr), emptyList(), newDefault = fr, fillMissingDefault = true)) } is EditResult.Applied)
        val after = loaded { it.catalog.defaultLocale == fr }.catalog
        assertEquals(after.entries.getValue(":app/old_title").values[en], after.entries.getValue(":app/old_title").values[fr])
    }

    fun testValueEditKeepsOtherEntriesAndRejectsStaleEdits() {
        val state = loaded()
        val other = state.catalog.entries.getValue(":app/other")
        val changed = other.copy(values = other.values + (other.values.keys.last() to dev.robdoes.kmpresources.core.model.ResourceValue.Text("Weitere")))

        assertTrue(runBlocking { editor().apply(CatalogEdit.Upsert(other, changed)) } is EditResult.Applied)
        val yaml = Files.readString(catalogFile)
        assertTrue(yaml.contains("de-DE: \"Weitere\""))
        assertTrue(yaml.contains("\":app/old_title\":"))

        loaded { it.catalog.entries[":app/other"] == changed }
        // Editing based on the outdated entry must not overwrite the newer content.
        assertTrue(runBlocking { editor().apply(CatalogEdit.Upsert(other, other.copy(context = "stale"))) } is EditResult.Rejected)
    }

    fun testDeleteRemovesEntries() {
        val entry = loaded().catalog.entries.getValue(":app/other")
        assertTrue(runBlocking { editor().apply(CatalogEdit.Delete(listOf(entry))) } is EditResult.Applied)
        val after = Files.readString(catalogFile)
        assertFalse(after, after.contains(":app/other"))
    }

    /** Replaces the test catalog by [base] (and [localeFiles], file name → content) in a new directory and loads it. */
    private fun useCatalog(base: String, localeFiles: Map<String, String> = emptyMap()) {
        val dir = Files.createTempDirectory("kmpres")
        catalogFile = dir.resolve("kmp-resources.yml")
        Files.writeString(catalogFile, base.trimIndent())
        localeFiles.forEach { (name, text) -> Files.writeString(dir.resolve(name), text.trimIndent()) }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)
        KmpResourcesProjectSettings.getInstance(project).state.catalogPath = catalogFile.toString()
        KmpCatalogService.getInstance(project).requestReload()
    }

    private fun catalogDirFiles(): Set<String> =
        Files.list(catalogFile.parent).use { files -> files.map { it.fileName.toString() }.toList().toSet() }

    fun testSaveAboveSplitThresholdKeepsInlineLayoutAndRecommendsSplit() {
        useCatalog(
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de-DE]
            settings:
              layout: auto
              splitThreshold: { maxEntries: 2, maxLocales: 4 }
            strings:
              ":app/a": { modules: [":app"], values: { en-US: "A", de-DE: "A" } }
              ":app/b": { modules: [":app"], values: { en-US: "B", de-DE: "B" } }
            """,
        )
        val state = loaded()
        assertTrue("at the threshold: no recommendation", state.problems.none { it.code == "split-recommended" })
        val other = state.catalog.entries.getValue(":app/b")

        // The third entry exceeds maxEntries = 2.
        val result = runBlocking { editor().apply(CatalogEdit.Upsert(null, other.copy(id = ":app/c", name = "c"))) }

        assertTrue(result is EditResult.Applied)
        assertEquals("no locale file is created", setOf("kmp-resources.yml"), catalogDirFiles())
        val yaml = Files.readString(catalogFile)
        assertTrue(yaml, yaml.contains("layout: auto") && yaml.contains("de-DE: \"B\""))
        val after = loaded { ":app/c" in it.catalog.entries }
        val recommendation = after.problems.single { it.code == "split-recommended" }
        assertTrue(recommendation.message, recommendation.message.contains("./gradlew kmpResourcesSplit"))
    }

    fun testSaveWithinSplitThresholdKeepsLocaleFilesAndRecommendsMerge() {
        useCatalog(
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de-DE]
            settings:
              layout: auto
              splitThreshold: { maxEntries: 500, maxLocales: 4 }
            strings:
              ":app/a": { modules: [":app"], values: { en-US: "A" } }
            """,
            mapOf("kmp-resources.de-DE.yml" to "strings:\n  \":app/a\": \"A-de\"\n"),
        )
        val state = loaded()
        assertEquals(dev.robdoes.kmpresources.core.yaml.CatalogLayout.SPLIT, state.layout)
        val entry = state.catalog.entries.getValue(":app/a")

        val result = runBlocking { editor().apply(CatalogEdit.Upsert(entry, entry.copy(context = "edited"))) }

        assertTrue(result is EditResult.Applied)
        assertEquals("the locale file is kept", setOf("kmp-resources.yml", "kmp-resources.de-DE.yml"), catalogDirFiles())
        assertTrue(Files.readString(catalogFile.resolveSibling("kmp-resources.de-DE.yml")).contains("A-de"))
        val after = loaded { it.catalog.entries[":app/a"]?.context == "edited" }
        val recommendation = after.problems.single { it.code == "merge-recommended" }
        assertTrue(recommendation.message, recommendation.message.contains("./gradlew kmpResourcesMerge"))
    }
}
