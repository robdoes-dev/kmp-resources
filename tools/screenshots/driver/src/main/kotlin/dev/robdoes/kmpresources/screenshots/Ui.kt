package dev.robdoes.kmpresources.screenshots

import com.intellij.ide.IdeEventQueue
import com.intellij.notification.Notification
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DialogWrapperDialog
import com.intellij.openapi.wm.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.JFrame
import javax.swing.RootPaneContainer
import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

/**
 * In-process UI helpers for the screenshot driver. Every interaction is a Swing event dispatched inside the IDE, so
 * no macOS accessibility permission is needed; only [capture] calls `screencapture`, which needs the screen
 * recording permission of the app that started the run.
 */
internal class Ui(val project: Project, private val outDir: File, private val log: (String) -> Unit) {

    /** Runs [block] on the EDT, also while a modal dialog is open. */
    suspend fun <T> edt(block: () -> T): T = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { block() }

    /** Runs [block] on the EDT in a write-safe context (no modal dialog open); for model changes such as opening files. */
    suspend fun <T> safeEdt(block: () -> T): T = withContext(Dispatchers.EDT + ModalityState.nonModal().asContextElement()) { block() }

    /** Polls [condition] on the EDT until it holds; fails with [what] after [timeoutMs]. */
    suspend fun waitFor(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!edt(condition)) {
            if (System.currentTimeMillis() > end) error("Timed out waiting for $what")
            delay(200)
        }
    }

    /** Polls [supplier] on the EDT until it returns non-null. */
    suspend fun <T : Any> waitForValue(what: String, timeoutMs: Long = 30_000, supplier: () -> T?): T {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            edt(supplier)?.let { return it }
            if (System.currentTimeMillis() > end) error("Timed out waiting for $what")
            delay(200)
        }
    }

    val frame: JFrame get() = WindowManager.getInstance().getFrame(project) ?: error("No IDE frame")

    // ---------------------------------------------------------------------------------------------------------
    // Window and screen

    /** Places the IDE frame with a logical size of [width]x[height] centered on the Retina (MacBook) screen. */
    suspend fun placeFrame(width: Int, height: Int) = edt {
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
            .maxBy { it.defaultConfiguration.defaultTransform.scaleX * 10_000 + it.defaultConfiguration.bounds.width / 10_000.0 }
        val config = screen.defaultConfiguration
        val bounds = config.bounds
        val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
        val usableHeight = bounds.height - insets.top - insets.bottom
        val frame = frame
        frame.extendedState = JFrame.NORMAL
        frame.bounds = Rectangle(
            bounds.x + (bounds.width - width) / 2,
            bounds.y + insets.top + ((usableHeight - height) / 2).coerceAtLeast(0),
            width,
            height,
        )
        log("frame placed on ${screen.iDstring} (scale ${config.defaultTransform.scaleX}) at ${frame.bounds}")
    }

    /** Brings the IDE to the front so `screencapture` sees it above every other app. */
    suspend fun bringToFront() = edt {
        runCatching { java.awt.Desktop.getDesktop().requestForeground(true) }
        frame.toFront()
        frame.requestFocus()
    }

    // ---------------------------------------------------------------------------------------------------------
    // Capture

    /** Directory of the running "KMP Screenshot Helper" (run.sh), which holds the screen recording permission. */
    private val helperDir: File? = System.getProperty("kmpres.screenshots.helper")?.takeIf { it.isNotBlank() }?.let(::File)

    /**
     * Captures the screen region [region] (screen coordinates, logical pixels) as `<id>.png` in Retina resolution.
     * The capture itself is done by the helper app (a request file in its directory); the IDE never calls
     * `screencapture`, so macOS does not ask the IDE for a permission. Without the helper (debug run) the IDE
     * windows are painted from Swing instead - good enough to check a run, but without native title bars.
     */
    suspend fun capture(id: String, region: Rectangle, settleMs: Long = 900) {
        delay(settleMs)
        edt {
            clearErrors()
            // IDE notifications (SDK updates, tips) that popped up during the shot; our own balloons stay.
            NotificationsManager.getNotificationsManager().getNotificationsOfType(Notification::class.java, project)
                .filter { it.groupId != "KMP Resources" }.forEach(Notification::expire)
        }
        val file = File(outDir, "$id.png")
        file.delete()
        val helper = helperDir
        if (helper == null) {
            edt { paint(region, file) }
            log("painted $id ($region)")
            return
        }
        val requests = File(helper, "requests").apply { mkdirs() }
        val temp = File(requests, "$id.tmp")
        temp.writeText("${region.x} ${region.y} ${region.width} ${region.height} ${file.path}")
        check(temp.renameTo(File(requests, "$id.req"))) { "Could not hand $id to the helper" }
        val end = System.currentTimeMillis() + 20_000
        while (File(requests, "$id.req").exists() || !file.isFile) {
            check(System.currentTimeMillis() < end) { "Helper did not capture $id (is KMP Screenshot Helper running?)" }
            delay(100)
        }
        log("captured $id ($region)")
    }

    /** Paints all IDE windows inside [region] into [file] at 2x scale, bottom window first. Call on the EDT. */
    private fun paint(region: Rectangle, file: File) {
        val image = BufferedImage(region.width * 2, region.height * 2, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.scale(2.0, 2.0)
        val windows = showingWindows().filter { it.bounds.intersects(region) }.sortedBy { if (it === frame) 0 else 1 }
        for (window in windows) {
            val root = (window as? RootPaneContainer)?.rootPane ?: continue
            val origin = Point(0, 0)
            SwingUtilities.convertPointToScreen(origin, root)
            val wg = g.create(origin.x - region.x, origin.y - region.y, root.width, root.height)
            root.paint(wg)
            wg.dispose()
        }
        g.dispose()
        ImageIO.write(image, "png", file)
    }

    /** Captures the whole IDE frame. */
    suspend fun captureFrame(id: String, settleMs: Long = 900) {
        bringToFront()
        capture(id, edt { frame.bounds }, settleMs)
    }

    /** Captures the frame plus [extra] windows (popups that reach beyond the frame, such as toolbar menus). */
    suspend fun captureFrameWith(id: String, extra: Collection<Window>, settleMs: Long = 900) {
        bringToFront()
        delay(settleMs)
        val region = edt { extra.filter { it.isShowing }.fold(frame.bounds) { acc, w -> acc.union(w.bounds) } }
        capture(id, region, settleMs = 150)
    }

    /**
     * Captures the topmost dialog plus a small margin. The bounds are read after [settleMs], when the dialog has its
     * final size; tooltips of the window below are hidden first.
     */
    suspend fun captureDialog(id: String, margin: Int = 0, settleMs: Long = 900) {
        edt { hideTooltips() }
        delay(settleMs)
        val bounds = edt { topDialogWindow()?.bounds } ?: error("No dialog open for $id")
        capture(id, Rectangle(bounds.x - margin, bounds.y - margin, bounds.width + 2 * margin, bounds.height + 2 * margin), settleMs = 200)
    }

    /** Closes the open popup of every combo box in [window]. Call on the EDT. */
    fun hidePopups(window: Window) {
        window.findAll(javax.swing.JComboBox::class.java).forEach { it.hidePopup() }
    }

    /** Hides Swing and IDE tooltips. Call on the EDT. */
    fun hideTooltips() {
        runCatching { com.intellij.ide.IdeTooltipManager.getInstance().hideCurrentNow(false) }
        javax.swing.ToolTipManager.sharedInstance().apply { isEnabled = false; isEnabled = true }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Dialogs, popups, notifications

    fun showingWindows(): List<Window> = Window.getWindows().filter { it.isShowing }

    /**
     * The topmost dialog window: a [DialogWrapperDialog] or any other titled dialog or frame besides the IDE frame
     * (the settings window of newer IDEs is neither a [DialogWrapperDialog] nor modal). Popups and tooltips are
     * untitled windows and do not count.
     */
    fun topDialogWindow(): Window? = showingWindows().lastOrNull { it !== frame && isDialogWindow(it) }

    private fun isDialogWindow(window: Window): Boolean =
        window is DialogWrapperDialog || (window is java.awt.Dialog && !window.title.isNullOrBlank()) ||
            (window is java.awt.Frame && !window.title.isNullOrBlank())

    /** Logs every showing window, for diagnosing a dialog that was not found. */
    fun logWindows(reason: String) {
        log("windows ($reason):")
        Window.getWindows().forEach { w ->
            log("  ${w.javaClass.name} title='${titleOf(w)}' modal=${(w as? java.awt.Dialog)?.isModal} frame=${w === frame} showing=${w.isShowing} bounds=${w.bounds}")
        }
    }

    fun topDialog(): DialogWrapper? = (topDialogWindow() as? DialogWrapperDialog)?.dialogWrapper

    private fun titleOf(window: Window): String =
        (window as? DialogWrapperDialog)?.dialogWrapper?.title ?: (window as? java.awt.Dialog)?.title.orEmpty()

    /** Waits for a dialog whose title contains [what] (any dialog if empty) and returns its window. */
    suspend fun waitForDialog(what: String, timeoutMs: Long = 30_000): Window =
        try {
            waitForValue("dialog '$what'", timeoutMs) { topDialogWindow()?.takeIf { what.isEmpty() || titleOf(it).contains(what, ignoreCase = true) } }
        } catch (e: IllegalStateException) {
            edt { logWindows("no dialog '$what'") }
            throw e
        }

    /** Closes every open dialog without running its cancel logic (no "discard changes?" questions). */
    suspend fun closeDialogs() {
        repeat(6) {
            val window = edt { topDialogWindow() } ?: return
            edt {
                val wrapper = (window as? DialogWrapperDialog)?.dialogWrapper
                if (wrapper != null) {
                    wrapper.close(DialogWrapper.CANCEL_EXIT_CODE)
                } else {
                    log("closing dialog '${titleOf(window)}' (${window.javaClass.name})")
                    window.dispatchEvent(java.awt.event.WindowEvent(window, java.awt.event.WindowEvent.WINDOW_CLOSING))
                }
            }
            delay(500)
            edt { if (window.isShowing && window !is DialogWrapperDialog) window.dispose() }
        }
        if (edt { topDialogWindow() } != null) log("WARNING: a dialog is still open after closeDialogs")
    }

    /** Closes dialogs that are not ours, e.g. sign-in or "what's new" windows of the IDE at startup. */
    suspend fun closeForeignWindows() = edt {
        showingWindows().filter { it !== frame && it is java.awt.Dialog && it !is DialogWrapperDialog }.forEach {
            log("closing foreign window '${(it as java.awt.Dialog).title}' (${it.javaClass.name})")
            it.dispose()
        }
    }

    /** Closes popups and expires notifications so the next shot starts clean. */
    suspend fun clean() {
        closeDialogs()
        edt {
            IdeEventQueue.getInstance().popupManager.closeAllPopups()
            clearErrors()
            val manager = NotificationsManager.getNotificationsManager()
            (manager.getNotificationsOfType(Notification::class.java, project) + manager.getNotificationsOfType(Notification::class.java, null))
                .forEach(Notification::expire)
        }
        delay(300)
    }

    /**
     * Removes the red "IDE error occurred" indicator, which must not be in the shots. Each error is logged first,
     * classified by the first frame of our code: the plugin itself, this driver, or another plugin. Call on the EDT.
     *
     * @return the number of errors from the plugin itself.
     */
    fun clearErrors(): Int {
        val pool = com.intellij.diagnostic.MessagePool.getInstance()
        var pluginErrors = 0
        pool.getFatalErrors(false, true).forEach { error ->
            val text = error.throwableText
            val ownFrame = text.lineSequence().firstOrNull { it.contains("dev.robdoes.kmpresources") }
            val kind = when {
                ownFrame == null -> "ide error (other plugin)"
                ownFrame.contains(".screenshots.") -> "DRIVER ERROR"
                else -> "PLUGIN ERROR".also { pluginErrors++ }
            }
            log("$kind: ${text.lineSequence().take(if (ownFrame != null) 15 else 2).joinToString(" | ")}")
        }
        pool.clearErrors()
        return pluginErrors
    }

    // ---------------------------------------------------------------------------------------------------------
    // Components and synthetic input

    inline fun <reified T : Component> Component.find(noinline predicate: (T) -> Boolean = { true }): T? =
        findAll(T::class.java, predicate).firstOrNull()

    fun <T : Component> Component.findAll(type: Class<T>, predicate: (T) -> Boolean = { true }): List<T> {
        val result = mutableListOf<T>()
        fun walk(c: Component) {
            if (type.isInstance(c) && predicate(type.cast(c))) result += type.cast(c)
            if (c is Container) c.components.forEach(::walk)
        }
        walk(this)
        return result
    }

    /** Dispatches a full left click ([count] = 2 for a double click) at [point] of [component]. Call on the EDT. */
    fun click(component: Component, point: Point, count: Int = 1) {
        val now = System.currentTimeMillis()
        for (n in 1..count) {
            for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                val mask = if (id == MouseEvent.MOUSE_PRESSED) InputEvent.BUTTON1_DOWN_MASK else 0
                component.dispatchEvent(MouseEvent(component, id, now, mask, point.x, point.y, n, false, MouseEvent.BUTTON1))
            }
        }
    }

    /** Dispatches a mouse move to [point] of [component] (hover popups, tooltips). Call on the EDT. */
    fun hover(component: Component, point: Point) {
        val now = System.currentTimeMillis()
        component.dispatchEvent(MouseEvent(component, MouseEvent.MOUSE_ENTERED, now, 0, point.x, point.y, 0, false))
        component.dispatchEvent(MouseEvent(component, MouseEvent.MOUSE_MOVED, now, 0, point.x, point.y, 0, false))
    }

    /** Screen bounds of [component]. */
    fun screenBounds(component: Component): Rectangle {
        val origin = Point(0, 0)
        SwingUtilities.convertPointToScreen(origin, component)
        return Rectangle(origin.x, origin.y, component.width, component.height)
    }
}
