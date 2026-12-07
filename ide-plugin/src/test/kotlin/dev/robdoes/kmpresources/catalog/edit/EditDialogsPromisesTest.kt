package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.CheckBoxList
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.catalog.ModalDialogSupport
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import java.awt.event.KeyEvent
import javax.swing.JLabel
import javax.swing.JList

/**
 * Promises of the edit, module and locale dialogs, driven through their fields without showing them:
 *
 * - docs/ide/editing-and-rename.md, "Ids of new entries" and docs/catalog/format.md ("Which kind of id new entries
 *   get"): "A new entry with exactly **one** module gets a module-qualified id (`":feature:auth/login_hint"`); with
 *   several modules it gets a plain id (`login_hint`). Renaming keeps the id scheme of an existing entry."
 * - editing-and-rename.md, "The edit dialog": "Type | … Only for new entries – changing the type of an existing
 *   resource would break its code references."
 * - editing-and-rename.md: "Closing the dialog with unsaved changes asks for confirmation (can be turned off in the
 *   settings)."
 * - editing-and-rename.md, "Choosing modules": "Modules that are in the catalog but no longer in the build stay in
 *   the list, so you can remove them."
 * - editing-and-rename.md, "Locales": "*Manage Locales…* … lists the locales with the number of translations each
 *   has. Locales that Compose Multiplatform cannot express as a folder qualifier are marked."
 */
internal class EditDialogsPromisesTest : BasePlatformTestCase() {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")
    private val auth = ModulePath.parse(":feature:auth")

    private val title = CatalogEntry(":app/title", ResourceType.STRING, listOf(app), mapOf(en to ResourceValue.Text("Title"), de to ResourceValue.Text("Titel")))
    private val save = CatalogEntry("save", ResourceType.STRING, listOf(app, lib), mapOf(en to ResourceValue.Text("Save")))
    private val catalog = Catalog(en, listOf(en, de), listOf(title, save).associateBy { it.id }.toSortedMap())

    private val dialogs = mutableListOf<DialogWrapper>()
    private var previousDialog: TestDialog? = null

    override fun tearDown() {
        try {
            KmpResourcesSettings.getInstance().state.confirmDiscardChanges = true
            previousDialog?.let { TestDialogManager.setTestDialog(it) }
            dialogs.filterNot { it.isDisposed }.forEach { it.close(DialogWrapper.CANCEL_EXIT_CODE) }
        } finally {
            super.tearDown()
        }
    }

    private fun <T : DialogWrapper> T.tracked(): T = also { dialogs += it }

    private fun newEntry(modules: List<ModulePath>, name: String = "login_hint") =
        CatalogEntryDialog(project, catalog, original = null, availableModules = listOf(app, lib, auth), preselectedModules = modules, initialName = name).tracked()

    private fun editEntry(entry: CatalogEntry) =
        CatalogEntryDialog(project, catalog, original = entry, availableModules = listOf(app, lib, auth)).tracked()

    private fun CatalogEntryDialog.form() = ModalDialogSupport.form(this)
    private fun CatalogEntryDialog.nameField() = UIUtil.findComponentOfType(form(), JBTextField::class.java)!!
    private fun CatalogEntryDialog.typeBox() = UIUtil.findComponentOfType(form(), ComboBox::class.java)!!
    private fun CatalogEntryDialog.defaultValue() = UIUtil.findComponentsOfType(form(), JBTextArea::class.java).first()

    private fun CatalogEntryDialog.saved(): CatalogEntry {
        if (defaultValue().text.isBlank()) defaultValue().text = "Text"
        assertTrue("Save is enabled: ${performValidateAll()}", performValidateAll().none { !it.okEnabled })
        performOKAction()
        return result!!
    }

    // ---------------------------------------------------------------------------------------------------------
    // Ids of new entries

    fun testNewEntryWithOneModuleGetsAModuleQualifiedId() {
        assertEquals(":feature:auth/login_hint", newEntry(listOf(auth)).saved().id)
    }

    fun testNewEntryWithSeveralModulesGetsAPlainId() {
        assertEquals("login_hint", newEntry(listOf(app, auth)).saved().id)
    }

    fun testRenamingKeepsTheIdSchemeOfTheEntry() {
        val qualified = editEntry(title).apply { nameField().text = "heading" }.saved()
        assertEquals(":app/heading", qualified.id)
        assertEquals("heading", qualified.name)

        val plain = editEntry(save).apply { nameField().text = "store" }.saved()
        assertEquals("store", plain.id)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Type

    fun testTypeCanOnlyBeChosenForNewEntries() {
        assertTrue("new entry: type can be chosen", newEntry(listOf(app)).typeBox().isEnabled)
        val existing = editEntry(title)
        assertFalse("existing entry: type is fixed", existing.typeBox().isEnabled)
        assertEquals(ResourceType.STRING, existing.typeBox().selectedItem)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Confirmation before discarding

    private fun answerConfirmations(answer: Int): MutableList<String> {
        val messages = mutableListOf<String>()
        previousDialog = TestDialogManager.setTestDialog { message -> messages += message; answer }
        return messages
    }

    fun testClosingWithUnsavedChangesAsksAndKeepEditingKeepsTheDialogOpen() {
        val confirmations = answerConfirmations(Messages.NO)
        val dialog = editEntry(title)
        dialog.defaultValue().text = "Changed"

        dialog.doCancelAction()

        assertEquals(listOf(message("catalog.dialog.discard.message")), confirmations)
        assertFalse("Keep Editing leaves the dialog open", dialog.isDisposed)

        answerConfirmations(Messages.YES)
        dialog.doCancelAction()
        assertTrue("Discard closes it", dialog.isDisposed)
    }

    fun testClosingWithoutChangesDoesNotAsk() {
        val confirmations = answerConfirmations(Messages.NO)
        val dialog = editEntry(title)

        dialog.doCancelAction()

        assertEquals(emptyList<String>(), confirmations)
        assertTrue(dialog.isDisposed)
    }

    fun testConfirmationCanBeTurnedOffInTheSettings() {
        KmpResourcesSettings.getInstance().state.confirmDiscardChanges = false
        val confirmations = answerConfirmations(Messages.NO)
        val dialog = editEntry(title)
        dialog.defaultValue().text = "Changed"

        dialog.doCancelAction()

        assertEquals(emptyList<String>(), confirmations)
        assertTrue(dialog.isDisposed)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Module chooser

    fun testModulesNoLongerInTheBuildStayInTheChooserAndCanBeRemoved() {
        val gone = ModulePath.parse(":legacy")
        val chooser = ModuleChooserDialog(project, available = listOf(app, lib), selected = listOf(app, gone), resourceName = "title").tracked()
        val list = generateSequence(chooser.preferredFocusedComponent as java.awt.Component) { it.parent }.last()
            .let { UIUtil.findComponentOfType(it as javax.swing.JComponent, CheckBoxList::class.java)!! }

        val items = (0 until list.itemsCount).map { list.getItemAt(it) as ModulePath }
        assertEquals(listOf(app, gone, lib), items)
        assertTrue("still assigned, so checked", list.isItemSelected(items.indexOf(gone)))

        // Space on the selected row toggles its checkbox, like a user unchecking it.
        list.selectedIndex = items.indexOf(gone)
        val space = KeyEvent(list, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, ' ')
        // Only CheckBoxList's own listener: the Swing look-and-feel listener asks the toolkit for the menu shortcut key,
        // which throws HeadlessException on a headless CI runner.
        list.keyListeners.filterNot { it.javaClass.name.startsWith("javax.swing.") }.forEach { it.keyTyped(space) }

        assertEquals(listOf(app), chooser.result)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Locales

    fun testLocalesListShowsTranslationCountsAndMarksLocalesComposeCannotExpress() {
        // `abcde` is a valid BCP 47 language (5–8 letters), but Compose qualifiers accept only 2–3 letters.
        val exotic = LocaleTag.parse("abcde")
        val withExotic = catalog.copy(
            locales = listOf(en, de, exotic),
            entries = (catalog.entries + (save.id to save.copy(values = save.values + (exotic to ResourceValue.Text("x"))))).toSortedMap(),
        )
        val dialog = LocalesDialog(project, withExotic).tracked()

        val lines = (0 until dialog.list.model.size).map { index -> render(dialog.list, index) }

        assertEquals(
            listOf(
                "en  ${message("catalog.locales.default")}  ${message("catalog.locales.count", 2)}",
                "de  ${message("catalog.locales.count", 1)}",
                "abcde  ${message("catalog.locales.count", 1)}  ${message("catalog.locales.compose.unsupported")}",
            ),
            lines,
        )
        assertEquals("1 translation(s)", message("catalog.locales.count", 1))
    }

    private fun <T> render(list: JList<T>, index: Int): String =
        (list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(index), index, false, false) as JLabel).text
}
