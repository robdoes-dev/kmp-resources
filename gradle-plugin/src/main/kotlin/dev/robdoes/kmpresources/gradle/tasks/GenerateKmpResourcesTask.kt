package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.gradle.internal.CatalogFiles
import dev.robdoes.kmpresources.gradle.internal.IgnoreSupport
import dev.robdoes.kmpresources.gradle.internal.ModuleWriter
import dev.robdoes.kmpresources.gradle.internal.PlatformDetection
import dev.robdoes.kmpresources.gradle.internal.format
import dev.robdoes.kmpresources.gradle.internal.moduleProblems
import dev.robdoes.kmpresources.gradle.internal.unsupportedLocaleMessage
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
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Generates the string resource files of one module from the catalog.
 *
 * If the catalog cannot be read (invalid YAML, unknown fields, invalid locales, ...), the task fails and lists the
 * problems with file and line; no file is written. If only this module has unresolved problems (e.g. a name clash or
 * a generated file edited by hand), the module is skipped with a warning and its existing files stay as they are;
 * use `checkKmpResources` to turn such problems into build failures.
 */
@UntrackedTask(because = "Writes into source directories; files are only rewritten when their content changes")
public abstract class GenerateKmpResourcesTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** Gradle path of this module, e.g. `:feature:timer`. */
    @get:Input
    public abstract val modulePath: Property<String>

    /** The module's project directory. */
    @get:Internal
    public abstract val moduleDir: DirectoryProperty

    /** Platform detected from applied plugins; falls back to the directory layout when absent. */
    @get:Input
    @get:Optional
    public abstract val platform: Property<ResourcePlatform>

    /** Whether the module applies `com.android.kotlin.multiplatform.library` (Android resources in `androidMain`). */
    @get:Input
    public abstract val kmpAndroidLibrary: Property<Boolean>

    /** Overwrite generated files that were edited by hand (`-PkmpResources.overwriteModified=true`). */
    @get:Input
    public abstract val overwriteModified: Property<Boolean>

    /** Root directory of the build (location of `.kmpresourcesignore`). */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    /** Root of the backup directory (`build/kmpResources/backup`). */
    @get:Internal
    public abstract val backupRoot: DirectoryProperty

    @TaskAction
    public fun generate() {
        val module = ModulePath.parse(modulePath.get())
        val catalogFiles = CatalogFiles(catalogFile.get().asFile)
        if (!catalogFiles.exists()) {
            logger.info("KMP Resources: no catalog at {}, nothing to generate for {}", catalogFiles.baseFile, module)
            return
        }
        val catalog = when (val result = catalogFiles.parse()) {
            is CatalogParseResult.Success -> result.catalog
            is CatalogParseResult.Failure -> throw GradleException(
                "KMP Resources: the catalog ${catalogFiles.baseFile.path} cannot be read; nothing was generated for $module. " +
                    "Fix these problems:\n" + result.problems.joinToString("\n") { "  $it" },
            )
        }
        if (module !in catalog.modules) {
            logger.info("KMP Resources: {} is not referenced by the catalog", module)
            return
        }
        val moduleDirectory = moduleDir.get().asFile
        val resourcePlatform = platform.orNull ?: PlatformDetection.fromDisk(moduleDirectory) ?: run {
            logger.warn(
                "KMP Resources: {} is referenced by the catalog but uses neither Compose Multiplatform resources nor Android resources; skipped",
                module,
            )
            return
        }

        val errors = moduleProblems(catalog, module, catalogFiles.layout, catalogFiles.fileNames)
            .filter { it.severity == CatalogProblem.Severity.ERROR }
        if (errors.isNotEmpty()) {
            logger.warn(
                "KMP Resources: {} was not generated because of unresolved catalog problems (its current resources are kept):\n{}",
                module, errors.format(),
            )
            return
        }

        val plan = ResourceGenerator.plan(catalog, module, resourcePlatform, PlatformDetection.sourceSetFromDisk(moduleDirectory, resourcePlatform, kmpAndroidLibrary.get()))
        val backupDir = backupRoot.get().asFile.resolve(LocalDateTime.now().format(BACKUP_TIMESTAMP))
        val report = ModuleWriter(
            moduleDir = moduleDirectory,
            platform = resourcePlatform,
            catalogFileName = catalogFiles.baseFile.name,
            defaultFileName = catalog.settings.defaultFileName,
            backupDir = backupDir,
            overwriteModified = overwriteModified.get(),
            ignore = IgnoreSupport(rootDir.get().asFile),
        ).apply(plan)

        report.written.forEach { logger.lifecycle("KMP Resources: wrote {}{}", module.pathPrefix(), it) }
        report.deleted.forEach { logger.lifecycle("KMP Resources: deleted {}{} (no longer in the catalog)", module.pathPrefix(), it) }
        report.skipped.forEach { logger.warn("KMP Resources: {} skipped: {}", module, it) }
        if (report.hasChanges) logger.lifecycle("KMP Resources: backups of replaced files are in {}", backupDir)
        plan.unsupportedLocales.forEach { logger.warn("KMP Resources: {}: {}", module, unsupportedLocaleMessage(it, resourcePlatform)) }
    }

    private fun ModulePath.pathPrefix(): String = if (value == ":") "" else "$value/"

    private companion object {
        val BACKUP_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
