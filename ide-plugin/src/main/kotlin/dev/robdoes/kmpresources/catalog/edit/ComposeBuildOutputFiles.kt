package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import dev.robdoes.kmpresources.core.generate.ModuleXmlFile
import dev.robdoes.kmpresources.core.generate.ReplacingMove
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * One file the IDE changed in a module's build-directory output ([ComposeBuildOutputFiles]), with its content before
 * and after, so undo and redo can restore it ([apply]).
 *
 * @property path absolute path of the file.
 * @property before the bytes before the change; `null` if the file did not exist.
 * @property after the bytes after the change; `null` if the change deleted it.
 */
internal class BuildOutputChange(val path: Path, val before: ByteArray?, val after: ByteArray?)

/**
 * The build-directory output of a Compose Multiplatform module with `settings.composeResourcesOutput: build`, as the
 * IDE reads and writes it: `<build dir>/generated/kmpResources/<sourceSet>/composeResources`. The Gradle plugin writes
 * the same directory (`ComposeBuildOutput` in the gradle-plugin module) and registers it with Compose
 * (`compose.resources.customDirectory`), so Compose and its accessor tasks read only this directory.
 *
 * The IDE mirrors the Gradle plugin's view of the module: [ModuleSync][dev.robdoes.kmpresources.core.generate.ModuleSync]
 * decides on the hand-written and ignored XML in `src/` plus the files in this directory, in `src/` form
 * (`src/<sourceSet>/composeResources/values/strings.xml`), and [target] maps a path to this directory. The IDE never
 * writes the copies of `src/` files that the Gradle plugin places next to the generated XML; it only writes files the
 * plan produces (they carry the marker, which the Gradle plugin's copy step keeps).
 *
 * The directory lies below `build/`, which a Gradle import marks as excluded. Local history, and with it the IDE's
 * undo of file creation and deletion, does not track excluded files (`IdeaGateway.isVersioned`), and Gradle may
 * rewrite the files at any time. The files are therefore read and written with `java.nio` instead of IDE documents;
 * undo and redo restore them from [BuildOutputChange]s.
 *
 * @property root `<build dir>/generated/kmpResources` of the module.
 */
internal class ComposeBuildOutputFiles(val root: Path) {

    /** `src/<sourceSet>/composeResources/…` → `<root>/<sourceSet>/composeResources/…`. */
    fun target(srcPath: String): Path = root.resolve(srcPath.removePrefix("$SRC/"))

    /**
     * The XML files in the `values*` directories of every `<root>/<sourceSet>/composeResources`, in `src/` form, read
     * from disk; empty if the directory does not exist yet (the module was never built with this setting).
     */
    fun xmlFiles(): List<ModuleXmlFile> =
        valuesDirs().flatMap { values -> xmlFiles(values) }
            .map { ModuleXmlFile("$SRC/" + root.relativize(it).joinToString("/"), Files.readString(it)) }

    /** Source set names below [root] (directories with a `composeResources` directory). */
    fun sourceSets(): List<String> =
        children(root).filter { it.resolve(ResourcePlatform.COMPOSE.resourceDirName).isDirectory() }.map { it.name }

    /**
     * Writes [content] to the file of [srcPath] (UTF-8) through a temporary file next to it, like the Gradle plugin
     * (`.<name>.kmpres.tmp`, which the Gradle plugin removes if a write is interrupted).
     */
    fun write(srcPath: String, content: String): BuildOutputChange {
        val file = target(srcPath)
        val before = if (file.isRegularFile()) Files.readAllBytes(file) else null
        val after = content.toByteArray(Charsets.UTF_8)
        writeBytes(file, after)
        return BuildOutputChange(file, before, after)
    }

    /** Deletes the file of [srcPath]. */
    fun delete(srcPath: String): BuildOutputChange {
        val file = target(srcPath)
        val before = if (file.isRegularFile()) Files.readAllBytes(file) else null
        Files.deleteIfExists(file)
        return BuildOutputChange(file, before, null)
    }

    private fun valuesDirs(): List<Path> =
        sourceSets().sorted().map { root.resolve(it).resolve(ResourcePlatform.COMPOSE.resourceDirName) }
            .flatMap { res -> children(res).filter { it.name.startsWith(ResourcePlatform.VALUES) } }

    internal companion object {
        private const val SRC = "src"

        /**
         * The output root below a module's build directory; the same as `COMPOSE_OUTPUT_DIR` of the Gradle plugin
         * (`KmpResourcesSettingsPlugin`).
         */
        const val OUTPUT_DIR: String = "generated/kmpResources"

        private val LOG = logger<ComposeBuildOutputFiles>()

        /**
         * Replaces a file through its temporary sibling and retries while another program (a Gradle daemon reading
         * the directory, a virus scanner) briefly holds it open on Windows, like the Gradle plugin. Fewer and shorter
         * pauses than Gradle's default (50 + 100 + 150 ms at most), because the write runs inside the edit's write
         * action; a lock that stays fails the write with [ReplacingMove.TargetLockedException], an [IOException].
         */
        private val MOVE = ReplacingMove(attempts = 4, backoffMillis = 50)

        /** The directory children of [dir], sorted by name; empty if [dir] does not exist. */
        private fun children(dir: Path): List<Path> =
            if (!dir.isDirectory()) emptyList() else Files.list(dir).use { s -> s.filter { it.isDirectory() }.toList() }.sortedBy { it.name }

        private fun xmlFiles(dir: Path): List<Path> =
            Files.list(dir).use { s -> s.filter { it.isRegularFile() && it.name.endsWith(".xml") }.toList() }.sortedBy { it.name }

        private fun writeBytes(file: Path, bytes: ByteArray) {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling(".${file.name}.kmpres.tmp")
            try {
                Files.write(tmp, bytes)
                MOVE.replace(tmp, file)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        /**
         * Restores [changes]: their [BuildOutputChange.before] state for [undo] (in reverse order), otherwise their
         * [BuildOutputChange.after] state. Failures are logged; the next Gradle build regenerates the directory anyway.
         */
        fun apply(changes: List<BuildOutputChange>, undo: Boolean) {
            for (change in if (undo) changes.asReversed() else changes) {
                val bytes = if (undo) change.before else change.after
                try {
                    if (bytes == null) Files.deleteIfExists(change.path) else writeBytes(change.path, bytes)
                } catch (e: IOException) {
                    LOG.warn("KMP Resources: could not restore ${change.path}", e)
                }
            }
        }

        /**
         * Refreshes [roots] in the VFS in the background, if the VFS knows them; a directory it has never loaded is
         * read from disk when it is first looked at. Asynchronous, so it can run during undo, where documents must
         * not be reloaded.
         */
        fun refresh(roots: Collection<Path>) {
            val files = roots.distinct().mapNotNull { LocalFileSystem.getInstance().findFileByNioFile(it) }
            if (files.isNotEmpty()) VfsUtil.markDirtyAndRefresh(true, true, true, *files.toTypedArray())
        }
    }
}
