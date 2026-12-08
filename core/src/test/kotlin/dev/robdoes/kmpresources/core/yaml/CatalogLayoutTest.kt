package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.CatalogSettings
import dev.robdoes.kmpresources.core.model.LayoutMode
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.model.SplitThreshold
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Layout decision of [CatalogLayout.resolve]: `layout: auto` never switches an existing catalog, only a new catalog
 * picks its layout from the split threshold.
 */
class CatalogLayoutTest {

    private val en = LocaleTag.parse("en")
    private val app = ModulePath.parse(":app")

    /** A catalog with [entries] entries and [locales] locales (the first one is the default). */
    private fun catalog(entries: Int, locales: Int, layout: LayoutMode = LayoutMode.AUTO, threshold: SplitThreshold = SplitThreshold()): Catalog {
        val tags = listOf(en) + listOf("de", "fr", "it", "es", "pl", "nl").take(locales - 1).map { LocaleTag.parse(it) }
        val all = (1..entries).map { i ->
            CatalogEntry("key_$i", ResourceType.STRING, listOf(app), tags.associateWith { ResourceValue.Text("t$i") })
        }
        return Catalog(en, tags, all.associateBy { it.id }.toSortedMap(), settings = CatalogSettings(layout = layout, splitThreshold = threshold))
    }

    @Test
    fun `existing inline catalog above the threshold stays inline with auto`() {
        val big = catalog(entries = 3, locales = 2, threshold = SplitThreshold(maxEntries = 2))
        assertEquals(CatalogLayout.INLINE, CatalogLayout.resolve(big, existing = CatalogLayout.INLINE))
        assertEquals(setOf("kmp-resources.yml"), CatalogWriter().write(big, CatalogLayout.resolve(big, CatalogLayout.INLINE)).keys)
    }

    @Test
    fun `existing split catalog within the threshold stays split with auto`() {
        val small = catalog(entries = 1, locales = 2)
        assertEquals(CatalogLayout.SPLIT, CatalogLayout.resolve(small, existing = CatalogLayout.SPLIT))
        assertEquals(
            setOf("kmp-resources.yml", "kmp-resources.de.yml"),
            CatalogWriter().write(small, CatalogLayout.resolve(small, CatalogLayout.SPLIT)).keys,
        )
    }

    @Test
    fun `new catalog picks its layout from the threshold`() {
        val small = catalog(entries = 1, locales = 2)
        val manyLocales = catalog(entries = 1, locales = 5)
        assertEquals(CatalogLayout.INLINE, CatalogLayout.initial(small))
        assertEquals(CatalogLayout.SPLIT, CatalogLayout.initial(manyLocales))
        assertEquals(CatalogLayout.SPLIT, CatalogLayout.resolve(manyLocales, existing = null))
        // The single-argument writer is meant for new catalogs and uses the same decision.
        assertEquals(5, CatalogWriter().write(manyLocales).size)
        assertEquals(1, CatalogWriter().write(small).size)
    }

    @Test
    fun `explicit layouts win over the stored layout and the threshold`() {
        val big = catalog(entries = 3, locales = 5, layout = LayoutMode.INLINE)
        val small = catalog(entries = 1, locales = 1, layout = LayoutMode.SPLIT)
        listOf(null, CatalogLayout.INLINE, CatalogLayout.SPLIT).forEach { existing ->
            assertEquals(CatalogLayout.INLINE, CatalogLayout.resolve(big, existing))
            assertEquals(CatalogLayout.SPLIT, CatalogLayout.resolve(small, existing))
        }
    }

    @Test
    fun `threshold allows at most maxEntries entries`() {
        val threshold = SplitThreshold(maxEntries = 3, maxLocales = 4)
        assertEquals(CatalogLayout.INLINE, CatalogLayout.initial(catalog(entries = 3, locales = 2, threshold = threshold)))
        assertEquals(CatalogLayout.SPLIT, CatalogLayout.initial(catalog(entries = 4, locales = 2, threshold = threshold)))
    }

    @Test
    fun `threshold allows at most maxLocales locales including the default`() {
        // Defaults: 4 locales still fit one file, the fifth exceeds the threshold.
        assertEquals(CatalogLayout.INLINE, CatalogLayout.initial(catalog(entries = 1, locales = 4)))
        assertEquals(CatalogLayout.SPLIT, CatalogLayout.initial(catalog(entries = 1, locales = 5)))
    }
}
