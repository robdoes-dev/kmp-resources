package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.gradle.internal.CatalogFiles
import dev.robdoes.kmpresources.gradle.internal.PlatformDetection
import dev.robdoes.kmpresources.gradle.internal.format
import dev.robdoes.kmpresources.gradle.internal.moduleProblems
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
import java.io.File

/**
 * Verifies one module against the catalog and fails on errors:
 * catalog problems that affect the module, generated files edited by hand, and generated files that are out of date.
 * Warnings (e.g. missing translations) are printed but do not fail the task.
 */
@UntrackedTask(because = "Reads source directories that are not declared as inputs")
public abstract class CheckKmpResourcesTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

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

    @TaskAction
    public fun check() {
        val module = ModulePath.parse(modulePath.get())
        val catalogFiles = CatalogFiles(catalogFile.get().asFile)
        if (!catalogFiles.exists()) return
        val catalog = when (val result = catalogFiles.parse()) {
            is CatalogParseResult.Success -> result.catalog
            is CatalogParseResult.Failure -> throw GradleException("KMP Resources catalog is invalid:\n${result.problems.format()}")
        }
        if (module !in catalog.modules) return

        val problems = moduleProblems(catalog, module, catalogFiles.layout, catalogFiles.fileNames).toMutableList()
        val moduleDirectory = moduleDir.get().asFile
        val resourcePlatform = platform.orNull ?: PlatformDetection.fromDisk(moduleDirectory)
        if (resourcePlatform != null) problems += fileProblems(catalog, module, moduleDirectory, resourcePlatform, catalogFiles)

        val warnings = problems.filter { it.severity == CatalogProblem.Severity.WARNING }
        if (warnings.isNotEmpty()) logger.warn("KMP Resources warnings for {}:\n{}", module, warnings.format())
        val errors = problems.filter { it.severity == CatalogProblem.Severity.ERROR }
        if (errors.isNotEmpty()) throw GradleException("KMP Resources found problems in $module:\n${errors.format()}")
    }

    /** Hand edits and stale files, detected by comparing the planned hashes with the markers on disk. */
    private fun fileProblems(
        catalog: dev.robdoes.kmpresources.core.model.Catalog,
        module: ModulePath,
        moduleDirectory: File,
        platform: ResourcePlatform,
        catalogFiles: CatalogFiles,
    ): List<CatalogProblem> = ResourceGenerator.plan(catalog, module, platform, PlatformDetection.sourceSetFromDisk(moduleDirectory, platform)).files.mapNotNull { planned ->
        val dir = File(moduleDirectory, planned.relativeDir)
        val generated = dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty()
            .firstOrNull { ResourceXml.readMarker(it.readText()) != null }
        val path = "$module/${planned.relativeDir}"
        when {
            generated == null -> CatalogProblem(catalogFiles.baseFile.name, null, "$path has not been generated yet; run 'syncKmpResources'", modules = listOf(module))
            else -> {
                val content = ResourceXml.read(generated.readText(), platform)
                when {
                    content.isModifiedSinceGeneration -> CatalogProblem(
                        generated.name, null, "$path/${generated.name} was edited by hand; move the change into the catalog", modules = listOf(module),
                    )
                    content.semanticHash != planned.hash -> CatalogProblem(
                        generated.name, null, "$path/${generated.name} is out of date; run 'syncKmpResources'", modules = listOf(module),
                    )
                    else -> null
                }
            }
        }
    }
}
