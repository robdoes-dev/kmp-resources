package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.externalSystem.model.Key
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project
import dev.robdoes.kmpresources.core.model.ModulePath
import org.jetbrains.plugins.gradle.model.ExternalProject
import java.nio.file.Path

/**
 * The build directory (`layout.buildDirectory`) of a Gradle module, as the IDE knows it after the last Gradle sync.
 *
 * During a sync the IntelliJ Gradle plugin stores the root [ExternalProject] model as a child of the project's
 * `DataNode<ProjectData>`, under a key for the data class `ExternalProject` (`ExternalProjectDataCache.KEY`, created in
 * `CommonGradleProjectResolverExtension.populateProjectExtraModels`). `ExternalProjectDataCache` itself is
 * `@ApiStatus.Internal`, so this object reads the same node through public API only: [ProjectDataManager] gives the
 * stored project structure, and [Key.equals] compares only the data class name, so an own key for `ExternalProject`
 * finds the node. [ExternalProject.getPath], [ExternalProject.getChildProjects] and [ExternalProject.getBuildDir] are
 * public (not internal or experimental) from 2025.3 to 2026.3.1.
 *
 * Sources (intellij-community, checked in the 2025.3.4 and 2026.3.1 IDE jars):
 * - plugins/gradle/src/org/jetbrains/plugins/gradle/service/project/data/ExternalProjectDataCache.java
 *   (`KEY = Key.create(ExternalProject.class, ProjectKeys.TASK.getProcessingWeight() + 1)`, `getRootExternalProject`)
 * - plugins/gradle/src/org/jetbrains/plugins/gradle/service/project/CommonGradleProjectResolverExtension.java
 *   (`projectDataNode.createChild(ExternalProjectDataCache.KEY, externalProject)`)
 * - plugins/gradle/tooling-extension-api/src/org/jetbrains/plugins/gradle/model/ExternalProject.java (`getBuildDir`)
 * - platform/external-system-api/src/com/intellij/openapi/externalSystem/model/Key.java (`equals`: `dataClass` only)
 *
 * When the IDE has no model for the module (no sync yet, not a Gradle project, module not in the root build), the
 * Gradle default `<module dir>/build` is used.
 */
internal object ModuleBuildDirs {

    /** Gradle's default build directory name, relative to the module directory. */
    const val DEFAULT_BUILD_DIR = "build"

    private val GRADLE = ProjectSystemId("GRADLE")

    /** Same key as `ExternalProjectDataCache.KEY` (keys are equal when their data classes are). */
    private val EXTERNAL_PROJECT: Key<ExternalProject> = Key.create(ExternalProject::class.java, ProjectKeys.TASK.processingWeight + 1)

    /**
     * The build directory of [module] (Gradle path) in [project]: the one from the last Gradle sync, otherwise
     * `<project root>/<module dir>/build`. `null` only if the project has no base path.
     */
    fun of(project: Project, module: ModulePath): Path? {
        val base = project.basePath?.let { Path.of(it) } ?: return null
        return fromModel(rootModel(project, base), module) ?: defaultBuildDir(base, module)
    }

    /** `<root>/<module dir>/build`, the Gradle default when the module directory follows the Gradle path. */
    fun defaultBuildDir(root: Path, module: ModulePath): Path =
        root.resolve(module.value.removePrefix(":").replace(':', '/')).resolve(DEFAULT_BUILD_DIR)

    /** The build directory of the project with Gradle path [module] below [root], or `null` if it is not in the model. */
    fun fromModel(root: ExternalProject?, module: ModulePath): Path? {
        val queue = ArrayDeque(listOfNotNull(root))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (next.path == module.value) return next.buildDir?.toPath()
            queue += next.childProjects.values
        }
        return null
    }

    /** The root [ExternalProject] of the Gradle build linked at [base], from the data of the last sync. */
    private fun rootModel(project: Project, base: Path): ExternalProject? {
        val info = ProjectDataManager.getInstance().getExternalProjectsData(project, GRADLE)
            .firstOrNull { runCatching { Path.of(it.externalProjectPath).normalize() == base.normalize() }.getOrDefault(false) }
            ?: return null
        val structure = info.externalProjectStructure ?: return null
        return ExternalSystemApiUtil.find(structure, EXTERNAL_PROJECT)?.data
    }
}
