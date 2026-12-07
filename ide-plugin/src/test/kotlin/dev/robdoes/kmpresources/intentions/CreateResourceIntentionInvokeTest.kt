package dev.robdoes.kmpresources.intentions

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.catalog.DiskProjectSupport
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.catalog.ModalDialogSupport
import dev.robdoes.kmpresources.catalog.edit.CatalogEntryDialog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType

/**
 * Invoking *Create KMP string resource* (docs/ide/code-insight.md, "Create a missing entry"):
 *
 * - "The edit dialog opens prefilled with: the name from the reference, the type from the accessor (`string`,
 *   `plurals` → plural, `array`), the module of the current file."
 * - "Enter the texts and save. The entry is added to the catalog, … and an import for the new accessor is added to
 *   the file if the file already imports from the generated resources package."
 *
 * The modal dialog is answered through [ModalDialogSupport]; module `:app` exists on disk below the project root.
 */
internal class CreateResourceIntentionInvokeTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private lateinit var disk: DiskProjectSupport
    private val app = ModulePath.parse(":app")

    override fun setUp() {
        super.setUp()
        disk = DiskProjectSupport(project, module).apply { setUp() }
        disk.file("app/build.gradle.kts", "")
        ModalDialogSupport.install(testRootDisposable)
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            strings:
              ":app/existing": { modules: [":app"], values: { en: "Existing" } }
            """,
        )
    }

    override fun tearDown() {
        try {
            disk.tearDown()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** Opens [code] in module `:app`, invokes the intention on [caretBefore] and answers the dialog with [text]. */
    private fun createFrom(code: String, caretBefore: String, text: String): CatalogEntry {
        val file = disk.file("app/src/commonMain/kotlin/Screen.kt", code)
        runInEdtAndWait {
            myFixture.configureFromExistingVirtualFile(file)
            myFixture.editor.caretModel.moveToOffset(code.indexOf(caretBefore) + 1)
        }
        var offered: CatalogEntry? = null
        ModalDialogSupport.answer(CatalogEntryDialog::class.java) { dialog ->
            UIUtil.findComponentsOfType(ModalDialogSupport.form(dialog), JBTextArea::class.java).first().text = text
            dialog.performOKAction()
            offered = dialog.result
        }
        runInEdtAndWait {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
            val intention = KmpCreateResourceIntention()
            assertTrue(runReadAction { intention.isAvailable(project, myFixture.editor, element) })
            intention.invoke(project, myFixture.editor, element)
        }
        val entry = awaitValue("the dialog was shown and saved") { offered }
        awaitValue("the entry reached the catalog") {
            (KmpCatalogService.getInstance(project).state.value as? CatalogState.Loaded)?.catalog?.entries?.get(entry.id)
        }
        return entry
    }

    private fun <T : Any> awaitValue(what: String, value: () -> T?): T {
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }
            value()?.let { return it }
            if (System.currentTimeMillis() > deadline) fail("timed out: $what")
            Thread.sleep(50)
        }
    }

    private fun documentText(): String = runInEdtAndGet { myFixture.editor.document.text }

    fun testDialogIsPrefilledWithNameTypeAndModuleAndTheAccessorImportIsAdded() {
        val code = """
            import app.generated.resources.Res

            val d = Res.plurals.days_left
        """.trimIndent()

        val entry = createFrom(code, "days_left", "one: %d day\nother: %d days")

        assertEquals("name from the reference", "days_left", entry.name)
        assertEquals("type from the accessor: plurals → plural", ResourceType.PLURAL, entry.type)
        assertEquals("module of the current file", listOf(app), entry.modules)
        assertEquals("one module → module-qualified id", ":app/days_left", entry.id)
        awaitValue("the accessor import is added") { documentText().takeIf { it.contains("import app.generated.resources.days_left") } }
    }

    fun testStringReferenceGetsTypeStringAndAnImportWhenTheFileImportsAnAccessor() {
        val code = """
            import app.generated.resources.existing

            val t = Res.string.welcome_title
        """.trimIndent()

        val entry = createFrom(code, "welcome_title", "Welcome")

        assertEquals(ResourceType.STRING, entry.type)
        assertEquals("welcome_title", entry.name)
        awaitValue("the accessor import is added") { documentText().takeIf { it.contains("import app.generated.resources.welcome_title") } }
    }

    fun testNoImportIsAddedWithoutAnImportFromTheGeneratedPackage() {
        val code = "val t = Res.array.planets\n"

        val entry = createFrom(code, "planets", "Mercury\nVenus")

        assertEquals(ResourceType.ARRAY, entry.type)
        // Give a wrongly scheduled import write command time to happen before checking that none did.
        repeat(10) { runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }; Thread.sleep(50) }
        assertFalse(documentText(), documentText().contains("import"))
    }

    fun testAndroidRReferenceGetsNoImport() {
        val code = """
            import app.generated.resources.Res

            val t = R.string.legacy_title
        """.trimIndent()

        val entry = createFrom(code, "legacy_title", "Legacy")

        assertEquals("legacy_title", entry.name)
        repeat(10) { runInEdtAndWait { UIUtil.dispatchAllInvocationEvents() }; Thread.sleep(50) }
        assertFalse("R fields need no import: ${documentText()}", documentText().contains("import app.generated.resources.legacy_title"))
    }
}
