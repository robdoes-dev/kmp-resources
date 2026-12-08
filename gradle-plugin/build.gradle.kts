import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

/*
 * KMP Resources Gradle plugin: generates Android / Compose Multiplatform string resources
 * from the central YAML catalog.
 */
plugins {
    id("kmpres.kotlin-library")
    `java-gradle-plugin`
    `maven-publish`
    alias(libs.plugins.pluginPublish)
    alias(libs.plugins.shadow)
    alias(libs.plugins.pitest)
}

group = "dev.rob-does.kmpresources"
version = providers.gradleProperty("pluginVersion").get()

java {
    withSourcesJar()
}

// java-gradle-plugin creates the "pluginMaven" publication; give it a descriptive artifact id.
publishing {
    publications.withType<MavenPublication>().matching { it.name == "pluginMaven" }.configureEach {
        artifactId = "kmp-resources-gradle-plugin"
    }
}

kotlin {
    compilerOptions {
        // Gradle 8.8+ embeds Kotlin 1.9; plugins must not use newer stdlib APIs.
        apiVersion.set(KotlinVersion.KOTLIN_1_9)
    }
}

/*
 * The plugin is a settings plugin: its runtime dependencies land on the settings classpath of the user's build, next
 * to every other settings plugin there. The published jar is therefore the shadow jar (com.gradleup.shadow): it bundles
 * :core and snakeyaml-engine and relocates snakeyaml-engine to dev.robdoes.kmpresources.shaded.snakeyaml, so another
 * plugin's snakeyaml-engine version can neither replace ours nor be replaced by it. com.gradle.plugin-publish (1.0+)
 * publishes the shadow jar instead of the plain jar when Shadow is applied. Only the Kotlin standard library stays an
 * external dependency (Gradle provides it at runtime anyway). :core keeps its own unshaded Maven publication; the IDE
 * plugin depends on project(":core") and is not affected.
 */
dependencies {
    implementation(project(":core"))
    implementation(libs.snakeyaml.engine)
    // Declared in the published POM / module metadata and kept out of the shadow jar.
    shadow(kotlin("stdlib"))
    testImplementation(gradleTestKit())
}

/** Package that snakeyaml-engine is moved to inside the published plugin jar. */
val shadedSnakeyamlPackage = "dev.robdoes.kmpresources.shaded.snakeyaml"

tasks.shadowJar {
    // plugin-publish requires the shadow jar to replace the plain jar, so it must not carry a classifier.
    archiveClassifier.set("")
    relocate("org.snakeyaml", shadedSnakeyamlPackage)
    dependencies {
        exclude(dependency("org.jetbrains.kotlin:.*"))
        exclude(dependency("org.jetbrains:annotations:.*"))
    }
}

// The plain jar would have the same file name as the shadow jar; keep it apart so the two tasks never overwrite each other.
tasks.jar {
    archiveClassifier.set("plain")
}

tasks.named<Jar>("sourcesJar") {
    from(project(":core").layout.projectDirectory.dir("src/main/kotlin"))
}

// TestKit loads the plugin from this classpath: the functional tests run against the shaded jar users get.
tasks.pluginUnderTestMetadata {
    pluginClasspath.setFrom(tasks.shadowJar)
}

/*
 * Guards the shading: fails when the shadow jar contains an unrelocated org/snakeyaml class or when the generated POM
 * or Gradle module metadata of the plugin publication still declares snakeyaml-engine. Runs as part of `check`.
 */
val verifyShadedJar by tasks.registering {
    description = "Fails if snakeyaml-engine is unrelocated in the plugin jar or declared in its POM / module metadata."
    group = "verification"
    val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
    val pomFile = layout.buildDirectory.file("publications/pluginMaven/pom-default.xml")
    val moduleFile = layout.buildDirectory.file("publications/pluginMaven/module.json")
    dependsOn(tasks.shadowJar, "generatePomFileForPluginMavenPublication", "generateMetadataFileForPluginMavenPublication")
    inputs.file(jarFile)
    inputs.file(pomFile)
    inputs.file(moduleFile)
    val shadedPath = shadedSnakeyamlPackage.replace('.', '/') + "/"
    doLast {
        val zip = ZipFile(jarFile.get().asFile)
        // Class files whose constant pool still names org/snakeyaml: a relocation that moved the classes but left references.
        val unrelocatedReferences = mutableListOf<String>()
        val entries: List<String> = try {
            zip.entries().toList().map { entry ->
                if (entry.name.endsWith(".class")) {
                    val bytes = zip.getInputStream(entry).use { stream -> stream.readBytes() }
                    if ("org/snakeyaml" in String(bytes, Charsets.ISO_8859_1)) unrelocatedReferences += entry.name
                }
                entry.name
            }
        } finally {
            zip.close()
        }
        check(unrelocatedReferences.isEmpty()) {
            "Classes in the plugin jar still reference org/snakeyaml: ${unrelocatedReferences.take(5)}"
        }
        val unrelocated = entries.filter { it.startsWith("org/snakeyaml/") || it.contains("/org/snakeyaml/") }
        check(unrelocated.isEmpty()) { "Unrelocated snakeyaml-engine classes in the plugin jar: ${unrelocated.take(5)}" }
        check(entries.any { it.startsWith(shadedPath) }) { "Relocated snakeyaml-engine ($shadedPath) missing from the plugin jar" }
        check(entries.any { it.startsWith("dev/robdoes/kmpresources/core/") }) { ":core classes missing from the plugin jar" }
        listOf(pomFile.get().asFile, moduleFile.get().asFile).forEach { file ->
            check("snakeyaml" !in file.readText()) { "${file.name} of the plugin publication still declares snakeyaml-engine" }
        }
    }
}

tasks.check {
    dependsOn(verifyShadedJar)
}

/*
 * Mutation testing with PIT (`./gradlew :gradle-plugin:pitest`, report in build/reports/pitest/).
 * Runs the plain unit tests in the internal package only. The TestKit tests cannot kill a mutant: PIT changes the
 * classes inside the test JVM, but a TestKit build runs in a separate Gradle daemon that loads the unchanged plugin jar
 * from the plugin-under-test classpath. They would only add minutes to PIT's coverage run. The thresholds are the
 * reached scores rounded down to the next 5; CI fails when a change lowers them.
 */
pitest {
    pitestVersion.set(libs.versions.pitest.get())
    junit5PluginVersion.set(libs.versions.pitestJunit5Plugin.get())
    targetClasses.set(listOf("dev.robdoes.kmpresources.gradle.*"))
    targetTests.set(listOf("dev.robdoes.kmpresources.gradle.internal.*"))
    mutators.set(listOf("STRONGER"))
    // Kotlin's generated null checks (kotlin.jvm.internal.Intrinsics) are not behaviour of this code.
    avoidCallsTo.set(listOf("kotlin.jvm.internal"))
    threads.set(Runtime.getRuntime().availableProcessors())
    outputFormats.set(listOf("HTML", "XML"))
    timestampedReports.set(false)
    exportLineCoverage.set(true)
    // Reached: test strength 56 % (killed / covered mutants), line coverage 12 %, mutation score 4 %. Most of the plugin
    // (task actions, settings wiring, platform detection) is covered only by the TestKit tests, which PIT cannot use, so
    // the mutation score is no useful gate here; test strength guards the unit-tested classes instead.
    testStrengthThreshold.set(55)
    coverageThreshold.set(10)
}

// The load test (KmpResourcesLoadTest, JUnit tag "load") takes minutes; it runs only in its own task.
tasks.test {
    useJUnitPlatform { excludeTags("load", "compose") }
    // DocsVersionTest compares these files with pluginVersion; as inputs they rerun the test when only they change.
    val repositoryRoot = isolated.rootProject.projectDirectory
    inputs.files(
        repositoryRoot.file("gradle.properties"),
        repositoryRoot.file("README.md"),
        repositoryRoot.file("docs/getting-started.md"),
        repositoryRoot.file("samples/demo/settings.gradle.kts"),
    ).withPropertyName("versionedDocs").withPathSensitivity(PathSensitivity.RELATIVE)
}

// Tests with the real Kotlin Multiplatform and Compose Multiplatform plugins (JUnit tag "compose"): they download both
// on the first run, so they run only in their own task.
val composeTest by tasks.registering(Test::class) {
    description = "Runs the TestKit tests that build with the real Compose Multiplatform Gradle plugin and resources runtime."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("compose") }
    shouldRunAfter(tasks.test)
}

val loadTest by tasks.registering(Test::class) {
    description = "Runs the TestKit load test (300 modules, ~5,000 catalog entries) and prints its timings."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("load") }
    testLogging { showStandardStreams = true }
    shouldRunAfter(tasks.test)
}

gradlePlugin {
    website = "https://github.com/robdoes-dev/kmp-resources"
    vcsUrl = "https://github.com/robdoes-dev/kmp-resources"
    plugins {
        register("kmpResources") {
            id = "dev.rob-does.kmp-resources"
            implementationClass = "dev.robdoes.kmpresources.gradle.KmpResourcesSettingsPlugin"
            displayName = "KMP Resources"
            description = "Generates Android and Compose Multiplatform string resources for many modules from one central YAML catalog."
            tags = listOf("kotlin-multiplatform", "compose-multiplatform", "android", "resources", "i18n", "localization")
        }
    }
}
