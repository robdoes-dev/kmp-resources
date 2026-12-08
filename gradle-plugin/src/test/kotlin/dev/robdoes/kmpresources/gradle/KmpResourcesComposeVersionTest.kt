package dev.robdoes.kmpresources.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * BCP 47 folders (`values-b+zh+Hant`) depend on the module's Compose Multiplatform version: Compose reads them since
 * 1.12.0 (PR https://github.com/JetBrains/compose-multiplatform/pull/5582); older Gradle plugins stop the build with
 * "contains unknown qualifier". docs/catalog/format.md, Locales.
 *
 * Compose is not downloaded: an included build provides a plugin under the id `org.jetbrains.compose` together with
 * `org.jetbrains.compose.ComposeBuildConfig.composeGradlePluginVersion`, the field the real plugin jar carries
 * (checked with `javap` in compose-gradle-plugin 1.7.3 and 1.13.0).
 *
 * Also pins the generation of a module that no longer has entries (docs/gradle/generation.md, "Which file is
 * written": generated files the catalog no longer produces are deleted).
 */
class KmpResourcesComposeVersionTest {

    @TempDir
    lateinit var root: File

    private fun file(path: String): File = File(root, path)

    private fun write(path: String, content: String) = file(path).apply { parentFile.mkdirs(); writeText(content.trimIndent()) }

    private fun build(vararg args: String): BuildResult = GradleRunner.create()
        .withProjectDir(root)
        .withPluginClasspath()
        .withArguments(args.toList() + "--stacktrace" + "--configuration-cache")
        .forwardOutput()
        .build()

    private val zhHant get() = file("ui/src/commonMain/composeResources/values-b+zh+Hant/strings.xml")
    private val german get() = file("ui/src/commonMain/composeResources/values-de/strings.xml")

    private fun setUp(composeVersion: String) {
        write(
            "settings.gradle.kts",
            """
            pluginManagement { includeBuild("fake-compose") }
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":ui")
            """,
        )
        write("fake-compose/settings.gradle.kts", """rootProject.name = "fake-compose"""")
        write(
            "fake-compose/build.gradle.kts",
            """
            plugins { `java-gradle-plugin` }
            gradlePlugin {
                plugins {
                    register("compose") {
                        id = "org.jetbrains.compose"
                        implementationClass = "org.jetbrains.compose.ComposePlugin"
                    }
                }
            }
            """,
        )
        write(
            "fake-compose/src/main/java/org/jetbrains/compose/ComposePlugin.java",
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
            "fake-compose/src/main/java/org/jetbrains/compose/ComposeBuildConfig.java",
            """
            package org.jetbrains.compose;

            /** Same shape as the class generated into the real plugin jar. */
            public final class ComposeBuildConfig {
                public static final String composeGradlePluginVersion = "$composeVersion";
                public static final String composeVersion = "$composeVersion";
            }
            """,
        )
        write("ui/build.gradle.kts", """plugins { id("org.jetbrains.compose") }""")
        write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de, zh-Hant]
            strings:
              ":ui/save":
                modules: [":ui"]
                values:
                  en: "Save"
                  de: "Speichern"
                  zh-Hant: "儲存"
            """,
        )
    }

    @Test
    fun `Compose 1_11_0 skips the script locale with a warning that names the version`() {
        setUp("1.11.0")

        val sync = build("kmpResourcesSync")

        assertTrue(german.isFile, "plain locales are still generated")
        assertFalse(zhHant.exists(), "Compose 1.11 would fail the build on values-b+zh+Hant")
        assertContains(sync.output, "Locale 'zh-Hant' needs the folder values-b+zh+Hant")
        assertContains(sync.output, "this module uses Compose Multiplatform 1.11.0")
        assertContains(sync.output, "update to Compose 1.12+")

        val check = build(":ui:checkKmpResources")
        assertContains(check.output, "Compose Multiplatform 1.11.0", message = "the module check warns but does not fail")
        val checkAll = build("kmpResourcesCheck")
        assertContains(checkAll.output, "needs the folder values-b+zh+Hant", message = "the root check warns but does not fail")
    }

    @Test
    fun `Compose 1_12_0 gets the BCP 47 folder`() {
        setUp("1.12.0")

        val sync = build("kmpResourcesSync")

        assertTrue(zhHant.isFile, sync.output)
        assertContains(zhHant.readText(), "儲存")
        assertFalse(sync.output.contains("needs the folder"), sync.output)
        build(":ui:checkKmpResources", "kmpResourcesCheck")
    }

    @Test
    fun `a downgrade to Compose 1_11_0 removes the generated BCP 47 folder file`() {
        setUp("1.12.0")
        build("kmpResourcesSync")
        assertTrue(zhHant.isFile)

        file("fake-compose/src/main/java/org/jetbrains/compose/ComposeBuildConfig.java").let { it.writeText(it.readText().replace("1.12.0", "1.11.0")) }
        val sync = build("kmpResourcesSync")

        assertFalse(zhHant.exists(), "the file would stop the build of the older Compose")
        assertContains(sync.output, "deleted :ui/src/commonMain/composeResources/values-b+zh+Hant/strings.xml")
    }

    @Test
    fun `a module whose last entry was removed loses its generated files, after a backup`() {
        setUp("1.12.0")
        build("kmpResourcesSync")
        assertTrue(german.isFile)

        write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de, zh-Hant]
            strings: {}
            """,
        )
        val sync = build("kmpResourcesSync")

        assertFalse(german.exists(), sync.output)
        assertFalse(file("ui/src/commonMain/composeResources/values/strings.xml").exists())
        assertContains(sync.output, "deleted :ui/src/commonMain/composeResources/values-de/strings.xml")
        val backups = file("ui/build/kmpResources/backup").walkTopDown().filter { it.isFile }.map { it.name }.toList()
        assertTrue(backups.isNotEmpty(), "deleted files are backed up first")
    }

    @Test
    fun `a module that never had generated files is left alone when it is not in the catalog`() {
        setUp("1.12.0")
        write("kmp-resources.yml", "schemaVersion: 1\ndefaultLocale: en\nlocales: [en]\nstrings: {}\n")
        val handWritten = write("ui/src/commonMain/composeResources/values/strings.xml", """<resources><string name="a">A</string></resources>""")

        val sync = build("kmpResourcesSync")

        assertTrue(handWritten.isFile)
        assertFalse(sync.output.contains("skipped"), sync.output)
    }
}
