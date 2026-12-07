package dev.robdoes.kmpresources.gradle

import dev.robdoes.kmpresources.gradle.TestKitProject.Companion.ran
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins two promises about the catalog files:
 *
 * - docs/catalog/validation.md:8-11 and docs/gradle/tasks.md:61: an unreadable catalog makes `kmpResourcesSync`,
 *   `generateKmpResources` and every build that generates through `generateOnBuild` "**fail** with the problems and
 *   the file and line where the parser found them" ("names file and line; no file is written"); CHANGELOG
 *   [Unreleased] "An unreadable catalog fails the build ... with the problems and their file and line".
 * - docs/catalog/layout.md:89-92: `kmpResourcesSplit` and `kmpResourcesMerge` rewrite the catalog files; "The catalog
 *   content does not change and no resources are regenerated."
 *
 * The module `:app` has Android resources on disk and a `preBuild` task that `assemble` depends on, so `assemble`
 * generates through `generateOnBuild` like an Android build (same setup as [KmpResourcesFailureBehaviourTest]).
 */
class CatalogFilePromisesTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private val catalogFile get() = project.file("kmp-resources.yml")
    private val strings get() = project.file("app/src/main/res/values/strings.xml")
    private val german get() = project.file("app/src/main/res/values-de/strings.xml")

    private fun setUp() {
        project.settings(":app")
        project.write(
            "app/build.gradle.kts",
            """
            plugins { base }
            val preBuild = tasks.register("preBuild")
            tasks.named("assemble") { dependsOn(preBuild) }
            """,
        )
        File(project.file("app"), "src/main/res").mkdirs()
        project.write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de]
            strings:
              save:
                modules: [":app"]
                values:
                  en: "Save"
                  de: "Speichern"
            """,
        )
        project.build("kmpResourcesSync")
        assertContains(strings.readText(), ">Save<", message = "test setup: generated")
    }

    /** Inserts an unknown entry field and returns the 1-based line it is on. */
    private fun insertUnknownField(): Int {
        catalogFile.writeText(catalogFile.readText().replace("    modules:", "    colour: red\n    modules:"))
        return catalogFile.readLines().indexOfFirst { "colour" in it } + 1
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Unreadable catalog: file and line (validation.md:8-11, tasks.md:61)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `an unknown field fails sync, generate and generateOnBuild with file and line`() {
        setUp()
        val before = strings.readText()
        val line = insertUnknownField()
        assertTrue(line > 1, "test setup: field inserted")

        listOf(
            project.buildAndFail("kmpResourcesSync"),
            project.buildAndFail(":app:generateKmpResources"),
            project.buildAndFail("assemble"),
        ).forEach { result ->
            assertContains(result.output, "kmp-resources.yml:$line")
            assertContains(result.output, "colour")
        }
        assertEquals(before, strings.readText(), "no file is written")
    }

    @Test
    fun `invalid YAML fails sync with file and line`() {
        setUp()
        catalogFile.appendText("  broken: [unclosed\n")

        val sync = project.buildAndFail("kmpResourcesSync")

        assertTrue(Regex("""kmp-resources\.yml:\d+""").containsMatchIn(sync.output), sync.output)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Split and merge regenerate nothing (layout.md:89-92)
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `split and merge rewrite the catalog but regenerate no resources`() {
        setUp()
        val generated = listOf(strings, german)
        val before = generated.associateWith { it.readText() to it.lastModified() }
        // A catalog edit that has not been synced: a regeneration would show up in the XML.
        catalogFile.writeText(catalogFile.readText().replace("\"Speichern\"", "\"Sichern\""))

        val split = project.build("kmpResourcesSplit")
        assertTrue(project.file("kmp-resources.de.yml").isFile, "test setup: the catalog was split")
        val merge = project.build("kmpResourcesMerge")
        assertFalse(project.file("kmp-resources.de.yml").exists(), "test setup: the catalog was merged")

        listOf(split, merge).forEach { result ->
            assertFalse(result.ran(":app:generateKmpResources"), "no generate task runs:\n${result.output}")
            assertFalse(result.output.contains("strings.xml"), "no resource file is mentioned:\n${result.output}")
        }
        generated.forEach { file ->
            assertEquals(before.getValue(file), file.readText() to file.lastModified(), "$file is untouched")
        }
        assertContains(catalogFile.readText(), "\"Sichern\"", message = "the catalog content is kept")
    }
}
