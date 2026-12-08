package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.generate.ModuleXmlFile
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import java.io.File

/**
 * The build-directory output of a Compose Multiplatform module with `settings.composeResourcesOutput: build`.
 *
 * Compose Multiplatform reads a source set's resources from one directory only: `src/<sourceSet>/composeResources`,
 * or the directory registered with `compose.resources.customDirectory(sourceSet, provider)`, which *replaces* it
 * (`PrepareComposeResources.kt`, `registerPrepareComposeResourcesTask`, compose-multiplatform v1.13.0). The plugin
 * therefore registers `<root>/<sourceSet>/composeResources` for every source set and fills it with
 * - a copy of everything in `src/<sourceSet>/composeResources` (images, fonts, files, hand-written XML), except
 *   generated string files left over from [ComposeResourcesOutput.SOURCE][dev.robdoes.kmpresources.core.model.ComposeResourcesOutput.SOURCE],
 * - the generated string resource XML, which is never written into `src/`.
 *
 * Paths given to and returned by this class are relative to the module directory in the `src/` form
 * (`src/<sourceSet>/composeResources/values/strings.xml`), the form core's generator plans with; [target] maps them to
 * the build directory.
 *
 * @property moduleDir the module's project directory.
 * @property root the output root, `build/generated/kmpResources` of the module.
 * @property ignore `.kmpresourcesignore` rules; ignored files are copied like any other resource and never deleted.
 */
internal class ComposeBuildOutput(
    private val moduleDir: File,
    val root: File,
    private val ignore: IgnoreSupport?,
) {

    /** `src/<sourceSet>/composeResources/…` → `<root>/<sourceSet>/composeResources/…`. */
    fun target(srcPath: String): File = File(root, srcPath.removePrefix("$SRC/"))

    /** The directory Compose reads for [sourceSet] (registered with `customDirectory`). */
    fun sourceSetDir(sourceSet: String): File = File(root, "$sourceSet/${ResourcePlatform.COMPOSE.resourceDirName}")

    /** The `values*` directories below [root], sorted by path. */
    fun valuesDirs(): List<File> =
        root.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }
            .map { File(it, ResourcePlatform.COMPOSE.resourceDirName) }
            .flatMap { res -> res.listFiles { f -> f.isDirectory && f.name.startsWith(ResourcePlatform.VALUES) }.orEmpty().sortedBy { it.name } }

    /**
     * Generated files in the source tree, left over from source output: they carry the marker and are not ignored.
     * Compose no longer reads them; generation deletes them unless they were edited by hand.
     */
    fun sourceLeftovers(): List<File> =
        valuesDirs(moduleDir, ResourcePlatform.COMPOSE).flatMap { xmlFiles(it) }.filter { !isIgnored(it) && isGenerated(it) }

    /**
     * The files [dev.robdoes.kmpresources.core.generate.ModuleSync] decides on, in `src/` form: hand-written and
     * ignored XML of the source tree, plus the generated files in the build directory. A generated file whose path is
     * taken by a hand-written file of the source tree is left out; the copy of the hand-written file replaces it.
     */
    fun syncFiles(): List<ModuleXmlFile> {
        val source = sourceFiles()
        val taken = source.map { it.path }.toSet()
        val generated = valuesDirs().flatMap { xmlFiles(it) }
            .map { ModuleXmlFile("$SRC/" + it.relativeTo(root).invariantSeparatorsPath, it.readText()) }
            .filter { it.path !in taken }
        return (source + generated).sortedBy { it.path }
    }

    /** The hand-written and ignored XML files in the `values*` directories of `src/`, in `src/` form. */
    fun sourceFiles(): List<ModuleXmlFile> =
        valuesDirs(moduleDir, ResourcePlatform.COMPOSE).flatMap { xmlFiles(it) }
            .filter { isIgnored(it) || !isGenerated(it) }
            .map { ModuleXmlFile(it.relativeTo(moduleDir).invariantSeparatorsPath, it.readText(), isIgnored(it)) }

    /** Number of XML files per source set in the source tree and the build directory, for the source set choice. */
    fun xmlFileCounts(): Map<String, Int> {
        val counts = sortedMapOf<String, Int>()
        (valuesDirs(moduleDir, ResourcePlatform.COMPOSE) + valuesDirs()).forEach { values ->
            val sourceSet = values.parentFile.parentFile.name
            counts[sourceSet] = (counts[sourceSet] ?: 0) + xmlFiles(values).size
        }
        return counts
    }

    /**
     * Copies `src/<sourceSet>/composeResources` of every source set into [sourceSetDir] and removes what is no longer
     * there, keeping the generated string files. Files are only copied when size or modification time differ (the copy
     * keeps the modification time), so an unchanged module costs a directory walk.
     *
     * @return the copied and deleted files, relative to [root].
     */
    fun mirror(): List<String> {
        val changed = mutableListOf<String>()
        val expected = mutableSetOf<File>()
        File(moduleDir, SRC).listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.forEach { sourceSet ->
            val resources = File(sourceSet, ResourcePlatform.COMPOSE.resourceDirName)
            if (!resources.isDirectory) return@forEach
            val out = sourceSetDir(sourceSet.name)
            resources.walkTopDown().filter { it.isFile }.forEach { file ->
                val generatedLeftover = isValuesXml(file, resources) && !isIgnored(file) && isGenerated(file)
                if (ModuleWriter.isTempFileName(file.name) || generatedLeftover) return@forEach
                val copy = File(out, file.relativeTo(resources).path)
                expected += copy.absoluteFile
                if (!copy.isFile || copy.length() != file.length() || copy.lastModified() != file.lastModified()) {
                    file.copyTo(copy, overwrite = true)
                    copy.setLastModified(file.lastModified())
                    changed += copy.relativeTo(root).invariantSeparatorsPath
                }
            }
        }
        root.listFiles { f -> f.isDirectory }.orEmpty().forEach { sourceSetOut ->
            val resources = File(sourceSetOut, ResourcePlatform.COMPOSE.resourceDirName)
            sourceSetOut.walkBottomUp().forEach { file ->
                val keep = file.absoluteFile in expected || (isValuesXml(file, resources) && isGenerated(file))
                if (file.isFile && !keep && file.delete()) changed += file.relativeTo(root).invariantSeparatorsPath
                if (file.isDirectory && file.list().isNullOrEmpty()) file.delete()
            }
        }
        return changed
    }

    private fun isIgnored(file: File): Boolean = ignore?.isIgnored(file) == true

    private companion object {
        const val SRC = "src"

        fun xmlFiles(dir: File): List<File> = dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }

        /** Whether [file] is an XML file directly in a `values*` directory of [resources]. */
        fun isValuesXml(file: File, resources: File): Boolean =
            file.isFile && file.name.endsWith(".xml") && file.parentFile.name.startsWith(ResourcePlatform.VALUES) &&
                file.parentFile.parentFile == resources

        fun isGenerated(file: File): Boolean = runCatching { ResourceXml.readMarker(file.readText()) != null }.getOrDefault(false)
    }
}
