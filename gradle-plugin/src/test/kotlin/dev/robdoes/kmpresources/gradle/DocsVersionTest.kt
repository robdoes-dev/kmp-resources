package dev.robdoes.kmpresources.gradle

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The settings snippets in README.md and docs/getting-started.md, and the demo project, apply the plugin in
 * `pluginVersion` from gradle.properties: the version the release workflow publishes to the Gradle Plugin Portal from
 * this branch. A release PR updates all of them together with `pluginVersion`; this test fails if one is forgotten.
 */
internal class DocsVersionTest {

    /** The repository root: the closest parent directory whose gradle.properties sets `pluginVersion`. */
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "gradle.properties").let { f -> f.isFile && f.readText().contains("pluginVersion=") } }

    private val pluginVersion: String = File(root, "gradle.properties").readLines()
        .first { it.startsWith("pluginVersion=") }.substringAfter('=').trim()

    /** Matches `id("dev.rob-does.kmp-resources") version "x"` and captures `x`. */
    private val pluginRequest = Regex("""id\("dev\.rob-does\.kmp-resources"\)\s+version\s+"([^"]*)"""")

    @Test
    fun `README, getting started and the demo apply the plugin in pluginVersion`() {
        for (path in listOf("README.md", "docs/getting-started.md", "samples/demo/settings.gradle.kts")) {
            val versions = pluginRequest.findAll(File(root, path).readText()).map { it.groupValues[1] }.toList()
            assertTrue(versions.isNotEmpty(), "$path does not apply dev.rob-does.kmp-resources with a version")
            assertEquals(
                List(versions.size) { pluginVersion },
                versions,
                "$path must use pluginVersion $pluginVersion from gradle.properties; a release PR updates it together with pluginVersion",
            )
        }
    }
}
