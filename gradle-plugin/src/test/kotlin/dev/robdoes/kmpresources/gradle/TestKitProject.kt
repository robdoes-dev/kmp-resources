package dev.robdoes.kmpresources.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File

/**
 * A Gradle TestKit build in [root], with the same conventions as the other functional tests of this module: files are
 * written with `trimIndent()`, every run adds `--stacktrace` and forwards its output.
 *
 * [fakePlugins] provides stand-ins for the Android Gradle Plugin and Compose Multiplatform as an included build, so
 * platform detection by plugin id can be tested without downloading either plugin (same pattern as
 * [KmpResourcesComposeVersionTest] and [KmpResourcesFailureBehaviourTest]).
 */
internal class TestKitProject(val root: File) {

    fun file(path: String): File = File(root, path)

    fun write(path: String, content: String): File = file(path).apply { parentFile.mkdirs(); writeText(content.trimIndent() + "\n") }

    /** A runner for [args]; [dir] is the directory Gradle is started in (a sub directory of [root] is allowed). */
    fun runner(vararg args: String, dir: File = root): GradleRunner = GradleRunner.create()
        .withProjectDir(dir)
        .withPluginClasspath()
        .withArguments(args.toList() + "--stacktrace")
        .forwardOutput()

    fun build(vararg args: String, dir: File = root): BuildResult = runner(*args, dir = dir).build()

    fun buildAndFail(vararg args: String, dir: File = root): BuildResult = runner(*args, dir = dir).buildAndFail()

    /**
     * Writes `settings.gradle.kts` applying the plugin and including [modules]; with [withFakePlugins] the included
     * build of [fakePlugins] is added to `pluginManagement`.
     */
    fun settings(vararg modules: String, withFakePlugins: Boolean = false, extra: String = "") {
        val pluginManagement = if (withFakePlugins) "pluginManagement { includeBuild(\"fake-plugins\") }" else ""
        val includes = if (modules.isEmpty()) "" else modules.joinToString(prefix = "include(", postfix = ")") { "\"$it\"" }
        write(
            "settings.gradle.kts",
            """
            |$pluginManagement
            |plugins { id("dev.rob-does.kmp-resources") }
            |rootProject.name = "sample"
            |$includes
            |$extra
            """.trimMargin(),
        )
    }

    /**
     * Writes the included build `fake-plugins` with empty plugins under every Android plugin id KMP Resources
     * detects and under `org.jetbrains.compose`. The Compose stand-in carries
     * `org.jetbrains.compose.ComposeBuildConfig.composeGradlePluginVersion` = [composeVersion], the field the real
     * plugin jar has.
     */
    fun fakePlugins(composeVersion: String = "1.12.0") {
        write("fake-plugins/settings.gradle.kts", """rootProject.name = "fake-plugins"""")
        val android = ANDROID_PLUGIN_IDS.mapIndexed { index, id ->
            """
                    register("android$index") {
                        id = "$id"
                        implementationClass = "fake.FakePlugin$index"
                    }
            """
        }.joinToString("\n")
        write(
            "fake-plugins/build.gradle.kts",
            """
            plugins { `java-gradle-plugin` }
            gradlePlugin {
                plugins {
                    $android
                    register("compose") {
                        id = "org.jetbrains.compose"
                        implementationClass = "org.jetbrains.compose.ComposePlugin"
                    }
                }
            }
            """,
        )
        // One class per id: Gradle's withPlugin(id) matches by implementation class, so a shared class would make
        // every one of these ids count as applied.
        ANDROID_PLUGIN_IDS.indices.forEach { index ->
            write(
                "fake-plugins/src/main/java/fake/FakePlugin$index.java",
                """
                package fake;

                import org.gradle.api.Plugin;
                import org.gradle.api.Project;

                /** Stand-in for an Android Gradle Plugin: only its id matters. */
                public class FakePlugin$index implements Plugin<Project> {
                    @Override
                    public void apply(Project project) {
                    }
                }
                """,
            )
        }
        write(
            "fake-plugins/src/main/java/org/jetbrains/compose/ComposePlugin.java",
            """
            package org.jetbrains.compose;

            import org.gradle.api.Plugin;
            import org.gradle.api.Project;

            /** Stand-in for the Compose Multiplatform Gradle plugin: only its id and version matter. */
            public class ComposePlugin implements Plugin<Project> {
                @Override
                public void apply(Project project) {
                }
            }
            """,
        )
        write(
            "fake-plugins/src/main/java/org/jetbrains/compose/ComposeBuildConfig.java",
            """
            package org.jetbrains.compose;

            /** Same shape as the class generated into the real plugin jar. */
            public final class ComposeBuildConfig {
                public static final String composeGradlePluginVersion = "$composeVersion";
            }
            """,
        )
    }

    companion object {
        /** The Android plugin ids docs/gradle/generation.md ("Where files go") lists. */
        val ANDROID_PLUGIN_IDS: List<String> = listOf(
            "com.android.application",
            "com.android.library",
            "com.android.dynamic-feature",
            "com.android.kotlin.multiplatform.library",
        )

        /** `true` if [path] ran in this build (any outcome but `SKIPPED`). */
        fun BuildResult.ran(path: String): Boolean = task(path)?.outcome?.let { it != TaskOutcome.SKIPPED } ?: false

        /** Number of non-overlapping occurrences of [text] in [output]. */
        fun count(output: String, text: String): Int = Regex(Regex.escape(text)).findAll(output).count()
    }
}
