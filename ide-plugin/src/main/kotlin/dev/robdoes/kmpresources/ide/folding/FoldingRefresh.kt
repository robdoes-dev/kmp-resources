package dev.robdoes.kmpresources.ide.folding

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.ProjectManager
import com.intellij.psi.PsiDocumentManager
import org.jetbrains.kotlin.psi.KtFile

/**
 * Recomputes the fold regions of all open Kotlin editors.
 *
 * The platform rebuilds folding only when a document changes and restores the placeholder texts it saved for a file
 * when the file is reopened. Without this, changing the folding settings or the preview locale would keep showing
 * the old texts until the user types in the file.
 */
internal object FoldingRefresh {

    /** Schedules a folding update for every open Kotlin editor of every open project. Call on the EDT. */
    fun all() {
        ProjectManager.getInstance().openProjects.filterNot { it.isDisposed }.forEach { project ->
            val documents = PsiDocumentManager.getInstance(project)
            val folding = CodeFoldingManager.getInstance(project)
            EditorFactory.getInstance().allEditors
                .filter { it.project == project && documents.getPsiFile(it.document) is KtFile }
                .forEach { folding.scheduleAsyncFoldingUpdate(it) }
        }
    }
}
