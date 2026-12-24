package dev.chungjungsoo.gptmobile.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * [runCatching] for suspending work. A canceled caller stops here instead of carrying on with a
 * failed result. A timeout or a canceled child is still an ordinary failure while the caller is active.
 */
internal suspend inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    currentCoroutineContext().ensureActive()
    Result.failure(cancelled)
} catch (failure: Throwable) {
    Result.failure(failure)
}
