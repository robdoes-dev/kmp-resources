package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.robdoes.kmpresources.core.validate.CatalogValidator.Codes
import dev.robdoes.kmpresources.settings.KmpResourcesProjectSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files

internal class KmpCatalogServiceTest : BasePlatformTestCase() {

    private fun awaitState(predicate: (CatalogState) -> Boolean): CatalogState = runBlocking {
        withTimeout(15_000) { KmpCatalogService.getInstance(project).state.first(predicate) }
    }

    fun testLoadsCatalogWithProblemsAndReactsToChanges() {
        val dir = Files.createTempDirectory("kmpres")
        val catalogFile = dir.resolve("kmp-resources.yml")
        Files.writeString(
            catalogFile,
            """
            schemaVersion: 1
            defaultLocale: en-US
            locales: [en-US, de-DE]
            strings:
              ":auth/save": { modules: [":auth"], values: { en-US: "Save", de-DE: "Speichern" } }
              ":task/save": { modules: [":task"], values: { en-US: "Save", de-DE: "Sichern" } }
            """.trimIndent(),
        )
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(catalogFile)
        KmpResourcesProjectSettings.getInstance(project).state.catalogPath = catalogFile.toString()
        KmpCatalogService.getInstance(project).requestReload()

        val loaded = awaitState { it is CatalogState.Loaded } as CatalogState.Loaded
        assertEquals(setOf(":auth/save", ":task/save"), loaded.catalog.entries.keys)
        assertTrue(loaded.problemsById.getValue(":auth/save").any { it.code == Codes.NAME_CLASH })

        Files.writeString(catalogFile, "schemaVersion: 1\ndefaultLocale: en-US\nstrings: { broken: { type: nope } }\n")
        LocalFileSystem.getInstance().refreshNioFiles(listOf(catalogFile))
        val invalid = awaitState { it is CatalogState.Invalid } as CatalogState.Invalid
        assertTrue(invalid.problems.single().message.contains("Unknown type 'nope'"))
    }

    fun testReportsMissingCatalog() {
        KmpResourcesProjectSettings.getInstance(project).state.catalogPath = Files.createTempDirectory("kmpres").resolve("none.yml").toString()
        KmpCatalogService.getInstance(project).requestReload()
        assertTrue(awaitState { it is CatalogState.Missing } is CatalogState.Missing)
    }
}
