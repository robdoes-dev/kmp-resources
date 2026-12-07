package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.ModulePath
import org.gradle.api.GradleException
import java.io.File

/**
 * Builds backup locations below a backup root and makes sure none of them escapes it.
 */
internal object BackupPaths {

    /** Sub folder that holds the backups of the root project `:`, whose Gradle path has no directory part. */
    const val ROOT_MODULE_DIR: String = "_root"

    /**
     * The backup folder of [module] below [backupRoot]: `<backupRoot>/feature/timer` for `:feature:timer` and
     * `<backupRoot>/_root` for the root project `:`.
     *
     * @throws GradleException if the result would lie outside [backupRoot].
     */
    fun moduleDir(backupRoot: File, module: ModulePath): File {
        val relative = if (module.value == ModulePath.ROOT) ROOT_MODULE_DIR else module.value.removePrefix(":").replace(':', '/')
        return resolveInside(backupRoot, relative)
    }

    /**
     * Resolves [relative] against [backupRoot].
     *
     * @throws GradleException if [relative] is absolute or the normalized result lies outside [backupRoot], so a
     *   backup is never written somewhere else on disk (for example below the filesystem root).
     */
    fun resolveInside(backupRoot: File, relative: String): File {
        val root = backupRoot.toPath().toAbsolutePath().normalize()
        val target = root.resolve(relative).normalize()
        if (File(relative).isAbsolute || relative.startsWith("/") || relative.startsWith("\\") || !target.startsWith(root) || target == root) {
            throw GradleException("Refusing to write a backup outside $backupRoot: '$relative'")
        }
        return target.toFile()
    }
}
