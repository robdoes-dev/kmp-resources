package dev.robdoes.kmpresources.settings

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import java.nio.file.Path

/** Defaults and the catalog path rule documented in docs/ide/settings.md. */
internal class SettingsDefaultsTest : BasePlatformTestCase() {

    /**
     * settings.md:29-41 – Editing: "Regenerate affected modules after saving | on", "Ask before discarding unsaved
     * changes in edit dialogs | on", "Mark name clashes and duplicate values in the table | on"; Code: "Show all
     * translations in the quick documentation | on", "Fold … references … | off", "Preview locale | empty".
     */
    fun testPersonalSettingsHaveTheDocumentedDefaults() {
        val defaults = KmpResourcesSettings.Options()
        assertTrue("Regenerate affected modules after saving", defaults.autoSyncAfterSave)
        assertEquals("Update Res accessors after edits | Batched", KmpResourcesSettings.AccessorUpdateMode.BATCHED, defaults.accessorUpdateMode)
        defaults.accessorUpdateMode = KmpResourcesSettings.AccessorUpdateMode.OFF
        assertEquals("stored by name", "OFF", defaults.accessorUpdates)
        defaults.accessorUpdates = "UNKNOWN"
        assertEquals("an unknown stored value falls back to Batched", KmpResourcesSettings.AccessorUpdateMode.BATCHED, defaults.accessorUpdateMode)
        assertTrue("Ask before discarding unsaved changes in edit dialogs", defaults.confirmDiscardChanges)
        assertTrue("Mark name clashes and duplicate values in the table", defaults.showClashAndDuplicateMarkers)
        assertTrue("Show all translations in the quick documentation", defaults.showTranslationsOnHover)
        assertFalse("Fold Res.string.* / R.string.* references", defaults.foldResourceReferences)
        assertTrue("Preview locale is empty", defaults.previewLocale.isNullOrEmpty())
    }

    /**
     * settings.md:11 – "Catalog file | Path of the catalog relative to the project root. Empty = `kmp-resources.yml`."
     */
    fun testCatalogPathIsRelativeToTheProjectRootAndEmptyMeansDefault() {
        assertTrue("no path configured by default", KmpResourcesProjectSettings.Options().catalogPath.isNullOrEmpty())

        val settings = KmpResourcesProjectSettings.getInstance(project).state
        val previous = settings.catalogPath
        val root = Path.of(project.basePath!!)
        val service = KmpCatalogService.getInstance(project)
        try {
            settings.catalogPath = null
            assertEquals(root.resolve("kmp-resources.yml").normalize(), service.catalogPath())
            settings.catalogPath = ""
            assertEquals("empty = kmp-resources.yml", root.resolve("kmp-resources.yml").normalize(), service.catalogPath())
            settings.catalogPath = "config/strings.yml"
            assertEquals("relative to the project root", root.resolve("config/strings.yml").normalize(), service.catalogPath())
        } finally {
            settings.catalogPath = previous
        }
    }
}
