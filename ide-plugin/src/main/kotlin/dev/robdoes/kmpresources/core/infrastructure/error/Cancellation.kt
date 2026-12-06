package dev.robdoes.kmpresources.core.infrastructure.error

import com.intellij.openapi.diagnostic.ControlFlowException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Like [runCatching], but rethrows cancellation ([ControlFlowException] such as `ProcessCanceledException`, and
 * coroutine [CancellationException]). Swallowing those keeps a cancelled read action or search running and is
 * reported by the platform as an error.
 *
 * Use it wherever a failure is expected and harmless (unparsable file, broken code), never to hide bugs.
 */
internal inline fun <T> catchingFailures(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: Exception) {
    rethrowIfCancellation(e)
    Result.failure(e)
}

/** Rethrows [e] if it signals cancellation; see [catchingFailures]. */
internal fun rethrowIfCancellation(e: Throwable) {
    if (e is ControlFlowException || e is CancellationException) throw e
}
