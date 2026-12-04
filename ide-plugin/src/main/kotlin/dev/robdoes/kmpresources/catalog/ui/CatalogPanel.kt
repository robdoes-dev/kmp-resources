package dev.robdoes.kmpresources.catalog.ui

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.Messages
import com.intellij.ui.PopupHandler
import dev.robdoes.kmpresources.catalog.edit.CatalogEdit
import dev.robdoes.kmpresources.catalog.edit.CatalogEditor
import dev.robdoes.kmpresources.catalog.edit.CatalogEntryDialog
import dev.robdoes.kmpresources.catalog.edit.EditResult
import dev.robdoes.kmpresources.catalog.edit.GradleResourceSync
import dev.robdoes.kmpresources.catalog.edit.LocalesDialog
import dev.robdoes.kmpresources.catalog.edit.MergeEntriesDialog
import dev.robdoes.kmpresources.catalog.CatalogNavigation
import dev.robdoes.kmpresources.core.model.LocaleTag
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.ui.SimpleTextAttributes
import dev.robdoes.kmpresources.catalog.edit.ModuleChooserDialog
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.KeyStroke
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColorUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.IconUtil
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogUsageFinder
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.HyperlinkEvent
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableCellRenderer
import javax.swing.table.TableRowSorter

/**
 * The catalog view of the KMP Resources tool window: a sortable, filterable table of all entries and, below it, a
 * detail view explaining the selected entry (clash variants, duplicates, other problems) with links to related
 * entries.
 *
 * All Swing access happens on the EDT; catalog data comes from [KmpCatalogService.observe], usage data is computed
 * in the background by [CatalogUsageFinder].
 */
internal class CatalogPanel(private val project: Project, private val parent: Disposable) : JPanel(BorderLayout()) {

    private val service = KmpCatalogService.getInstance(project)
    private val model = CatalogTableModel()
    private val table = JBTable(model)
    private val sorter = TableRowSorter(model)
    private val search = SearchTextField(false)
    private val filter = ComboBox(CatalogFilter.entries.toTypedArray())
    private val countLabel = JBLabel()
    private val detail = JEditorPane().apply {
        editorKit = HTMLEditorKitBuilder.simple()
        isEditable = false
        border = JBUI.Borders.empty(6)
        addHyperlinkListener { event ->
            if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) {
                val link = event.description.orEmpty()
                when {
                    link.startsWith(CatalogEntryHtml.MERGE_LINK) -> merge(link.removePrefix(CatalogEntryHtml.MERGE_LINK).split(','))
                    link.startsWith(CatalogEntryHtml.ENTRY_LINK) -> select(link.removePrefix(CatalogEntryHtml.ENTRY_LINK))
                }
            }
        }
    }
    private var baseFile: VirtualFile? = null
    private var catalog: Catalog? = null
    private var usageJob: Job? = null
    private var pendingSelection: KmpCatalogService.SelectionRequest? = null

    init {
        table.setShowGrid(false)
        table.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        table.rowSorter = sorter
        table.emptyText.text = message("catalog.loading")
        table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) updateDetail() }
        installRenderers()

        filter.renderer = textListCellRenderer("") { message(it.messageKey) }
        filter.addActionListener { refilter() }
        search.textEditor.emptyText.text = message("catalog.search.placeholder")
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = refilter()
        })

        val actions = DefaultActionGroup(
            panelAction(message("catalog.action.add"), AllIcons.General.Add, enabled = { catalog != null }) { edit(null) },
            panelAction(message("catalog.action.edit"), AllIcons.Actions.Edit, enabled = { table.selectedRowCount == 1 && selectedRow()?.ignored == null }) { edit(selectedRow()) },
            panelAction(message("catalog.action.delete"), AllIcons.General.Remove, enabled = { table.selectedRowCount > 0 && selectedEntries().isNotEmpty() }) { deleteSelected() },
            panelAction(message("catalog.action.merge"), AllIcons.Vcs.Merge, enabled = { canMerge() }) { mergeSelected() },
            com.intellij.openapi.actionSystem.Separator.getInstance(),
            panelAction(message("catalog.action.locales"), AllIcons.General.Locate, enabled = { catalog != null }) { manageLocales() },
        )
        val actionToolbar = ActionManager.getInstance().createActionToolbar("KmpResourcesCatalog", actions, true).apply { targetComponent = table }
        PopupHandler.installPopupMenu(table, actions, "KmpResourcesCatalogPopup")
        bindKey(KeyEvent.VK_ENTER, "kmpEdit") { selectedRow()?.let { if (it.ignored != null) openIgnoredSource(it) else edit(it) } }
        bindKey(KeyEvent.VK_DELETE, "kmpDelete") { deleteSelected() }
        bindKey(KeyEvent.VK_BACK_SPACE, "kmpDelete") { deleteSelected() }

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), JBUI.scale(4))).apply {
            add(actionToolbar.component)
            add(search)
            add(filter)
            add(countLabel)
        }
        add(toolbar, BorderLayout.NORTH)
        add(
            JBSplitter(true, "kmpResources.catalog.splitter", 0.72f).apply {
                firstComponent = JBScrollPane(table)
                secondComponent = JBScrollPane(detail)
            },
            BorderLayout.CENTER,
        )

        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val viewRow = table.rowAtPoint(e.point).takeIf { it >= 0 } ?: return
                val column = table.convertColumnIndexToModel(table.columnAtPoint(e.point))
                val row = model.rowAt(table.convertRowIndexToModel(viewRow))
                when {
                    row.ignored != null -> if (e.clickCount == 2) openIgnoredSource(row)
                    e.clickCount == 1 && model.isModulesColumn(column) -> chooseModules(row)
                    e.clickCount == 2 -> edit(row)
                }
            }
        })

        service.observe(parent, ::render)
        service.observeSelection(parent) { request ->
            pendingSelection = request
            applyPendingSelection()
        }
    }

    private fun render(state: CatalogState) {
        when (state) {
            CatalogState.Loading -> showEmpty(message("catalog.loading"))
            is CatalogState.Missing -> {
                catalog = null
                showEmpty(message("catalog.missing.title"), message("catalog.missing.hint"))
                table.emptyText.appendLine(message("catalog.missing.import"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { importCatalog() }
            }
            is CatalogState.Invalid -> {
                baseFile = state.baseFile
                showEmpty(message("catalog.invalid.title", state.problems.size), state.problems.firstOrNull()?.toString())
            }
            is CatalogState.Loaded -> {
                baseFile = state.baseFile
                catalog = state.catalog
                val selected = selectedIds()
                model.setState(state)
                installRenderers() // columns may have been recreated
                table.emptyText.text = message("catalog.no.match")
                restoreSelection(selected)
                updateCount()
                if (model.filter == CatalogFilter.UNUSED) computeUsages()
                applyPendingSelection()
            }
        }
    }

    /** Selects the entry requested via [CatalogNavigation.show] once the catalog is loaded. */
    private fun applyPendingSelection() {
        val request = pendingSelection ?: return
        if (catalog == null) return
        // An entry that no longer exists (renamed meanwhile) is dropped instead of waiting forever.
        if (select(request.entryId)) table.requestFocusInWindow()
        pendingSelection = null
        service.consumeSelection(request)
    }

    /** Asks for the default locale and creates the catalog from the existing XML files via Gradle. */
    private fun importCatalog() {
        val input = Messages.showInputDialog(
            project,
            message("catalog.import.prompt"),
            message("catalog.import.title"),
            Messages.getQuestionIcon(),
            DEFAULT_IMPORT_LOCALE,
            object : InputValidator {
                override fun checkInput(text: String?) = text != null && LocaleTag.parseOrNull(text.trim()) != null
                override fun canClose(text: String?) = checkInput(text)
            },
        ) ?: return
        val locale = LocaleTag.parse(input.trim())
        notify(message("catalog.import.started"), NotificationType.INFORMATION)
        GradleResourceSync.importCatalog(project, locale) { success ->
            val root = project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }
            root?.let { VfsUtil.markDirtyAndRefresh(true, true, false, it) }
            service.requestReload()
            if (!success) notify(message("catalog.import.failed"), NotificationType.WARNING)
        }
    }

    private fun showEmpty(title: String, hint: String? = null) {
        model.clear()
        table.emptyText.clear()
        table.emptyText.appendLine(title)
        hint?.let { table.emptyText.appendLine(it, StatusText.DEFAULT_ATTRIBUTES, null) }
        countLabel.text = ""
        detail.text = ""
    }

    private fun refilter() {
        val selected = selectedIds()
        val newFilter = filter.item ?: CatalogFilter.ALL
        // Grouped filters define their own order; a column sort would tear the groups apart.
        if (newFilter.isGrouped) sorter.sortKeys = null
        model.setFilter(newFilter, search.text)
        restoreSelection(selected)
        updateCount()
        if (newFilter == CatalogFilter.UNUSED) computeUsages()
    }

    /** Searches usages in the background; the table shows "searching…" until done. */
    private fun computeUsages() {
        val current = catalog ?: return
        usageJob?.cancel()
        countLabel.text = message("catalog.usage.searching")
        usageJob = service.launch(parent) {
            val unused = CatalogUsageFinder.unusedEntryIds(project, current)
            withContext(Dispatchers.EDT) {
                model.setUnused(unused)
                updateCount()
            }
        }
    }

    private fun updateCount() {
        countLabel.text = message("catalog.count", model.rowCount, model.totalCount)
    }

    private fun updateDetail() {
        val row = selectedRow()
        detail.text = row?.let { CatalogEntryHtml.render(it, model.locales, links = true, includeOk = true) }
            ?: "<html><body><p style='color:${ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground())}'>${message("catalog.detail.empty")}</p></body></html>"
        detail.caretPosition = 0
    }

    private fun selectedRow(): CatalogRow? =
        table.selectedRow.takeIf { it >= 0 }?.let { model.rowAt(table.convertRowIndexToModel(it)) }

    private fun selectedIds(): Set<String> =
        table.selectedRows.map { model.rowAt(table.convertRowIndexToModel(it)).entry.id }.toSet()

    private fun restoreSelection(ids: Set<String>) {
        if (ids.isEmpty()) return
        for (viewRow in 0 until table.rowCount) {
            if (model.rowAt(table.convertRowIndexToModel(viewRow)).entry.id in ids) table.addRowSelectionInterval(viewRow, viewRow)
        }
    }

    /**
     * Selects the entry [id], switching to "All entries" if the current filter hides it.
     *
     * @return whether the entry exists.
     */
    private fun select(id: String): Boolean {
        var modelIndex = model.indexOf(id)
        if (modelIndex < 0) {
            filter.item = CatalogFilter.ALL
            search.text = ""
            modelIndex = model.indexOf(id)
        }
        if (modelIndex < 0) return false
        val viewIndex = table.convertRowIndexToView(modelIndex)
        table.setRowSelectionInterval(viewIndex, viewIndex)
        table.scrollRectToVisible(table.getCellRect(viewIndex, 0, true))
        return true
    }

    // ---------------------------------------------------------------------------------------------------------
    // Editing

    /** Opens the edit dialog for [row], or the "new entry" dialog for `null`. */
    private fun edit(row: CatalogRow?) {
        val current = catalog ?: return
        val preselected = row?.entry?.modules ?: selectedRow()?.entry?.modules.orEmpty()
        service.launch(parent) {
            val modules = ProjectModules.resourceModules(project)
            withContext(Dispatchers.EDT) {
                val dialog = CatalogEntryDialog(project, current, row?.entry, modules, preselected)
                if (dialog.showAndGet()) dialog.result?.let { save(CatalogEdit.Upsert(row?.entry, it)) }
            }
        }
    }

    /** Opens the module chooser for [row] and saves the new assignment. */
    private fun chooseModules(row: CatalogRow) {
        service.launch(parent) {
            val modules = ProjectModules.resourceModules(project)
            withContext(Dispatchers.EDT) {
                val chooser = ModuleChooserDialog(project, modules, row.entry.modules, row.entry.name)
                if (chooser.showAndGet() && chooser.result != row.entry.modules) {
                    save(CatalogEdit.Upsert(row.entry, row.entry.copy(modules = chooser.result)))
                }
            }
        }
    }

    /** Selected rows that belong to the catalog (ignored rows are read-only). */
    private fun selectedEntries() = table.selectedRows.map { model.rowAt(table.convertRowIndexToModel(it)) }.filter { it.ignored == null }.map { it.entry }

    /** Opens the first source file of a read-only row from an ignored file. */
    private fun openIgnoredSource(row: CatalogRow) {
        val root = project.basePath ?: return
        val path = row.ignored?.files?.firstOrNull() ?: return
        val file = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByNioFile(java.nio.file.Path.of(root, path)) ?: return
        OpenFileDescriptor(project, file).navigate(true)
    }

    /** Two or more catalog entries of one type are selected. */
    private fun canMerge(): Boolean {
        val entries = selectedEntries()
        return entries.size >= 2 && entries.map { it.type }.distinct().size == 1
    }

    /** Merges the selected entries into one, after the user picked name and values. */
    private fun mergeSelected() {
        if (canMerge()) merge(selectedEntries().map { it.id })
    }

    /** Merges the entries [ids] (from the selection or a detail-view link). */
    private fun merge(ids: List<String>) {
        val current = catalog ?: return
        val entries = ids.mapNotNull { current.entries[it] }
        if (entries.size < 2 || entries.map { it.type }.distinct().size != 1) return
        val dialog = MergeEntriesDialog(project, current, entries)
        if (dialog.showAndGet()) dialog.result?.let { save(CatalogEdit.Merge(entries, it)) }
    }

    /** Adds or removes locales of the catalog. */
    private fun manageLocales() {
        val current = catalog ?: return
        val dialog = LocalesDialog(project, current)
        if (dialog.showAndGet()) dialog.result?.let(::save)
    }

    private fun deleteSelected() {
        val entries = selectedEntries()
        if (entries.isEmpty()) return
        val names = entries.take(MAX_LISTED).joinToString("\n") { "• ${it.name}  (${it.modules.joinToString()})" } +
            if (entries.size > MAX_LISTED) "\n…" else ""
        val answer = Messages.showYesNoDialog(
            project,
            message("catalog.delete.message", entries.size, names),
            message("catalog.delete.title", entries.size),
            message("catalog.delete.yes"),
            Messages.getCancelButton(),
            Messages.getWarningIcon(),
        )
        if (answer == Messages.YES) save(CatalogEdit.Delete(entries))
    }

    private fun save(edit: CatalogEdit) {
        service.launch(parent) {
            val result = CatalogEditor(project).apply(edit)
            withContext(Dispatchers.EDT) {
                when (result) {
                    is EditResult.Rejected -> notify(result.reason, NotificationType.WARNING)
                    is EditResult.Applied -> if (result.renamedReferences > 0 || !KmpResourcesSettings.getInstance().state.autoSyncAfterSave) {
                        val synced = if (KmpResourcesSettings.getInstance().state.autoSyncAfterSave) message("catalog.saved.synced", result.affectedModules.size)
                        else message("catalog.saved.not.synced")
                        notify(message("catalog.saved", result.renamedReferences, synced), NotificationType.INFORMATION)
                    }
                }
            }
        }
    }

    private fun notify(text: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP).createNotification(text, type).notify(project)
    }

    private fun panelAction(text: String, icon: Icon, enabled: () -> Boolean, run: () -> Unit) = object : DumbAwareAction(text, null, icon) {
        override fun actionPerformed(e: AnActionEvent) = run()
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = enabled()
        }
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
    }

    private fun bindKey(key: Int, name: String, run: () -> Unit) {
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key, 0), name)
        table.actionMap.put(name, object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) = run()
        })
    }

    /** Opens the catalog file at the entry's line. */
    private fun navigateToEntry(row: CatalogRow) {
        val file = baseFile ?: return
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return
        val key = if (EntryIds.isValidName(row.entry.id)) row.entry.id else CatalogWriter.quote(row.entry.id)
        val line = (0 until document.lineCount).firstOrNull { line ->
            document.getText(TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))) == "  $key:"
        } ?: 0
        OpenFileDescriptor(project, file, line, 2).navigate(true)
    }

    private fun installRenderers() {
        if (table.columnCount == 0) return
        val text = GroupShadingRenderer(DefaultTableCellRenderer())
        for (column in 0 until table.columnCount) {
            if (column != CatalogTableModel.COL_STATUS && column != CatalogTableModel.COL_TRANSLATABLE) {
                table.columnModel.getColumn(column).cellRenderer = text
            }
        }
        table.columnModel.getColumn(CatalogTableModel.COL_STATUS).apply {
            cellRenderer = StatusRenderer()
            maxWidth = JBUI.scale(28)
            minWidth = JBUI.scale(28)
        }
        table.columnModel.getColumn(CatalogTableModel.COL_TRANSLATABLE).apply {
            cellRenderer = GroupShadingRenderer(table.getDefaultRenderer(java.lang.Boolean::class.java))
            maxWidth = JBUI.scale(90)
        }
    }

    /** Alternates the background per group in grouped filters, so related rows are visibly together. */
    private inner class GroupShadingRenderer(private val delegate: TableCellRenderer) : TableCellRenderer {
        override fun getTableCellRendererComponent(table: JTable, value: Any?, selected: Boolean, focused: Boolean, row: Int, column: Int): Component {
            val component = delegate.getTableCellRendererComponent(table, value, selected, focused, row, column)
            val ignoredRow = model.rowAt(table.convertRowIndexToModel(row)).ignored != null
            if (!selected) component.foreground = if (ignoredRow) UIUtil.getInactiveTextColor() else table.foreground
            if (component is JComponent) component.toolTipText = if (ignoredRow) IGNORED_TOOLTIP else null
            if (!selected) {
                val shaded = model.filter.isGrouped && model.groupOf(table.convertRowIndexToModel(row)) % 2 == 1
                component.background = if (shaded) GROUP_BACKGROUND else table.background
            }
            return component
        }
    }

    /** Renders the status icon; the tooltip explains the findings. */
    private inner class StatusRenderer : DefaultTableCellRenderer() {
        override fun getTableCellRendererComponent(table: JTable, value: Any?, selected: Boolean, focused: Boolean, row: Int, column: Int): Component {
            super.getTableCellRendererComponent(table, "", selected, focused, row, column)
            val catalogRow = model.rowAt(table.convertRowIndexToModel(row))
            val markers = KmpResourcesSettings.getInstance().state.showClashAndDuplicateMarkers
            icon = when (catalogRow.status) {
                RowStatus.ERROR -> AllIcons.General.Error
                RowStatus.CLASH -> if (markers) CLASH_ICON else null
                RowStatus.WARNING -> AllIcons.General.Warning
                RowStatus.DUPLICATE -> if (markers) AllIcons.General.Information else null
                RowStatus.OK -> null
                RowStatus.IGNORED -> AllIcons.Diff.Lock
            }
            toolTipText = CatalogEntryHtml.render(catalogRow, model.locales, links = false)
            horizontalAlignment = CENTER
            if (!selected) {
                val shaded = model.filter.isGrouped && model.groupOf(table.convertRowIndexToModel(row)) % 2 == 1
                background = if (shaded) GROUP_BACKGROUND else table.background
            }
            return this
        }
    }

    private companion object {
        const val NOTIFICATION_GROUP = "KMP Resources"
        const val MAX_LISTED = 10
        const val DEFAULT_IMPORT_LOCALE = "en-US"

        /** Red warning triangle for name clashes. */
        val CLASH_ICON: Icon = IconUtil.colorize(AllIcons.General.Warning, JBColor.RED)

        val IGNORED_TOOLTIP: String = message("catalog.ignored.tooltip.short")

        /** Subtle background for every second group in grouped filters. */
        val GROUP_BACKGROUND = JBColor(0xEEF3FB, 0x2E3440)
    }
}
