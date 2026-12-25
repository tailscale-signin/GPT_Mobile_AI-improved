package dev.chungjungsoo.gptmobile.data.github

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Internal scheduler authority, never a model argument or a repository instruction. */
internal class PhoneRepositoryWarmupBudget(val cachedOnly: Boolean = false, private val available: suspend () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PhoneRepositoryWarmupBudget> {
        const val MAX_ATTEMPTS = 8
        const val MAX_BYTES = 2L * 1024 * 1024
    }

    suspend fun check() {
        if (!available()) throw PhoneRepositoryWarmupDeferred()
    }
}

/** A foreground request or changed selection leaves the durable batch frontier intact. */
internal class PhoneRepositoryWarmupDeferred : IllegalStateException("PHONE_INDEX_WARMUP_DEFERRED")

/** Internal preparation may defer to a network-constrained worker without exposing source. */
internal class PhoneRepositoryCachedSourceUnavailable : IllegalStateException("PHONE_CACHED_SOURCE_UNAVAILABLE")
