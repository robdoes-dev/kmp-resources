package dev.robdoes.kmpresources

import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.catalog.CatalogLookup
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.ui.CatalogFilter
import dev.robdoes.kmpresources.catalog.ui.CatalogTableModel
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.infrastructure.resolver.KmpResourceResolver
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.domain.model.ResourceType as XmlResourceType

/**
 * Load test of the IDE side with a project the size of a large app: 300 modules, 5,000 catalog entries, 2 locales.
 *
 * Covers what runs while the user works: the catalog table (EDT), the catalog lookup behind folding, hover,
 * Cmd+B and the format inspection (once per reference in the open file), and the XML declaration lookup through
 * the file index. Budgets are about 10× the time on a developer machine, so slow CI runners pass while an
 * accidentally quadratic step fails clearly.
 */
internal class LargeProjectPerformanceTest : BasePlatformTestCase() {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")
    private val modules = (0 until MODULES).map { ModulePath.parse(":feature:f$it:presentation") }

    /** Entry `i` lives in one to three modules; every 7th lacks `de`, every 50th shares its text with the next. */
    private val catalog: Catalog by lazy {
        val entries = (0 until ENTRIES).map { i ->
            val owners = (0..(i % 3)).map { modules[(i + it * 101) % MODULES] }.distinct().sorted()
            val text = if (i % 50 == 1) "Text ${i - 1}" else "Text $i"
            val values = buildMap {
                put(en, ResourceValue.Text(text))
                if (i % 7 != 0) put(de, ResourceValue.Text("$text de"))
            }
            CatalogEntry(id = "key_$i", type = ResourceType.STRING, modules = owners, values = values)
        }
        Catalog(defaultLocale = en, locales = listOf(en, de), entries = entries.associateBy { it.id })
    }

    private fun state() = CatalogState.Loaded(
        catalog, CatalogValidator().validate(catalog), LightVirtualFile("kmp-resources.yml"), emptyList(), CatalogLayout.INLINE,
    )

    private inline fun <T> timed(step: String, budgetMillis: Long, block: () -> T): T {
        val start = System.nanoTime()
        val result = block()
        val millis = (System.nanoTime() - start) / 1_000_000
        println("[perf] $step: $millis ms (budget $budgetMillis ms)")
        assertTrue("$step took $millis ms, budget $budgetMillis ms", millis <= budgetMillis)
        return result
    }

    fun testCatalogTableWithFiveThousandEntries() {
        val state = state()
        val model = CatalogTableModel()
        timed("table: set state", 3_000) { model.setState(state) }
        assertEquals(ENTRIES, model.rowCount)
        timed("table: all filters", 3_000) { CatalogFilter.entries.forEach { model.setFilter(it, "") } }
        model.setFilter(CatalogFilter.DUPLICATES, "")
        assertEquals("every 50th entry shares its text with the one before", ENTRIES / 50 * 2, model.rowCount)
        // Typing into the search field filters on every keystroke.
        val query = "key_4999 save button"
        timed("table: search, ${query.length} keystrokes", 2_000) { (1..query.length).forEach { model.setFilter(CatalogFilter.ALL, query.take(it)) } }
        model.setFilter(CatalogFilter.ALL, "key_4999")
        assertEquals(1, model.rowCount)
    }

    fun testCatalogLookupForEveryReferenceOfAFile() {
        val state = state()
        // A screen with 200 references: folding, the inspection and hover each look up every one of them.
        val found = timed("lookup: 200 references × 10 passes", 100) {
            (0 until 10).sumOf { pass ->
                (0 until 200).count { i ->
                    val key = (i * 23 + pass) % ENTRIES
                    CatalogLookup.find(state, "key_$key", "string", modules[key % MODULES]) != null
                }
            }
        }
        assertEquals(2_000, found)
    }

    fun testXmlDeclarationsOfThreeHundredModules() {
        timed("create $MODULES modules", 120_000) {
            modules.forEach { module ->
                val dir = module.value.removePrefix(":").replace(':', '/')
                ResourceGenerator.plan(catalog, module, ResourcePlatform.COMPOSE).files.forEach { file ->
                    myFixture.addFileToProject("$dir/${file.relativeDir}/strings.xml", file.render(ResourcePlatform.COMPOSE, "kmp-resources.yml"))
                }
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        // First lookup includes indexing the 600 files.
        timed("first XML lookup", 60_000) { KmpResourceResolver.findXmlTags(project, KmpResourceResolver.ResolvedResource("key_1", XmlResourceType.String)) }
        val tags = timed("XML lookup: 500 keys", 5_000) {
            (0 until 500).sumOf { i -> KmpResourceResolver.findXmlTags(project, KmpResourceResolver.ResolvedResource("key_${i * 10 + 1}", XmlResourceType.String)).size }
        }
        // key_i (i % 3 == 1 or 2) lives in 2 or 3 modules, with en and (mostly) de in each.
        assertTrue("found $tags tags", tags > 1_000)
        val key2 = KmpResourceResolver.findXmlTags(project, KmpResourceResolver.ResolvedResource("key_2", XmlResourceType.String))
        assertEquals("3 modules × 2 locales", 6, key2.size)
    }

    private companion object {
        const val MODULES = 300
        const val ENTRIES = 5_000
    }
}
