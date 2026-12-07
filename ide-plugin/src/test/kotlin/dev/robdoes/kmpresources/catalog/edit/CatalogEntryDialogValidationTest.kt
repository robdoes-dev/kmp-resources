package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue

/**
 * Value input and live validation of the edit dialog (docs/ide/editing-and-rename.md:23-38), driven through the
 * dialog's fields without showing it:
 *
 * - editing-and-rename.md:26 – "**plural** – one line per form: `one: %d day`, `other: %d days`. Unknown categories are
 *   flagged at the line."
 * - editing-and-rename.md:27 – "**array** – one item per line."
 * - editing-and-rename.md:28 – "An **empty** field means *not translated*".
 * - editing-and-rename.md:34-38 – "**Errors** – an invalid name, an id that already exists, a missing default value,
 *   a plural line without a valid category, … a name that collides within a module – disable *Save*. Where possible
 *   they are shown at the affected field … **Warnings** – missing translations, a name clash with other modules, … –
 *   are shown but allow saving."
 *
 * A [ValidationInfo] with `okEnabled == false` is what disables the OK (*Save*) button of a DialogWrapper.
 */
internal class CatalogEntryDialogValidationTest : BasePlatformTestCase() {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")

    private val existing = CatalogEntry(":app/existing", ResourceType.STRING, listOf(app), mapOf(en to ResourceValue.Text("Existing"), de to ResourceValue.Text("Vorhanden")))
    private val libSave = CatalogEntry(":lib/save", ResourceType.STRING, listOf(lib), mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern")))
    private val catalog = Catalog(en, listOf(en, de), listOf(existing, libSave).associateBy { it.id }.toSortedMap())

    private val dialogs = mutableListOf<CatalogEntryDialog>()

    override fun tearDown() {
        try {
            dialogs.forEach { it.close(DialogWrapper.CANCEL_EXIT_CODE) }
        } finally {
            super.tearDown()
        }
    }

    /** A "New Entry" dialog for module `:app`. */
    private fun newDialog(name: String, type: ResourceType = ResourceType.STRING): CatalogEntryDialog =
        CatalogEntryDialog(project, catalog, original = null, availableModules = listOf(app, lib), preselectedModules = listOf(app), initialName = name, initialType = type)
            .also { dialogs += it }

    /**
     * The dialog's form. Headless test dialogs have no content pane, so the form is found as the topmost ancestor of
     * the preferred focus component (a field of the form).
     */
    private fun CatalogEntryDialog.form(): javax.swing.JComponent =
        generateSequence(preferredFocusedComponent as java.awt.Component) { it.parent }.filterIsInstance<javax.swing.JComponent>().last()

    private fun CatalogEntryDialog.nameField(): JBTextField = UIUtil.findComponentOfType(form(), JBTextField::class.java)!!

    /** The value fields in locale order (the comment field comes after them). */
    private fun CatalogEntryDialog.valueField(locale: LocaleTag): JBTextArea =
        UIUtil.findComponentsOfType(form(), JBTextArea::class.java)[catalog.locales.indexOf(locale)]

    private fun CatalogEntryDialog.values(vararg values: Pair<LocaleTag, String>) = apply {
        values.forEach { (locale, text) -> valueField(locale).text = text }
    }

    private fun List<ValidationInfo>.errors() = filter { !it.okEnabled }
    private fun List<ValidationInfo>.warnings() = filter { it.okEnabled }

    private fun CatalogEntryDialog.save(): CatalogEntry {
        assertTrue("Save is enabled: ${performValidateAll()}", performValidateAll().errors().isEmpty())
        performOKAction()
        return result!!
    }

    fun testPluralIsOneLinePerForm() {
        val dialog = newDialog("days", ResourceType.PLURAL).values(en to "one: %d day\nother: %d days", de to "one: %d Tag\nother: %d Tage")
        val entry = dialog.save()
        assertEquals(
            ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d day", PluralCategory.OTHER to "%d days")),
            entry.values[en],
        )
    }

    fun testUnknownPluralCategoryIsAnErrorAtTheLine() {
        val dialog = newDialog("days", ResourceType.PLURAL).values(en to "one: %d day\nother: %d days", de to "one: %d Tag\nsome: %d Tage")
        val errors = dialog.performValidateAll().errors()
        assertFalse("an unknown category disables Save", errors.isEmpty())
        val error = errors.first()
        assertSame("shown at the affected value", dialog.valueField(de), error.component)
        assertTrue("the offending line is named: ${error.message}", error.message.contains("some: %d Tage"))
    }

    fun testArrayIsOneItemPerLine() {
        val dialog = newDialog("planets", ResourceType.ARRAY).values(en to "Mercury\nVenus", de to "Merkur\nVenus")
        assertEquals(ResourceValue.StringArray(listOf("Mercury", "Venus")), dialog.save().values[en])
    }

    fun testEmptyFieldMeansNotTranslatedAndIsOnlyAWarning() {
        val dialog = newDialog("greeting").values(en to "Hello", de to "")
        val problems = dialog.performValidateAll()
        assertTrue("missing translation is no error: $problems", problems.errors().isEmpty())
        assertTrue("missing translation is shown as a warning: $problems", problems.warnings().any { it.warning })
        val entry = dialog.save()
        assertEquals(mapOf(en to ResourceValue.Text("Hello")), entry.values)
    }

    fun testInvalidNameIsAnErrorAtTheNameField() {
        val dialog = newDialog("1st-title").values(en to "Title", de to "Titel")
        val errors = dialog.performValidateAll().errors()
        assertFalse(errors.isEmpty())
        assertSame(dialog.nameField(), errors.first().component)
    }

    fun testExistingIdIsAnError() {
        val dialog = newDialog("existing").values(en to "Again", de to "Nochmal")
        val errors = dialog.performValidateAll().errors()
        assertFalse("':app/existing' already exists", errors.isEmpty())
        assertSame(dialog.nameField(), errors.first().component)
    }

    fun testMissingDefaultValueIsAnErrorAtTheDefaultLocale() {
        val dialog = newDialog("greeting").values(en to "", de to "Hallo")
        val errors = dialog.performValidateAll().errors()
        assertFalse(errors.isEmpty())
        assertSame(dialog.valueField(en), errors.first().component)
    }

    fun testFormatArgumentMismatchIsAnError() {
        val dialog = newDialog("count").values(en to "%1\$d items", de to "%1\$s Elemente %2\$d")
        assertFalse(dialog.performValidateAll().errors().isEmpty())
    }

    fun testNameClashWithAnotherModuleIsOnlyAWarning() {
        val dialog = newDialog("save").values(en to "Save", de to "Sichern")
        val problems = dialog.performValidateAll()
        assertTrue("a clash with :lib/save allows saving: $problems", problems.errors().isEmpty())
        assertFalse("the clash is shown: $problems", problems.warnings().isEmpty())
        assertSame(dialog.nameField(), problems.warnings().first().component)
    }

    fun testNameCollidingWithinTheModuleIsAnError() {
        // `my.title` and `my_title` produce the same resource (`Res.string.my_title`) in :app.
        val dotted = existing.copy(id = ":app/my.title", name = "my.title")
        val dialog = CatalogEntryDialog(
            project, catalog.copy(entries = (catalog.entries + (dotted.id to dotted)).toSortedMap()),
            original = null, availableModules = listOf(app), preselectedModules = listOf(app), initialName = "my_title",
        ).also { dialogs += it }.values(en to "Title", de to "Titel")
        val errors = dialog.performValidateAll().errors()
        assertFalse("my_title collides with my.title in :app", errors.isEmpty())
        assertSame(dialog.nameField(), errors.first().component)
    }
}
