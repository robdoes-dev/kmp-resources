package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files

/**
 * Gradle reads the catalog and the generated XML from disk right after the IDE saved them. Since 2026.3
 * `FileDocumentManager.saveDocument` may write asynchronously; a probe saw the old content, a wrong size or the
 * `<name>~` backup on disk in a few of 100 saves of a large document (none on 2025.3). [SynchronousDocumentSave] must
 * leave exactly the document's bytes on disk, with no backup file, when it returns: for documents up to 1,000,000
 * characters (written synchronously first) and above (saved, then the pending write flushed).
 *
 * The async window is narrow, so these tests repeat the save many times; a regression shows up as a flaky failure on
 * 2026.3 (CI runs the IDE tests on 2025.3 and 2026.3.1). A synchronous write followed by a second, asynchronous one
 * for a large document failed here in 2 of 2 runs.
 */
class SynchronousDocumentSaveTest : BasePlatformTestCase() {

    fun testASmallDocumentIsOnDiskWhenSaveReturns() = saveRepeatedly(lines = 5_000)

    fun testADocumentAboveTheCompareLimitIsOnDiskWhenSaveReturns() = saveRepeatedly(lines = 50_000)

    /**
     * [SynchronousDocumentSave] relies on two internals of 2026.3 that may change in any update: the
     * FileDocumentManager is an `AsyncFileContentWriteRequestor` (saving can be asynchronous), and the file system of
     * a local file then has a public `fsync(VirtualFile)`. If saving is asynchronous but `fsync` is gone, the flush
     * would be skipped silently; this test turns that into a failure on the IDE version that changed it. Before 2026.3
     * (2025.3) saving is synchronous and there is nothing to pin.
     */
    fun testTheInternalsOfAsynchronousSavingAreStillThere() {
        if (ApplicationInfo.getInstance().build.baselineVersion < FIRST_ASYNC_BASELINE) return
        val requestor = runCatching { Class.forName(ASYNC_REQUESTOR) }.getOrNull()
        assertNotNull("$ASYNC_REQUESTOR exists", requestor)
        assertTrue("the FileDocumentManager is an $ASYNC_REQUESTOR", requestor!!.isInstance(FileDocumentManager.getInstance()))

        val path = Files.createTempDirectory("kmpres-save").resolve("kmp-resources.yml")
        Files.writeString(path, "strings: {}\n")
        val fileSystem = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!.fileSystem
        val fsync = fileSystem.javaClass.methods.filter { it.name == "fsync" }.map { it.parameterTypes.toList() }

        assertTrue("${fileSystem.javaClass.name}.fsync(VirtualFile) exists, found $fsync", listOf(VirtualFile::class.java) in fsync)
    }

    private fun saveRepeatedly(lines: Int) {
        val dir = Files.createTempDirectory("kmpres-save")
        val path = dir.resolve("kmp-resources.yml")
        Files.writeString(path, "strings: {}\n")
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
        val document = FileDocumentManager.getInstance().getDocument(file)!!

        repeat(ROUNDS) { round ->
            val text = (0 until lines).joinToString("\n", postfix = "\n") { "\":app/key_$it\": \"value $round $it\"" }
            WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
            SynchronousDocumentSave.save(document)

            assertEquals("round $round: bytes on disk", text, Files.readString(path))
            assertFalse("round $round: no safe-write backup left", Files.exists(dir.resolve("kmp-resources.yml~")))
            assertFalse("round $round: document saved", FileDocumentManager.getInstance().isDocumentUnsaved(document))
        }
    }

    private companion object {
        const val ROUNDS = 100

        /** Baseline of 2026.3, the first version that may save documents asynchronously. */
        const val FIRST_ASYNC_BASELINE = 263

        /** Interface of the asynchronous document saving since 2026.3 (`intellij.platform.vfs.impl`). */
        const val ASYNC_REQUESTOR = "com.intellij.openapi.vfs.newvfs.persistent.executor.AsyncFileContentWriteRequestor"
    }
}
