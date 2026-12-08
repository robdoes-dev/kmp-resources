package dev.robdoes.kmpresources.gradle

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins `settings.composeResourcesOutput: build` (docs/gradle/generation.md, "Generating into the build directory";
 * docs/catalog/format.md, Settings) with a Compose stand-in that has the same DSL as the real plugin:
 * `compose.resources.customDirectory(sourceSetName, directoryProvider)` and a task that reads the directory the way
 * Compose's `convertXmlValueResourcesFor<SourceSet>` does (`originalResourcesDir`). The real plugin and runtime are
 * covered by [ComposeBuildOutputRealComposeTest] (task `composeTest`).
 */
class ComposeBuildOutputPromisesTest {

    @TempDir
    lateinit var root: File

    private val project by lazy { TestKitProject(root) }

    private fun catalog(save: String = "Save", output: String = "build") = project.write(
        "kmp-resources.yml",
        """
        schemaVersion: 1
        defaultLocale: en
        locales: [en]
        settings:
          composeResourcesOutput: $output
        strings:
          save:
            modules: [":ui", ":app"]
            values:
              en: "$save"
        """,
    )

    /** Fake plugins plus a Compose stand-in with `compose.resources.customDirectory` and a `kotlin.sourceSets` container. */
    private fun setUp(uiScript: String = "") {
        project.fakePlugins()
        project.settings(":ui", ":app", withFakePlugins = true, extra = "kmpResources { generateOnBuild = false }")
        project.write(
            "fake-plugins/src/main/java/org/jetbrains/compose/ComposePlugin.java",
            """
            package org.jetbrains.compose;

            import java.io.File;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import org.gradle.api.DefaultTask;
            import org.gradle.api.Named;
            import org.gradle.api.NamedDomainObjectContainer;
            import org.gradle.api.Plugin;
            import org.gradle.api.Project;
            import org.gradle.api.file.Directory;
            import org.gradle.api.file.DirectoryProperty;
            import org.gradle.api.plugins.ExtensionAware;
            import org.gradle.api.provider.Provider;
            import org.gradle.api.tasks.InputFiles;
            import org.gradle.api.tasks.Internal;
            import org.gradle.api.tasks.TaskAction;
            import org.gradle.api.file.FileTree;

            /** Stand-in for the Compose Multiplatform Gradle plugin with the resource directory DSL of 1.7.0+. */
            public class ComposePlugin implements Plugin<Project> {
                /** customDirectory without a readable getter, like a future Compose that renames its internal getter. */
                public static class NoGetterResourcesExtension {
                    final Map<String, Provider<Directory>> dirs = new LinkedHashMap<>();
                    public void customDirectory(String sourceSetName, Provider<Directory> directoryProvider) { dirs.put(sourceSetName, directoryProvider); }
                }
                /** Like org.jetbrains.compose.resources.ResourcesExtension. */
                public static class ResourcesExtension extends NoGetterResourcesExtension {
                    public Map<String, Provider<Directory>> getCustomResourceDirectories${'$'}compose() { return dirs; }
                }
                /** Like ResourcesExtension before 1.7.0: no customDirectory. */
                public static class OldResourcesExtension {
                    public boolean publicResClass = false;
                }
                public static class Compose {}
                public static class Kotlin {
                    private final NamedDomainObjectContainer<SourceSet> sourceSets;
                    public Kotlin(NamedDomainObjectContainer<SourceSet> sourceSets) { this.sourceSets = sourceSets; }
                    public NamedDomainObjectContainer<SourceSet> getSourceSets() { return sourceSets; }
                }
                public static class SourceSet implements Named {
                    private final String name;
                    public SourceSet(String name) { this.name = name; }
                    public String getName() { return name; }
                }
                /** Reads the resource directory like convertXmlValueResourcesFor<SourceSet>. */
                public static abstract class ConvertTask extends DefaultTask {
                    @Internal public abstract DirectoryProperty getOriginalResourcesDir();
                    @InputFiles public Provider<FileTree> getRealInputFiles() { return getOriginalResourcesDir().map(d -> d.getAsFileTree()); }
                    @TaskAction public void convert() {
                        File dir = getOriginalResourcesDir().get().getAsFile();
                        getRealInputFiles().get().getFiles().stream().map(f -> dir.toPath().relativize(f.toPath()).toString().replace('\\', '/')).sorted()
                            .forEach(p -> System.out.println("COMPOSE READS " + p));
                    }
                }

                @Override
                public void apply(Project project) {
                    Compose compose = project.getExtensions().create("compose", Compose.class);
                    boolean old = project.getProviders().gradleProperty("fakeCompose.old").isPresent();
                    boolean noGetter = project.getProviders().gradleProperty("fakeCompose.noGetter").isPresent();
                    Object resources = old
                        ? ((ExtensionAware) compose).getExtensions().create("resources", OldResourcesExtension.class)
                        : noGetter
                            ? ((ExtensionAware) compose).getExtensions().create("resources", NoGetterResourcesExtension.class)
                            : ((ExtensionAware) compose).getExtensions().create("resources", ResourcesExtension.class);
                    NamedDomainObjectContainer<SourceSet> sourceSets = project.getObjects().domainObjectContainer(SourceSet.class, SourceSet::new);
                    sourceSets.create("commonMain");
                    sourceSets.create("jvmMain");
                    project.getExtensions().create("kotlin", Kotlin.class, sourceSets);
                    if (old) return;
                    NoGetterResourcesExtension ext = (NoGetterResourcesExtension) resources;
                    project.getTasks().register("convertXmlValueResourcesForCommonMain", ConvertTask.class, task ->
                        task.getOriginalResourcesDir().set(project.provider(() -> "commonMain").flatMap(name -> {
                            // Like registerPrepareComposeResourcesTask: the custom directory or src/<sourceSet>/composeResources.
                            Provider<Directory> custom = ext.dirs.get(name);
                            return custom != null ? custom : project.provider(() -> project.getLayout().getProjectDirectory().dir("src/" + name + "/composeResources"));
                        })));
                }
            }
            """,
        )
        project.write("ui/build.gradle.kts", "plugins { id(\"org.jetbrains.compose\") }\n$uiScript")
        project.write("app/build.gradle.kts", "plugins { id(\"com.android.application\") }")
        project.write("ui/src/commonMain/composeResources/files/note.txt", "kept")
    }

    private val uiSource get() = project.file("ui/src/commonMain/composeResources/values/strings.xml")
    private val uiBuild get() = project.file("ui/build/generated/kmpResources/commonMain/composeResources/values/strings.xml")
    private val appSource get() = project.file("app/src/main/res/values/strings.xml")

    // generation.md: "Compose modules: build/generated/kmpResources/<sourceSet>/composeResources, registered with
    // compose.resources.customDirectory"; "Android res/ files stay in src/"; "Compose's resource tasks depend on
    // generateKmpResources, also with generateOnBuild = false".
    @Test
    fun `Compose reads the generated build directory, Android keeps res in src`() {
        setUp()
        catalog()

        val result = project.build(":ui:convertXmlValueResourcesForCommonMain", ":app:generateKmpResources", "--configuration-cache")

        assertContains(result.output, "COMPOSE READS values/strings.xml")
        assertContains(result.output, "COMPOSE READS files/note.txt")
        assertFalse("cannot check whether" in result.output, "no warning when the getter is readable")
        assertContains(uiBuild.readText(), ">Save<")
        assertFalse(uiSource.exists(), "no generated XML in the Compose module's src/")
        assertContains(appSource.readText(), ">Save<", message = "Android res/ is still generated into src/")
    }

    // format.md: "the configuration cache is kept when only texts change"; switching the setting back writes into src/.
    @Test
    fun `changing a text keeps the configuration cache, changing the setting does not`() {
        setUp()
        catalog()
        project.build(":ui:convertXmlValueResourcesForCommonMain", "--configuration-cache")

        catalog(save = "Store")
        val reused = project.build(":ui:convertXmlValueResourcesForCommonMain", "--configuration-cache")
        assertContains(reused.output, "Reusing configuration cache")
        assertContains(uiBuild.readText(), ">Store<")

        catalog(save = "Store", output = "source")
        val recalculated = project.build(":ui:convertXmlValueResourcesForCommonMain", ":ui:generateKmpResources", "--configuration-cache")
        assertFalse("Reusing configuration cache" in recalculated.output, recalculated.output)
        assertContains(uiSource.readText(), ">Store<")
    }

    // tasks.md, Checking: "no generated files are expected in src/ or in the build directory"; "hand-written string
    // files in src/ are still reported".
    @Test
    fun `the checks expect no generated files and still report hand-written string files`() {
        setUp()
        catalog()
        project.build(":app:generateKmpResources")

        // A fresh checkout: no build directory.
        project.build("kmpResourcesCheck", ":ui:checkKmpResources", "--configuration-cache")

        project.write("ui/src/commonMain/composeResources/values/strings.xml", "<resources><string name=\"other\">Other</string></resources>")
        val failed = project.buildAndFail(":ui:checkKmpResources")
        assertContains(failed.output, "values/strings.xml contains hand-written string resources")
        assertContains(project.buildAndFail("kmpResourcesCheck").output, "contains hand-written string resources")
    }

    // tasks.md, Checking: "kmpResourcesCheck ... leaves a module with only Android res/ directories and no generated
    // file in them to the module's own checkKmpResources".
    @Test
    fun `kmpResourcesCheck leaves a Compose module with only Android res directories to the module check`() {
        setUp()
        project.settings(":ui", ":app", ":mixed", withFakePlugins = true, extra = "kmpResources { generateOnBuild = false }")
        project.write("mixed/build.gradle.kts", "plugins { id(\"org.jetbrains.compose\"); id(\"com.android.library\") }")
        project.write("mixed/src/main/res/drawable/icon.xml", "<vector/>")
        project.write(
            "kmp-resources.yml",
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            settings:
              composeResourcesOutput: build
            strings:
              save:
                modules: [":mixed"]
                values:
                  en: "Save"
            """,
        )
        project.build(":mixed:generateKmpResources")
        assertTrue(project.file("mixed/build/generated/kmpResources/commonMain/composeResources/values/strings.xml").isFile)

        project.build("kmpResourcesCheck", ":mixed:checkKmpResources")
    }

    // format.md: "needs Compose Multiplatform 1.7.0 or newer"; generation.md: "cannot be combined with your own
    // compose.resources.customDirectory".
    @Test
    fun `an older Compose and an own customDirectory are refused with a clear message`() {
        setUp()
        catalog()
        val old = project.buildAndFail(":ui:generateKmpResources", "-PfakeCompose.old=true")
        assertContains(old.output, "settings.composeResourcesOutput is 'build', which needs Compose Multiplatform 1.7.0 or newer")
        assertFalse(uiSource.exists())

        project.write(
            "ui/build.gradle.kts",
            """
            plugins { id("org.jetbrains.compose") }
            (extensions.getByName("compose") as ExtensionAware).extensions.configure<org.jetbrains.compose.ComposePlugin.ResourcesExtension>("resources") {
                customDirectory("commonMain", provider { layout.projectDirectory.dir("myResources") })
            }
            """,
        )
        val own = project.buildAndFail(":ui:generateKmpResources")
        assertContains(own.output, ":ui sets compose.resources.customDirectory(…) for commonMain")
        assertFalse("cannot check whether" in own.output, own.output)
        assertTrue(!uiBuild.exists())
    }

    // generation.md, Limits: "If a Compose version has no readable getter for the registered directories, the build
    // warns ... and goes on; an own customDirectory for the same source set is then replaced".
    @Test
    fun `a Compose without a readable directory getter warns and replaces an own customDirectory`() {
        setUp(
            """
            (extensions.getByName("compose") as ExtensionAware).extensions.configure<org.jetbrains.compose.ComposePlugin.NoGetterResourcesExtension>("resources") {
                customDirectory("commonMain", provider { layout.projectDirectory.dir("myResources") })
            }
            """,
        )
        project.write("ui/myResources/files/own.txt", "own")
        catalog()

        val result = project.build(":ui:convertXmlValueResourcesForCommonMain", "-PfakeCompose.noGetter=true")

        assertContains(result.output, "KMP Resources: cannot check whether :ui already sets compose.resources.customDirectory(…)")
        assertContains(result.output, "an own customDirectory call for the same source set is replaced")
        assertContains(result.output, "COMPOSE READS values/strings.xml")
        assertContains(result.output, "COMPOSE READS files/note.txt")
        assertFalse("COMPOSE READS files/own.txt" in result.output, result.output)
    }
}
