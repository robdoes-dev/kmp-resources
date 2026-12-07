package dev.robdoes.kmpresources.index

import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.model.ResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class AccessorParsingTest {

    private fun parse(text: String) = KmpResourceResolver.parseAccessor(text)

    @Test
    fun composeAccessorsOfAllTypes() {
        assertEquals(KmpResourceResolver.ResolvedResource("title", ResourceType.STRING, ResourcePlatform.COMPOSE), parse("Res.string.title"))
        assertEquals(ResourceType.PLURAL, parse("Res.plurals.minutes")?.type)
        assertEquals(ResourceType.ARRAY, parse("Res.array.presets")?.type)
        assertEquals("qualified Res", "title", parse("demo.app.res.Res.string.title")?.key)
    }

    @Test
    fun androidAccessorsAreRecognisedBySyntaxNotByPath() {
        assertEquals(KmpResourceResolver.ResolvedResource("app_name", ResourceType.STRING, ResourcePlatform.ANDROID), parse("R.string.app_name"))
        assertEquals(ResourcePlatform.ANDROID, parse("demo.android.R.plurals.items")?.system)
    }

    @Test
    fun platformAndUnrelatedExpressionsAreIgnored() {
        assertNull("android.R is the platform's", parse("android.R.string.ok"))
        assertNull(parse("Res.drawable.icon"))
        assertNull(parse("Foo.string.title"))
        assertNull(parse("Res.string"))
        assertNull(parse("R.string.title.length"))
    }
}
