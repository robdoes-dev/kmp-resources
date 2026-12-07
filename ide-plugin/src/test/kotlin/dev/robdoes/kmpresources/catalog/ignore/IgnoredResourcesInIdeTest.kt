package dev.robdoes.kmpresources.catalog.ignore

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.Disposer
import com.intellij.psi.xml.XmlTag
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.UIUtil
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.catalog.DiskProjectSupport
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.catalog.ui.CatalogPanel
import dev.robdoes.kmpresources.catalog.ui.CatalogTableModel
import dev.robdoes.kmpresources.catalog.ui.RowStatus
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.documentation.CatalogDocumentationTarget
import dev.robdoes.kmpresources.documentation.KmpDocumentationTargetProvider
import dev.robdoes.kmpresources.navigation.KmpGotoDeclarationHandler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path

/**
 * Resources from files excluded by `.kmpresourcesignore` in the IDE (docs/ignore-files.md:33-35, docs/ide/code-insight.md:20-21,
 * 35-36, docs/ide/catalog-table.md:51, 69-71). The project has a Gradle module `:app` on disk with an ignored
 * `timezones.xml`.
 */
internal class IgnoredResourcesInIdeTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private lateinit var disk: DiskProjectSupport
    private lateinit var state: CatalogState.Loaded

    override fun setUp() {
        super.setUp()
        disk = DiskProjectSupport(project, module).apply { setUp() }
        disk.linkGradleModule("app")
        disk.file("app/build.gradle.kts", "")
        disk.file("app/src/commonMain/composeResources/values/timezones.xml", """<resources><string name="tz_vienna">Vienna</string></resources>""")
        disk.file(".kmpresourcesignore", "**/timezones.xml\n")
        CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            strings:
              ":app/title": { modules: [":app"], values: { en: "Title" } }
            """,
        )
        state = runBlocking {
            withTimeout(15_000) {
                KmpCatalogService.getInstance(project).state.first { it is CatalogState.Loaded && it.ignored.isNotEmpty() } as CatalogState.Loaded
            }
        }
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

    private fun openInApp(code: String, caretBefore: String) {
        val file = disk.file("app/src/commonMain/kotlin/Screen.kt", code)
        runInEdtAndWait {
            myFixture.configureFromExistingVirtualFile(file)
            myFixture.editor.caretModel.moveToOffset(code.indexOf(caretBefore) + 1)
        }
    }

    /** ignore-files.md:34-35 – "<kbd>Cmd</kbd>+<kbd>B</kbd> and quick documentation on such resources go to the XML definition." */
    fun testGoToDeclarationOfAnIgnoredResourceOpensTheXml() {
        openInApp("val t = Res.string.tz_vienna", "tz_vienna")
        val target = runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)
            KmpGotoDeclarationHandler().getGotoDeclarationTargets(element, myFixture.caretOffset, myFixture.editor)?.firstOrNull()
        }
        assertTrue("target: $target", target is XmlTag)
        runReadAction {
            assertEquals("tz_vienna", (target as XmlTag).getAttributeValue("name"))
            assertEquals("timezones.xml", target.containingFile.name)
        }
    }

    fun testQuickDocumentationOfAnIgnoredResourceShowsTheXml() {
        openInApp("val t = Res.string.tz_vienna", "tz_vienna")
        val target = runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
            KmpDocumentationTargetProvider().documentationTarget(element, element)
        }
        assertNotNull(target)
        assertFalse("not documented from the catalog", target is CatalogDocumentationTarget)
        val html = runReadAction { target!!.computeDocumentation() }.toString()
        assertTrue(html, html.contains("Vienna"))
    }

    // ---------------------------------------------------------------------------------------------------------
    // Catalog table

    private fun panel(): Pair<CatalogPanel, JBTable> {
        val disposable = Disposer.newDisposable().also { Disposer.register(testRootDisposable, it) }
        val panel = runInEdtAndGet { CatalogPanel(project, disposable) }
        val table = runInEdtAndGet { UIUtil.findComponentOfType(panel, JBTable::class.java)!! }
        val deadline = System.currentTimeMillis() + 15_000
        while (runInEdtAndGet { UIUtil.dispatchAllInvocationEvents(); table.rowCount } < 2) {
            if (System.currentTimeMillis() > deadline) fail("the table never showed the catalog")
            Thread.sleep(50)
        }
        return panel to table
    }

    private fun JBTable.select(predicate: (dev.robdoes.kmpresources.catalog.ui.CatalogRow) -> Boolean) {
        val model = model as CatalogTableModel
        val index = (0 until model.rowCount).first { predicate(model.rowAt(it)) }
        val view = convertRowIndexToView(index)
        setRowSelectionInterval(view, view)
    }

    private fun CatalogPanel.action(text: String): AnAction =
        UIUtil.findComponentsOfType(this, ActionToolbarImpl::class.java).flatMap { it.actionGroup.let { g -> (g as com.intellij.openapi.actionSystem.DefaultActionGroup).getChildActionsOrStubs().toList() } }
            .first { it.templatePresentation.text == text }

    private fun enabled(action: AnAction): Boolean {
        val event = TestActionEvent.createTestEvent(action)
        action.update(event)
        return event.presentation.isEnabled
    }

    /** catalog-table.md:51 – "lock | Read-only row from an ignored file." */
    fun testIgnoredRowIsShownWithTheLockStatus() {
        val model = runInEdtAndGet { CatalogTableModel().apply { setState(state) } }
        val row = runInEdtAndGet { (0 until model.rowCount).map { model.rowAt(it) }.single { it.entry.name == "tz_vienna" } }
        assertEquals(RowStatus.IGNORED, row.status)
    }

    /** catalog-table.md:71 – "Ignored rows cannot be edited or deleted." */
    fun testIgnoredRowsCannotBeEditedOrDeleted() {
        val (panel, table) = panel()
        val catalogBefore = Files.readString(Path.of(state.baseFile.path))
        runInEdtAndWait {
            table.select { it.entry.name == "title" }
            assertTrue("counter-check: a catalog row can be edited", enabled(panel.action(message("catalog.action.edit"))))
            assertTrue("counter-check: a catalog row can be deleted", enabled(panel.action(message("catalog.action.delete"))))

            table.select { it.ignored != null }
            assertFalse("Edit is disabled for an ignored row", enabled(panel.action(message("catalog.action.edit"))))
            assertFalse("Delete is disabled for an ignored row", enabled(panel.action(message("catalog.action.delete"))))

            // The Delete key does nothing for an ignored row (no confirmation, no change).
            table.actionMap.get("kmpDelete").actionPerformed(java.awt.event.ActionEvent(table, java.awt.event.ActionEvent.ACTION_PERFORMED, "kmpDelete"))
            UIUtil.dispatchAllInvocationEvents()
        }
        assertEquals(catalogBefore, Files.readString(Path.of(state.baseFile.path)))
    }
}
