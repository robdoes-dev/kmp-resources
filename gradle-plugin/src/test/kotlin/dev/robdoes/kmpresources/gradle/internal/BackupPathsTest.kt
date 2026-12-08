package dev.robdoes.kmpresources.gradle.internal

import dev.robdoes.kmpresources.core.model.ModulePath
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BackupPathsTest {

    @TempDir
    lateinit var backupRoot: File

    private val root get() = backupRoot.toPath().toAbsolutePath().normalize().toFile()

    @Test
    fun `the root project gets its own sub folder`() {
        assertEquals(File(root, "_root"), BackupPaths.moduleDir(backupRoot, ModulePath.parse(":")))
    }

    @Test
    fun `nested modules map to nested folders`() {
        assertEquals(File(root, "feature/timer"), BackupPaths.moduleDir(backupRoot, ModulePath.parse(":feature:timer")))
    }

    @Test
    fun `the regenerated folder of the root project stays inside the backup root`() {
        val regenerated = BackupPaths.resolveInside(backupRoot, "regenerated")
        assertEquals(File(root, "regenerated/_root"), BackupPaths.moduleDir(regenerated, ModulePath.parse(":")))
    }

    @Test
    fun `paths that leave the backup root are refused`() {
        for (escaping in listOf("/src/main/res/values/strings.xml", "../outside.xml", "a/../../outside.xml", "", ".")) {
            assertFailsWith<GradleException>("'$escaping' must be refused") { BackupPaths.resolveInside(backupRoot, escaping) }
        }
    }

    @Test
    fun `relative paths resolve below the backup root`() {
        assertEquals(File(root, "catalog/kmp-resources.yml"), BackupPaths.resolveInside(backupRoot, "catalog/kmp-resources.yml"))
    }
}
