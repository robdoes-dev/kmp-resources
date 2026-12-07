package dev.robdoes.kmpresources.gradle

import dev.robdoes.kmpresources.gradle.TestKitProject.Companion.ran
import org.gradle.testkit.runner.BuildResult
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the task wiring of docs/gradle/tasks.md:
 *
 * - "Automatic generation": "With `generateOnBuild = true`, `generateKmpResources` runs before every task whose name
 *   starts with `prepareComposeResourcesTaskFor` or `convertXmlValueResourcesFor`, and before `preBuild`."
 *   `generateOnBuild = false` turns this off (tasks.md:21).
 * - "Module tasks": "`syncKmpResources` | `generateKmpResources` plus the Compose accessor generation
 *   (`generateResourceAccessorsFor*`, `generateComposeResClass`) if the module has those tasks."
 *
 * The Compose and Android tasks are empty tasks registered under the real names, so no plugin is downloaded.
 */
class GenerateOnBuildHookTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private val generated get() = project.file("ui/src/commonMain/composeResources/values/strings.xml")

    private fun setUp(settingsExtra: String = "") {
        project.settings(":ui", extra = settingsExtra)
        project.write(
            "ui/build.gradle.kts",
            """
            listOf(
                "prepareComposeResourcesTaskForCommonMain",
                "convertXmlValueResourcesForCommonMain",
                "preBuild",
                "generateComposeResClass",
                "generateResourceAccessorsForCommonMain",
            ).forEach { tasks.register(it) }
            """,
        )
        File(project.file("ui"), "src/commonMain/composeResources").mkdirs()
        project.write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            strings:
              save:
                modules: [":ui"]
                values:
                  en: "Save"
            """,
        )
    }

    /** Asserts that `:ui:generateKmpResources` ran before [task]. */
    private fun BuildResult.assertGeneratedBefore(task: String) {
        val order = tasks.map { it.path }
        val generate = order.indexOf(":ui:generateKmpResources")
        assertTrue(generate >= 0 && generate < order.indexOf(task), "generateKmpResources must run before $task: $order")
    }

    @ParameterizedTest
    @ValueSource(strings = ["prepareComposeResourcesTaskForCommonMain", "convertXmlValueResourcesForCommonMain", "preBuild"])
    fun `generateOnBuild generates before the resource task`(hook: String) {
        setUp()

        val result = project.build(":ui:$hook")

        result.assertGeneratedBefore(":ui:$hook")
        assertTrue(generated.isFile, "the catalog was generated:\n${result.output}")
    }

    @Test
    fun `generateOnBuild false does not hook generation into the resource tasks`() {
        setUp(settingsExtra = "kmpResources { generateOnBuild = false }")

        val result = project.build(
            ":ui:prepareComposeResourcesTaskForCommonMain",
            ":ui:convertXmlValueResourcesForCommonMain",
            ":ui:preBuild",
        )

        assertFalse(result.ran(":ui:generateKmpResources"), result.output)
        assertFalse(generated.exists(), "nothing is generated")
    }

    @Test
    fun `sync runs generation and the Compose accessor generation`() {
        setUp()

        // The docs promise both tasks, not an order between them, so only that they ran is checked.
        listOf(":ui:syncKmpResources", "kmpResourcesSync").forEach { sync ->
            val result = project.build(sync)
            listOf(":ui:generateKmpResources", ":ui:generateComposeResClass", ":ui:generateResourceAccessorsForCommonMain").forEach {
                assertTrue(result.ran(it), "$sync runs $it: ${result.tasks.map { t -> t.path }}")
            }
        }
        assertContains(generated.readText(), ">Save<")
    }
}
