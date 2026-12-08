package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsDataStorage
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.core.model.ModulePath
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

/**
 * Where the IDE looks for the generated Compose accessors (docs/ide/overview.md, "How the IDE keeps in sync"):
 *
 * - "The IDE looks for the generated accessors in the module's build directory as the last Gradle sync reported it,
 *   so a custom `layout.buildDirectory` is supported; before the first sync it assumes `build/`."
 * - "A Gradle project sync is used only if a module has no generated accessors yet" – so a module with a custom build
 *   directory and existing accessors must not look like one without accessors.
 *
 * The Gradle sync result is stored the way the IntelliJ Gradle plugin stores it: the root `ExternalProject` model as a
 * child of the project's data node under `ExternalProjectDataCache.KEY`, in the project's external data storage.
 */
internal class ModuleBuildDirsTest : BasePlatformTestCase() {

    private val gradle = ProjectSystemId("GRADLE")
    private val app = ModulePath.parse(":app")
    private val design = ModulePath.parse(":core:design")
    private val lib = ModulePath.parse(":lib")

    private val base: Path get() = Path.of(project.basePath!!)
    private val outDir: Path get() = base.resolve("out-kmpres-test")

    override fun tearDown() {
        try {
            store(null)
            @OptIn(kotlin.io.path.ExperimentalPathApi::class)
            outDir.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    /** Stores a sync result for the build at the project root; [root] `null` stores one without a Gradle model. */
    private fun store(root: DefaultExternalProject?) {
        val data = ProjectData(gradle, "test", base.toString(), base.toString())
        val node = DataNode(ProjectKeys.PROJECT, data, null)
        if (root != null) node.createChild(ExternalProjectDataCache.KEY, root)
        ExternalProjectsDataStorage.getInstance(project).update(InternalExternalProjectInfo(gradle, base.toString(), node))
    }

    private fun gradleProject(path: String, buildDir: Path, vararg children: DefaultExternalProject) = DefaultExternalProject().apply {
        setPath(path)
        setName(path.substringAfterLast(':').ifEmpty { "root" })
        setBuildDir(buildDir.toFile())
        children.forEach { addChildProject(it) }
    }

    /** A sync result in which `:app` and `:core:design` moved their build directories below [outDir]. */
    private fun storeCustomBuildDirs() = store(
        gradleProject(
            ":", base.resolve("build"),
            gradleProject(":app", outDir.resolve("app")),
            gradleProject(":core", base.resolve("core/build"), gradleProject(":core:design", outDir.resolve("design"))),
        ),
    )

    fun testCustomBuildDirectoriesFromTheLastSyncAreUsed() {
        storeCustomBuildDirs()

        assertEquals(outDir.resolve("app"), ModuleBuildDirs.of(project, app))
        assertEquals(outDir.resolve("design"), ModuleBuildDirs.of(project, design))
        assertEquals(base.resolve("build"), ModuleBuildDirs.of(project, ModulePath.parse(":")))
    }

    fun testWithoutASyncResultTheDefaultBuildDirectoryIsAssumed() {
        assertEquals(base.resolve("app/build"), ModuleBuildDirs.of(project, app))
        assertEquals(base.resolve("core/design/build"), ModuleBuildDirs.of(project, design))
    }

    fun testASyncResultWithoutTheGradleModelFallsBackToBuild() {
        store(null)

        assertEquals(base.resolve("app/build"), ModuleBuildDirs.of(project, app))
    }

    fun testAModuleMissingFromTheModelFallsBackToBuild() {
        storeCustomBuildDirs()

        assertEquals(base.resolve("lib/build"), ModuleBuildDirs.of(project, lib))
    }

    fun testAccessorsInACustomBuildDirectoryAreFoundSoNoProjectSyncIsNeeded() {
        storeCustomBuildDirs()
        val accessors = outDir.resolve("app").resolve(ComposeAccessorTasks.accessorDir("commonMain")).resolve("app/generated/resources")
        accessors.createDirectories()
        accessors.resolve("String0.commonMain.kt").writeText("// generated")

        val files = ProjectAccessorGradle(project).accessorFiles(app, "commonMain")

        assertEquals(setOf("app/generated/resources/String0.commonMain.kt".replace('/', File.separatorChar)), files)
        assertFalse(Files.exists(base.resolve("app/build")))
        assertNull(":lib has no generated accessors, which leads to a project sync", ProjectAccessorGradle(project).accessorFiles(lib, "commonMain"))
    }
}
