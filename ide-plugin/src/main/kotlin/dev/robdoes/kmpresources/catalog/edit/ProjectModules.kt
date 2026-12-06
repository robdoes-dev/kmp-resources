package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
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

    /**
     * The modules that can hold resources, for module choosers: those with a `src` directory. Pure container projects
     * (the root project or `:feature` that only groups `:feature:timer`) have no sources and are left out.
     */
    suspend fun resourceModules(project: Project): List<ModulePath> {
        val modules = all(project)
        return readAction { modules.filter { directory(project, it)?.findChild("src")?.isDirectory == true } }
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

    /**
     * The Gradle module that contains [file]: the nearest enclosing directory with a Gradle build file, or `null` if
     * the file is outside the project. Only looks at the VFS, so it is cheap enough for navigation and hover.
     */
    fun moduleOf(project: Project, file: VirtualFile?): ModulePath? {
        val root = project.basePath?.let { Path.of(it).normalize() } ?: return null
        var dir = if (file?.isDirectory == true) file else file?.parent
        while (dir != null) {
            if (isGradleProjectDir(dir)) return toModulePath(root, Path.of(dir.path).normalize())
            dir = dir.parent
        }
        return null
    }

    /**
     * Whether [file] is generated code (e.g. Compose's `String0.commonMain.kt` accessors) rather than a source the
     * user owns. Generated files must never be edited by a rename: the next Gradle run overwrites them, which breaks
     * undo ("files affected by this action have already been changed").
     *
     * Detected via the IDE's generated-sources filters and, as a fallback, by a `build` directory that sits directly
     * inside a Gradle project directory (so a source package named `build` is not affected).
     */
    fun isGenerated(project: Project, file: VirtualFile): Boolean {
        if (GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(file, project)) return true
        var dir = file.parent
        while (dir != null) {
            if (dir.name == "build" && dir.parent?.let(::isGradleProjectDir) == true) return true
            dir = dir.parent
        }
        return false
    }

    private fun isGradleProjectDir(dir: VirtualFile): Boolean =
        GRADLE_BUILD_FILES.any { dir.findChild(it) != null }

    private val GRADLE_BUILD_FILES = listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")

    private fun toModulePath(root: Path, dir: Path): ModulePath? {
        if (!dir.startsWith(root)) return null
        val relative = root.relativize(dir).toString()
        return if (relative.isEmpty()) ModulePath.parse(ModulePath.ROOT) else ModulePath.parseOrNull(relative.replace('\\', '/').replace('/', ':'))
    }
}
