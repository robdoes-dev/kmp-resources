package dev.robdoes.kmpresources.catalog

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Files
import java.nio.file.Path

/**
 * Gives a light test a real Gradle-like project layout on disk below `project.basePath`.
 *
 * Several promises depend on the project root: module paths are derived from directories with a Gradle build file
 * below the root, `.kmpresourcesignore` lives in the root, and ignored files are found through the Gradle modules the
 * IDE knows. Light fixtures keep their files in an in-memory file system outside the root, so these tests write their
 * files to disk below the root, add the root as a source root (so the files are indexed and Kotlin resolves them) and, if asked, link the
 * light module to one Gradle module directory. [tearDown] undoes all of it, because the light project is shared.
 */
internal class DiskProjectSupport(private val project: Project, private val module: Module) {

    /** The project root (`project.basePath`) as a virtual file. */
    lateinit var root: VirtualFile
        private set

    private val created = mutableListOf<String>()
    private var linked = false

    fun setUp() {
        val base = Path.of(project.basePath!!)
        Files.createDirectories(base)
        root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base)!!
        runInEdtAndWait { PsiTestUtil.addSourceRoot(module, root) }
    }

    /**
     * Makes the light module look like the Gradle module at [relativeDir] (e.g. `app` for `:app`), so the IDE lists
     * that module (needed for ignored files and module platforms).
     */
    fun linkGradleModule(relativeDir: String) {
        val manager = ExternalSystemModulePropertyManager.getInstance(module)
        manager.setExternalId(ProjectSystemId("GRADLE"))
        manager.setLinkedProjectPath(Path.of(project.basePath!!).resolve(relativeDir).toString())
        manager.setRootProjectPath(project.basePath!!)
        linked = true
    }

    /** Creates (or overwrites) [relativePath] below the root with [text] and waits until it is indexed. */
    fun file(relativePath: String, text: String): VirtualFile {
        created += relativePath.substringBefore('/')
        lateinit var file: VirtualFile
        runInEdtAndWait { file = VfsTestUtil.createFile(root, relativePath, text) }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        return file
    }

    fun tearDown() {
        runInEdtAndWait {
            WriteAction.run<Throwable> {
                created.distinct().forEach { name -> root.findChild(name)?.delete(this) }
            }
            if (::root.isInitialized) PsiTestUtil.removeContentEntry(module, root)
            if (linked) ExternalSystemModulePropertyManager.getInstance(module).unlinkExternalOptions()
        }
    }
}
