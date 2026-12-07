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

// :core is not published on its own: its classes go into the plugin jar, its own dependencies become plugin dependencies.
val embedded: Configuration by configurations.creating { isTransitive = false }

dependencies {
    embedded(project(":core"))
    compileOnly(project(":core"))
    implementation(libs.snakeyaml.engine)
    testImplementation(project(":core"))
    testImplementation(gradleTestKit())
}

tasks.jar {
    from({ embedded.map { zipTree(it) } })
}

tasks.named<Jar>("sourcesJar") {
    from(project(":core").layout.projectDirectory.dir("src/main/kotlin"))
}

// TestKit loads the plugin from this classpath; without :core the functional tests could not find its classes.
tasks.pluginUnderTestMetadata {
    pluginClasspath.from(embedded)
}

// The load test (KmpResourcesLoadTest, JUnit tag "load") takes minutes; it runs only in its own task.
tasks.test {
    useJUnitPlatform { excludeTags("load") }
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
