package dev.robdoes.kmpresources.core.xml

import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Promises of the [SemanticHash] KDoc that decide whether a generated file counts as modified by hand: the hash is
 * order-independent, and a prefix without a declaration resolves to the empty URI. Also the `hasMarkup` flag of
 * plurals and arrays, which makes the import block instead of silently dropping markup.
 * Found by mutation testing (`./gradlew :core:pitest`).
 */
class SemanticHashOrderTest {

    private val text = XmlResourceElement(ResourceType.STRING, "same_name", ResourceValue.Text("x"))
    private val plural = XmlResourceElement(
        ResourceType.PLURAL,
        "same_name",
        ResourceValue.Plural(mapOf(PluralCategory.ONE to "one", PluralCategory.OTHER to "other")),
    )

    @Test
    fun `elements of different types with the same name hash the same in any order`() {
        assertEquals(SemanticHash.of(listOf(text, plural)), SemanticHash.of(listOf(plural, text)))
    }

    @Test
    fun `plural forms hash the same in any order`() {
        val reversed = plural.copy(value = ResourceValue.Plural(linkedMapOf(PluralCategory.OTHER to "other", PluralCategory.ONE to "one")))

        assertEquals(SemanticHash.of(listOf(plural)), SemanticHash.of(listOf(reversed)))
    }

    @Test
    fun `rendered plural items follow the CLDR order, whatever the order of the forms`() {
        val reversed = plural.copy(value = ResourceValue.Plural(linkedMapOf(PluralCategory.OTHER to "other", PluralCategory.ONE to "one")))

        val xml = ResourceXml.render(listOf(reversed), ResourcePlatform.ANDROID, "kmp-resources.yml")

        assertTrue(xml.indexOf("quantity=\"one\"") < xml.indexOf("quantity=\"other\""), xml)
    }

    @Test
    fun `an undeclared prefix hashes like a prefix bound to the empty URI`() {
        val element = text.copy(attributes = mapOf("foo:bar" to "1"))

        assertEquals(SemanticHash.of(listOf(element)), SemanticHash.of(listOf(element), mapOf("foo" to "")))
    }

    @Test
    fun `markup in any item of a plural or an array is detected`() {
        fun read(element: String) = ResourceXml.read("<resources>$element</resources>", ResourcePlatform.ANDROID).elements.single()

        assertTrue(read("""<plurals name="p"><item quantity="one"><b>1</b></item><item quantity="other">n</item></plurals>""").hasMarkup)
        assertTrue(read("""<plurals name="p"><item quantity="one">1</item><item quantity="other"><b>n</b></item></plurals>""").hasMarkup)
        assertFalse(read("""<plurals name="p"><item quantity="one">1</item><item quantity="other">n</item></plurals>""").hasMarkup)
        assertTrue(read("""<string-array name="a"><item><i>x</i></item><item>y</item></string-array>""").hasMarkup)
        assertTrue(read("""<string-array name="a"><item>x</item><item><i>y</i></item></string-array>""").hasMarkup)
        assertFalse(read("""<string-array name="a"><item>x</item><item>y</item></string-array>""").hasMarkup)
    }
}
