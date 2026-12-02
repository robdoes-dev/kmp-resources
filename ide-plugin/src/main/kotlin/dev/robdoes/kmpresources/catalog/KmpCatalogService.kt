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
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.core.ignore.IgnoredResources
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.validate.CatalogValidator
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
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
                    // A rename reports the new path; renaming the catalog away must be noticed via the old one.
                    val catalogEvents = events.filter {
                        isCatalogPath(it.path) || (it is VFilePropertyChangeEvent && it.isRename && isCatalogPath(it.oldPath))
                    }
                    if (catalogEvents.isEmpty()) return
                    // Refresh events are changes on disk by someone else (Git, another tool, an AI agent);
                    // the IDE's own writes go through documents and are saved, never refreshed.
                    if (catalogEvents.any { it.isFromRefresh }) externalChange = true
                    requestReload()
                }
            },
        )
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                    if (isCatalogPath(file.path)) requestReload()
                    // Typing in a generated XML file turns its banner into "edited by hand".
                    if (file.extension == "xml" && dev.robdoes.kmpresources.catalog.ignore.IgnoreFiles.isResourceXml(file)) {
                        com.intellij.ui.EditorNotifications.getInstance(project).updateNotifications(file)
                    }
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

    /**
     * Entry the catalog table should select next. A state flow (not an event), so a request made before the tool
     * window content exists is picked up as soon as the table is created; the table clears it via [consumeSelection].
     */
    private val _selectionRequest = MutableStateFlow<SelectionRequest?>(null)

    /** Asks the catalog table to select [entryId]; see [CatalogNavigation.show]. */
    fun requestSelection(entryId: String) {
        _selectionRequest.value = SelectionRequest(entryId)
    }

    /** Calls [onRequest] on the EDT for every selection request until [parent] is disposed. */
    fun observeSelection(parent: Disposable, onRequest: (SelectionRequest) -> Unit) {
        val job = scope.launch(Dispatchers.EDT) { _selectionRequest.collect { request -> request?.let(onRequest) } }
        Disposer.register(parent) { job.cancel() }
    }

    /** Marks [request] as handled, unless a newer one arrived meanwhile. */
    fun consumeSelection(request: SelectionRequest) {
        _selectionRequest.compareAndSet(request, null)
    }

    /** A request to select an entry; identity-based, so asking for the same entry twice selects it again. */
    class SelectionRequest(val entryId: String)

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

    /** Rules of the last reload; used to decide whether a changed XML file is an ignored one. */
    @Volatile
    private var ignoreRules: IgnoreRules = IgnoreRules.NONE

    /** `<project>/.kmpresourcesignore` (shared with Gradle). */
    fun ignoreFilePath(): Path? = project.basePath?.let { Path.of(it).resolve(IgnoreRules.FILE_NAME) }

    /** Whether [file] is the base catalog file or one of its locale files. */
    fun isCatalogFile(file: VirtualFile): Boolean {
        val catalog = catalogPath() ?: return false
        val candidate = Path.of(file.path)
        return candidate.parent == catalog.parent && fileNames().isCatalogFile(candidate.fileName.toString())
    }

    private fun isCatalogPath(path: String): Boolean {
        val catalog = catalogPath() ?: return false
        val candidate = Path.of(path)
        if (candidate.parent == catalog.parent && fileNames().isCatalogFile(candidate.fileName.toString())) return true
        if (candidate == ignoreFilePath()) return true
        // Ignored resource files are shown read-only in the table, so their changes matter too.
        val root = project.basePath?.let { Path.of(it) } ?: return false
        return path.endsWith(".xml") && !ignoreRules.isEmpty && candidate.startsWith(root) &&
            ignoreRules.isIgnored(root.relativize(candidate).toString())
    }

    /** Set when a catalog file changed on disk outside the IDE; consumed by the next [reload]. */
    @Volatile
    private var externalChange = false

    private suspend fun reload() {
        val external = externalChange.also { externalChange = false }
        val previous = _state.value as? CatalogState.Loaded
        val catalogPath = catalogPath() ?: return
        val fileNames = fileNames()
        val modules = dev.robdoes.kmpresources.catalog.edit.ProjectModules.all(project)
        // Collect the texts under a read action (documents may contain unsaved edits) ...
        val snapshot = readAction {
            val baseFile = LocalFileSystem.getInstance().findFileByNioFile(catalogPath)?.takeIf { it.isValid && !it.isDirectory }
                ?: return@readAction null
            val localeFiles = baseFile.parent.children.filter { it.isValid && fileNames.localeOf(it.name) != null }.sortedBy { it.name }
            val rules = ignoreFilePath()?.let { LocalFileSystem.getInstance().findFileByNioFile(it) }?.takeIf { it.isValid }
                ?.let { IgnoreRules.parse(text(it)) } ?: IgnoreRules.NONE
            Snapshot(baseFile, localeFiles, text(baseFile), localeFiles.map { CatalogSource(it.name, text(it)) }, rules, ignoredFiles(rules, modules), modulePlatforms(modules))
        }
        if (snapshot == null) {
            _state.value = CatalogState.Missing(catalogPath.toString())
            return
        }
        ignoreRules = snapshot.rules
        // ... and parse / validate off the EDT and outside of the read action.
        _state.value = withContext(Dispatchers.Default) {
            val ignored = snapshot.ignoredFiles.flatMap { file ->
                IgnoredResources.read(file.module, file.platform, file.folder, file.relativePath, file.rule, file.text)
            }
            when (val result = CatalogParser(fileNames).parse(CatalogSource(snapshot.baseFile.name, snapshot.baseText), snapshot.localeSources)) {
                is CatalogParseResult.Failure -> CatalogState.Invalid(snapshot.baseFile, result.problems)
                is CatalogParseResult.Success -> {
                    val layout = if (snapshot.localeFiles.isEmpty()) CatalogLayout.INLINE else CatalogLayout.SPLIT
                    val problems = result.problems +
                        CatalogValidator(fileNames).validate(result.catalog, ValidationContext(modulePlatforms = snapshot.modulePlatforms, layout = layout)) +
                        IgnoredResources.conflicts(result.catalog, ignored, snapshot.baseFile.name)
                    CatalogState.Loaded(result.catalog, problems, snapshot.baseFile, snapshot.localeFiles, layout, ignored)
                }
            }
        }
        val current = _state.value as? CatalogState.Loaded
        if (external && previous != null && current != null && previous.catalog != current.catalog) {
            ExternalCatalogChanges.report(project, previous.catalog, current.catalog)
        }
    }

    private fun text(file: VirtualFile): String =
        FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)

    /**
     * Ignored resource files of all modules. Must be called in a read action. Only `values*` directories below
     * `src/<sourceSet>/{composeResources,res}` are visited, so this stays cheap in large projects.
     */
    private fun ignoredFiles(rules: IgnoreRules, modules: List<ModulePath>): List<IgnoredFile> {
        if (rules.isEmpty) return emptyList()
        return dev.robdoes.kmpresources.catalog.ignore.IgnoreFiles.candidates(project, modules).mapNotNull { candidate ->
            val rule = rules.matchingRule(candidate.relativePath)?.takeIf { !it.negated } ?: return@mapNotNull null
            val platform = ResourcePlatform.entries.firstOrNull { it.resourceDirName == candidate.file.parent.parent.name } ?: return@mapNotNull null
            IgnoredFile(candidate.module, platform, candidate.file.parent.name, candidate.relativePath, rule.pattern, text(candidate.file))
        }
    }

    private class IgnoredFile(
        val module: ModulePath,
        val platform: ResourcePlatform,
        val folder: String,
        val relativePath: String,
        val rule: String,
        val text: String,
    )

    /**
     * The resource platform of every Gradle module the IDE knows, for the module and locale checks of the validator:
     * Compose if a source set has `composeResources`, otherwise Android. `null` while the Gradle import has not
     * delivered any module yet, so no entry is wrongly reported as targeting an unknown module. Read action.
     */
    private fun modulePlatforms(modules: List<ModulePath>): Map<ModulePath, ResourcePlatform>? {
        if (modules.isEmpty()) return null
        return modules.associateWith { module ->
            val sourceSets = dev.robdoes.kmpresources.catalog.edit.ProjectModules.directory(project, module)?.findChild("src")?.children.orEmpty()
            if (sourceSets.any { it.findChild(ResourcePlatform.COMPOSE.resourceDirName) != null }) ResourcePlatform.COMPOSE else ResourcePlatform.ANDROID
        }
    }

    private class Snapshot(
        val baseFile: VirtualFile,
        val localeFiles: List<VirtualFile>,
        val baseText: String,
        val localeSources: List<CatalogSource>,
        val rules: IgnoreRules,
        val ignoredFiles: List<IgnoredFile>,
        val modulePlatforms: Map<ModulePath, ResourcePlatform>?,
    )

    override fun dispose() = Unit

    companion object {
        private const val RELOAD_DEBOUNCE_MS = 250L

        fun getInstance(project: Project): KmpCatalogService = project.service()
    }
}
