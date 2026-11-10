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

    private fun editor() = CatalogEditor(project) { p, _ -> GlobalSearchScope.projectScope(p) }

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
        assertEquals(1, (result as EditResult.Applied).renamedReferences)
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
}
