package dev.robdoes.kmpresources.gradle

import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `settings.composeResourcesOutput: build` with the real Kotlin Multiplatform and Compose Multiplatform Gradle plugins
 * and the real Compose resources runtime (docs/gradle/generation.md, "Generating into the build directory").
 *
 * The module's JVM test reads the strings through `Res.string.*` and `getString`, so what is checked is what an app
 * shows, not only which files exist. The plugins and libraries are downloaded from Maven Central and the Gradle Plugin
 * Portal on the first run, so this test has its own task: `./gradlew :gradle-plugin:composeTest`.
 */
@Tag("compose")
class ComposeBuildOutputRealComposeTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private fun catalog(save: String, output: String?) = project.write(
        "kmp-resources.yml",
        """
        schemaVersion: 1
        defaultLocale: en
        locales: [en, de]
        ${if (output != null) "settings:\n          composeResourcesOutput: $output" else ""}
        strings:
          save:
            modules: [":ui"]
            values:
              en: "$save"
              de: "Speichern"
        """,
    )

    private fun runtimeTest(expectedEnglish: String, expectedNote: String = "kept") = project.write(
        "ui/src/jvmTest/kotlin/sample/ui/StringsTest.kt",
        """
        package sample.ui

        import kotlinx.coroutines.runBlocking
        import org.jetbrains.compose.resources.ExperimentalResourceApi
        import org.jetbrains.compose.resources.getString
        import org.jetbrains.compose.resources.getSystemResourceEnvironment
        import sample.ui.res.Res
        import sample.ui.res.save
        import java.util.Locale
        import kotlin.test.Test
        import kotlin.test.assertEquals

        class StringsTest {
            private fun text(tag: String): String {
                Locale.setDefault(Locale.forLanguageTag(tag))
                return runBlocking { getString(getSystemResourceEnvironment(), Res.string.save) }
            }

            @Test
            fun english() = assertEquals("$expectedEnglish", text("en"))

            @Test
            fun german() = assertEquals("Speichern", text("de"))

            @OptIn(ExperimentalResourceApi::class)
            @Test
            fun otherResourcesOfTheSourceTreeAreStillThere() =
                assertEquals("$expectedNote", runBlocking { Res.readBytes("files/note.txt") }.decodeToString().trim())
        }
        """,
    )

    private fun setUp() {
        project.write(
            "settings.gradle.kts",
            """
            pluginManagement { repositories { mavenCentral(); google(); gradlePluginPortal() } }
            dependencyResolutionManagement { repositories { mavenCentral(); google() } }
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":ui")
            // The generated XML must reach Compose through the task dependency, not through the build hook.
            kmpResources { generateOnBuild = false }
            """,
        )
        project.write(
            "build.gradle.kts",
            """
            plugins {
                kotlin("multiplatform") version "$KOTLIN" apply false
                kotlin("plugin.compose") version "$KOTLIN" apply false
                id("org.jetbrains.compose") version "$COMPOSE" apply false
            }
            """,
        )
        project.write(
            "ui/build.gradle.kts",
            """
            plugins {
                kotlin("multiplatform")
                kotlin("plugin.compose")
                id("org.jetbrains.compose")
            }
            kotlin {
                jvm()
                sourceSets {
                    commonMain.dependencies {
                        implementation("org.jetbrains.compose.runtime:runtime:$COMPOSE")
                        implementation("org.jetbrains.compose.components:components-resources:$COMPOSE")
                    }
                    jvmTest.dependencies { implementation(kotlin("test")) }
                }
            }
            compose.resources {
                packageOfResClass = "sample.ui.res"
            }
            """,
        )
        // The Kotlin plugin's statistics service fails to load from the configuration cache when the plugin under test
        // comes from TestKit's injected classpath; it plays no part in what is tested.
        project.write("gradle.properties", "org.gradle.jvmargs=-Xmx2g\nkotlin.daemon.jvmargs=-Xmx1g\nkotlin.internal.collectFUSMetrics=false")
        // A resource that is not a string: Compose must still find it when it reads the build directory.
        project.write("ui/src/commonMain/composeResources/files/note.txt", "kept")
    }

    private val sourceStrings get() = project.file("ui/src/commonMain/composeResources/values/strings.xml")
    private val buildStrings get() = project.file("ui/build/generated/kmpResources/commonMain/composeResources/values/strings.xml")
    private val buildGerman get() = project.file("ui/build/generated/kmpResources/commonMain/composeResources/values-de/strings.xml")

    // generation.md: "the XML of Compose modules is generated into build/generated/kmpResources/<sourceSet>/composeResources
    // and not into src/"; "Compose's resource tasks depend on generateKmpResources, also with generateOnBuild = false";
    // "the other resources of src/<sourceSet>/composeResources are copied next to it"; "editing texts keeps the
    // configuration cache"; tasks.md: Isolated Projects.
    @Test
    fun `strings come from the build directory and reach the real Compose runtime`() {
        setUp()
        catalog("Save", "build")
        runtimeTest("Save")

        val first = project.build(":ui:jvmTest", "--configuration-cache")

        assertEquals(TaskOutcome.SUCCESS, first.task(":ui:generateKmpResources")?.outcome, first.output)
        assertFalse(sourceStrings.exists(), "no generated XML in src/")
        assertContains(buildStrings.readText(), ">Save<")
        assertContains(buildGerman.readText(), ">Speichern<")
        assertTrue(project.file("ui/build/generated/kmpResources/commonMain/composeResources/files/note.txt").isFile)

        // A changed text: the new value reaches the runtime and the configuration cache is reused.
        catalog("Store", "build")
        runtimeTest("Store")
        val second = project.build(":ui:jvmTest", "--configuration-cache")
        assertContains(second.output, "Reusing configuration cache")
        assertContains(buildStrings.readText(), ">Store<")

        // generation.md, "What changes when Compose reads the build directory": a resource edited in src/ reaches
        // Res with the next build, because the copy is refreshed before Compose's tasks run. Same length as "kept", so
        // only the modification time tells the copy apart.
        project.write("ui/src/commonMain/composeResources/files/note.txt", "knot")
        runtimeTest("Store", expectedNote = "knot")
        val edited = project.build(":ui:jvmTest", "--configuration-cache")
        assertContains(edited.output, "Reusing configuration cache")
        assertEquals("knot", project.file("ui/build/generated/kmpResources/commonMain/composeResources/files/note.txt").readText().trim())

        // The check does not expect generated files in src/.
        project.build("kmpResourcesCheck", ":ui:checkKmpResources", "--configuration-cache")

        // tasks.md: "compatible with the configuration cache and Isolated Projects".
        catalog("Keep", "build")
        runtimeTest("Keep", expectedNote = "knot")
        project.build(":ui:jvmTest", "-Dorg.gradle.unsafe.isolated-projects=true")
        assertContains(buildStrings.readText(), ">Keep<")
    }

    // generation.md: "When you switch an existing module to build, the next generation deletes the generated files in
    // src/ (after a backup)"; tasks.md: "kmpResourcesCheck fails while a generated file is still in src/".
    @Test
    fun `switching to build removes the generated files from src`() {
        setUp()
        catalog("Save", null)
        runtimeTest("Save")
        project.build(":ui:generateKmpResources", "--configuration-cache")
        assertContains(sourceStrings.readText(), ">Save<")

        catalog("Save", "build")
        val check = project.buildAndFail("kmpResourcesCheck", "--configuration-cache")
        assertContains(check.output, "is a generated file in src/, but settings.composeResourcesOutput is 'build'")

        project.build(":ui:jvmTest", "--configuration-cache")
        assertFalse(sourceStrings.exists(), "the generated file in src/ is deleted")
        assertTrue(project.file("ui/build/kmpResources/backup").walkTopDown().any { it.name == "strings.xml" }, "with a backup")
        assertContains(buildStrings.readText(), ">Save<")
        project.build("kmpResourcesCheck", "--configuration-cache")
    }

    private companion object {
        // The versions of the compatibility project (tools/compat/project/gradle/libs.versions.toml).
        const val KOTLIN = "2.4.21"
        const val COMPOSE = "1.13.0"
    }
}
