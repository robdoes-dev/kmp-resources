// Demo project for KMP Resources: several modules, shared strings, a name clash, plurals, arrays,
// partial translations and an ignored file. Uses the locally published plugin
// (run `./gradlew publishToMavenLocal` in the repository root first).
rootProject.name = "kmp-resources-demo"

pluginManagement {
    repositories {
        mavenLocal { mavenContent { includeGroupAndSubgroups("dev.rob-does") } }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("dev.rob-does.kmp-resources") version "2.1.0-rc.3"
}

include(":composeApp")
include(":core:designsystem")
include(":feature:timer")
include(":feature:settings")
include(":androidApp")
// Test-only module: verifies the Compose resources runtime behaviour KMP Resources relies on (jvmTest).
include(":composeRuntimeCheck")
