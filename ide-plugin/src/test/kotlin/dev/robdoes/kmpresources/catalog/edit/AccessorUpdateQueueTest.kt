package dev.robdoes.kmpresources.catalog.edit

import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.settings.KmpResourcesSettings.AccessorUpdateMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When the Compose `Res.*` accessors are regenerated after edits (docs/ide/settings.md, "Update Res accessors after
 * edits"; docs/ide/overview.md, "How the IDE keeps in sync"):
 *
 * - settings.md: "**Batched**: one run 1.5 s after the last edit, for all modules changed in the meantime.
 *   **Immediately**: the run starts right after each edit. **Off**: no Gradle run … In every mode only one run is in
 *   flight at a time."
 * - overview.md: "Gradle runs only the accessor tasks of the changed modules (`generateResourceAccessorsFor<SourceSet>`,
 *   for example `:app:generateResourceAccessorsForCommonMain`) … Only one run is in flight at a time; edits made
 *   during a run start one more run when it ends. A Gradle project sync is used only if a module has no generated
 *   accessors yet, the run fails, or the set of accessor files changes." and "The first edit in a new module – one
 *   without generated accessors yet … – therefore goes through a Gradle project sync" (the duration is not tested;
 *   where the accessors are looked for is tested in [ModuleBuildDirsTest]).
 *
 * Gradle and the clock are fakes: a run stays in flight until the test completes it, and time only passes in
 * [Clock.advance].
 */
internal class AccessorUpdateQueueTest {

    private val app = ModulePath.parse(":app")
    private val lib = ModulePath.parse(":lib")
    private val design = ModulePath.parse(":core:design")

    /** Virtual clock: scheduled actions run only when [advance] passes their time. */
    private class Clock : DelayScheduler {
        private class Task(val at: Long, val action: () -> Unit) {
            var cancelled = false
        }

        private var now = 0L
        private val tasks = mutableListOf<Task>()

        val waiting: Int get() = tasks.count { !it.cancelled }

        override fun schedule(delayMillis: Long, action: () -> Unit): () -> Unit {
            val task = Task(now + delayMillis, action)
            tasks += task
            return { task.cancelled = true }
        }

        fun advance(millis: Long) {
            now += millis
            while (true) {
                val due = tasks.firstOrNull { !it.cancelled && it.at <= now } ?: return
                tasks.remove(due)
                due.action()
            }
        }
    }

    /** Fake Gradle: records runs and syncs; both stay in flight until [completeRun] / [completeSync]. */
    private class FakeGradle : AccessorGradle {
        val files = mutableMapOf<Pair<ModulePath, String>, Set<String>>()
        val runs = mutableListOf<List<String>>()
        val refreshed = mutableListOf<Collection<ModulePath>>()
        var syncs = 0
        private val runCallbacks = ArrayDeque<(Boolean) -> Unit>()
        private val syncCallbacks = ArrayDeque<(Boolean) -> Unit>()

        /** What the run writes: accessor files per directory after the run (default: unchanged). */
        var writes: Map<Pair<ModulePath, String>, Set<String>> = emptyMap()

        override fun accessorFiles(module: ModulePath, sourceSet: String): Set<String>? = files[module to sourceSet]

        override fun runTasks(tasks: List<String>, onDone: (Boolean) -> Unit) {
            runs += tasks
            runCallbacks += onDone
        }

        override fun refresh(modules: Collection<ModulePath>) {
            refreshed += modules
        }

        override fun syncProject(onDone: (Boolean) -> Unit) {
            syncs++
            syncCallbacks += onDone
        }

        fun completeRun(success: Boolean) {
            files.putAll(writes)
            runCallbacks.removeFirst()(success)
        }

        fun completeSync() = syncCallbacks.removeFirst()(true)

        val inFlight: Int get() = runCallbacks.size + syncCallbacks.size
    }

    private val clock = Clock()
    private val gradle = FakeGradle().apply {
        listOf(app to "commonMain", app to "androidMain", lib to "commonMain", design to "commonMain")
            .forEach { files[it] = setOf("dev/app/generated/resources/String0.${it.second}.kt") }
    }
    private var mode = AccessorUpdateMode.BATCHED
    private val queue = AccessorUpdateQueue({ mode }, DELAY, clock, gradle)

    private fun task(module: ModulePath, sourceSet: String) = ComposeAccessorTasks.taskPath(module, sourceSet)

    @Test
    fun threeEditsInQuickSuccessionStartOneRunWithTheUnionOfModules() {
        queue.request(mapOf(app to setOf("commonMain")))
        clock.advance(500)
        queue.request(mapOf(lib to setOf("commonMain")))
        clock.advance(500)
        queue.request(mapOf(app to setOf("androidMain"), design to setOf("commonMain")))
        clock.advance(DELAY - 1)
        assertEquals("the delay restarts with every edit", emptyList<List<String>>(), gradle.runs)

        clock.advance(1)

        assertEquals(
            listOf(listOf(task(app, "androidMain"), task(app, "commonMain"), task(design, "commonMain"), task(lib, "commonMain"))),
            gradle.runs,
        )
        gradle.completeRun(true)
        clock.advance(10 * DELAY)
        assertEquals("exactly one run", 1, gradle.runs.size)
        assertEquals("no project sync", 0, gradle.syncs)
    }

    @Test
    fun aSuccessfulRunRefreshesTheGeneratedDirectoriesOfItsModules() {
        mode = AccessorUpdateMode.IMMEDIATELY
        queue.request(mapOf(app to setOf("commonMain"), lib to setOf("commonMain")))

        gradle.completeRun(true)

        assertEquals(listOf(setOf(app, lib)), gradle.refreshed.map { it.toSet() })
        assertEquals(0, gradle.syncs)
    }

    @Test
    fun aFailingRunFallsBackToAProjectSync() {
        mode = AccessorUpdateMode.IMMEDIATELY
        queue.request(mapOf(app to setOf("commonMain")))

        gradle.completeRun(false)

        assertEquals(1, gradle.syncs)
    }

    @Test
    fun aModuleWithoutGeneratedAccessorsUsesAProjectSyncInsteadOfTheTasks() {
        mode = AccessorUpdateMode.IMMEDIATELY
        val fresh = ModulePath.parse(":fresh")

        queue.request(mapOf(app to setOf("commonMain"), fresh to setOf("commonMain")))

        assertEquals("the IDE does not know the accessor directory as a source root yet", 1, gradle.syncs)
        assertEquals(emptyList<List<String>>(), gradle.runs)
    }

    @Test
    fun aChangedSetOfAccessorFilesAlsoUsesAProjectSync() {
        mode = AccessorUpdateMode.IMMEDIATELY
        // The 101st string: a second chunk file, so the resource collectors must be regenerated too.
        gradle.writes = mapOf((app to "commonMain") to setOf("dev/app/generated/resources/String0.commonMain.kt", "dev/app/generated/resources/String1.commonMain.kt"))
        queue.request(mapOf(app to setOf("commonMain")))

        gradle.completeRun(true)

        assertEquals(1, gradle.syncs)
    }

    @Test
    fun offStartsNoGradleRun() {
        mode = AccessorUpdateMode.OFF

        queue.request(mapOf(app to setOf("commonMain")))
        clock.advance(10 * DELAY)

        assertEquals(emptyList<List<String>>(), gradle.runs)
        assertEquals(0, gradle.syncs)
        assertEquals(0, clock.waiting)
    }

    @Test
    fun immediatelyStartsTheRunWithoutDelay() {
        mode = AccessorUpdateMode.IMMEDIATELY

        queue.request(mapOf(app to setOf("commonMain")))

        assertEquals("no time has passed", listOf(listOf(task(app, "commonMain"))), gradle.runs)
        assertEquals(0, clock.waiting)
    }

    @Test
    fun aRunInFlightIsNeverJoinedByASecondRun() {
        mode = AccessorUpdateMode.IMMEDIATELY
        queue.request(mapOf(app to setOf("commonMain")))
        queue.request(mapOf(lib to setOf("commonMain")))
        queue.request(mapOf(design to setOf("commonMain")))

        assertEquals("one run in flight", 1, gradle.inFlight)
        assertEquals(1, gradle.runs.size)

        gradle.completeRun(true)

        assertEquals("one follow-up run with the edits made meanwhile", listOf(task(design, "commonMain"), task(lib, "commonMain")), gradle.runs[1])
        assertEquals(1, gradle.inFlight)
    }

    @Test
    fun aBatchedFollowUpWaitsForTheRunAndThenForTheDelay() {
        queue.request(mapOf(app to setOf("commonMain")))
        clock.advance(DELAY)
        queue.request(mapOf(lib to setOf("commonMain")))
        clock.advance(10 * DELAY)
        assertEquals("no second run while the first is in flight", 1, gradle.runs.size)

        gradle.completeRun(true)
        clock.advance(DELAY - 1)
        assertEquals(1, gradle.runs.size)
        clock.advance(1)

        assertEquals(listOf(task(lib, "commonMain")), gradle.runs[1])
    }

    @Test
    fun aFallbackSyncInFlightAlsoBlocksTheNextRun() {
        mode = AccessorUpdateMode.IMMEDIATELY
        queue.request(mapOf(app to setOf("commonMain")))
        gradle.completeRun(false)
        assertEquals(1, gradle.syncs)

        queue.request(mapOf(lib to setOf("commonMain")))
        assertEquals("the sync is still running", 1, gradle.runs.size)

        gradle.completeSync()
        assertEquals(listOf(task(lib, "commonMain")), gradle.runs[1])
    }

    @Test
    fun taskPathsFollowTheComposeNamingForRootAndNestedModules() {
        assertEquals(":generateResourceAccessorsForCommonMain", ComposeAccessorTasks.taskPath(ModulePath.parse(":"), "commonMain"))
        assertEquals(":core:design:generateResourceAccessorsForAndroidMain", ComposeAccessorTasks.taskPath(design, "androidMain"))
        assertEquals(":app:generateResourceAccessorsForMain", ComposeAccessorTasks.taskPath(app, "main"))
        // Relative to the module's build directory (ModuleBuildDirs), like Compose's layout.buildDirectory.dir(RES_GEN_DIR/...).
        assertEquals("generated/compose/resourceGenerator/kotlin/commonMainResourceAccessors", ComposeAccessorTasks.accessorDir("commonMain"))
    }

    private companion object {
        const val DELAY = 1_500L
    }
}
