package dev.robdoes.kmpresources.catalog.ui

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.catalog.CatalogNavigation
import dev.robdoes.kmpresources.catalog.edit.ComposeBuildOutputFiles
import dev.robdoes.kmpresources.catalog.edit.ModuleBuildDirs
import dev.robdoes.kmpresources.catalog.edit.ProjectModules
import dev.robdoes.kmpresources.catalog.ignore.IgnoreFiles
import dev.robdoes.kmpresources.core.ignore.IgnoreRules
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import dev.robdoes.kmpresources.core.xml.ResourceXml
import dev.robdoes.kmpresources.error.catchingFailures
import java.util.function.Function
import javax.swing.JComponent

/**
 * Banner on every file in a module's build-directory output for `settings.composeResourcesOutput: build`
 * (`<build dir>/generated/kmpResources/<sourceSet>/composeResources/…`, see [ComposeBuildOutputFiles]). Compose reads
 * only that directory, so its navigation (`Res.drawable.x`, `Res.string.x` of hand-written XML) opens these files.
 *
 * - A copy of a `src/` file (any file type: images, fonts, hand-written XML): edits are lost at the next build; offers
 *   to open the original in `src/` if it exists.
 * - A generated XML file (carries the marker): generated from the catalog into the build directory, with a link to the
 *   catalog. A hand-edited one gets a warning; "apply edits to catalog" and "discard" are not offered here (see
 *   [GeneratedXmlNotificationProvider] for `src/`), because every build overwrites the file anyway.
 *
 * Separate from [GeneratedXmlNotificationProvider], which handles only resource XML below `src/` and must keep its
 * behaviour; this provider never matches a file below `src/`.
 */
internal class BuildOutputNotificationProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        val located = BuildOutputFile.locate(project, file) ?: return null
        return Function { editor ->
            when (located) {
                is BuildOutputFile.Copy -> EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning).apply {
                    text = message("build.output.copy.banner", located.srcPath)
                    located.original?.let { original ->
                        createActionLabel(message("build.output.copy.open")) { OpenFileDescriptor(project, original).navigate(true) }
                    }
                }
                is BuildOutputFile.Generated -> {
                    val status = if (located.modified) EditorNotificationPanel.Status.Warning else EditorNotificationPanel.Status.Info
                    EditorNotificationPanel(editor, status).apply {
                        text = message(if (located.modified) "build.output.generated.modified" else "build.output.generated.banner")
                        createActionLabel(message("catalog.yaml.banner.open")) { CatalogNavigation.show(project) }
                    }
                }
            }
        }
    }
}

/** What a file in a module's build-directory output is: a copy of a `src/` file or a generated XML file. */
internal sealed interface BuildOutputFile {

    /**
     * A copy of `src/<sourceSet>/composeResources/<rest>`, made by the Gradle plugin (`ComposeBuildOutput.mirror`).
     *
     * @property srcPath the original's path relative to the module directory (`src/commonMain/composeResources/…`).
     * @property original the original file, or `null` if it no longer exists (the next build deletes the copy).
     */
    data class Copy(val srcPath: String, val original: VirtualFile?) : BuildOutputFile

    /**
     * A string resource XML generated from the catalog into the build directory.
     *
     * @property modified whether it was edited by hand since generation (its semantic hash no longer matches the marker).
     */
    data class Generated(val modified: Boolean) : BuildOutputFile

    companion object {
        private const val SRC = "src"

        /**
         * Classifies [file] if it lies in `<build dir>/generated/kmpResources/<sourceSet>/composeResources/` of the
         * Gradle module that contains it, with the build directory from [ModuleBuildDirs] (as
         * [GeneratedResources][dev.robdoes.kmpresources.catalog.edit.GeneratedResources] resolves it); `null` for any other file.
         *
         * The split follows the Gradle plugin's copy step: an XML file directly in a `values*` directory that carries
         * the marker is generated, unless its `src/` counterpart is hand-written or ignored (then that file was copied
         * over it); everything else is a copy.
         */
        fun locate(project: Project, file: VirtualFile): BuildOutputFile? {
            if (file.isDirectory || !file.isInLocalFileSystem) return null
            // Cheap filter before the module and build directory lookups; the check below decides.
            if ("/${ComposeBuildOutputFiles.OUTPUT_DIR}/" !in file.path) return null
            val module = ProjectModules.moduleOf(project, file) ?: return null
            val root = ModuleBuildDirs.of(project, module)?.resolve(ComposeBuildOutputFiles.OUTPUT_DIR)?.normalize() ?: return null
            val path = file.toNioPathOrNull()?.normalize() ?: return null
            if (!path.startsWith(root)) return null
            val segments = root.relativize(path).map { it.toString() }
            if (segments.size < 3 || segments[1] != ResourcePlatform.COMPOSE.resourceDirName) return null
            val srcPath = (listOf(SRC) + segments).joinToString("/")
            val original = ProjectModules.directory(project, module)?.findFileByRelativePath(srcPath)?.takeIf { !it.isDirectory }
            val valuesXml = segments.size == 4 && segments[2].startsWith(ResourcePlatform.VALUES) && file.name.endsWith(".xml")
            if (valuesXml) {
                val text = text(file)
                val generated = text != null && ResourceXml.readMarker(text) != null &&
                    (original == null || isGeneratedLeftover(project, original))
                if (generated) {
                    val modified = catchingFailures { ResourceXml.read(text, ResourcePlatform.COMPOSE) }.getOrNull()?.isModifiedSinceGeneration == true
                    return Generated(modified)
                }
            }
            return Copy(srcPath, original)
        }

        /** Whether [srcFile] is a generated file left in `src/` (marker, not ignored), which the copy step skips. */
        private fun isGeneratedLeftover(project: Project, srcFile: VirtualFile): Boolean {
            val text = text(srcFile) ?: return false
            if (ResourceXml.readMarker(text) == null) return false
            val rules = IgnoreRules.parse(IgnoreFiles.read(project))
            return rules.isEmpty || IgnoreFiles.relativePath(project, srcFile)?.let(rules::isIgnored) != true
        }

        /** The text of [file], including unsaved editor changes; `null` if it cannot be read. */
        private fun text(file: VirtualFile): String? =
            FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: catchingFailures { VfsUtilCore.loadText(file) }.getOrNull()
    }
}
