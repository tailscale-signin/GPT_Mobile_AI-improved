package dev.chungjungsoo.gptmobile.data.retrieval

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/** Direct crawler/read transports share the durable turn allowance. Search reserves its own batches. */
internal class RetrievalPageAdmission(private val admit: suspend () -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RetrievalPageAdmission> {
        suspend fun reserve(): Boolean = currentCoroutineContext()[Key]?.admit?.invoke() != false
    }
}
