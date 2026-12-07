package dev.robdoes.kmpresources.core.yaml

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Pins docs/catalog/layout.md, "Inline and split", rules for locale files: "files for every non-default locale are
 * written even when they are still empty, so there is a place to add translations" – also when the catalog has
 * entries, but none of them is translated into that locale yet.
 */
class CatalogLayoutFilesTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val fr = LocaleTag.parse("fr")
    private val app = listOf(ModulePath.parse(":app"))

    // layout.md:43-44 "files for every non-default locale are written even when they are still empty".
    @Test
    fun `a locale without any value still gets its own file with an empty strings mapping`() {
        val catalog = Catalog(
            en,
            listOf(en, de, fr),
            sortedMapOf(
                "save" to CatalogEntry("save", ResourceType.STRING, app, mapOf(en to ResourceValue.Text("Save"), de to ResourceValue.Text("Speichern"))),
                "cancel" to CatalogEntry("cancel", ResourceType.STRING, app, mapOf(en to ResourceValue.Text("Cancel"))),
            ),
        )

        val files = CatalogWriter().write(catalog, CatalogLayout.SPLIT)

        assertEquals(setOf("kmp-resources.yml", "kmp-resources.de.yml", "kmp-resources.fr.yml"), files.keys)
        val french = files.getValue("kmp-resources.fr.yml")
        assertEquals("strings: {}\n", french.lines().filterNot { it.startsWith("#") }.joinToString("\n"), french)

        // The empty file is a valid locale file: the catalog reads back unchanged.
        val parsed = CatalogParser().parse(
            CatalogSource("kmp-resources.yml", files.getValue("kmp-resources.yml")),
            files.filterKeys { it != "kmp-resources.yml" }.map { (name, text) -> CatalogSource(name, text) },
        )
        assertEquals(catalog, assertIs<CatalogParseResult.Success>(parsed, parsed.problems.joinToString("\n")).catalog)
    }
}
