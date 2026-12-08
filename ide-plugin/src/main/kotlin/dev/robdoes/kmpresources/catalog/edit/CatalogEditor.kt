package dev.robdoes.kmpresources.catalog.edit

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.command.undo.BasicUndoableAction
import com.intellij.openapi.command.undo.DocumentReference
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.search.GlobalSearchScope
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.XmlNamespaces
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.refactoring.ResourceReferences
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
     * edits of a generated file taken over into the catalog, together with changes of the catalog's namespace
     * declarations ([namespaces]). Code references of renamed entries follow.
     */
    data class Replace(
        val changes: List<Pair<CatalogEntry?, CatalogEntry?>>,
        override val commandName: String,
        val namespaces: List<ManualEdits.NamespaceChange> = emptyList(),
    ) : CatalogEdit

    /**
     * Adds and removes locales and optionally changes the default locale. Removing a locale deletes its translations
     * from every entry; the (new) default locale cannot be removed. The IDE deletes the generated `values-<locale>`
     * files in the same undoable step (see GeneratedResources).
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
    /**
     * @property generation what happened to the generated XML of [affectedModules], or `null` if regenerating after
     *   saving is disabled in the settings.
     */
    data class Applied(val affectedModules: List<ModulePath>, val renamedReferences: Int, val generation: GenerationReport? = null) : EditResult
    data class Rejected(val reason: String) : EditResult
}

/**
 * Applies [CatalogEdit]s: rewrites the catalog files, for renames the `Res.*` references and imports, and – if
 * regenerating after saving is enabled – the generated XML of the affected modules, all in one undoable command (see
 * [GeneratedResources]). Gradle is only started for modules the IDE cannot generate itself and, through
 * [ResAccessorUpdates], when the `Res.*` accessor names of a Compose Multiplatform module change.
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
    /** Writes the generated XML; replaceable in tests (module directories outside the light test project). */
    private val generatedResources: GeneratedResources = GeneratedResources(project),
    /**
     * Receives the Compose modules and source sets whose `Res.*` accessors changed (see
     * [GenerationReport.accessorSourceSets]); replaceable in tests.
     */
    private val accessorUpdates: (Map<ModulePath, Set<String>>) -> Unit = { ResAccessorUpdates.getInstance(project).request(it) },
) {

    suspend fun apply(edit: CatalogEdit): EditResult {
        val state = KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded
            ?: return EditResult.Rejected(message("catalog.edit.not.loaded"))
        val catalog = state.catalog
        val updated = applyTo(catalog, edit) ?: return EditResult.Rejected(message("catalog.edit.conflict"))
        val fileNames = CatalogFileNames(state.baseFile.nameWithoutExtension)
        // `layout: auto` keeps the layout on disk; crossing the split threshold only shows a recommendation.
        val files = CatalogWriter(fileNames).write(updated, CatalogLayout.resolve(updated, state.layout))

        // Entries whose code references follow a new name, resolved before the write command.
        val renames = renamesOf(edit).map { (entry, newName) -> Triple(entry, newName, findReferences(entry)) }

        val affected = affectedModules(edit, catalog)
        val generate = KmpResourcesSettings.getInstance().state.autoSyncAfterSave
        val blocked = if (generate) blockingProblems(updated, affected, fileNames, state) else emptyMap()
        var renamed = 0
        var report: GenerationReport? = null
        writeCommandAction(project, edit.commandName) {
            // Undoable from any editor (the Kotlin file the rename started in, a generated XML), not only the YAML.
            CommandProcessor.getInstance().markCurrentCommandAsGlobal(project)
            val documents = PsiDocumentManager.getInstance(project)
            documents.commitAllDocuments()
            val catalogFiles = writeCatalogFiles(state, fileNames, files)
            renames.forEach { (entry, newName, references) -> renamed += ResourceReferences.rename(project, references, entry, newName) }
            if (generate) report = generatedResources.regenerate(catalog, updated, affected, state.baseFile.name, blocked)
            registerFollowUpOnUndo(catalogFiles, report)
            documents.commitAllDocuments()
        }

        KmpCatalogService.getInstance(project).requestReload()
        report?.let { followUp(it, notifySkipped = true) }
        return EditResult.Applied(affected, renamed, report)
    }

    /**
     * Regenerates the XML of [modules] from the current catalog without changing it, in one undoable command: after
     * the catalog was changed outside the IDE, or to discard hand edits of generated files ([overwriteModified]).
     *
     * @param previous the catalog the generated files were made from, to detect changed `Res.*` accessor names;
     *   `null` if unknown (then every Compose Multiplatform module counts as changed).
     * @return the report, or `null` if no catalog is loaded.
     */
    suspend fun regenerate(modules: Collection<ModulePath>, previous: Catalog?, commandName: String, overwriteModified: Boolean = false): GenerationReport? {
        val state = KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded ?: return null
        val fileNames = CatalogFileNames(state.baseFile.nameWithoutExtension)
        val blocked = blockingProblems(state.catalog, modules, fileNames, state)
        lateinit var report: GenerationReport
        writeCommandAction(project, commandName) {
            CommandProcessor.getInstance().markCurrentCommandAsGlobal(project)
            report = generatedResources.regenerate(previous, state.catalog, modules, state.baseFile.name, blocked, overwriteModified)
            registerFollowUpOnUndo(emptyList(), report)
        }
        followUp(report, notifySkipped = true, overwriteModified = overwriteModified)
        return report
    }

    /** Validates [catalog] off the EDT (it can be large) for the modules about to be generated. */
    private suspend fun blockingProblems(catalog: Catalog, modules: Collection<ModulePath>, fileNames: CatalogFileNames, state: CatalogState.Loaded) =
        withContext(Dispatchers.Default) { generatedResources.blockingProblems(catalog, modules, fileNames, state.layout) }

    /**
     * Starts what the IDE cannot do itself after XML was generated: `kmpResourcesSync` for modules it could not
     * generate, and – through [accessorUpdates] ([ResAccessorUpdates]: batched, never two runs at a time) – the
     * Compose accessor tasks when `Res.*` accessor names of a Compose Multiplatform module changed. These tasks run
     * without project properties, so the configuration cache stays valid. Also shows the files that
     * were not updated (hand edits, catalog problems) if [notifySkipped] is set. With [overwriteModified], Gradle
     * also discards hand edits in the modules it generates.
     */
    private fun followUp(report: GenerationReport, notifySkipped: Boolean, overwriteModified: Boolean = false) {
        when {
            report.gradleFallback.isEmpty() -> Unit
            overwriteModified -> report.gradleFallback.forEach { GradleResourceSync.regenerateDiscardingEdits(project, it) }
            else -> GradleResourceSync.sync(project, report.gradleFallback)
        }
        if (report.accessorsChanged.isNotEmpty()) accessorUpdates(report.accessorSourceSets.filterKeys { it in report.accessorsChanged })
        if (notifySkipped && report.skipped.isNotEmpty()) {
            val listed = report.skipped.take(MAX_LISTED).joinToString("<br>") { StringUtil.escapeXmlEntities(it) } +
                if (report.skipped.size > MAX_LISTED) "<br>…" else ""
            NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
                .createNotification(message("generate.skipped.title"), listed, NotificationType.WARNING)
                .notify(project)
        }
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
        val state = KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded
        val modules = renames.flatMap { it.first.modules }.distinct().sorted()
        val generate = state != null && KmpResourcesSettings.getInstance().state.autoSyncAfterSave
        val blocked = if (state != null && generate) blockingProblems(state.catalog, modules, CatalogFileNames(state.baseFile.nameWithoutExtension), state) else emptyMap()
        var renamed = 0
        var report: GenerationReport? = null
        writeCommandAction(project, message("catalog.command.external.rename", renames.size)) {
            CommandProcessor.getInstance().markCurrentCommandAsGlobal(project)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            found.forEach { (entry, newName, references) -> renamed += ResourceReferences.rename(project, references, entry, newName) }
            // The names changed, so the Compose accessors of these modules change too (previous = null).
            if (state != null && generate) report = generatedResources.regenerate(null, state.catalog, modules, state.baseFile.name, blocked)
            registerFollowUpOnUndo(emptyList(), report)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        report?.let { followUp(it, notifySkipped = true) }
        return renamed
    }

    /**
     * Must run inside the write command. Adds an undoable action bound to the catalog documents and the written XML,
     * so that undo and redo of this command also save the restored files (Compose, Android and Gradle read them from
     * disk) and repeat the Gradle follow-up of [report] (modules generated by Gradle, changed accessors).
     *
     * Without this hook, undo would revert the documents but leave the old content on disk, and modules generated by
     * Gradle would keep the undone change.
     *
     * The XML in the build directory (`settings.composeResourcesOutput: build`, [GenerationReport.buildOutputChanges])
     * is not written through documents: `build/` is excluded from the project, and the IDE's undo of file creation and
     * deletion only covers files under local history, which skips excluded files. This action therefore restores those
     * files itself, synchronously within the undo or redo, before the follow-up reruns the accessor tasks.
     */
    private fun registerFollowUpOnUndo(catalogFiles: List<VirtualFile>, report: GenerationReport?) {
        val files = catalogFiles + report?.files.orEmpty()
        val buildChanges = report?.buildOutputChanges.orEmpty()
        if (files.isEmpty() && report?.gradleFallback.isNullOrEmpty() && buildChanges.isEmpty()) return
        val references = files.map { DocumentReferenceManager.getInstance().create(it) }.toTypedArray()
        // Without documents (only build-directory files changed) the action is global, so the command stays undoable.
        val action = if (references.isEmpty()) FollowUpAction(files, report) else FollowUpAction(files, report, *references)
        UndoManager.getInstance(project).undoableActionPerformed(action)
    }

    /** The undoable action of [registerFollowUpOnUndo]; global when [references] is empty. */
    private inner class FollowUpAction : BasicUndoableAction {
        private val files: List<VirtualFile>
        private val report: GenerationReport?

        constructor(files: List<VirtualFile>, report: GenerationReport?) : super() {
            this.files = files
            this.report = report
        }

        constructor(files: List<VirtualFile>, report: GenerationReport?, vararg references: DocumentReference) : super(*references) {
            this.files = files
            this.report = report
        }

        override fun undo() {
            restoreBuildOutput(report, undo = true)
            scheduleFollowUp(files, report)
        }

        override fun redo() {
            restoreBuildOutput(report, undo = false)
            scheduleFollowUp(files, report)
        }
    }

    /** Puts the build-directory files of [report] back to their state before ([undo]) or after the change. */
    private fun restoreBuildOutput(report: GenerationReport?, undo: Boolean) {
        val changes = report?.buildOutputChanges.orEmpty()
        if (changes.isEmpty()) return
        ComposeBuildOutputFiles.apply(changes, undo)
        // Asynchronous: no document may be reloaded while the undo runs.
        ComposeBuildOutputFiles.refresh(report?.buildOutputRoots.orEmpty())
    }

    /** Runs after the whole undo/redo has finished: saves the restored files, reloads the table, runs the follow-up. */
    private fun scheduleFollowUp(files: List<VirtualFile>, report: GenerationReport?) {
        ApplicationManager.getApplication().invokeLater({
            val documentManager = FileDocumentManager.getInstance()
            files.filter { it.isValid }.mapNotNull { documentManager.getCachedDocument(it) }
                .forEach(SynchronousDocumentSave::save)
            KmpCatalogService.getInstance(project).requestReload()
            report?.let { followUp(it, notifySkipped = false) }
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
            var namespaces = catalog.xmlNamespaces
            for (change in edit.namespaces) {
                if (namespaces[change.prefix] != change.before) valid = false
                namespaces = change.after?.let { namespaces + (change.prefix to it) } ?: (namespaces - change.prefix)
            }
            if (valid) catalog.copy(entries = entries.toSortedMap(), xmlNamespaces = namespaces.toSortedMap()) else null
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
        is CatalogEdit.Replace -> {
            // A changed namespace URI is declared in every file that uses the prefix.
            val prefixes = edit.namespaces.map { it.prefix }.toSet()
            val usingPrefix = (catalog.entries.values + edit.changes.mapNotNull { it.second })
                .filter { entry -> entry.xmlAttributes.keys.any { XmlNamespaces.prefixOf(it) in prefixes } }
            edit.changes.flatMap { (before, after) -> before?.modules.orEmpty() + after?.modules.orEmpty() } + usingPrefix.flatMap { it.modules }
        }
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
        // Catalog files the write no longer produces: a removed locale, or the layout changed to `inline` explicitly.
        (listOf(state.baseFile) + state.localeFiles).filter { it.isValid && it.name !in files && fileNames.isCatalogFile(it.name) }
            .forEach { it.delete(this) }
        return files.map { (name, content) ->
            val file: VirtualFile = dir.findChild(name) ?: dir.createChildData(this, name)
            documentManager.getDocument(file)?.let { document ->
                document.replaceMinimal(content)
                SynchronousDocumentSave.save(document) // Gradle reads the file from disk
            }
            file
        }
    }

    private companion object {
        const val NOTIFICATION_GROUP = "KMP Resources"
        const val MAX_LISTED = 8
    }
}
