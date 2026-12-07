package dev.robdoes.kmpresources.gradle

import dev.robdoes.kmpresources.gradle.TestKitProject.Companion.ran
import org.gradle.testkit.runner.BuildResult
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins docs/gradle/tasks.md, "In CI": "`kmpResourcesCheck` and the build can run in one invocation ... In one
 * invocation `kmpResourcesCheck` always runs before `generateKmpResources`, so it sees the files as they were
 * committed ... A plain `./gradlew build` works the other way round: it regenerates the files first, and each
 * module's `checkKmpResources` then checks the regenerated files ... Both orders hold whatever the order of the tasks on
 * the command line, and with the configuration cache and Isolated Projects."
 *
 * `:ui` applies the `base` plugin (`build` = `assemble` + `check`) and has an empty `preBuild` task that `assemble`
 * depends on, so `generateOnBuild` hooks generation into `build` as in an Android module, without downloading AGP.
 * Without an ordering, Gradle runs a task named first on the command line before one named later, so each case names
 * the tasks in the order that would be wrong.
 */
class CheckBeforeGenerationPromisesTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private val generated get() = project.file("ui/src/commonMain/composeResources/values/strings.xml")

    /** Sets up `:ui` with `save = "Save"` and generates its file, as committed. */
    private fun setUp() {
        project.settings(":ui")
        project.write(
            "ui/build.gradle.kts",
            """
            plugins { base }
            val preBuild = tasks.register("preBuild")
            tasks.named("assemble") { dependsOn(preBuild) }
            """,
        )
        File(project.file("ui"), "src/commonMain/composeResources").mkdirs()
        writeCatalog("Save")
        project.build("kmpResourcesSync")
        assertContains(generated.readText(), ">Save<", message = "test setup: generated file exists")
    }

    private fun writeCatalog(save: String) = project.write(
        "kmp-resources.yml",
        """
        schemaVersion: 1
        defaultLocale: en
        locales: [en]
        strings:
          save:
            modules: [":ui"]
            values:
              en: "$save"
        """,
    )

    private fun args(tasks: String) = tasks.split(" ").toTypedArray()

    /** Asserts that every task in [paths] ran, in this order. */
    private fun BuildResult.assertOrder(vararg paths: String) {
        val order = tasks.map { it.path }
        val indices = paths.map { order.indexOf(it) }
        assertTrue(indices.all { it >= 0 } && indices == indices.sorted(), "expected ${paths.toList()} in this order: $order")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "build kmpResourcesCheck",
            "kmpResourcesCheck build",
            ":ui:assemble kmpResourcesCheck",
            "build kmpResourcesCheck --configuration-cache",
            "build kmpResourcesCheck -Dorg.gradle.unsafe.isolated-projects=true",
        ],
    )
    fun `kmpResourcesCheck fails on a stale committed file before the build rewrites it`(tasks: String) {
        setUp()
        writeCatalog("Store")

        // Twice: with the configuration cache, the second run reuses the stored task graph.
        repeat(2) { run ->
            val result = project.buildAndFail(*args(tasks))

            if (run == 1 && " -" in tasks) assertContains(result.output, "Reusing configuration cache")
            assertContains(result.output, "values/strings.xml is out of date; run 'kmpResourcesSync'")
            assertFalse(result.ran(":ui:generateKmpResources"), "generation must not run before the failing check: ${result.tasks.map { it.path }}")
            assertContains(generated.readText(), ">Save<", message = "the committed file is left as it was")
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "build",
            ":ui:checkKmpResources :ui:assemble",
            ":ui:checkKmpResources :ui:assemble --configuration-cache",
            ":ui:checkKmpResources :ui:assemble -Dorg.gradle.unsafe.isolated-projects=true",
        ],
    )
    fun `a plain build regenerates a stale file first and its module check then passes`(tasks: String) {
        setUp()
        writeCatalog("Store")

        val result = project.build(*args(tasks))

        result.assertOrder(":ui:generateKmpResources", ":ui:checkKmpResources")
        assertContains(generated.readText(), ">Store<", message = "the build regenerated the file")
        if (" -" in tasks) {
            writeCatalog("Keep")
            val reused = project.build(*args(tasks))
            assertContains(reused.output, "Reusing configuration cache")
            reused.assertOrder(":ui:generateKmpResources", ":ui:checkKmpResources")
            assertContains(generated.readText(), ">Keep<")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "--configuration-cache", "-Dorg.gradle.unsafe.isolated-projects=true"])
    fun `with an up-to-date file kmpResourcesCheck runs before the generation and the module check after it`(flag: String) {
        setUp()
        val tasks = listOf("build", "kmpResourcesCheck", flag).filter { it.isNotEmpty() }.toTypedArray()

        // Both rules in one task graph: no cycle, and the same order when the configuration cache is reused.
        repeat(2) {
            project.build(*tasks).assertOrder(":kmpResourcesCheck", ":ui:generateKmpResources", ":ui:checkKmpResources")
        }
    }
}
