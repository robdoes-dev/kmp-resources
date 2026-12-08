import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

/*
 * Shared core of KMP Resources: YAML catalog model, parser/writer, XML renderer, importer and validator.
 * Pure Kotlin/JVM without IntelliJ Platform or Gradle dependencies, consumed by both plugins.
 */
plugins {
    id("kmpres.kotlin-library")
    `maven-publish`
    alias(libs.plugins.pitest)
}

group = "dev.rob-does.kmpresources"
version = providers.gradleProperty("pluginVersion").get()

java {
    withSourcesJar()
}

publishing {
    publications {
        register<MavenPublication>("maven") {
            artifactId = "kmp-resources-core"
            from(components["java"])
        }
    }
}

kotlin {
    compilerOptions {
        // Also runs inside Gradle 8.8+ (embedded Kotlin 1.9); do not use newer stdlib APIs.
        apiVersion.set(KotlinVersion.KOTLIN_1_9)
    }
}

dependencies {
    implementation(libs.snakeyaml.engine)
}

/*
 * Mutation testing with PIT (`./gradlew :core:pitest`, report in build/reports/pitest/).
 * Runs the unit tests only: the real-tool compatibility tests (aapt2, translate-toolkit) skip without their tools
 * and the load test only measures time, so neither can kill a mutant. The thresholds are the reached scores
 * rounded down to the next 5; CI fails when a change lowers them.
 */
pitest {
    pitestVersion.set(libs.versions.pitest.get())
    junit5PluginVersion.set(libs.versions.pitestJunit5Plugin.get())
    targetClasses.set(listOf("dev.robdoes.kmpresources.core.*"))
    excludedTestClasses.set(
        listOf(
            "dev.robdoes.kmpresources.core.generate.Aapt2CompatibilityTest",
            "dev.robdoes.kmpresources.core.xliff.TranslateToolkitCompatibilityTest",
            "dev.robdoes.kmpresources.core.LargeCatalogPerformanceTest",
        ),
    )
    mutators.set(listOf("STRONGER"))
    // Kotlin's generated null checks (kotlin.jvm.internal.Intrinsics) are not behaviour of this code.
    avoidCallsTo.set(listOf("kotlin.jvm.internal"))
    threads.set(Runtime.getRuntime().availableProcessors())
    outputFormats.set(listOf("HTML", "XML"))
    timestampedReports.set(false)
    exportLineCoverage.set(true)
    // Reached: mutation score 87 %, line coverage 99 %.
    mutationThreshold.set(85)
    coverageThreshold.set(95)
}
