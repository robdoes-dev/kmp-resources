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
    IGNORED("catalog.filter.ignored"),
    ;

    /** Filters that show groups of related entries next to each other. */
    val isGrouped: Boolean get() = this == CLASHES || this == DUPLICATES
}

/** Status shown in the first column; ordered by importance for sorting. */
internal enum class RowStatus { ERROR, CLASH, WARNING, DUPLICATE, OK, IGNORED }

/**
 * Where a read-only row comes from: string resources in files excluded by `.kmpresourcesignore`.
 *
 * @property files source files relative to the project root (one per locale folder).
 * @property rule the `.kmpresourcesignore` pattern that excluded them.
 */
internal data class IgnoredSource(val files: List<String>, val rule: String)

/**
 * One table row: an entry plus everything renderers and the detail view need.
 *
 * @property clashVariants other entries with the same name but different values (name clash).
 * @property duplicateEntries other entries with a different name but the same default value.
 * @property unused whether no `Res.*` reference to this resource was found (`null` = not computed yet).
 * @property ignored set for read-only rows from ignored files; such rows cannot be edited.
 */
internal data class CatalogRow(
    val entry: CatalogEntry,
    val problems: List<CatalogProblem>,
    val clashVariants: List<CatalogEntry>,
    val duplicateEntries: List<CatalogEntry>,
    val unused: Boolean?,
    val ignored: IgnoredSource? = null,
) {

    val status: RowStatus = when {
        ignored != null -> RowStatus.IGNORED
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
        CatalogFilter.IGNORED -> ignored != null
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
        val ignoredRows = ignoredRows(state)
        val byName = catalog.entries.values.groupBy { it.type to it.name }
        // Duplicates also consider ignored resources, e.g. a hand-written "Vienna" next to the generated time zones.
        val byDefaultValue = (catalog.entries.values + ignoredRows.map { it.entry }).groupBy { it.type to it.values[catalog.defaultLocale] }
        allRows = ignoredRows.map { row ->
            row.copy(duplicateEntries = row.entry.values[catalog.defaultLocale]
                ?.let { byDefaultValue[row.entry.type to it].orEmpty() - row.entry }.orEmpty().filter { it.name != row.entry.name })
        } + catalog.entries.values.map { entry ->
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

    /** One read-only row per (module, type, name) of ignored resources, locales merged from all folders. */
    private fun ignoredRows(state: CatalogState.Loaded): List<CatalogRow> =
        state.ignored.groupBy { Triple(it.module, it.element.type, it.element.name) }.map { (key, resources) ->
            val (module, type, name) = key
            val entry = CatalogEntry(
                id = "$IGNORED_ID_PREFIX${module.value}/$name",
                type = type,
                modules = listOf(module),
                values = resources.associate { (it.locale ?: state.catalog.defaultLocale) to it.element.value },
                name = name,
                translatable = resources.all { it.element.translatable },
            )
            CatalogRow(entry, emptyList(), emptyList(), emptyList(), unused = null, ignored = IgnoredSource(resources.map { it.relativePath }.distinct().sorted(), resources.first().rule))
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
        /** Prefix of the synthetic ids of read-only rows from ignored files. */
        const val IGNORED_ID_PREFIX = "ignored:"

        const val COL_STATUS = 0
        const val COL_NAME = 1
        const val COL_TRANSLATABLE = 2
        private const val FIXED_LEADING = 3
        private const val FIXED_TRAILING = 2
    }
}
