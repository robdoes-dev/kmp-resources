package dev.robdoes.kmpresources.gradle

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the options of `kmpResourcesExport` and `kmpResourcesTranslationImport` as docs/translation.md documents them:
 *
 * - Export: "`--locale=<tag>` | Locale to export. Repeat it (or separate with commas) for several. Default: every
 *   locale except the default locale."; "`--output=<path>` | Output directory, or the `.xlf` file if exactly one file
 *   is written. Relative paths start at the root project. Default: `build/kmpResources/xliff/`."; "`--untranslated-only`
 *   | Only entries that still need work".
 * - Import: "`--file=<path>` | **Required.** ... Relative paths start at the root project."; "Without it [--apply],
 *   only the report is printed and written to `build/kmpResources/translation-import-report.md`."; "`--locale=<tag>` |
 *   Use this locale instead of the file's `target-language`"; "The catalog files are backed up to
 *   `build/kmpResources/backup/translation-import-<timestamp>/` first."; "`--accept-identical-ids=<id>,<id>` | Also apply
 *   the targets of these ids when they equal their source text without a confirming state [...] Separate ids with commas
 *   or repeat the option."; "`--accept-identical` | Apply *every* target that equals its source text without a
 *   confirming state. Prints a warning, and the report says that all identical targets were accepted. Cannot be
 *   combined with `--accept-identical-ids`."; the report lists held-back units under "target equals source" and
 *   listed ids without a unit under "unknown ids in `--accept-identical-ids`".
 *
 * Gradle is also started from the sub directory `app/` to show that relative paths start at the root project, not at
 * the working directory.
 */
class XliffOptionsPromisesTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private val catalogFile get() = project.file("kmp-resources.yml")
    private val appDir get() = project.file("app")
    private val xliffDir get() = project.file("build/kmpResources/xliff")

    private fun setUp() {
        project.settings(":app")
        project.write("app/build.gradle.kts", "")
        project.write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en, de, fr, it]
            strings:
              greeting:
                modules: [":app"]
                values:
                  en: "Hello"
              save:
                modules: [":app"]
                values:
                  en: "Save"
                  de: "Speichern"
                  fr: "Enregistrer"
                  it: "Salva"
            """,
        )
    }

    private fun exported(dir: File = xliffDir): Set<String> = dir.list().orEmpty().toSet()

    private fun xliff(targetLanguage: String, target: String, unitId: String = "save", source: String = "Save") = """
        <?xml version="1.0" encoding="UTF-8"?>
        <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
          <file original="kmp-resources.yml" datatype="plaintext" source-language="en" target-language="$targetLanguage">
            <body>
              <trans-unit id="$unitId"><source>$source</source><target>$target</target></trans-unit>
            </body>
          </file>
        </xliff>
    """

    // ---------------------------------------------------------------------------------------------------------------
    // Export
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `locale takes a comma separated list or a repeated option`() {
        setUp()

        project.build("kmpResourcesExport", "--locale", "de,fr")
        assertEquals(setOf("de.xlf", "fr.xlf"), exported())

        xliffDir.deleteRecursively()
        project.build("kmpResourcesExport", "--locale=de", "--locale=fr")
        assertEquals(setOf("de.xlf", "fr.xlf"), exported())
    }

    @Test
    fun `without locale every locale except the default one is exported`() {
        setUp()

        project.build("kmpResourcesExport")

        assertEquals(setOf("de.xlf", "fr.xlf", "it.xlf"), exported())
    }

    @Test
    fun `a relative output directory starts at the root project`() {
        setUp()

        project.build(":kmpResourcesExport", "--output=l10n", dir = appDir)

        assertEquals(setOf("de.xlf", "fr.xlf", "it.xlf"), exported(project.file("l10n")))
        assertFalse(File(appDir, "l10n").exists(), "not relative to the working directory")
        assertFalse(xliffDir.exists(), "the default directory is not used")
    }

    @Test
    fun `an output ending in xlf is the single file written`() {
        setUp()

        project.build(":kmpResourcesExport", "--locale=fr", "--output=handoff/fr-agency.xlf", dir = appDir)

        val file = project.file("handoff/fr-agency.xlf")
        assertTrue(file.isFile)
        assertContains(file.readText(), "target-language=\"fr\"")
        assertEquals(setOf("fr-agency.xlf"), exported(project.file("handoff")))
    }

    @Test
    fun `untranslated-only leaves out translated entries`() {
        setUp()

        project.build("kmpResourcesExport", "--locale=de")
        assertContains(File(xliffDir, "de.xlf").readText(), "id=\"save\"", message = "control: a full export has the translated entry")

        project.build("kmpResourcesExport", "--locale=de", "--untranslated-only")
        val untranslated = File(xliffDir, "de.xlf").readText()
        assertContains(untranslated, "id=\"greeting\"")
        assertFalse(untranslated.contains("id=\"save\""), untranslated)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Import
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `a relative file starts at the root project and the report is written to the root build directory`() {
        setUp()
        project.write("l10n/de.xlf", xliff("de", "Sichern"))

        val result = project.build(":kmpResourcesTranslationImport", "--file=l10n/de.xlf", dir = appDir)

        assertContains(result.output, "Dry run only")
        val report = project.file("build/kmpResources/translation-import-report.md")
        assertTrue(report.isFile, "report in build/kmpResources of the root project")
        assertContains(report.readText(), "changed: 1")
        assertFalse(File(appDir, "build/kmpResources/translation-import-report.md").exists())
    }

    @Test
    fun `the file option is required`() {
        setUp()

        val result = project.buildAndFail("kmpResourcesTranslationImport")

        assertContains(result.output, "--file=")
    }

    @Test
    fun `locale overrides the target language and apply backs the catalog up first`() {
        setUp()
        project.write("de-AT.xlf", xliff("de-AT", "Sichern"))
        val before = catalogFile.readText()

        val refused = project.buildAndFail("kmpResourcesTranslationImport", "--file=de-AT.xlf", "--apply")
        assertContains(refused.output, "de-AT", message = "control: the file's own target-language is not a catalog locale")

        project.build("kmpResourcesTranslationImport", "--file=de-AT.xlf", "--locale=de", "--apply")

        assertContains(catalogFile.readText(), "de: \"Sichern\"")
        assertFalse(catalogFile.readText().contains("de-AT"))
        val backups = project.file("build/kmpResources/backup").listFiles().orEmpty().toList()
        assertEquals(1, backups.size, "$backups")
        assertTrue(Regex("""translation-import-\d{8}-\d{6}""").matches(backups.single().name), backups.single().name)
        assertEquals(before, File(backups.single(), "kmp-resources.yml").readText())
    }

    private fun identicalUnits() = """
        <?xml version="1.0" encoding="UTF-8"?>
        <xliff version="1.2" xmlns="urn:oasis:names:tc:xliff:document:1.2">
          <file original="kmp-resources.yml" datatype="plaintext" source-language="en" target-language="de">
            <body>
              <trans-unit id="greeting"><source>Hello</source><target>Hello</target></trans-unit>
              <trans-unit id="save"><source>Save</source><target>Save</target></trans-unit>
            </body>
          </file>
        </xliff>
    """

    @Test
    fun `accept-identical-ids applies only the listed identical targets and reports unknown ids`() {
        setUp()
        project.write("de.xlf", identicalUnits())
        val before = catalogFile.readText()

        val held = project.build("kmpResourcesTranslationImport", "--file=de.xlf", "--apply")
        assertContains(held.output, "Target equals source (probably filled by the tool)")
        assertContains(held.output, "- greeting")
        assertContains(held.output, "nothing to apply")
        assertEquals(before, catalogFile.readText(), "control: without the option the source text is not imported")

        val result = project.build("kmpResourcesTranslationImport", "--file=de.xlf", "--accept-identical-ids=greeting,greting", "--apply")

        assertContains(result.output, "## Target equals source, accepted by --accept-identical-ids (1)\n- greeting")
        assertContains(result.output, "## Target equals source (probably filled by the tool) – not applied; rerun with --accept-identical-ids=<id>,… if the text really is the same (1)\n- save")
        assertContains(result.output, "## Unknown ids in --accept-identical-ids – no unit in the file has them, ignored (1)\n- greting")
        assertFalse(result.output.contains("ALL identical targets"), result.output)
        val catalog = catalogFile.readText()
        assertContains(catalog, "de: \"Hello\"")
        assertContains(catalog, "de: \"Speichern\"", message = "save is not listed, so its identical target is held back")
    }

    @Test
    fun `accept-identical-ids can be repeated`() {
        setUp()
        project.write("de.xlf", identicalUnits())

        project.build("kmpResourcesTranslationImport", "--file=de.xlf", "--accept-identical-ids=greeting", "--accept-identical-ids=save", "--apply")

        assertContains(catalogFile.readText(), "de: \"Hello\"")
        assertContains(catalogFile.readText(), "de: \"Save\"")
    }

    @Test
    fun `accept-identical applies every identical target with a warning and the report says so`() {
        setUp()
        project.write("de.xlf", identicalUnits())

        val result = project.build("kmpResourcesTranslationImport", "--file=de.xlf", "--accept-identical", "--apply")

        assertContains(result.output, "--accept-identical applies every target that equals its source text")
        assertContains(result.output, "## Target equals source, accepted by --accept-identical – ALL identical targets were accepted, check them (2)")
        assertContains(catalogFile.readText(), "de: \"Hello\"")
        assertContains(catalogFile.readText(), "de: \"Save\"")
    }

    @Test
    fun `accept-identical and accept-identical-ids cannot be combined`() {
        setUp()
        project.write("de.xlf", identicalUnits())
        val before = catalogFile.readText()

        val result = project.buildAndFail("kmpResourcesTranslationImport", "--file=de.xlf", "--accept-identical", "--accept-identical-ids=greeting", "--apply")

        assertContains(result.output, "use either it or --accept-identical-ids, not both")
        assertEquals(before, catalogFile.readText())
    }
}
