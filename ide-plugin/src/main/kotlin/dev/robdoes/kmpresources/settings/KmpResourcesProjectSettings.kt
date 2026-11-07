package dev.robdoes.kmpresources.settings

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * Project settings of the IDE plugin, stored in `.idea/kmpResources.xml` (shareable via VCS).
 */
@Service(Service.Level.PROJECT)
@State(name = "KmpResourcesProjectSettings", storages = [Storage("kmpResources.xml")])
internal class KmpResourcesProjectSettings : SimplePersistentStateComponent<KmpResourcesProjectSettings.Options>(Options()) {

    /** Persisted options with their defaults. */
    class Options : BaseState() {
        /**
         * Catalog path relative to the project root. `null` uses `kmp-resources.yml`. Must match
         * `kmpResources.catalogFile` in `settings.gradle.kts` when that is changed.
         */
        var catalogPath by string(null)
    }

    companion object {
        fun getInstance(project: Project): KmpResourcesProjectSettings = project.service()
    }
}
