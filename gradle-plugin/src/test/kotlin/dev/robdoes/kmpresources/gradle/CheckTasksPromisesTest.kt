package dev.robdoes.kmpresources.gradle

import dev.robdoes.kmpresources.gradle.TestKitProject.Companion.count
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins what the check tasks `kmpResourcesCheck` and `checkKmpResources` promise to report:
 *
 * - docs/catalog/validation.md, "Module file problems": *… has not been generated yet; run 'kmpResourcesSync'*,
 *   *… cannot be parsed*, *Module … is referenced by the catalog but is not part of this build* (`kmpResourcesCheck`
 *   only); "These are errors".
 * - docs/catalog/validation.md, "Catalog problems": `compose-unsupported-placeholder` ("The entry is generated into a
 *   Compose Multiplatform module and uses a placeholder Compose does not replace"; Android modules are not affected),
 *   `region-without-base-language` ("A Compose Multiplatform module exists and a locale has a region ..., but the
 *   catalog has no locale without that region"), `unsupported-locale` ("Compose accepts only two- or three-letter
 *   language subtags"). CHANGELOG [Unreleased] lists the first two as new warnings.
 * - docs/gradle/tasks.md: "A problem that concerns several modules ... is listed under the first module only";
 *   `checkKmpResources`: "Catalog-wide hints are only reported by `kmpResourcesCheck`"; `kmpResourcesCheck`:
 *   "catalog-wide hints listed once".
 *
 * Modules: `:app` applies `com.android.application`, `:ui` applies `org.jetbrains.compose` (fake plugins, see
 * [TestKitProject.fakePlugins]).
 */
class CheckTasksPromisesTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private val uiGerman get() = project.file("ui/src/commonMain/composeResources/values-de/strings.xml")

    /** Sets up `:app` (Android) and `:ui` (Compose) with [catalog] and, if [sync], generates their files. */
    private fun setUp(catalog: String, sync: Boolean = true) {
        project.fakePlugins()
        project.settings(":app", ":ui", withFakePlugins = true)
        project.write("app/build.gradle.kts", """plugins { id("com.android.application") }""")
        project.write("ui/build.gradle.kts", """plugins { id("org.jetbrains.compose") }""")
        project.write("kmp-resources.yml", catalog)
        if (sync) project.build("kmpResourcesSync")
    }

    private val sharedCatalog = """
        schemaVersion: 1
        defaultLocale: en
        locales: [en, de]
        strings:
          save:
            modules: [":app", ":ui"]
            values:
              en: "Save"
              de: "Speichern"
    """.trimIndent() + "\n"

    // ---------------------------------------------------------------------------------------------------------------
    // Module file problems (validation.md:68-78)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a deleted generated file is reported as not generated yet by both check tasks`() {
        setUp(sharedCatalog)
        assertTrue(uiGerman.delete(), "test setup: generated file exists")

        val all = project.buildAndFail("kmpResourcesCheck")
        assertContains(all.output, ":ui/src/commonMain/composeResources/values-de has not been generated yet; run 'kmpResourcesSync'")

        val module = project.buildAndFail(":ui:checkKmpResources")
        assertContains(module.output, "has not been generated yet; run 'kmpResourcesSync'")
        project.build(":app:checkKmpResources")
    }

    @Test
    fun `a corrupt generated file is reported as cannot be parsed by both check tasks`() {
        setUp(sharedCatalog)
        // Keep the marker, break the XML: the file is still recognised as generated.
        uiGerman.writeText(uiGerman.readText().replace("</resources>", ""))

        val all = project.buildAndFail("kmpResourcesCheck")
        assertContains(all.output, ":ui/src/commonMain/composeResources/values-de/strings.xml cannot be parsed")

        val module = project.buildAndFail(":ui:checkKmpResources")
        assertContains(module.output, "cannot be parsed")
    }

    @Test
    fun `a module the build does not have is reported by kmpResourcesCheck only`() {
        setUp(sharedCatalog.replace("modules: [\":app\", \":ui\"]", "modules: [\":app\", \":ui\", \":gone\"]"))

        val all = project.buildAndFail("kmpResourcesCheck")
        assertContains(all.output, "Module ':gone' is referenced by the catalog but is not part of this build")

        val module = project.build(":ui:checkKmpResources", ":app:checkKmpResources")
        assertFalse(module.output.contains("not part of this build"), module.output)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Report layout (tasks.md:40, tasks.md:63, tasks.md:94)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a problem shared by several modules is listed once, under the first module`() {
        // missing-translation (warning) on an entry of :app and :ui.
        setUp(sharedCatalog.replace("      de: \"Speichern\"\n", "").also { assertFalse("Speichern" in it, "test setup") })
        val message = "'save' is not translated to 'de'"

        val check = project.build("kmpResourcesCheck")

        assertEquals(1, count(check.output, message), check.output)
        val lines = check.output.lines()
        val appHeader = lines.indexOf(":app:")
        val problem = lines.indexOfFirst { message in it }
        assertTrue(appHeader in 0 until problem, "listed under :app, the first module:\n${check.output}")
        assertFalse(lines.subList(appHeader + 1, problem).any { it == ":ui:" }, "not under :ui:\n${check.output}")
    }

    @Test
    fun `a catalog-wide hint is reported by kmpResourcesCheck but not by the module check`() {
        // Two locales, threshold one locale per file, stored in one file: split-recommended (validation.md:46).
        setUp(
            sharedCatalog.replace(
                "locales: [en, de]\n",
                "locales: [en, de]\nsettings:\n  layout: inline\n  splitThreshold:\n    maxEntries: 500\n    maxLocales: 1\n",
            ),
        )

        val all = project.build("kmpResourcesCheck")
        assertEquals(1, count(all.output, "./gradlew kmpResourcesSplit"), all.output)

        val module = project.build(":app:checkKmpResources", ":ui:checkKmpResources")
        assertFalse(module.output.contains("kmpResourcesSplit"), module.output)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Compose-specific warnings (validation.md:43-45, CHANGELOG [Unreleased] "Added")
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a placeholder Compose does not replace is reported for the Compose module by both check tasks`() {
        setUp(
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            strings:
              items:
                modules: [":app", ":ui"]
                values:
                  en: "%s items"
            """,
        )
        // Message of the validator's compose-unsupported-placeholder warning.
        val warning = "which Compose Multiplatform does not replace"

        val all = project.build("kmpResourcesCheck")
        assertContains(all.output, warning)

        val ui = project.build(":ui:checkKmpResources")
        assertContains(ui.output, warning)

        val app = project.build(":app:checkKmpResources")
        assertFalse(app.output.contains(warning), "Android modules support %s:\n${app.output}")
    }

    @Test
    fun `a region locale without its plain language is reported when a Compose module exists`() {
        setUp(
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de-DE]
            strings:
              save:
                modules: [":app", ":ui"]
                values:
                  en: "Save"
                  de-DE: "Speichern"
            """,
        )

        val all = project.build("kmpResourcesCheck")

        assertContains(all.output, "Locale 'de-DE' has a region but the catalog has no plain 'de'")
    }

    @Test
    fun `the unsupported-locale message for a Compose module names the two- or three-letter rule`() {
        setUp(
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, abcde]
            strings:
              save:
                modules: [":ui"]
                values:
                  en: "Save"
                  abcde: "Sav"
            """,
            sync = false,
        )
        // validation.md:43 "Compose accepts only two- or three-letter language subtags"
        val rule = Regex("""(2|two)[- ]or[- ](3|three)[- ]letter""")
        val wrongRule = "only language and 2-letter region are supported"

        listOf(project.build("kmpResourcesSync"), project.build(":ui:checkKmpResources")).forEach { result ->
            val lines = result.output.lines().filter { "Locale 'abcde'" in it }
            assertTrue(lines.isNotEmpty(), "the locale is reported:\n${result.output}")
            lines.forEach { line ->
                assertFalse(wrongRule in line, "a three-letter language is supported, the message must not deny it: $line")
                assertTrue(rule.containsMatchIn(line), "the message names the two- or three-letter rule: $line")
            }
        }
    }
}
