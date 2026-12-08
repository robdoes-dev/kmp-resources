package dev.robdoes.kmpresources.intentions

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.catalog.DiskProjectSupport
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Create-resource intention in a project with Gradle modules on disk (docs/ide/code-insight.md:40-53):
 *
 * - code-insight.md:52-53 – "The intention is offered when the project has a valid catalog and no entry of that name
 *   exists in the current module. It is not offered for names defined in ignored files."
 *
 * Invoking the intention (prefilled dialog, entry added, import added) is covered by [CreateResourceIntentionInvokeTest].
 */
internal class CreateResourceIntentionModulesTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private lateinit var disk: DiskProjectSupport

    override fun setUp() {
        super.setUp()
        disk = DiskProjectSupport(project, module).apply { setUp() }
        disk.file("app/build.gradle.kts", "")
        disk.file("lib/build.gradle.kts", "")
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

    private val catalog = """
        schemaVersion: 1
        defaultLocale: en
        locales: [en]
        strings:
          ":app/own_title": { modules: [":app"], values: { en: "Own" } }
          ":lib/lib_title": { modules: [":lib"], values: { en: "Library" } }
        """

    /** Opens [code] as a Kotlin file of module `:app` with the caret before [caretBefore]. */
    private fun openInApp(code: String, caretBefore: String, path: String = "app/src/commonMain/kotlin/Screen.kt") {
        val file = disk.file(path, code)
        runInEdtAndWait {
            myFixture.configureFromExistingVirtualFile(file)
            myFixture.editor.caretModel.moveToOffset(code.indexOf(caretBefore) + 1)
        }
    }

    private fun available(): Boolean = runReadAction {
        val element = myFixture.file.findElementAt(myFixture.caretOffset)!!
        KmpCreateResourceIntention().isAvailable(project, myFixture.editor, element)
    }

    fun testOfferedWhenTheEntryExistsOnlyInAnotherModule() {
        CatalogTestSupport.useCatalog(project, catalog)
        openInApp("val t = Res.string.lib_title", "lib_title")
        assertTrue("an entry of :lib does not help :app's code", available())
    }

    fun testNotOfferedWhenTheEntryExistsInTheCurrentModule() {
        CatalogTestSupport.useCatalog(project, catalog)
        openInApp("val t = Res.string.own_title", "own_title")
        assertFalse(available())
    }

    fun testNotOfferedForANameDefinedOnlyInAnIgnoredFile() {
        disk.linkGradleModule("app")
        disk.file("app/src/commonMain/composeResources/values/timezones.xml", """<resources><string name="tz_vienna">Vienna</string></resources>""")
        disk.file(".kmpresourcesignore", "**/timezones.xml\n")
        val state = CatalogTestSupport.useCatalog(project, catalog)
        val loaded = if (state.ignored.isNotEmpty()) state else awaitLoaded { it.ignored.isNotEmpty() }
        assertEquals("precondition: the file is ignored", listOf("tz_vienna"), loaded.ignored.map { it.element.name })

        openInApp("val t = Res.string.tz_vienna\nval u = Res.string.not_defined", "tz_vienna")
        assertFalse("tz_vienna is defined in an ignored file", available())
        runInEdtAndWait { myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("not_defined") + 1) }
        assertTrue("counter-check: an unknown name in the same file is offered", available())
    }

    private fun awaitLoaded(predicate: (CatalogState.Loaded) -> Boolean): CatalogState.Loaded = runBlocking {
        withTimeout(15_000) {
            KmpCatalogService.getInstance(project).state.first { it is CatalogState.Loaded && predicate(it) } as CatalogState.Loaded
        }
    }
}
