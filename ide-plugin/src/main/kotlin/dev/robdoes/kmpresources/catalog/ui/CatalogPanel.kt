package dev.robdoes.kmpresources.catalog.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableRowSorter

/**
 * The catalog view of the KMP Resources tool window: a sortable, filterable table of all entries with their
 * translations, modules and comments. Problems are shown as icons with tooltips in the first column.
 *
 * All Swing access happens on the EDT; the data comes from [KmpCatalogService.observe].
 */
internal class CatalogPanel(private val project: Project, parent: Disposable) : JPanel(BorderLayout()) {

    private val model = CatalogTableModel()
    private val table = JBTable(model)
    private val search = SearchTextField(false)
    private val filter = ComboBox(CatalogFilter.entries.toTypedArray())
    private val countLabel = JBLabel()
    private var baseFile: VirtualFile? = null

    init {
        table.setShowGrid(false)
        table.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        table.autoCreateRowSorter = false
        table.rowSorter = TableRowSorter(model)
        table.emptyText.text = message("catalog.loading")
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
        add(JBScrollPane(table), BorderLayout.CENTER)

        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && table.selectedRow >= 0) {
                    navigateToEntry(model.rowAt(table.convertRowIndexToModel(table.selectedRow)))
                }
            }
        })

        KmpCatalogService.getInstance(project).observe(parent, ::render)
    }

    private fun render(state: CatalogState) {
        when (state) {
            CatalogState.Loading -> showEmpty(message("catalog.loading"))
            is CatalogState.Missing -> showEmpty(message("catalog.missing.title"), message("catalog.missing.hint"))
            is CatalogState.Invalid -> {
                baseFile = state.baseFile
                val first = state.problems.firstOrNull()?.toString().orEmpty()
                showEmpty(message("catalog.invalid.title", state.problems.size), first)
            }
            is CatalogState.Loaded -> {
                baseFile = state.baseFile
                val selected = selectedIds()
                model.setState(state)
                installRenderers() // columns may have been recreated
                table.emptyText.text = message("catalog.no.match")
                restoreSelection(selected)
                updateCount()
            }
        }
    }

    private fun showEmpty(title: String, hint: String? = null) {
        model.clear()
        table.emptyText.clear()
        table.emptyText.appendLine(title)
        hint?.let { table.emptyText.appendLine(it, StatusText.DEFAULT_ATTRIBUTES, null) }
        countLabel.text = ""
    }

    private fun refilter() {
        val selected = selectedIds()
        model.setFilter(filter.item ?: CatalogFilter.ALL, search.text)
        restoreSelection(selected)
        updateCount()
    }

    private fun updateCount() {
        countLabel.text = message("catalog.count", model.rowCount, model.totalCount)
    }

    private fun selectedIds(): Set<String> =
        table.selectedRows.map { model.rowAt(table.convertRowIndexToModel(it)).entry.id }.toSet()

    private fun restoreSelection(ids: Set<String>) {
        if (ids.isEmpty()) return
        for (viewRow in 0 until table.rowCount) {
            if (model.rowAt(table.convertRowIndexToModel(viewRow)).entry.id in ids) table.addRowSelectionInterval(viewRow, viewRow)
        }
    }

    /** Opens the catalog at the entry's line (temporary until the edit dialog exists). */
    private fun navigateToEntry(row: CatalogRow) {
        val file = baseFile ?: return
        val document = FileDocumentManager.getInstance().getDocument(file) ?: return
        val key = if (EntryIds.isValidName(row.entry.id)) row.entry.id else CatalogWriter.quote(row.entry.id)
        val line = (0 until document.lineCount).firstOrNull { line ->
            document.getText(com.intellij.openapi.util.TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))) == "  $key:"
        } ?: 0
        OpenFileDescriptor(project, file, line, 2).navigate(true)
    }

    private fun installRenderers() {
        if (table.columnCount == 0) return
        table.columnModel.getColumn(CatalogTableModel.COL_STATUS).apply {
            cellRenderer = StatusRenderer()
            maxWidth = JBUI.scale(28)
            minWidth = JBUI.scale(28)
        }
        table.columnModel.getColumn(CatalogTableModel.COL_TRANSLATABLE).maxWidth = JBUI.scale(90)
    }

    /** Renders the status icon and lists all problems of the row in the tooltip. */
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
            toolTipText = buildList {
                addAll(catalogRow.problems.map { "${it.severity.name.lowercase()}: ${it.message}" })
                if (catalogRow.entry.duplicates.isNotEmpty()) add(message("catalog.tooltip.duplicates", catalogRow.entry.duplicates.joinToString()))
                if (catalogRow.entry.id != catalogRow.entry.name) add(message("catalog.tooltip.id", catalogRow.entry.id))
            }.takeIf { it.isNotEmpty() }?.joinToString("<br>", prefix = "<html>", postfix = "</html>") { it.escapeHtml() }
            horizontalAlignment = CENTER
            return this
        }
    }

    private companion object {
        /** Red warning triangle for name clashes. */
        val CLASH_ICON: Icon = IconUtil.colorize(AllIcons.General.Warning, JBColor.RED)

        fun String.escapeHtml(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
