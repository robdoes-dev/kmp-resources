package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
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
import com.intellij.psi.search.GlobalSearchScope
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.ide.refactoring.ResourceReferences
import dev.robdoes.kmpresources.settings.KmpResourcesSettings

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

    /**
     * Replaces [sources] by the single entry [result] (same type, all their modules). Code references to sources
     * with another name than [result] are renamed to it.
     */
    data class Merge(val sources: List<CatalogEntry>, val result: CatalogEntry) : CatalogEdit {
        override val commandName: String get() = message("catalog.command.merge", sources.size, result.name)
    }

    /**
     * Applies several entry changes at once (`before` → `after`; `null` before = add, `null` after = delete), e.g. hand
     * edits of a generated file taken over into the catalog. Code references are not renamed.
     */
    data class Replace(val changes: List<Pair<CatalogEntry?, CatalogEntry?>>, override val commandName: String) : CatalogEdit

    /**
     * Adds and removes locales and optionally changes the default locale. Removing a locale deletes its translations
     * from every entry; the (new) default locale cannot be removed. The generated `values-<locale>` files follow with
     * the next sync.
     *
     * @property newDefault the new default locale (rendered into `values/`), or `null` to keep it.
     * @property fillMissingDefault give entries without a text in [newDefault] the text of the previous default
     *   locale, so they keep being generated.
     */
    data class ChangeLocales(
        val add: List<LocaleTag>,
        val remove: List<LocaleTag>,
        val newDefault: LocaleTag? = null,
        val fillMissingDefault: Boolean = false,
    ) : CatalogEdit {
        override val commandName: String
            get() = message("catalog.command.locales", (add.map { "+$it" } + remove.map { "−$it" } + listOfNotNull(newDefault?.let { "★$it" })).joinToString(" "))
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
    /**
     * Where to look for Kotlin references to a renamed entry: the whole project, because modules that depend on the
     * entry's modules use its accessors too. Each candidate is resolved and only renamed if it belongs to the entry.
     * Replaceable in tests.
     */
    private val referenceScope: (Project, Collection<ModulePath>) -> GlobalSearchScope = { p, _ -> GlobalSearchScope.projectScope(p) },
    /** Where to look for Android XML references (`@string/…`) to a renamed entry: its modules. Replaceable in tests. */
    private val xmlReferenceScope: (Project, Collection<ModulePath>) -> GlobalSearchScope = ProjectModules::scope,
) {

    suspend fun apply(edit: CatalogEdit): EditResult {
        val state = KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded
            ?: return EditResult.Rejected(message("catalog.edit.not.loaded"))
        val catalog = state.catalog
        val updated = applyTo(catalog, edit) ?: return EditResult.Rejected(message("catalog.edit.conflict"))
        val fileNames = CatalogFileNames(state.baseFile.nameWithoutExtension)
        val files = CatalogWriter(fileNames).write(updated)

        // Entries whose code references follow a new name, resolved before the write command.
        val renames = renamesOf(edit).map { (entry, newName) -> Triple(entry, newName, findReferences(entry)) }

        val affected = affectedModules(edit, catalog)
        var renamed = 0
        writeCommandAction(project, edit.commandName) {
            // Undoable from any editor (the Kotlin file the rename started in, a generated XML), not only the YAML.
            CommandProcessor.getInstance().markCurrentCommandAsGlobal(project)
            val documents = PsiDocumentManager.getInstance(project)
            documents.commitAllDocuments()
            val catalogFiles = writeCatalogFiles(state, fileNames, files)
            registerResyncOnUndo(catalogFiles, affected)
            renames.forEach { (entry, newName, references) -> renamed += ResourceReferences.rename(project, references, entry, newName) }
            documents.commitAllDocuments()
        }

        KmpCatalogService.getInstance(project).requestReload()
        if (KmpResourcesSettings.getInstance().state.autoSyncAfterSave) GradleResourceSync.sync(project, affected)
        return EditResult.Applied(affected, renamed)
    }

    /**
     * Renames code references only, without touching the catalog: used when keys were renamed outside the IDE (the
     * catalog already has the new names). [renames] pairs the previous entry with its new name. One undoable command;
     * the modules are regenerated afterwards if auto-sync is enabled.
     *
     * @return the number of renamed references.
     */
    suspend fun renameReferences(renames: List<Pair<CatalogEntry, String>>): Int {
        if (renames.isEmpty()) return 0
        val found = renames.map { (entry, newName) -> Triple(entry, newName, findReferences(entry)) }
        var renamed = 0
        writeCommandAction(project, message("catalog.command.external.rename", renames.size)) {
            CommandProcessor.getInstance().markCurrentCommandAsGlobal(project)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            found.forEach { (entry, newName, references) -> renamed += ResourceReferences.rename(project, references, entry, newName) }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        if (KmpResourcesSettings.getInstance().state.autoSyncAfterSave) GradleResourceSync.sync(project, renames.flatMap { it.first.modules })
        return renamed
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
        is CatalogEdit.Merge -> {
            val sourceIds = edit.sources.map { it.id }.toSet()
            when {
                edit.sources.size < 2 || edit.sources.any { catalog.entries[it.id] != it } -> null
                edit.sources.any { it.type != edit.result.type } -> null
                edit.result.id in catalog.entries && edit.result.id !in sourceIds -> null
                else -> catalog.copy(entries = (catalog.entries - sourceIds + (edit.result.id to edit.result)).toSortedMap())
            }
        }
        is CatalogEdit.Replace -> {
            var entries: Map<String, CatalogEntry> = catalog.entries
            var valid = true
            for ((before, after) in edit.changes) {
                if (before != null) {
                    if (entries[before.id] != before) valid = false
                    entries = entries - before.id
                }
                if (after != null) {
                    if (after.id in entries) valid = false
                    entries = entries + (after.id to after)
                }
            }
            if (valid) catalog.copy(entries = entries.toSortedMap()) else null
        }
        is CatalogEdit.ChangeLocales -> {
            val default = edit.newDefault ?: catalog.defaultLocale
            val locales = catalog.locales.filterNot { it in edit.remove } + edit.add
            when {
                default in edit.remove || default !in locales -> null
                edit.newDefault == null && catalog.defaultLocale in edit.remove -> null
                edit.add.any { it in catalog.locales } || edit.remove.any { it !in catalog.locales } -> null
                else -> {
                    val removed = edit.remove.toSet()
                    val previousDefault = catalog.defaultLocale
                    catalog.copy(
                        defaultLocale = default,
                        locales = locales,
                        entries = catalog.entries.mapValues { (_, entry) ->
                            var values = entry.values
                            if (edit.fillMissingDefault && default !in values) values[previousDefault]?.let { values = values + (default to it) }
                            values = values.filterKeys { it !in removed }
                            if (values == entry.values) entry else entry.copy(values = values)
                        }.toSortedMap(),
                    )
                }
            }
        }
    }

    /** Entries of [edit] whose code references must be renamed, with their new name. */
    private fun renamesOf(edit: CatalogEdit): List<Pair<CatalogEntry, String>> = when (edit) {
        is CatalogEdit.Upsert -> listOfNotNull(edit.old?.takeIf { it.name != edit.new.name }?.let { it to edit.new.name })
        is CatalogEdit.Merge -> edit.sources.filter { it.name != edit.result.name }.map { it to edit.result.name }
        // Renames taken over from a hand-edited generated XML: code that still uses the old name follows.
        is CatalogEdit.Replace -> edit.changes.mapNotNull { (before, after) ->
            if (before != null && after != null && before.name != after.name) before to after.name else null
        }
        is CatalogEdit.Delete, is CatalogEdit.ChangeLocales -> emptyList()
    }

    private fun affectedModules(edit: CatalogEdit, catalog: Catalog): List<ModulePath> = when (edit) {
        is CatalogEdit.Upsert -> (edit.old?.modules.orEmpty() + edit.new.modules)
        is CatalogEdit.Delete -> edit.entries.flatMap { it.modules }
        is CatalogEdit.Merge -> edit.sources.flatMap { it.modules } + edit.result.modules
        is CatalogEdit.Replace -> edit.changes.flatMap { (before, after) -> before?.modules.orEmpty() + after?.modules.orEmpty() }
        // A locale change touches every generated module.
        is CatalogEdit.ChangeLocales -> catalog.modules
    }.distinct().sorted()

    /** Code and XML references to [old] (see [ResourceReferences.find]), resolved before the write command. */
    private suspend fun findReferences(old: CatalogEntry): List<ResourceReferences.Reference> = smartReadAction(project) {
        ResourceReferences.find(project, old, referenceScope(project, old.modules), xmlReferenceScope(project, old.modules))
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
