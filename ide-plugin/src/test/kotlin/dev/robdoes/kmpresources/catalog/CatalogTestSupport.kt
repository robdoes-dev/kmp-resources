package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import dev.robdoes.kmpresources.settings.KmpResourcesProjectSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path

/**
 * Points the (shared) light test project at a catalog of the test's own and waits until the service has loaded it.
 *
 * Must be called off the EDT (tests override `runInDispatchThread() = false`), because loading needs a read action
 * and the EDT collectors of the service.
 */
internal object CatalogTestSupport {

    /** Writes [yaml] to a fresh temp directory, uses it as the catalog and returns the loaded state. */
    fun useCatalog(project: Project, yaml: String): CatalogState.Loaded {
        val file = Files.createTempDirectory("kmpres").resolve("kmp-resources.yml")
        Files.writeString(file, yaml.trimIndent())
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)
        select(project, file)
        return await(project) { it is CatalogState.Loaded && it.baseFile.parent.name == file.parent.fileName.toString() } as CatalogState.Loaded
    }

    /** Uses a catalog path that does not exist, so the project behaves as if it had no catalog. */
    fun useNoCatalog(project: Project) {
        val file = Files.createTempDirectory("kmpres-none").resolve("kmp-resources.yml")
        select(project, file)
        await(project) { it is CatalogState.Missing && it.expectedPath == file.toString() }
    }

    private fun select(project: Project, file: Path) {
        KmpResourcesProjectSettings.getInstance(project).state.catalogPath = file.toString()
        KmpCatalogService.getInstance(project).requestReload()
    }

    private fun await(project: Project, predicate: (CatalogState) -> Boolean): CatalogState = runBlocking {
        withTimeout(15_000) { KmpCatalogService.getInstance(project).state.first(predicate) }
    }
}
