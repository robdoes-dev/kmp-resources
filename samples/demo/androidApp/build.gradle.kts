plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "demo.android"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    defaultConfig {
        applicationId = "demo.android"
        minSdk = libs.versions.android.min.sdk.get().toInt()
    }
}

kotlin { jvmToolchain(21) }
