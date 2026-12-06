package dev.robdoes.kmpresources.core.infrastructure.resolver

import dev.robdoes.kmpresources.domain.model.AndroidNativeSystem
import dev.robdoes.kmpresources.domain.model.ComposeMultiplatformSystem
import dev.robdoes.kmpresources.domain.model.ResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

internal class AccessorParsingTest {

    private fun parse(text: String) = KmpResourceResolver.parseAccessor(text)

    @Test
    fun composeAccessorsOfAllTypes() {
        assertEquals(KmpResourceResolver.ResolvedResource("title", ResourceType.String, ComposeMultiplatformSystem), parse("Res.string.title"))
        assertEquals(ResourceType.Plural, parse("Res.plurals.minutes")?.type)
        assertEquals(ResourceType.Array, parse("Res.array.presets")?.type)
        assertEquals("qualified Res", "title", parse("demo.app.res.Res.string.title")?.key)
    }

    @Test
    fun androidAccessorsAreRecognisedBySyntaxNotByPath() {
        assertEquals(KmpResourceResolver.ResolvedResource("app_name", ResourceType.String, AndroidNativeSystem), parse("R.string.app_name"))
        assertEquals(AndroidNativeSystem, parse("demo.android.R.plurals.items")?.system)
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
