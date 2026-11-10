plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(21)
    jvm()
    sourceSets {
        jvmMain.dependencies {
            implementation(compose.desktop.currentOs)
        }
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.resources)
            implementation(project(":core:designsystem"))
            implementation(project(":feature:timer"))
            implementation(project(":feature:settings"))
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "demo.app.res"
}

compose.desktop {
    application { mainClass = "demo.app.MainKt" }
}
