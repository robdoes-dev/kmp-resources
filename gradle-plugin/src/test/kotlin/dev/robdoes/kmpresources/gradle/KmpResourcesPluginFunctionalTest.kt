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
 * End-to-end tests of the settings plugin with Gradle TestKit. Modules use the on-disk platform detection, so no
 * Android or Compose plugin has to be downloaded.
 */
class KmpResourcesPluginFunctionalTest {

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

    /** Three modules: :auth and :task share "save" (different texts in :task), :app is an Android module. */
    private fun setUpProject() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":auth", ":task", ":app")
            """,
        )
        listOf("auth", "task", "app").forEach { write("$it/build.gradle.kts", "") }
        write(
            "auth/src/commonMain/composeResources/values/strings.xml",
            """<resources><string name="save">Save</string><string name="login">Log in</string></resources>""",
        )
        write(
            "auth/src/commonMain/composeResources/values-de-rDE/strings.xml",
            """<resources><string name="save">Speichern</string><string name="login">Anmelden</string></resources>""",
        )
        write(
            "task/src/commonMain/composeResources/values/string.xml",
            """<resources><string name="save">Save</string><string name="title">Don't forget</string></resources>""",
        )
        write(
            "task/src/commonMain/composeResources/values-de-rDE/string.xml",
            """<resources><string name="save">Sichern</string><string name="title">Nicht vergessen</string></resources>""",
        )
        write("task/src/commonMain/composeResources/values/colors.xml", """<resources><color name="red">#f00</color></resources>""")
        write(
            "app/src/main/res/values/strings.xml",
            """<resources><string name="app_name" translatable="false">Momentum</string><string name="dont">Don\'t</string></resources>""",
        )
    }

    @Test
    fun `import dry run changes nothing and reports clashes`() {
        setUpProject()
        val before = file("task/src/commonMain/composeResources/values/string.xml").readText()

        val result = build("kmpResourcesImport", "--default-locale=en-US")

        assertContains(result.output, "Name clashes")
        assertContains(result.output, "':auth/save', ':task/save'".replace("'", ""))
        assertContains(result.output, "Safe to apply")
        assertFalse(file("kmp-resources.yml").exists())
        assertEquals(before, file("task/src/commonMain/composeResources/values/string.xml").readText())
        assertTrue(file("build/kmpResources/import-report.md").isFile)
    }

    @Test
    fun `import apply takes over files, keeps names and leaves other resources alone`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        val catalog = file("kmp-resources.yml").readText()
        assertContains(catalog, "\":auth/save\":")
        assertContains(catalog, "\":task/save\":")
        assertContains(catalog, "\":app/app_name\":")

        val taskStrings = file("task/src/commonMain/composeResources/values/string.xml").readText()
        assertContains(taskStrings, "kmpres:hash=")
        assertContains(taskStrings, "<string name=\"title\">Don't forget</string>") // Compose: no \' escaping
        assertFalse(file("task/src/commonMain/composeResources/values/strings.xml").exists(), "no second strings file")
        assertEquals("""<resources><color name="red">#f00</color></resources>""", file("task/src/commonMain/composeResources/values/colors.xml").readText())

        val appStrings = file("app/src/main/res/values/strings.xml").readText()
        assertContains(appStrings, "<string name=\"dont\">Don\\'t</string>") // Android keeps \' escaping
        assertContains(appStrings, "translatable=\"false\"")
        assertTrue(file("build/kmpResources/backup").walkTopDown().any { it.name == "string.xml" }, "originals are backed up")
    }

    @Test
    fun `generation follows catalog edits and skips clashing or hand-edited modules`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        // Resolve the clash (same German text in both modules), then change a value: only that text changes on disk.
        file("kmp-resources.yml").writeText(
            file("kmp-resources.yml").readText().replace("\"Sichern\"", "\"Speichern\"").replace("\"Log in\"", "\"Sign in\""),
        )
        val generated = build("kmpResourcesSync")
        assertContains(generated.output, "wrote :auth/src/commonMain/composeResources/values/strings.xml")
        assertContains(file("auth/src/commonMain/composeResources/values/strings.xml").readText(), ">Sign in<")

        val second = build("kmpResourcesSync")
        assertFalse(second.output.contains("KMP Resources: wrote"), "nothing is rewritten when nothing changed")

        // A manual edit is protected and reported by the check.
        val authStrings = file("auth/src/commonMain/composeResources/values/strings.xml")
        authStrings.writeText(authStrings.readText().replace(">Sign in<", ">Login<"))
        val skipped = build("kmpResourcesSync", "-Pmod=:auth")
        assertContains(skipped.output, "was edited by hand")
        assertContains(authStrings.readText(), ">Login<")
        val check = buildAndFail("kmpResourcesCheck")
        assertContains(check.output, "was edited by hand")

        // Once the same change is in the catalog (IDE: "apply manual changes"), the file is accepted again.
        file("kmp-resources.yml").writeText(file("kmp-resources.yml").readText().replace("\"Sign in\"", "\"Login\""))
        val accepted = build("kmpResourcesSync", "-Pmod=:auth")
        assertFalse(accepted.output.contains("was edited by hand"), accepted.output)
        build("kmpResourcesCheck")
    }

    @Test
    fun `a name clash is only a warning and does not block generation`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        file("kmp-resources.yml").writeText(file("kmp-resources.yml").readText().replace("\"Log in\"", "\"Sign in\""))

        val sync = build("kmpResourcesSync")
        assertFalse(sync.output.contains("was not generated"))
        assertContains(file("auth/src/commonMain/composeResources/values/strings.xml").readText(), ">Sign in<")
        assertContains(file("task/src/commonMain/composeResources/values-de-rDE/string.xml").readText(), ">Sichern<", message = "clash entries keep their text")

        val check = build("kmpResourcesCheck")
        assertContains(check.output, "Resource 'save' has different values")
        assertContains(check.output, "0 error(s)")
    }

    @Test
    fun `kmpResourcesCheck reports all modules at once`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        listOf("auth/src/commonMain/composeResources/values/strings.xml", "app/src/main/res/values/strings.xml").forEach { path ->
            file(path).writeText(file(path).readText().replace("</resources>", "<string name=\"extra\">x</string></resources>"))
        }
        val check = buildAndFail("kmpResourcesCheck")
        assertContains(check.output, ":auth:")
        assertContains(check.output, ":app:")
        assertContains(check.output, "2 error(s)")
    }

    @Test
    fun `ignored files are never imported, touched or counted as a second string file`() {
        setUpProject()
        val timezones = """<resources><string name="tz_europe_vienna">Vienna</string></resources>"""
        write("auth/src/commonMain/composeResources/values/timezones.xml", timezones)
        write(".kmpresourcesignore", "# generated by scripts/timezones.kts\ntimezones.xml\n")

        val dryRun = build("kmpResourcesImport", "--default-locale=en-US")
        assertContains(dryRun.output, "Ignored via .kmpresourcesignore")
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        assertFalse(file("kmp-resources.yml").readText().contains("tz_europe_vienna"))
        assertEquals(timezones, file("auth/src/commonMain/composeResources/values/timezones.xml").readText())
        file("kmp-resources.yml").writeText(file("kmp-resources.yml").readText().replace("\"Log in\"", "\"Sign in\""))
        val sync = build("kmpResourcesSync")
        assertFalse(sync.output.contains("several string resource files"), sync.output)
        assertContains(file("auth/src/commonMain/composeResources/values/strings.xml").readText(), ">Sign in<")
        assertEquals(timezones, file("auth/src/commonMain/composeResources/values/timezones.xml").readText())

        // A catalog entry with the same name in the same module would be a duplicate resource.
        file("kmp-resources.yml").writeText(
            file("kmp-resources.yml").readText().replace(
                "strings:\n",
                "strings:\n  \":auth/tz_europe_vienna\":\n    modules:\n      - \":auth\"\n    values:\n      en-US: \"Wien\"\n",
            ),
        )
        val check = buildAndFail("kmpResourcesCheck")
        assertContains(check.output, "is also defined in auth/src/commonMain/composeResources/values/timezones.xml")
    }

    @Test
    fun `a skipped directory keeps its generated file`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        val generated = file("auth/src/commonMain/composeResources/values/strings.xml")
        val before = generated.readText()
        // A hand-written string file next to the generated one (e.g. no longer ignored) blocks the directory.
        write("auth/src/commonMain/composeResources/values/legacy.xml", """<resources><string name="legacy_hello">Hello</string></resources>""")

        val sync = build("kmpResourcesSync")

        assertContains(sync.output, ":auth skipped")
        assertFalse(sync.output.contains("deleted :auth"), sync.output)
        assertTrue(generated.isFile, "the generated file of a skipped directory must not be deleted")
        assertEquals(before, generated.readText())
    }

    @Test
    fun `a locale Compose cannot express is reported with its reason by check and sync`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        // A five-letter language subtag: Android can express it (values-b+abcde), Compose only reads two or three letters.
        file("kmp-resources.yml").writeText(
            file("kmp-resources.yml").readText()
                .replace("locales:\n", "locales:\n  - abcde\n")
                .replace("      en-US: \"Log in\"\n", "      en-US: \"Log in\"\n      abcde: \"登入\"\n"),
        )

        val sync = build("kmpResourcesSync")
        assertContains(sync.output, ":auth: Locale 'abcde' cannot be expressed as a Compose Multiplatform resource qualifier")
        assertContains(sync.output, "the app shows the default text instead")
        assertFalse(file("auth/src/commonMain/composeResources").walkTopDown().any { it.name.contains("abcde") }, "no folder for the locale")

        val check = build("kmpResourcesCheck")
        assertContains(check.output, "Locale 'abcde' cannot be expressed as a Compose Multiplatform resource qualifier")
        assertFalse(check.output.contains("as a Android resource qualifier"), "Android modules can express the locale")
    }

    @Test
    fun `is compatible with the configuration cache`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        build("kmpResourcesSync", "--configuration-cache")
        val second = build("kmpResourcesSync", "--configuration-cache")
        assertContains(second.output, "Reusing configuration cache")
    }

    @Test
    fun `the catalog is parsed once per build, not once per module`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        val sync = build("kmpResourcesSync", "checkKmpResources", "kmpResourcesCheck", "--info")

        assertEquals(1, Regex("KMP Resources: parsed and validated").findAll(sync.output).count())
    }

    @Test
    fun `a catalog edit is picked up when the configuration cache is reused`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        build("kmpResourcesSync", "--configuration-cache")
        file("kmp-resources.yml").writeText(file("kmp-resources.yml").readText().replace("Anmelden", "Einloggen"))

        val second = build("kmpResourcesSync", "--configuration-cache")

        assertContains(second.output, "Reusing configuration cache")
        assertContains(file("auth/src/commonMain/composeResources/values-de-rDE/strings.xml").readText(), "Einloggen")
    }

    @Test
    fun `works with Isolated Projects`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        build("kmpResourcesSync", "kmpResourcesCheck", "-Dorg.gradle.unsafe.isolated-projects=true")
    }

    @Test
    fun `split and merge keep the catalog content`() {
        setUpProject()
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        val inline = file("kmp-resources.yml").readText()

        build("kmpResourcesSplit")
        assertTrue(file("kmp-resources.de-DE.yml").isFile)
        assertContains(file("kmp-resources.yml").readText(), "layout: split")
        build("kmpResourcesMerge")
        assertFalse(file("kmp-resources.de-DE.yml").exists())
        assertEquals(inline.replace("layout: auto", "layout: inline"), file("kmp-resources.yml").readText())
    }

    /** One Android module with a default locale and four translations: five locales, one more than the default threshold. */
    private fun setUpFiveLocaleProject() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":app")
            """,
        )
        write("app/build.gradle.kts", "")
        write("app/src/main/res/values/strings.xml", """<resources><string name="hello">Hello</string></resources>""")
        mapOf("de" to "Hallo", "fr" to "Bonjour", "it" to "Ciao", "es" to "Hola").forEach { (locale, text) ->
            write("app/src/main/res/values-$locale/strings.xml", """<resources><string name="hello">$text</string></resources>""")
        }
    }

    @Test
    fun `import into an empty project picks split files when the catalog exceeds the threshold`() {
        setUpFiveLocaleProject()
        build("kmpResourcesImport", "--default-locale=en", "--apply")

        assertContains(file("kmp-resources.yml").readText(), "layout: auto")
        listOf("de", "fr", "it", "es").forEach { locale ->
            assertTrue(file("kmp-resources.$locale.yml").isFile, "locale file for $locale")
        }
        val check = build("kmpResourcesCheck")
        assertFalse(check.output.contains("./gradlew kmpResources"), "no layout recommendation: ${check.output}")
    }

    @Test
    fun `an existing inline catalog keeps its layout above the threshold and the check names the split task`() {
        setUpFiveLocaleProject()
        build("kmpResourcesImport", "--default-locale=en", "--apply")
        build("kmpResourcesMerge")
        // Back to `auto`, as a team would have it: the catalog is inline and exceeds maxLocales = 4.
        file("kmp-resources.yml").writeText(file("kmp-resources.yml").readText().replace("layout: inline", "layout: auto"))

        val check = build("kmpResourcesCheck")
        assertContains(check.output, "./gradlew kmpResourcesSplit")

        // Replacing the catalog by a new import keeps the layout on disk instead of switching it.
        build("kmpResourcesImport", "--default-locale=en", "--apply", "--overwrite-catalog")
        assertFalse(file("kmp-resources.de.yml").exists(), "no locale file is created")
        assertContains(file("kmp-resources.yml").readText(), "Bonjour")
    }

    @Test
    fun `import apply backs up the root project's files below the backup folder`() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            """,
        )
        write("build.gradle.kts", "")
        val source = """<resources><string name="hello">Hello</string></resources>"""
        write("src/main/res/values/strings.xml", source)

        build("kmpResourcesImport", "--default-locale=en-US", "--apply")

        assertContains(file("kmp-resources.yml").readText(), "\"Hello\"")
        val backup = file("build/kmpResources/backup").listFiles { f -> f.name.startsWith("import-") }!!.single()
        assertEquals(source, File(backup, "_root/src/main/res/values/strings.xml").readText(), "root module goes to _root/")
    }
}
