package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import dev.robdoes.kmpresources.catalog.ui.textListRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.EntryIds
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import javax.swing.JComponent

/**
 * Modal dialog to create or edit one catalog entry: name, type, translatable flag, modules, comment and the value
 * of every locale.
 *
 * Input is validated live with the same [CatalogValidator] Gradle uses: errors disable OK, warnings are shown but
 * allow saving. Closing with unsaved changes asks for confirmation (configurable).
 *
 * @param catalog the current catalog, used for validation and conflict checks.
 * @param original the entry to edit, or `null` to create a new one.
 * @param availableModules all Gradle modules of the project (for the module chooser).
 * @param preselectedModules modules of a new entry.
 * @param initialName name of a new entry (e.g. taken from an unresolved `Res.string.<name>` in code).
 * @param initialType type of a new entry.
 * @param focusName whether to focus and select the name field (opened by Rename in code).
 */
internal class CatalogEntryDialog(
    private val project: Project,
    private val catalog: Catalog,
    private val original: CatalogEntry?,
    private val availableModules: List<ModulePath>,
    preselectedModules: List<ModulePath> = emptyList(),
    initialName: String = "",
    initialType: ResourceType? = null,
    private val focusName: Boolean = false,
) : DialogWrapper(project) {

    private val nameField = JBTextField(original?.name ?: initialName, 40)
    private val typeBox = ComboBox(ResourceType.entries.toTypedArray()).apply {
        selectedItem = original?.type ?: initialType ?: ResourceType.STRING
        isEnabled = original == null // changing the type of an existing resource would break code references
        renderer = textListRenderer { it.yamlName }
    }
    private val translatableBox = JBCheckBox(message("catalog.dialog.translatable"), original?.translatable ?: true)
    private val contextArea = JBTextArea(original?.context.orEmpty(), 2, 40).apply { lineWrap = true; wrapStyleWord = true }
    private val xmlCommentBox = JBCheckBox(message("catalog.dialog.xml.comment"), original?.xmlComment ?: false)
    private var modules: List<ModulePath> = original?.modules ?: preselectedModules
    private val modulesLabel = JBLabel()
    private val valueAreas: Map<LocaleTag, JBTextArea> = catalog.locales.associateWith { locale ->
        JBTextArea(original?.values?.get(locale)?.let(::toEditorText).orEmpty(), 2, 40).apply { lineWrap = true; wrapStyleWord = true }
    }
    private val initial: CatalogEntry? by lazy { buildEntry() }

    /** The entry to save; available after OK. */
    var result: CatalogEntry? = null
        private set

    init {
        title = if (original == null) message("catalog.dialog.title.new") else message("catalog.dialog.title.edit", original.name)
        setOKButtonText(message("catalog.dialog.save"))
        updateModulesLabel()
        init()
        initial // snapshot after the fields are filled
        if (focusName) nameField.selectAll()
        initValidation()
    }

    override fun createCenterPanel(): JComponent = panel {
        row(message("catalog.dialog.name")) {
            cell(nameField).align(AlignX.FILL)
                .comment(if (original != null) message("catalog.dialog.name.rename.comment") else message("catalog.dialog.name.comment"))
        }
        row(message("catalog.dialog.type")) { cell(typeBox) }
        row("") { cell(translatableBox) }
        row(message("catalog.dialog.modules")) {
            cell(modulesLabel).align(AlignX.FILL)
            link(message("catalog.dialog.modules.change")) { chooseModules() }
        }
        group(message("catalog.dialog.values")) {
            row { comment(message("catalog.dialog.values.comment")) }
            catalog.locales.forEach { locale ->
                val label = if (locale == catalog.defaultLocale) message("catalog.dialog.default.locale", locale.value) else locale.value
                row(label) { cell(JBScrollPane(valueAreas.getValue(locale))).align(AlignX.FILL) }
            }
        }
        group(message("catalog.dialog.context")) {
            row { cell(JBScrollPane(contextArea)).align(AlignX.FILL).comment(message("catalog.dialog.context.comment")) }
            row { cell(xmlCommentBox) }
        }
    }

    override fun getPreferredFocusedComponent(): JComponent =
        if (focusName || (original == null && nameField.text.isBlank())) nameField else valueAreas[catalog.defaultLocale] ?: nameField

    private fun chooseModules() {
        val chooser = ModuleChooserDialog(project, availableModules, modules, nameField.text.ifBlank { "…" })
        if (chooser.showAndGet()) {
            modules = chooser.result
            updateModulesLabel()
        }
    }

    private fun updateModulesLabel() {
        modulesLabel.text = if (modules.isEmpty()) message("catalog.dialog.modules.none") else modules.joinToString(", ")
    }

    // ---------------------------------------------------------------------------------------------------------
    // Building and validating the entry

    private fun buildEntry(): CatalogEntry? {
        val name = nameField.text.trim()
        val type = typeBox.item ?: ResourceType.STRING
        val values = linkedMapOf<LocaleTag, ResourceValue>()
        for ((locale, area) in valueAreas) {
            parseValue(area.text, type)?.let { values[locale] = it }
        }
        return CatalogEntry(
            id = idFor(name),
            type = type,
            modules = modules.sorted(),
            values = values,
            name = name,
            context = contextArea.text.trim().ifEmpty { null },
            translatable = translatableBox.isSelected,
            sourceSet = original?.sourceSet,
            xmlComment = xmlCommentBox.isSelected,
            duplicates = original?.duplicates.orEmpty(),
            resolution = original?.resolution,
            // Not editable in the dialog; kept so editing an entry does not drop them.
            formatted = original?.formatted ?: true,
            xmlAttributes = original?.xmlAttributes.orEmpty(),
        )
    }

    /** Keeps the id scheme: module-qualified ids keep their module, plain ids follow the name. */
    private fun idFor(name: String): String {
        val old = original
        return when {
            old != null && EntryIds.moduleOf(old.id) != null -> EntryIds.qualified(EntryIds.moduleOf(old.id)!!, name)
            old != null -> name
            modules.size == 1 -> EntryIds.qualified(modules.single(), name)
            else -> name
        }
    }

    override fun doValidateAll(): List<ValidationInfo> {
        val name = nameField.text.trim()
        if (!EntryIds.isValidName(name)) return listOf(ValidationInfo(message("catalog.dialog.error.name"), nameField))
        formatErrors().firstOrNull()?.let { return listOf(it) }

        val entry = buildEntry() ?: return emptyList()
        val others = catalog.entries - (original?.id ?: "")
        if (entry.id in others) return listOf(ValidationInfo(message("catalog.dialog.error.id.exists", entry.id), nameField))
        if (catalog.defaultLocale !in entry.values) {
            return listOf(ValidationInfo(message("catalog.dialog.error.default"), valueAreas[catalog.defaultLocale]))
        }

        val candidate = catalog.copy(entries = (others + (entry.id to entry)).toSortedMap())
        val problems = CatalogValidator().validate(candidate).filter { it.key == entry.id }
        return problems.sortedBy { it.severity.ordinal }.take(MAX_MESSAGES).map { problem ->
            val component = when (problem.code) {
                Codes.NAME_CONFLICT_IN_MODULE, Codes.NAME_CLASH, Codes.MERGEABLE -> nameField
                Codes.NO_MODULES -> modulesLabel
                else -> null
            }
            val info = ValidationInfo(problem.message.removePrefix("'${entry.id}' ").replaceFirstChar { it.uppercase() }, component)
            if (problem.severity == CatalogProblem.Severity.ERROR) info else info.asWarning().withOKEnabled()
        }
    }

    /** Syntax errors of plural / array input, reported at the offending field. */
    private fun formatErrors(): List<ValidationInfo> {
        if (typeBox.item != ResourceType.PLURAL) return emptyList()
        return valueAreas.mapNotNull { (locale, area) ->
            val bad = area.text.lines().filter { it.isNotBlank() }.firstOrNull { line ->
                val category = line.substringBefore(':', "").trim()
                PluralCategory.fromYamlName(category) == null || !line.contains(':')
            }
            bad?.let { ValidationInfo(message("catalog.dialog.error.plural", locale.value, it.trim()), area) }
        }
    }

    override fun doOKAction() {
        result = buildEntry()
        super.doOKAction()
    }

    override fun doCancelAction() {
        val dirty = buildEntry() != initial
        if (dirty && KmpResourcesSettings.getInstance().state.confirmDiscardChanges) {
            val discard = Messages.showYesNoDialog(
                project,
                message("catalog.dialog.discard.message"),
                message("catalog.dialog.discard.title"),
                message("catalog.dialog.discard.yes"),
                message("catalog.dialog.discard.no"),
                Messages.getWarningIcon(),
            )
            if (discard != Messages.YES) return
        }
        super.doCancelAction()
    }

    private companion object {
        const val MAX_MESSAGES = 3

        /** Text shown in the editor for a value: plain text, `category: text` lines, or one item per line. */
        fun toEditorText(value: ResourceValue): String = when (value) {
            is ResourceValue.Text -> value.text
            is ResourceValue.Plural -> value.forms.entries.joinToString("\n") { "${it.key.yamlName}: ${it.value}" }
            is ResourceValue.StringArray -> value.items.joinToString("\n")
        }

        /** Parses editor text back; blank input means "not translated". */
        fun parseValue(text: String, type: ResourceType): ResourceValue? {
            if (text.isBlank()) return null
            return when (type) {
                ResourceType.STRING -> ResourceValue.Text(text)
                ResourceType.ARRAY -> ResourceValue.StringArray(text.trimEnd('\n').lines())
                ResourceType.PLURAL -> {
                    val forms = text.lines().filter { it.isNotBlank() && it.contains(':') }.mapNotNull { line ->
                        PluralCategory.fromYamlName(line.substringBefore(':').trim())?.let { it to line.substringAfter(':').trimStart() }
                    }.toMap()
                    ResourceValue.Plural(PluralCategory.entries.filter { it in forms }.associateWith { forms.getValue(it) })
                }
            }
        }
    }
}
