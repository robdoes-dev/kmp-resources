package dev.robdoes.kmpresources.catalog

import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import dev.robdoes.kmpresources.catalog.edit.CatalogEditor
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.validate.CatalogValidator

/**
 * Reacts to catalog changes made outside the IDE (Git checkout or pull, another tool or a script editing the YAML):
 * a notification with the number of changed entries and modules, an action to regenerate them and – for keys that
 * look renamed (same type, modules and values under a new name) – an action to rename their code references.
 */
internal object ExternalCatalogChanges {

    /** The result of comparing two catalog versions. */
    data class Diff(val changedEntries: Int, val modules: List<ModulePath>, val renames: List<Pair<CatalogEntry, String>>)

    fun diff(previous: Catalog, current: Catalog): Diff {
        val ids = previous.entries.keys + current.entries.keys
        val changed = ids.filter { previous.entries[it] != current.entries[it] }
        val modules = changed.flatMap { previous.entries[it]?.modules.orEmpty() + current.entries[it]?.modules.orEmpty() }.distinct().sorted()
        val renames = CatalogValidator().detectRenames(previous, current).mapNotNull { (oldId, newId) ->
            val old = previous.entries.getValue(oldId)
            val new = current.entries.getValue(newId)
            // An id change that keeps the name (e.g. becoming a shared entry) does not touch code.
            if (old.name == new.name) null else old to new.name
        }
        return Diff(changed.size, modules, renames)
    }

    fun report(project: Project, previous: Catalog, current: Catalog) {
        val diff = diff(previous, current)
        if (diff.changedEntries == 0) return
        val content = buildString {
            append(message("external.change.content", diff.changedEntries, diff.modules.size))
            if (diff.renames.isNotEmpty()) {
                append("<br>").append(message("external.change.renames", diff.renames.take(MAX_LISTED).joinToString { (old, new) -> "${old.name} → $new" }))
                if (diff.renames.size > MAX_LISTED) append(" …")
            }
        }
        val notification = NotificationGroupManager.getInstance().getNotificationGroup("KMP Resources")
            .createNotification(message("external.change.title"), content, NotificationType.INFORMATION)
        if (diff.renames.isNotEmpty()) {
            notification.addAction(NotificationAction.createSimpleExpiring(message("external.change.rename.action", diff.renames.size)) {
                val service = KmpCatalogService.getInstance(project)
                service.launch(service) { CatalogEditor(project).renameReferences(diff.renames) }
            })
        }
        if (diff.modules.isNotEmpty()) {
            notification.addAction(NotificationAction.createSimpleExpiring(message("external.change.sync.action", diff.modules.size)) {
                // Written by the IDE in one undoable command; Gradle only for modules the IDE cannot generate.
                val service = KmpCatalogService.getInstance(project)
                service.launch(service) { CatalogEditor(project).regenerate(diff.modules, previous, message("external.change.sync.command")) }
            })
        }
        notification.notify(project)
    }

    private const val MAX_LISTED = 5
}
