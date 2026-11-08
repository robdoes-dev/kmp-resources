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
    UNUSED("catalog.filter.unused"),
    ;

    /** Filters that show groups of related entries next to each other. */
    val isGrouped: Boolean get() = this == CLASHES || this == DUPLICATES
}

/** Status shown in the first column; ordered by importance for sorting. */
internal enum class RowStatus { ERROR, CLASH, WARNING, DUPLICATE, OK }

/**
 * One table row: an entry plus everything renderers and the detail view need.
 *
 * @property clashVariants other entries with the same name but different values (name clash).
 * @property duplicateEntries other entries with a different name but the same default value.
 * @property unused whether no `Res.*` reference to this resource was found (`null` = not computed yet).
 */
internal data class CatalogRow(
    val entry: CatalogEntry,
    val problems: List<CatalogProblem>,
    val clashVariants: List<CatalogEntry>,
    val duplicateEntries: List<CatalogEntry>,
    val unused: Boolean?,
) {

    val status: RowStatus = when {
        problems.any { it.severity == CatalogProblem.Severity.ERROR } -> RowStatus.ERROR
        problems.any { it.code == Codes.NAME_CLASH } -> RowStatus.CLASH
        problems.any { it.severity == CatalogProblem.Severity.WARNING && it.code != Codes.MERGEABLE } -> RowStatus.WARNING
        duplicateEntries.isNotEmpty() || problems.any { it.code == Codes.MERGEABLE } -> RowStatus.DUPLICATE
        else -> RowStatus.OK
    }

    fun matches(filter: CatalogFilter): Boolean = when (filter) {
        CatalogFilter.ALL -> true
        CatalogFilter.PROBLEMS -> problems.isNotEmpty()
        CatalogFilter.CLASHES -> clashVariants.isNotEmpty() || problems.any { it.code == Codes.NAME_CONFLICT_IN_MODULE }
        CatalogFilter.DUPLICATES -> duplicateEntries.isNotEmpty()
        CatalogFilter.MISSING_TRANSLATIONS -> problems.any { it.code == Codes.MISSING_TRANSLATION }
        CatalogFilter.UNUSED -> unused == true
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

    /** Key used to keep related rows together in grouped filters. */
    fun groupKey(filter: CatalogFilter, defaultLocale: LocaleTag): String = when (filter) {
        CatalogFilter.CLASHES -> "${entry.type}:${entry.name}"
        CatalogFilter.DUPLICATES -> "${entry.type}:${display(entry.values[defaultLocale])}"
        else -> entry.id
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

    var locales: List<LocaleTag> = emptyList()
        private set
    private var defaultLocale: LocaleTag? = null
    private var allRows: List<CatalogRow> = emptyList()
    private var rows: List<CatalogRow> = emptyList()
    private var groupIndex: IntArray = IntArray(0)
    private var unusedIds: Set<String>? = null

    var filter: CatalogFilter = CatalogFilter.ALL
        private set
    private var search: String = ""

    /** Total number of entries before filtering. */
    val totalCount: Int get() = allRows.size

    fun setState(state: CatalogState.Loaded) {
        val catalog = state.catalog
        val localesChanged = catalog.locales != locales
        locales = catalog.locales
        defaultLocale = catalog.defaultLocale
        val byName = catalog.entries.values.groupBy { it.type to it.name }
        val byDefaultValue = catalog.entries.values.groupBy { it.type to it.values[catalog.defaultLocale] }
        allRows = catalog.entries.values.map { entry ->
            val sameName = byName.getValue(entry.type to entry.name) - entry
            CatalogRow(
                entry = entry,
                problems = state.problemsById[entry.id].orEmpty(),
                clashVariants = sameName.filter { it.values != entry.values },
                duplicateEntries = entry.values[catalog.defaultLocale]
                    ?.let { byDefaultValue[entry.type to it].orEmpty() - entry }.orEmpty()
                    .filter { it.name != entry.name },
                unused = unusedIds?.let { entry.id in it },
            )
        }
        applyFilter(structureChanged = localesChanged)
    }

    /** Sets the result of the usage search; `null` means "not computed". */
    fun setUnused(ids: Set<String>?) {
        unusedIds = ids
        allRows = allRows.map { it.copy(unused = ids?.let { set -> it.entry.id in set }) }
        applyFilter(structureChanged = false)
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

    fun indexOf(id: String): Int = rows.indexOfFirst { it.entry.id == id }

    /** Index of the group a row belongs to in grouped filters (used for alternating backgrounds). */
    fun groupOf(index: Int): Int = groupIndex.getOrElse(index) { 0 }

    private fun applyFilter(structureChanged: Boolean) {
        val matching = allRows.filter { it.matches(filter) && it.matches(search) }
        val locale = defaultLocale
        rows = if (filter.isGrouped && locale != null) {
            matching.sortedWith(compareBy({ it.groupKey(filter, locale) }, { it.entry.id }))
        } else {
            matching
        }
        groupIndex = IntArray(rows.size).also { groups ->
            var group = 0
            for (i in rows.indices) {
                if (i > 0 && locale != null && rows[i].groupKey(filter, locale) != rows[i - 1].groupKey(filter, locale)) group++
                groups[i] = group
            }
        }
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

    /** Whether [column] is the modules column (opens the module chooser on click). */
    fun isModulesColumn(column: Int): Boolean = column == FIXED_LEADING + locales.size

    companion object {
        const val COL_STATUS = 0
        const val COL_NAME = 1
        const val COL_TRANSLATABLE = 2
        private const val FIXED_LEADING = 3
        private const val FIXED_TRAILING = 2
    }
}
