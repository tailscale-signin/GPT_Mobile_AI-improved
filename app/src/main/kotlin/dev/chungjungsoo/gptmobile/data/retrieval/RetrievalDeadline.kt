package dev.chungjungsoo.gptmobile.data.retrieval

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Leaves delivery time inside the caller's acquisition deadline; it grants no additional work. */
internal class RetrievalDeadline private constructor(private val expiresAtNanos: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RetrievalDeadline> {
        fun after(timeoutMillis: Long): RetrievalDeadline = RetrievalDeadline(
            System.nanoTime() + timeoutMillis.coerceIn(0, 300_000) * 1_000_000
        )
    }

    fun optionalMillis(): Long = ((expiresAtNanos - System.nanoTime()) / 1_000_000 - 250).coerceAtLeast(0)
}
