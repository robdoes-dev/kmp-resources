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

    /**
     * Plugin id of the Android Gradle Plugin for Kotlin Multiplatform libraries. Its Android resources live in
     * `src/androidMain/res`; there is no `main` source set.
     */
    const val KMP_ANDROID_LIBRARY_PLUGIN: String = "com.android.kotlin.multiplatform.library"

    /** Plugin ids of the Android Gradle Plugin that support `res/` directories. */
    val ANDROID_PLUGINS: List<String> =
        listOf("com.android.application", "com.android.library", "com.android.dynamic-feature", KMP_ANDROID_LIBRARY_PLUGIN)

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

    /**
     * The source set a module keeps its resources in: the one whose `values*` directories contain the most XML files.
     * Without existing files, Kotlin Multiplatform modules use `androidMain` for Android resources: always when
     * [kmpAndroidLibrary] is set, otherwise when an `androidMain` directory exists and `main` does not. In all other
     * cases the platform default (`commonMain` / `main`) applies.
     *
     * @param kmpAndroidLibrary whether the module applies [KMP_ANDROID_LIBRARY_PLUGIN].
     */
    fun sourceSetFromDisk(moduleDir: File, platform: ResourcePlatform, kmpAndroidLibrary: Boolean = false): String {
        val sourceSets = File(moduleDir, "src").listFiles { file -> file.isDirectory }.orEmpty()
        val counts = sourceSets.associate { sourceSet ->
            val resDir = File(sourceSet, platform.resourceDirName)
            sourceSet.name to resDir.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty()
                .sumOf { values -> values.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().size }
        }.filterValues { it > 0 }
        counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.let { return it.key }
        val names = sourceSets.map { it.name }.toSet()
        val androidMain = kmpAndroidLibrary || ("androidMain" in names && "main" !in names)
        return if (platform == ResourcePlatform.ANDROID && androidMain) "androidMain" else platform.defaultSourceSet
    }
}
