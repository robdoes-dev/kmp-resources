package dev.robdoes.kmpresources.catalog.importer

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class SettingsPluginScriptTest {

    private val kts = "id(\"dev.rob-does.kmp-resources\") version \"2.0.0\""

    @Test
    fun `a commented out plugin does not count as applied`() {
        assertTrue(SettingsPluginScript.isApplied("plugins {\n    $kts\n}\n"))
        assertFalse(SettingsPluginScript.isApplied("plugins {\n    // $kts\n}\n"))
        assertFalse(SettingsPluginScript.isApplied("rootProject.name = \"app\"\n"))
    }

    @Test
    fun `the plugin goes into the root plugins block with its indentation`() {
        val script = """
            pluginManagement {
                plugins {
                    id("other") version "1"
                }
            }
            plugins {
              id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
            }
            rootProject.name = "app"
        """.trimIndent() + "\n"
        val result = SettingsPluginScript.withPlugin(script, kotlinDsl = true, version = "2.0.0")
        assertEquals(
            script.replace("plugins {\n  id(\"org", "plugins {\n  $kts\n  id(\"org"),
            result,
        )
        assertTrue(SettingsPluginScript.isApplied(result))
    }

    @Test
    fun `without a plugins block a new one follows pluginManagement`() {
        val script = "pluginManagement {\n    repositories { gradlePluginPortal() }\n}\n\nrootProject.name = \"app\"\n"
        val result = SettingsPluginScript.withPlugin(script, kotlinDsl = true, version = "2.0.0")
        assertEquals(
            "pluginManagement {\n    repositories { gradlePluginPortal() }\n}\n\nplugins {\n    $kts\n}\n\nrootProject.name = \"app\"\n",
            result,
        )
    }

    @Test
    fun `without any header block the plugins block goes to the top`() {
        val result = SettingsPluginScript.withPlugin("rootProject.name = \"app\"\n", kotlinDsl = true, version = "2.0.0")
        assertEquals("plugins {\n    $kts\n}\n\nrootProject.name = \"app\"\n", result)
    }

    @Test
    fun `groovy scripts get the groovy syntax`() {
        val result = SettingsPluginScript.withPlugin("plugins {\n}\n", kotlinDsl = false, version = "2.0.0")
        assertEquals("plugins {\n    id 'dev.rob-does.kmp-resources' version '2.0.0'\n}\n", result)
    }
}
