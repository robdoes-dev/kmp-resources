import org.jetbrains.changelog.Changelog
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("kmpres.kotlin-jvm")
    alias(libs.plugins.intelliJPlatform)
    alias(libs.plugins.changelog)
    alias(libs.plugins.qodana)
    alias(libs.plugins.pitest)
}

base.archivesName = "kmp-resources"

kotlin {
    compilerOptions {
        // Inherited interface methods (e.g. ToolWindowFactory) are called as JVM default methods instead of through
        // compatibility bridges in our classes; the bridges call deprecated platform methods and the verifier reports them.
        jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
        // IntelliJ 2026.3 is compiled with Kotlin 2.4, whose metadata the Kotlin 2.2 compiler of this build rejects. The
        // released plugin is compiled against platformVersion (2025.3); only the test run against the newest IDE (CI job
        // "IDE tests (IntelliJ 2026.3)", -PplatformVersion=2026.3.x) compiles against 2026.3 and skips the check.
        val (year, release) = providers.gradleProperty("platformVersion").get().split('.').map(String::toInt)
        if (year > 2026 || (year == 2026 && release >= 3)) {
            freeCompilerArgs.add("-Xskip-metadata-version-check")
        }
    }
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()

    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    // The IDE ships its own Kotlin stdlib; bundling another one would conflict.
    implementation(project(":core")) {
        exclude(group = "org.jetbrains.kotlin")
    }
    testImplementation(libs.junit)
    testImplementation(libs.opentest4j)
    testImplementation(kotlin("test"))

    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))

        bundledPlugins(providers.gradleProperty("platformBundledPlugins").map { it.split(',') })

        plugins(providers.gradleProperty("platformPlugins").map { it.split(',') })

        bundledModules(providers.gradleProperty("platformBundledModules").map { it.split(',') })

        testFramework(TestFrameworkType.Platform)
    }
}

intellijPlatform {
    // Keep the 1.x distribution name ("kmp-resources-<version>.zip") after moving into the ide-plugin module.
    projectName = "kmp-resources"

    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")


        val changelog = project.changelog
        changeNotes = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            with(changelog) {
                renderItem(
                    (getOrNull(pluginVersion) ?: getUnreleased())
                        .withHeader(false)
                        .withEmptySections(false),
                    Changelog.OutputType.HTML,
                )
            }.let { html ->
                // Repository-relative documentation links (docs/translation.md#import) lead nowhere on the
                // Marketplace page and in the IDE's plugin details; point them at the published site instead
                // (https://robdoes-dev.github.io/kmp-resources/translation/#import). Inline rather than a script
                // function: the configuration cache cannot serialize references to the build script.
                Regex("""href="docs/([^"#]+?)\.md(#[^"]*)?"""").replace(html) { match ->
                    val page = match.groupValues[1].removeSuffix("index")
                    val slash = if (page.isEmpty() || page.endsWith("/")) "" else "/"
                    "href=\"https://robdoes-dev.github.io/kmp-resources/$page$slash${match.groupValues[2]}\""
                }
            }
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
        }
    }

    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        channels = providers.gradleProperty("pluginVersion")
            .map { listOf(it.substringAfter('-', "").substringBefore('.').ifEmpty { "default" }) }
    }

    pluginVerification {
        // Plugin Verifier 1.411 cannot resolve the alias com.intellij.modules.xml in IntelliJ IDEA 2026.3: it reports
        // it as missing even for the IDE's own content module intellij.spellchecker.xml, although product-info.json
        // lists it and the bundled plugin com.intellij.xml declares it. It then reports our use of the XML PSI
        // (com.intellij.psi.xml.*, XmlElementVisitor, XmlFileType) as unresolved. The platform itself resolves the
        // alias (the ide-plugin tests pass against 2026.3.1), so only these XML class problems are ignored here;
        // remove the file once a verifier release resolves the alias.
        ignoredProblemsFile = layout.projectDirectory.file("verifier-ignored-problems.txt")
        ides {
            // recommended() follows new release lines automatically; the pinned list (pluginVerifierIdes in
            // gradle.properties) guarantees the oldest supported line and the newest release of every later line,
            // see docs/compatibility.md. Bump it when a new patch release comes out.
            recommended()
            providers.gradleProperty("pluginVerifierIdes").get().split(',').map(String::trim).forEach { version ->
                create(IntelliJPlatformType.IntellijIdea, version)
            }
        }
    }
}

changelog {
    path = rootProject.file("CHANGELOG.md").path
    groups.empty()
    repositoryUrl = providers.gradleProperty("pluginRepositoryUrl")
    versionPrefix = ""
}

kover {
    reports {
        total {
            xml {
                onCheck = true
            }
        }
    }
}

tasks {
    publishPlugin {
        dependsOn(patchChangelog)
    }
}

intellijPlatformTesting {
    runIde {
        register("runIdeForUiTests") {
            task {
                jvmArgumentProviders += CommandLineArgumentProvider {
                    listOf(
                        "-Drobot-server.port=8082",
                        "-Dide.mac.message.dialogs.as.sheets=false",
                        "-Djb.privacy.policy.text=<!--999.999-->",
                        "-Djb.consents.confirmation.enabled=false",
                    )
                }
            }

            plugins {
                robotServerPlugin()
            }
        }
    }
}

// The import adds the Gradle plugin in the same version as this IDE plugin. The version is written into a resource at
// build time, because the platform APIs that return a plugin's own descriptor are internal.
tasks.processResources {
    val pluginVersion = providers.gradleProperty("pluginVersion")
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("kmp-resources-version.properties") { expand("version" to pluginVersion.get()) }
}

/*
 * Mutation testing with PIT (`./gradlew :ide-plugin:pitest`, report in build/reports/pitest/), limited to the classes
 * with plain JUnit tests that do not start the IntelliJ platform. A full run over the platform tests is not reliable:
 * PIT starts a new test JVM (minion) after every timed-out mutant, each new JVM initialises the IntelliJ test
 * application again, which takes longer than PIT's per-mutant timeout, so the timeouts cascade (809 of them in 20
 * minutes against 2025.3.4, without finishing). Under PIT's test order KmpCatalogServiceTest used to fail without any
 * mutation, because it accepted the catalog state left by an earlier test in the shared light project; it now waits for
 * the state of its own catalog file (reproduced and fixed in 2.1.0-rc.4 with a fixed test order, not yet re-checked
 * in a full PIT run over the platform tests). The excluded classes (editor, dialogs, indexes, inspections, the catalog
 * service) stay covered by the regular platform tests. The thresholds are the reached scores rounded down to the next 5;
 * CI fails when a change lowers them.
 */
pitest {
    pitestVersion.set(libs.versions.pitest.get())
    targetClasses.set(
        listOf(
            "dev.robdoes.kmpresources.catalog.ExternalCatalogChanges*",
            "dev.robdoes.kmpresources.catalog.edit.AccessorUpdateQueue*",
            "dev.robdoes.kmpresources.catalog.edit.ManualEdits*",
            "dev.robdoes.kmpresources.catalog.importer.ImportLocales*",
            "dev.robdoes.kmpresources.catalog.importer.ImportReportSummary*",
            "dev.robdoes.kmpresources.catalog.importer.SettingsPluginScript*",
            "dev.robdoes.kmpresources.index.ResourceKeyNormalizer*",
        ),
    )
    targetTests.set(
        listOf(
            "dev.robdoes.kmpresources.catalog.ExternalCatalogChangesTest",
            "dev.robdoes.kmpresources.catalog.edit.AccessorUpdateQueueTest",
            "dev.robdoes.kmpresources.catalog.edit.ManualEditsTest",
            "dev.robdoes.kmpresources.catalog.importer.ImportLocalesTest",
            "dev.robdoes.kmpresources.catalog.importer.ImportReportSummaryTest",
            "dev.robdoes.kmpresources.catalog.importer.SettingsPluginScriptTest",
            "dev.robdoes.kmpresources.index.ResourceKeyNormalizerTest",
        ),
    )
    mutators.set(listOf("STRONGER"))
    // Kotlin's generated null checks (kotlin.jvm.internal.Intrinsics) are not behaviour of this code.
    avoidCallsTo.set(listOf("kotlin.jvm.internal"))
    threads.set(Runtime.getRuntime().availableProcessors())
    outputFormats.set(listOf("HTML", "XML"))
    timestampedReports.set(false)
    exportLineCoverage.set(true)
    // Reached: mutation score 59 %, line coverage 91 %.
    mutationThreshold.set(55)
    coverageThreshold.set(90)
}
