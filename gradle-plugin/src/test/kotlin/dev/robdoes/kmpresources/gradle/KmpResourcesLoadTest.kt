package dev.robdoes.kmpresources.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Load test with a generated build of realistic size: [MODULES] modules, about 5,000 catalog entries, three locales
 * in the split layout, half of the modules Compose Multiplatform and half Android (both detected from resource
 * directories on disk, so no Compose or Android plugin is downloaded).
 *
 * The budgets are about ten times the local timings: generous enough for slow CI machines, but work that grows with
 * modules × entries (for example parsing and validating the whole catalog once per module) exceeds them.
 *
 * Tagged `load`: excluded from `test`, run with `./gradlew :gradle-plugin:loadTest`.
 */
@Tag("load")
class KmpResourcesLoadTest {

    @TempDir
    lateinit var root: File

    private fun file(path: String): File = File(root, path)

    private fun write(path: String, content: String) = file(path).apply { parentFile.mkdirs(); writeText(content) }

    private fun runner(vararg args: String): GradleRunner = GradleRunner.create()
        .withProjectDir(root)
        .withPluginClasspath()
        .withArguments(args.toList() + "--stacktrace")

    /** Runs a build and prints its wall-clock time. */
    private fun timed(label: String, vararg args: String): Pair<BuildResult, Duration> {
        val (result, duration) = measureTimedValue { runner(*args).build() }
        println("KMP Resources load test: %-40s %6d ms".format(label, duration.inWholeMilliseconds))
        return result to duration
    }

    private fun moduleName(index: Int): String = "m%03d".format(index)

    private fun isCompose(index: Int): Boolean = index % 2 == 0

    /** Writes settings, the module directories and the catalog (inline; split afterwards by the plugin). */
    private fun setUpProject() {
        val modules = (0 until MODULES).map(::moduleName)
        write(
            "settings.gradle.kts",
            buildString {
                appendLine("""plugins { id("dev.rob-does.kmp-resources") }""")
                appendLine("""rootProject.name = "load"""")
                modules.chunked(50).forEach { chunk -> appendLine("include(" + chunk.joinToString { "\":$it\"" } + ")") }
            },
        )
        write("gradle.properties", "org.gradle.jvmargs=-Xmx1g\n")
        // A colors file marks the resource directory, so the platform is detected from disk.
        modules.forEachIndexed { index, module ->
            val dir = if (isCompose(index)) "$module/src/commonMain/composeResources/values" else "$module/src/main/res/values"
            write("$dir/colors.xml", """<resources><color name="${module}_accent">#ff0000</color></resources>""" + "\n")
        }
        write("kmp-resources.yml", catalog(modules))
    }

    /** About 5,000 entries: [OWN_PER_MODULE] module-specific entries per module plus [SHARED] shared entries. */
    private fun catalog(modules: List<String>): String = buildString {
        appendLine("schemaVersion: 1")
        appendLine("defaultLocale: en-US")
        appendLine("locales: [en-US, de, fr]")
        appendLine("strings:")
        repeat(SHARED) { i ->
            appendLine("  generic_$i:")
            appendLine("    modules:")
            // Each shared entry is used by SHARED_FAN_OUT modules spread over the build.
            repeat(SHARED_FAN_OUT) { k -> appendLine("      - \":${modules[(i * 7 + k * 31) % modules.size]}\"") }
            appendLine("    values:")
            appendLine("      en-US: \"Shared text $i\"")
            appendLine("      de: \"Gemeinsamer Text $i\"")
            appendLine("      fr: \"Texte commun $i\"")
        }
        modules.forEach { module ->
            repeat(OWN_PER_MODULE) { i ->
                if (i % 10 == 0) {
                    appendLine("  \":$module/${module}_count_$i\":")
                    appendLine("    type: plural")
                    appendLine("    modules: [\":$module\"]")
                    appendLine("    values:")
                    appendLine("      en-US: { one: \"%d item\", other: \"%d items\" }")
                    appendLine("      de: { one: \"%d Eintrag\", other: \"%d Einträge\" }")
                    appendLine("      fr: { one: \"%d élément\", other: \"%d éléments\" }")
                } else {
                    appendLine("  \":$module/${module}_text_$i\":")
                    appendLine("    modules: [\":$module\"]")
                    appendLine("    values:")
                    appendLine("      en-US: \"Text $i of $module\"")
                    appendLine("      de: \"Text $i von $module\"")
                    appendLine("      fr: \"Texte $i de $module\"")
                }
            }
        }
    }

    @Test
    fun `sync, check and configuration cache stay fast in a large build`() {
        setUpProject()
        runner("kmpResourcesSplit").build()
        assertTrue(file("kmp-resources.de.yml").isFile, "the catalog must be split into locale files")
        // Start the daemon and compile the settings script outside the measurements.
        runner("help").build()

        val (_, coldSync) = timed("kmpResourcesSync (cold)", "kmpResourcesSync")
        assertTrue(file("m000/src/commonMain/composeResources/values-de/strings.xml").isFile)
        assertTrue(file("m001/src/main/res/values-fr/strings.xml").isFile)
        assertContains(file("m001/src/main/res/values/strings.xml").readText(), "Text 1 of m001")

        val (secondRun, secondSync) = timed("kmpResourcesSync (no change)", "kmpResourcesSync")
        assertTrue("KMP Resources: wrote" !in secondRun.output, "a second run must not rewrite files")

        val (_, check) = timed("kmpResourcesCheck", "kmpResourcesCheck")

        val (_, ccStore) = timed("kmpResourcesSync --configuration-cache", "kmpResourcesSync", "--configuration-cache")
        val (ccReuse, ccReused) = timed("kmpResourcesSync --configuration-cache (2)", "kmpResourcesSync", "--configuration-cache")
        assertContains(ccReuse.output, "Reusing configuration cache")

        // Not timed: the catalog must be parsed once per build, not once per module.
        val info = runner("kmpResourcesSync", "--info").build()
        assertEquals(1, Regex("KMP Resources: parsed and validated").findAll(info.output).count(), "catalog parses in one build")

        // Local timings on Apple silicon: about 8 s, 4 s, 1.5 s, 3.5 s and 1.5 s. Parsing the catalog once per module
        // took 25 s, 25 s, 0.6 s, 10 s and 9 s on the same machine.
        assertWithin(coldSync, 80.seconds, "cold kmpResourcesSync")
        assertWithin(secondSync, 40.seconds, "second kmpResourcesSync")
        assertWithin(check, 15.seconds, "kmpResourcesCheck")
        assertWithin(ccStore, 35.seconds, "kmpResourcesSync storing the configuration cache")
        assertWithin(ccReused, 15.seconds, "kmpResourcesSync reusing the configuration cache")
    }

    private fun assertWithin(actual: Duration, budget: Duration, what: String) =
        assertTrue(actual <= budget, "$what took $actual, budget $budget")

    private companion object {
        const val MODULES = 300
        const val OWN_PER_MODULE = 15
        const val SHARED = 500
        const val SHARED_FAN_OUT = 10
    }
}
