package dev.robdoes.kmpresources.catalog

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import org.junit.Assert.assertEquals
import org.junit.Test

internal class ExternalCatalogChangesTest {

    private val en = LocaleTag.parse("en-US")
    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")

    private fun entry(id: String, modules: List<ModulePath>, text: String) =
        CatalogEntry(id, ResourceType.STRING, modules, mapOf(en to ResourceValue.Text(text)))

    private fun catalog(vararg entries: CatalogEntry) = Catalog(en, listOf(en), entries.associateBy { it.id }.toSortedMap())

    @Test
    fun renamedKeysAreDetectedAndModulesCollected() {
        val before = catalog(entry(":app/old_name", listOf(app), "Hello"), entry(":lib/x", listOf(lib), "X"))
        val after = catalog(entry(":app/new_name", listOf(app), "Hello"), entry(":lib/x", listOf(lib), "Y"))

        val diff = ExternalCatalogChanges.diff(before, after)

        assertEquals(3, diff.changedEntries) // removed + added + changed
        assertEquals(listOf(app, lib), diff.modules)
        assertEquals(listOf("old_name" to "new_name"), diff.renames.map { (old, new) -> old.name to new })
    }

    @Test
    fun anIdChangeThatKeepsTheNameIsNoCodeRename() {
        val before = catalog(entry(":app/save", listOf(app), "Save"))
        val after = catalog(entry("save", listOf(app), "Save"))
        assertEquals(emptyList<Any>(), ExternalCatalogChanges.diff(before, after).renames)
    }
}
