// Compatibility test project for KMP Resources, used by tools/compat/run_project.py and the nightly
// compatibility workflow (.github/workflows/compat-nightly.yml). The runner copies it to
// build/compat-project/<name>/, adds a Gradle wrapper and patches the versions in gradle/libs.versions.toml and the
// plugin version below (the plugin comes from mavenLocal: ./gradlew publishToMavenLocal in the repository root).
rootProject.name = "kmp-resources-compat"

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
        mavenLocal { mavenContent { includeGroupAndSubgroups("dev.rob-does") } }
        google()
        mavenCentral()
    }
}

plugins {
    id("dev.rob-does.kmp-resources") version "PLUGIN_VERSION"
}

// Android application without Kotlin code: assembleDebug runs the real AGP/AAPT2 resource pipeline.
include(":androidApp")
// Kotlin Multiplatform module with Compose Multiplatform resources (JVM target only, no Android SDK needed).
include(":shared")
