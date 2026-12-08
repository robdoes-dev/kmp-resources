package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins docs/gradle/generation.md, "Generating into the build directory", on [ModuleWriter] with a [ComposeBuildOutput]
 * and on [readComposeResourcesOutput]. The end-to-end behaviour with the real Compose plugin is covered by
 * `ComposeBuildOutputRealComposeTest` (task `composeTest`).
 */
class ComposeBuildOutputTest {

    @TempDir
    lateinit var root: File

    private val moduleDir get() = File(root, "ui")
    private val outputRoot get() = File(moduleDir, "build/generated/kmpResources")
    private val module = ModulePath.parse(":ui")

    private fun src(path: String) = File(moduleDir, "src/commonMain/composeResources/$path")
    private fun out(path: String) = File(outputRoot, "commonMain/composeResources/$path")

    private val base get() = File(root, "kmp-resources.yml")

    private fun generate(text: String = "Save", output: String = "build"): ModuleWriteReport {
        val catalog = writeCatalog(text, output)
        val buildOutput = if (output == "build") ComposeBuildOutput(moduleDir, outputRoot, null) else null
        return ModuleWriter(
            moduleDir = moduleDir,
            platform = ResourcePlatform.COMPOSE,
            catalogFileName = base.name,
            defaultFileName = "strings.xml",
            backupDir = File(root, "backup"),
            composeBuildOutput = buildOutput,
        ).apply(ResourceGenerator.plan(catalog, module, ResourcePlatform.COMPOSE, "commonMain")).also { buildOutput?.mirror() }
    }

    private fun writeCatalog(text: String, output: String = "build"): Catalog {
        base.writeText(
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            settings:
              composeResourcesOutput: $output
            strings:
              save:
                modules: [":ui"]
                values:
                  en: "$text"
            """.trimIndent() + "\n",
        )
        return CatalogFiles(base).parseOrThrow()
    }

    private fun write(file: File, text: String) = file.apply { parentFile.mkdirs(); writeText(text) }

    // "The XML is generated into build/generated/kmpResources/<sourceSet>/composeResources, not into src/."
    @Test
    fun `strings are written into the build directory only`() {
        val report = generate()

        assertContains(out("values/strings.xml").readText(), ">Save<")
        assertFalse(src("values/strings.xml").exists())
        assertEquals(listOf("build/generated/kmpResources/commonMain/composeResources/values/strings.xml"), report.written)
        assertFalse(File(root, "backup").exists(), "no backups of build output")
    }

    // "Generated files that are still in src/ are deleted (after a backup); one edited by hand is kept and reported."
    @Test
    fun `generated files left in src are deleted with a backup, hand-edited ones are kept`() {
        generate(output = "source")
        val german = write(src("values-de/strings.xml"), src("values/strings.xml").readText().replace(">Save<", ">Speichern<"))
        assertTrue(src("values/strings.xml").isFile)

        val report = generate()

        assertFalse(src("values/strings.xml").exists(), "unchanged generated file in src/ is deleted")
        assertTrue(File(root, "backup").walkTopDown().any { it.name == "strings.xml" }, "with a backup")
        assertTrue(german.isFile, "the hand-edited file stays")
        assertTrue(report.skipped.single().startsWith("src/commonMain/composeResources/values-de/strings.xml is a generated file in src/"), report.skipped.toString())
        assertFalse(out("values-de/strings.xml").exists(), "and is not copied into the build directory")
    }

    // "Everything else in src/<sourceSet>/composeResources is copied next to it, because Compose then reads only the
    // build directory."
    @Test
    fun `other resources are copied, removed ones disappear and generated files stay`() {
        val icon = write(src("drawable/icon.xml"), "<vector/>")
        write(src("files/note.txt"), "kept")
        write(src("values/colors.xml"), "<resources><color name=\"red\">#f00</color></resources>")
        write(src("values/.strings.xml.kmpres.tmp"), "<resources>")

        generate()

        assertEquals("<vector/>", out("drawable/icon.xml").readText())
        assertEquals("kept", out("files/note.txt").readText())
        assertTrue(out("values/colors.xml").isFile)
        assertFalse(out("values/.strings.xml.kmpres.tmp").exists(), "temporary files are not copied")
        assertFalse(src("values/.strings.xml.kmpres.tmp").exists(), "and are removed from src/")

        icon.delete()
        write(src("files/note.txt"), "changed")
        generate()

        assertFalse(out("drawable/icon.xml").exists(), "a resource removed from src/ is removed from the copy")
        assertEquals(emptyList(), ComposeBuildOutput(moduleDir, outputRoot, null).mirror(), "only changed files are copied")
        assertEquals("changed", out("files/note.txt").readText())
        assertContains(out("values/strings.xml").readText(), ">Save<", message = "the generated file stays")
    }

    // "hand edits are not possible: the build directory is rewritten by every build, so there is no backup and no
    // edited by hand detection there".
    @Test
    fun `a hand edit in the build directory is overwritten`() {
        generate()
        out("values/strings.xml").writeText(out("values/strings.xml").readText().replace(">Save<", ">Edited<"))

        val report = generate()

        assertContains(out("values/strings.xml").readText(), ">Save<")
        assertEquals(emptyList(), report.skipped)
        assertFalse(File(root, "backup").exists())
    }

    // "Hand-written string files in src/ follow the same rules as without the setting" (one file per directory).
    @Test
    fun `a hand-written strings file in src takes the place of the generated one`() {
        generate()
        write(src("values/strings.xml"), "<resources><string name=\"other\">Other</string></resources>")

        val report = generate()

        assertTrue(report.skipped.single().contains("contains hand-written string resources"), report.skipped.toString())
        assertContains(out("values/strings.xml").readText(), "Other", message = "the copy of the hand-written file replaces the generated file")
    }

    // docs/ide/overview.md, "How the IDE keeps in sync": the IDE writes the XML of a built Compose module into the build
    // directory itself, with the content and marker the Gradle plugin writes. The next build must keep that file: the
    // copy step does not delete it (it carries the marker) and generation finds it up to date.
    @Test
    fun `a generated file written by the IDE is kept by the copy step and not rewritten`() {
        write(src("values/colors.xml"), "<resources><color name=\"red\">#f00</color></resources>")
        generate()
        // What the IDE writes after the text changed to "Store": core's plan, rendered for the same catalog file name.
        val planned = ResourceGenerator.plan(writeCatalog("Store"), module, ResourcePlatform.COMPOSE, "commonMain").files.single()
        val ideWritten = planned.render(ResourcePlatform.COMPOSE, base.name)
        out("values/strings.xml").writeText(ideWritten)
        out("values/strings.xml").setLastModified(1_000_000_000_000)

        assertEquals(emptyList(), ComposeBuildOutput(moduleDir, outputRoot, null).mirror(), "the copy step neither deletes nor replaces it")
        val report = generate("Store")

        assertEquals(emptyList(), report.written, "generation finds it up to date")
        assertEquals(listOf("build/generated/kmpResources/commonMain/composeResources/values/strings.xml"), report.unchanged)
        assertEquals(ideWritten, out("values/strings.xml").readText())
        assertEquals(1_000_000_000_000, out("values/strings.xml").lastModified(), "the file was not touched")
        assertTrue(out("values/colors.xml").isFile, "the copy of the hand-written file stays next to it")
    }

    @Test
    fun `the setting is read from the settings block only`() {
        assertEquals(ComposeResourcesOutput.BUILD, readComposeResourcesOutput("settings:\n  composeResourcesOutput: build\nstrings: {}\n"))
        assertEquals(
            ComposeResourcesOutput.BUILD,
            readComposeResourcesOutput("strings:\n  a:\n    modules: [\":a\"]\n    values: { en: \"x\" }\nsettings: { layout: auto, composeResourcesOutput: build }\n"),
        )
        assertEquals(ComposeResourcesOutput.SOURCE, readComposeResourcesOutput("settings:\n  splitThreshold: { maxEntries: 1 }\n  composeResourcesOutput: source\n"))
        assertNull(readComposeResourcesOutput("settings:\n  layout: auto\n"))
        assertNull(readComposeResourcesOutput("strings:\n  settings:\n    composeResourcesOutput: build\n"), "an entry named settings is not the block")
        assertNull(readComposeResourcesOutput("settings:\n  composeResourcesOutput: other\n"))
        assertNull(readComposeResourcesOutput("settings: [\n"), "broken YAML")
    }
}
