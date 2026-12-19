package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

/** Bridge admitted settings independently of token usage, response arrival or backend compliance. */
internal fun Flow<ProviderEvent>.withSerializedReasoningObservations(
    invocationId: String,
    receipts: () -> List<ReasoningControlReceipt>
): Flow<ProviderEvent> = flow {
    var published = 0
    fun pending(): List<ProviderEvent.RequestConfigured> {
        val observed = receipts()
        val next = observed.drop(published).map { ProviderEvent.RequestConfigured(reasoningControlReceipt = it, invocationId = invocationId) }
        published = observed.size
        return next
    }
    this@withSerializedReasoningObservations.catch { cause ->
        // A failed HTTP attempt can have admitted controls without any response.
        // Cancellation retains the owning ledger and must not resume collection.
        if (cause !is CancellationException) pending().forEach { emit(it) }
        throw cause
    }.collect { event ->
        pending().forEach { emit(it) }
        emit(event)
    }
    pending().forEach { emit(it) }
}
