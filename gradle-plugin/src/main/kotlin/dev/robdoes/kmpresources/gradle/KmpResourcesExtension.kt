package dev.robdoes.kmpresources.gradle

import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property

/**
 * Configuration of the KMP Resources plugin, available as `kmpResources { … }` in `settings.gradle.kts`.
 *
 * Only build-related options live here. Team settings that the IDE needs as well (layout, split threshold, file name
 * for new resource files) are part of the catalog's `settings:` block.
 *
 * ```kotlin
 * plugins {
 *     id("dev.rob-does.kmp-resources") version "<version>"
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

    /**
     * Whether resource generation runs automatically before the Compose / Android resource tasks of a build.
     * Default `true`, so a fresh checkout (or CI) always builds from the catalog.
     */
    public val generateOnBuild: Property<Boolean>
}
