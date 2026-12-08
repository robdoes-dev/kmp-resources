package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.settings.KmpResourcesProjectSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path

/**
 * docs/ide/overview.md:33-35 – "The catalog is reloaded when a catalog file, `.kmpresourcesignore` or an ignored
 * resource file changes – on disk or in an open editor, including unsaved changes. … unrelated code changes never
 * trigger it." and docs/ide/ignore-files.md:75-76 – "the IDE reloads the catalog view as soon as the file is saved."
 */
internal class CatalogReloadTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private lateinit var disk: DiskProjectSupport

    override fun setUp() {
        super.setUp()
        disk = DiskProjectSupport(project, module).apply { setUp() }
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

    private val yaml = """
        schemaVersion: 1
        defaultLocale: en
        locales: [en]
        strings:
          ":app/first": { modules: [":app"], values: { en: "First" } }
        """

    private fun service() = KmpCatalogService.getInstance(project)

    private fun await(predicate: (CatalogState) -> Boolean): CatalogState = runBlocking {
        withTimeout(15_000) { service().state.first(predicate) }
    }

    fun testUnsavedEditorChangeOfTheCatalogReloads() {
        val state = CatalogTestSupport.useCatalog(project, yaml)
        val document = runInEdtAndGetDocument(state)
        runInEdtAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                document.insertString(document.textLength, "\n  \":app/second\": { modules: [\":app\"], values: { en: \"Second\" } }\n")
            }
        }
        val loaded = await { it is CatalogState.Loaded && ":app/second" in it.catalog.entries } as CatalogState.Loaded
        assertTrue(":app/second" in loaded.catalog.entries)
        assertTrue("the change is not saved", FileDocumentManager.getInstance().isDocumentUnsaved(document))
    }

    private fun runInEdtAndGetDocument(state: CatalogState.Loaded) =
        com.intellij.testFramework.runInEdtAndGet { FileDocumentManager.getInstance().getDocument(state.baseFile)!! }

    fun testSavingKmpResourcesIgnoreReloads() {
        // The ignored file is found through the Gradle module :app, which must exist for the IDE.
        disk.linkGradleModule("app")
        disk.file("app/build.gradle.kts", "")
        disk.file("app/src/commonMain/composeResources/values/timezones.xml", """<resources><string name="tz_vienna">Vienna</string></resources>""")
        val ignoreFile = disk.file(".kmpresourcesignore", "")
        val before = CatalogTestSupport.useCatalog(project, yaml)
        assertTrue("nothing is ignored yet", before.ignored.isEmpty())

        runInEdtAndWait {
            val document = FileDocumentManager.getInstance().getDocument(ignoreFile)!!
            WriteCommandAction.runWriteCommandAction(project) { document.setText("**/timezones.xml\n") }
            FileDocumentManager.getInstance().saveDocument(document)
        }

        val after = await { it is CatalogState.Loaded && it.ignored.isNotEmpty() } as CatalogState.Loaded
        assertEquals(listOf("tz_vienna"), after.ignored.map { it.element.name })
    }

    /** overview.md – "The catalog is reloaded when … an ignored resource file changes – on disk …". */
    fun testChangeOfAnIgnoredResourceFileOnDiskReloads() {
        disk.linkGradleModule("app")
        disk.file("app/build.gradle.kts", "")
        val timezones = disk.file("app/src/commonMain/composeResources/values/timezones.xml", """<resources><string name="tz_vienna">Vienna</string></resources>""")
        disk.file(".kmpresourcesignore", "**/timezones.xml\n")
        CatalogTestSupport.useCatalog(project, yaml)
        await { it is CatalogState.Loaded && it.ignored.isNotEmpty() }

        // Another tool rewrites the ignored file; the VFS sees it on refresh.
        Files.writeString(timezones.toNioPath(), """<resources><string name="tz_vienna">Vienna</string><string name="tz_berlin">Berlin</string></resources>""")
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(timezones.toNioPath())!!.refresh(false, false)

        val after = await { it is CatalogState.Loaded && it.ignored.size == 2 } as CatalogState.Loaded
        assertEquals(setOf("tz_vienna", "tz_berlin"), after.ignored.map { it.element.name }.toSet())
    }

    fun testKotlinChangeDoesNotReload() {
        val state = CatalogTestSupport.useCatalog(project, yaml)
        // Point the setting at another catalog without asking for a reload: only a reload would pick it up.
        val other = Files.createTempDirectory("kmpres-other").resolve("kmp-resources.yml")
        Files.writeString(other, yaml.trimIndent().replace("first", "other"))
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(other)
        KmpResourcesProjectSettings.getInstance(project).state.catalogPath = other.toString()

        val kotlin = disk.file("app/src/commonMain/kotlin/Screen.kt", "fun a() = Res.string.first\n")
        runInEdtAndWait {
            val document = FileDocumentManager.getInstance().getDocument(kotlin)!!
            WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "// edited\n") }
            FileDocumentManager.getInstance().saveDocument(document)
        }
        // Reloading is debounced by a fraction of a second; give it ample time.
        runBlocking { delay(1_500) }
        val current = service().state.value
        assertTrue(
            "a Kotlin change did not reload the catalog: $current",
            current is CatalogState.Loaded && current.baseFile == state.baseFile && ":app/first" in current.catalog.entries,
        )

        // Counter-check: an explicit reload does pick up the other catalog.
        service().requestReload()
        val reloaded = await { it is CatalogState.Loaded && Path.of(it.baseFile.path) == other } as CatalogState.Loaded
        assertTrue(":app/other" in reloaded.catalog.entries)
    }
}
