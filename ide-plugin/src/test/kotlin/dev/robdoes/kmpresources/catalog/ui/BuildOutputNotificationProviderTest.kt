package dev.robdoes.kmpresources.catalog.ui

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.EditorNotificationPanel
import dev.robdoes.kmpresources.KmpResourcesBundle.message
import dev.robdoes.kmpresources.catalog.CatalogState
import dev.robdoes.kmpresources.catalog.CatalogTestSupport
import dev.robdoes.kmpresources.catalog.DiskProjectSupport
import dev.robdoes.kmpresources.core.generate.ResourceGenerator
import dev.robdoes.kmpresources.core.model.ModulePath
import dev.robdoes.kmpresources.core.xml.ResourcePlatform
import java.beans.PropertyChangeListener
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * The banner on files in a module's build-directory output (`settings.composeResourcesOutput: build`;
 * docs/gradle/generation.md, "What changes when Compose reads the build directory"): the Gradle plugin copies every
 * file of `src/<sourceSet>/composeResources` to `<build dir>/generated/kmpResources/<sourceSet>/composeResources` and
 * writes the generated XML there, and Compose navigation opens those files.
 *
 * - A copy (any file type) warns that edits are lost and offers to open the `src/` original.
 * - A generated XML there says it is generated into the build directory and links to the catalog.
 * - Files below `src/` keep the banner of [GeneratedXmlNotificationProvider] and get none from this provider.
 *
 * The Compose module `:app` lives on disk below the project root; without a Gradle sync its build directory is the
 * Gradle default `app/build` ([dev.robdoes.kmpresources.catalog.edit.ModuleBuildDirs]).
 */
internal class BuildOutputNotificationProviderTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private lateinit var disk: DiskProjectSupport
    private lateinit var state: CatalogState.Loaded
    private val app = ModulePath.parse(":app")
    private val output = "app/build/generated/kmpResources/commonMain/composeResources"
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D)

    override fun setUp() {
        super.setUp()
        disk = DiskProjectSupport(project, module).apply { setUp() }
        disk.file("app/build.gradle.kts", "")
        state = CatalogTestSupport.useCatalog(
            project,
            """
            schemaVersion: 1
            defaultLocale: en
            locales: [en]
            settings:
              composeResourcesOutput: build
            strings:
              ":app/title": { modules: [":app"], values: { en: "Title" } }
            """,
        )
    }

    override fun tearDown() {
        try {
            runInEdtAndWait { FileEditorManagerEx.getInstanceEx(project).closeAllFiles() }
            disk.tearDown()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** Writes [bytes] to [relativePath] below the project root and returns its virtual file. */
    private fun binary(relativePath: String, bytes: ByteArray): VirtualFile {
        val path = Path.of(project.basePath!!).resolve(relativePath)
        Files.createDirectories(path.parent)
        Files.write(path, bytes)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    /** The generated `values/strings.xml` of `:app`, as the Gradle plugin writes it. */
    private fun generatedXml(): String =
        ResourceGenerator.plan(state.catalog, app, ResourcePlatform.COMPOSE).files.single { it.relativeDir.endsWith("/values") }
            .render(ResourcePlatform.COMPOSE, state.baseFile.name)

    /**
     * The banner of this provider for [file]; `null` if there is none. Text files are opened in a real editor; for
     * binary files the test editor manager opens no editor (it only supports text), so a plain [FileEditor] stands in
     * for the image editor: the provider does not depend on the editor type.
     */
    private fun banner(file: VirtualFile): EditorNotificationPanel? = runInEdtAndGet {
        val editor = if (file.fileType.isBinary) BinaryEditor(file) else FileEditorManager.getInstance(project).openFile(file, false).first()
        BuildOutputNotificationProvider().collectNotificationData(project, file)?.apply(editor) as EditorNotificationPanel?
    }

    /** A minimal non-text [FileEditor] for [file], like an image or font viewer. */
    private class BinaryEditor(private val file: VirtualFile) : UserDataHolderBase(), FileEditor {
        override fun getComponent(): JComponent = JPanel()
        override fun getPreferredFocusedComponent(): JComponent? = null
        override fun getName(): String = "binary"
        override fun setState(state: FileEditorState) = Unit
        override fun isModified(): Boolean = false
        override fun isValid(): Boolean = true
        override fun addPropertyChangeListener(listener: PropertyChangeListener) = Unit
        override fun removePropertyChangeListener(listener: PropertyChangeListener) = Unit
        override fun dispose() = Unit
        override fun getFile(): VirtualFile = file
    }

    fun testCopiedBinaryFileWarnsAndOffersTheOriginal() {
        val original = binary("app/src/commonMain/composeResources/drawable/logo.png", png)
        val copy = binary("$output/drawable/logo.png", png)

        val panel = banner(copy)!!

        assertEquals(message("build.output.copy.banner", "src/commonMain/composeResources/drawable/logo.png"), panel.text)
        assertNotNull(panel.findLabelByName(message("build.output.copy.open")))
        assertEquals(BuildOutputFile.Copy("src/commonMain/composeResources/drawable/logo.png", original), runInEdtAndGet { BuildOutputFile.locate(project, copy) })
    }

    fun testCopyLocatesItsOriginalInSrc() {
        val original = binary("app/src/commonMain/composeResources/font/body.ttf", byteArrayOf(0, 1, 0, 0))
        val copy = binary("$output/font/body.ttf", byteArrayOf(0, 1, 0, 0))

        val located = runInEdtAndGet { BuildOutputFile.locate(project, copy) }

        assertEquals(BuildOutputFile.Copy("src/commonMain/composeResources/font/body.ttf", original), located)
    }

    fun testCopyWithoutOriginalHasNoOpenAction() {
        val copy = binary("$output/drawable/removed.png", png)

        val panel = banner(copy)!!

        assertEquals(message("build.output.copy.banner", "src/commonMain/composeResources/drawable/removed.png"), panel.text)
        assertNull("no original to open", panel.findLabelByName(message("build.output.copy.open")))
    }

    fun testCopiedHandWrittenXmlIsACopy() {
        val xml = "<resources>\n    <string name=\"hand\">Hand</string>\n</resources>\n"
        val original = disk.file("app/src/commonMain/composeResources/values/hand.xml", xml)
        val copy = disk.file("$output/values/hand.xml", xml)

        val panel = banner(copy)!!

        assertEquals(message("build.output.copy.banner", "src/commonMain/composeResources/values/hand.xml"), panel.text)
        assertEquals(BuildOutputFile.Copy("src/commonMain/composeResources/values/hand.xml", original), runInEdtAndGet { BuildOutputFile.locate(project, copy) })
        runInEdtAndWait { panel.findLabelByName(message("build.output.copy.open"))!!.doClick() }
        val selected = runInEdtAndGet { FileEditorManager.getInstance(project).selectedFiles.toList() }
        assertEquals("Open original opens the src/ file", listOf(original), selected)
        assertNull("the src/ provider does not show its banner on build copies", runInEdtAndGet { GeneratedXmlNotificationProvider().collectNotificationData(project, copy) })
    }

    fun testGeneratedXmlInTheBuildDirectoryLinksToTheCatalog() {
        val generated = disk.file("$output/values/strings.xml", generatedXml())

        val panel = banner(generated)!!

        assertEquals(message("build.output.generated.banner"), panel.text)
        assertNotNull(panel.findLabelByName(message("catalog.yaml.banner.open")))
        assertNull("no apply flow for build output", panel.findLabelByName(message("generated.banner.apply")))
        assertNull(panel.findLabelByName(message("generated.banner.discard")))
    }

    fun testGeneratedXmlWithALeftoverInSrcIsStillGenerated() {
        // A generated file left in src/ from source output is not copied (ComposeBuildOutput.mirror), so it is no original.
        disk.file("app/src/commonMain/composeResources/values/strings.xml", generatedXml())
        val generated = disk.file("$output/values/strings.xml", generatedXml())

        assertEquals(BuildOutputFile.Generated(modified = false), runInEdtAndGet { BuildOutputFile.locate(project, generated) })
    }

    fun testHandEditedGeneratedXmlInTheBuildDirectoryWarns() {
        val generated = disk.file("$output/values/strings.xml", generatedXml())
        runInEdtAndWait {
            val document = FileDocumentManager.getInstance().getDocument(generated)!!
            WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace(">Title<", ">Edited<")) }
        }

        val panel = banner(generated)!!

        assertEquals(message("build.output.generated.modified"), panel.text)
        assertNotNull(panel.findLabelByName(message("catalog.yaml.banner.open")))
        assertNull(panel.findLabelByName(message("generated.banner.apply")))
    }

    fun testFilesBelowSrcKeepTheirBehaviour() {
        val image = binary("app/src/commonMain/composeResources/drawable/logo.png", png)
        val generated = disk.file("app/src/commonMain/composeResources/values/strings.xml", generatedXml())

        assertNull("no banner on src/ images", banner(image))
        assertNull("no build-output banner on src/ XML", banner(generated))
        val panel = runInEdtAndGet {
            val editor = FileEditorManager.getInstance(project).openFile(generated, false).first()
            GeneratedXmlNotificationProvider().collectNotificationData(project, generated)!!.apply(editor) as EditorNotificationPanel
        }
        assertEquals("src/ XML keeps the generated banner", message("generated.banner"), panel.text)
    }

    fun testOtherBuildDirectoriesGetNoBanner() {
        val other = binary("app/build/generated/compose/resourceGenerator/drawable/logo.png", png)
        val outsideComposeResources = binary("app/build/generated/kmpResources/commonMain/other/logo.png", png)

        assertNull(banner(other))
        assertNull(banner(outsideComposeResources))
    }
}
