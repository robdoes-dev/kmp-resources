package dev.robdoes.kmpresources.catalog.importer

import org.junit.Test
import kotlin.test.assertEquals

internal class CatalogImportVersionTest {

    @Test
    fun `the plugin version is the pluginVersion of the build`() {
        assertEquals(expected(), CatalogImport.pluginVersion())
    }

    /** pluginVersion from gradle.properties of the repository root. */
    private fun expected(): String = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .map { java.io.File(it, "gradle.properties") }
        .first { it.isFile && it.readText().contains("pluginVersion=") }
        .readLines().first { it.startsWith("pluginVersion=") }.substringAfter('=')
}
