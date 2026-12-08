package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.util.concurrency.AppExecutorUtil
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.settings.KmpResourcesSettings
import dev.robdoes.kmpresources.settings.KmpResourcesSettings.AccessorUpdateMode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * Names and directories of the Compose Multiplatform Gradle tasks that generate the `Res.*` accessors of one source
 * set. They are the same in every supported Compose version (1.7.3 to 1.13.0):
 *
 * - The task `generateResourceAccessorsFor<SourceSet>` is registered for every Kotlin source set and writes
 *   `<build dir>/generated/compose/resourceGenerator/kotlin/<sourceSet>ResourceAccessors` (deleted and rewritten on
 *   every run; `<build dir>` is the module's `layout.buildDirectory`, see [ModuleBuildDirs]). It depends on the tasks that convert `src/<sourceSet>/composeResources`.
 *   Source: https://github.com/JetBrains/compose-multiplatform/blob/v1.13.0/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources/ComposeResourcesGeneration.kt
 *   (`configureResourceAccessorsGeneration`, `getResourceAccessorsGenerationTaskName`; identical in v1.7.3), and
 *   `RES_GEN_DIR` in .../resources/ComposeResources.kt.
 * - The actual resource collectors (`generateActualResourceCollectorsFor<Target>`) only read the *file names* of the
 *   accessor directories (`String0.commonMain.kt` → `_collectCommonMainString0Resources`), one file per 100
 *   resources. Renaming, adding or removing an entry therefore only changes them when the set of accessor files
 *   changes. Source: .../resources/GenerateResourceCollectorsTask.kt (`GenerateActualResourceCollectorsTask`) and
 *   `ITEMS_PER_FILE_LIMIT` in .../resources/GeneratedResClassSpec.kt.
 * - All these tasks are `IdeaImportTask`s that Compose hooks into KGP's `prepareKotlinIdeaImport`, which is why a
 *   Gradle project sync regenerates them. `prepareKotlinIdeaImport` itself is not run here: in Kotlin Multiplatform
 *   modules it also depends on the commonizer, CInterop metadata, CocoaPods and SwiftPM import tasks.
 *   Sources: .../resources/ComposeResourcesGeneration.kt ("setup task execution during IDE import"),
 *   .../compose/internal/constants.kt (`IDEA_IMPORT_TASK_NAME`), and
 *   https://github.com/JetBrains/kotlin/blob/master/libraries/tools/kotlin-gradle-plugin/src/common/kotlin/org/jetbrains/kotlin/gradle/plugin/ide/PrepareKotlinIdeaImportTask.kt
 */
internal object ComposeAccessorTasks {

    /** Generated sources of the Compose resources plugin, relative to the module's build directory (`RES_GEN_DIR`). */
    const val GENERATED_DIR = "generated/compose/resourceGenerator"

    /** Gradle task path of the accessor task of [sourceSet] in [module], e.g. `:app:generateResourceAccessorsForCommonMain`. */
    fun taskPath(module: ModulePath, sourceSet: String): String {
        val task = "generateResourceAccessorsFor" + sourceSet.replaceFirstChar { if (it.isLowerCase()) it.uppercaseChar() else it }
        return if (module.value == ModulePath.ROOT) ":$task" else "${module.value}:$task"
    }

    /** The directory the accessor task of [sourceSet] writes, relative to the module's build directory. */
    fun accessorDir(sourceSet: String): String = "$GENERATED_DIR/kotlin/${sourceSet}ResourceAccessors"
}

/** What [AccessorUpdateQueue] needs from Gradle and the file system; replaceable in tests. */
internal interface AccessorGradle {

    /** The files in the accessor directory of [sourceSet] in [module] (relative paths), or `null` if it does not exist. */
    fun accessorFiles(module: ModulePath, sourceSet: String): Set<String>?

    /** Runs the Gradle [tasks] in one build; [onDone] receives whether it succeeded. */
    fun runTasks(tasks: List<String>, onDone: (Boolean) -> Unit)

    /** Refreshes the generated Compose sources of [modules] in the VFS, so the editor sees the new accessors. */
    fun refresh(modules: Collection<ModulePath>)

    /** Starts a Gradle project sync; [onDone] receives whether it succeeded. */
    fun syncProject(onDone: (Boolean) -> Unit)
}

/** Runs an action after a delay; returns a function that cancels it. Replaceable in tests (virtual clock). */
internal fun interface DelayScheduler {
    fun schedule(delayMillis: Long, action: () -> Unit): () -> Unit
}

/**
 * Regenerates the Compose `Res.*` accessors after catalog edits changed resource names, without a full Gradle
 * project sync:
 *
 * - Requests are collected per module and source set. In [AccessorUpdateMode.BATCHED] one run starts [delayMillis]
 *   after the last request, with the union of all requested modules; in [AccessorUpdateMode.IMMEDIATELY] a run starts
 *   right away; in [AccessorUpdateMode.OFF] nothing happens.
 * - At most one run is in flight. Requests arriving during a run are queued and start one follow-up run when it ends.
 * - A run executes only the accessor tasks ([ComposeAccessorTasks.taskPath]) and refreshes the generated directories.
 *   It falls back to a Gradle project sync when a module has no generated accessors yet (the IDE does not know the
 *   directory as a source root), when the task run fails, or when the set of accessor files changed (then the
 *   resource collectors are out of date too).
 */
internal class AccessorUpdateQueue(
    private val mode: () -> AccessorUpdateMode,
    private val delayMillis: Long,
    private val scheduler: DelayScheduler,
    private val gradle: AccessorGradle,
) {
    private val lock = Any()
    private val pending = sortedMapOf<ModulePath, Set<String>>()
    private var running = false
    private var cancelTimer: (() -> Unit)? = null

    /** Requests new accessors for [changes] (module → source sets whose `composeResources` changed names). */
    fun request(changes: Map<ModulePath, Set<String>>) {
        if (changes.isEmpty()) return
        val mode = mode()
        if (mode == AccessorUpdateMode.OFF) return
        val startNow = synchronized(lock) {
            changes.forEach { (module, sourceSets) -> pending.merge(module, sourceSets) { a, b -> a + b } }
            when {
                running -> false // the follow-up run is started by finish()
                mode == AccessorUpdateMode.IMMEDIATELY -> {
                    stopTimer()
                    true
                }
                else -> {
                    restartTimer()
                    false
                }
            }
        }
        if (startNow) start()
    }

    /** Drops queued requests and a waiting timer (the project is closing). */
    fun cancel() = synchronized(lock) {
        stopTimer()
        pending.clear()
    }

    /** Must hold [lock]. */
    private fun stopTimer() {
        cancelTimer?.invoke()
        cancelTimer = null
    }

    /** Must hold [lock]. */
    private fun restartTimer() {
        stopTimer()
        cancelTimer = scheduler.schedule(delayMillis) { start() }
    }

    private fun start() {
        val batch = synchronized(lock) {
            if (running || pending.isEmpty()) return
            running = true
            cancelTimer = null
            pending.toSortedMap().also { pending.clear() }
        }
        try {
            run(batch)
        } catch (e: Exception) {
            finish()
            throw e
        }
    }

    private fun run(batch: Map<ModulePath, Set<String>>) {
        val targets = batch.flatMap { (module, sourceSets) -> sourceSets.sorted().map { module to it } }
        val before = targets.associateWith { (module, sourceSet) -> gradle.accessorFiles(module, sourceSet) }
        if (before.values.any { it == null }) {
            gradle.syncProject { finish() }
            return
        }
        gradle.runTasks(targets.map { (module, sourceSet) -> ComposeAccessorTasks.taskPath(module, sourceSet) }) { success ->
            gradle.refresh(batch.keys)
            val filesChanged = before.any { (target, files) -> gradle.accessorFiles(target.first, target.second) != files }
            if (!success || filesChanged) gradle.syncProject { finish() } else finish()
        }
    }

    private fun finish() {
        val next = synchronized(lock) {
            running = false
            if (pending.isEmpty()) return
            mode().also { mode ->
                when (mode) {
                    AccessorUpdateMode.OFF -> pending.clear()
                    AccessorUpdateMode.BATCHED -> restartTimer()
                    AccessorUpdateMode.IMMEDIATELY -> Unit
                }
            }
        }
        if (next == AccessorUpdateMode.IMMEDIATELY) start()
    }
}

/** The project's [AccessorUpdateQueue], using Gradle and the settings' [KmpResourcesSettings.Options.accessorUpdateMode]. */
@Service(Service.Level.PROJECT)
internal class ResAccessorUpdates(project: Project) : Disposable {

    private val queue = AccessorUpdateQueue(
        mode = { KmpResourcesSettings.getInstance().state.accessorUpdateMode },
        delayMillis = BATCH_DELAY_MILLIS,
        scheduler = { delay, action ->
            val future = AppExecutorUtil.getAppScheduledExecutorService().schedule({ if (!project.isDisposed) action() }, delay, TimeUnit.MILLISECONDS)
            val cancel: () -> Unit = { future.cancel(false) }
            cancel
        },
        gradle = ProjectAccessorGradle(project),
    )

    /** See [AccessorUpdateQueue.request]. */
    fun request(changes: Map<ModulePath, Set<String>>) = queue.request(changes)

    override fun dispose() = queue.cancel()

    companion object {
        /** Quiet time after the last edit before a batched run starts. */
        const val BATCH_DELAY_MILLIS = 1_500L

        fun getInstance(project: Project): ResAccessorUpdates = project.service()
    }
}

/** [AccessorGradle] backed by [GradleResourceSync] and the modules' build directories ([ModuleBuildDirs]). */
internal class ProjectAccessorGradle(private val project: Project) : AccessorGradle {

    private fun buildDir(module: ModulePath): Path? = ModuleBuildDirs.of(project, module)

    override fun accessorFiles(module: ModulePath, sourceSet: String): Set<String>? {
        val dir = buildDir(module)?.resolve(ComposeAccessorTasks.accessorDir(sourceSet))?.takeIf { it.isDirectory() } ?: return null
        return Files.walk(dir).use { paths -> paths.filter { it.isRegularFile() }.map { it.relativeTo(dir).toString() }.toList().toSet() }
    }

    override fun runTasks(tasks: List<String>, onDone: (Boolean) -> Unit) {
        if (project.basePath == null) return onDone(false)
        GradleResourceSync.runTasks(project, tasks, onDone)
    }

    override fun refresh(modules: Collection<ModulePath>) {
        val dirs = modules.mapNotNull { buildDir(it)?.resolve(ComposeAccessorTasks.GENERATED_DIR) }
            .mapNotNull { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }
        if (dirs.isNotEmpty()) VfsUtil.markDirtyAndRefresh(false, true, true, *dirs.toTypedArray())
    }

    override fun syncProject(onDone: (Boolean) -> Unit) {
        if (project.basePath == null) return onDone(false)
        GradleResourceSync.syncProject(project, onDone)
    }
}
