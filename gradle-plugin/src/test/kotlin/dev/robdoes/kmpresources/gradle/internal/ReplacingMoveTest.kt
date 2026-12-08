package dev.robdoes.kmpresources.gradle.internal

import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileInputStream
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.concurrent.thread
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

/**
 * Pins [ReplacingMove]: a target that another program briefly holds open (Windows: IDE indexer, virus scanner) does
 * not fail the build; a lock that stays fails with a message naming the file; other errors are not retried.
 */
class ReplacingMoveTest {

    @TempDir
    lateinit var dir: File

    private val source: Path get() = File(dir, ".strings.xml.kmpres.tmp").toPath()
    private val target: Path get() = File(dir, "strings.xml").toPath()

    /** A move that fails with the next of [failures] per call and succeeds once they are used up. */
    private class ScriptedMove(vararg failures: Exception) {
        val remaining = ArrayDeque(failures.toList())
        val calls = mutableListOf<List<CopyOption>>()

        fun invoke(source: Path, target: Path, options: Array<CopyOption>) {
            calls += options.toList()
            remaining.removeFirstOrNull()?.let { throw it }
        }
    }

    private val sleeps = mutableListOf<Long>()

    private fun mover(script: ScriptedMove, attempts: Int = 4) =
        ReplacingMove(attempts = attempts, backoffMillis = 10, move = script::invoke, sleep = { sleeps += it })

    @Test
    fun `access denied is retried with growing pauses until the move succeeds`() {
        val script = ScriptedMove(AccessDeniedException("strings.xml"), FileSystemException("strings.xml", null, "sharing violation"))

        mover(script).replace(source, target)

        assertEquals(3, script.calls.size)
        assertEquals(listOf(10L, 20L), sleeps)
    }

    @Test
    fun `a lock that stays fails the build with a message naming the file`() {
        val last = AccessDeniedException(target.toString())
        val script = ScriptedMove(AccessDeniedException("1"), AccessDeniedException("2"), AccessDeniedException("3"), last)

        val error = assertFailsWith<GradleException> { mover(script, attempts = 4).replace(source, target) }

        assertEquals(4, script.calls.size)
        assertContains(error.message!!, target.toString())
        assertContains(error.message!!, "after 4 attempts")
        assertSame(last, error.cause)
        assertEquals(listOf(10L, 20L, 30L), sleeps)
    }

    @Test
    fun `errors with a fixed meaning are not retried`() {
        val missing = NoSuchFileException(source.toString())
        val script = ScriptedMove(missing)

        val error = assertFailsWith<NoSuchFileException> { mover(script).replace(source, target) }

        assertSame(missing, error)
        assertEquals(1, script.calls.size)
        assertEquals(emptyList(), sleeps)
    }

    @Test
    fun `the move is atomic first and falls back to a plain replacing move`() {
        val script = ScriptedMove(AtomicMoveNotSupportedException(source.toString(), target.toString(), "no atomic rename"))

        mover(script).replace(source, target)

        assertEquals(
            listOf(
                listOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE),
                listOf<CopyOption>(StandardCopyOption.REPLACE_EXISTING),
            ),
            script.calls,
        )
        assertEquals(emptyList(), sleeps)
    }

    @Test
    fun `the default move replaces an existing file`() {
        Files.writeString(target, "old")
        Files.writeString(source, "new")

        ReplacingMove().replace(source, target)

        assertEquals("new", Files.readString(target))
        assertFalse(Files.exists(source))
    }

    /**
     * The real case on Windows: `FileInputStream` opens a file without `FILE_SHARE_DELETE`, so replacing it fails
     * while the stream is open. Released after 200 ms, the retried move succeeds.
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `windows - a target held open for a moment is replaced once it is released`() {
        Files.writeString(target, "old")
        Files.writeString(source, "new")
        val reader = FileInputStream(target.toFile())
        val releaser = thread { Thread.sleep(200); reader.close() }

        try {
            ReplacingMove().replace(source, target)
        } finally {
            releaser.join()
        }

        assertEquals("new", Files.readString(target))
    }

    /** Control for the test above: on Windows, an open target really makes a single move fail. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `windows - a target that stays open fails with a message naming it`() {
        Files.writeString(target, "old")
        Files.writeString(source, "new")

        FileInputStream(target.toFile()).use {
            val error = assertFailsWith<GradleException> { ReplacingMove(attempts = 2, backoffMillis = 10).replace(source, target) }
            assertContains(error.message!!, target.toString())
        }
        assertEquals("old", Files.readString(target))
    }
}
