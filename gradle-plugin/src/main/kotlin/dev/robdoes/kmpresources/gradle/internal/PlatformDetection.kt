package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ModuleSync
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
     * Class generated into the Compose Multiplatform Gradle plugin jar. Its `public static final String` field
     * [COMPOSE_VERSION_FIELD] holds the plugin version; checked with `javap` in the published
     * `org.jetbrains.compose:compose-gradle-plugin` jars 1.7.3 and 1.13.0.
     */
    const val COMPOSE_BUILD_CONFIG: String = "org.jetbrains.compose.ComposeBuildConfig"

    /** Field of [COMPOSE_BUILD_CONFIG] with the Compose Multiplatform Gradle plugin version. */
    const val COMPOSE_VERSION_FIELD: String = "composeGradlePluginVersion"

    /**
     * Plugin id of the Android Gradle Plugin for Kotlin Multiplatform libraries. Its Android resources live in
     * `src/androidMain/res`; there is no `main` source set.
     */
    const val KMP_ANDROID_LIBRARY_PLUGIN: String = "com.android.kotlin.multiplatform.library"

    /** Plugin ids of the Android Gradle Plugin that support `res/` directories. */
    val ANDROID_PLUGINS: List<String> =
        listOf("com.android.application", "com.android.library", "com.android.dynamic-feature", KMP_ANDROID_LIBRARY_PLUGIN)

    /** `compose-gradle-plugin-1.12.0.jar` → `1.12.0`; fallback when [COMPOSE_BUILD_CONFIG] is missing. */
    private val COMPOSE_JAR = Regex("""compose-gradle-plugin-(\d[^/]*)\.jar$""")

    /**
     * The version of the Compose Multiplatform Gradle plugin whose plugin class is [pluginClass], or `null` if it
     * cannot be determined. Reads [COMPOSE_BUILD_CONFIG] through the plugin's class loader and falls back to the jar
     * file name. Called at configuration time; the result is a plain string the configuration cache stores.
     */
    fun composeVersion(pluginClass: Class<*>): String? {
        val fromBuildConfig = runCatching {
            Class.forName(COMPOSE_BUILD_CONFIG, false, pluginClass.classLoader).getField(COMPOSE_VERSION_FIELD).get(null) as? String
        }.getOrNull()
        if (!fromBuildConfig.isNullOrBlank()) return fromBuildConfig
        val location = runCatching { pluginClass.protectionDomain?.codeSource?.location?.path }.getOrNull() ?: return null
        return COMPOSE_JAR.find(location)?.groupValues?.get(1)
    }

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
     * The source set a module keeps its resources in. The rule is core's [ModuleSync.chooseSourceSet] (shared with the
     * IDE), fed with the directories on disk.
     *
     * @param kmpAndroidLibrary whether the module applies [KMP_ANDROID_LIBRARY_PLUGIN].
     * @param buildOutput the module's build-directory output with `settings.composeResourcesOutput: build`; its
     *   generated files count like files in `src/`, so the choice stays the same when the files move there.
     */
    fun sourceSetFromDisk(moduleDir: File, platform: ResourcePlatform, kmpAndroidLibrary: Boolean = false, buildOutput: ComposeBuildOutput? = null): String {
        val sourceSets = File(moduleDir, "src").listFiles { file -> file.isDirectory }.orEmpty()
        if (buildOutput != null) {
            val counts = buildOutput.xmlFileCounts()
            return ModuleSync.chooseSourceSet(platform, (sourceSets.map { it.name } + counts.keys).distinct(), counts, kmpAndroidLibrary)
        }
        val counts = sourceSets.associate { sourceSet ->
            val resDir = File(sourceSet, platform.resourceDirName)
            sourceSet.name to resDir.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty()
                .sumOf { values -> values.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().size }
        }
        return ModuleSync.chooseSourceSet(platform, sourceSets.map { it.name }, counts, kmpAndroidLibrary)
    }
}
