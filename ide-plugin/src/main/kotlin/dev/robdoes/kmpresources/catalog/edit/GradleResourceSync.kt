package dev.robdoes.kmpresources.catalog.edit

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.project.Project
import dev.robdoes.kmpresources.core.model.LocaleTag
import dev.robdoes.kmpresources.core.model.ModulePath
import java.util.function.Consumer

/**
 * Runs the KMP Resources Gradle tasks in the background, like a task started from the Gradle tool window.
 *
 * Callbacks run on a background thread.
 */
internal object GradleResourceSync {

    private val GRADLE = ProjectSystemId("GRADLE")

    /**
     * Runs `kmpResourcesSync -Pmod=…`: only the given modules are regenerated. Catalog edits use it only as a fallback
     * for modules the IDE cannot generate itself (see [GeneratedResources]), because `-Pmod` changes the Gradle
     * properties and therefore invalidates the configuration cache.
     */
    fun sync(project: Project, modules: Collection<ModulePath>, onDone: (Boolean) -> Unit = {}) {
        if (modules.isEmpty()) return
        run(project, "kmpResourcesSync", "-Pmod=" + modules.distinct().sorted().joinToString(",") { it.value }, onDone)
    }

    /** Regenerates [module] and overwrites hand edits in its generated files (a backup is kept by Gradle). */
    fun regenerateDiscardingEdits(project: Project, module: ModulePath, onDone: (Boolean) -> Unit = {}) =
        run(project, "kmpResourcesSync", "-Pmod=${module.value} -PkmpResources.overwriteModified=true", onDone)

    /** Runs `kmpResourcesSync` for all modules. */
    fun syncAll(project: Project, onDone: (Boolean) -> Unit = {}) = run(project, "kmpResourcesSync", "", onDone)

    /**
     * Runs `kmpResourcesImport --apply`, which creates the catalog from the existing XML files. The task only applies
     * the import if regenerating reproduces every original file, and backs up every touched file first.
     */
    fun importCatalog(project: Project, defaultLocale: LocaleTag, onDone: (Boolean) -> Unit = {}) =
        run(project, "kmpResourcesImport --default-locale=${defaultLocale.value} --apply", "", onDone)

    /** Runs `kmpResourcesImport` without `--apply`: writes `build/kmpResources/import-report.md`, changes nothing. */
    fun importDryRun(project: Project, defaultLocale: LocaleTag, onDone: (Boolean) -> Unit = {}) =
        run(project, "kmpResourcesImport --default-locale=${defaultLocale.value}", "", onDone)

    /**
     * Runs the Gradle task paths [tasks] in one build, without project properties (the configuration cache stays
     * valid). Used for the Compose accessor tasks, see [ComposeAccessorTasks].
     */
    fun runTasks(project: Project, tasks: List<String>, onDone: (Boolean) -> Unit = {}) {
        if (tasks.isEmpty()) return onDone(true)
        run(project, tasks.joinToString(" "), "", onDone)
    }

    /** Syncs the Gradle project, e.g. after a plugin was added to the settings script. */
    fun syncProject(project: Project, onDone: (Boolean) -> Unit = {}) {
        if (ApplicationManager.getApplication().isUnitTestMode) {
            onDone(true)
            return
        }
        val basePath = project.basePath ?: return
        ExternalSystemUtil.refreshProject(basePath, ImportSpecBuilder(project, GRADLE).withCallback(Consumer<Boolean> { onDone(it) }))
    }

    private fun run(project: Project, task: String, scriptParameters: String, onDone: (Boolean) -> Unit) {
        if (ApplicationManager.getApplication().isUnitTestMode) {
            onDone(true)
            return
        }
        val basePath = project.basePath ?: return
        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalProjectPath = basePath
            // Task options (--apply) must follow the task name, so they are part of the task string.
            taskNames = task.split(' ')
            this.scriptParameters = scriptParameters
            externalSystemIdString = GRADLE.id
        }
        ExternalSystemUtil.runTask(
            settings, DefaultRunExecutor.EXECUTOR_ID, project, GRADLE,
            object : TaskCallback {
                override fun onSuccess() = onDone(true)
                override fun onFailure() = onDone(false)
            },
            ProgressExecutionMode.IN_BACKGROUND_ASYNC, false,
        )
    }
}
