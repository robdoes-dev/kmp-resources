package dev.robdoes.kmpresources.core.validate

import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.PluralCategory.FEW
import dev.robdoes.kmpresources.core.model.PluralCategory.MANY
import dev.robdoes.kmpresources.core.model.PluralCategory.ONE
import dev.robdoes.kmpresources.core.model.PluralCategory.OTHER
import dev.robdoes.kmpresources.core.model.PluralCategory.TWO
import dev.robdoes.kmpresources.core.model.PluralCategory.ZERO

/**
 * The CLDR plural categories a language uses for integer quantities (subset of the CLDR cardinal rules).
 * `many` for French, Spanish, Italian, Portuguese and Catalan covers large round numbers (1 000 000).
 *
 * Languages not listed fall back to `one` + `other`, which is what most European languages need. The table is
 * only used for warnings, never to reject a catalog.
 */
internal object PluralRules {

    private val OTHER_ONLY = setOf(OTHER)
    private val ONE_OTHER = setOf(ONE, OTHER)
    private val ONE_MANY_OTHER = setOf(ONE, MANY, OTHER)
    private val ONE_FEW_MANY_OTHER = setOf(ONE, FEW, MANY, OTHER)

    private val BY_LANGUAGE: Map<String, Set<PluralCategory>> = buildMap {
        listOf("ja", "ko", "zh", "th", "vi", "id", "ms", "my", "lo", "km").forEach { put(it, OTHER_ONLY) }
        listOf("fr", "pt", "it", "es", "ca").forEach { put(it, ONE_MANY_OTHER) }
        listOf("ru", "uk", "be", "pl").forEach { put(it, ONE_FEW_MANY_OTHER) }
        // cs/sk/lt use "many" for fractions only; integer quantities need one/few/other.
        listOf("cs", "sk", "lt").forEach { put(it, setOf(ONE, FEW, OTHER)) }
        listOf("hr", "sr", "bs").forEach { put(it, setOf(ONE, FEW, OTHER)) }
        listOf("lv").forEach { put(it, setOf(ZERO, ONE, OTHER)) }
        listOf("ro").forEach { put(it, setOf(ONE, FEW, OTHER)) }
        listOf("sl").forEach { put(it, setOf(ONE, TWO, FEW, OTHER)) }
        listOf("ga").forEach { put(it, setOf(ONE, TWO, FEW, MANY, OTHER)) }
        listOf("ar").forEach { put(it, setOf(ZERO, ONE, TWO, FEW, MANY, OTHER)) }
        listOf("he").forEach { put(it, setOf(ONE, TWO, OTHER)) }
        listOf("cy").forEach { put(it, setOf(ZERO, ONE, TWO, FEW, MANY, OTHER)) }
    }

    /** Categories that should be present for [locale]. */
    fun requiredCategories(locale: LocaleTag): Set<PluralCategory> = BY_LANGUAGE[locale.language] ?: ONE_OTHER
}
