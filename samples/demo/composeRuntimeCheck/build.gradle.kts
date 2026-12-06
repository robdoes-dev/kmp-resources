// Test-only module: checks how the real Compose Multiplatform resources runtime resolves and formats strings,
// so the assumptions KMP Resources makes about Compose (locale fallback, placeholder handling) are verified
// against the library itself. It is not referenced by kmp-resources.yml; its XML files are small hand-written
// fixtures in the shape the generator writes. Run: ./gradlew :composeRuntimeCheck:jvmTest
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(21)
    jvm()
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.resources)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            // Real generated output of the demo (values/ and values-de/ written by KMP Resources).
            implementation(project(":core:designsystem"))
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "demo.runtimecheck.res"
}

tasks.withType<Test>().configureEach {
    // No window system needed; the desktop environment then also uses the default (mdpi) density.
    systemProperty("java.awt.headless", "true")
}
