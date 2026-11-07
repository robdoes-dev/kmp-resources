package dev.robdoes.kmpresources.catalog.ui

import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import javax.swing.table.AbstractTableModel

/** Row filter of the catalog table. */
internal enum class CatalogFilter(val messageKey: String) {
    ALL("catalog.filter.all"),
    PROBLEMS("catalog.filter.problems"),
    CLASHES("catalog.filter.clashes"),
    DUPLICATES("catalog.filter.duplicates"),
    MISSING_TRANSLATIONS("catalog.filter.missing"),
}

/** Status shown in the first column; ordered by importance for sorting. */
internal enum class RowStatus { ERROR, CLASH, WARNING, DUPLICATE, OK }

/** One table row: an entry plus everything the renderers need. */
internal data class CatalogRow(val entry: CatalogEntry, val problems: List<CatalogProblem>) {

    val status: RowStatus = when {
        problems.any { it.severity == CatalogProblem.Severity.ERROR } -> RowStatus.ERROR
        problems.any { it.code == Codes.NAME_CLASH } -> RowStatus.CLASH
        problems.any { it.severity == CatalogProblem.Severity.WARNING && it.code != Codes.MERGEABLE } -> RowStatus.WARNING
        entry.duplicates.isNotEmpty() || problems.any { it.code == Codes.MERGEABLE } -> RowStatus.DUPLICATE
        else -> RowStatus.OK
    }

    fun matches(filter: CatalogFilter): Boolean = when (filter) {
        CatalogFilter.ALL -> true
        CatalogFilter.PROBLEMS -> problems.isNotEmpty()
        CatalogFilter.CLASHES -> problems.any { it.code == Codes.NAME_CLASH || it.code == Codes.NAME_CONFLICT_IN_MODULE }
        CatalogFilter.DUPLICATES -> entry.duplicates.isNotEmpty() || problems.any { it.code == Codes.MERGEABLE }
        CatalogFilter.MISSING_TRANSLATIONS -> problems.any { it.code == Codes.MISSING_TRANSLATION }
    }

    fun matches(search: String): Boolean {
        if (search.isBlank()) return true
        val needle = search.trim()
        return entry.id.contains(needle, ignoreCase = true) ||
            entry.name.contains(needle, ignoreCase = true) ||
            entry.context?.contains(needle, ignoreCase = true) == true ||
            entry.modules.any { it.value.contains(needle, ignoreCase = true) } ||
            entry.values.values.any { display(it).contains(needle, ignoreCase = true) }
    }

    companion object {
        /** Single-line display of a value for table cells and search. */
        fun display(value: ResourceValue?): String = when (value) {
            null -> ""
            is ResourceValue.Text -> value.text.replace("\n", "⏎")
            is ResourceValue.Plural -> value.forms.entries.joinToString("  ·  ") { "${it.key.yamlName}: ${it.value}" }
            is ResourceValue.StringArray -> value.items.joinToString("  ·  ", prefix = "[", postfix = "]")
        }
    }
}

/**
 * Table model of the catalog view. Columns: status, name, translatable, one column per locale, modules, context.
 * Must only be used on the EDT (Swing).
 */
internal class CatalogTableModel : AbstractTableModel() {

    private var locales: List<LocaleTag> = emptyList()
    private var allRows: List<CatalogRow> = emptyList()
    private var rows: List<CatalogRow> = emptyList()
    private var filter: CatalogFilter = CatalogFilter.ALL
    private var search: String = ""

    /** Total number of entries before filtering. */
    val totalCount: Int get() = allRows.size

    fun setState(state: CatalogState.Loaded) {
        val localesChanged = state.catalog.locales != locales
        locales = state.catalog.locales
        allRows = state.catalog.entries.values.map { CatalogRow(it, state.problemsById[it.id].orEmpty()) }
        applyFilter(structureChanged = localesChanged)
    }

    /** Removes all rows and columns (used for empty states). */
    fun clear() {
        locales = emptyList()
        allRows = emptyList()
        applyFilter(structureChanged = true)
    }

    fun setFilter(filter: CatalogFilter, search: String) {
        this.filter = filter
        this.search = search
        applyFilter(structureChanged = false)
    }

    fun rowAt(index: Int): CatalogRow = rows[index]

    private fun applyFilter(structureChanged: Boolean) {
        rows = allRows.filter { it.matches(filter) && it.matches(search) }
        if (structureChanged) fireTableStructureChanged() else fireTableDataChanged()
    }

    override fun getRowCount(): Int = rows.size

    override fun getColumnCount(): Int = FIXED_LEADING + locales.size + FIXED_TRAILING

    override fun getColumnName(column: Int): String = when {
        column == COL_STATUS -> ""
        column == COL_NAME -> "Key"
        column == COL_TRANSLATABLE -> "Translatable"
        column < FIXED_LEADING + locales.size -> locales[column - FIXED_LEADING].value
        column == FIXED_LEADING + locales.size -> "Modules"
        else -> "Comment"
    }

    override fun getColumnClass(column: Int): Class<*> = when (column) {
        COL_STATUS -> RowStatus::class.java
        COL_TRANSLATABLE -> java.lang.Boolean::class.java
        else -> String::class.java
    }

    override fun getValueAt(rowIndex: Int, column: Int): Any {
        val row = rows[rowIndex]
        return when {
            column == COL_STATUS -> row.status
            column == COL_NAME -> row.entry.name
            column == COL_TRANSLATABLE -> row.entry.translatable
            column < FIXED_LEADING + locales.size -> CatalogRow.display(row.entry.values[locales[column - FIXED_LEADING]])
            column == FIXED_LEADING + locales.size -> row.entry.modules.joinToString(", ")
            else -> row.entry.context.orEmpty()
        }
    }

    override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = false

    /** Whether [column] shows a translation. */
    fun isLocaleColumn(column: Int): Boolean = column in FIXED_LEADING until FIXED_LEADING + locales.size

    fun isModulesColumn(column: Int): Boolean = column == FIXED_LEADING + locales.size

    companion object {
        const val COL_STATUS = 0
        const val COL_NAME = 1
        const val COL_TRANSLATABLE = 2
        private const val FIXED_LEADING = 3
        private const val FIXED_TRAILING = 2
    }
}
