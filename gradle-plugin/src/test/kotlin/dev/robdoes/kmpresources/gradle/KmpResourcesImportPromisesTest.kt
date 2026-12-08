package dev.robdoes.kmpresources.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Functional tests for documented promises of `kmpResourcesImport` (docs/gradle/import.md, docs/gradle/tasks.md).
 * Every test quotes the documentation line it is written from.
 */
class KmpResourcesImportPromisesTest {

    @TempDir
    lateinit var root: File

    private fun file(path: String): File = File(root, path)

    private fun write(path: String, content: String) = file(path).apply { parentFile.mkdirs(); writeText(content.trimIndent()) }

    private fun runner(vararg args: String): GradleRunner = GradleRunner.create()
        .withProjectDir(root)
        .withPluginClasspath()
        .withArguments(args.toList() + "--stacktrace")
        .forwardOutput()

    private fun build(vararg args: String): BuildResult = runner(*args).build()

    private fun buildAndFail(vararg args: String): BuildResult = runner(*args).buildAndFail()

    private fun settings(vararg modules: String, extra: String = "") {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(${modules.joinToString { "\"$it\"" }})
            $extra
            """,
        )
        modules.forEach { write("${it.removePrefix(":").replace(':', '/')}/build.gradle.kts", "") }
    }

    /** Snapshot of every file below the module directories (path → content), to prove that nothing was written. */
    private fun sourceSnapshot(vararg moduleDirs: String): Map<String, String> = moduleDirs.flatMap { dir ->
        file(dir).walkTopDown().filter { it.isFile && "/build/" !in it.invariantSeparatorsPath }.map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }.toList()
    }.toMap()

    private fun backupDirs(): List<File> =
        file("build/kmpResources/backup").listFiles { f -> f.isDirectory && f.name.startsWith("import-") }.orEmpty().toList()

    // ---------------------------------------------------------------------------------------------------------------
    // Blocking findings (import.md:79-93): each one makes the import "not safe to apply"; `--apply` then must fail
    // and write nothing (import.md:97 "With --apply and no blocking findings, the task: ..." – i.e. only then).
    // ---------------------------------------------------------------------------------------------------------------

    /** Runs dry run and `--apply` on the current project and asserts the documented blocking behaviour. */
    private fun assertBlocked(expectedFinding: String, vararg moduleDirs: String) {
        val before = sourceSnapshot(*moduleDirs)

        val dryRun = build("kmpResourcesImport", "--default-locale=en-US")
        assertContains(dryRun.output, expectedFinding)
        assertFalse(dryRun.output.contains("Safe to apply"), "a blocking finding must not be reported as safe to apply")
        assertContains(file("build/kmpResources/import-report.md").readText(), expectedFinding)

        val apply = buildAndFail("kmpResourcesImport", "--default-locale=en-US", "--apply")
        assertContains(apply.output, expectedFinding)
        assertFalse(file("kmp-resources.yml").exists(), "no catalog may be written when the import is blocked")
        assertEquals(before, sourceSnapshot(*moduleDirs), "no source file may change when the import is blocked")
    }

    // import.md:84 "… mixes string resources with N other resource(s) (colors, dimens, …); move those into a separate
    // file first"
    @Test
    fun `a file mixing strings with colors blocks the import`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="hello">Hello</string><color name="red">#f00</color></resources>""")
        assertBlocked("mixes string resources with 1 other resource(s)", "app")
    }

    // import.md:85 "… is a string here but a plural elsewhere in :module"
    @Test
    fun `a name that is a string in one locale and a plural in another blocks the import`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="files">Files</string></resources>""")
        write(
            "app/src/main/res/values-de/strings.xml",
            """<resources><plurals name="files"><item quantity="one">Datei</item><item quantity="other">Dateien</item></plurals></resources>""",
        )
        assertBlocked("here but a plural elsewhere in :app", "app")
    }

    // import.md:86 "… is defined twice for 'de-DE' in :module with different values"
    @Test
    fun `a name defined twice for a locale with different values blocks the import`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="save">Save</string></resources>""")
        write("app/src/main/res/values-de-rDE/strings.xml", """<resources><string name="save">Speichern</string></resources>""")
        write("app/src/main/res/values-de-rDE/more.xml", """<resources><string name="save">Sichern</string></resources>""")
        assertBlocked("is defined twice for 'de-DE' in :app with different values", "app")
    }

    // import.md:91 ":module has string resources in both composeResources and res directories; this is not supported
    // yet"; compatibility.md:42 "not yet – the import refuses such modules".
    @Test
    fun `a module with strings in composeResources and res blocks the import`() {
        settings(":shared")
        write("shared/src/commonMain/composeResources/values/strings.xml", """<resources><string name="a">A</string></resources>""")
        write("shared/src/androidMain/res/values/strings.xml", """<resources><string name="b">B</string></resources>""")
        assertBlocked(":shared has string resources in both composeResources and res directories", "shared")
    }

    // import.md:93 "XML parse errors | Fix the broken file."
    @Test
    fun `an XML parse error blocks the import`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="ok">OK</string></resources>""")
        write("app/src/main/res/values-de/strings.xml", """<resources><string name="ok">OK</string>""")
        assertBlocked("values-de/strings.xml", "app")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Applying (import.md:95-107)
    // ---------------------------------------------------------------------------------------------------------------

    // import.md:99 "backs up every source file and an existing catalog to build/kmpResources/backup/import-<timestamp>/"
    // import.md:101 "consolidates directories that contain several string files into one (keeping strings.xml if present)"
    @Test
    fun `apply consolidates several string files into strings xml and backs up both originals`() {
        settings(":app")
        val stringsXml = """<resources><string name="hello">Hello</string></resources>"""
        val extraXml = """<resources><string name="bye">Bye</string></resources>"""
        write("app/src/main/res/values/strings.xml", stringsXml)
        write("app/src/main/res/values/extra.xml", extraXml)

        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        val values = file("app/src/main/res/values")
        assertEquals(listOf("strings.xml"), values.list()!!.sorted(), "one file per directory, strings.xml kept")
        val merged = file("app/src/main/res/values/strings.xml").readText()
        assertContains(merged, "kmpres:hash=")
        assertContains(merged, """<string name="hello">Hello</string>""")
        assertContains(merged, """<string name="bye">Bye</string>""")

        val catalog = file("kmp-resources.yml").readText()
        assertContains(catalog, "\"Hello\"")
        assertContains(catalog, "\"Bye\"")

        val backup = backupDirs().single()
        val backedUp = backup.walkTopDown().filter { it.isFile }.toList()
        assertTrue(backedUp.any { it.name == "strings.xml" && it.readText() == stringsXml }, "strings.xml backed up: $backedUp")
        assertTrue(backedUp.any { it.name == "extra.xml" && it.readText() == extraXml }, "extra.xml backed up: $backedUp")
    }

    // import.md:106-107 "If a catalog already exists, --apply stops; add --overwrite-catalog to replace it (the old
    // catalog is backed up as well)."; tasks.md:51 "--overwrite-catalog | Replace an existing catalog file. Without it,
    // --apply refuses to overwrite."; import.md:99 backup to build/kmpResources/backup/import-<timestamp>/.
    @Test
    fun `apply refuses an existing catalog and overwrite-catalog replaces it with a backup`() {
        settings(":app")
        val source = """<resources><string name="hello">Hello</string></resources>"""
        write("app/src/main/res/values/strings.xml", source)
        val oldCatalog = "schemaVersion: 1\ndefaultLocale: en-US\nstrings: {}\n"
        file("kmp-resources.yml").writeText(oldCatalog)

        val refused = buildAndFail("kmpResourcesImport", "--default-locale=en-US", "--apply")
        assertContains(refused.output, "--overwrite-catalog")
        assertEquals(oldCatalog, file("kmp-resources.yml").readText(), "the existing catalog must stay as it is")
        assertEquals(source, file("app/src/main/res/values/strings.xml").readText(), "no source file is taken over")

        build("kmpResourcesImport", "--default-locale=en-US", "--apply", "--overwrite-catalog")
        assertContains(file("kmp-resources.yml").readText(), "\"Hello\"")
        val backedUp = backupDirs().single().walkTopDown().filter { it.isFile }.toList()
        assertTrue(backedUp.any { it.name == "kmp-resources.yml" && it.readText() == oldCatalog }, "old catalog backed up: $backedUp")
        assertTrue(backedUp.any { it.name == "strings.xml" && it.readText() == source }, "source backed up: $backedUp")
    }

    // import.md "Attributes that differ per locale": "tools:* attributes [...] that differ between values* folders do
    // not block. [...] the report lists a warning per entry"; "After --apply, values-de/strings.xml is generated
    // without tools:ignore="Typos""; "the dropped attribute is not reported as a hand edit later".
    @Test
    fun `tools attributes that differ per locale are applied with a warning and leave no hand edit behind`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="colour">Colour</string></resources>""")
        write(
            "app/src/main/res/values-de/strings.xml",
            """<resources xmlns:tools="http://schemas.android.com/tools"><string name="colour" tools:ignore="Typos">Farbe</string></resources>""",
        )

        val dryRun = build("kmpResourcesImport", "--default-locale=en-US")
        assertContains(dryRun.output, "## Warning – tools:* attributes differ per locale; the default locale's ones are kept and written into every values folder (1)")
        assertContains(dryRun.output, ":app: 'colour' has different tools:* attributes per locale (values-de: tools:ignore=\"Typos\"; values: no attributes)")
        assertContains(dryRun.output, "Safe to apply")

        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        val de = file("app/src/main/res/values-de/strings.xml").readText()
        assertContains(de, "kmpres:hash=")
        assertContains(de, """<string name="colour">Farbe</string>""")
        assertFalse(de.contains("tools:ignore"), de)
        build("kmpResourcesCheck")
        val sync = build("kmpResourcesSync")
        assertFalse(sync.output.contains("edited by hand"), sync.output)
        assertEquals(de, file("app/src/main/res/values-de/strings.xml").readText())
    }

    // import.md:12 "--default-locale is required"; tasks.md:49 "--default-locale=<tag> | Required. BCP 47 locale".
    @Test
    fun `import without default locale fails with a message`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="hello">Hello</string></resources>""")

        val result = buildAndFail("kmpResourcesImport", "--apply")

        assertContains(result.output, "--default-locale")
        assertFalse(file("kmp-resources.yml").exists())
    }

    // tasks.md:49 "--default-locale=<tag> | Required. BCP 47 locale ..." – an invalid tag cannot be used.
    @Test
    fun `import with an invalid default locale fails with a message naming it`() {
        settings(":app")
        write("app/src/main/res/values/strings.xml", """<resources><string name="hello">Hello</string></resources>""")

        val result = buildAndFail("kmpResourcesImport", "--default-locale=not a locale!", "--apply")

        assertContains(result.output, "not a locale!")
        assertFalse(file("kmp-resources.yml").exists())
    }
}
