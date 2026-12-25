package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptRejected
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The serving worker's quote and live authority follow every physical adapter retry. */
internal class RetrievalDispatchScope(
    val budget: RetrievalBudget,
    private val price: ModelPrice?,
    private val local: Boolean,
    private val allowed: suspend () -> Boolean
) : AbstractCoroutineContextElement(Key) {
    private val attempts = ConcurrentHashMap.newKeySet<String>()

    suspend fun reserve(attemptId: String, receipt: RequestAdmissionReceipt?) {
        currentCoroutineContext().ensureActive()
        if (!allowed()) throw PhysicalAttemptRejected("RETRIEVAL_AUTHORIZATION_CHANGED")
        budget.reserve(attemptId, receipt, price, local)
        attempts += attemptId
        if (!allowed()) throw PhysicalAttemptRejected("RETRIEVAL_AUTHORIZATION_CHANGED")
        currentCoroutineContext().ensureActive()
    }

    suspend fun notDispatched(attemptId: String) {
        budget.notDispatched(attemptId)
        attempts -= attemptId
    }

    fun observations(): List<RetrievalAttemptReservation> = budget.snapshot().attempts.filter { it.attemptId in attempts }.sortedBy { it.attemptId }

    /** Aggregated retry counters cannot settle individual attempts; retain every reservation. */
    suspend fun finish(inputTokens: Long? = null, outputTokens: Long? = null, source: RetrievalUsageSource? = null) {
        val owned = attempts.toList().sorted()
        if (owned.size == 1 && inputTokens != null && inputTokens >= 0 && outputTokens != null && outputTokens >= 0 && source != null) {
            budget.settle(owned.single(), inputTokens, outputTokens, source)
        } else {
            for (attempt in owned) budget.unknown(attempt)
        }
    }

    companion object Key : CoroutineContext.Key<RetrievalDispatchScope>
}
