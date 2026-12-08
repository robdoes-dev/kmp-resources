package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.gradle.internal.CatalogService
import dev.robdoes.kmpresources.gradle.internal.IgnoreSupport
import dev.robdoes.kmpresources.gradle.internal.ModuleChecker
import dev.robdoes.kmpresources.gradle.internal.PlatformDetection
import dev.robdoes.kmpresources.gradle.internal.format
import dev.robdoes.kmpresources.gradle.internal.moduleXmlFiles
import dev.robdoes.kmpresources.gradle.internal.render
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.File

/**
 * `kmpResourcesCheck`: checks the catalog and all modules in one run and prints a single report, grouped by
 * module, with catalog-wide hints listed once. Fails at the end if any error was found, so all problems are
 * visible at once instead of stopping at the first module.
 */
@UntrackedTask(because = "Reads source directories of all modules")
public abstract class CheckAllKmpResourcesTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** Shared service that parses and validates the catalog once per build. */
    @get:Internal
    public abstract val catalogService: Property<CatalogService>

    /** All modules of the build: Gradle path → project directory. */
    @get:Input
    public abstract val modules: MapProperty<String, String>

    /** Root directory of the build (location of `.kmpresourcesignore`). */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    @TaskAction
    public fun checkAll() {
        val baseFile = catalogFile.get().asFile
        val loaded = catalogService.get().load(baseFile) ?: run {
            logger.lifecycle("KMP Resources: no catalog at {} (run kmpResourcesImport to create one)", baseFile)
            return
        }
        val catalog = loaded.catalog ?: throw GradleException("KMP Resources catalog is invalid:\n${loaded.readProblems.format()}")
        val moduleDirs = modules.get().entries.associate { (path, dir) -> ModulePath.parse(path) to File(dir) }
        val composeToBuild = catalog.settings.composeResourcesOutput == ComposeResourcesOutput.BUILD
        val result = ModuleChecker(catalog, loaded.files, IgnoreSupport(rootDir.get().asFile), loaded.validation).checkAll(moduleDirs) { _, dir ->
            val platform = PlatformDetection.fromDisk(dir)
            // This task cannot see the modules' plugins. With composeResourcesOutput: build, a Compose module may keep
            // no composeResources directory in src/ at all, so an Android res/ directory without any generated file
            // may belong to a Compose module: its files are left to the module's own checkKmpResources.
            if (composeToBuild && platform == ResourcePlatform.ANDROID && !ModuleSync.hasGeneratedFiles(moduleXmlFiles(dir, platform, ignore = null))) null else platform
        }
        val report = result.render()
        if (result.hasErrors) throw GradleException(report)
        logger.lifecycle(report)
    }
}
