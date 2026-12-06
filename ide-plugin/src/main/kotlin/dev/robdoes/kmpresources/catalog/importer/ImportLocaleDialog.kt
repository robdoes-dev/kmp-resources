package dev.robdoes.kmpresources.catalog.importer

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import dev.robdoes.kmpresources.catalog.ui.textListRenderer
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.text.JTextComponent

/**
 * Asks which language the unqualified `values/` folders contain, the only input the import needs.
 *
 * Offers every locale Java knows, common ones first. Typing filters the list by tag or English name; any other
 * BCP 47 tag can be typed as well. Locales that already have their own `values-<locale>` folder are listed as found
 * translations and rejected as the default.
 *
 * @param translations locales of the translated `values-*` folders found in the project.
 */
internal class ImportLocaleDialog(project: Project, private val translations: Set<LocaleTag>) : DialogWrapper(project) {

    private val all = ImportLocales.suggestions(translations)
    private val model = CollectionComboBoxModel(all.map { it.value }.toMutableList(), all.firstOrNull()?.value)
    private val combo = ComboBox(model).apply {
        isEditable = true
        renderer = textListRenderer { value ->
            val name = LocaleTag.parseOrNull(value)?.let(ImportLocales::displayName).orEmpty()
            if (name.isEmpty()) value else "$value – $name"
        }
    }
    private val editor: JTextComponent get() = combo.editor.editorComponent as JTextComponent

    /** The chosen default locale; valid after OK. */
    val locale: LocaleTag get() = LocaleTag.parse(input())

    init {
        title = message("catalog.import.title")
        setOKButtonText(message("catalog.import.locale.next"))
        editor.addKeyListener(object : KeyAdapter() {
            override fun keyReleased(e: KeyEvent) {
                val navigation = e.keyCode == KeyEvent.VK_ENTER || e.keyCode == KeyEvent.VK_ESCAPE || e.keyCode == KeyEvent.VK_TAB
                val edit = e.keyChar != KeyEvent.CHAR_UNDEFINED || e.keyCode == KeyEvent.VK_BACK_SPACE || e.keyCode == KeyEvent.VK_DELETE
                if (edit && !navigation) filter()
            }
        })
        init()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { label(message("catalog.import.locale.question")) }
        // Above the field, so the open list never covers it.
        row {
            comment(
                if (translations.isEmpty()) message("catalog.import.locale.none")
                else message("catalog.import.locale.found", translations.joinToString { "${folder(it)} (${it.value})" }),
            )
        }
        row { cell(combo).align(AlignX.FILL).focused() }
        row { comment(message("catalog.import.locale.custom")) }
    }

    override fun doValidate(): ValidationInfo? = when (val problem = ImportLocales.problem(input(), translations)) {
        null -> null
        ImportLocales.Problem.Invalid -> ValidationInfo(message("catalog.import.locale.invalid"), combo)
        is ImportLocales.Problem.AlreadyTranslation ->
            ValidationInfo(message("catalog.import.locale.translation", folder(problem.tag), problem.tag.value), combo)
    }

    /** Narrows the list to the locales matching the typed text and keeps the text and caret as typed. */
    private fun filter() {
        val text = editor.text
        val caret = editor.caretPosition
        val matches = ImportLocales.matching(all, text).map { it.value }
        model.replaceAll(matches)
        model.selectedItem = text
        editor.text = text
        editor.caretPosition = caret.coerceAtMost(text.length)
        // Reopening resizes the popup to the new number of entries.
        combo.hidePopup()
        if (matches.isNotEmpty()) combo.showPopup()
    }

    private fun input(): String = editor.text.trim()

    private fun folder(tag: LocaleTag): String = ResourcePlatform.ANDROID.valuesFolder(tag, isDefault = false) ?: tag.value
}
