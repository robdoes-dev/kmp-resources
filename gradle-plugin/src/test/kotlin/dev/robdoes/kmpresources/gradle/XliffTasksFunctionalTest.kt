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

/** TestKit tests of `kmpResourcesExport` and `kmpResourcesTranslationImport`. */
class XliffTasksFunctionalTest {

    @TempDir
    lateinit var root: File

    private fun file(path: String): File = File(root, path)

    private fun write(path: String, content: String) = file(path).apply { parentFile.mkdirs(); writeText(content.trimIndent() + "\n") }

    private fun runner(vararg args: String): GradleRunner = GradleRunner.create()
        .withProjectDir(root)
        .withPluginClasspath()
        .withArguments(args.toList() + "--stacktrace")
        .forwardOutput()

    private fun build(vararg args: String): BuildResult = runner(*args).build()

    private fun buildAndFail(vararg args: String): BuildResult = runner(*args).buildAndFail()

    private val catalog = """
        schemaVersion: 1
        defaultLocale: en
        locales:
          - en
          - de
        settings:
          layout: inline
          splitThreshold:
            maxEntries: 500
            maxLocales: 4
          defaultFileName: "strings.xml"
        strings:
          ":app/greeting":
            type: string
            context: "Shown after login"
            modules:
              - ":app"
            values:
              en: "Hello %1${'$'}s"
          items:
            type: plural
            modules:
              - ":app"
            values:
              en:
                one: "%1${'$'}d item"
                other: "%1${'$'}d items"
          save:
            type: string
            modules:
              - ":app"
            values:
              en: "Save"
              de: "Speichern"
    """

    private fun setUp() {
        write("settings.gradle.kts", """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":app")
        """)
        write("app/build.gradle.kts", "")
        write("kmp-resources.yml", catalog)
    }

    @Test
    fun `export, translate, dry run and apply`() {
        setUp()
        val before = file("kmp-resources.yml").readText()

        build("kmpResourcesExport", "--locale=de", "--configuration-cache")
        val exported = file("build/kmpResources/xliff/de.xlf").readText()
        assertContains(exported, """<trans-unit id=":app/greeting" resname=":app/greeting" xml:space="preserve">""")
        assertContains(exported, """<target state="needs-translation"></target>""")
        assertContains(exported, "<note>Shown after login</note>")
        assertEquals(before, file("kmp-resources.yml").readText())

        val translated = exported
            .replace(
                """<source>Hello %1${'$'}s</source>
        <target state="needs-translation"></target>""",
                """<source>Hello %1${'$'}s</source>
        <target state="translated">Hallo &quot;%1${'$'}s&quot; &amp; 'du' 😀</target>""",
            )
            .replace(
                """<source>%1${'$'}d item</source>
          <target state="needs-translation"></target>""",
                """<source>%1${'$'}d item</source>
          <target state="translated">%1${'$'}d Element</target>""",
            )
        assertTrue(translated != exported, "the test must actually fill targets")
        write("l10n/de.xlf", translated)

        val dryRun = build("kmpResourcesTranslationImport", "--file=l10n/de.xlf", "--configuration-cache")
        assertContains(dryRun.output, "New: 2, changed: 0, unchanged: 1")
        assertContains(dryRun.output, "Dry run only")
        assertEquals(before, file("kmp-resources.yml").readText())

        val applied = build("kmpResourcesTranslationImport", "--file=l10n/de.xlf", "--apply", "--configuration-cache")
        assertContains(applied.output, "translation import applied")
        val after = file("kmp-resources.yml").readText()
        assertContains(after, "de: \"Hallo \\\"%1\$s\\\" & 'du' 😀\"")
        assertContains(after, "one: \"%1\$d Element\"")
        assertContains(after, "en: \"Hello %1\$s\"")
        val backups = file("build/kmpResources/backup").listFiles().orEmpty()
        assertEquals(1, backups.size)
        assertEquals(before, File(backups.single(), "kmp-resources.yml").readText())

        // Importing the same file again changes nothing.
        val again = build("kmpResourcesTranslationImport", "--file=l10n/de.xlf", "--apply")
        assertContains(again.output, "nothing to apply")
    }

    @Test
    fun `a split catalog stays split and a new locale needs add-locale`() {
        setUp()
        build("kmpResourcesSplit")
        build("kmpResourcesExport", "--source-template", "--locale=de")
        assertTrue(file("build/kmpResources/xliff/en.xlf").isFile)
        assertFalse(file("build/kmpResources/xliff/en.xlf").readText().contains("target-language"))

        write(
            "fr.xlf",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="kmp-resources.yml" datatype="plaintext" source-language="en" target-language="fr">
                <body>
                  <trans-unit id="save"><source>Save</source><target>Enregistrer</target></trans-unit>
                </body>
              </file>
            </xliff>
            """,
        )
        val failure = buildAndFail("kmpResourcesTranslationImport", "--file=fr.xlf", "--apply")
        assertContains(failure.output, "--add-locale")

        build("kmpResourcesTranslationImport", "--file=fr.xlf", "--apply", "--add-locale")
        assertContains(file("kmp-resources.fr.yml").readText(), "save: \"Enregistrer\"")
        assertContains(file("kmp-resources.yml").readText(), "  - fr")
        assertFalse(file("kmp-resources.yml").readText().contains("Enregistrer"))
    }

    /**
     * A Windows checkout with `core.autocrlf=true` has CRLF catalog files. An import must only rewrite the files whose
     * content changes; an unchanged locale file keeps its bytes and is not reported as written.
     */
    @Test
    fun `an import leaves unchanged CRLF catalog files untouched`() {
        setUp()
        build("kmpResourcesSplit")
        val german = file("kmp-resources.de.yml")
        listOf(file("kmp-resources.yml"), german).forEach { it.writeText(it.readText().replace("\n", "\r\n")) }
        val germanBytes = german.readBytes().toList()
        write(
            "fr.xlf",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="kmp-resources.yml" datatype="plaintext" source-language="en" target-language="fr">
                <body>
                  <trans-unit id="save"><source>Save</source><target>Enregistrer</target></trans-unit>
                </body>
              </file>
            </xliff>
            """,
        )

        val result = build("kmpResourcesTranslationImport", "--file=fr.xlf", "--apply", "--add-locale")

        assertContains(file("kmp-resources.fr.yml").readText(), "save: \"Enregistrer\"")
        val written = result.output.lines().filter { it.startsWith("KMP Resources: wrote ") }.map { File(it.substringAfter("wrote ")).name }
        assertEquals(listOf("kmp-resources.yml", "kmp-resources.fr.yml"), written, "only changed files are written")
        assertEquals(germanBytes, german.readBytes().toList(), "the unchanged German file keeps its CRLF bytes")
    }

    @Test
    fun `a changed source text is flagged and not applied`() {
        setUp()
        write(
            "de.xlf",
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
              <file original="kmp-resources.yml" datatype="plaintext" source-language="en" target-language="de">
                <body>
                  <trans-unit id="save"><source>Store</source><target>Ablegen</target></trans-unit>
                  <trans-unit id="gone"><source>Gone</source><target>Weg</target></trans-unit>
                </body>
              </file>
            </xliff>
            """,
        )
        val before = file("kmp-resources.yml").readText()
        val result = build("kmpResourcesTranslationImport", "--file=de.xlf", "--apply")
        assertContains(result.output, "Source text changed since the export")
        assertContains(result.output, "save: exported \"Store\", now \"Save\"")
        assertContains(result.output, "Unknown ids")
        assertEquals(before, file("kmp-resources.yml").readText())
    }
}
