package dev.robdoes.kmpresources.core.generate

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Moves a completely written temporary file over its target, replacing the target, and survives short-lived locks.
 *
 * On Windows another process that has the target open without `FILE_SHARE_DELETE` (an IDE indexer, a virus scanner,
 * a file watcher) makes the replacing rename fail. The JDK reports `ERROR_ACCESS_DENIED` as [AccessDeniedException]
 * and other errors such as `ERROR_SHARING_VIOLATION` as a plain [FileSystemException] (OpenJDK
 * `sun/nio/fs/WindowsException.java`, `translateToIOException`). Such locks usually go away within milliseconds, so
 * the move is retried [attempts] times with a growing pause before it fails with a [TargetLockedException] naming the
 * file.
 *
 * Shared by the Gradle plugin (`ModuleWriter`, turns the exception into a failed build) and the IDE plugin (writes into
 * a module's build-directory output with `composeResourcesOutput: build`), so both survive the same locks.
 *
 * @property attempts how many times the move is tried in total.
 * @property backoffMillis pause before the second attempt; each further pause is this times the attempt number.
 * @property move the move operation (replaceable in tests).
 * @property sleep the pause operation (replaceable in tests).
 */
public class ReplacingMove(
    private val attempts: Int = DEFAULT_ATTEMPTS,
    private val backoffMillis: Long = DEFAULT_BACKOFF_MILLIS,
    private val move: (Path, Path, Array<CopyOption>) -> Unit = { source, target, options -> Files.move(source, target, *options) },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {

    /**
     * Moves [source] to [target], replacing it atomically where the file system supports it.
     *
     * @throws TargetLockedException if the target stays locked through all [attempts]; the cause is the last error.
     * @throws java.nio.file.FileSystemException without retry for errors with a fixed meaning (no such file, …).
     */
    public fun replace(source: Path, target: Path) {
        var attempt = 1
        while (true) {
            try {
                moveOnce(source, target)
                return
            } catch (e: FileSystemException) {
                if (!isLock(e)) throw e
                if (attempt >= attempts) {
                    throw TargetLockedException(
                        "KMP Resources could not replace $target after $attempts attempts: ${e.reason ?: e.javaClass.simpleName}. " +
                            "Another program probably holds the file open (IDE indexer, virus scanner, file watcher).",
                        e,
                    )
                }
                sleep(backoffMillis * attempt)
                attempt++
            }
        }
    }

    private fun moveOnce(source: Path, target: Path) {
        try {
            move(source, target, arrayOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE))
        } catch (_: AtomicMoveNotSupportedException) {
            // Only file systems without atomic rename (rare); the content is complete in source, so this is still safe
            // from half-written files, only not from a crash between delete and move.
            move(source, target, arrayOf(StandardCopyOption.REPLACE_EXISTING))
        }
    }

    /**
     * Whether [e] can be a temporary lock: access denied or an unspecific file system error. Subclasses with a fixed
     * meaning (no such file, file exists, not a directory, …) are not retried.
     */
    private fun isLock(e: FileSystemException): Boolean = e is AccessDeniedException || e.javaClass == FileSystemException::class.java

    /**
     * The target stayed locked through all attempts.
     *
     * @param message names the target and the last error.
     * @param cause the error of the last attempt.
     */
    public class TargetLockedException(message: String, cause: FileSystemException) : IOException(message, cause)

    public companion object {
        /** Default number of attempts: with [DEFAULT_BACKOFF_MILLIS] the pauses add up to about 1.5 seconds. */
        public const val DEFAULT_ATTEMPTS: Int = 6

        /** Default pause before the second attempt, in milliseconds. */
        public const val DEFAULT_BACKOFF_MILLIS: Long = 100
    }
}
