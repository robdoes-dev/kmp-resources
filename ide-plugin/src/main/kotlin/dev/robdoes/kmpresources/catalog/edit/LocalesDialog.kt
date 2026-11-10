package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.ui.CollectionListModel
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBList
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import javax.swing.JComponent

/**
 * Adds and removes catalog locales. Changes are collected and applied together on OK as one
 * [CatalogEdit.ChangeLocales] (one undo step).
 *
 * Removing a locale deletes all its translations, so it asks for confirmation with the number of translations and
 * affected modules and requires typing the locale code. The default locale cannot be removed.
 */
internal class LocalesDialog(private val project: Project, private val catalog: Catalog) : DialogWrapper(project) {

    private val model = CollectionListModel(catalog.locales.toMutableList())
    private val list = JBList(model).apply {
        cellRenderer = SimpleListCellRenderer.create("") { locale ->
            val count = translations(locale)
            buildString {
                append(locale.value)
                if (locale == catalog.defaultLocale) append("  ").append(message("catalog.locales.default"))
                if (locale in added) append("  ").append(message("catalog.locales.new"))
                else append("  ").append(message("catalog.locales.count", count))
                if (ResourcePlatform.COMPOSE.valuesFolder(locale, isDefault = locale == catalog.defaultLocale) == null) {
                    append("  ").append(message("catalog.locales.compose.unsupported"))
                }
            }
        }
    }

    private val added = mutableListOf<LocaleTag>()
    private val removed = mutableListOf<LocaleTag>()

    /** The change to apply; `null` if nothing changed. Available after OK. */
    val result: CatalogEdit.ChangeLocales?
        get() = if (added.isEmpty() && removed.isEmpty()) null else CatalogEdit.ChangeLocales(added.toList(), removed.toList())

    init {
        title = message("catalog.locales.title")
        setOKButtonText(message("catalog.locales.apply"))
        init()
    }

    override fun createCenterPanel(): JComponent {
        val decorated = ToolbarDecorator.createDecorator(list)
            .setAddAction { addLocale() }
            .setRemoveAction { list.selectedValue?.let(::removeLocale) }
            .setRemoveActionUpdater { list.selectedValue != null && list.selectedValue != catalog.defaultLocale }
            .disableUpDownActions()
            .createPanel()
        return panel {
            row { comment(message("catalog.locales.intro")) }
            row { cell(decorated).align(AlignX.FILL) }
        }
    }

    private fun translations(locale: LocaleTag): Int = catalog.entries.values.count { locale in it.values }

    private fun addLocale() {
        val input = Messages.showInputDialog(
            project, message("catalog.locales.add.prompt"), message("catalog.locales.add.title"), null, "",
            object : InputValidatorEx {
                override fun getErrorText(text: String?): String? {
                    val tag = text?.trim()?.let(LocaleTag::parseOrNull) ?: return message("catalog.locales.add.invalid")
                    return if (tag in model.items) message("catalog.locales.add.exists", tag.value) else null
                }
                override fun checkInput(text: String?) = getErrorText(text) == null
                override fun canClose(text: String?) = checkInput(text)
            },
        ) ?: return
        val locale = LocaleTag.parse(input.trim())
        if (locale in removed) removed -= locale else added += locale
        model.add(locale)
        list.setSelectedValue(locale, true)
    }

    private fun removeLocale(locale: LocaleTag) {
        if (locale == catalog.defaultLocale) return
        if (locale in added) {
            added -= locale
            model.remove(locale)
            return
        }
        val count = translations(locale)
        val modules = catalog.entries.values.filter { locale in it.values }.flatMap { it.modules }.distinct().size
        val typed = Messages.showInputDialog(
            project,
            message("catalog.locales.remove.message", locale.value, count, modules),
            message("catalog.locales.remove.title", locale.value),
            Messages.getWarningIcon(),
            "",
            object : InputValidatorEx {
                override fun getErrorText(text: String?): String? = if (text?.trim() == locale.value) null else message("catalog.locales.remove.type", locale.value)
                override fun checkInput(text: String?) = getErrorText(text) == null
                override fun canClose(text: String?) = checkInput(text)
            },
        ) ?: return
        if (typed.trim() != locale.value) return
        removed += locale
        model.remove(locale)
    }
}
