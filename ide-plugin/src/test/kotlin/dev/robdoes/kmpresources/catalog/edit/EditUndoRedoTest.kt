package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

/**
 * Undo, redo and the accessor form of dotted names (docs/ide/editing-and-rename.md).
 */
internal class EditUndoRedoTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private val catalogYaml = """
        schemaVersion: 1
        defaultLocale: en
        locales: [en]
        strings:
          ":app/old_title": { modules: [":app"], values: { en: "Title" } }
          ":app/settings.title": { modules: [":app"], values: { en: "Settings" } }
          ":app/other": { modules: [":app"], values: { en: "Other" } }
        """

    private lateinit var catalogFile: Path

    private fun load(): CatalogState.Loaded = CatalogTestSupport.useCatalog(project, catalogYaml).also {
        catalogFile = Path.of(it.baseFile.path)
    }

    private fun editor() = CatalogEditor(
        project,
        referenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
        xmlReferenceScope = { p, _ -> GlobalSearchScope.projectScope(p) },
    )

    private fun document(path: String): String = runBlocking {
        readAction { FileDocumentManager.getInstance().getDocument(myFixture.tempDirFixture.getFile(path)!!)!!.text }
    }

    private fun catalogDocument(): String = runBlocking {
        readAction { FileDocumentManager.getInstance().getDocument(LocalFileSystem.getInstance().findFileByNioFile(catalogFile)!!)!!.text }
    }

    /** Lets the undo/redo follow-up (save of the restored files) run. */
    private fun flushEdt() = runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }

    /**
     * editing-and-rename.md:86-88 – "*Edit → Undo* reverts the catalog, the generated XML **and** the code changes of
     * the rename in one step. The plugin then saves the restored files … so XML, accessors and code are consistent
     * after an undo – and after a redo."
     */
    fun testRedoAfterUndoRestoresTheRenameInCatalogAndCode() {
        runInEdtAndWait { myFixture.addFileToProject("app/Redo.kt", "fun title() = Res.string.old_title") }
        val old = load().catalog.entries.getValue(":app/old_title")
        val result = runBlocking { editor().apply(CatalogEdit.Upsert(old, old.copy(id = ":app/new_title", name = "new_title"))) }
        assertTrue(result is EditResult.Applied)

        runInEdtAndWait { UndoManager.getInstance(project).undo(null) }
        flushEdt()
        assertEquals("fun title() = Res.string.old_title", document("app/Redo.kt"))

        runInEdtAndWait {
            val undo = UndoManager.getInstance(project)
            assertTrue("redo is available after undo", undo.isRedoAvailable(null))
            undo.redo(null)
        }
        flushEdt()

        assertEquals("fun title() = Res.string.new_title", document("app/Redo.kt"))
        val yaml = catalogDocument()
        assertTrue(yaml, yaml.contains("\":app/new_title\":"))
        assertFalse(yaml, yaml.contains("old_title"))
        val disk = Files.readString(catalogFile)
        assertTrue("the redone catalog is saved to disk: $disk", disk.contains("\":app/new_title\":") && !disk.contains("old_title"))
    }

    /**
     * editing-and-rename.md:91-92 – "A name `settings.title` is used in code as `Res.string.settings_title`. Renaming
     * updates the accessor form."
     */
    fun testRenamingADottedNameUpdatesTheAccessorForm() {
        val source = """
            import app.generated.resources.Res
            import app.generated.resources.settings_title

            fun title() = Res.string.settings_title
        """.trimIndent()
        runInEdtAndWait { myFixture.addFileToProject("app/Dotted.kt", source) }
        val old = load().catalog.entries.getValue(":app/settings.title")

        val result = runBlocking { editor().apply(CatalogEdit.Upsert(old, old.copy(id = ":app/settings.heading", name = "settings.heading"))) }

        assertEquals("import + usage", 2, (result as EditResult.Applied).renamedReferences)
        val kotlin = document("app/Dotted.kt")
        assertTrue(kotlin, kotlin.contains("import app.generated.resources.settings_heading"))
        assertTrue(kotlin, kotlin.contains("Res.string.settings_heading"))
        assertFalse("the dotted name never appears in code: $kotlin", kotlin.contains("settings.heading"))
    }

    /**
     * editing-and-rename.md:134-136 – "Deleting removes them from the catalog and from the generated resources.
     * **Code references are not changed** … Deleting can be undone."
     */
    fun testDeleteKeepsCodeAndCanBeUndone() {
        runInEdtAndWait { myFixture.addFileToProject("app/Delete.kt", "fun o() = Res.string.other") }
        val entry = load().catalog.entries.getValue(":app/other")

        val result = runBlocking { editor().apply(CatalogEdit.Delete(listOf(entry))) }

        assertEquals(0, (result as EditResult.Applied).renamedReferences)
        assertEquals("code references are not changed", "fun o() = Res.string.other", document("app/Delete.kt"))
        assertFalse(Files.readString(catalogFile).contains(":app/other"))

        runInEdtAndWait {
            val undo = UndoManager.getInstance(project)
            assertTrue("delete is undoable", undo.isUndoAvailable(null))
            undo.undo(null)
        }
        flushEdt()

        assertTrue(catalogDocument().contains("\":app/other\":"))
        assertTrue("the restored catalog is saved to disk", Files.readString(catalogFile).contains("\":app/other\":"))
    }
}
