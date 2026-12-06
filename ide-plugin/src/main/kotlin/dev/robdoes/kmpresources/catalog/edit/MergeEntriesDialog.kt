package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import dev.robdoes.kmpresources.catalog.ui.textListRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import javax.swing.JComponent

/**
 * Merges several entries of the same type into one: the user picks the name and, where the entries disagree, the
 * value of each locale. The result is generated into all modules of the sources; code references to the other names
 * are renamed by [CatalogEditor].
 *
 * The id follows the catalog's scheme: a plain id (the name) for entries shared by several modules, a module-qualified
 * id otherwise. The result is validated live like in [CatalogEntryDialog].
 */
internal class MergeEntriesDialog(
    project: Project,
    private val catalog: Catalog,
    private val sources: List<CatalogEntry>,
) : DialogWrapper(project) {

    init {
        require(sources.size >= 2 && sources.map { it.type }.distinct().size == 1) { "Merge needs at least two entries of one type" }
    }

    private val modules = sources.flatMap { it.modules }.distinct().sorted()

    private val nameBox = ComboBox(sources.map { it.name }.distinct().toTypedArray()).apply { isEditable = true }

    /** One choice per locale where the sources have different (non-empty) values; `null` = not translated. */
    private val valueChoices: Map<LocaleTag, ComboBox<Choice>> = catalog.locales.mapNotNull { locale ->
        val distinct = sources.mapNotNull { source -> source.values[locale]?.let { Choice(it, source.id) } }.distinctBy { it.value }
        if (distinct.size < 2) null else locale to ComboBox(distinct.toTypedArray()).apply {
            renderer = textListRenderer { "${display(it.value)}   (${it.from})" }
        }
    }.toMap()

    private val idLabel = JBLabel()

    /** The merged entry; available after OK. */
    var result: CatalogEntry? = null
        private set

    init {
        title = message("catalog.merge.title", sources.size)
        setOKButtonText(message("catalog.merge.ok"))
        (nameBox.editor.editorComponent as? javax.swing.text.JTextComponent)?.document?.addDocumentListener(object : com.intellij.ui.DocumentAdapter() {
            override fun textChanged(e: javax.swing.event.DocumentEvent) = updateId()
        })
        nameBox.addActionListener { updateId() }
        init()
        updateId()
        initValidation()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { comment(message("catalog.merge.intro", sources.joinToString { it.id })) }
        row(message("catalog.dialog.name")) {
            cell(nameBox).align(AlignX.FILL).comment(message("catalog.merge.name.comment"))
        }
        row(message("catalog.merge.id")) { cell(idLabel) }
        row(message("catalog.dialog.modules")) { label(modules.joinToString(", ")) }
        group(message("catalog.dialog.values")) {
            for (locale in catalog.locales) {
                val label = if (locale == catalog.defaultLocale) message("catalog.dialog.default.locale", locale.value) else locale.value
                row(label) {
                    val choice = valueChoices[locale]
                    if (choice != null) cell(choice).align(AlignX.FILL).comment(message("catalog.merge.value.differs"))
                    else label(sources.firstNotNullOfOrNull { it.values[locale] }?.let(::display) ?: message("catalog.merge.value.none"))
                }
            }
        }
    }

    override fun getPreferredFocusedComponent(): JComponent = nameBox

    private fun name(): String = ((nameBox.editor.item as? String) ?: nameBox.item.orEmpty()).trim()

    /** Shared entries get the plain name as id; single-module entries keep the module-qualified form. */
    private fun idFor(name: String): String = if (modules.size == 1) EntryIds.qualified(modules.single(), name) else name

    private fun updateId() {
        idLabel.text = idFor(name())
    }

    private fun buildResult(): CatalogEntry {
        val name = name()
        val first = sources.first()
        val values = linkedMapOf<LocaleTag, ResourceValue>()
        for (locale in catalog.locales) {
            val value = valueChoices[locale]?.item?.value ?: sources.firstNotNullOfOrNull { it.values[locale] }
            if (value != null) values[locale] = value
        }
        return CatalogEntry(
            id = idFor(name),
            type = first.type,
            modules = modules,
            values = values,
            name = name,
            context = sources.mapNotNull { it.context }.distinct().joinToString("\n").ifEmpty { null },
            translatable = sources.any { it.translatable },
            sourceSet = sources.mapNotNull { it.sourceSet }.distinct().singleOrNull(),
            xmlComment = sources.any { it.xmlComment },
            // formatted="false" from any source keeps AAPT2 from rejecting the merged text.
            formatted = sources.all { it.formatted },
            xmlAttributes = sources.fold(emptyMap()) { attributes, source -> source.xmlAttributes + attributes },
        )
    }

    override fun doValidateAll(): List<ValidationInfo> {
        val name = name()
        if (!EntryIds.isValidName(name)) return listOf(ValidationInfo(message("catalog.merge.error.name"), nameBox))
        val merged = buildResult()
        val sourceIds = sources.map { it.id }.toSet()
        if (merged.id in catalog.entries && merged.id !in sourceIds) return listOf(ValidationInfo(message("catalog.merge.error.id", merged.id), nameBox))
        val after = catalog.copy(entries = (catalog.entries - sourceIds + (merged.id to merged)).toSortedMap())
        return CatalogValidator().validate(after)
            .filter { it.key == merged.id }
            .take(3)
            .map { problem ->
                val info = ValidationInfo(problem.message.removePrefix("'${merged.id}' ").replaceFirstChar(Char::uppercaseChar), nameBox)
                if (problem.severity == CatalogProblem.Severity.ERROR) info else info.asWarning().withOKEnabled()
            }
    }

    override fun doOKAction() {
        result = buildResult()
        super.doOKAction()
    }

    /** A candidate value for one locale and the entry it comes from. */
    private class Choice(val value: ResourceValue, val from: String)

    private companion object {
        fun display(value: ResourceValue): String = when (value) {
            is ResourceValue.Text -> value.text
            is ResourceValue.Plural -> value.forms.entries.joinToString(" · ") { "${it.key.yamlName}: ${it.value}" }
            is ResourceValue.StringArray -> value.items.joinToString(" · ")
        }
    }
}
