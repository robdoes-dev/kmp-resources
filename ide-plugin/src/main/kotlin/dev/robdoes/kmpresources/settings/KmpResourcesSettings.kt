package dev.robdoes.kmpresources.settings

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.Transient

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

        /**
         * Stored name of [accessorUpdateMode]. A string rather than `enum()`: that one is an inline function, which
         * cannot be inlined from the Java 25 bytecode of IntelliJ 2026.3 into the plugin's Java 21 bytecode.
         */
        var accessorUpdates by string(AccessorUpdateMode.BATCHED.name)

        /**
         * When the Compose `Res.*` accessors of a module are regenerated after an edit changed its resource names;
         * a missing or unknown stored value means [AccessorUpdateMode.BATCHED].
         */
        @get:Transient
        var accessorUpdateMode: AccessorUpdateMode
            get() = AccessorUpdateMode.entries.firstOrNull { it.name == accessorUpdates } ?: AccessorUpdateMode.BATCHED
            set(value) {
                accessorUpdates = value.name
            }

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

    /** Values of [Options.accessorUpdateMode]. */
    enum class AccessorUpdateMode {
        /** Start the Gradle run right after each edit. */
        IMMEDIATELY,

        /** Start one Gradle run for all edits once no further edit came for a short time. */
        BATCHED,

        /** Do not start Gradle; the accessors follow with the next build or Gradle sync. */
        OFF,
    }

    companion object {
        fun getInstance(): KmpResourcesSettings = service()
    }
}
