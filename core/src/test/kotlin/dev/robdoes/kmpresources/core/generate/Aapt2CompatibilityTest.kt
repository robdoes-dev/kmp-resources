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
 * Checks the generator's ANDROID output against the real Android resource compiler (`aapt2 compile`).
 *
 * Unit tests of the escaper only compare strings with what we believe AAPT2 accepts; this test lets AAPT2 itself
 * decide. aapt2 is looked up in `$ANDROID_HOME`, `$ANDROID_SDK_ROOT` and a known local SDK path (newest
 * `build-tools/<version>/aapt2` wins). Without an SDK the tests are skipped, not failed.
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

    @Test
    fun `aapt2 compiles the generated Android XML for tricky values`() {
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

        val result = compile(resDir)

        assertEquals(0, result.exitCode, "aapt2 rejected the generated XML:\n${result.output}\n${dump(resDir)}")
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

    /** Runs `aapt2 compile --dir <resDir>` and returns exit code plus combined stdout/stderr. */
    private fun compile(resDir: File): Aapt2Result {
        val out = File(tempDir, "${resDir.parentFile.name}-compiled.zip")
        val process = ProcessBuilder(aapt2.absolutePath, "compile", "--dir", resDir.absolutePath, "-o", out.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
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
