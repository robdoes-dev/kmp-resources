package dev.robdoes.kmpresources.gradle

import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property

/**
 * Configuration of the KMP Resources plugin, available as `kmpResources { … }` in `settings.gradle.kts`.
 *
 * ```kotlin
 * plugins {
 *     id("dev.robdoes.kmp-resources") version "<version>"
 * }
 *
 * kmpResources {
 *     catalogFile = file("kmp-resources.yml")   // default
 *     generateOnBuild = true                    // default
 * }
 * ```
 */
public interface KmpResourcesExtension {

    /** The base catalog file. Locale files (`<name>.<locale>.yml`) are expected next to it. */
    public val catalogFile: RegularFileProperty

    /** File name for newly created string resource files; existing files keep their name. Default `strings.xml`. */
    public val defaultFileName: Property<String>

    /**
     * Whether resource generation runs automatically before the Compose / Android resource tasks of a build.
     * Default `true`, so a fresh checkout (or CI) always builds from the catalog.
     */
    public val generateOnBuild: Property<Boolean>
}
