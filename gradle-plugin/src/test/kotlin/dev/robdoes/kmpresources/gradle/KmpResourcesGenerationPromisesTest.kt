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
 * Functional tests for documented promises of generation, checks and configuration (docs/gradle/generation.md,
 * docs/gradle/tasks.md, docs/catalog/validation.md, docs/catalog/layout.md, docs/catalog/format.md,
 * docs/compatibility.md). Every test quotes the documentation line it is written from.
 */
class KmpResourcesGenerationPromisesTest {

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

    private val authValues get() = file("auth/src/commonMain/composeResources/values/strings.xml")
    private val authGerman get() = file("auth/src/commonMain/composeResources/values-de-rDE/strings.xml")
    private val taskValues get() = file("task/src/commonMain/composeResources/values/strings.xml")
    private val appValues get() = file("app/src/main/res/values/strings.xml")

    /**
     * Three modules imported into a catalog: :auth and :task (Compose resources on disk, :auth with de-DE) and :app
     * (Android resources on disk). Every module applies `base`, so it has a `check` task.
     */
    private fun setUpImportedProject(settingsExtra: String = "") {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":auth", ":task", ":app")
            $settingsExtra
            """,
        )
        listOf("auth", "task", "app").forEach { write("$it/build.gradle.kts", "plugins { base }") }
        write("auth/src/commonMain/composeResources/values/strings.xml", """<resources><string name="login">Log in</string></resources>""")
        write("auth/src/commonMain/composeResources/values-de-rDE/strings.xml", """<resources><string name="login">Anmelden</string></resources>""")
        write("task/src/commonMain/composeResources/values/strings.xml", """<resources><string name="title">Tasks</string></resources>""")
        write("app/src/main/res/values/strings.xml", """<resources><string name="app_name">Sample</string></resources>""")
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        assertContains(authValues.readText(), "kmpres:hash=", message = "test setup: import takes the files over")
    }

    private val catalogFile get() = file("kmp-resources.yml")

    private fun editCatalog(transform: (String) -> String) {
        val before = catalogFile.readText()
        val after = transform(before)
        assertTrue(before != after, "test setup: the catalog edit must change something")
        catalogFile.writeText(after)
    }

    /** All files below `<module>/build/kmpResources/backup/`. */
    private fun backups(module: String): List<File> =
        file("$module/build/kmpResources/backup").walkTopDown().filter { it.isFile }.toList()

    // ---------------------------------------------------------------------------------------------------------------
    // Backups (generation.md:134-135, tasks.md:31)
    // ---------------------------------------------------------------------------------------------------------------

    // generation.md:134-135 "Backups: every file is copied to build/kmpResources/backup/<yyyyMMdd-HHmmss>/ of its
    // module before it is overwritten or deleted. The path is printed when something changed."
    @Test
    fun `a changed value backs up the old file in a timestamped folder of the module and prints the path`() {
        setUpImportedProject()
        val old = authValues.readText()
        editCatalog { it.replace("\"Log in\"", "\"Sign in\"") }

        val sync = build("kmpResourcesSync")

        assertContains(authValues.readText(), ">Sign in<")
        val backupRoot = file("auth/build/kmpResources/backup")
        val stamped = backupRoot.listFiles { f -> f.isDirectory }.orEmpty().toList()
        assertEquals(1, stamped.size, "one timestamped backup folder: $stamped")
        assertTrue(Regex("""\d{8}-\d{6}""").matches(stamped.single().name), "folder name is yyyyMMdd-HHmmss: ${stamped.single().name}")
        assertTrue(backups("auth").any { it.name == "strings.xml" && it.readText() == old }, "old content backed up: ${backups("auth")}")
        assertContains(sync.output, stamped.single().name, message = "the backup path is printed")
    }

    // generation.md:58-59 "Generated files that the catalog no longer produces – because a locale was removed ... –
    // are deleted (after a backup)."
    @Test
    fun `removing a locale deletes its generated file and keeps a backup`() {
        setUpImportedProject()
        val german = authGerman.readText()
        editCatalog { catalog -> catalog.lines().filterNot { it.trim() == "- de-DE" || it.trim().startsWith("de-DE:") }.joinToString("\n") }
        assertFalse(catalogFile.readText().contains("de-DE"), "test setup: locale removed from the catalog")

        build("kmpResourcesSync")

        assertFalse(authGerman.exists(), "the generated de-DE file must be deleted")
        assertTrue(backups("auth").any { it.name == "strings.xml" && it.readText() == german }, "deleted file backed up: ${backups("auth")}")
    }

    // tasks.md:31 "-PkmpResources.overwriteModified=true | Overwrite generated files that were edited by hand,
    // discarding those edits (backups are still written)."; generation.md:100.
    @Test
    fun `overwriteModified discards a hand edit and still writes a backup`() {
        setUpImportedProject()
        val edited = authValues.readText().replace(">Log in<", ">Login<")
        authValues.writeText(edited)

        val skipped = build("kmpResourcesSync")
        assertContains(skipped.output, "was edited by hand")
        assertEquals(edited, authValues.readText(), "without the property the hand edit is protected")

        build("kmpResourcesSync", "-PkmpResources.overwriteModified=true")

        assertContains(authValues.readText(), ">Log in<")
        assertFalse(authValues.readText().contains(">Login<"))
        assertTrue(backups("auth").any { it.readText() == edited }, "the discarded edit is backed up: ${backups("auth")}")
        build("kmpResourcesCheck")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Errors are scoped to their modules (validation.md:12-14, generation.md:21-22, tasks.md:59-61)
    // ---------------------------------------------------------------------------------------------------------------

    // validation.md:12-14 "Errors belong to the modules of the affected entry. generateKmpResources skips those
    // modules with a warning and keeps their current files; all other modules are generated normally.
    // checkKmpResources and kmpResourcesCheck fail."
    @Test
    fun `a module with catalog errors is skipped while other modules are generated, and only its checks fail`() {
        setUpImportedProject()
        val authBefore = authValues.readText()
        // format-argument-mismatch (validation.md:30, error) on the :auth entry; a plain text change on :app.
        editCatalog { it.replace("\"Anmelden\"", "\"Anmelden %1\$d\"").replace("\"Log in\"", "\"Sign in\"").replace("\"Sample\"", "\"Sample 2\"") }

        val sync = build("kmpResourcesSync")

        // The exact wording of the warning is not documented; it must name the module and say it was not generated.
        assertTrue(
            Regex(""":auth[^\n]*(skipped|not generated)""").containsMatchIn(sync.output),
            "a warning names the skipped module:\n${sync.output}",
        )
        assertEquals(authBefore, authValues.readText(), ":auth keeps its current files")
        assertContains(appValues.readText(), ">Sample 2<", message = ":app is generated normally")

        val authCheck = buildAndFail(":auth:checkKmpResources")
        assertContains(authCheck.output, "format arguments")
        buildAndFail("kmpResourcesCheck")
        build(":app:checkKmpResources")
    }

    // tasks.md:61 "checkKmpResources | Fails on errors that concern this module: ... generated files that are ...
    // edited by hand ... The module's check task depends on it."
    @Test
    fun `the check task of a module fails on a hand edit in that module only`() {
        setUpImportedProject()
        authValues.writeText(authValues.readText().replace(">Log in<", ">Login<"))

        val check = buildAndFail(":auth:check")

        assertContains(check.output, "was edited by hand")
        build(":app:check", ":task:checkKmpResources")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Module selection and unreferenced modules (tasks.md:30, tasks.md:55)
    // ---------------------------------------------------------------------------------------------------------------

    // tasks.md:30 "-Pmod=:a,:b | kmpResourcesSync | Only sync these modules. The leading : may be omitted."
    @Test
    fun `mod without leading colons syncs only the given modules`() {
        setUpImportedProject()
        val taskBefore = taskValues.readText()
        editCatalog { it.replace("\"Log in\"", "\"Sign in\"").replace("\"Tasks\"", "\"Todos\"").replace("\"Sample\"", "\"Sample 2\"") }

        build("kmpResourcesSync", "-Pmod=auth,app")

        assertContains(authValues.readText(), ">Sign in<")
        assertContains(appValues.readText(), ">Sample 2<")
        assertEquals(taskBefore, taskValues.readText(), ":task was not selected")
    }

    // tasks.md:55 "Every project of the build gets these tasks. They are no-ops for modules the catalog does not
    // reference."; generation.md:140 "Ownership: files without the marker are never written or deleted".
    @Test
    fun `files of a module the catalog does not reference are untouched`() {
        setUpImportedProject()
        file("settings.gradle.kts").appendText("\ninclude(\":legacy\")\n")
        write("legacy/build.gradle.kts", "plugins { base }")
        val legacy = write("legacy/src/main/res/values/strings.xml", """<resources><string name="old">Old</string></resources>""")
        val content = legacy.readText()

        build("kmpResourcesSync", ":legacy:generateKmpResources", ":legacy:check")

        assertEquals(content, legacy.readText())
        assertEquals(listOf("strings.xml"), legacy.parentFile.list()!!.toList())
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Configuration
    // ---------------------------------------------------------------------------------------------------------------

    // format.md:270 "defaultFileName | strings.xml | File name for newly created resource files. Existing files keep
    // their name"; generation.md:47-48.
    @Test
    fun `defaultFileName is used for new files only`() {
        setUpImportedProject()
        editCatalog { catalog ->
            catalog
                .replace(Regex("""(?m)^  defaultFileName: .*\n"""), "")
                .replace("settings:\n", "settings:\n  defaultFileName: \"texts.xml\"\n")
                .replace("  - de-DE\n", "  - de-DE\n  - fr\n")
                .replace("      de-DE: \"Anmelden\"\n", "      de-DE: \"Anmelden\"\n      fr: \"Connexion\"\n")
        }
        assertContains(catalogFile.readText(), "fr: \"Connexion\"", message = "test setup: French value added")

        build("kmpResourcesSync")

        assertTrue(authValues.isFile, "the existing file keeps its name")
        assertFalse(file("auth/src/commonMain/composeResources/values/texts.xml").exists())
        val french = file("auth/src/commonMain/composeResources/values-fr/texts.xml")
        assertTrue(french.isFile, "the new directory gets the configured file name")
        assertContains(french.readText(), ">Connexion<")
        assertFalse(file("auth/src/commonMain/composeResources/values-fr/strings.xml").exists())
    }

    // tasks.md:20 "catalogFile | ... Locale files (<name>.<locale>.yml) are expected next to it."
    // layout.md:83-84 "with kmpResources { catalogFile = file("texts.yml") } the locale files are called texts.de-DE.yml".
    @Test
    fun `a custom catalog file name is used for import, split layout and generation`() {
        setUpImportedProject(settingsExtra = "kmpResources { catalogFile = file(\"texts.yml\") }")
        assertTrue(file("texts.yml").isFile, "the import writes the configured catalog file")
        assertFalse(catalogFile.exists())

        build("kmpResourcesSplit")
        val german = file("texts.de-DE.yml")
        assertTrue(german.isFile, "locale file named after the custom base name")
        assertFalse(file("kmp-resources.de-DE.yml").exists())

        german.writeText(german.readText().replace("\"Anmelden\"", "\"Einloggen\""))
        build("kmpResourcesSync")
        assertContains(authGerman.readText(), ">Einloggen<")
        build("kmpResourcesCheck")
    }

    // format.md:133 "Module paths are Gradle project paths ... or : for the root project."; compatibility.md:46
    // "Single-module projects (resources in the root project :) | yes".
    @Test
    fun `the root project can be a module`() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "single"
            """,
        )
        write("build.gradle.kts", "plugins { base }")
        val strings = write("src/main/res/values/strings.xml", """<resources><string name="hello">Hello</string></resources>""")
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        assertContains(catalogFile.readText(), "\":\"", message = "entries list the root module ':'")

        editCatalog { it.replace("\"Hello\"", "\"Hi\"") }
        build("kmpResourcesSync")

        assertContains(strings.readText(), ">Hi<")
        assertContains(strings.readText(), "kmpres:hash=")
        build("kmpResourcesCheck", "checkKmpResources")
    }

    // Same promise as above, without the import: a hand-written catalog for the root project ':' generates into the
    // root project's existing Android resource directory (generation.md:32-33 "If no known plugin is applied ..., the
    // existing directories on disk decide.").
    @Test
    fun `the root project can be a module of a hand-written catalog`() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "single"
            """,
        )
        write("build.gradle.kts", "plugins { base }")
        write("src/main/res/values/colors.xml", """<resources><color name="red">#f00</color></resources>""")
        write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en-US
            strings:
              hello:
                modules: [":"]
                values:
                  en-US: "Hi"
            """,
        )

        build("kmpResourcesSync")

        val strings = file("src/main/res/values/strings.xml")
        assertTrue(strings.isFile, "generated into the root project's src/main/res/values")
        assertContains(strings.readText(), ">Hi<")
        build("kmpResourcesCheck", "checkKmpResources")
    }

    // tasks.md:40 "kmpResourcesCheck | ... Prints a hint and succeeds when there is no catalog."
    @Test
    fun `kmpResourcesCheck without a catalog prints a hint and succeeds`() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "empty"
            include(":app")
            """,
        )
        write("app/build.gradle.kts", "plugins { base }")

        val check = build("kmpResourcesCheck", ":app:check")

        assertContains(check.output, "kmp-resources.yml")
    }

    // compatibility.md:18 "Gradle | 8.8 or newer ...; older versions stop with a clear message"; compatibility.md:94
    // "8.7 ... ✘ "requires Gradle 8.8 or newer" (as intended)".
    @Test
    fun `Gradle 8_7 is refused with a clear message`() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "old"
            """,
        )

        val result = runner("help").withGradleVersion("8.7").buildAndFail()

        assertContains(result.output, "requires Gradle 8.8 or newer")
    }
}
