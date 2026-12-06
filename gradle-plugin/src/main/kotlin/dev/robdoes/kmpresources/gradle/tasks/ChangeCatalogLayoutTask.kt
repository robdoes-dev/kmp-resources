package dev.robdoes.kmpresources.gradle.tasks

import dev.robdoes.kmpresources.core.model.LayoutMode
import dev.robdoes.kmpresources.core.yaml.CatalogLayout
import dev.robdoes.kmpresources.core.yaml.CatalogWriter
import dev.robdoes.kmpresources.gradle.internal.CatalogFiles
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import java.io.File

/**
 * Rewrites the catalog in another [CatalogLayout]: `kmpResourcesSplit` moves every non-default locale into its own
 * `<name>.<locale>.yml`, `kmpResourcesMerge` puts everything back into the base file. The catalog content does not
 * change; generated resources are not affected.
 */
@UntrackedTask(because = "Rewrites the catalog files in place")
public abstract class ChangeCatalogLayoutTask : DefaultTask() {

    /** The base catalog file. */
    @get:Internal
    public abstract val catalogFile: RegularFileProperty

    /** The layout to write. */
    @get:Input
    public abstract val layout: Property<CatalogLayout>

    @TaskAction
    public fun rewrite() {
        val catalogFiles = CatalogFiles(catalogFile.get().asFile)
        // Persist the choice in the catalog settings so the IDE and later writes keep this layout.
        val mode = if (layout.get() == CatalogLayout.SPLIT) LayoutMode.SPLIT else LayoutMode.INLINE
        val catalog = catalogFiles.parseOrThrow().let { it.copy(settings = it.settings.copy(layout = mode)) }
        val files = CatalogWriter(catalogFiles.fileNames).write(catalog, layout.get())
        val directory = catalogFiles.baseFile.parentFile
        catalogFiles.localeFiles.filter { it.name !in files }.forEach { obsolete ->
            obsolete.delete()
            logger.lifecycle("KMP Resources: removed {}", obsolete.name)
        }
        files.forEach { (name, content) ->
            File(directory, name).writeText(content)
            logger.lifecycle("KMP Resources: wrote {}", name)
        }
    }
}
