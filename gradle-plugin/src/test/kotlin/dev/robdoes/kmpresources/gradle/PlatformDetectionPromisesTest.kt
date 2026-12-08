package dev.robdoes.kmpresources.gradle

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the platform detection promised by docs/gradle/generation.md, "Where files go":
 *
 * - "Compose Multiplatform | plugin `org.jetbrains.compose` | `src/<sourceSet>/composeResources/values…/`"
 * - "Android | `com.android.application`, `com.android.library`, `com.android.dynamic-feature`,
 *   `com.android.kotlin.multiplatform.library` | `src/<sourceSet>/res/values…/`"
 * - "If both are applied, Compose wins".
 *
 * and the Compose version rule of docs/catalog/format.md, Locales: "If the version cannot be determined (for example
 * when the module does not apply `org.jetbrains.compose` itself), a current Compose (1.12+) is assumed."
 *
 * The modules have no resource directories on disk (except where the test says so), so only the plugin id can decide.
 * The plugins are empty stand-ins from [TestKitProject.fakePlugins].
 */
class PlatformDetectionPromisesTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private fun catalog(modules: List<String>, locales: String = "[en]", values: String = "en: \"Save\"") = project.write(
        "kmp-resources.yml",
        """
        schemaVersion: 1
        defaultLocale: en
        locales: $locales
        strings:
          save:
            modules: [${modules.joinToString { "\"$it\"" }}]
            values:
              ${values.lines().joinToString("\n              ")}
        """,
    )

    @Test
    fun `each documented plugin id selects its resource directory and Compose wins over Android`() {
        // module -> plugins it applies -> expected values directory (relative to the module)
        val modules = listOf(
            Triple(":app", listOf("com.android.application"), "src/main/res/values"),
            Triple(":lib", listOf("com.android.library"), "src/main/res/values"),
            Triple(":feature", listOf("com.android.dynamic-feature"), "src/main/res/values"),
            // generation.md:38-39 "Android resources ... go to androidMain (always with com.android.kotlin.multiplatform.library ...)"
            Triple(":kmplib", listOf("com.android.kotlin.multiplatform.library"), "src/androidMain/res/values"),
            Triple(":ui", listOf("org.jetbrains.compose"), "src/commonMain/composeResources/values"),
            Triple(":both", listOf("com.android.library", "org.jetbrains.compose"), "src/commonMain/composeResources/values"),
            Triple(":bothReversed", listOf("org.jetbrains.compose", "com.android.application"), "src/commonMain/composeResources/values"),
        )
        project.fakePlugins()
        project.settings(*modules.map { it.first }.toTypedArray(), withFakePlugins = true)
        modules.forEach { (path, plugins, _) ->
            project.write("${path.removePrefix(":")}/build.gradle.kts", "plugins { ${plugins.joinToString("; ") { "id(\"$it\")" }} }")
        }
        catalog(modules.map { it.first })

        val sync = project.build("kmpResourcesSync")

        assertAll(
            modules.map { (path, plugins, dir) ->
                {
                    val moduleDir = project.file(path.removePrefix(":"))
                    val expected = File(moduleDir, "$dir/strings.xml")
                    assertTrue(expected.isFile, "$path with $plugins must get $dir/strings.xml:\n${sync.output}")
                    val all = moduleDir.walkTopDown().filter { it.isFile && it.name == "strings.xml" }.toList()
                    assertTrue(all == listOf(expected), "$path with $plugins must get exactly one generated file, got $all")
                }
            },
        )
        assertFalse(sync.output.contains("uses neither"), sync.output)
    }

    @Test
    fun `a Compose module whose version is unknown gets the BCP 47 folder like Compose 1_12`() {
        // composeResources on disk, no org.jetbrains.compose applied: the version cannot be determined.
        project.settings(":plain")
        project.write("plain/build.gradle.kts", "")
        File(project.file("plain"), "src/commonMain/composeResources").mkdirs()
        catalog(listOf(":plain"), locales = "[en, zh-Hant]", values = "en: \"Save\"\nzh-Hant: \"儲存\"")

        val sync = project.build("kmpResourcesSync")

        val zhHant = project.file("plain/src/commonMain/composeResources/values-b+zh+Hant/strings.xml")
        assertTrue(zhHant.isFile, "an unknown Compose version is treated as 1.12+:\n${sync.output}")
        assertContains(zhHant.readText(), "儲存")
        assertFalse(sync.output.contains("needs the folder"), sync.output)

        val check = project.build(":plain:checkKmpResources", "kmpResourcesCheck")
        assertFalse(check.output.contains("needs the folder"), check.output)
        assertFalse(check.output.contains("has not been generated yet"), check.output)
    }
}
