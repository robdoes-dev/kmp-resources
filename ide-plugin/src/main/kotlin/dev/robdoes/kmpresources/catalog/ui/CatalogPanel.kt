package dev.robdoes.kmpresources.catalog.ui

import com.intellij.icons.AllIcons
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
import com.intellij.ui.SimpleListCellRenderer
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
                event.description?.removePrefix(CatalogEntryHtml.ENTRY_LINK)?.let(::select)
            }
        }
    }
    private var baseFile: VirtualFile? = null
    private var catalog: Catalog? = null
    private var usageJob: Job? = null

    init {
        table.setShowGrid(false)
        table.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        table.rowSorter = sorter
        table.emptyText.text = message("catalog.loading")
        table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) updateDetail() }
        installRenderers()

        filter.renderer = SimpleListCellRenderer.create("") { message(it.messageKey) }
        filter.addActionListener { refilter() }
        search.textEditor.emptyText.text = message("catalog.search.placeholder")
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = refilter()
        })

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), JBUI.scale(4))).apply {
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
                if (e.clickCount == 2 && table.selectedRow >= 0) navigateToEntry(selectedRow() ?: return)
            }
        })

        service.observe(parent, ::render)
    }

    private fun render(state: CatalogState) {
        when (state) {
            CatalogState.Loading -> showEmpty(message("catalog.loading"))
            is CatalogState.Missing -> showEmpty(message("catalog.missing.title"), message("catalog.missing.hint"))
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
            }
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

    /** Selects the entry [id], switching to "All entries" if the current filter hides it. */
    private fun select(id: String) {
        var modelIndex = model.indexOf(id)
        if (modelIndex < 0) {
            filter.item = CatalogFilter.ALL
            search.text = ""
            modelIndex = model.indexOf(id)
        }
        if (modelIndex < 0) return
        val viewIndex = table.convertRowIndexToView(modelIndex)
        table.setRowSelectionInterval(viewIndex, viewIndex)
        table.scrollRectToVisible(table.getCellRect(viewIndex, 0, true))
    }

    /** Opens the catalog at the entry's line (until the edit dialog exists). */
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
        /** Red warning triangle for name clashes. */
        val CLASH_ICON: Icon = IconUtil.colorize(AllIcons.General.Warning, JBColor.RED)

        /** Subtle background for every second group in grouped filters. */
        val GROUP_BACKGROUND = JBColor(0xEEF3FB, 0x2E3440)
    }
}
