package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.gradle.internal.CatalogService
import dev.robdoes.kmpresources.gradle.internal.ComposeVersionInfo
import dev.robdoes.kmpresources.gradle.internal.IgnoreSupport
import dev.robdoes.kmpresources.gradle.internal.ModuleChecker
import dev.robdoes.kmpresources.gradle.internal.PlatformDetection
import dev.robdoes.kmpresources.gradle.internal.format
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask

/**
 * Verifies one module against the catalog (hooked into the module's `check`).
 *
 * Fails on errors that concern this module: invalid format arguments, generated files edited by hand or out of
 * date, and similar. Warnings such as name clashes or missing translations are printed but do not fail the task.
 * Catalog-wide hints (e.g. the split recommendation) are only reported by `kmpResourcesCheck`.
 */
@UntrackedTask(because = "Reads source directories that are not declared as inputs")
public abstract class CheckKmpResourcesTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** Shared service that parses and validates the catalog once per build. */
    @get:Internal
    public abstract val catalogService: Property<CatalogService>

    /** Gradle path of this module. */
    @get:Input
    public abstract val modulePath: Property<String>

    /** The module's project directory. */
    @get:Internal
    public abstract val moduleDir: DirectoryProperty

    /** Platform detected from applied plugins; falls back to the directory layout when absent. */
    @get:Input
    @get:Optional
    public abstract val platform: Property<ResourcePlatform>

    /** Version of the module's Compose Multiplatform Gradle plugin, if applied and detectable (see `generateKmpResources`). */
    @get:Input
    @get:Optional
    public abstract val composeVersion: Property<String>

    /** Root directory of the build (location of `.kmpresourcesignore`). */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    @TaskAction
    public fun check() {
        val module = ModulePath.parse(modulePath.get())
        val loaded = catalogService.get().load(catalogFile.get().asFile) ?: return
        val catalog = loaded.catalog ?: throw GradleException("KMP Resources catalog is invalid:\n${loaded.readProblems.format()}")
        if (module !in catalog.modules) return

        val directory = moduleDir.get().asFile
        val problems = ModuleChecker(catalog, loaded.files, IgnoreSupport(rootDir.get().asFile), loaded.validation)
            .moduleProblems(module, directory, platform.orNull ?: PlatformDetection.fromDisk(directory), ComposeVersionInfo.Known(composeVersion.orNull))
        val warnings = problems.filter { it.severity == CatalogProblem.Severity.WARNING }
        if (warnings.isNotEmpty()) logger.warn("KMP Resources warnings for {}:\n{}", module, warnings.format())
        val errors = problems.filter { it.severity == CatalogProblem.Severity.ERROR }
        if (errors.isNotEmpty()) throw GradleException("KMP Resources found problems in $module:\n${errors.format()}")
    }
}
