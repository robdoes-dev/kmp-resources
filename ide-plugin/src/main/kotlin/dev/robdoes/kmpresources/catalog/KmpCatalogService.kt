package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.validate.ValidationContext
import dev.robdoes.kmpresources.core.yaml.CatalogFileNames
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogParseResult
import dev.robdoes.kmpresources.core.yaml.CatalogParser
import dev.robdoes.kmpresources.core.yaml.CatalogSource
import dev.robdoes.kmpresources.settings.KmpResourcesProjectSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path

/**
 * Single source of the catalog inside the IDE.
 *
 * - Reads the catalog files (including unsaved editor changes) in a read action and parses / validates them on
 *   [Dispatchers.Default]; nothing runs on the EDT.
 * - Publishes the result as [state], which UI components collect.
 * - Reloads only when a catalog file changes on disk or in an editor (debounced), never on unrelated PSI changes,
 *   so large projects are not affected.
 *
 * Thread-safe: all mutable state is held in [MutableStateFlow]s.
 */
@Service(Service.Level.PROJECT)
internal class KmpCatalogService(private val project: Project, private val scope: CoroutineScope) : Disposable {

    private val _state = MutableStateFlow<CatalogState>(CatalogState.Loading)

    /** The current catalog state. */
    val state: StateFlow<CatalogState> = _state.asStateFlow()

    private val reloadRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        @OptIn(FlowPreview::class)
        scope.launch {
            reloadRequests.onStart { emit(Unit) }.debounce(RELOAD_DEBOUNCE_MS).collectLatest { reload() }
        }
        project.messageBus.connect(this).subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (events.any { isCatalogPath(it.path) }) requestReload()
                }
            },
        )
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                    if (isCatalogPath(file.path)) requestReload()
                }
            },
            this,
        )
    }

    /**
     * Calls [onState] on the EDT for the current and every following state until [parent] is disposed.
     * Intended for UI components; the collection runs in this service's scope.
     */
    fun observe(parent: Disposable, onState: (CatalogState) -> Unit) {
        val job = scope.launch(Dispatchers.EDT) { state.collect { onState(it) } }
        Disposer.register(parent) { job.cancel() }
    }

    /** Runs [block] in this service's scope until [parent] is disposed (for UI-triggered background work). */
    fun launch(parent: Disposable, block: suspend CoroutineScope.() -> Unit): Job {
        val job = scope.launch(block = block)
        Disposer.register(parent) { job.cancel() }
        return job
    }

    /** Asks for a reload; cheap and safe to call from any thread. */
    fun requestReload() {
        reloadRequests.tryEmit(Unit)
    }

    /** The configured base catalog path (project setting or `<project>/kmp-resources.yml`). */
    fun catalogPath(): Path? {
        val base = project.basePath ?: return null
        val configured = KmpResourcesProjectSettings.getInstance(project).state.catalogPath?.takeIf { it.isNotBlank() }
        return Path.of(base).resolve(configured ?: CatalogFileNames().baseFileName).normalize()
    }

    private fun fileNames(): CatalogFileNames =
        CatalogFileNames(catalogPath()?.fileName?.toString()?.removeSuffix(".${CatalogFileNames.EXTENSION}") ?: CatalogFileNames.DEFAULT_BASE_NAME)

    private fun isCatalogPath(path: String): Boolean {
        val catalog = catalogPath() ?: return false
        val candidate = Path.of(path)
        return candidate.parent == catalog.parent && fileNames().isCatalogFile(candidate.fileName.toString())
    }

    private suspend fun reload() {
        val catalogPath = catalogPath() ?: return
        val fileNames = fileNames()
        // Collect the texts under a read action (documents may contain unsaved edits) ...
        val snapshot = readAction {
            val baseFile = LocalFileSystem.getInstance().findFileByNioFile(catalogPath)?.takeIf { it.isValid && !it.isDirectory }
                ?: return@readAction null
            val localeFiles = baseFile.parent.children.filter { it.isValid && fileNames.localeOf(it.name) != null }.sortedBy { it.name }
            Snapshot(baseFile, localeFiles, text(baseFile), localeFiles.map { CatalogSource(it.name, text(it)) })
        }
        if (snapshot == null) {
            _state.value = CatalogState.Missing(catalogPath.toString())
            return
        }
        // ... and parse / validate off the EDT and outside of the read action.
        _state.value = withContext(Dispatchers.Default) {
            when (val result = CatalogParser(fileNames).parse(CatalogSource(snapshot.baseFile.name, snapshot.baseText), snapshot.localeSources)) {
                is CatalogParseResult.Failure -> CatalogState.Invalid(snapshot.baseFile, result.problems)
                is CatalogParseResult.Success -> {
                    val layout = if (snapshot.localeFiles.isEmpty()) CatalogLayout.INLINE else CatalogLayout.SPLIT
                    val problems = result.problems + CatalogValidator(fileNames).validate(result.catalog, ValidationContext(layout = layout))
                    CatalogState.Loaded(result.catalog, problems, snapshot.baseFile, snapshot.localeFiles, layout)
                }
            }
        }
    }

    private fun text(file: VirtualFile): String =
        FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)

    private class Snapshot(
        val baseFile: VirtualFile,
        val localeFiles: List<VirtualFile>,
        val baseText: String,
        val localeSources: List<CatalogSource>,
    )

    override fun dispose() = Unit

    companion object {
        private const val RELOAD_DEBOUNCE_MS = 250L

        fun getInstance(project: Project): KmpCatalogService = project.service()
    }
}
