package dev.robdoes.kmpresources.settings

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

/**
 * Personal (per developer, application-wide) preferences of the IDE plugin.
 *
 * Team settings that Gradle needs as well live in the catalog's `settings:` block; shortcuts, inspection severities
 * and notification styles are configured with the IDE's own Keymap, Inspections and Notifications settings.
 */
@Service(Service.Level.APP)
@State(name = "KmpResourcesSettings", storages = [Storage("kmpResources.xml")], category = SettingsCategory.PLUGINS)
internal class KmpResourcesSettings : SimplePersistentStateComponent<KmpResourcesSettings.Options>(Options()) {

    /** Persisted options with their defaults. */
    class Options : BaseState() {
        /** Regenerate the affected modules right after saving a change in the editor dialog. */
        var autoSyncAfterSave by property(true)

        /** Show the text of `Res.string.x` references as code folding, like Android Studio does for `R.string`. */
        var foldResourceReferences by property(false)

        /** Locale used for folding and inline previews; `null` uses the catalog's default locale. */
        var previewLocale by string(null)

        /** Show all translations in the quick documentation popup of `Res.string.x`. */
        var showTranslationsOnHover by property(true)

        /** Highlight name clashes and duplicate values in the table. */
        var showClashAndDuplicateMarkers by property(true)

        /** Ask before closing an edit dialog with unsaved changes. */
        var confirmDiscardChanges by property(true)
    }

    companion object {
        fun getInstance(): KmpResourcesSettings = service()
    }
}
