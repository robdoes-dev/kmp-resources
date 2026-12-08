package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the atomic write of [ModuleWriter] (its KDoc: "files are written to a temporary file first and then renamed
 * (atomic write)", so "an interrupted build never leaves a half-written resource file").
 *
 * A half-written file cannot be produced deterministically in a test, so the promise is checked through what it
 * implies: an existing resource file is *replaced* by a complete new file (a hard link to the old file keeps the old
 * content, which an in-place rewrite would truncate and overwrite), and no temporary file is left behind.
 */
class ModuleWriterAtomicWriteTest {

    @TempDir
    lateinit var root: File

    private val moduleDir get() = File(root, "app")
    private val strings get() = File(moduleDir, "src/main/res/values/strings.xml")
    private val module = ModulePath.parse(":app")

    private fun generate(text: String) {
        val base = File(root, "kmp-resources.yml")
        base.writeText(
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            strings:
              save:
                modules: [":app"]
                values:
                  en: "$text"
            """.trimIndent() + "\n",
        )
        val catalog = CatalogFiles(base).parseOrThrow()
        ModuleWriter(
            moduleDir = moduleDir,
            platform = ResourcePlatform.ANDROID,
            catalogFileName = base.name,
            defaultFileName = "strings.xml",
            backupDir = File(root, "backup"),
        ).apply(ResourceGenerator.plan(catalog, module, ResourcePlatform.ANDROID, "main"))
    }

    private fun leftovers(): List<File> =
        moduleDir.walkTopDown().filter { it.isFile && it != strings }.toList()

    @Test
    fun `a new file is complete and leaves no temporary file`() {
        generate("Save")

        assertContains(strings.readText(), ">Save<")
        assertContains(strings.readText(), "</resources>")
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun `an existing file is replaced by a new file, not rewritten in place`() {
        generate("Save")
        val old = strings.readText()
        // A second name for the old file's content; it must keep the old content if the file is replaced.
        val link = Files.createLink(File(root, "old-strings.xml").toPath(), strings.toPath()).toFile()

        generate("Store")

        assertContains(strings.readText(), ">Store<")
        assertEquals(old, link.readText(), "the old file must not have been truncated and rewritten")
        assertEquals(emptyList(), leftovers())
    }

    @Test
    fun `repeated writes leave only the resource file in the directory`() {
        listOf("A", "B", "C").forEach { generate(it) }

        assertContains(strings.readText(), ">C<")
        assertTrue(strings.parentFile.list()!!.toList() == listOf("strings.xml"), strings.parentFile.list()!!.toList().toString())
    }

    @Test
    fun `a temporary file left by an interrupted write is removed by the next run`() {
        generate("Save")
        // What a hard kill between writing the temporary file and renaming it leaves behind.
        val stale = File(strings.parentFile, ".strings.xml.kmpres.tmp").apply { writeText("<resources>") }
        val otherLocale = File(moduleDir, "src/main/res/values-de/.strings.xml.kmpres.tmp").apply { parentFile.mkdirs(); writeText("") }

        // Same content: strings.xml itself is not rewritten, the leftovers still go.
        val report = ModuleWriter(
            moduleDir = moduleDir,
            platform = ResourcePlatform.ANDROID,
            catalogFileName = "kmp-resources.yml",
            defaultFileName = "strings.xml",
            backupDir = File(root, "backup"),
        ).apply(ResourceGenerator.plan(CatalogFiles(File(root, "kmp-resources.yml")).parseOrThrow(), module, ResourcePlatform.ANDROID, "main"))

        assertFalse(stale.exists(), "stale temporary file in values/")
        assertFalse(otherLocale.exists(), "stale temporary file in values-de/")
        assertEquals(listOf("src/main/res/values/strings.xml"), report.unchanged)
        assertEquals(listOf("src/main/res/values/.strings.xml.kmpres.tmp", "src/main/res/values-de/.strings.xml.kmpres.tmp"), report.removedTempFiles)
    }

    @Test
    fun `other dot files and files outside values directories are left alone`() {
        val keep = listOf(
            File(moduleDir, "src/main/res/values/.gitkeep"),
            File(moduleDir, "src/main/res/values/strings.xml.kmpres.tmp"),
            File(moduleDir, "src/main/res/values/.kmpres.tmp"),
            File(moduleDir, "src/main/res/drawable/.icon.xml.kmpres.tmp"),
            File(moduleDir, ".strings.xml.kmpres.tmp"),
        ).onEach { it.parentFile.mkdirs(); it.writeText("x") }

        generate("Save")

        keep.forEach { assertTrue(it.exists(), "$it must not be deleted") }
    }
}
