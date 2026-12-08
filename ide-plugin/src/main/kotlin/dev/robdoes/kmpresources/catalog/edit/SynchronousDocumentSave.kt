package dev.robdoes.kmpresources.catalog.edit

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.SavingRequestor
import com.intellij.openapi.vfs.VirtualFile

/**
 * Saves documents so that their bytes are on disk when the call returns.
 *
 * Gradle, Compose and Android read the catalog, the ignore file, the settings script and the generated XML from disk,
 * and a Gradle run may start right after a save. Since 2026.3 [FileDocumentManager.saveDocument] may write the file
 * asynchronously (`FileDocumentManagerImpl` became an `AsyncFileContentWriteRequestor`, served by the VFS
 * `AsyncableFileSystemWrapper`), so a reader could still see the old or a partly written file, or the `<name>~`
 * safe-write backup next to it.
 *
 * - Up to [COMPARE_LIMIT] characters, [save] writes the bytes through the VFS first, synchronously and with a
 *   [SavingRequestor] (the change counts as a save, so the open document is not reloaded). `saveDocument` then only
 *   marks the document as saved, because it compares file and document and finds them equal
 *   (`FileDocumentManagerImpl.isSaveNeeded`).
 * - Above that limit `isSaveNeeded` does not compare and always writes again, which would start a second,
 *   asynchronous write after the synchronous one. Large documents are therefore saved with `saveDocument` alone,
 *   and the pending write is flushed with the file system's `fsync(VirtualFile)` (`AsyncableFileSystem`, internal
 *   since 2026.3; called reflectively and skipped where it does not exist, as on 2025.3, where saving is synchronous).
 *
 * All files written this way are UTF-8 (catalog YAML, `.kmpresourcesignore`, Gradle scripts, Android and Compose XML).
 */
internal object SynchronousDocumentSave {

    /** `FileDocumentManagerImpl.isSaveNeeded` compares file and document only up to this many characters. */
    private const val COMPARE_LIMIT = 1000 * 1000

    /** Requestor of the synchronous write; unlike the FileDocumentManager it does not allow the VFS to write later. */
    private object Requestor : SavingRequestor

    /**
     * Writes [document] to its file on disk and marks it saved. Runs in a write action (taken here if needed); a
     * document without a file is only passed to `saveDocument`.
     */
    fun save(document: Document) {
        val documents = FileDocumentManager.getInstance()
        val file = documents.getFile(document)
        ApplicationManager.getApplication().runWriteAction {
            val small = document.textLength <= COMPARE_LIMIT
            if (small && file != null && file.isValid && documents.isDocumentUnsaved(document)) {
                file.setBinaryContent(document.text.toByteArray(Charsets.UTF_8), -1, -1, Requestor)
            }
            documents.saveDocument(document)
            if (!small && file != null) flush(file)
        }
    }

    /** Waits for a pending asynchronous write of [file], if its file system supports that (2026.3+). */
    private fun flush(file: VirtualFile) {
        val fileSystem = file.fileSystem
        val fsync = fileSystem.javaClass.methods.firstOrNull { it.name == "fsync" && it.parameterTypes.contentEquals(arrayOf(VirtualFile::class.java)) }
            ?: return
        runCatching { fsync.invoke(fileSystem, file) }.onFailure { LOG.warn("Could not flush the write of ${file.path}", it) }
    }

    private val LOG = logger<SynchronousDocumentSave>()
}
