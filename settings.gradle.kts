rootProject.name = "kmp-resources"

pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(
    ":core",
    ":gradle-plugin",
    ":ide-plugin",
    ":screenshot-driver",
)

// Development-only IDE plugin that takes the documentation screenshots (tools/screenshots/run.sh).
project(":screenshot-driver").projectDir = file("tools/screenshots/driver")
