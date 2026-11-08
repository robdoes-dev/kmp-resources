package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.GlobalSearchScopesCore
import dev.robdoes.kmpresources.core.model.ModulePath
import java.nio.file.Path

/**
 * Maps between Gradle project paths (`:feature:timer`) and the IDE's view of the project.
 *
 * Module paths are derived from the external project directories that the Gradle import assigns to IDE modules,
 * relative to the project root, so no Gradle model has to be queried.
 */
internal object ProjectModules {

    /** All Gradle module paths of the project, sorted. */
    suspend fun all(project: Project): List<ModulePath> = readAction {
        val root = project.basePath?.let { Path.of(it).normalize() } ?: return@readAction emptyList()
        ModuleManager.getInstance(project).modules
            .mapNotNull { ExternalSystemApiUtil.getExternalProjectPath(it) }
            .mapNotNull { toModulePath(root, Path.of(it).normalize()) }
            .distinct()
            .sorted()
    }

    /** Directory of [module] (`<root>/feature/timer` for `:feature:timer`), or `null` if it does not exist. */
    fun directory(project: Project, module: ModulePath): VirtualFile? {
        val root = project.basePath ?: return null
        val relative = module.value.removePrefix(":").replace(':', '/')
        return LocalFileSystem.getInstance().findFileByNioFile(Path.of(root).resolve(relative))
    }

    /** A search scope covering the sources of [modules] (used to find `Res.*` references to rename). */
    fun scope(project: Project, modules: Collection<ModulePath>): GlobalSearchScope {
        val dirs = modules.mapNotNull { directory(project, it) }
        if (dirs.isEmpty()) return GlobalSearchScope.EMPTY_SCOPE
        return GlobalSearchScopesCore.directoriesScope(project, true, *dirs.toTypedArray())
    }

    private fun toModulePath(root: Path, dir: Path): ModulePath? {
        if (!dir.startsWith(root)) return null
        val relative = root.relativize(dir).toString()
        return if (relative.isEmpty()) ModulePath.parse(ModulePath.ROOT) else ModulePath.parseOrNull(relative.replace('\\', '/').replace('/', ':'))
    }
}
