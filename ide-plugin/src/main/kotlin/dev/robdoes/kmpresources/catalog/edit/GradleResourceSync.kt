package dev.robdoes.kmpresources.catalog.edit

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.project.Project
import dev.robdoes.kmpresources.core.model.ModulePath

/**
 * Runs `kmpResourcesSync -Pmod=…` for the given modules in the background, like a Gradle task started from the
 * Gradle tool window. Only the affected modules are regenerated.
 */
internal object GradleResourceSync {

    private val GRADLE = ProjectSystemId("GRADLE")

    fun sync(project: Project, modules: Collection<ModulePath>, onDone: (Boolean) -> Unit = {}) {
        if (modules.isEmpty()) return
        if (ApplicationManager.getApplication().isUnitTestMode) {
            onDone(true)
            return
        }
        val basePath = project.basePath ?: return
        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalProjectPath = basePath
            taskNames = listOf("kmpResourcesSync")
            scriptParameters = "-Pmod=" + modules.distinct().sorted().joinToString(",") { it.value }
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
