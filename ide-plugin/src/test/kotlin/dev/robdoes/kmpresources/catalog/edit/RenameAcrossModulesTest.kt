package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.catalog.DiskProjectSupport
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import kotlinx.coroutines.runBlocking

/**
 * Pins the module rules of a rename (docs/ide/editing-and-rename.md):
 *
 * - editing-and-rename.md:66-69 – "every Kotlin reference `Res.<type>.<old>` … that belongs to the entry is updated,
 *   together with imports of the old Compose accessor – also in **other modules that use it**";
 * - editing-and-rename.md:74-77 – "a reference is only renamed if its declaration (the generated accessor or the `R`
 *   field) belongs to one of the entry's modules. Another module's entry with the same name is therefore never touched.
 *   If a reference cannot be resolved, it is renamed only when it is in one of the entry's own modules."
 *
 * The project has three Gradle modules on disk: `:a` and `:b` both define `title` (generated accessors in their
 * `build/generated` directories, different packages), `:c` uses `:a`'s accessor.
 */
internal class RenameAcrossModulesTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private lateinit var disk: DiskProjectSupport
    private var autoSync = true

    override fun setUp() {
        super.setUp()
        disk = DiskProjectSupport(project, module).apply { setUp() }
        // Generation is not part of these promises; without it no Gradle run is started for the fake modules.
        autoSync = KmpResourcesSettings.getInstance().state.autoSyncAfterSave
        KmpResourcesSettings.getInstance().state.autoSyncAfterSave = false
    }

    override fun tearDown() {
        try {
            KmpResourcesSettings.getInstance().state.autoSyncAfterSave = autoSync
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
          ":a/title": { modules: [":a"], values: { en: "Title A" } }
          ":b/title": { modules: [":b"], values: { en: "Title B" } }
        """

    /** A Compose-like generated accessor `<pkg>.Res.string.title` inside the module's build directory. */
    private fun generatedAccessor(module: String, pkg: String) = disk.file(
        "$module/build/generated/compose/resourceGenerator/kotlin/commonMainResourceAccessors/$pkg/Res.kt",
        """
        package $pkg

        object Res { object string }

        val Res.string.title: String get() = "$module"
        """.trimIndent(),
    )

    private fun usage(module: String, name: String, pkg: String) = disk.file(
        "$module/src/commonMain/kotlin/$name.kt",
        """
        package $module.code

        import $pkg.Res
        import $pkg.title

        fun use$name() = Res.string.title
        """.trimIndent(),
    )

    /** No import: `Res` (and therefore `title`) cannot be resolved. */
    private fun unresolved(module: String, name: String) = disk.file(
        "$module/src/commonMain/kotlin/$name.kt",
        "package $module.unresolved\n\nfun use$name() = Res.string.title\n",
    )

    private fun text(file: VirtualFile): String = runBlocking { readAction { FileDocumentManager.getInstance().getDocument(file)!!.text } }

    fun testRenameTouchesOnlyReferencesOfTheEntrysModulesAndTheirUsers() {
        listOf("a", "b", "c").forEach { disk.file("$it/build.gradle.kts", "") }
        generatedAccessor("a", "a.res")
        generatedAccessor("b", "b.res")
        val aUsage = usage("a", "AUsage", "a.res")
        val bUsage = usage("b", "BUsage", "b.res")
        val cUsage = usage("c", "CUsage", "a.res")
        val aUnresolved = unresolved("a", "AUnresolved")
        val bUnresolved = unresolved("b", "BUnresolved")
        val cUnresolved = unresolved("c", "CUnresolved")
        val bBefore = text(bUsage)
        val bUnresolvedBefore = text(bUnresolved)
        val cUnresolvedBefore = text(cUnresolved)

        val state = CatalogTestSupport.useCatalog(project, catalog)
        val old = state.catalog.entries.getValue(":a/title")

        val result = runBlocking { CatalogEditor(project).apply(CatalogEdit.Upsert(old, old.copy(id = ":a/heading", name = "heading"))) }

        assertTrue(result.toString(), result is EditResult.Applied)
        // :a usage (import + reference), :c usage of :a's accessor (import + reference), unresolved reference in :a.
        assertEquals(5, (result as EditResult.Applied).renamedReferences)

        val a = text(aUsage)
        assertTrue(a, a.contains("import a.res.heading") && a.contains("Res.string.heading"))
        val c = text(cUsage)
        assertTrue("other modules that use the entry follow (editing-and-rename.md:67-68): $c", c.contains("import a.res.heading") && c.contains("Res.string.heading"))
        assertTrue("unresolved reference in the entry's own module is renamed", text(aUnresolved).contains("Res.string.heading"))

        assertEquals("another module's entry with the same name is never touched", bBefore, text(bUsage))
        assertEquals("unresolved reference outside the entry's modules is kept", bUnresolvedBefore, text(bUnresolved))
        assertEquals("unresolved reference in a module that is not the entry's is kept", cUnresolvedBefore, text(cUnresolved))
    }
}
