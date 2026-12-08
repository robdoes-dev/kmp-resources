package dev.robdoes.kmpresources.screenshots

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.IntentionActionDelegate
import com.intellij.codeInsight.intention.IntentionManager
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorMouseHoverPopupManager
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.platform.backend.observation.Observation
import com.intellij.psi.PsiDocumentManager
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.asContextElement
import java.awt.Component
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.MenuSelectionManager

/**
 * The shots, in run order. Ids match tools/screenshots/shots.json. Every shot sets up what it needs itself, so any
 * subset can run (`run.sh 07-edit-dialog 12-hover`); shots that change the demo project restore it, except
 * rename (10), whose undo (11) is a shot of its own and runs right after it.
 */
internal class Shots(val ui: Ui, private val log: (String) -> Unit) {

    private val project = ui.project

    val all: List<Pair<String, suspend () -> Unit>> = listOf(
        "01-catalog-table" to ::catalogTable,
        "02-filter-problems" to ::filterProblems,
        "03-name-clashes" to ::nameClashes,
        "04-duplicates" to ::duplicates,
        "05-unused-keys" to ::unusedKeys,
        "06-ignored-files" to ::ignoredFiles,
        "07-edit-dialog" to ::editDialog,
        "08-dialog-validation" to ::dialogValidation,
        "09-module-chooser" to ::moduleChooser,
        "12-hover" to ::hover,
        "13-goto-catalog" to ::gotoCatalog,
        "14-create-intention" to ::createIntention,
        "15-create-dialog" to ::createDialog,
        "16-generated-xml" to ::generatedXml,
        "17-catalog-yaml" to ::catalogYaml,
        "18-gradle-check" to ::gradleCheck,
        "19-import" to ::import,
        "28-import-plugin" to ::importPlugin,
        "29-import-locale" to ::importLocale,
        "30-import-preview" to ::importPreview,
        "20-settings" to ::settings,
        "21-toolbar-menu" to ::toolbarMenu,
        "22-delete-confirm" to ::deleteConfirm,
        "23-format-inspection" to ::formatInspection,
        "24-merge-dialog" to ::mergeDialog,
        "25-locales" to ::locales,
        "27-ignore-context-menu" to ::ignoreContextMenu,
        "10-rename" to ::rename,
        "11-undo" to ::undo,
        // Last: the deleted build copy stays in the navigation bar of later frame shots.
        "31-build-copy-banner" to ::buildCopyBanner,
    )

    // ---------------------------------------------------------------------------------------------------------
    // Setup

    /** Waits for Gradle sync and indexing, then arranges window, font and tool windows identically for all shots. */
    suspend fun prepare() {
        log("waiting for project configuration")
        Observation.awaitConfiguration(project) { log("  $it") }
        ui.waitFor("Gradle sync", timeoutMs = 600_000) { !gradleSyncInProgress() }
        DumbService.getInstance(project).waitForSmartMode()
        waitIdle()
        log("project ready")
        ui.closeForeignWindows()
        ui.clean()
        ui.placeFrame(FRAME_WIDTH, FRAME_HEIGHT)
        ui.edt {
            EditorColorsManager.getInstance().globalScheme.editorFontSize = EDITOR_FONT_SIZE
            EditorFactory.getInstance().refreshAllEditors()
            ToolWindowManager.getInstance(project).getToolWindow(ToolWindowId.PROJECT_VIEW)?.show()
        }
        openFile(TIMER_SCREEN, line = 24)
        showCatalog()
        delay(1_500)
        ui.edt {
            val manager = ToolWindowManager.getInstance(project)
            (manager.getToolWindow(ToolWindowId.PROJECT_VIEW) as? ToolWindowEx)?.let { it.stretchWidth(PROJECT_VIEW_WIDTH - it.component.width) }
            (catalogWindow() as? ToolWindowEx)?.let { it.stretchHeight((ui.frame.height * CATALOG_HEIGHT_SHARE).toInt() - it.component.height) }
        }
        delay(1_000)
        revealInProjectView(TIMER_SCREEN)
        ui.clean()
    }

    /** Android Studio's own sync state (the generic configuration await returns before its Gradle sync ends). */
    internal fun gradleSyncInProgress(): Boolean = runCatching {
        val type = Class.forName("com.android.tools.idea.gradle.project.sync.GradleSyncState", true, androidClassLoader())
        val state = type.getMethod("getInstance", com.intellij.openapi.project.Project::class.java).invoke(null, project)
        type.getMethod("isSyncInProgress").invoke(state) as Boolean
    }.getOrDefault(false)

    internal fun androidClassLoader(): ClassLoader =
        com.intellij.ide.plugins.PluginManagerCore.getPlugin(com.intellij.openapi.extensions.PluginId.getId("org.jetbrains.android"))?.pluginClassLoader
            ?: javaClass.classLoader

    /** Waits until no background task has been running for three seconds (gives up after [timeoutMs]). */
    internal suspend fun waitIdle(timeoutMs: Long = 180_000) {
        val end = System.currentTimeMillis() + timeoutMs
        var quiet = 0
        while (quiet < 3) {
            val running = ui.edt { CoreProgressManager.getCurrentIndicators().filter { it.isRunning }.map { it.text ?: "?" } }
            quiet = if (running.isEmpty()) quiet + 1 else 0
            if (System.currentTimeMillis() > end) {
                log("still busy after ${timeoutMs / 1000}s ($running) - continuing")
                return
            }
            delay(1_000)
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Catalog table

    internal suspend fun catalogTable() {
        showCatalog()
        setFilter("ALL")
        selectRows("timer_minutes_left")
        ui.captureFrame("01-catalog-table")
    }

    internal suspend fun filterProblems() {
        showCatalog()
        setFilter("PROBLEMS")
        selectRows("timer_finished")
        ui.captureFrame("02-filter-problems")
    }

    internal suspend fun nameClashes() {
        showCatalog()
        setFilter("CLASHES")
        selectRow("title", module = ":feature:timer")
        ui.captureFrame("03-name-clashes")
    }

    internal suspend fun duplicates() {
        showCatalog()
        setFilter("DUPLICATES")
        selectRows("timer_resume")
        ui.captureFrame("04-duplicates")
    }

    internal suspend fun unusedKeys() {
        showCatalog()
        setFilter("UNUSED")
        ui.waitFor("usage search", timeoutMs = 60_000) { countLabel()?.text?.matches(COUNT_TEXT) == true && hasRow("timer_legacy_hint") }
        waitStableCount()
        selectRows("timer_legacy_hint")
        ui.captureFrame("05-unused-keys")
    }

    internal suspend fun ignoredFiles() {
        showCatalog()
        setFilter("IGNORED")
        ui.waitFor("ignored rows") { table().rowCount > 0 }
        val before = ui.edt { ui.showingWindows().toSet() }
        ui.edt {
            val table = table()
            table.clearSelection()
            val cell = table.getCellRect(0, 0, true)
            ui.hover(table, Point(cell.centerX.toInt(), cell.centerY.toInt()))
        }
        runCatching { ui.waitFor("lock tooltip", timeoutMs = 6_000) { (ui.showingWindows() - before).isNotEmpty() } }
            .onFailure { log("no tooltip window appeared - shot without tooltip") }
        ui.captureFrame("06-ignored-files", settleMs = 600)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Editing

    internal suspend fun editDialog() {
        showCatalog()
        setFilter("ALL")
        doubleClickRow("timer_minutes_left")
        ui.waitForDialog("timer_minutes_left")
        ui.captureDialog("07-edit-dialog")
    }

    internal suspend fun dialogValidation() {
        showCatalog()
        setFilter("ALL")
        doubleClickRow("timer_finished")
        ui.waitForDialog("timer_finished")
        ui.edt {
            val area = with(ui) { ui.topDialogWindow()!!.find<JBTextArea> { it.text.contains("%1\$d") && it.text.startsWith("Gut") } }
                ?: error("German value field not found")
            area.text = area.text.replace("%1\$d ", "")
            area.requestFocusInWindow()
        }
        delay(1_500)
        ui.captureDialog("08-dialog-validation")
    }

    internal suspend fun moduleChooser() {
        showCatalog()
        setFilter("ALL")
        selectRows("generic_button_delete")
        ui.edt {
            val table = table()
            val cell = table.getCellRect(rowOf("generic_button_delete"), column("Modules"), true)
            ui.click(table, Point(cell.centerX.toInt(), cell.centerY.toInt()))
        }
        ui.waitForDialog("")
        ui.captureDialog("09-module-chooser")
    }

    internal suspend fun rename() {
        openFile(TIMER_SCREEN, line = 24)
        showCatalog()
        setFilter("ALL")
        doubleClickRow("timer_start")
        ui.waitForDialog("timer_start")
        ui.edt {
            val field = with(ui) { ui.topDialogWindow()!!.find<JBTextField> { it.text == "timer_start" } } ?: error("Name field not found")
            field.text = "timer_action_start"
        }
        delay(1_200)
        ui.edt { (ui.topDialog() ?: error("Rename dialog is not a DialogWrapper")).clickDefaultButton() }
        delay(2_000)
        ui.edt { ui.topDialog() }?.let { log("dialog '${it.title}' still open after Save (OK enabled: ${it.isOKActionEnabled})") }
        ui.waitFor("renamed row and code", timeoutMs = 60_000) {
            hasRow("timer_action_start") && FileDocumentManager.getInstance().getDocument(file(TIMER_SCREEN))!!.text.contains("Res.string.timer_action_start")
        }
        ui.edt { selectRow0("timer_action_start") }
        // Wait for the background regeneration, otherwise the new accessor is still red and the stop button shows.
        waitIdle()
        waitNoErrors()
        showInCode("Res.string.timer_action_start")
        ui.captureFrame("10-rename", settleMs = 2_500)
    }

    internal suspend fun undo() {
        showCatalog()
        if (!ui.edt { hasRow("timer_action_start") }) {
            log("11-undo needs 10-rename first - skipped")
            return
        }
        ui.edt {
            IdeFocusManager.getInstance(project).requestFocus(table(), true)
        }
        delay(500)
        later {
            ActionManager.getInstance().tryToExecute(ActionManager.getInstance().getAction(IdeActions.ACTION_UNDO), null, table(), ActionPlaces.UNKNOWN, true)
        }
        delay(1_500)
        ui.edt { ui.topDialog() }?.let { confirm ->
            log("undo asks: '${confirm.title}' - confirming")
            ui.edt { confirm.clickDefaultButton() }
        }
        ui.waitFor("restored row", timeoutMs = 60_000) { hasRow("timer_start") }
        ui.edt { selectRow0("timer_start") }
        waitIdle()
        waitNoErrors()
        showInCode("Res.string.timer_start")
        try {
            ui.captureFrame("11-undo", settleMs = 2_000)
        } finally {
            ui.edt { FileEditorManager.getInstance(project).selectedTextEditor?.settings?.setUseSoftWraps(false) }
        }
        waitIdle()
    }

    internal suspend fun deleteConfirm() {
        showCatalog()
        setFilter("ALL")
        selectRows("timer_legacy_hint")
        clickToolbarButton("Delete Entries…")
        ui.waitForDialog("Delete")
        ui.captureDialog("22-delete-confirm")
    }

    internal suspend fun mergeDialog() {
        showCatalog()
        setFilter("DUPLICATES")
        selectRows("timer_resume", "settings_onboarding_next")
        clickToolbarButton("Merge Entries…")
        ui.waitForDialog("")
        ui.captureDialog("24-merge-dialog", settleMs = 1_200)
    }

    internal suspend fun locales() {
        showCatalog()
        clickToolbarButton("Manage Locales…")
        ui.waitForDialog("")
        ui.edt {
            val list = with(ui) { ui.topDialogWindow()!!.find<JBList<*>>() } ?: error("Locale list not found")
            val index = (0 until list.model.size).first { list.model.getElementAt(it).toString().contains("fr") }
            list.selectedIndex = index
        }
        delay(500)
        val first = ui.edt { ui.topDialogWindow()!! }
        later(ModalityState.any()) {
            val remove = with(ui) { first.findAll(ActionButton::class.java) { it.action.templatePresentation.text?.contains("Remove") == true }.firstOrNull() }
                ?: error("Remove button not found")
            remove.click()
        }
        ui.waitFor("removal warning") { ui.topDialogWindow().let { it != null && it !== first } }
        val region = ui.edt { first.bounds.union(ui.topDialogWindow()!!.bounds) }
        ui.capture("25-locales", region, settleMs = 1_200)
    }

    // ---------------------------------------------------------------------------------------------------------
    // In the code

    internal suspend fun hover() {
        val editor = openFile(TIMER_SCREEN, line = 24)
        hoverText(editor, "Res.plurals.timer_minutes_left", "Res.plurals.".length + 4)
        ui.captureFrame("12-hover", settleMs = 1_200)
    }

    internal suspend fun gotoCatalog() {
        val editor = openFile(TIMER_SCREEN, line = 24)
        showCatalog()
        setFilter("ALL")
        ui.edt { table().clearSelection() }
        placeCaret(editor, "Res.string.timer_finished", "Res.string.".length + 3)
        later {
            ActionManager.getInstance().tryToExecute(ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_DECLARATION), null, editor.contentComponent, ActionPlaces.KEYBOARD_SHORTCUT, true)
        }
        ui.waitFor("catalog selection", timeoutMs = 15_000) { selectedKey() == "timer_finished" }
        ui.captureFrame("13-goto-catalog", settleMs = 1_200)
    }

    internal suspend fun createIntention() {
        val editor = openFile(TIMER_SCREEN, line = 24)
        withResetLine(editor) {
            later {
                ActionManager.getInstance().tryToExecute(ActionManager.getInstance().getAction(IdeActions.ACTION_SHOW_INTENTION_ACTIONS), null, editor.contentComponent, ActionPlaces.KEYBOARD_SHORTCUT, true)
            }
            val before = ui.edt { ui.showingWindows().toSet() }
            ui.waitFor("intention popup", timeoutMs = 15_000) { (ui.showingWindows() - before).isNotEmpty() || com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().isPopupActive }
            ui.captureFrame("14-create-intention", settleMs = 1_200)
        }
    }

    internal suspend fun createDialog() {
        val editor = openFile(TIMER_SCREEN, line = 24)
        withResetLine(editor) {
            val action = ui.edt { createIntentionAction() }
            later {
                val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)!!
                ShowIntentionActionsHandler.chooseActionAndInvoke(psiFile, editor, action, action.text)
            }
            ui.waitForDialog("")
            ui.captureFrame("15-create-dialog", settleMs = 1_200)
        }
    }

    internal suspend fun formatInspection() {
        val editor = openFile(TIMER_SCREEN, line = 24)
        val original = ui.edt { editor.document.text }
        try {
            write { editor.document.setText(original.replace("stringResource(Res.string.timer_finished, 25)", "stringResource(Res.string.timer_finished)")) }
            val offset = ui.waitForValue("format inspection highlight", timeoutMs = 60_000) {
                com.intellij.openapi.editor.impl.DocumentMarkupModel.forDocument(editor.document, project, true).allHighlighters
                    .firstNotNullOfOrNull { h ->
                        val info = com.intellij.codeInsight.daemon.impl.HighlightInfo.fromRangeHighlighter(h)
                        if (info?.description?.contains("format argument") == true) h.startOffset else null
                    }
            }
            hoverOffset(editor, offset + 2)
            ui.captureFrame("23-format-inspection", settleMs = 1_200)
        } finally {
            ui.clean()
            write { editor.document.setText(original) }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Files, Gradle, settings, menus

    internal suspend fun generatedXml() {
        openFile("feature/timer/src/commonMain/composeResources/values/strings.xml")
        revealInProjectView("feature/timer/src/commonMain/composeResources/values/strings.xml")
        ui.captureFrame("16-generated-xml", settleMs = 1_500)
    }

    /**
     * The banner on a copy in the build-directory output of `composeResourcesOutput: build`. The demo does not use
     * that setting, so the shot places a hand-written vector drawable in `src/` and its copy where the Gradle plugin
     * would put it (`build/generated/kmpResources/…`); the banner only depends on the path. Both files are removed
     * again afterwards.
     */
    internal suspend fun buildCopyBanner() {
        val base = java.nio.file.Path.of(project.basePath!!)
        val original = base.resolve(BUILD_COPY_SRC)
        val copy = base.resolve(BUILD_COPY)
        val drawable = """
            |<vector xmlns:android="http://schemas.android.com/apk/res/android"
            |    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">
            |    <path android:fillColor="#FF7F52FF" android:pathData="M12,2A10,10 0 1,0 22,12A10,10 0 0,0 12,2M12.5,7H11V13L16.2,16.2L17,14.9L12.5,12.2Z" />
            |</vector>
            |""".trimMargin()
        for (file in listOf(original, copy)) {
            java.nio.file.Files.createDirectories(file.parent)
            java.nio.file.Files.writeString(file, drawable)
            // Known to the VFS before the banner looks up the original, or it offers no "Open original".
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)
        }
        try {
            openFile(BUILD_COPY)
            revealInProjectView(BUILD_COPY)
            ui.captureFrame("31-build-copy-banner", settleMs = 1_500)
        } finally {
            ui.edt { FileEditorManager.getInstance(project).closeFile(file(BUILD_COPY)) }
            for (file in listOf(copy, original)) java.nio.file.Files.deleteIfExists(file)
            LocalFileSystem.getInstance().refreshNioFiles(listOf(original.parent, copy.parent))
            // Later shots expect TimerScreen.kt selected (the navigation bar follows the Project view selection).
            revealInProjectView(TIMER_SCREEN)
        }
    }

    internal suspend fun catalogYaml() {
        val editor = openFile(CATALOG)
        ui.edt {
            val line = editor.document.text.lines().indexOfFirst { it.contains("timer/timer_minutes_left\":") }
            editor.caretModel.moveToOffset(editor.document.getLineStartOffset(line))
            editor.scrollingModel.scrollTo(editor.offsetToLogicalPosition(editor.document.getLineStartOffset((line + 8).coerceAtMost(editor.document.lineCount - 1))), ScrollType.CENTER)
        }
        ui.captureFrame("17-catalog-yaml", settleMs = 1_500)
    }

    internal suspend fun gradleCheck() {
        val widget = ui.edt {
            val type = Class.forName("org.jetbrains.plugins.terminal.TerminalToolWindowManager", true, terminalClassLoader())
            val manager = type.getMethod("getInstance", com.intellij.openapi.project.Project::class.java).invoke(null, project)
            type.getMethod("createShellWidget", String::class.java, String::class.java, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE)
                .invoke(manager, project.basePath, "Check", true, false)!!
        }
        delay(3_000)
        // Call through the public interface; the implementation class is not accessible.
        val api = Class.forName("com.intellij.terminal.ui.TerminalWidget", true, widget.javaClass.classLoader)
        ui.edt { api.getMethod("sendCommandToExecute", String::class.java).invoke(widget, "./gradlew kmpResourcesCheck") }
        ui.waitFor("kmpResourcesCheck", timeoutMs = 300_000) {
            val text = runCatching { api.getMethod("getText").invoke(widget).toString() }.getOrDefault("")
            text.contains("BUILD SUCCESSFUL") || text.contains("BUILD FAILED")
        }
        ui.captureFrame("18-gradle-check", settleMs = 1_500)
        ui.edt { ToolWindowManager.getInstance(project).getToolWindow("Terminal")?.hide() }
    }

    internal fun terminalClassLoader(): ClassLoader =
        com.intellij.ide.plugins.PluginManagerCore.getPlugin(com.intellij.openapi.extensions.PluginId.getId("org.jetbrains.plugins.terminal"))?.pluginClassLoader
            ?: javaClass.classLoader

    internal suspend fun import() {
        showCatalog()
        val catalog = ui.edt { file(CATALOG) }
        write { catalog.rename(this, "$CATALOG.bak") }
        try {
            ui.waitFor("empty catalog") { table().rowCount == 0 }
            ui.captureFrame("19-import", settleMs = 1_500)
        } finally {
            write { catalog.rename(this, CATALOG) }
            ui.waitFor("catalog reloaded") { table().rowCount > 0 }
        }
    }

    /** The question to add the Gradle plugin, shown when settings.gradle.kts does not apply it. Answered with Cancel. */
    internal suspend fun importPlugin() = withoutCatalog {
        val settings = ui.edt { FileDocumentManager.getInstance().getDocument(file(SETTINGS))!! }
        val original = ui.edt { settings.text }
        val withoutPlugin = original.lines().filterNot { "dev.rob-does.kmp-resources" in it }.joinToString("\n")
        write { settings.setText(withoutPlugin) }
        try {
            startImport()
            ui.waitForDialog("")
            ui.captureDialog("28-import-plugin", settleMs = 1_200)
        } finally {
            ui.closeDialogs()
            write { settings.setText(original) }
        }
    }

    /** The locale dialog after typing "austria": the short filtered list is open, the found translations above it. */
    internal suspend fun importLocale() = withoutCatalog {
        startImport()
        val dialog = ui.waitForDialog("")
        try {
            val before = ui.edt { ui.showingWindows().toSet() }
            typeLocale(dialog, "austria")
            delay(800)
            val region = ui.edt { (ui.showingWindows() - before).filter { it.isShowing }.fold(dialog.bounds) { acc, w -> acc.union(w.bounds) } }
            ui.capture("29-import-locale", region, settleMs = 600)
        } finally {
            ui.closeDialogs()
        }
    }

    /** The preview of the dry run, reached through the real flow: locale en-US, then Gradle runs the dry run. */
    internal suspend fun importPreview() = withoutCatalog {
        startImport()
        val localeDialog = ui.waitForDialog("")
        typeLocale(localeDialog, "en-US")
        ui.edt {
            ui.hidePopups(localeDialog)
            (localeDialog as com.intellij.openapi.ui.DialogWrapperDialog).dialogWrapper.close(com.intellij.openapi.ui.DialogWrapper.OK_EXIT_CODE)
        }
        try {
            ui.waitFor("import preview", timeoutMs = 300_000) {
                ui.topDialogWindow()?.let { it !== localeDialog && it.isShowing } == true
            }
            ui.captureDialog("30-import-preview", settleMs = 1_500)
        } finally {
            ui.closeDialogs()
        }
    }

    /** Runs [block] with the catalog renamed away, as in a project before the import, and restores it afterwards. */
    private suspend fun withoutCatalog(block: suspend () -> Unit) {
        showCatalog()
        val catalog = ui.edt { file(CATALOG) }
        write { catalog.rename(this, "$CATALOG.bak") }
        try {
            ui.waitFor("empty catalog") { table().rowCount == 0 }
            block()
        } finally {
            write { catalog.rename(this, CATALOG) }
            ui.waitFor("catalog reloaded") { table().rowCount > 0 }
        }
    }

    /** Starts the import of the KMP Resources plugin as its empty-state link does (the class is internal there). */
    private suspend fun startImport() = ui.edt {
        val loader = com.intellij.ide.plugins.PluginManagerCore.getPlugin(com.intellij.openapi.extensions.PluginId.getId("dev.robdoes.kmpresources"))
            ?.pluginClassLoader ?: error("KMP Resources plugin not loaded")
        val type = Class.forName("dev.robdoes.kmpresources.catalog.importer.CatalogImport", true, loader)
        val onApplied: () -> Unit = {}
        val import = type.getConstructor(com.intellij.openapi.project.Project::class.java, Function0::class.java).newInstance(project, onApplied)
        type.getMethod("start").invoke(import)
    }

    /** Types [text] into the editable locale combo box of [dialog], which filters its list like real typing. */
    private suspend fun typeLocale(dialog: java.awt.Window, text: String) = ui.edt {
        val combo = with(ui) { dialog.find<ComboBox<*>>() } ?: error("Locale combo box not found")
        val editor = combo.editor.editorComponent as javax.swing.text.JTextComponent
        editor.requestFocusInWindow()
        editor.text = text
        editor.caretPosition = text.length
        val key = java.awt.event.KeyEvent(editor, java.awt.event.KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, java.awt.event.KeyEvent.VK_UNDEFINED, text.last())
        editor.dispatchEvent(key)
    }

    internal suspend fun settings() {
        later { com.intellij.openapi.options.ShowSettingsUtil.getInstance().showSettingsDialog(project, "KMP Resources") }
        ui.waitForDialog("")
        ui.captureDialog("20-settings", settleMs = 2_000)
    }

    internal suspend fun toolbarMenu() {
        val before = ui.edt { ui.showingWindows().toSet() }
        later {
            val button = with(ui) {
                ui.frame.findAll(ActionButton::class.java) { ActionManager.getInstance().getId(it.action) == "dev.robdoes.kmpresources.MainToolbarGroup" }.firstOrNull()
            } ?: error("KMP Resources toolbar button not found")
            button.click()
        }
        ui.waitFor("toolbar menu", timeoutMs = 10_000) { (ui.showingWindows() - before).isNotEmpty() }
        // The menu opens below the button at the right edge and reaches beyond the frame: capture it too.
        ui.captureFrameWith("21-toolbar-menu", ui.edt { ui.showingWindows() - before }, settleMs = 1_000)
    }

    internal suspend fun ignoreContextMenu() {
        val path = "feature/settings/src/commonMain/composeResources/values/timezones.xml"
        // The Android view hides composeResources under virtual nodes: select the file in the plain Project view.
        ui.edt { ProjectView.getInstance(project).changeView(com.intellij.ide.projectView.impl.ProjectViewPane.ID) }
        delay(1_000)
        val target = file(path)
        ui.waitFor("timezones.xml selected in project view", timeoutMs = 20_000) {
            val view = ProjectView.getInstance(project)
            fun selected() = view.currentProjectViewPane?.tree?.selectionPath?.let { path ->
                (com.intellij.util.ui.tree.TreeUtil.getLastUserObject(path) as? com.intellij.ide.projectView.ProjectViewNode<*>)?.virtualFile
            }
            if (selected() != target) view.select(null, target, true)
            selected() == target
        }
        val before = ui.edt { ui.showingWindows().toSet() }
        ui.edt {
            val tree = ProjectView.getInstance(project).currentProjectViewPane.tree
            val bounds = tree.getPathBounds(tree.selectionPath) ?: Rectangle(20, 20, 0, 0)
            val group = ActionManager.getInstance().getAction(IdeActions.GROUP_PROJECT_VIEW_POPUP) as ActionGroup
            val menu = ActionManager.getInstance().createActionPopupMenu(ActionPlaces.PROJECT_VIEW_POPUP, group)
            menu.setTargetComponent(tree)
            menu.component.show(tree, bounds.x + 60, bounds.y + bounds.height)
        }
        try {
            delay(1_000)
            ui.captureFrameWith("27-ignore-context-menu", ui.edt { ui.showingWindows() - before }, settleMs = 1_000)
        } finally {
            ui.edt {
                MenuSelectionManager.defaultManager().clearSelectedPath()
                ProjectView.getInstance(project).changeView("AndroidView")
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Catalog helpers

    internal fun catalogWindow(): ToolWindow = ToolWindowManager.getInstance(project).getToolWindow(CATALOG_TOOL_WINDOW) ?: error("No KMP Resources tool window")

    internal suspend fun showCatalog() {
        ui.edt {
            ToolWindowManager.getInstance(project).getToolWindow("Terminal")?.hide()
            catalogWindow().show()
        }
        ui.waitFor("catalog table with rows") { catalogTable0()?.let { it.rowCount > 0 } == true }
    }

    internal fun catalogTable0(): JBTable? = with(ui) { catalogWindow().component.find<JBTable>() }

    internal fun table(): JBTable = catalogTable0() ?: error("No catalog table")

    internal fun countLabel(): JBLabel? = with(ui) { catalogWindow().component.find<JBLabel> { it.text.orEmpty().contains(" of ") || it.text.orEmpty().contains("…") } }

    internal fun column(name: String): Int = table().let { table -> (0 until table.columnCount).first { table.getColumnName(it) == name } }

    internal suspend fun setFilter(name: String) {
        ui.edt {
            val combo = with(ui) { catalogWindow().component.find<ComboBox<*>> { it.itemCount > 0 && it.getItemAt(0) is Enum<*> } } ?: error("No filter combo")
            combo.selectedItem = (0 until combo.itemCount).map { combo.getItemAt(it) }.first { (it as Enum<*>).name == name }
        }
        delay(400)
    }

    internal fun hasRow(key: String): Boolean = runCatching { rowOf(key) }.isSuccess

    internal fun selectedKey(): String? = table().let { table -> table.selectedRow.takeIf { it >= 0 }?.let { table.getValueAt(it, column("Key")) as? String } }

    /** View row of the entry [key] (optionally the one assigned to [module]). */
    internal fun rowOf(key: String, module: String? = null): Int {
        val table = table()
        val keyColumn = column("Key")
        val moduleColumn = (0 until table.columnCount).firstOrNull { table.getColumnName(it) == "Modules" }
        return (0 until table.rowCount).firstOrNull { row ->
            table.getValueAt(row, keyColumn) == key &&
                (module == null || moduleColumn == null || table.getValueAt(row, moduleColumn).toString().contains(module))
        } ?: error("Row $key${module?.let { " ($it)" }.orEmpty()} not in the catalog table")
    }

    internal fun selectRow0(key: String, module: String? = null) {
        val table = table()
        val row = rowOf(key, module)
        table.setRowSelectionInterval(row, row)
        table.scrollRectToVisible(table.getCellRect(row, 0, true))
    }

    internal suspend fun selectRow(key: String, module: String) = ui.edt {
        selectRow0(key, module)
        table().requestFocusInWindow()
    }

    internal suspend fun selectRows(vararg keys: String) = ui.edt {
        val table = table()
        table.clearSelection()
        keys.forEach { key -> rowOf(key).let { table.addRowSelectionInterval(it, it) } }
        table.scrollRectToVisible(table.getCellRect(rowOf(keys.first()), 0, true))
        table.requestFocusInWindow()
    }

    internal suspend fun doubleClickRow(key: String) {
        selectRows(key)
        ui.edt {
            val table = table()
            val cell = table.getCellRect(rowOf(key), column("Key"), true)
            ui.click(table, Point(cell.centerX.toInt(), cell.centerY.toInt()), count = 2)
        }
    }

    /** Clicks a button of the catalog toolbar; later, because the action may open a modal dialog. */
    internal suspend fun clickToolbarButton(text: String) {
        fun button(): ActionButton? = with(ui) { catalogWindow().component.findAll(ActionButton::class.java) { it.action.templatePresentation.text == text }.firstOrNull() }
        // The toolbar updates its buttons asynchronously after a selection change: wait until the button is enabled.
        ui.waitFor("enabled toolbar button '$text'", timeoutMs = 15_000) {
            val b = button() ?: error("Catalog toolbar button '$text' not found")
            b.presentation.isEnabled.also { if (!it) b.parent?.let { p -> (p as? com.intellij.openapi.actionSystem.ActionToolbar)?.updateActionsAsync() } }
        }
        later { button()!!.click() }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Editor and file helpers

    internal fun file(relative: String): VirtualFile =
        LocalFileSystem.getInstance().refreshAndFindFileByPath("${project.basePath}/$relative") ?: error("File $relative not found")

    internal suspend fun openFile(relative: String, line: Int = 0): Editor = ui.safeEdt {
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file(relative), line, 0), true)
            ?: error("Could not open $relative")
    }

    internal suspend fun revealInProjectView(relative: String) {
        ui.edt { ProjectView.getInstance(project).select(null, file(relative), false) }
        delay(1_000)
    }

    internal suspend fun placeCaret(editor: Editor, text: String, charOffset: Int) = ui.edt {
        val index = editor.document.text.indexOf(text)
        check(index >= 0) { "'$text' not found in editor" }
        editor.caretModel.moveToOffset(index + charOffset)
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        IdeFocusManager.getInstance(project).requestFocus(editor.contentComponent, true)
    }

    /**
     * Makes [text] in TimerScreen.kt fully visible for a frame shot: soft wraps on (the line is wider than the
     * editor) and the line centered vertically.
     */
    internal suspend fun showInCode(text: String) {
        val editor = openFile(TIMER_SCREEN)
        ui.edt {
            editor.settings.setUseSoftWraps(true)
            val index = editor.document.text.indexOf(text)
            check(index >= 0) { "'$text' not found in editor" }
            editor.scrollingModel.scrollHorizontally(0)
            editor.scrollingModel.scrollTo(editor.offsetToLogicalPosition(index), ScrollType.CENTER_DOWN)
        }
        delay(500)
    }

    /** Shows the editor hover popup (documentation and problems) for [text] + [charOffset] in [editor]. */
    internal suspend fun hoverText(editor: Editor, text: String, charOffset: Int) {
        val offset = ui.edt {
            val index = editor.document.text.indexOf(text)
            check(index >= 0) { "'$text' not found in editor" }
            editor.scrollingModel.scrollTo(editor.offsetToLogicalPosition(index), ScrollType.CENTER)
            index + charOffset
        }
        delay(500)
        hoverOffset(editor, offset)
    }

    /** Shows the editor hover popup for [offset] in [editor] and waits for it. */
    internal suspend fun hoverOffset(editor: Editor, offset: Int) {
        ui.edt { editor.scrollingModel.scrollTo(editor.offsetToLogicalPosition(offset), ScrollType.MAKE_VISIBLE) }
        val before = ui.edt { ui.showingWindows().toSet() }
        ui.edt {
            val point = editor.offsetToXY(offset).apply { translate(2, editor.lineHeight / 2) }
            val mouse = MouseEvent(editor.contentComponent, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, point.x, point.y, 0, false)
            val logical = editor.offsetToLogicalPosition(offset)
            val event = EditorMouseEvent(editor, mouse, EditorMouseEventArea.EDITING_AREA, offset, logical, editor.logicalToVisualPosition(logical), true, null, null, null)
            EditorMouseHoverPopupManager.getInstance().showInfoTooltip(event)
        }
        ui.waitFor("hover popup", timeoutMs = 15_000) { (ui.showingWindows() - before).any { it.width > 40 && it.height > 20 } }
    }

    /** Adds a line using the missing key `timer_reset`, runs [block] with the caret on it, then restores the file. */
    internal suspend fun withResetLine(editor: Editor, block: suspend () -> Unit) {
        val original = ui.edt { editor.document.text }
        try {
            val anchor = "        SaveCancelButtons"
            write { editor.document.setText(original.replace(anchor, "        BasicText(stringResource(Res.string.timer_reset))\n$anchor")) }
            placeCaret(editor, "Res.string.timer_reset", "Res.string.".length + 3)
            delay(4_000)
            block()
        } finally {
            ui.clean()
            write { editor.document.setText(original) }
        }
    }

    internal fun createIntentionAction(): IntentionAction =
        IntentionManager.getInstance().availableIntentions.firstOrNull { action ->
            val unwrapped = (action as? IntentionActionDelegate)?.delegate ?: action
            unwrapped.javaClass.name.endsWith("KmpCreateResourceIntention")
        } ?: error("KmpCreateResourceIntention not registered")

    /** Changes files in a write-safe context (non-modal EDT; `ModalityState.any()` is not write-safe). */
    internal suspend fun write(block: () -> Unit) {
        withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) {
            WriteCommandAction.runWriteCommandAction(project) { block() }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            FileDocumentManager.getInstance().saveAllDocuments()
        }
    }

    /**
     * Runs [block] on the EDT without waiting (for actions that open modal dialogs). Non-modal by default, which is
     * write-safe; inside an open dialog pass `ModalityState.any()`.
     */
    internal fun later(modality: ModalityState = ModalityState.nonModal(), block: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({
            try {
                block()
            } catch (t: Throwable) {
                log("later failed: ${t.stackTraceToString()}")
            }
        }, modality)
    }

    /** Waits until TimerScreen.kt shows no error highlights (e.g. after the accessors were regenerated). */
    internal suspend fun waitNoErrors(timeoutMs: Long = 60_000) {
        val document = ui.edt { FileDocumentManager.getInstance().getDocument(file(TIMER_SCREEN))!! }
        runCatching {
            ui.waitFor("no errors in TimerScreen.kt", timeoutMs) {
                com.intellij.openapi.editor.impl.DocumentMarkupModel.forDocument(document, project, true).allHighlighters.none { h ->
                    com.intellij.codeInsight.daemon.impl.HighlightInfo.fromRangeHighlighter(h)?.severity == com.intellij.lang.annotation.HighlightSeverity.ERROR
                }
            }
        }.onFailure { log("TimerScreen.kt still has errors - continuing") }
    }

    /** Waits until the catalog count label has not changed for two seconds (background usage search done). */
    internal suspend fun waitStableCount(timeoutMs: Long = 60_000) {
        val end = System.currentTimeMillis() + timeoutMs
        var last = ui.edt { countLabel()?.text }
        var since = System.currentTimeMillis()
        while (System.currentTimeMillis() - since < 2_000) {
            check(System.currentTimeMillis() < end) { "Catalog count did not settle" }
            delay(250)
            val now = ui.edt { countLabel()?.text }
            if (now != last) { last = now; since = System.currentTimeMillis() }
        }
        log("count settled: $last")
    }

    @Suppress("unused")
    internal fun describe(c: Component) = "${c.javaClass.simpleName}@${c.bounds}"

    internal companion object {
        const val FRAME_WIDTH = 1440
        const val FRAME_HEIGHT = 900
        const val PROJECT_VIEW_WIDTH = 300
        const val CATALOG_HEIGHT_SHARE = 0.45
        const val EDITOR_FONT_SIZE = 14
        const val CATALOG_TOOL_WINDOW = "KMP Resources"
        const val CATALOG = "kmp-resources.yml"
        const val SETTINGS = "settings.gradle.kts"
        const val BUILD_COPY_SRC = "feature/timer/src/commonMain/composeResources/drawable/ic_timer.xml"
        const val BUILD_COPY = "feature/timer/build/generated/kmpResources/commonMain/composeResources/drawable/ic_timer.xml"
        const val TIMER_SCREEN = "feature/timer/src/commonMain/kotlin/demo/feature/timer/TimerScreen.kt"
        val COUNT_TEXT = Regex("""\d+ of \d+.*""")
    }
}
