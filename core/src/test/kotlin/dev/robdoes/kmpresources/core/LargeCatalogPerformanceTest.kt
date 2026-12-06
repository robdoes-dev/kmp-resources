package dev.robdoes.kmpresources.core

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.importer.ImportSource
import dev.robdoes.kmpresources.core.importer.XmlImporter
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogProblem.Severity
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Load test of the core pipeline with a catalog the size of a large app: 300 modules, 5,000 entries, 3 locales.
 *
 * Each step must stay within a time budget. The budgets are about 10× the time on a developer machine, so slow CI
 * runners pass, while an accidentally quadratic step (300 × 5,000 × 5,000 operations) still fails clearly.
 */
class LargeCatalogPerformanceTest {

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de-DE")
    private val fr = LocaleTag.parse("fr-FR")
    private val modules = (0 until MODULES).map { ModulePath.parse(":feature:f$it:presentation") }

    /** Entry `i` lives in one to three modules; every 10th is a plural, every 20th an array, every 7th lacks `fr`. */
    private val catalog: Catalog by lazy {
        val entries = (0 until ENTRIES).map { i ->
            val owners = (0..(i % 3)).map { modules[(i + it * 101) % MODULES] }.distinct().sorted()
            val type = when {
                i % 20 == 0 -> ResourceType.ARRAY
                i % 10 == 0 -> ResourceType.PLURAL
                else -> ResourceType.STRING
            }
            val locales = if (i % 7 == 0) listOf(en, de) else listOf(en, de, fr)
            CatalogEntry(
                id = "key_$i",
                type = type,
                modules = owners,
                values = locales.associateWith { value(type, i, it) },
                context = if (i % 5 == 0) "Context of entry $i" else null,
            )
        }
        Catalog(defaultLocale = en, locales = listOf(en, de, fr), entries = entries.associateBy { it.id })
    }

    private fun value(type: ResourceType, i: Int, locale: LocaleTag): ResourceValue = when (type) {
        ResourceType.STRING -> ResourceValue.Text("Text $i in ${locale.value} with %1\$s")
        ResourceType.PLURAL -> ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d item $i", PluralCategory.OTHER to "%d items $i ${locale.value}"))
        ResourceType.ARRAY -> ResourceValue.StringArray(listOf("A $i ${locale.value}", "B $i", "C $i"))
    }

    private inline fun <T> timed(step: String, budgetMillis: Long, block: () -> T): T {
        val start = System.nanoTime()
        val result = block()
        val millis = (System.nanoTime() - start) / 1_000_000
        println("[perf] $step: $millis ms (budget $budgetMillis ms)")
        assertTrue(millis <= budgetMillis, "$step took $millis ms, budget $budgetMillis ms")
        return result
    }

    @Test
    fun `write, parse, validate and generate a catalog of 300 modules and 5000 entries`() {
        val files = timed("write YAML", 5_000) { CatalogWriter().write(catalog) }
        println("[perf] catalog: ${files.size} files, ${files.values.sumOf { it.length } / 1024} KiB")
        val sources = files.map { (name, text) -> CatalogSource(name, text) }
        val base = sources.single { it.fileName == "kmp-resources.yml" }

        val parsed = timed("parse YAML", 10_000) { CatalogParser().parse(base, sources - base) }
        assertIs<CatalogParseResult.Success>(parsed, "unexpected problems: ${parsed.problems.take(5)}")
        val changed = catalog.entries.values.firstOrNull { it != parsed.catalog.entries[it.id] }
        assertEquals(null, changed?.let { it to parsed.catalog.entries[it.id] }, "the parsed catalog differs from the written one")

        val problems = timed("validate", 10_000) { CatalogValidator().validate(parsed.catalog) }
        assertTrue(problems.none { it.severity == Severity.ERROR }, problems.filter { it.severity == Severity.ERROR }.take(5).toString())

        val plans = timed("plan all modules", 10_000) {
            modules.map { ResourceGenerator.plan(parsed.catalog, it, ResourcePlatform.COMPOSE) }
        }
        val rendered = timed("render all files", 10_000) {
            plans.flatMap { plan -> plan.files.map { it.render(ResourcePlatform.COMPOSE, "kmp-resources.yml") } }
        }
        assertEquals(MODULES * 3, rendered.size, "values, values-de-rDE and values-fr-rFR per module")
    }

    @Test
    fun `importing the generated files of 300 modules reproduces the catalog`() {
        val sources = modules.flatMap { module ->
            ResourceGenerator.plan(catalog, module, ResourcePlatform.COMPOSE).files.map { file ->
                ImportSource(
                    module = module,
                    platform = ResourcePlatform.COMPOSE,
                    sourceSet = "commonMain",
                    folder = file.relativeDir.substringAfterLast('/'),
                    fileName = "strings.xml",
                    text = file.render(ResourcePlatform.COMPOSE, "kmp-resources.yml"),
                )
            }
        }
        val result = timed("import ${sources.size} files", 20_000) { XmlImporter.import(sources, en) }
        assertTrue(result.report.isSafeToApply, result.report.blocking.take(5).joinToString("\n"))
        assertEquals(ENTRIES, result.catalog.entries.size)
    }

    private companion object {
        const val MODULES = 300
        const val ENTRIES = 5_000
    }
}
