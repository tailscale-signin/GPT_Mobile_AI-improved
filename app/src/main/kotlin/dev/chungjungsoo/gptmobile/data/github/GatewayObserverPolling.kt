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

    fun select(ids: List<String>, lastAttempt: Map<String, Long>, limit: Int = 16, instanceByRequest: Map<String, String> = emptyMap()): List<String> {
        if (limit <= 0) return emptyList()
        val ordered = ids.distinct().sortedWith(compareBy<String> { lastAttempt[it] ?: Long.MIN_VALUE }.thenBy { it })
        if (instanceByRequest.isEmpty()) return ordered.take(limit)
        // One large queue must not consume every slot before another saved Gateway
        // is observed. Grouping affects cadence only; each read retains its own route,
        // account and accepted request identity at the dispatch boundary.
        val groups = ordered.groupBy { instanceByRequest[it]?.let { instance -> true to instance } ?: (false to it) }
            .values.sortedWith(
                compareBy<List<String>> { group -> group.maxOf { lastAttempt[it] ?: Long.MIN_VALUE } }
                    .thenBy { group -> group.first() }
            )
        val result = mutableListOf<String>()
        var offset = 0
        while (result.size < limit) {
            var found = false
            for (group in groups) {
                val id = group.getOrNull(offset) ?: continue
                result += id
                found = true
                if (result.size == limit) break
            }
            if (!found) break
            offset++
        }
        return result
    }

    fun record(lastAttempt: MutableMap<String, Long>, id: String, observedAtMs: Long) {
        lastAttempt[id] = maxOf(lastAttempt[id] ?: Long.MIN_VALUE, observedAtMs)
    }
}
