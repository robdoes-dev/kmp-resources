package dev.robdoes.kmpresources.settings

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import dev.robdoes.kmpresources.catalog.ui.textListRenderer
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Disposer
import com.intellij.ui.CheckBoxList
import com.intellij.ui.DocumentAdapter
import com.intellij.util.ui.JBUI
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.catalog.ignore.IgnoreFiles
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.folding.FoldingRefresh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.robdoes.kmpresources.KmpResourcesBundle.message

/**
 * Settings → Tools → KMP Resources.
 *
 * Contains only what the IDE does not offer itself; shortcuts, inspections and notifications link to the
 * corresponding IDE settings pages.
 */
internal class KmpResourcesConfigurable(private val project: Project) :
    BoundSearchableConfigurable(message("settings.display.name"), "dev.robdoes.kmpresources.settings") {

    /** Editor for `.kmpresourcesignore`; the file itself is the only storage. */
    private val ignoreArea = com.intellij.ui.components.JBTextArea(6, 20).apply { font = com.intellij.util.ui.JBFont.create(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12)) }

    /** All resource XML files of the project; checked = ignored. Kept in sync with [ignoreArea] in both directions. */
    private val fileList = CheckBoxList<IgnoreFiles.Candidate>()
    private var candidates: List<IgnoreFiles.Candidate> = emptyList()
    private var syncing = false
    private val loadDisposable = Disposer.newDisposable("KmpResourcesConfigurable")

    init {
        fileList.setCheckBoxListListener { index, checked ->
            if (syncing) return@setCheckBoxListListener
            val candidate = candidates.getOrNull(index) ?: return@setCheckBoxListListener
            syncing = true
            ignoreArea.text = IgnoreFiles.withIgnored(ignoreArea.text, candidate.relativePath, checked)
            syncing = false
        }
        ignoreArea.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: javax.swing.event.DocumentEvent) = refreshChecks()
        })
        fileList.emptyText.text = message("settings.ignore.files.loading")
        // Listing the files walks the module directories: off the EDT.
        KmpCatalogService.getInstance(project).launch(loadDisposable) {
            val modules = ProjectModules.all(project)
            val found = readAction { IgnoreFiles.candidates(project, modules).filterNot { IgnoreFiles.isGenerated(it.file) } }
            withContext(Dispatchers.EDT) {
                candidates = found
                fileList.setItems(found) { "${it.relativePath}   (${it.module})" }
                fileList.emptyText.text = message("settings.ignore.files.none")
                refreshChecks()
            }
        }
    }

    /** Re-checks the file list from the current rule text (manual edits, reset). */
    private fun refreshChecks() {
        if (syncing) return
        syncing = true
        val rules = IgnoreRules.parse(ignoreArea.text)
        candidates.forEach { fileList.setItemSelected(it, rules.isIgnored(it.relativePath)) }
        fileList.repaint()
        syncing = false
    }

    override fun disposeUIResources() {
        super.disposeUIResources()
        Disposer.dispose(loadDisposable)
    }

    // Comments wrap at the available width: their default fixed width made the page wider than narrow dialogs.
    override fun createPanel() = panel {
        val personal = KmpResourcesSettings.getInstance().state
        val projectOptions = KmpResourcesProjectSettings.getInstance(project).state

        group(message("settings.group.project")) {
            row(message("settings.catalog.path")) {
                textField()
                    .bindText({ projectOptions.catalogPath.orEmpty() }, { projectOptions.catalogPath = it.trim().ifEmpty { null } })
                    .align(AlignX.FILL)
            }.rowComment(message("settings.catalog.path.comment"), MAX_LINE_LENGTH_WORD_WRAP)
            row { comment(message("settings.team.settings.comment"), MAX_LINE_LENGTH_WORD_WRAP) }
        }

        group(message("settings.group.ignore")) {
            row { comment(message("settings.ignore.comment"), MAX_LINE_LENGTH_WORD_WRAP) }
            row {
                cell(com.intellij.ui.components.JBScrollPane(fileList).apply { preferredSize = JBUI.size(250, 160) }).align(AlignX.FILL)
                    .label(message("settings.ignore.files"), com.intellij.ui.dsl.builder.LabelPosition.TOP)
                    .comment(message("settings.ignore.files.comment"), MAX_LINE_LENGTH_WORD_WRAP)
            }
            row {
                // Fixed preferred width: otherwise the longest rule line widens the whole page beyond the dialog.
                cell(com.intellij.ui.components.JBScrollPane(ignoreArea).apply { preferredSize = JBUI.size(250, 120) }).align(AlignX.FILL)
                    .label(message("settings.ignore.rules"), com.intellij.ui.dsl.builder.LabelPosition.TOP)
            }
            row {
                link(message("settings.ignore.open")) { openIgnoreFile() }
            }
            onReset { ignoreArea.text = IgnoreFiles.read(project) }
            onIsModified { ignoreArea.text.trimEnd() != IgnoreFiles.read(project).trimEnd() }
            onApply { IgnoreFiles.write(project, ignoreArea.text) }
        }

        group(message("settings.group.editing")) {
            row { checkBox(message("settings.auto.sync")).bindSelected(personal::autoSyncAfterSave).comment(message("settings.auto.sync.comment"), MAX_LINE_LENGTH_WORD_WRAP) }
            row(message("settings.accessor.updates")) {
                comboBox(KmpResourcesSettings.AccessorUpdateMode.entries)
                    .applyToComponent { renderer = textListRenderer { message("settings.accessor.updates.${it.name.lowercase()}") } }
                    .bindItem({ personal.accessorUpdateMode }, { personal.accessorUpdateMode = it ?: KmpResourcesSettings.AccessorUpdateMode.BATCHED })
            }.rowComment(message("settings.accessor.updates.comment"), MAX_LINE_LENGTH_WORD_WRAP)
            row { checkBox(message("settings.confirm.discard")).bindSelected(personal::confirmDiscardChanges) }
            row { checkBox(message("settings.markers")).bindSelected(personal::showClashAndDuplicateMarkers) }
        }

        group(message("settings.group.code")) {
            row { checkBox(message("settings.hover")).bindSelected(personal::showTranslationsOnHover).comment(message("settings.hover.comment"), MAX_LINE_LENGTH_WORD_WRAP) }
            row { checkBox(message("settings.folding")).bindSelected(personal::foldResourceReferences) }
            row(message("settings.preview.locale")) {
                // The catalog's locales as suggestions; still editable for a tag the catalog does not have yet.
                val locales = CatalogLookup.loaded(project)?.catalog?.locales?.map { it.value }.orEmpty()
                val cell = comboBox(listOf("") + locales).applyToComponent { isEditable = true }
                fun typed() = (cell.component.editor.item as? String).orEmpty().trim()
                cell.onReset { cell.component.selectedItem = personal.previewLocale.orEmpty() }
                    .onIsModified { typed() != personal.previewLocale.orEmpty() }
                    .onApply { personal.previewLocale = typed().ifEmpty { null } }
            }.rowComment(message("settings.preview.locale.comment"), MAX_LINE_LENGTH_WORD_WRAP)
        }

        group(message("settings.group.ide")) {
            row {
                link(message("settings.link.keymap")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Keymap") }
            }.rowComment(message("settings.link.keymap.comment"), MAX_LINE_LENGTH_WORD_WRAP)
            row {
                link(message("settings.link.inspections")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Inspections") }
            }.rowComment(message("settings.link.inspections.comment"), MAX_LINE_LENGTH_WORD_WRAP)
            row {
                link(message("settings.link.notifications")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Notifications") }
            }.rowComment(message("settings.link.notifications.comment"), MAX_LINE_LENGTH_WORD_WRAP)
        }
    }

    override fun apply() {
        super.apply()
        // Folding and preview locale take effect in the open editors right away.
        FoldingRefresh.all()
        // The catalog path may have changed.
        KmpCatalogService.getInstance(project).requestReload()
    }

    private fun openIgnoreFile() {
        val file = IgnoreFiles.ignoreFile(project, create = true) ?: return
        com.intellij.openapi.fileEditor.OpenFileDescriptor(project, file).navigate(true)
    }
}
