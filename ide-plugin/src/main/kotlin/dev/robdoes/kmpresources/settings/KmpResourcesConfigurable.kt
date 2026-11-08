package dev.robdoes.kmpresources.settings

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message

/**
 * Settings → Tools → KMP Resources.
 *
 * Contains only what the IDE does not offer itself; shortcuts, inspections and notifications link to the
 * corresponding IDE settings pages.
 */
internal class KmpResourcesConfigurable(private val project: Project) :
    BoundSearchableConfigurable(message("settings.display.name"), "dev.robdoes.kmpresources.settings") {

    /** Editor for `.kmpresourcesignore`; the file itself is the only storage. */
    private val ignoreArea = com.intellij.ui.components.JBTextArea(6, 60).apply { font = com.intellij.util.ui.JBFont.create(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12)) }

    override fun createPanel() = panel {
        val personal = KmpResourcesSettings.getInstance().state
        val projectOptions = KmpResourcesProjectSettings.getInstance(project).state

        group(message("settings.group.project")) {
            row(message("settings.catalog.path")) {
                textField()
                    .bindText({ projectOptions.catalogPath.orEmpty() }, { projectOptions.catalogPath = it.trim().ifEmpty { null } })
                    .align(AlignX.FILL)
                    .comment(message("settings.catalog.path.comment"))
            }
            row { comment(message("settings.team.settings.comment")) }
        }

        group(message("settings.group.ignore")) {
            row {
                cell(com.intellij.ui.components.JBScrollPane(ignoreArea)).align(AlignX.FILL)
                    .comment(message("settings.ignore.comment"))
            }
            row {
                link(message("settings.ignore.open")) { openIgnoreFile() }
            }
            onReset { ignoreArea.text = readIgnoreFile() }
            onIsModified { ignoreArea.text.trimEnd() != readIgnoreFile().trimEnd() }
            onApply { writeIgnoreFile(ignoreArea.text) }
        }

        group(message("settings.group.editing")) {
            row { checkBox(message("settings.auto.sync")).bindSelected(personal::autoSyncAfterSave).comment(message("settings.auto.sync.comment")) }
            row { checkBox(message("settings.confirm.discard")).bindSelected(personal::confirmDiscardChanges) }
            row { checkBox(message("settings.markers")).bindSelected(personal::showClashAndDuplicateMarkers) }
        }

        group(message("settings.group.code")) {
            row { checkBox(message("settings.hover")).bindSelected(personal::showTranslationsOnHover) }
            row { checkBox(message("settings.folding")).bindSelected(personal::foldResourceReferences) }
            row(message("settings.preview.locale")) {
                textField()
                    .bindText({ personal.previewLocale.orEmpty() }, { personal.previewLocale = it.trim().ifEmpty { null } })
                    .comment(message("settings.preview.locale.comment"))
            }
        }

        group(message("settings.group.ide")) {
            row {
                link(message("settings.link.keymap")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Keymap") }
                comment(message("settings.link.keymap.comment"))
            }
            row {
                link(message("settings.link.inspections")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Inspections") }
                comment(message("settings.link.inspections.comment"))
            }
            row {
                link(message("settings.link.notifications")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Notifications") }
                comment(message("settings.link.notifications.comment"))
            }
        }
    }

    override fun apply() {
        super.apply()
        // The catalog path may have changed.
        KmpCatalogService.getInstance(project).requestReload()
    }

    private fun ignoreVirtualFile(create: Boolean): com.intellij.openapi.vfs.VirtualFile? {
        val path = KmpCatalogService.getInstance(project).ignoreFilePath() ?: return null
        val fs = com.intellij.openapi.vfs.LocalFileSystem.getInstance()
        fs.refreshAndFindFileByNioFile(path)?.let { return it }
        if (!create) return null
        val dir = fs.refreshAndFindFileByNioFile(path.parent) ?: return null
        return com.intellij.openapi.application.WriteAction.compute<com.intellij.openapi.vfs.VirtualFile, java.io.IOException> {
            dir.createChildData(this, path.fileName.toString())
        }
    }

    private fun readIgnoreFile(): String {
        val file = ignoreVirtualFile(create = false) ?: return ""
        return com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().getDocument(file)?.text ?: ""
    }

    /** Writes the editor content to `.kmpresourcesignore` (undoable, saved to disk so Gradle sees it). */
    private fun writeIgnoreFile(text: String) {
        val normalized = text.trimEnd().let { if (it.isEmpty()) "" else it + "\n" }
        if (normalized == readIgnoreFile()) return
        val file = ignoreVirtualFile(create = normalized.isNotEmpty()) ?: return
        val documents = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance()
        val document = documents.getDocument(file) ?: return
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project, message("settings.ignore.command"), null, {
            document.setText(normalized)
            documents.saveDocument(document)
        })
        KmpCatalogService.getInstance(project).requestReload()
    }

    private fun openIgnoreFile() {
        val file = ignoreVirtualFile(create = true) ?: return
        com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(file, true)
    }
}
