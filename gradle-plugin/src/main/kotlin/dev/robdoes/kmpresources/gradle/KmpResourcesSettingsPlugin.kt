package dev.robdoes.kmpresources.gradle

import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.gradle.internal.CatalogService
import dev.robdoes.kmpresources.gradle.internal.ComposeOutputSource
import dev.robdoes.kmpresources.gradle.internal.ComposeResourceDirectories
import dev.robdoes.kmpresources.gradle.internal.PlatformDetection
import dev.robdoes.kmpresources.gradle.tasks.ChangeCatalogLayoutTask
import dev.robdoes.kmpresources.gradle.tasks.CheckAllKmpResourcesTask
import dev.robdoes.kmpresources.gradle.tasks.CheckKmpResourcesTask
import dev.robdoes.kmpresources.gradle.tasks.GenerateKmpResourcesTask
import dev.robdoes.kmpresources.gradle.tasks.ExportXliffTask
import dev.robdoes.kmpresources.gradle.tasks.ImportKmpResourcesTask
import dev.robdoes.kmpresources.gradle.tasks.ImportXliffTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.initialization.ProjectDescriptor
import org.gradle.api.initialization.Settings
import org.gradle.api.provider.Provider
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Settings plugin `dev.rob-does.kmp-resources`.
 *
 * Every project gets the lightweight tasks `generateKmpResources`, `syncKmpResources` and `checkKmpResources`
 * (no-ops for modules the catalog does not reference). The root project additionally gets `kmpResourcesSync`,
 * `kmpResourcesCheck`, `kmpResourcesImport`, `kmpResourcesSplit`, `kmpResourcesMerge` and the XLIFF tasks
 * `kmpResourcesExport` and `kmpResourcesTranslationImport`.
 *
 * The plugin only configures each project from within that project (`gradle.lifecycle.beforeProject`), so it is
 * compatible with the configuration cache and Isolated Projects. Tasks of other plugins are only looked up by name,
 * never realized eagerly. Requires Gradle 8.8+.
 *
 * The catalog is parsed and validated once per build by the shared [CatalogService]; the generate and check tasks of
 * all modules use its result.
 */
public class KmpResourcesSettingsPlugin : Plugin<Settings> {

    override fun apply(settings: Settings) {
        // gradle.lifecycle.beforeProject (Isolated Projects friendly configuration) exists since Gradle 8.8.
        if (org.gradle.util.GradleVersion.current() < MINIMUM_GRADLE) {
            throw org.gradle.api.GradleException(
                "KMP Resources requires Gradle ${MINIMUM_GRADLE.version} or newer, but this build uses ${org.gradle.util.GradleVersion.current().version}. " +
                    "Update the Gradle wrapper: ./gradlew wrapper --gradle-version=8.14.3",
            )
        }
        val extension = settings.extensions.create("kmpResources", KmpResourcesExtension::class.java).apply {
            catalogFile.convention(settings.layout.settingsDirectory.file(DEFAULT_CATALOG))
            generateOnBuild.convention(true)
        }

        val rootDir = settings.layout.settingsDirectory

        // Project paths and directories are known from the settings; used by root tasks without touching other projects.
        val projectDirs = linkedMapOf<String, String>()
        // Values read from the catalog at configuration time, filled once the settings script has set catalogFile.
        val catalogSettings = linkedMapOf<String, String>()
        settings.gradle.settingsEvaluated {
            collect(settings.rootProject, projectDirs)
            // A ValueSource: the configuration cache keeps only this value, so editing texts does not invalidate it.
            catalogSettings[COMPOSE_OUTPUT_SETTING] = settings.providers.of(ComposeOutputSource::class.java) {
                it.parameters.catalogFile.set(extension.catalogFile)
            }.get()
        }

        settings.gradle.lifecycle.beforeProject { project ->
            // The action is isolated per project and cannot capture a service provider. registerIfAbsent returns the
            // same service for every project, so the catalog is still parsed only once per build.
            val catalogService = project.gradle.sharedServices.registerIfAbsent(CATALOG_SERVICE, CatalogService::class.java) {}
            val composeOutputToBuild = catalogSettings[COMPOSE_OUTPUT_SETTING] == ComposeResourcesOutput.BUILD.yamlName
            configureModule(project, extension, rootDir, catalogService, composeOutputToBuild)
            if (project.path == ":") configureRoot(project, extension, projectDirs, rootDir, catalogService)
        }
    }

    private fun collect(descriptor: ProjectDescriptor, into: MutableMap<String, String>) {
        into[descriptor.path] = descriptor.projectDir.absolutePath
        descriptor.children.sortedBy { it.path }.forEach { collect(it, into) }
    }

    private fun configureModule(
        project: Project,
        extension: KmpResourcesExtension,
        rootDir: Directory,
        catalogService: Provider<CatalogService>,
        composeOutputToBuild: Boolean,
    ) {
        // Plugins may be applied in any order; remember what was applied and decide lazily (after configuration).
        val hasCompose = AtomicBoolean(false)
        val hasAndroid = AtomicBoolean(false)
        val hasKmpAndroidLibrary = AtomicBoolean(false)
        val composeVersion = AtomicReference<String?>(null)
        project.pluginManager.withPlugin(PlatformDetection.COMPOSE_PLUGIN) {
            hasCompose.set(true)
            // The plugin's own class loader knows its version; read it once here, at configuration time.
            project.plugins.findPlugin(PlatformDetection.COMPOSE_PLUGIN)?.let { composeVersion.set(PlatformDetection.composeVersion(it.javaClass)) }
        }
        PlatformDetection.ANDROID_PLUGINS.forEach { id -> project.pluginManager.withPlugin(id) { hasAndroid.set(true) } }
        project.pluginManager.withPlugin(PlatformDetection.KMP_ANDROID_LIBRARY_PLUGIN) { hasKmpAndroidLibrary.set(true) }
        val platform = project.provider {
            when {
                hasCompose.get() -> ResourcePlatform.COMPOSE
                hasAndroid.get() -> ResourcePlatform.ANDROID
                else -> null
            }
        }

        val generate = project.tasks.register(GENERATE_TASK, GenerateKmpResourcesTask::class.java) { task ->
            task.group = GROUP
            task.description = "Generates this module's string resources from the KMP Resources catalog."
            task.catalogFile.set(extension.catalogFile)
            task.catalogService.set(catalogService)
            task.usesService(catalogService)
            task.modulePath.set(project.path)
            task.moduleDir.set(project.layout.projectDirectory)
            task.platform.set(platform)
            task.kmpAndroidLibrary.set(project.provider { hasKmpAndroidLibrary.get() })
            task.composeVersion.set(project.provider { composeVersion.get() })
            task.overwriteModified.set(project.providers.gradleProperty("kmpResources.overwriteModified").map(String::toBoolean).orElse(false))
            task.backupRoot.set(project.layout.buildDirectory.dir("kmpResources/backup"))
            task.rootDir.set(rootDir)
        }

        if (composeOutputToBuild) {
            // settings.composeResourcesOutput: build. Only Compose modules: Android res/ files stay in src/.
            project.pluginManager.withPlugin(PlatformDetection.COMPOSE_PLUGIN) {
                generate.configure { it.composeOutputRoot.set(project.layout.buildDirectory.dir(COMPOSE_OUTPUT_DIR)) }
                // After the build script, so its own compose.resources.customDirectory call is seen and reported.
                val register = { ComposeResourceDirectories.register(project, generate, composeVersion.get()) }
                if (project.state.executed) register() else project.afterEvaluate { register() }
            }
        }

        project.tasks.register(SYNC_TASK) { task ->
            task.group = GROUP
            task.description = "Regenerates this module's string resources and the Compose resource accessors (Res.string.*)."
            task.dependsOn(generate)
            // Depend on task *names* only: tasks.names does not create any task, so unrelated (possibly
            // misconfigured) tasks of other plugins are never realized.
            task.dependsOn(
                project.provider {
                    project.tasks.names.filter { it.startsWith("generateResourceAccessorsFor") || it == "generateComposeResClass" }
                },
            )
        }

        val check = project.tasks.register(CHECK_TASK, CheckKmpResourcesTask::class.java) { task ->
            task.group = GROUP
            task.description = "Fails if this module's string resources do not match the KMP Resources catalog."
            task.catalogFile.set(extension.catalogFile)
            task.catalogService.set(catalogService)
            task.usesService(catalogService)
            task.rootDir.set(rootDir)
            task.modulePath.set(project.path)
            task.moduleDir.set(project.layout.projectDirectory)
            task.platform.set(platform)
            task.composeVersion.set(project.provider { composeVersion.get() })
        }
        project.tasks.named { it == "check" }.configureEach { it.dependsOn(check) }

        // Fixed order when the tasks meet in one invocation: kmpResourcesCheck -> generateKmpResources -> checkKmpResources.
        // The explicit CI check (`./gradlew kmpResourcesCheck build`) sees the files as committed; a plain
        // `./gradlew build` regenerates first and its module check then verifies the result. kmpResourcesCheck does not
        // depend on the module checks (it reads all modules itself), so the two rules form no cycle. mustRunAfter only
        // orders tasks that are already in the task graph; it adds none
        // (https://docs.gradle.org/current/userguide/controlling_task_execution.html#sec:ordering_tasks).
        // mustRunAfter accepts everything dependsOn accepts, including a task path. The root task is referenced by its
        // path: under Isolated Projects the task object of another project must not be referenced, a path is allowed
        // (https://docs.gradle.org/current/userguide/isolated_projects.html#sec:faq_cross_project_task_dependencies).
        generate.configure { it.mustRunAfter(":$CHECK_ALL_TASK") }
        check.configure { it.mustRunAfter(generate) }

        // Generate before the resource processing of Compose Multiplatform and Android.
        project.tasks.named { name ->
            name.startsWith("prepareComposeResourcesTaskFor") ||
                name.startsWith("convertXmlValueResourcesFor") ||
                name == "preBuild"
        }.configureEach { task ->
            if (extension.generateOnBuild.get()) task.dependsOn(generate)
        }
    }

    private fun configureRoot(
        project: Project,
        extension: KmpResourcesExtension,
        projectDirs: Map<String, String>,
        rootDir: Directory,
        catalogService: Provider<CatalogService>,
    ) {
        val requestedModules: List<String> = project.providers.gradleProperty("mod").orNull
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?.map { if (it.startsWith(":")) it else ":$it" }
            ?: projectDirs.keys.toList()

        project.tasks.register("kmpResourcesSync") { task ->
            task.group = GROUP
            task.description = "Regenerates string resources and accessors. Usage: ./gradlew kmpResourcesSync [-Pmod=:feature:a,:feature:b]"
            task.dependsOn(requestedModules.map { path -> if (path == ":") ":$SYNC_TASK" else "$path:$SYNC_TASK" })
        }
        project.tasks.register(CHECK_ALL_TASK, CheckAllKmpResourcesTask::class.java) { task ->
            task.group = GROUP
            task.description = "Checks the catalog and all modules and prints one report."
            task.catalogFile.set(extension.catalogFile)
            task.catalogService.set(catalogService)
            task.usesService(catalogService)
            task.rootDir.set(rootDir)
            task.modules.set(project.provider { projectDirs })
        }
        project.tasks.register("kmpResourcesImport", ImportKmpResourcesTask::class.java) { task ->
            task.group = GROUP
            task.description = "Imports existing strings.xml files into the catalog (dry run unless --apply is given)."
            task.catalogFile.set(extension.catalogFile)
            task.modules.set(project.provider { projectDirs })
            task.applyImport.convention(false)
            task.overwriteCatalog.convention(false)
            task.workDir.set(project.layout.buildDirectory.dir("kmpResources"))
            task.rootDir.set(rootDir)
        }
        project.tasks.register("kmpResourcesExport", ExportXliffTask::class.java) { task ->
            task.group = GROUP
            task.description = "Exports translations as XLIFF 1.2 files. Usage: ./gradlew kmpResourcesExport [--locale=de] [--output=dir] [--untranslated-only]"
            task.catalogFile.set(extension.catalogFile)
            task.untranslatedOnly.convention(false)
            task.sourceTemplate.convention(false)
            task.defaultOutputDir.set(project.layout.buildDirectory.dir("kmpResources/xliff"))
            task.rootDir.set(rootDir)
        }
        project.tasks.register("kmpResourcesTranslationImport", ImportXliffTask::class.java) { task ->
            task.group = GROUP
            task.description = "Imports translations from an XLIFF 1.2 file (dry run unless --apply is given). Usage: --file=de.xlf [--apply] [--add-locale]"
            task.catalogFile.set(extension.catalogFile)
            task.applyImport.convention(false)
            task.addLocale.convention(false)
            task.acceptIdentical.convention(false)
            task.acceptIdenticalIds.convention(emptyList())
            task.workDir.set(project.layout.buildDirectory.dir("kmpResources"))
            task.rootDir.set(rootDir)
        }
        registerLayoutTask(project, extension, "kmpResourcesSplit", CatalogLayout.SPLIT, "Splits the catalog into one file per locale.")
        registerLayoutTask(project, extension, "kmpResourcesMerge", CatalogLayout.INLINE, "Merges all locale files back into the base catalog file.")
    }

    private fun registerLayoutTask(project: Project, extension: KmpResourcesExtension, name: String, layout: CatalogLayout, description: String) {
        project.tasks.register(name, ChangeCatalogLayoutTask::class.java) { task ->
            task.group = GROUP
            task.description = description
            task.catalogFile.set(extension.catalogFile)
            task.layout.set(layout)
        }
    }

    public companion object {
        /** Task group shown in `./gradlew tasks`. */
        public const val GROUP: String = "kmp resources"

        /** Default catalog file name in the settings directory. */
        public const val DEFAULT_CATALOG: String = "kmp-resources.yml"

        public const val GENERATE_TASK: String = "generateKmpResources"
        public const val SYNC_TASK: String = "syncKmpResources"
        public const val CHECK_TASK: String = "checkKmpResources"

        /** Root task that checks the catalog and all modules; every module's generation runs after it. */
        private const val CHECK_ALL_TASK: String = "kmpResourcesCheck"

        /** Key of `settings.composeResourcesOutput` in the values read from the catalog at configuration time. */
        private const val COMPOSE_OUTPUT_SETTING: String = "composeResourcesOutput"

        /** Build-directory output of Compose modules with `settings.composeResourcesOutput: build`, below the build directory. */
        internal const val COMPOSE_OUTPUT_DIR: String = "generated/kmpResources"

        /** Name of the shared [CatalogService]. */
        private const val CATALOG_SERVICE: String = "kmpResourcesCatalog"

        /** Oldest supported Gradle version (see docs/compatibility.md). */
        private val MINIMUM_GRADLE: org.gradle.util.GradleVersion = org.gradle.util.GradleVersion.version("8.8")
    }
}

