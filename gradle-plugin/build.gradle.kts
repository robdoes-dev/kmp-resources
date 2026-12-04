import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

/*
 * KMP Resources Gradle plugin: generates Android / Compose Multiplatform string resources
 * from the central YAML catalog.
 */
plugins {
    id("kmpres.kotlin-library")
    `java-gradle-plugin`
    `maven-publish`
}

group = "dev.robdoes.kmpresources"
version = providers.gradleProperty("libraryVersion").get()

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

dependencies {
    implementation(project(":core"))
    testImplementation(gradleTestKit())
}

gradlePlugin {
    website = "https://github.com/robdoes-dev/kmp-resources"
    vcsUrl = "https://github.com/robdoes-dev/kmp-resources"
    plugins {
        register("kmpResources") {
            id = "dev.robdoes.kmp-resources"
            implementationClass = "dev.robdoes.kmpresources.gradle.KmpResourcesSettingsPlugin"
            displayName = "KMP Resources"
            description = "Generates Android and Compose Multiplatform string resources for many modules from one central YAML catalog."
            tags = listOf("kotlin-multiplatform", "compose-multiplatform", "android", "resources", "i18n", "localization")
        }
    }
}
