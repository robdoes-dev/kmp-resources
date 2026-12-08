plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "compat.android"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    defaultConfig {
        applicationId = "compat.android"
        minSdk = libs.versions.android.min.sdk.get().toInt()
    }
}
