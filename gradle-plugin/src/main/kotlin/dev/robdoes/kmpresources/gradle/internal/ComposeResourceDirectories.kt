package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.gradle.tasks.GenerateKmpResourcesTask
import org.gradle.api.GradleException
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectCollection
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider

/**
 * Registers the build-directory output of `settings.composeResourcesOutput: build` with Compose Multiplatform.
 *
 * Uses `compose.resources.customDirectory(sourceSetName, directoryProvider)`, public API of the Compose Gradle plugin
 * since 1.7.0 (`ResourcesDSL.kt`, added in https://github.com/JetBrains/compose-multiplatform/pull/5016, first tag
 * v1.7.0-alpha01). The directory replaces `src/<sourceSet>/composeResources` for that source set. The provider is
 * derived from the `generateKmpResources` task provider, so every Compose task that reads the directory
 * (`convertXmlValueResourcesFor…`, `copyNonXmlValueResourcesFor…`) depends on generation, also with
 * `generateOnBuild = false`.
 *
 * The Compose plugin is not a compile dependency of this plugin, so its extension is called reflectively; the
 * signature uses only Gradle types.
 */
internal object ComposeResourceDirectories {

    /** First Compose Multiplatform Gradle plugin version with `compose.resources.customDirectory`. */
    const val FIRST_WITH_CUSTOM_DIRECTORY: String = "1.7.0"

    /**
     * Registers `<composeOutputRoot>/<sourceSet>/composeResources` for every Kotlin source set of [project]. Call after
     * the build script ran, so a `customDirectory` call in it is seen.
     *
     * @param composeVersion the module's Compose Gradle plugin version, if known (for the error message).
     * @throws GradleException if the Compose plugin has no `customDirectory` (older than 1.7.0) or the build script
     *   already registers its own directory, which the build output would replace. If the registered directories
     *   cannot be read (see [existingCustomDirectories]), it logs [cannotCheckWarning] and registers anyway.
     */
    fun register(project: Project, generate: TaskProvider<GenerateKmpResourcesTask>, composeVersion: String?) {
        val compose = project.extensions.findByName("compose") as? ExtensionAware ?: return
        val resources = compose.extensions.findByName("resources") ?: return
        val customDirectory = resources.javaClass.methods.firstOrNull {
            it.name == "customDirectory" && it.parameterTypes.contentEquals(arrayOf(String::class.java, Provider::class.java))
        } ?: throw GradleException(
            "KMP Resources: settings.composeResourcesOutput is 'build', which needs Compose Multiplatform $FIRST_WITH_CUSTOM_DIRECTORY or newer " +
                "(compose.resources.customDirectory), but ${project.path} uses ${composeVersion ?: "an older version"}. " +
                "Update Compose Multiplatform or remove composeResourcesOutput from the catalog settings.",
        )
        val existing = existingCustomDirectories(resources) ?: run {
            project.logger.warn(cannotCheckWarning(project.path, composeVersion))
            emptyMap<Any?, Any?>()
        }
        if (existing.isNotEmpty()) {
            throw GradleException(
                "KMP Resources: ${project.path} sets compose.resources.customDirectory(…) for ${existing.keys.joinToString()}. " +
                    "settings.composeResourcesOutput: build registers its own directory for every source set and cannot be combined with it; " +
                    "remove the customDirectory call or composeResourcesOutput from the catalog settings.",
            )
        }
        val kotlin = project.extensions.findByName("kotlin") ?: return
        @Suppress("UNCHECKED_CAST")
        val sourceSets = runCatching { kotlin.javaClass.getMethod("getSourceSets").invoke(kotlin) as NamedDomainObjectCollection<Any> }.getOrNull() ?: return
        sourceSets.configureEach { sourceSet ->
            val name = (sourceSet as Named).name
            val directory: Provider<Directory> = generate.map { task -> task.composeOutputRoot.get().dir("$name/composeResources") }
            customDirectory.invoke(resources, name, directory)
        }
    }

    /**
     * The directories already registered with `customDirectory`, read through the Compose plugin's Kotlin `internal`
     * getter (`getCustomResourceDirectories$compose` in 1.7.3 and 1.13.0; IntelliJ's Compose resources support reads
     * the same getter). `null` if the getter is missing, cannot be invoked or returns something else than a map, so
     * an own `customDirectory` cannot be detected.
     */
    fun existingCustomDirectories(resources: Any): Map<*, *>? {
        val getter = resources.javaClass.methods.firstOrNull { it.name.startsWith("getCustomResourceDirectories") && it.parameterCount == 0 }
            ?: return null
        return runCatching { getter.invoke(resources) as? Map<*, *> }.getOrNull()
    }

    /**
     * Warning for a Compose plugin whose registered directories cannot be read. Not an error: the module may well have
     * no own `customDirectory`, and failing would make the setting unusable with that Compose version.
     */
    fun cannotCheckWarning(projectPath: String, composeVersion: String?): String =
        "KMP Resources: cannot check whether $projectPath already sets compose.resources.customDirectory(…): " +
            "Compose Multiplatform ${composeVersion ?: "(unknown version)"} has no readable getCustomResourceDirectories. " +
            "settings.composeResourcesOutput: build registers its own directory for every source set; " +
            "an own customDirectory call for the same source set is replaced and its resources are not packaged. " +
            "Remove such a call, or remove composeResourcesOutput from the catalog settings."
}
