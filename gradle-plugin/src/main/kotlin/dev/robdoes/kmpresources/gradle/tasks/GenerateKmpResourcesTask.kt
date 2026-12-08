package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.generate.ComposeVersions
import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.gradle.internal.CatalogService
import dev.robdoes.kmpresources.gradle.internal.ComposeBuildOutput
import dev.robdoes.kmpresources.gradle.internal.IgnoreSupport
import dev.robdoes.kmpresources.gradle.internal.ModuleWriter
import dev.robdoes.kmpresources.gradle.internal.PlatformDetection
import dev.robdoes.kmpresources.gradle.internal.format
import dev.robdoes.kmpresources.gradle.internal.moduleProblems
import dev.robdoes.kmpresources.gradle.internal.moduleXmlFiles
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

    /** Shared service that parses and validates the catalog once per build. */
    @get:Internal
    public abstract val catalogService: Property<CatalogService>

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

    /**
     * Version of the module's Compose Multiplatform Gradle plugin, if applied and detectable. Below 1.12.0, locales
     * that need a BCP 47 `values-b+…` folder are skipped; absent means "assume current Compose".
     */
    @get:Input
    @get:Optional
    public abstract val composeVersion: Property<String>

    /** Overwrite generated files that were edited by hand (`-PkmpResources.overwriteModified=true`). */
    @get:Input
    public abstract val overwriteModified: Property<Boolean>

    /** Root directory of the build (location of `.kmpresourcesignore`). */
    @get:Internal
    public abstract val rootDir: DirectoryProperty

    /** Root of the backup directory (`build/kmpResources/backup`). */
    @get:Internal
    public abstract val backupRoot: DirectoryProperty

    /**
     * Output root for a Compose Multiplatform module with `settings.composeResourcesOutput: build`
     * (`build/generated/kmpResources`); absent otherwise. When set, the module's string XML is generated below it and
     * `src/<sourceSet>/composeResources` is copied next to it, because Compose then reads only this directory (see
     * [ComposeBuildOutput]).
     */
    @get:Internal
    public abstract val composeOutputRoot: DirectoryProperty

    @TaskAction
    public fun generate() {
        val buildOutput = composeOutputRoot.orNull?.asFile?.let { ComposeBuildOutput(moduleDir.get().asFile, it, IgnoreSupport(rootDir.get().asFile)) }
        generateStrings(buildOutput)
        // Also when the strings were not generated (no entries, catalog problems): Compose reads only the build
        // directory, so the module's other resources must be there in every case.
        buildOutput?.mirror()?.let { changed ->
            if (changed.isNotEmpty()) logger.info("KMP Resources: {}: updated {} file(s) in {}", modulePath.get(), changed.size, buildOutput.root)
        }
    }

    private fun generateStrings(buildOutput: ComposeBuildOutput?) {
        val module = ModulePath.parse(modulePath.get())
        val baseFile = catalogFile.get().asFile
        val loaded = catalogService.get().load(baseFile) ?: run {
            logger.info("KMP Resources: no catalog at {}, nothing to generate for {}", baseFile, module)
            return
        }
        val catalogFiles = loaded.files
        val catalog = loaded.catalog ?: throw GradleException(
            "KMP Resources: the catalog ${catalogFiles.baseFile.path} cannot be read; nothing was generated for $module. " +
                "Fix these problems:\n" + loaded.readProblems.joinToString("\n") { "  $it" },
        )
        val referenced = module in catalog.modules
        val moduleDirectory = moduleDir.get().asFile
        val resourcePlatform = (if (buildOutput != null) ResourcePlatform.COMPOSE else null) ?: platform.orNull ?: PlatformDetection.fromDisk(moduleDirectory) ?: run {
            if (referenced) {
                logger.warn(
                    "KMP Resources: {} is referenced by the catalog but uses neither Compose Multiplatform resources nor Android resources; skipped",
                    module,
                )
            } else {
                logger.info("KMP Resources: {} is not referenced by the catalog", module)
            }
            return
        }
        if (resourcePlatform == ResourcePlatform.COMPOSE && buildOutput == null && catalog.settings.composeResourcesOutput == ComposeResourcesOutput.BUILD) {
            // No build directory was registered with Compose (the module does not apply the Compose plugin, so the
            // platform came from the directories on disk). Never fall back to writing into src/.
            if (referenced) {
                logger.warn(
                    "KMP Resources: {} skipped: settings.composeResourcesOutput is 'build', but the module does not apply {}, so there is no Compose resource directory to generate into",
                    module, PlatformDetection.COMPOSE_PLUGIN,
                )
            }
            return
        }
        val ignore = IgnoreSupport(rootDir.get().asFile)
        // A module whose last entry left the catalog still runs with an empty plan, so its generated files are deleted
        // like any other output the catalog no longer produces (docs/gradle/generation.md, "Which file is written").
        // Modules without generated files are left alone.
        val hasGeneratedFiles = if (buildOutput != null) {
            buildOutput.sourceLeftovers().isNotEmpty() || ModuleSync.hasGeneratedFiles(buildOutput.syncFiles())
        } else {
            ModuleSync.hasGeneratedFiles(moduleXmlFiles(moduleDirectory, resourcePlatform, ignore))
        }
        if (!referenced && !hasGeneratedFiles) {
            logger.info("KMP Resources: {} is not referenced by the catalog", module)
            return
        }

        val errors = moduleProblems(loaded.validation, module)
            .filter { it.severity == CatalogProblem.Severity.ERROR }
        if (errors.isNotEmpty()) {
            logger.warn(
                "KMP Resources: {} was not generated because of unresolved catalog problems (its current resources are kept):\n{}",
                module, errors.format(),
            )
            return
        }

        val version = composeVersion.orNull
        val plan = ResourceGenerator.plan(
            catalog, module, resourcePlatform,
            PlatformDetection.sourceSetFromDisk(moduleDirectory, resourcePlatform, kmpAndroidLibrary.get(), buildOutput),
            // Unknown version: assume a current Compose (docs/catalog/format.md, Locales).
            composeSupportsScripts = ComposeVersions.supportsBcpFolders(version) ?: true,
        )
        val backupDir = backupRoot.get().asFile.resolve(LocalDateTime.now().format(BACKUP_TIMESTAMP))
        val report = ModuleWriter(
            moduleDir = moduleDirectory,
            platform = resourcePlatform,
            catalogFileName = catalogFiles.baseFile.name,
            defaultFileName = catalog.settings.defaultFileName,
            backupDir = backupDir,
            overwriteModified = overwriteModified.get(),
            ignore = ignore,
            composeBuildOutput = buildOutput,
        ).apply(plan)

        report.removedTempFiles.forEach { logger.lifecycle("KMP Resources: removed {}{}, left over by an interrupted earlier run", module.pathPrefix(), it) }
        report.written.forEach { logger.lifecycle("KMP Resources: wrote {}{}", module.pathPrefix(), it) }
        report.deleted.forEach { logger.lifecycle("KMP Resources: deleted {}{} (no longer in the catalog)", module.pathPrefix(), it) }
        report.skipped.forEach { logger.warn("KMP Resources: {} skipped: {}", module, it) }
        if (report.hasChanges) logger.lifecycle("KMP Resources: backups of replaced files are in {}", backupDir)
        plan.unsupportedLocales.forEach { logger.warn("KMP Resources: {}: {}", module, unsupportedLocaleMessage(it, resourcePlatform, version)) }
    }

    private fun ModulePath.pathPrefix(): String = if (value == ":") "" else "$value/"

    private companion object {
        val BACKUP_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
