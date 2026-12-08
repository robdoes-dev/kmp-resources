package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ComposeVersions
import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.generate.ModuleGenerationPlan
import dev.robdoes.kmpresources.core.generate.SyncAction
import dev.robdoes.kmpresources.core.generate.SyncOptions
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.validate.ValidationContext
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.xml.ResourceXmlException
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import dev.robdoes.kmpresources.gradle.KmpResourcesSettingsPlugin.Companion.COMPOSE_OUTPUT_DIR
import java.io.File

/**
 * Result of checking the catalog against the modules of a build.
 *
 * @property catalogProblems problems that concern the catalog as a whole (reported once).
 * @property moduleProblems problems per module: catalog problems scoped to the module plus file problems.
 */
internal data class CheckResult(
    val catalogProblems: List<CatalogProblem>,
    val moduleProblems: Map<ModulePath, List<CatalogProblem>>,
) {
    val all: List<CatalogProblem> get() = catalogProblems + moduleProblems.values.flatten()
    val hasErrors: Boolean get() = all.any { it.severity == CatalogProblem.Severity.ERROR }
}

/**
 * Checks the catalog and the generated files of modules. Shared by `checkKmpResources` (one module) and
 * `kmpResourcesCheck` (all modules, one report).
 *
 * @param validation the [CatalogValidator] problems of [catalog]; computed here when not given (callers that share a
 *   [CatalogService] pass the cached result).
 */
internal class ModuleChecker(
    private val catalog: Catalog,
    private val catalogFiles: CatalogFiles,
    private val ignore: IgnoreSupport? = null,
    private val validation: List<CatalogProblem> =
        CatalogValidator(catalogFiles.fileNames).validate(catalog, ValidationContext(layout = catalogFiles.layout)),
) {

    /** Problems not tied to a module (e.g. the split recommendation). */
    val catalogProblems: List<CatalogProblem> get() = validation.filter { it.modules.isEmpty() }

    /**
     * Problems of [module]: validation problems scoped to it and, if [platform] is known, generated files that were
     * edited by hand or are out of date. Each problem is reported once even if it concerns several modules.
     */
    fun moduleProblems(
        module: ModulePath,
        moduleDir: File,
        platform: ResourcePlatform?,
        compose: ComposeVersionInfo = ComposeVersionInfo.Known(null),
        composeProblems: List<CatalogProblem>? = null,
    ): List<CatalogProblem> {
        val scoped = validation.filter { module in it.modules }
        if (platform == null) return scoped
        // The catalog-wide validation cannot see module platforms; the Compose-specific warnings are added here.
        val composeWarnings = if (platform == ResourcePlatform.COMPOSE) {
            (composeProblems ?: CatalogValidator(catalogFiles.fileNames).composeProblems(catalog, listOf(module))).filter { module in it.modules }
        } else {
            emptyList()
        }
        val ignoredConflicts = ignore?.let {
            dev.robdoes.kmpresources.core.ignore.IgnoredResources.conflicts(catalog, it.ignoredResources(module, moduleDir, platform), catalogFiles.baseFile.name)
        }.orEmpty()
        return scoped + composeWarnings + ignoredConflicts + fileProblems(module, moduleDir, platform, compose)
    }

    /**
     * Checks all [modules] (path → directory) that the catalog references. The root task cannot see the plugins of
     * other projects, so the Compose version is decided from disk ([ComposeVersionInfo.NotVisible]).
     */
    fun checkAll(modules: Map<ModulePath, File>, platformOf: (ModulePath, File) -> ResourcePlatform?): CheckResult {
        val reported = mutableSetOf<CatalogProblem>()
        val perModule = linkedMapOf<ModulePath, List<CatalogProblem>>()
        val platforms = catalog.modules.mapNotNull { module -> modules[module]?.let { module to platformOf(module, it) } }.toMap()
        // Computed once for all Compose modules, so a warning that concerns several of them is one problem.
        val composeProblems = CatalogValidator(catalogFiles.fileNames)
            .composeProblems(catalog, platforms.filterValues { it == ResourcePlatform.COMPOSE }.keys)
        catalog.modules.forEach { module ->
            val dir = modules[module] ?: return@forEach
            // A problem shared by several modules (e.g. a clash) is listed under the first module only.
            val problems = moduleProblems(module, dir, platforms[module], ComposeVersionInfo.NotVisible, composeProblems).filter { reported.add(it) }
            if (problems.isNotEmpty()) perModule[module] = problems
        }
        val unknown = catalog.modules.filter { it !in modules }
        val unknownProblems = unknown.map {
            CatalogProblem(catalogFiles.baseFile.name, null, "Module '$it' is referenced by the catalog but is not part of this build", modules = listOf(it))
        }
        return CheckResult(catalogProblems + unknownProblems, perModule)
    }

    private fun fileProblems(module: ModulePath, moduleDir: File, platform: ResourcePlatform, compose: ComposeVersionInfo): List<CatalogProblem> {
        // settings.composeResourcesOutput: build. The generated files live in the build directory and are rewritten by
        // every build, so they are not checked; a CI checkout does not even have them.
        val buildOutput = if (platform == ResourcePlatform.COMPOSE && catalog.settings.composeResourcesOutput == ComposeResourcesOutput.BUILD) {
            ComposeBuildOutput(moduleDir, File(moduleDir, "build/$COMPOSE_OUTPUT_DIR"), ignore)
        } else {
            null
        }
        val sourceSet = PlatformDetection.sourceSetFromDisk(moduleDir, platform, buildOutput = buildOutput)
        val current = ResourceGenerator.plan(catalog, module, platform, sourceSet)
        val supportsScripts = when (compose) {
            is ComposeVersionInfo.Known -> ComposeVersions.supportsBcpFolders(compose.version) ?: true
            // Same rule as the IDE: only a module that already has a values-b+ folder (so its Compose reads it) gets one.
            ComposeVersionInfo.NotVisible -> current.files.none { it.relativeDir.substringAfterLast('/').startsWith(ResourcePlatform.BCP_FOLDER_PREFIX) } ||
                ModuleSync.hasBcpFolders(moduleXmlFiles(moduleDir, platform, ignore = null))
        }
        val plan = if (supportsScripts) current else ResourceGenerator.plan(catalog, module, platform, sourceSet, composeSupportsScripts = false)
        // Locales the platform cannot express as a folder qualifier get no file.
        val unsupported = plan.unsupportedLocales.map { locale ->
            CatalogProblem(
                catalogFiles.baseFile.name, null, unsupportedLocaleMessage(locale, platform, (compose as? ComposeVersionInfo.Known)?.version, compose is ComposeVersionInfo.Known),
                CatalogProblem.Severity.WARNING, code = CatalogValidator.Codes.UNSUPPORTED_LOCALE, modules = listOf(module),
            )
        }
        if (buildOutput != null) {
            return unsupported + buildOutputProblems(module, moduleDir, plan, buildOutput, catalogFiles.baseFile.name, catalog.settings.defaultFileName)
        }
        return unsupported + plan.files.mapNotNull { planned ->
            val dir = File(moduleDir, planned.relativeDir)
            val generated = dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty()
                .filter { ignore?.isIgnored(it) != true }
                .firstOrNull { ResourceXml.readMarker(it.readText()) != null }
            val path = "$module/${planned.relativeDir}"
            if (generated == null) {
                return@mapNotNull CatalogProblem(catalogFiles.baseFile.name, null, "$path has not been generated yet; run 'kmpResourcesSync'", modules = listOf(module))
            }
            val content = try {
                ResourceXml.read(generated.readText(), platform)
            } catch (e: ResourceXmlException) {
                return@mapNotNull CatalogProblem(generated.name, null, "$path/${generated.name} cannot be parsed: ${e.message}", modules = listOf(module))
            }
            when {
                content.isModifiedSinceGeneration -> CatalogProblem(
                    generated.name, null, "$path/${generated.name} was edited by hand; move the change into the catalog", modules = listOf(module),
                )
                content.semanticHash != planned.hash -> CatalogProblem(
                    generated.name, null, "$path/${generated.name} is out of date; run 'kmpResourcesSync'", modules = listOf(module),
                )
                else -> null
            }
        }
    }
}

/**
 * File problems of a Compose module with `settings.composeResourcesOutput: build`: what in `src/` would stop or
 * confuse generation. Generated files left in `src/` (Compose no longer reads them), and directories that generation
 * skips because of hand-written string files, as decided by [ModuleSync] on the files of `src/` alone.
 */
private fun buildOutputProblems(
    module: ModulePath,
    moduleDir: File,
    plan: ModuleGenerationPlan,
    buildOutput: ComposeBuildOutput,
    catalogFileName: String,
    defaultFileName: String,
): List<CatalogProblem> {
    val leftovers = buildOutput.sourceLeftovers().map { file ->
        val path = "$module/${file.relativeTo(moduleDir).invariantSeparatorsPath}"
        CatalogProblem(
            file.name, null,
            "$path is a generated file in src/, but settings.composeResourcesOutput is 'build', so Compose no longer reads it; " +
                "run 'kmpResourcesSync' to delete it (a file edited by hand is kept: move the edit into the catalog first)",
            modules = listOf(module),
        )
    }
    val skipped = ModuleSync.decide(plan, buildOutput.sourceFiles(), catalogFileName, SyncOptions(defaultFileName, overwriteModified = true)).mapNotNull { action ->
        val path = "$module/${action.path}"
        when (action) {
            is SyncAction.AdoptionRequired -> "$path contains hand-written string resources, so its directory is not generated; run 'kmpResourcesImport' to move them into the catalog"
            is SyncAction.Conflict -> "$path contains several string resource files (${action.fileNames.joinToString()}), so it is not generated; keep string resources in a single file per directory"
            is SyncAction.Unreadable -> "$path cannot be parsed: ${action.reason}"
            else -> null
        }?.let { CatalogProblem(action.path.substringAfterLast('/'), null, it, modules = listOf(module)) }
    }
    return leftovers + skipped
}

/**
 * How a check knows the Compose Multiplatform version of a module, which decides whether locales that need a BCP 47
 * `values-b+…` folder are generated (see [ComposeVersions]).
 */
internal sealed interface ComposeVersionInfo {

    /** The module's own task saw its plugins: [version] of `org.jetbrains.compose`, `null` if absent or unknown (assume current). */
    data class Known(val version: String?) : ComposeVersionInfo

    /** The root task `kmpResourcesCheck` cannot see other projects' plugins; existing `values-b+…` folders decide. */
    data object NotVisible : ComposeVersionInfo
}

/**
 * Why [locale] gets no resource file on [platform], and what that means for the app.
 *
 * @param composeVersion the module's Compose Multiplatform version, named when it is too old for the locale's folder.
 * @param versionVisible `false` in `kmpResourcesCheck`, which cannot see the version.
 */
internal fun unsupportedLocaleMessage(locale: LocaleTag, platform: ResourcePlatform, composeVersion: String? = null, versionVisible: Boolean = true): String {
    val folder = platform.valuesFolder(locale, isDefault = false)
    if (platform != ResourcePlatform.COMPOSE || folder == null) {
        // Only Compose rejects a locale (a language longer than 3 letters); Android expresses every valid tag.
        return "Locale '$locale' cannot be expressed as a ${platform.displayName()} resource qualifier " +
            "(the language must have 2 or 3 letters); no file is generated and the app shows the default text instead"
    }
    val why = if (versionVisible) {
        "this module uses Compose Multiplatform ${composeVersion ?: "(unknown version)"}"
    } else {
        "kmpResourcesCheck cannot see the module's Compose version and the module has no values-b+ folder yet " +
            "(checkKmpResources of the module checks with its version)"
    }
    return "Locale '$locale' needs the folder $folder, which Compose Multiplatform reads only since " +
        "${ComposeVersions.FIRST_WITH_BCP_FOLDERS}; $why. No file is generated and the app shows the default text instead; " +
        "update to Compose 1.12+ to get it"
}

private fun ResourcePlatform.displayName(): String = when (this) {
    ResourcePlatform.COMPOSE -> "Compose Multiplatform"
    ResourcePlatform.ANDROID -> "Android"
}

/** Renders a [CheckResult] as a readable report. */
internal fun CheckResult.render(): String = buildString {
    if (catalogProblems.isNotEmpty()) {
        appendLine("Catalog:")
        appendLine(catalogProblems.format("  "))
    }
    moduleProblems.forEach { (module, problems) ->
        appendLine("$module:")
        appendLine(problems.format("  "))
    }
    val errors = all.count { it.severity == CatalogProblem.Severity.ERROR }
    val warnings = all.count { it.severity == CatalogProblem.Severity.WARNING }
    append("KMP Resources: $errors error(s), $warnings warning(s)")
}
