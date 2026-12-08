package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import dev.robdoes.kmpresources.catalog.ignore.IgnoreFiles
import dev.robdoes.kmpresources.core.generate.ModuleGenerationPlan
import dev.robdoes.kmpresources.core.generate.ModuleSync
import dev.robdoes.kmpresources.core.generate.ModuleXmlFile
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.generate.SyncAction
import dev.robdoes.kmpresources.core.generate.SyncOptions
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.core.model.Catalog
import dev.robdoes.kmpresources.core.model.ComposeResourcesOutput
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.model.ResourceType
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.validate.ValidationContext
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogProblem
import java.io.IOException
import java.nio.file.Path

/**
 * Outcome of [GeneratedResources.regenerate].
 *
 * @property written files created or rewritten, as `<module>/<path in module>`.
 * @property files the files that were written (for saving them again after undo / redo).
 * @property deleted generated files removed because the catalog no longer produces them.
 * @property skipped human-readable reasons for files and modules that were left untouched (hand edits, problems).
 * @property gradleFallback modules the IDE could not generate itself (unknown directory or resource platform); they
 *   are left to the Gradle task `kmpResourcesSync`.
 * @property accessorsChanged Compose Multiplatform modules whose set of resource names changed, so their generated
 *   `Res.*` accessors are out of date until the Compose Gradle tasks run again.
 * @property accessorSourceSets for each module in [accessorsChanged], the source sets (directory names below `src/`)
 *   whose `composeResources` hold the module's generated XML before or after the change; their accessor tasks must
 *   run (see [ComposeAccessorTasks]).
 * @property buildOutputChanges files written or deleted in the build-directory output of Compose modules with
 *   `settings.composeResourcesOutput: build` (see [ComposeBuildOutputFiles]); not IDE documents, so undo and redo
 *   restore them from these changes.
 * @property buildOutputRoots the build-directory output roots of the modules in [buildOutputChanges], for a VFS refresh.
 */
internal data class GenerationReport(
    val written: List<String> = emptyList(),
    val files: List<VirtualFile> = emptyList(),
    val deleted: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val gradleFallback: List<ModulePath> = emptyList(),
    val accessorsChanged: List<ModulePath> = emptyList(),
    val accessorSourceSets: Map<ModulePath, Set<String>> = emptyMap(),
    val buildOutputChanges: List<BuildOutputChange> = emptyList(),
    val buildOutputRoots: List<Path> = emptyList(),
)

/**
 * Generates the string resource XML of modules inside the IDE, so a catalog edit and the XML it produces are written
 * in one undoable command and no Gradle run (with `-Pmod=…`, which invalidates the configuration cache) is needed.
 *
 * What happens to each file is decided by core's [ModuleSync], the same decision the Gradle task
 * `generateKmpResources` carries out; this class only reads the files (including unsaved editor content) and applies
 * the decision through IDE documents and the VFS:
 * - only files carrying the KMP Resources marker are written or deleted,
 * - a generated file edited by hand (its semantic hash no longer matches its marker) is never overwritten unless
 *   `overwriteModified` is set; a hand edit that already matches the catalog only gets a fresh marker,
 * - files are only rewritten when their semantic content or marker changes,
 * - files listed in `.kmpresourcesignore` are never touched; a directory whose planned names clash with an ignored
 *   file is skipped,
 * - generated files the catalog no longer produces are deleted, also when the module has no entries left,
 * - modules with catalog errors are skipped and keep their files.
 * Instead of the Gradle backup directory, the IDE's undo and local history keep the previous content.
 *
 * The IDE does not know which Gradle plugins a module applies, which is what the Gradle plugin uses to choose between
 * Compose Multiplatform and Android resources. It therefore only generates a module that already contains generated
 * files of exactly one platform (written by an earlier Gradle or IDE run); their location tells platform and source
 * set. All other modules (new modules, modules whose directory is unknown) are reported in
 * [GenerationReport.gradleFallback].
 *
 * With `settings.composeResourcesOutput: build`, the XML of Compose Multiplatform modules lives in the module's build
 * directory (`<build dir>/generated/kmpResources`, [ComposeBuildOutputFiles]; the build directory comes from
 * [buildDirectory]). A module whose output there already holds generated files (written by an earlier Gradle run or
 * IDE edit) is a Compose module and is generated by the IDE into that directory, with the same files, content and
 * marker the Gradle plugin writes there: the decision covers the hand-written and ignored XML in `src/` plus the files
 * in the build directory, generated files there are overwritten even if edited by hand (as Gradle does), and nothing in
 * `src/` is touched (generated files left in `src/` are for the Gradle plugin to delete). A Compose module without
 * such output yet (never built with the setting) is reported in [GenerationReport.gradleFallback]; so is one whose
 * generated files are still only in `src/`. The written files are not documents: they are listed in
 * [GenerationReport.buildOutputChanges] for undo and redo.
 *
 * For the same reason the IDE does not know the module's Compose Multiplatform version, which decides whether BCP 47
 * folders (`values-b+zh+Hant`) work (Compose 1.12+). It writes them only into a module that already has such a folder
 * (so its Compose reads them); otherwise the locale is reported as skipped and left to `kmpResourcesSync`.
 *
 * @property buildDirectory the build directory (`layout.buildDirectory`) of a module, see [ModuleBuildDirs]; replaceable
 *   in tests.
 * @property moduleDirectory the project directory of a module; replaceable in tests.
 */
internal class GeneratedResources(
    private val project: Project,
    private val buildDirectory: (ModulePath) -> Path? = { ModuleBuildDirs.of(project, it) },
    private val moduleDirectory: (ModulePath) -> VirtualFile? = { ProjectModules.directory(project, it) },
) {

    /**
     * The catalog errors that block generation, by module: problems scoped to the module plus catalog-wide ones, as
     * in the Gradle task. Pure computation; call it off the EDT before the write command.
     */
    fun blockingProblems(catalog: Catalog, modules: Collection<ModulePath>, fileNames: CatalogFileNames, layout: CatalogLayout): Map<ModulePath, List<CatalogProblem>> {
        if (modules.isEmpty()) return emptyMap()
        val errors = CatalogValidator(fileNames).validate(catalog, ValidationContext(layout = layout))
            .filter { it.severity == CatalogProblem.Severity.ERROR }
        return modules.associateWith { module -> errors.filter { it.modules.isEmpty() || module in it.modules } }
            .filterValues { it.isNotEmpty() }
    }

    /**
     * Brings the generated files of [modules] in line with [catalog]. Must run inside a write command, which then
     * also undoes the file changes.
     *
     * @param previous the catalog before the change, to detect changed `Res.*` accessor names; `null` if unknown
     *   (then every Compose Multiplatform module counts as changed).
     * @param catalogFileName catalog file name written into the marker.
     * @param blocked modules not to generate because of catalog errors (see [blockingProblems]).
     * @param overwriteModified also overwrite generated files edited by hand (discarding the edit).
     */
    fun regenerate(
        previous: Catalog?,
        catalog: Catalog,
        modules: Collection<ModulePath>,
        catalogFileName: String,
        blocked: Map<ModulePath, List<CatalogProblem>> = emptyMap(),
        overwriteModified: Boolean = false,
    ): GenerationReport {
        val rules = IgnoreRules.parse(IgnoreFiles.read(project))
        var report = GenerationReport()
        for (module in modules.distinct().sorted()) {
            val dir = moduleDirectory(module)
            // With settings.composeResourcesOutput: build, the XML of Compose modules lives in the build directory.
            val toBuild = catalog.settings.composeResourcesOutput == ComposeResourcesOutput.BUILD
            val buildRun = if (dir != null && toBuild) {
                buildDirectory(module)?.let { ModuleRun(module, dir, ResourcePlatform.COMPOSE, rules, ComposeBuildOutputFiles(it.resolve(ComposeBuildOutputFiles.OUTPUT_DIR))) }
            } else {
                null
            }
            // An unreadable build directory counts as not built: Gradle then generates the module.
            val buildFiles = try {
                buildRun?.files()?.takeIf { buildRun.hasGeneratedBuildFiles() }
            } catch (_: IOException) {
                null
            }
            val target = when {
                dir == null -> null
                buildRun != null && buildFiles != null -> buildRun.buildTarget()
                else -> detectTarget(dir)
            }
            // A Compose module that was never generated into the build directory (no output there yet, or its generated
            // files are still only in src/): only Gradle knows that it applies Compose and registers the directory, so
            // the first generation is left to Gradle. The IDE never writes such a module's XML into src/; Gradle also
            // deletes the generated files left there.
            val composeNotBuilt = toBuild && buildFiles == null && target?.platform == ResourcePlatform.COMPOSE
            if (dir == null || target == null || composeNotBuilt) {
                report = report.copy(gradleFallback = report.gradleFallback + module)
                continue
            }
            val problems = blocked[module].orEmpty()
            if (problems.isNotEmpty()) {
                report = report.copy(skipped = report.skipped + message("generate.skipped.problems", module.value, problems.joinToString("; ") { it.message }))
                continue
            }
            val run = if (buildRun != null && buildFiles != null) buildRun else ModuleRun(module, dir, target.platform, rules)
            val files = buildFiles ?: run.files()
            // Without the module's Compose version, BCP 47 folders are only written where one already exists.
            val supportsScripts = target.platform != ResourcePlatform.COMPOSE || ModuleSync.hasBcpFolders(files)
            val full = ResourceGenerator.plan(catalog, module, target.platform, target.sourceSet)
            val plan = if (supportsScripts) full else ResourceGenerator.plan(catalog, module, target.platform, target.sourceSet, composeSupportsScripts = false)
            val versionSkipped = full.files.filter { it.relativeDir !in plan.files.map { kept -> kept.relativeDir } }
                .map { message("generate.skipped.composeVersion", run.path(it.relativeDir), it.locale.value) }
            // Generated files in the build directory are rewritten by every build, so hand edits there are not kept
            // (the Gradle plugin's rule in ModuleWriter).
            val overwrite = overwriteModified || buildFiles != null
            report = run.apply(plan, files, catalogFileName, SyncOptions(catalog.settings.defaultFileName, overwrite), report)
            report = report.copy(skipped = report.skipped + versionSkipped)
            val previousPlan = if (target.platform == ResourcePlatform.COMPOSE) previous?.let { ResourceGenerator.plan(it, module, target.platform, target.sourceSet, supportsScripts) } else null
            if (target.platform == ResourcePlatform.COMPOSE && (previousPlan == null || accessorNames(previousPlan) != accessorNames(plan))) {
                // `src/<sourceSet>/composeResources/values…`: the source sets whose accessors change.
                val sourceSets = (plan.files + previousPlan?.files.orEmpty())
                    .mapNotNull { file -> file.relativeDir.split('/').takeIf { it.size > 2 && it[0] == "src" }?.get(1) }
                    .toSortedSet() + target.sourceSet
                report = report.copy(
                    accessorsChanged = report.accessorsChanged + module,
                    accessorSourceSets = report.accessorSourceSets + (module to sourceSets.toSortedSet()),
                )
            }
        }
        return report
    }

    /** Platform and default source set of a module, derived from its generated files. */
    private data class Target(val platform: ResourcePlatform, val sourceSet: String)

    /**
     * The platform whose `values*` directories hold generated (marker-carrying) files, or `null` if none or both do.
     * The source set follows the Gradle plugin's rule ([ModuleSync.chooseSourceSet]).
     */
    private fun detectTarget(moduleDir: VirtualFile): Target? {
        val sourceSets = moduleDir.findChild("src")?.children.orEmpty().filter { it.isDirectory }
        val platforms = ResourcePlatform.entries.filter { platform ->
            sourceSets.any { sourceSet -> valuesDirs(sourceSet, platform).any { values -> xmlFiles(values).any { isGenerated(it) } } }
        }
        val platform = platforms.singleOrNull() ?: return null
        val counts = sourceSets.associate { it.name to valuesDirs(it, platform).sumOf { values -> xmlFiles(values).size } }
        return Target(platform, ModuleSync.chooseSourceSet(platform, sourceSets.map { it.name }, counts))
    }

    /**
     * Reads and writes one module's files; the decision comes from [ModuleSync].
     *
     * @property buildOutput set for a Compose module with `settings.composeResourcesOutput: build`: of the files in
     *   `src/` only the hand-written and ignored ones take part, the generated ones are those in the build directory,
     *   and every write and delete goes there (as in the Gradle plugin's `ComposeBuildOutput` and `ModuleWriter`).
     */
    private inner class ModuleRun(
        private val module: ModulePath,
        private val moduleDir: VirtualFile,
        private val platform: ResourcePlatform,
        private val rules: IgnoreRules,
        private val buildOutput: ComposeBuildOutputFiles? = null,
    ) {
        /** The module's XML files in `src/` by path relative to the module directory. */
        private val byPath = linkedMapOf<String, VirtualFile>()

        /** Paths (in `src/` form) of the files of the last [files] call that come from the build directory. */
        private val buildPaths = mutableSetOf<String>()

        /** The files of the last [files] call. */
        private var lastFiles: List<ModuleXmlFile> = emptyList()

        /**
         * All XML files in the module's `values*` directories of [platform], for [ModuleSync.decide]. With a
         * [buildOutput]: the hand-written and ignored files of `src/`, plus the files of the build directory whose path
         * no such `src/` file takes (the copy of the `src/` file replaces them; `ComposeBuildOutput.syncFiles`).
         */
        fun files(): List<ModuleXmlFile> {
            val source = moduleDir.findChild("src")?.children.orEmpty().filter { it.isDirectory }.sortedBy { it.name }
                .flatMap { valuesDirs(it, platform).sortedBy { dir -> dir.name } }
                .flatMap(::xmlFiles)
                .mapNotNull { file ->
                    val relative = VfsUtilCore.getRelativePath(file, moduleDir) ?: file.name
                    val xml = ModuleXmlFile(relative, text(file), isIgnored(file))
                    // With build output, generated files left in src/ take no part: Compose no longer reads them.
                    if (buildOutput != null && !xml.ignored && ResourceXml.readMarker(xml.text) != null) return@mapNotNull null
                    byPath[relative] = file
                    xml
                }
            val output = buildOutput ?: return source.also { lastFiles = it }
            val taken = source.map { it.path }.toSet()
            val generated = output.xmlFiles().filter { it.path !in taken }
            buildPaths.clear()
            buildPaths += generated.map { it.path }
            return (source + generated).sortedBy { it.path }.also { lastFiles = it }
        }

        /** Whether the build-directory part of the last [files] call holds a generated file (the module was built). */
        fun hasGeneratedBuildFiles(): Boolean = ModuleSync.hasGeneratedFiles(lastFiles.filter { it.path in buildPaths })

        /**
         * Platform and source set of a module with [buildOutput]: Compose, and the source set chosen from the XML
         * files in `src/` and in the build directory together, as the Gradle plugin does
         * (`PlatformDetection.sourceSetFromDisk` with a `ComposeBuildOutput`).
         */
        fun buildTarget(): Target {
            val output = checkNotNull(buildOutput)
            val sourceSets = moduleDir.findChild("src")?.children.orEmpty().filter { it.isDirectory }
            val counts = sortedMapOf<String, Int>()
            sourceSets.forEach { sourceSet -> counts.merge(sourceSet.name, valuesDirs(sourceSet, platform).sumOf { xmlFiles(it).size }, Int::plus) }
            ModuleSync.xmlFileCounts(output.xmlFiles()).forEach { (sourceSet, count) -> counts.merge(sourceSet, count, Int::plus) }
            return Target(platform, ModuleSync.chooseSourceSet(platform, (sourceSets.map { it.name } + output.sourceSets()).distinct(), counts))
        }

        fun apply(plan: ModuleGenerationPlan, files: List<ModuleXmlFile>, catalogFileName: String, options: SyncOptions, report: GenerationReport): GenerationReport {
            val written = mutableListOf<String>()
            val writtenFiles = mutableListOf<VirtualFile>()
            val deleted = mutableListOf<String>()
            val skipped = mutableListOf<String>()
            val buildChanges = mutableListOf<BuildOutputChange>()
            val output = buildOutput
            for (action in ModuleSync.decide(plan, files, catalogFileName, options)) {
                if (output != null && (action is SyncAction.Write || action is SyncAction.Delete)) {
                    try {
                        if (action is SyncAction.Write) {
                            buildChanges += output.write(action.path, action.content)
                            written += buildPath(output, action.path)
                        } else if (action.path in buildPaths) {
                            // Only the files of the build directory carry the marker here; src/ is never touched.
                            buildChanges += output.delete(action.path)
                            deleted += buildPath(output, action.path)
                        }
                    } catch (e: IOException) {
                        skipped += message("generate.skipped.buildOutput", buildPath(output, action.path), e.message ?: e.javaClass.simpleName)
                    }
                    continue
                }
                when (action) {
                    is SyncAction.Write -> {
                        val file = byPath[action.path] ?: run {
                            val dir = VfsUtil.createDirectoryIfMissing(moduleDir, action.path.substringBeforeLast('/'))
                            dir.createChildData(this@GeneratedResources, action.path.substringAfterLast('/'))
                        }
                        if (write(file, action.content)) writtenFiles += file
                        written += path(action.path)
                    }
                    is SyncAction.Unchanged -> Unit
                    is SyncAction.Delete -> {
                        byPath.getValue(action.path).delete(this@GeneratedResources)
                        deleted += path(action.path)
                    }
                    is SyncAction.IgnoredDuplicates -> skipped +=
                        message("generate.skipped.ignored", path(action.path), action.names.joinToString(), action.ignoredFiles.joinToString(), IgnoreRules.FILE_NAME)
                    is SyncAction.ModifiedByHand -> skipped += message("generate.skipped.modified", path(action.path))
                    is SyncAction.AdoptionRequired -> skipped += message("generate.skipped.adoption", path(action.path))
                    is SyncAction.Conflict -> skipped += message("generate.skipped.conflict", path(action.path), action.fileNames.joinToString())
                    is SyncAction.Unreadable -> skipped += message("generate.skipped.unreadable", path(action.path), action.reason)
                    is SyncAction.OrphanModified -> skipped += message("generate.skipped.orphan", path(action.path))
                }
            }
            val changedRoot = output?.root?.takeIf { buildChanges.isNotEmpty() }
            if (changedRoot != null) ComposeBuildOutputFiles.refresh(listOf(changedRoot))
            return report.copy(
                written = report.written + written,
                files = report.files + writtenFiles,
                deleted = report.deleted + deleted,
                skipped = report.skipped + skipped,
                buildOutputChanges = report.buildOutputChanges + buildChanges,
                buildOutputRoots = report.buildOutputRoots + listOfNotNull(changedRoot),
            )
        }

        /** The build-directory file of [srcPath] for messages: relative to the module directory if inside it. */
        private fun buildPath(output: ComposeBuildOutputFiles, srcPath: String): String {
            val file = output.target(srcPath)
            val moduleRoot = moduleDir.toNioPathOrNull()
            return if (moduleRoot != null && file.startsWith(moduleRoot)) path(moduleRoot.relativize(file).joinToString("/")) else file.toString()
        }

        /** Writes [content] through the file's document; `false` if the file has no document. */
        private fun write(file: VirtualFile, content: String): Boolean {
            val documents = FileDocumentManager.getInstance()
            val document = documents.getDocument(file) ?: return false
            document.replaceMinimal(content)
            // Compose and Android read the resources from disk, and a Gradle run may start right after this command.
            SynchronousDocumentSave.save(document)
            return true
        }

        private fun isIgnored(file: VirtualFile): Boolean =
            !rules.isEmpty && IgnoreFiles.relativePath(project, file)?.let(rules::isIgnored) == true

        /** [relative] (to the module directory) prefixed with the module path, for messages. */
        fun path(relative: String): String = if (module.value == ModulePath.ROOT) relative else "${module.value}/$relative"
    }

    private fun valuesDirs(sourceSet: VirtualFile, platform: ResourcePlatform): List<VirtualFile> =
        sourceSet.findChild(platform.resourceDirName)?.children.orEmpty()
            .filter { it.isDirectory && it.name.startsWith(ResourcePlatform.VALUES) }

    private fun xmlFiles(dir: VirtualFile): List<VirtualFile> =
        dir.children.filter { !it.isDirectory && it.name.endsWith(".xml") }.sortedBy { it.name }

    private fun isGenerated(file: VirtualFile): Boolean = ResourceXml.readMarker(text(file)) != null

    /** The file's content, including unsaved editor changes (so unsaved hand edits count as hand edits). */
    private fun text(file: VirtualFile): String =
        FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)

    private companion object {
        /** The names Compose generates `Res.*` accessors for, by resource kind. */
        fun accessorNames(plan: ModuleGenerationPlan): Set<Pair<ResourceType, String>> =
            plan.files.flatMap { file -> file.elements.map { it.type to it.name } }.toSet()
    }
}

/** Replaces only the changed region of the document, so undo, caret and VCS gutter stay precise. */
internal fun Document.replaceMinimal(newText: String) {
    val old = charsSequence
    if (old.contentEquals(newText)) return
    var prefix = 0
    val max = minOf(old.length, newText.length)
    while (prefix < max && old[prefix] == newText[prefix]) prefix++
    var suffix = 0
    while (suffix < max - prefix && old[old.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
    replaceString(prefix, old.length - suffix, newText.substring(prefix, newText.length - suffix))
}
