import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

/*
 * Shared core of KMP Resources: YAML catalog model, parser/writer, XML renderer, importer and validator.
 * Pure Kotlin/JVM without IntelliJ Platform or Gradle dependencies, consumed by both plugins.
 */
plugins {
    id("kmpres.kotlin-library")
    `maven-publish`
}

group = "dev.robdoes.kmpresources"
version = providers.gradleProperty("libraryVersion").get()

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
