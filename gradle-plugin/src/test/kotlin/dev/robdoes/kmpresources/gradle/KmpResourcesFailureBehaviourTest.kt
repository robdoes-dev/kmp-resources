package dev.robdoes.kmpresources.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Functional tests for the failure behaviour of generation and checks, and for platform detection.
 *
 * Each test quotes the documentation it pins. Where the requested behaviour goes beyond (or against) the
 * documentation, the comment says so explicitly.
 */
class KmpResourcesFailureBehaviourTest {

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

    private val authStrings get() = file("auth/src/commonMain/composeResources/values/strings.xml")
    private val appStrings get() = file("app/src/main/res/values/strings.xml")

    /**
     * Two modules, :auth (Compose resources on disk) and :app (Android resources on disk), imported into a catalog.
     *
     * Both modules apply `base` and register a `preBuild` task that `assemble` depends on. `preBuild` is one of the
     * hook points of `generateOnBuild` (docs/gradle/tasks.md, "Automatic generation"), so `assemble`, `check` and
     * `build` behave like in an Android build without downloading AGP.
     */
    private fun setUpImportedProject() {
        write(
            "settings.gradle.kts",
            """
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":auth", ":app")
            """,
        )
        val moduleScript = """
            plugins { base }
            val preBuild = tasks.register("preBuild")
            tasks.named("assemble") { dependsOn(preBuild) }
        """
        write("auth/build.gradle.kts", moduleScript)
        write("app/build.gradle.kts", moduleScript)
        write(
            "auth/src/commonMain/composeResources/values/strings.xml",
            """<resources><string name="login">Log in</string></resources>""",
        )
        write(
            "auth/src/commonMain/composeResources/values-de-rDE/strings.xml",
            """<resources><string name="login">Anmelden</string></resources>""",
        )
        write("app/src/main/res/values/strings.xml", """<resources><string name="app_name">Sample</string></resources>""")
        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        assertTrue(file("kmp-resources.yml").isFile, "import must write the catalog")
        assertContains(authStrings.readText(), "kmpres:hash=", message = "import must take over the files")
    }

    private fun editCatalog(transform: (String) -> String) {
        val catalog = file("kmp-resources.yml")
        catalog.writeText(transform(catalog.readText()))
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 1. Invalid catalog: the build that generates resources must fail and name the problem.
    //
    // NOTE: these expectations CONTRADICT the current documentation, which promises the opposite:
    //   docs/catalog/validation.md: "Syntax errors (invalid YAML, unknown fields, invalid ids, locales or module paths,
    //     ...): the catalog cannot be read. Nothing is generated; every module keeps its current files."
    //     "Generation itself never fails the build because of catalog content – use the check tasks to turn problems
    //     into failures, for example in CI."
    //   docs/gradle/tasks.md (generateKmpResources): "Never fails because of catalog content: if the catalog is
    //     invalid or the module has errors, it is skipped with a warning and its files stay as they are."
    // Only docs/catalog/format.md leans the other way: "an invalid catalog stops generation until it is fixed."
    // The tests pin the requested new behaviour: an unreadable catalog fails generating builds loudly instead of
    // silently building with stale resources. The docs above must change together with the implementation.
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    fun `kmpResourcesSync fails on invalid YAML and names the catalog`() {
        setUpImportedProject()
        val before = authStrings.readText()
        file("kmp-resources.yml").appendText("\n  broken: [unclosed\n")

        val sync = buildAndFail("kmpResourcesSync")

        assertContains(sync.output, "kmp-resources.yml")
        assertEquals(before, authStrings.readText(), "existing files are never destroyed by a failed generation")
    }

    @Test
    fun `assemble with generateOnBuild fails on invalid YAML`() {
        setUpImportedProject()
        val before = authStrings.readText()
        file("kmp-resources.yml").appendText("\n  broken: [unclosed\n")

        // tasks.md: "With generateOnBuild = true, generateKmpResources runs before ... preBuild."
        val assemble = buildAndFail("assemble")

        assertContains(assemble.output, "kmp-resources.yml")
        assertEquals(before, authStrings.readText())
    }

    @Test
    fun `module generate task fails on invalid YAML`() {
        setUpImportedProject()
        file("kmp-resources.yml").appendText("\n  broken: [unclosed\n")

        val generate = buildAndFail(":auth:generateKmpResources")

        assertContains(generate.output, "kmp-resources.yml")
    }

    @Test
    fun `kmpResourcesSync fails on a rejected locale and names it`() {
        setUpImportedProject()
        val before = authStrings.readText()
        // format.md, Locales: "Variants and extensions (de-DE-1996, ...) are rejected".
        editCatalog { it.replace("locales:\n", "locales:\n  - de-DE-1996\n") }

        val sync = buildAndFail("kmpResourcesSync")

        assertContains(sync.output, "de-DE-1996")
        assertEquals(before, authStrings.readText())
    }

    @Test
    fun `assemble with generateOnBuild fails on a rejected locale`() {
        setUpImportedProject()
        editCatalog { it.replace("locales:\n", "locales:\n  - de-DE-1996\n") }

        val assemble = buildAndFail("assemble")

        assertContains(assemble.output, "de-DE-1996")
    }

    @Test
    fun `kmpResourcesSync fails on an unknown entry field and names it`() {
        setUpImportedProject()
        // format.md: "unknown fields or typos are errors"; validation.md lists unknown fields as syntax errors.
        editCatalog { it.replace("    modules:\n", "    colour: red\n    modules:\n") }
        assertContains(file("kmp-resources.yml").readText(), "colour: red", message = "test setup: field inserted")

        val sync = buildAndFail("kmpResourcesSync")

        assertContains(sync.output, "colour")
    }

    @Test
    fun `assemble with generateOnBuild fails on an unknown entry field`() {
        setUpImportedProject()
        editCatalog { it.replace("    modules:\n", "    colour: red\n    modules:\n") }

        val assemble = buildAndFail("assemble")

        assertContains(assemble.output, "colour")
    }

    /**
     * Opposite of the "generate only warns" expectation: the invalid catalog must not end in a successful sync that
     * only logs a warning. Kept separate so the report shows this single contract on its own.
     */
    @Test
    fun `an invalid catalog is not just a warning during sync`() {
        setUpImportedProject()
        file("kmp-resources.yml").appendText("\n  broken: [unclosed\n")

        val result = runner("kmpResourcesSync").run()

        assertFalse(
            result.tasks.all { it.outcome.name in setOf("SUCCESS", "UP_TO_DATE", "SKIPPED", "NO_SOURCE") },
            "a sync with an unreadable catalog must not succeed:\n${result.output}",
        )
    }

    /** Control for the tests above: the fake preBuild hook really triggers generation with a valid catalog. */
    @Test
    fun `assemble with generateOnBuild regenerates from a valid catalog`() {
        setUpImportedProject()
        editCatalog { it.replace("\"Log in\"", "\"Sign in\"") }

        build("assemble")

        assertContains(authStrings.readText(), ">Sign in<")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 2. Stale committed XML: the CI check must report it, not regenerate it silently.
    //
    //   docs/catalog/validation.md, Module file problems: "… is out of date; run 'kmpResourcesSync'" – "The catalog
    //     changed but the file was not regenerated." (error)
    //   docs/getting-started.md, "5. Add a check to CI": "./gradlew kmpResourcesCheck prints one report for the
    //     catalog and all modules and fails on errors – for example a generated file that was edited by hand or is
    //     out of date".
    //   docs/gradle/tasks.md, Checking: "CI, one report for everything: ./gradlew kmpResourcesCheck";
    //     "Part of the normal verification: ./gradlew check (each module runs checkKmpResources)".
    // ---------------------------------------------------------------------------------------------------------------

    private fun makeAuthStale(): String {
        setUpImportedProject()
        val committed = authStrings.readText()
        editCatalog { it.replace("\"Log in\"", "\"Sign in\"") }
        return committed
    }

    @Test
    fun `kmpResourcesCheck fails on a stale generated file and does not regenerate it`() {
        val committed = makeAuthStale()

        val check = buildAndFail("kmpResourcesCheck")

        assertContains(check.output, "is out of date")
        assertContains(check.output, ":auth")
        assertEquals(committed, authStrings.readText(), "the check must not rewrite the file")
    }

    @Test
    fun `check fails on a stale generated file`() {
        val committed = makeAuthStale()

        val check = buildAndFail("check")

        assertContains(check.output, "is out of date")
        assertEquals(committed, authStrings.readText())
    }

    /**
     * The documented CI recipe (docs/gradle/tasks.md, "In CI"): `./gradlew kmpResourcesCheck` runs as its own step
     * before `./gradlew build`. The check reports the stale committed file without touching it; a later `build` with
     * `generateOnBuild` regenerates it, which is why the check must run first and on its own.
     */
    @Test
    fun `the CI recipe reports a stale generated file before build regenerates it`() {
        val committed = makeAuthStale()

        val check = buildAndFail("kmpResourcesCheck")
        assertContains(check.output, "is out of date")
        assertEquals(committed, authStrings.readText(), "the check step must not rewrite the file")

        build("build")
        assertNotEquals(committed, authStrings.readText(), "generateOnBuild regenerates the file during build")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // 4. Platform detection for the Android KMP library plugin.
    //
    //   docs/gradle/generation.md, Where files go: Android is "Detected by com.android.application,
    //     com.android.library, com.android.dynamic-feature" -> "src/<sourceSet>/res/values*/".
    //     "Without existing files, Android resources of a Kotlin Multiplatform module go to androidMain (if there is
    //     no main)". Escaping for Android: "' and \" -> \' and \"" (Compose: "unchanged").
    // NOTE: com.android.kotlin.multiplatform.library is NOT in the documented list. These tests pin the requested
    // behaviour; the docs table needs the plugin id added.
    //
    // AGP is not downloaded: an included build provides an empty plugin under the same id. Detection by plugin id
    // (and the absence of any resource directory on disk) is what the tests exercise.
    // ---------------------------------------------------------------------------------------------------------------

    private fun setUpKmpAndroidLibraryModule() {
        write(
            "settings.gradle.kts",
            """
            pluginManagement { includeBuild("fake-agp") }
            plugins { id("dev.rob-does.kmp-resources") }
            rootProject.name = "sample"
            include(":shared")
            """,
        )
        write("fake-agp/settings.gradle.kts", """rootProject.name = "fake-agp"""")
        write(
            "fake-agp/build.gradle.kts",
            """
            plugins { `java-gradle-plugin` }
            gradlePlugin {
                plugins {
                    register("kmpLibrary") {
                        id = "com.android.kotlin.multiplatform.library"
                        implementationClass = "fake.FakeKmpLibraryPlugin"
                    }
                }
            }
            """,
        )
        write(
            "fake-agp/src/main/java/fake/FakeKmpLibraryPlugin.java",
            """
            package fake;

            import org.gradle.api.Plugin;
            import org.gradle.api.Project;

            /** Stand-in for the Android KMP library plugin: only its id matters. */
            public class FakeKmpLibraryPlugin implements Plugin<Project> {
                @Override
                public void apply(Project project) {
                }
            }
            """,
        )
        write("shared/build.gradle.kts", """plugins { id("com.android.kotlin.multiplatform.library") }""")
    }

    @Test
    fun `a module with the Android KMP library plugin gets Android resources in androidMain`() {
        setUpKmpAndroidLibraryModule()
        write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US]
            strings:
              ":shared/greeting":
                modules: [":shared"]
                values:
                  en-US: "Don't panic"
            """,
        )

        build("kmpResourcesSync")

        val generated = file("shared/src/androidMain/res/values/strings.xml")
        assertTrue(generated.isFile, "expected Android resources in src/androidMain/res/values")
        assertContains(generated.readText(), "Don\\'t panic", message = "Android escaping must be applied")
        assertFalse(file("shared/src/commonMain/composeResources").exists(), "must not be treated as a Compose module")
    }

    @Test
    fun `existing Android resources of an Android KMP library module are imported and regenerated as Android`() {
        setUpKmpAndroidLibraryModule()
        val existing = write(
            "shared/src/androidMain/res/values/strings.xml",
            """<resources><string name="greeting">Don\'t panic</string></resources>""",
        )

        build("kmpResourcesImport", "--default-locale=en-US", "--apply")
        editCatalog { it.replace("Don't panic", "Don't worry") }
        build("kmpResourcesSync")

        assertContains(existing.readText(), "kmpres:hash=")
        assertContains(existing.readText(), "Don\\'t worry")
        build("kmpResourcesCheck")
    }
}
