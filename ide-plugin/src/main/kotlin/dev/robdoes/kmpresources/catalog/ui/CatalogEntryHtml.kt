package dev.robdoes.kmpresources.catalog.ui

import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.core.yaml.CatalogProblem

/**
 * Builds the HTML shown in the status tooltip and in the detail view of the catalog table.
 *
 * Layout: a bold headline with a one-line explanation per finding, a compact table comparing the involved entries
 * (this entry first, differing cells highlighted), remaining problems as a list and the catalog id at the end.
 * Entry ids in the detail view are links (`entry:<id>`) to jump to that entry.
 */
internal object CatalogEntryHtml {

    /** Link prefix used for entry links in [render] with `links = true`. */
    const val ENTRY_LINK = "entry:"

    /** Link prefix for "merge these entries" in the detail view: `merge:<id>,<id>,…`. */
    const val MERGE_LINK = "merge:"

    /**
     * @param links render other entry ids as hyperlinks (detail view) instead of plain text (tooltip).
     * @param includeOk render a short "no problems" note for rows without findings.
     */
    fun render(row: CatalogRow, locales: List<LocaleTag>, links: Boolean, includeOk: Boolean = false): String? {
        val sections = mutableListOf<String>()

        row.ignored?.let { source ->
            sections += section(
                title = message("catalog.detail.ignored.title"),
                color = UIUtil.getContextHelpForeground(),
                explanation = message("catalog.detail.ignored.explanation", dev.robdoes.kmpresources.core.ignore.IgnoreRules.FILE_NAME, source.rule),
                table = source.files.joinToString("", prefix = "<ul style='margin-left:12px'>", postfix = "</ul>") { "<li><code>${escape(it)}</code></li>" },
            )
        }

        if (row.clashVariants.isNotEmpty()) {
            sections += section(
                title = message("catalog.detail.clash.title"),
                color = JBColor.RED,
                explanation = message("catalog.detail.clash.explanation", row.entry.name),
                table = comparison(row.entry, row.clashVariants, locales, links) + mergeLink(row.entry, row.clashVariants, links),
            )
        }
        if (row.duplicateEntries.isNotEmpty()) {
            sections += section(
                title = message("catalog.detail.duplicates.title", row.duplicateEntries.size),
                color = JBColor.BLUE,
                explanation = message("catalog.detail.duplicates.explanation"),
                table = comparison(row.entry, row.duplicateEntries, locales, links) + mergeLink(row.entry, row.duplicateEntries, links),
            )
        }
        val shown = setOf(Codes.NAME_CLASH, Codes.MERGEABLE)
        val others = row.problems.filter { it.code !in shown }
        if (others.isNotEmpty()) {
            sections += buildString {
                append("<ul style='margin-left:12px'>")
                others.sortedBy { it.severity.ordinal }.forEach { problem ->
                    val color = if (problem.severity == CatalogProblem.Severity.ERROR) JBColor.RED else JBColor.ORANGE
                    append("<li><span style='color:${hex(color)}'><b>").append(severityLabel(problem)).append("</b></span> ")
                        .append(escape(shortMessage(problem))).append("</li>")
                }
                append("</ul>")
            }
        }
        if (row.unused == true) sections += "<p>${escape(message("catalog.detail.unused"))}</p>"
        if (sections.isEmpty()) {
            if (!includeOk) return null
            sections += "<p>${escape(message("catalog.detail.ok"))}</p>"
        }

        return buildString {
            append("<html><body style='padding:4px'>")
            sections.forEach { append(it) }
            append("<p style='color:${hex(UIUtil.getContextHelpForeground())}'>")
                .append(escape(message("catalog.tooltip.id", row.entry.id.removePrefix(CatalogTableModel.IGNORED_ID_PREFIX))))
                .append(" · ").append(escape(row.entry.modules.joinToString()))
                .append("</p></body></html>")
        }
    }

    /** "Merge these entries…" below a comparison table; only for entries of one type and only in the detail view. */
    private fun mergeLink(entry: CatalogEntry, others: List<CatalogEntry>, links: Boolean): String {
        val all = listOf(entry) + others
        if (!links || all.map { it.type }.distinct().size != 1) return ""
        return "<p><a href='$MERGE_LINK${escape(all.joinToString(",") { it.id })}'>${escape(message("catalog.detail.merge", all.size))}</a></p>"
    }

    private fun section(title: String, color: java.awt.Color, explanation: String, table: String): String =
        "<p><b style='color:${hex(color)}'>${escape(title)}</b><br>${escape(explanation)}</p>$table"

    /** A table with one row per entry: id, modules and one column per locale; cells that differ are highlighted. */
    private fun comparison(entry: CatalogEntry, others: List<CatalogEntry>, locales: List<LocaleTag>, links: Boolean): String = buildString {
        val highlight = hex(JBColor(0xFFF3B0, 0x5C4A1A))
        append("<table cellspacing='0' cellpadding='3' style='margin-top:4px'>")
        append("<tr><th align='left'>").append(escape(message("catalog.detail.column.entry"))).append("</th>")
        append("<th align='left'>").append(escape(message("catalog.detail.column.modules"))).append("</th>")
        locales.forEach { append("<th align='left'>").append(escape(it.value)).append("</th>") }
        append("</tr>")
        (listOf(entry) + others.sortedBy { it.id }).forEach { current ->
            val isSelf = current == entry
            append("<tr>")
            append("<td>")
            when {
                isSelf -> append("<b>").append(escape(current.id)).append("</b> ").append(escape(message("catalog.detail.this")))
                links -> append("<a href='").append(ENTRY_LINK).append(escape(current.id)).append("'>").append(escape(current.id)).append("</a>")
                else -> append(escape(current.id))
            }
            append("</td><td>").append(escape(current.modules.joinToString())).append("</td>")
            locales.forEach { locale ->
                val text = CatalogRow.display(current.values[locale])
                val differs = !isSelf && current.values[locale] != entry.values[locale]
                append(if (differs) "<td style='background:$highlight'>" else "<td>")
                append(if (text.isEmpty()) "<i>–</i>" else escape(text.take(MAX_CELL)))
                append("</td>")
            }
            append("</tr>")
        }
        append("</table>")
    }

    private fun severityLabel(problem: CatalogProblem): String = when (problem.code) {
        Codes.MISSING_TRANSLATION -> message("catalog.detail.label.missing")
        Codes.FORMAT_MISMATCH -> message("catalog.detail.label.format")
        Codes.LITERAL_ESCAPE -> message("catalog.detail.label.escape")
        Codes.PLURAL_CATEGORY_MISSING, Codes.PLURAL_OTHER_MISSING -> message("catalog.detail.label.plural")
        else -> if (problem.severity == CatalogProblem.Severity.ERROR) message("catalog.detail.label.error") else message("catalog.detail.label.warning")
    }

    /** Drops the leading "'<id>' " that validator messages start with; the id is shown separately. */
    private fun shortMessage(problem: CatalogProblem): String {
        val key = problem.key ?: return problem.message
        return problem.message.removePrefix("'$key' ").replaceFirstChar { it.uppercase() }
    }

    private fun hex(color: java.awt.Color): String = "#" + ColorUtil.toHex(color)

    private fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;")

    private const val MAX_CELL = 80
}
