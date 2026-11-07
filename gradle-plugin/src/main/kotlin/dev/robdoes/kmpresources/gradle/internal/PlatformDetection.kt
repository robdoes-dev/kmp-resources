package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.io.File

/**
 * Plugin ids that indicate a resource platform. Compose wins when both are present, because Kotlin Multiplatform
 * modules with an Android target usually keep their strings in `composeResources`.
 */
internal object PlatformDetection {

    /** Plugin id of Compose Multiplatform, which provides `composeResources`. */
    const val COMPOSE_PLUGIN: String = "org.jetbrains.compose"

    /** Plugin ids of the Android Gradle Plugin that support `res/` directories. */
    val ANDROID_PLUGINS: List<String> = listOf("com.android.application", "com.android.library", "com.android.dynamic-feature")

    /**
     * Fallback when no known plugin is applied (e.g. custom convention plugins applied later, or tests): looks for
     * existing resource directories on disk.
     */
    fun fromDisk(moduleDir: File): ResourcePlatform? {
        val src = File(moduleDir, "src")
        val sourceSets = src.listFiles { file -> file.isDirectory }.orEmpty()
        return when {
            sourceSets.any { File(it, ResourcePlatform.COMPOSE.resourceDirName).isDirectory } -> ResourcePlatform.COMPOSE
            sourceSets.any { File(it, ResourcePlatform.ANDROID.resourceDirName).isDirectory } -> ResourcePlatform.ANDROID
            else -> null
        }
    }
}
