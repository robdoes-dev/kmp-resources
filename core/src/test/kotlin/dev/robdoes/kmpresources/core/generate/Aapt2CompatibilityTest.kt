package dev.robdoes.kmpresources.core.generate

import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.CatalogEntry
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.PluralCategory
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.model.ResourceValue
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Checks the generator's ANDROID output against the real Android resource compiler (`aapt2 compile`) and linker
 * (`aapt2 link` against `android.jar`, then `aapt2 dump resources` to read the final texts back).
 *
 * Unit tests of the escaper only compare strings with what we believe AAPT2 accepts; this test lets AAPT2 itself
 * decide. aapt2 is looked up in `$ANDROID_HOME`, `$ANDROID_SDK_ROOT` and a known local SDK path (newest
 * `build-tools/<version>/aapt2` wins), `android.jar` in the same SDKs (newest `platforms/android-*`). Without an
 * SDK the tests are skipped, not failed.
 */
class Aapt2CompatibilityTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var aapt2: File

    @BeforeEach
    fun locateAapt2() {
        val found = findAapt2()
        assumeTrue(
            found != null,
            "aapt2 not found: set ANDROID_HOME or ANDROID_SDK_ROOT to an Android SDK with build-tools installed " +
                "(looked in ${sdkCandidates().joinToString()})",
        )
        aapt2 = found!!
    }

    private val en = LocaleTag.parse("en-US")
    private val de = LocaleTag.parse("de")
    private val deAt = LocaleTag.parse("de-AT")
    private val zh = LocaleTag.parse("zh-Hant-TW")
    private val app = ModulePath.parse(":app")

    private fun text(key: String, vararg values: Pair<LocaleTag, String>, translatable: Boolean = true) = CatalogEntry(
        id = key,
        type = ResourceType.STRING,
        modules = listOf(app),
        values = values.associate { it.first to ResourceValue.Text(it.second) },
        translatable = translatable,
    )

    /** Values that are known to be tricky for AAPT2 (escaping, whitespace, references, format strings). */
    private val trickyCatalog = Catalog(
        defaultLocale = en,
        locales = listOf(en, de, deAt, zh),
        entries = listOf(
            text("apostrophe", en to "Don't stop", de to "Geht's los?", deAt to "Geh'ma"),
            text("quotes", en to "Say \"hello\"", de to "Sag „Hallo“ und \"Hi\""),
            text("starts_with_at", en to "@username", de to "@benutzer"),
            text("starts_with_question", en to "?attr/notAReference", de to "?wirklich"),
            text("at_in_middle", en to "mail me @ home"),
            text("leading_trailing_spaces", en to "  padded  ", de to " a  b "),
            text("only_spaces", en to "   "),
            text("newline_and_tab", en to "Line 1\nLine 2\tTabbed", de to "Zeile 1\n\nZeile 3"),
            text("backslash", en to "C:\\path\\to\\file"),
            text("xml_special", en to "Fish & Chips <b>bold</b> > less", de to "A & B"),
            text("unicode", en to "Grüße 😀 – ✓ 中文", zh to "儲存設定"),
            text("non_breaking_space", en to "100\u00A0km"),
            // format.md:253 "a non-breaking space (U+00A0) is kept as it is, also at the start or end".
            text("non_breaking_space_edges", en to "\u00A0x\u00A0", de to "\u00A0\u00A0y \u00A0"),
            text("positional_format", en to "Hello %1\$s, you have %2\$d new messages", de to "Hallo %1\$s, %2\$d neue Nachrichten"),
            text("single_non_positional", en to "Hello %s"),
            text("percent_literal", en to "100%% sure", de to "Zu 100%% sicher"),
            text("float_format", en to "%1\$.2f km"),
            text("brand", en to "Momentum's \"App\"", translatable = false),
            CatalogEntry(
                id = "minutes",
                type = ResourceType.PLURAL,
                modules = listOf(app),
                values = mapOf(
                    en to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%d minute", PluralCategory.OTHER to "%d minutes")),
                    de to ResourceValue.Plural(mapOf(PluralCategory.ONE to "%1\$d Minute", PluralCategory.OTHER to "%1\$d Minuten – it's \"many\"")),
                ),
            ),
            CatalogEntry(
                id = "weekdays",
                type = ResourceType.ARRAY,
                modules = listOf(app),
                values = mapOf(
                    en to ResourceValue.StringArray(listOf("Mon", "Tue's", "@wed", " thu ", "%1\$s fri")),
                    de to ResourceValue.StringArray(listOf("Mo", "Di", "Mi")),
                ),
            ),
        ).associateBy { it.id },
    )

    /** Generates the Android XML of [trickyCatalog] and returns its `res` directory. */
    private fun generateTrickyRes(): File {
        val plan = ResourceGenerator.plan(trickyCatalog, app, ResourcePlatform.ANDROID)
        val resDir = File(tempDir, "module").also { module ->
            plan.files.forEach { planned ->
                File(module, planned.relativeDir).apply { mkdirs() }
                    .resolve("strings.xml")
                    .writeText(planned.render(ResourcePlatform.ANDROID, "kmp-resources.yml"))
            }
        }.resolve("src/main/res")
        // Guard against a silently empty plan: every locale above must produce a directory.
        assertEquals(
            listOf("values", "values-b+zh+Hant+TW", "values-de", "values-de-rAT"),
            resDir.list()!!.sorted(),
        )
        return resDir
    }

    @Test
    fun `aapt2 compiles the generated Android XML for tricky values`() {
        val resDir = generateTrickyRes()

        val result = compile(resDir)

        assertEquals(0, result.exitCode, "aapt2 rejected the generated XML:\n${result.output}\n${dump(resDir)}")
    }

    /**
     * `aapt2 compile` only checks the syntax: an escape that is valid but wrong (a dropped space, a swallowed quote,
     * a ` ` taken literally) still compiles. This test links the compiled resources against `android.jar`
     * into an APK, reads the final resource table back with `aapt2 dump resources` and compares every text with the
     * catalog value it was generated from.
     *
     * `%%` stays `%%`: the resource table holds the text as written, and only `Resources.getString(id, args)`
     * (`String.format`) turns `%%` into `%`. The catalog stores the format-string form (`100%% sure`), so the
     * table must contain exactly that, verified against aapt2 37.0.0.
     */
    @Test
    fun `aapt2 link keeps the catalog text of every tricky value`() {
        val (table, dumped) = linkAndDump(generateTrickyRes())

        val configs = mapOf(en to "", de to "de", deAt to "de-rAT", zh to "b+zh+Hant+TW")
        // A value missing from the table shows up as "actual: null".
        val mismatches = mutableListOf<String>()
        for (entry in trickyCatalog.entries.values) {
            for ((locale, value) in entry.values) {
                if (!entry.translatable && locale != trickyCatalog.defaultLocale) continue
                val key = "${entry.type.tableType}/${entry.name}" to configs.getValue(locale)
                // aapt2 wraps long arrays after `", "`; undo that. Unambiguous here because no item contains `", `.
                val actual = table[key]?.replace(Regex("\", \\n\\s*\""), "\", \"")
                val expected = when (value) {
                    is ResourceValue.Text -> "\"${value.text}\""
                    // Items are printed one per line in quantity order, indented below the "(plurals) size=n" line.
                    is ResourceValue.Plural -> "(plurals) size=${value.forms.size}\n" +
                        value.forms.entries.sortedBy { it.key.ordinal }
                            .joinToString("\n") { (category, text) -> "  ${category.yamlName}=\"$text\"" }
                    // Printed as ["a", "b"].
                    is ResourceValue.StringArray -> "(array) size=${value.items.size}\n  [" +
                        value.items.joinToString(", ") { "\"$it\"" } + "]"
                }
                if (actual != expected) mismatches += "${key.first} ($locale):\n  expected: $expected\n  actual:   $actual"
            }
        }

        assertTrue(
            mismatches.isEmpty(),
            "the linked resource table differs from the catalog:\n${mismatches.joinToString("\n")}\n\n$dumped",
        )
    }

    @Test
    fun `control - aapt2 link changes the text of XML that compiles but is escaped wrongly`() {
        // Unescaped leading/trailing spaces and an unescaped quote compile fine, but AAPT2 trims the spaces and
        // drops the quote. The link test above must see such changes, so the dump must show the changed text.
        val res = writeValues("control-link", """<string name="x">  say "hi"  </string>""")

        val (table, dumped) = linkAndDump(res)

        assertEquals("\"say hi\"", table["string/x" to ""], dumped)
    }

    /**
     * Compiles [resDir], links it against `android.jar` into an APK and returns the parsed `aapt2 dump resources`
     * output together with the raw dump. Skips the test if the SDK has no platform.
     */
    private fun linkAndDump(resDir: File): Pair<Map<Pair<String, String>, String>, String> {
        val androidJar = findAndroidJar()
        assumeTrue(
            androidJar != null,
            "android.jar not found: install an SDK platform (platforms/android-*/android.jar) in ${sdkCandidates().joinToString()}",
        )
        val flatZip = File(tempDir, "${resDir.parentFile.name}-linkable.zip")
        val compiled = compile(resDir, flatZip)
        assertEquals(0, compiled.exitCode, "aapt2 rejected the XML:\n${compiled.output}\n${dump(resDir)}")
        val apk = File(tempDir, "${resDir.parentFile.name}.apk")
        val linked = run(
            "link", "-I", androidJar!!.absolutePath, "--manifest", writeManifest().absolutePath,
            "-o", apk.absolutePath, flatZip.absolutePath,
        )
        assertEquals(0, linked.exitCode, "aapt2 link failed:\n${linked.output}")
        val dumped = run("dump", "resources", apk.absolutePath)
        assertEquals(0, dumped.exitCode, dumped.output)
        return parseResourceDump(dumped.output) to dumped.output
    }

    /** Minimal manifest that `aapt2 link` needs to build an APK. */
    private fun writeManifest(): File = File(tempDir, "AndroidManifest.xml").apply {
        writeText(
            """<?xml version="1.0" encoding="utf-8"?>
            |<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.robdoes.aapt2test" />
            |
            """.trimMargin(),
        )
    }

    /** Type name used by `aapt2 dump resources` for an entry type. */
    private val ResourceType.tableType: String
        get() = when (this) {
            ResourceType.STRING -> "string"
            ResourceType.PLURAL -> "plurals"
            ResourceType.ARRAY -> "array"
        }

    /**
     * Parses the output of `aapt2 dump resources` into `(type/name, config) -> printed value`.
     *
     * The format is
     * ```
     *   type string id=03 entryCount=2
     *     resource 0x7f030000 string/apostrophe
     *       () "Don't stop"
     *       (de) "Geht's los?"
     * ```
     * Values are printed raw, without escaping. aapt2's printer indents every line after a newline inside a value
     * by the current indent, so continuation lines lose exactly the indent of their config line here; everything
     * after it (including leading spaces of the value) is kept.
     */
    private fun parseResourceDump(output: String): Map<Pair<String, String>, String> {
        val result = mutableMapOf<Pair<String, String>, String>()
        val resourceLine = Regex("""^\s+resource 0x[0-9a-f]+ (\S+)""")
        val configLine = Regex("""^(\s+)\(([^)]*)\) (.*)$""")
        var resource: String? = null
        var config: String? = null
        var indent = ""
        val value = StringBuilder()

        fun flush() {
            if (resource != null && config != null) result[resource!! to config!!] = value.toString()
            config = null
            value.clear()
        }

        for (line in output.lines()) {
            val resourceMatch = resourceLine.find(line)
            val configMatch = if (resource != null) configLine.find(line) else null
            when {
                resourceMatch != null -> { flush(); resource = resourceMatch.groupValues[1] }
                line.trimStart().startsWith("type ") || line.startsWith("Package ") -> { flush(); resource = null }
                configMatch != null && configMatch.groupValues[3].let { it.startsWith("\"") || it.startsWith("(") } -> {
                    flush()
                    indent = configMatch.groupValues[1]
                    config = configMatch.groupValues[2]
                    value.append(configMatch.groupValues[3])
                }
                config != null -> value.append('\n').append(line.removePrefix(indent))
            }
        }
        flush()
        // A trailing empty line of the dump would otherwise end up in the last value.
        return result.mapValues { it.value.trimEnd('\n') }
    }

    @Test
    fun `control - aapt2 rejects multiple non-positional substitutions without formatted=false`() {
        val bad = writeValues("bad", """<string name="x">%s von %s</string>""")

        val result = compile(bad)

        assertNotEquals(0, result.exitCode, "aapt2 accepted known-bad XML, so the compatibility test could never fail:\n${result.output}")
        assertTrue("non-positional" in result.output, "unexpected aapt2 error:\n${result.output}")
    }

    @Test
    fun `control - aapt2 accepts the same value with formatted=false`() {
        val good = writeValues("good", """<string name="x" formatted="false">%s von %s</string>""")

        val result = compile(good)

        assertEquals(0, result.exitCode, result.output)
    }

    /**
     * AAPT2 reads `\u` escapes with ASCII hex digits only (`AppendUnicodeEscapeSequence` in
     * frameworks/base/tools/aapt2/ResourceUtils.cpp accepts `0-9`, `a-f`, `A-F`) and rejects anything else, e.g.
     * Arabic-Indic digits, which `Char.isDigit()` would accept. [XmlTextEscaper.Android] must not decode them either.
     */
    @Test
    fun `aapt2 decodes unicode escapes with ASCII hex digits only`() {
        val (table, dumped) = linkAndDump(writeValues("ascii-hex", """<string name="x">x\u0041\u00e9y</string>"""))
        assertEquals("\"xAéy\"", table["string/x" to ""], dumped)

        val result = compile(writeValues("non-ascii-hex", "<string name=\"x\">x\\u\u0660\u0660\u0664\u0661y</string>"))
        assertNotEquals(0, result.exitCode, "aapt2 accepted a \\u escape with Arabic-Indic digits:\n${result.output}")
        assertTrue("invalid unicode escape sequence" in result.output, result.output)
    }

    /**
     * docs/gradle/import.md "Attributes that differ per locale": tools:* attributes that differ per locale do not block
     * because the build tools drop them (https://developer.android.com/studio/write/tool-attributes: "When you build
     * your app, the build tools remove these attributes so that there is no effect on your APK size or runtime
     * behavior."). Checked here with the real aapt2: the linked resource table is the same with and without them.
     */
    @Test
    fun `tools attributes on a string do not change the linked resource table`() {
        fun resDir(name: String, attributes: String): File {
            val dir = File(tempDir, "$name/res")
            File(dir, "values-de").mkdirs()
            File(dir, "values").mkdirs()
            File(dir, "values/strings.xml").writeText("""<resources><string name="colour">Colour</string></resources>""")
            File(dir, "values-de/strings.xml").writeText(
                """<?xml version="1.0" encoding="utf-8"?>
                |<resources xmlns:tools="http://schemas.android.com/tools">
                |    <string name="colour"$attributes>Farbe</string>
                |</resources>
                |
                """.trimMargin(),
            )
            return dir
        }

        val (withTools, withToolsDump) = linkAndDump(resDir("with-tools", """ tools:ignore="Typos" tools:targetApi="34""""))
        val (plain, plainDump) = linkAndDump(resDir("plain", ""))

        assertEquals("\"Farbe\"", plain["string/colour" to "de"], plainDump)
        assertEquals(plain, withTools, "$plainDump\n---\n$withToolsDump")
    }

    private fun writeValues(name: String, element: String): File {
        val resDir = File(tempDir, "$name/res")
        File(resDir, "values").mkdirs()
        File(resDir, "values/strings.xml").writeText(
            """
            |<?xml version="1.0" encoding="utf-8"?>
            |<resources>
            |    $element
            |</resources>
            |
            """.trimMargin(),
        )
        return resDir
    }

    private data class Aapt2Result(val exitCode: Int, val output: String)

    /** Runs `aapt2 compile --dir <resDir> -o <out>` and returns exit code plus combined stdout/stderr. */
    private fun compile(resDir: File, out: File = File(tempDir, "${resDir.parentFile.name}-compiled.zip")): Aapt2Result {
        return run("compile", "--dir", resDir.absolutePath, "-o", out.absolutePath)
    }

    /** Runs aapt2 with [args] and returns exit code plus combined stdout/stderr (UTF-8). */
    private fun run(vararg args: String): Aapt2Result {
        val process = ProcessBuilder(aapt2.absolutePath, *args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
        check(process.waitFor(60, TimeUnit.SECONDS)) { "aapt2 did not finish within 60 s" }
        return Aapt2Result(process.exitValue(), output)
    }

    private fun dump(resDir: File): String = resDir.walkTopDown().filter { it.isFile }.sorted()
        .joinToString("\n") { "--- ${it.relativeTo(resDir)}\n${it.readText()}" }

    private fun sdkCandidates(): List<String> = listOfNotNull(
        System.getenv("ANDROID_HOME"),
        System.getenv("ANDROID_SDK_ROOT"),
        LOCAL_SDK,
    ).filter { it.isNotBlank() }.distinct()

    /** The aapt2 of the newest build-tools version in the first SDK that has one, or `null`. */
    private fun findAapt2(): File? = sdkCandidates().firstNotNullOfOrNull { sdk ->
        File(sdk, "build-tools").listFiles()
            ?.map { File(it, if (isWindows) "aapt2.exe" else "aapt2") }
            ?.filter { it.canExecute() }
            ?.maxWithOrNull(compareBy(VERSION_ORDER) { it.parentFile.name })
    }

    /** The `android.jar` of the newest platform in the first SDK that has one, or `null`. */
    private fun findAndroidJar(): File? = sdkCandidates().firstNotNullOfOrNull { sdk ->
        File(sdk, "platforms").listFiles()
            ?.map { File(it, "android.jar") }
            ?.filter { it.isFile }
            ?.maxWithOrNull(compareBy(VERSION_ORDER) { it.parentFile.name.removePrefix("android-") })
    }

    private companion object {
        /** SDK location on the maintainer's machine; CI uses ANDROID_HOME. */
        const val LOCAL_SDK = "/Volumes/MacSSD/dev-environment/sdk"

        val isWindows = System.getProperty("os.name").startsWith("Windows")

        /** Orders build-tools folder names like `36.1.0-rc1` numerically; pre-releases sort before their release. */
        val VERSION_ORDER = Comparator<String> { a, b ->
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val (pa, pb) = parts(a) to parts(b)
            (0 until maxOf(pa.size, pb.size)).map { (pa.getOrElse(it) { 0 }).compareTo(pb.getOrElse(it) { 0 }) }
                .firstOrNull { it != 0 }
                ?: (if ('-' in a) 0 else 1).compareTo(if ('-' in b) 0 else 1)
        }
    }
}
