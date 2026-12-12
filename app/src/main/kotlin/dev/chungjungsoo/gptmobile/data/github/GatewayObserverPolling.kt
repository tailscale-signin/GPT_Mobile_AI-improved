package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException

// Scheduling only: this does not create, resume or approve a gateway job.
internal object GatewayObserverPolling {
    suspend fun observeAll(ids: List<String>, observe: suspend (String) -> Unit): Exception? {
        var firstFailure: Exception? = null
        for (id in ids) {
            try {
                observe(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (firstFailure == null) firstFailure = failure
            }
        }
        return firstFailure
    }

    fun select(ids: List<String>, lastAttempt: Map<String, Long>, limit: Int = 16): List<String> =
        ids.sortedWith(compareBy<String> { lastAttempt[it] ?: Long.MIN_VALUE }.thenBy { it })
            .take(limit.coerceAtLeast(0))

    fun record(lastAttempt: MutableMap<String, Long>, id: String, observedAtMs: Long) {
        lastAttempt[id] = maxOf(lastAttempt[id] ?: Long.MIN_VALUE, observedAtMs)
    }
}
