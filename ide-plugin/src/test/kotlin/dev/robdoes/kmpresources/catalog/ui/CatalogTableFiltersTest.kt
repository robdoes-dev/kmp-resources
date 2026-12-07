package dev.robdoes.kmpresources.catalog.ui

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.catalog.CatalogUsageFinder
import kotlinx.coroutines.runBlocking

/**
 * Search, filters, unused keys and status icons of the catalog table (docs/ide/catalog-table.md), checked on a
 * catalog that is loaded and validated like in the IDE.
 */
internal class CatalogTableFiltersTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    /**
     * - `:auth/save` / `:task/save`: same name, different texts → name clash; `:task/save` also has an error
     *   (format arguments differ from the default text).
     * - `:auth/cancel` / `:task/cancel`: name clash; `:auth/cancel` also misses its German translation (warning).
     * - `:app/ok` misses German (warning) and has the same default text as `:app/okay` (merge candidate).
     * - `:app/title` and `title` (in `:app` too) produce the same resource in one module; so do `:app/menu.label` and
     *   `:app/menu_label` (names that only differ by `.` vs `_`, docs/catalog/validation.md:32).
     * - `:lib/shared` / `:app2/shared`: same name with the same texts in two modules – not a clash.
     * - `:app/clean`: no finding at all.
     */
    private val catalog = """
        schemaVersion: 1
        defaultLocale: en
        locales: [en, de]
        strings:
          ":auth/save": { modules: [":auth"], values: { en: "Save", de: "Speichern" } }
          ":task/save": { modules: [":task"], values: { en: "Save", de: "Sichern %1${'$'}d" } }
          ":auth/cancel": { modules: [":auth"], values: { en: "Cancel" } }
          ":task/cancel": { modules: [":task"], values: { en: "Cancel", de: "Abbrechen" } }
          ":app/ok": { modules: [":app"], values: { en: "OK" } }
          ":app/okay": { modules: [":app"], values: { en: "OK", de: "OK" } }
          ":app/title": { modules: [":app"], values: { en: "Title", de: "Titel" } }
          title: { modules: [":app"], values: { en: "Heading", de: "Überschrift" } }
          ":app/menu.label": { modules: [":app"], values: { en: "Menu", de: "Menü" } }
          ":app/menu_label": { modules: [":app"], values: { en: "Menu label", de: "Menübeschriftung" } }
          ":lib/shared": { modules: [":lib"], values: { en: "Shared", de: "Geteilt" } }
          ":app2/shared": { modules: [":app2"], values: { en: "Shared", de: "Geteilt" } }
          ":app/clean": { modules: [":app"], values: { en: "Clean", de: "Sauber" } }
        """

    private fun model(): CatalogTableModel {
        val state = CatalogTestSupport.useCatalog(project, catalog)
        return runInEdtAndGet { CatalogTableModel().apply { setState(state) } }
    }

    private fun CatalogTableModel.ids(filter: CatalogFilter, search: String = ""): List<String> = runInEdtAndGet {
        setFilter(filter, search)
        (0 until rowCount).map { rowAt(it).entry.id }
    }

    private fun CatalogTableModel.status(id: String): RowStatus = runInEdtAndGet {
        setFilter(CatalogFilter.ALL, "")
        rowAt(indexOf(id)).status
    }

    /** catalog-table.md:28 – "With problems | Entries with at least one error or warning." */
    fun testWithProblemsShowsEntriesWithAnErrorOrWarning() {
        val ids = model().ids(CatalogFilter.PROBLEMS)
        assertTrue("error", ":task/save" in ids)
        assertTrue("warning (missing translation)", ":app/ok" in ids)
        assertTrue("warning (name clash)", ":auth/save" in ids)
        assertFalse("no finding", ":app/clean" in ids)
    }

    /**
     * catalog-table.md:29 – "Name clashes | Entries whose name exists with different texts in other modules, and
     * entries that collide within one module. Grouped by name."
     */
    fun testNameClashesShowsClashesAndInModuleCollisionsGroupedByName() {
        val model = model()
        val ids = model.ids(CatalogFilter.CLASHES)
        assertTrue(ids.toString(), ids.containsAll(listOf(":auth/save", ":task/save", ":auth/cancel", ":task/cancel")))
        assertTrue("collision within one module: $ids", ids.containsAll(listOf(":app/title", "title")))
        assertTrue("collision of . and _ within one module: $ids", ids.containsAll(listOf(":app/menu.label", ":app/menu_label")))
        assertFalse("same name with the same texts is no clash: $ids", ":lib/shared" in ids || ":app2/shared" in ids)
        assertFalse(":app/clean" in ids)

        runInEdtAndWait {
            fun group(id: String) = model.groupOf(model.indexOf(id))
            assertEquals("variants of one name form one group", group(":auth/save"), group(":task/save"))
            assertEquals(group(":auth/cancel"), group(":task/cancel"))
            assertEquals(group(":app/title"), group("title"))
            assertFalse("different names are different groups", group(":auth/save") == group(":auth/cancel"))
            // Members of a group are next to each other.
            assertEquals(1, kotlin.math.abs(model.indexOf(":auth/save") - model.indexOf(":task/save")))
        }
    }

    /** catalog-table.md:31 – "Missing translations | Entries that are not translated into at least one locale." */
    fun testMissingTranslationsShowsUntranslatedEntriesOnly() {
        val ids = model().ids(CatalogFilter.MISSING_TRANSLATIONS)
        assertEquals(setOf(":auth/cancel", ":app/ok"), ids.toSet())
    }

    /** catalog-table.md:23 – "The search field matches keys, texts and modules." */
    fun testSearchMatchesKeysTextsAndModules() {
        val model = model()
        assertEquals("by text (translation)", listOf(":auth/save"), model.ids(CatalogFilter.ALL, "Speichern"))
        assertEquals("by text (default)", setOf(":auth/cancel", ":task/cancel"), model.ids(CatalogFilter.ALL, "Cancel").toSet())
        assertEquals("by module", setOf(":task/save", ":task/cancel"), model.ids(CatalogFilter.ALL, ":task").toSet())
        assertEquals("by key", listOf(":app/okay"), model.ids(CatalogFilter.ALL, "okay"))
        assertEquals("search and filter combine", listOf(":task/cancel"), model.ids(CatalogFilter.CLASHES, "Abbrechen"))
    }

    /**
     * catalog-table.md:32 – "Unused keys | Entries whose resource is not referenced as `Res.<type>.<name>` (or
     * `R.<type>.<name>`) anywhere in the project's Kotlin code." and catalog-table.md:40 – "The usage check is by
     * resource name: a name used in one module counts for all entries with that name."
     */
    fun testUnusedKeysCountComposeAndAndroidReferences() {
        runInEdtAndWait {
            myFixture.addFileToProject("app/src/main/kotlin/Android.kt", "fun a(c: Context) = c.getString(R.string.okay)")
            myFixture.addFileToProject("auth/src/commonMain/kotlin/Auth.kt", "fun s() = stringResource(Res.string.save)")
        }
        val state = CatalogTestSupport.useCatalog(project, catalog)
        val unused = runBlocking { CatalogUsageFinder.unusedEntryIds(project, state.catalog) }

        assertFalse("R.string.okay counts as a usage", ":app/okay" in unused)
        assertFalse("Res.string.save in :auth counts for :auth/save", ":auth/save" in unused)
        assertFalse("… and for every other entry named save", ":task/save" in unused)
        assertTrue(":app/clean" in unused)
        assertTrue(":app/ok" in unused)

        val model = runInEdtAndGet { CatalogTableModel().apply { setState(state); setUnused(unused) } }
        val ids = model.ids(CatalogFilter.UNUSED)
        assertTrue(":app/clean" in ids)
        assertFalse(":app/okay" in ids)
    }

    /**
     * catalog-table.md:11 – the status column shows "the most important finding of the row"; catalog-table.md:45-51
     * list them in order: red circle (error), red triangle (name clash), yellow triangle (warning), blue *i* (same
     * text under a different name), lock (ignored, covered in IgnoredRowsTest).
     */
    fun testStatusIconShowsTheMostImportantFinding() {
        val model = model()
        assertEquals("error beats name clash", RowStatus.ERROR, model.status(":task/save"))
        assertEquals("name clash alone", RowStatus.CLASH, model.status(":auth/save"))
        assertEquals("name clash beats warning", RowStatus.CLASH, model.status(":auth/cancel"))
        assertEquals("warning beats duplicate value", RowStatus.WARNING, model.status(":app/ok"))
        assertEquals("duplicate value alone", RowStatus.DUPLICATE, model.status(":app/okay"))
        assertEquals(RowStatus.OK, model.status(":app/clean"))
    }
}
