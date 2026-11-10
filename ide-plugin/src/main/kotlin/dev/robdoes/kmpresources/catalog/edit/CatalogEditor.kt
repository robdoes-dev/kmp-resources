package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.command.undo.BasicUndoableAction
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.ide.refactoring.KotlinImportUpdater
import dev.robdoes.kmpresources.ide.refactoring.KotlinUsageUpdater
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory

/** A change to the catalog made in the IDE. */
internal sealed interface CatalogEdit {

    /** Undo / command name shown in Edit → Undo. */
    val commandName: String

    /** Creates [new] or replaces [old] with [new]. If the resource name changes, code references are renamed. */
    data class Upsert(val old: CatalogEntry?, val new: CatalogEntry) : CatalogEdit {
        override val commandName: String
            get() = when {
                old == null -> message("catalog.command.add", new.name)
                old.name != new.name -> message("catalog.command.rename", old.name, new.name)
                else -> message("catalog.command.edit", new.name)
            }
    }

    /** Removes [entries] from the catalog. Code references are not touched (the IDE marks them as unresolved). */
    data class Delete(val entries: List<CatalogEntry>) : CatalogEdit {
        override val commandName: String get() = message("catalog.command.delete", entries.size)
    }
}

/** Outcome of [CatalogEditor.apply]. */
internal sealed interface EditResult {
    data class Applied(val affectedModules: List<ModulePath>, val renamedReferences: Int) : EditResult
    data class Rejected(val reason: String) : EditResult
}

/**
 * Applies [CatalogEdit]s: rewrites the catalog files and, for renames, the `Res.*` references and imports in the
 * affected modules, all in one undoable command. Afterwards the affected modules are regenerated if auto-sync is
 * enabled.
 */
internal class CatalogEditor(
    private val project: Project,
    /** Where to look for code references of the given modules; replaceable in tests. */
    private val referenceScope: (Project, Collection<ModulePath>) -> GlobalSearchScope = ProjectModules::scope,
) {

    suspend fun apply(edit: CatalogEdit): EditResult {
        val state = KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded
            ?: return EditResult.Rejected(message("catalog.edit.not.loaded"))
        val catalog = state.catalog
        val updated = applyTo(catalog, edit) ?: return EditResult.Rejected(message("catalog.edit.conflict"))
        val fileNames = CatalogFileNames(state.baseFile.nameWithoutExtension)
        val files = CatalogWriter(fileNames).write(updated)

        val rename = (edit as? CatalogEdit.Upsert)?.takeIf { it.old != null && it.old.name != it.new.name }
        val references = rename?.let { findReferencingFiles(it.old!!) }.orEmpty()

        val affected = affectedModules(edit)
        writeCommandAction(project, edit.commandName) {
            val documents = PsiDocumentManager.getInstance(project)
            documents.commitAllDocuments()
            val catalogFiles = writeCatalogFiles(state, fileNames, files)
            registerResyncOnUndo(catalogFiles, affected)
            if (rename != null) {
                val factory = KtPsiFactory(project)
                val old = rename.old!!
                val oldAccessor = old.name.replace('.', '_')
                val newAccessor = rename.new.name.replace('.', '_')
                references.mapNotNull { it.element }.forEach { ktFile ->
                    KotlinUsageUpdater.updateUsages(ktFile, factory, old.type.xmlTag, oldAccessor, newAccessor)
                    KotlinImportUpdater.updateImports(ktFile, factory, oldAccessor, newAccessor)
                }
            }
            documents.commitAllDocuments()
        }

        KmpCatalogService.getInstance(project).requestReload()
        if (KmpResourcesSettings.getInstance().state.autoSyncAfterSave) GradleResourceSync.sync(project, affected)
        return EditResult.Applied(affected, references.size)
    }

    /**
     * Must run inside the write command. Adds an undoable action bound to the catalog documents, so that undo and
     * redo of this command bring the generated XML back in line with the catalog.
     *
     * The XML is written by Gradle outside the command and therefore not part of the undo group. Without this hook,
     * undo would revert catalog and code but leave the renamed key in the XML, so the code no longer compiles.
     */
    private fun registerResyncOnUndo(catalogFiles: List<VirtualFile>, modules: List<ModulePath>) {
        if (catalogFiles.isEmpty() || modules.isEmpty()) return
        val references = catalogFiles.map { DocumentReferenceManager.getInstance().create(it) }.toTypedArray()
        UndoManager.getInstance(project).undoableActionPerformed(object : BasicUndoableAction(*references) {
            override fun undo() = scheduleResync(catalogFiles, modules)
            override fun redo() = scheduleResync(catalogFiles, modules)
        })
    }

    /**
     * Runs after the whole undo/redo has finished: saves the restored catalog (Gradle reads it from disk), reloads
     * the table and regenerates the affected modules.
     */
    private fun scheduleResync(catalogFiles: List<VirtualFile>, modules: List<ModulePath>) {
        ApplicationManager.getApplication().invokeLater({
            val documentManager = FileDocumentManager.getInstance()
            catalogFiles.filter { it.isValid }.mapNotNull { documentManager.getCachedDocument(it) }
                .forEach { documentManager.saveDocument(it) }
            KmpCatalogService.getInstance(project).requestReload()
            if (KmpResourcesSettings.getInstance().state.autoSyncAfterSave) GradleResourceSync.sync(project, modules)
        }, project.disposed)
    }

    /** The catalog after [edit], or `null` if the edit no longer fits (e.g. the entry was changed meanwhile). */
    private fun applyTo(catalog: Catalog, edit: CatalogEdit): Catalog? = when (edit) {
        is CatalogEdit.Upsert -> {
            val old = edit.old
            when {
                old != null && catalog.entries[old.id] != old -> null
                old == null && edit.new.id in catalog.entries -> null
                old != null && old.id != edit.new.id && edit.new.id in catalog.entries -> null
                else -> catalog.copy(entries = (catalog.entries - (old?.id ?: edit.new.id) + (edit.new.id to edit.new)).toSortedMap())
            }
        }
        is CatalogEdit.Delete -> catalog.copy(entries = catalog.entries - edit.entries.map { it.id }.toSet())
    }

    private fun affectedModules(edit: CatalogEdit): List<ModulePath> = when (edit) {
        is CatalogEdit.Upsert -> (edit.old?.modules.orEmpty() + edit.new.modules)
        is CatalogEdit.Delete -> edit.entries.flatMap { it.modules }
    }.distinct().sorted()

    /** Kotlin files in the old modules that mention the old accessor (candidates; the updater checks exact references). */
    private suspend fun findReferencingFiles(old: CatalogEntry): List<SmartPsiElementPointer<KtFile>> = smartReadAction(project) {
        val accessor = old.name.replace('.', '_')
        val psiManager = PsiManager.getInstance(project)
        val pointers = SmartPointerManager.getInstance(project)
        val result = mutableListOf<SmartPsiElementPointer<KtFile>>()
        PsiSearchHelper.getInstance(project).processAllFilesWithWord(accessor, referenceScope(project, old.modules), { psiFile ->
            // Generated accessors (build/generated/...) are rewritten by the next Gradle run, never by us.
            if (psiFile.fileType == KotlinFileType.INSTANCE && !ProjectModules.isGenerated(project, psiFile.virtualFile)) {
                (psiManager.findFile(psiFile.virtualFile) as? KtFile)?.let { result += pointers.createSmartPsiElementPointer(it) }
            }
            true
        }, true)
        result
    }

    /**
     * Must run inside a write command. Creates, updates and deletes catalog files as needed.
     *
     * @return the catalog files that exist after writing.
     */
    private fun writeCatalogFiles(state: CatalogState.Loaded, fileNames: CatalogFileNames, files: Map<String, String>): List<VirtualFile> {
        val dir = state.baseFile.parent
        val documentManager = FileDocumentManager.getInstance()
        // Locale files that the new layout no longer uses (e.g. switched back to inline).
        (listOf(state.baseFile) + state.localeFiles).filter { it.isValid && it.name !in files && fileNames.isCatalogFile(it.name) }
            .forEach { it.delete(this) }
        return files.map { (name, content) ->
            val file: VirtualFile = dir.findChild(name) ?: dir.createChildData(this, name)
            documentManager.getDocument(file)?.let { document ->
                replaceMinimal(document, content)
                documentManager.saveDocument(document) // Gradle reads the file from disk
            }
            file
        }
    }

    /** Replaces only the changed region, so undo, caret and VCS gutter stay precise. */
    private fun replaceMinimal(document: Document, newText: String) {
        val old = document.charsSequence
        if (old.contentEquals(newText)) return
        var prefix = 0
        val max = minOf(old.length, newText.length)
        while (prefix < max && old[prefix] == newText[prefix]) prefix++
        var suffix = 0
        while (suffix < max - prefix && old[old.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
        document.replaceString(prefix, old.length - suffix, newText.substring(prefix, newText.length - suffix))
    }
}
