package dev.robdoes.kmpresources.settings

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import dev.robdoes.kmpresources.catalog.KmpCatalogService
import dev.robdoes.kmpresources.core.infrastructure.i18n.KmpResourcesBundle.message

/**
 * Settings → Tools → KMP Resources.
 *
 * Contains only what the IDE does not offer itself; shortcuts, inspections and notifications link to the
 * corresponding IDE settings pages.
 */
internal class KmpResourcesConfigurable(private val project: Project) :
    BoundSearchableConfigurable(message("settings.display.name"), "dev.robdoes.kmpresources.settings") {

    override fun createPanel() = panel {
        val personal = KmpResourcesSettings.getInstance().state
        val projectOptions = KmpResourcesProjectSettings.getInstance(project).state

        group(message("settings.group.project")) {
            row(message("settings.catalog.path")) {
                textField()
                    .bindText({ projectOptions.catalogPath.orEmpty() }, { projectOptions.catalogPath = it.trim().ifEmpty { null } })
                    .align(AlignX.FILL)
                    .comment(message("settings.catalog.path.comment"))
            }
            row { comment(message("settings.team.settings.comment")) }
        }

        group(message("settings.group.editing")) {
            row { checkBox(message("settings.auto.sync")).bindSelected(personal::autoSyncAfterSave).comment(message("settings.auto.sync.comment")) }
            row { checkBox(message("settings.confirm.discard")).bindSelected(personal::confirmDiscardChanges) }
            row { checkBox(message("settings.markers")).bindSelected(personal::showClashAndDuplicateMarkers) }
        }

        group(message("settings.group.code")) {
            row { checkBox(message("settings.hover")).bindSelected(personal::showTranslationsOnHover) }
            row { checkBox(message("settings.folding")).bindSelected(personal::foldResourceReferences) }
            row(message("settings.preview.locale")) {
                textField()
                    .bindText({ personal.previewLocale.orEmpty() }, { personal.previewLocale = it.trim().ifEmpty { null } })
                    .comment(message("settings.preview.locale.comment"))
            }
        }

        group(message("settings.group.ide")) {
            row {
                link(message("settings.link.keymap")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Keymap") }
                comment(message("settings.link.keymap.comment"))
            }
            row {
                link(message("settings.link.inspections")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Inspections") }
                comment(message("settings.link.inspections.comment"))
            }
            row {
                link(message("settings.link.notifications")) { ShowSettingsUtil.getInstance().showSettingsDialog(project, "Notifications") }
                comment(message("settings.link.notifications.comment"))
            }
        }
    }

    override fun apply() {
        super.apply()
        // The catalog path may have changed.
        KmpCatalogService.getInstance(project).requestReload()
    }
}
