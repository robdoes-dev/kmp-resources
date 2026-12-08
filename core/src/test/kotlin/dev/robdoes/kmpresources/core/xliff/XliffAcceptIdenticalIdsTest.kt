package dev.robdoes.kmpresources.core.xliff

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins [XliffImportOptions.acceptIdenticalIds] and [XliffImportOptions.acceptIdentical] as docs/translation.md
 * ("Which targets are imported") documents them:
 *
 * - "An id in `--accept-identical-ids` is the unit key exactly as the file's `resname` (or `id`) carries it:
 *   `ok_button` for an entry of the root module, `:feature:auth/brand_name` for one of a feature module, `items[one]`
 *   for one plural form. The id of a plural or array entry (`items`) covers all of its forms or items. A bare name does
 *   not match a module-qualified id [...]. Only listed units whose target equals the source are affected; all other
 *   identical targets stay under *target equals source*."
 * - "**unknown ids in `--accept-identical-ids`** – listed ids that match no unit in the file; ignored".
 * - "`--accept-identical` without ids accepts every identical target"; the report says so.
 */
class XliffAcceptIdenticalIdsTest {

    private val en = LocaleTag.parse("en")
    private val de = LocaleTag.parse("de")
    private val app = ModulePath.parse(":app")
    private val auth = ModulePath.parse(":feature:auth")

    private fun entry(id: String, value: ResourceValue, module: ModulePath = app, vararg more: Pair<LocaleTag, ResourceValue>) =
        CatalogEntry(id, value.type, listOf(module), mapOf(en to value) + more, name = id.substringAfter('/'))

    private val catalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de),
        entries = sortedMapOf(
            "ok_button" to entry("ok_button", ResourceValue.Text("OK")),
            "greeting" to entry("greeting", ResourceValue.Text("Hello")),
            ":feature:auth/brand_name" to entry(":feature:auth/brand_name", ResourceValue.Text("Acme"), auth),
            "items" to entry(
                "items",
                ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item", PluralCategory.OTHER to "%d items")),
                app,
                de to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d Element", PluralCategory.OTHER to "%d Elemente")),
            ),
            "days" to entry("days", ResourceValue.StringArray(listOf("Mon", "Tue")), app, de to ResourceValue.StringArray(listOf("Mo", "Di"))),
        ),
    )

    private fun unit(key: String, source: String, target: String) =
        """<trans-unit id="$key" resname="$key"><source>$source</source><target>$target</target></trans-unit>"""

    private val allIdentical = unit("ok_button", "OK", "OK") + unit("greeting", "Hello", "Hello") +
        unit(":feature:auth/brand_name", "Acme", "Acme") + unit("items[one]", "%d item", "%d item") +
        unit("items[other]", "%d items", "%d items") + unit("days[0]", "Mon", "Mon") + unit("days[1]", "Tue", "Tue")

    private fun import(units: String, options: XliffImportOptions): XliffImportResult {
        val xliff = """
            <?xml version="1.0" encoding="UTF-8"?>
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="x" datatype="plaintext" source-language="en" target-language="de"><body>$units</body></file>
            </xliff>
        """.trimIndent()
        return XliffImporter.import(catalog, XliffReader.read(xliff), options)
    }

    @Test
    fun `only the listed ids are accepted, the other identical targets stay held back`() {
        val result = import(allIdentical, XliffImportOptions(acceptIdenticalIds = setOf("ok_button", ":feature:auth/brand_name")))

        assertEquals(listOf("ok_button", ":feature:auth/brand_name"), result.report.acceptedIdentical)
        assertEquals(listOf("ok_button", ":feature:auth/brand_name"), result.report.added)
        assertEquals(listOf("greeting", "items[one]", "items[other]", "days[0]", "days[1]"), result.report.identicalToSource)
        assertEquals(ResourceValue.Text("OK"), result.catalog.entries.getValue("ok_button").values[de])
        assertEquals(null, result.catalog.entries.getValue("greeting").values[de])
        assertFalse(result.report.acceptedAllIdentical)
        assertEquals(emptyList(), result.report.unknownAcceptIds)
    }

    @Test
    fun `an entry id covers all forms and items, a unit key only its own unit`() {
        val result = import(allIdentical, XliffImportOptions(acceptIdenticalIds = setOf("items", "days[0]")))

        assertEquals(listOf("items[one]", "items[other]", "days[0]"), result.report.acceptedIdentical)
        assertEquals(listOf("ok_button", "greeting", ":feature:auth/brand_name", "days[1]"), result.report.identicalToSource)
        assertEquals(
            ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item", PluralCategory.OTHER to "%d items")),
            result.catalog.entries.getValue("items").values[de],
        )
        assertEquals(ResourceValue.StringArray(listOf("Mon", "Di")), result.catalog.entries.getValue("days").values[de])
    }

    @Test
    fun `a bare name does not match a module-qualified id and unknown ids are reported`() {
        val result = import(allIdentical, XliffImportOptions(acceptIdenticalIds = setOf("brand_name", "ok_buton", "ok_button", "item")))

        assertEquals(listOf("ok_button"), result.report.acceptedIdentical)
        assertTrue(":feature:auth/brand_name" in result.report.identicalToSource, result.report.toString())
        assertEquals(listOf("brand_name", "ok_buton", "item"), result.report.unknownAcceptIds)
    }

    @Test
    fun `a listed id whose target differs from its source is applied as usual and is not unknown`() {
        val result = import(unit("greeting", "Hello", "Hallo"), XliffImportOptions(acceptIdenticalIds = setOf("greeting")))

        assertEquals(listOf("greeting"), result.report.added)
        assertEquals(emptyList(), result.report.acceptedIdentical)
        assertEquals(emptyList(), result.report.unknownAcceptIds)
    }

    @Test
    fun `accept-identical without ids accepts every identical target and says so`() {
        val result = import(allIdentical, XliffImportOptions(acceptIdentical = true))

        assertTrue(result.report.acceptedAllIdentical)
        assertEquals(
            listOf("ok_button", "greeting", ":feature:auth/brand_name", "items[one]", "items[other]", "days[0]", "days[1]"),
            result.report.acceptedIdentical,
        )
        assertEquals(emptyList(), result.report.identicalToSource)
    }
}
