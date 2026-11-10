// Demo project for KMP Resources: several modules, shared strings, a name clash, plurals, arrays,
// partial translations and an ignored file. Uses the locally published plugin
// (run `./gradlew publishToMavenLocal` in the repository root first).
rootProject.name = "kmp-resources-demo"

pluginManagement {
    repositories {
        mavenLocal { mavenContent { includeGroupAndSubgroups("dev.robdoes") } }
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
    id("dev.robdoes.kmp-resources") version "0.1.0-SNAPSHOT"
}

include(":composeApp")
include(":core:designsystem")
include(":feature:timer")
include(":feature:settings")
include(":androidApp")
