package dev.robdoes.kmpresources.core.xml

import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The semantic hash is what the import verification and the "modified by hand" check compare. Two files that
 * build differently must not hash the same.
 *
 * - F4: `<string name="x">%s von %s</string>` fails in AAPT2; the same element with `formatted="false"` compiles.
 *   So the two files are not equivalent and their semantic hashes must differ.
 * - D1 (docs/gradle/import.md): the import is only safe to apply when regenerating reproduces every original
 *   file; that check uses this hash, so a hash blind to `formatted` lets the attribute be lost silently.
 */
class SemanticHashAttributeTest {

    private fun file(element: String) = """<resources>$element</resources>"""

    // F4 + D1
    @Test
    fun `files that differ only in formatted false have different semantic hashes`() {
        val with = ResourceXml.read(file("""<string name="page_of" formatted="false">%s von %s</string>"""), ResourcePlatform.ANDROID)
        val without = ResourceXml.read(file("""<string name="page_of">%s von %s</string>"""), ResourcePlatform.ANDROID)
        assertNotEquals(
            with.semanticHash,
            without.semanticHash,
            "F4: formatted=\"false\" changes whether AAPT2 accepts the file, so the hash must see it",
        )
    }

    // F4 + D1, from the side of generation: someone adds formatted="false" to a generated file by hand. The file
    // now builds differently, so it must count as modified; otherwise the next generation silently overwrites it.
    @Test
    fun `adding formatted false to a generated file counts as a modification`() {
        val elements = listOf(XmlResourceElement(ResourceType.STRING, "page_of", ResourceValue.Text("%s von %s")))
        val generated = ResourceXml.render(elements, ResourcePlatform.ANDROID, "kmp-resources.yml")
        val edited = generated.replace("""<string name="page_of">""", """<string name="page_of" formatted="false">""")
        assertTrue(edited != generated, "precondition: the rendered element looks like <string name=\"page_of\">")
        assertTrue(
            ResourceXml.read(edited, ResourcePlatform.ANDROID).isModifiedSinceGeneration,
            "F4: the hand-added formatted=\"false\" is a semantic change",
        )
    }

    // Counter-check: the hash does notice a change of the value itself, so the test above fails for the attribute
    // and not because the hash never changes.
    @Test
    fun `files that differ in the value have different semantic hashes`() {
        val a = ResourceXml.read(file("""<string name="page_of">%s von %s</string>"""), ResourcePlatform.ANDROID)
        val b = ResourceXml.read(file("""<string name="page_of">%s of %s</string>"""), ResourcePlatform.ANDROID)
        assertNotEquals(a.semanticHash, b.semanticHash)
    }
}
