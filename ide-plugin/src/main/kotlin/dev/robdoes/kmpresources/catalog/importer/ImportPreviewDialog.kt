package dev.robdoes.kmpresources.catalog.importer

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import java.awt.Dimension
import javax.swing.JComponent

/**
 * Shows the result of the import dry run before anything is written: the key figures, what applying does to the
 * resource files, and the full report. OK applies the import; it is disabled while the report has blocking problems.
 *
 * @param report the text of `build/kmpResources/import-report.md`.
 */
internal class ImportPreviewDialog(
    project: Project,
    private val summary: ImportReportSummary,
    private val report: String,
) : DialogWrapper(project) {

    init {
        title = message("catalog.import.title")
        setOKButtonText(message("catalog.import.preview.apply"))
        isOKActionEnabled = summary.canApply
        init()
    }

    override fun createCenterPanel(): JComponent {
        val reportArea = JBTextArea(report).apply {
            isEditable = false
            font = JBUI.Fonts.create(java.awt.Font.MONOSPACED, font.size)
            caretPosition = 0
        }
        val scroll = JBScrollPane(reportArea).apply { preferredSize = Dimension(JBUI.scale(720), JBUI.scale(320)) }
        return panel {
            row { label(message("catalog.import.preview.summary", summary.entries, summary.files, summary.modules)) }
            row { label(message("catalog.import.preview.review", summary.clashes, summary.duplicates)) }
            row {
                comment(
                    if (summary.canApply) message("catalog.import.preview.effect", summary.files)
                    else message("catalog.import.preview.blocked", summary.blocking),
                )
            }
            row { cell(scroll).align(Align.FILL) }.resizableRow()
        }
    }
}
