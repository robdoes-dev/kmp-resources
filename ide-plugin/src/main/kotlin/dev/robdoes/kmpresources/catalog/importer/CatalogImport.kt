package dev.robdoes.kmpresources.catalog.importer

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.catalog.edit.GradleResourceSync
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.catalog.edit.SynchronousDocumentSave
import dev.robdoes.kmpresources.core.model.LocaleTag
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.nio.file.Path
import java.util.Properties

/**
 * Creates the catalog from the existing XML files of a project, step by step:
 *
 * 1. checks that `settings.gradle(.kts)` applies the Gradle plugin; if not, offers to add it and syncs Gradle,
 * 2. asks for the language of the unqualified `values/` folders ([ImportLocaleDialog]),
 * 3. runs `kmpResourcesImport` as a dry run and shows its report ([ImportPreviewDialog]),
 * 4. applies the import only after the user confirmed it.
 *
 * Every step continues on the EDT; Gradle runs in the background in between.
 */
internal class CatalogImport(private val project: Project, private val onApplied: () -> Unit) {

    /**
     * Starts the import with the plugin check.
     *
     * The steps run in a later EDT event: callers such as a status-text link run without the write-intent lock that
     * saving the settings document needs.
     */
    fun start() = onEdt(::checkPlugin)

    private fun checkPlugin() {
        val basePath = project.basePath ?: return
        val settings = SETTINGS_FILES.firstNotNullOfOrNull { LocalFileSystem.getInstance().refreshAndFindFileByPath("$basePath/$it") }
        if (settings == null) {
            notify(message("catalog.import.no.settings"), NotificationType.WARNING)
            return
        }
        val document = FileDocumentManager.getInstance().getDocument(settings) ?: return
        if (SettingsPluginScript.isApplied(document.text)) {
            askLocale()
            return
        }
        val version = pluginVersion()
        val answer = Messages.showYesNoDialog(
            project,
            message("catalog.import.plugin.missing", settings.name, SettingsPluginScript.PLUGIN_ID, version),
            message("catalog.import.title"),
            message("catalog.import.plugin.add"),
            Messages.getCancelButton(),
            Messages.getQuestionIcon(),
        )
        if (answer != Messages.YES) return
        WriteCommandAction.runWriteCommandAction(project, message("catalog.import.plugin.command"), null, {
            document.setText(SettingsPluginScript.withPlugin(document.text, kotlinDsl = settings.name.endsWith(".kts"), version = version))
        })
        SynchronousDocumentSave.save(document)
        notify(message("catalog.import.plugin.added", settings.name), NotificationType.INFORMATION)
        GradleResourceSync.syncProject(project) { success ->
            onEdt {
                if (success) askLocale() else notify(message("catalog.import.sync.failed"), NotificationType.WARNING)
            }
        }
    }

    /** Scans for translated `values-*` folders in the background, then asks for the default locale. */
    private fun askLocale() {
        val root = project.basePath?.let { Path.of(it) } ?: return
        // In the catalog service's scope: cancelled when the project closes, and visible (and cancellable) as progress.
        val service = KmpCatalogService.getInstance(project)
        service.launch(service) {
            val translations = withBackgroundProgress(project, message("catalog.import.scanning")) {
                val job = coroutineContext.job
                ImportLocales.translationsIn(root) { !job.isActive }.also { ensureActive() }
            }
            withContext(Dispatchers.EDT) {
                val dialog = ImportLocaleDialog(project, translations)
                if (dialog.showAndGet()) dryRun(dialog.locale)
            }
        }
    }

    /** Runs the import without `--apply` and shows the report. */
    private fun dryRun(locale: LocaleTag) {
        notify(message("catalog.import.checking"), NotificationType.INFORMATION)
        GradleResourceSync.importDryRun(project, locale) { success ->
            val report = reportFile()?.takeIf { success && it.isFile }?.readText()
            onEdt {
                val summary = report?.let(ImportReportSummary::parse)
                if (summary == null) {
                    notify(message("catalog.import.failed"), NotificationType.WARNING)
                } else if (ImportPreviewDialog(project, summary, report).showAndGet()) {
                    apply(locale, summary)
                }
            }
        }
    }

    private fun apply(locale: LocaleTag, summary: ImportReportSummary) {
        notify(message("catalog.import.started"), NotificationType.INFORMATION)
        GradleResourceSync.importCatalog(project, locale) { success ->
            project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }?.let { VfsUtil.markDirtyAndRefresh(true, true, false, it) }
            onEdt {
                onApplied()
                if (success) notify(message("catalog.import.applied", summary.entries, summary.files), NotificationType.INFORMATION)
                else notify(message("catalog.import.failed"), NotificationType.WARNING)
            }
        }
    }

    private fun reportFile(): File? = project.basePath?.let { File(it, REPORT) }

    private fun onEdt(action: () -> Unit) = ApplicationManager.getApplication().invokeLater(action, project.disposed)

    private fun notify(text: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP).createNotification(text, type).notify(project)
    }

    internal companion object {
        private const val NOTIFICATION_GROUP = "KMP Resources"
        private const val REPORT = "build/kmpResources/import-report.md"
        private val SETTINGS_FILES = listOf("settings.gradle.kts", "settings.gradle")

        /**
         * Version of this IDE plugin; the Gradle plugin is released with the same version. Read from a resource that
         * the build fills in, because the platform APIs for the own plugin descriptor are internal.
         */
        fun pluginVersion(): String = CatalogImport::class.java.getResourceAsStream("/kmp-resources-version.properties")
            ?.use { stream -> Properties().apply { load(stream) }.getProperty("version") }
            ?: error("kmp-resources-version.properties is missing from the plugin")
    }
}
