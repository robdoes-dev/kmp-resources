package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.CheckBoxList
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.ModulePath
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

/**
 * Lets the user choose the modules a resource is generated into: all Gradle modules of the project as a searchable
 * checkbox list, the current ones pre-selected. Modules that are in the catalog but no longer in the build are kept
 * in the list so they can be removed.
 *
 * @param available all modules of the build.
 * @param selected the currently assigned modules.
 */
internal class ModuleChooserDialog(
    project: Project,
    available: List<ModulePath>,
    selected: Collection<ModulePath>,
    resourceName: String,
) : DialogWrapper(project) {

    private val all: List<ModulePath> = (available + selected).distinct().sorted()
    private val checked = selected.toMutableSet()
    private val list = CheckBoxList<ModulePath>()
    private val search = SearchTextField(false)
    private val summary = JBLabel()

    /** The chosen modules, sorted. */
    val result: List<ModulePath> get() = checked.sorted()

    init {
        title = message("catalog.modules.dialog.title", resourceName)
        list.setCheckBoxListListener { index, value ->
            list.getItemAt(index)?.let { if (value) checked += it else checked -= it }
            updateSummary()
        }
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = fill()
        })
        fill()
        init()
    }

    private fun fill() {
        val needle = search.text.trim()
        list.clear()
        all.filter { needle.isEmpty() || it.value.contains(needle, ignoreCase = true) }
            .forEach { list.addItem(it, it.value, it in checked) }
        updateSummary()
    }

    private fun updateSummary() {
        summary.text = message("catalog.modules.dialog.summary", checked.size, all.size)
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
        add(search, BorderLayout.NORTH)
        add(JBScrollPane(list).apply { preferredSize = JBUI.size(420, 360) }, BorderLayout.CENTER)
        add(summary, BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = search.textEditor
}
