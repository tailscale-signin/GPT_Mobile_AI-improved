package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Shared recovery vetoes. Evidence never grants execution or a fresh allowance. */
internal object SearchFailureRecovery {
    /** Observation can veto recovery, but only the local effect contract can authorize it. */
    fun blocked(result: AgentToolResult): Boolean {
        if (requiresReconciliation(result)) return true
        val receipt = result.executionReceipt ?: return false
        if (listOf("retryable", "replay_safe", "request_replay_allowed").any { key -> receipt[key]?.let { it != JsonPrimitive(true) } == true }) return true
        if (receipt["resume_required"] == JsonPrimitive(true) || receipt["authority_invalidation_code"] != null) return true
        if (receipt["mutation"]?.let { it != JsonPrimitive(false) } == true || receipt["read_only"]?.let { it != JsonPrimitive(true) } == true) return true
        if (receipt["mutation_state"]?.let { it != JsonPrimitive("NOT_APPLICABLE_READ_ONLY") } == true) return true
        if (listOf("mutation_requests", "accepted_mutations", "unknown_mutations").any { key -> receipt[key]?.let { (it as? JsonPrimitive)?.intOrNull != 0 } == true }) return true
        receipt[ObservedExecutionOutcome.FIELD]?.let { value ->
            val observed = ObservedExecutionOutcome.fromJson(value as? JsonObject)
            if (!observed.supported || observed.effect != ToolOperationEffect.READ_ONLY || observed.recovery != ObservedExecutionOutcome.Recovery.RETRY_READ_ELIGIBLE) return true
        }
        return false
    }

    /** A veto only; a trusted local aggregate and live authorization supply the positive proof. */
    fun settledReadEvidenceVeto(result: AgentToolResult): Boolean {
        if (result.errorCode?.startsWith("PERSONAL_DATA_") == true || result.errorCode in setOf("PERMISSION_REVOKED", "TOOL_AUTHORITY_CHANGED", "DISPATCH_POLICY_CHANGED", "POLICY_STALE", "TOOL_RESULT_ID_MISMATCH")) return true
        val receipt = result.executionReceipt ?: return false
        if (receipt["schema"]?.let { it !in setOf(JsonPrimitive("gptmobile.search-operation.v1"), JsonPrimitive("gptmobile.retained-search.v1")) } == true) return true
        if (receipt["authority_invalidation_code"] != null || receipt["resume_required"] == JsonPrimitive(true)) return true
        if (receipt["mutation"]?.let { it != JsonPrimitive(false) } == true || receipt["read_only"]?.let { it != JsonPrimitive(true) } == true) return true
        if (receipt["mutation_state"]?.let { it != JsonPrimitive("NOT_APPLICABLE_READ_ONLY") } == true) return true
        if (listOf("mutation_requests", "accepted_mutations", "unknown_mutations").any { key -> receipt[key]?.let { (it as? JsonPrimitive)?.intOrNull != 0 } == true }) return true
        receipt[ObservedExecutionOutcome.FIELD]?.let { value ->
            val observed = ObservedExecutionOutcome.fromJson(value as? JsonObject)
            if (!observed.supported || observed.effect != ToolOperationEffect.READ_ONLY) return true
        }
        return false
    }

    fun requiresReconciliation(result: AgentToolResult, approvedRead: Boolean = false): Boolean {
        // Only the local engine binding can supply approval. Keep the original
        // failed result and all retry vetoes even when its siblings can finish.
        if (approvedRead && result.isError && ObservedExecutionOutcome.provesReadTransportFailure(result.errorCode, result.executionReceipt)) return false
        if (result.errorCode in ToolResultEnvelope.unknownOutcomeCodes) return true
        val receipt = result.executionReceipt ?: return false
        if (receipt["requires_reconciliation"]?.let { it != JsonPrimitive(false) } == true) return true
        if (listOf("error_code", "errorCode", "cause_code", "reconciliation_original_code").any { (receipt[it] as? JsonPrimitive)?.contentOrNull in ToolResultEnvelope.unknownOutcomeCodes }) return true
        if (listOf("phase", "state", "execution_state").any { (receipt[it] as? JsonPrimitive)?.contentOrNull in setOf("UNKNOWN_OUTCOME", "UNKNOWN_REMOTE_OUTCOME", "WAITING_FOR_RECEIPT_RECONCILIATION", "RECONCILIATION_REQUIRED") }) return true
        if (receipt["mutation"] == JsonPrimitive(true) || receipt["mutation_state"]?.let { it != JsonPrimitive("NOT_APPLICABLE_READ_ONLY") } == true) return true
        if (listOf("mutation_requests", "accepted_mutations", "unknown_mutations").any { key -> receipt[key]?.let { (it as? JsonPrimitive)?.intOrNull != 0 } == true }) return true
        receipt[ObservedExecutionOutcome.FIELD]?.let { value ->
            val observed = ObservedExecutionOutcome.fromJson(value as? JsonObject)
            // A future record cannot be silently flattened into a settled aggregate.
            if (!observed.supported || observed.recovery == ObservedExecutionOutcome.Recovery.RECONCILE || (observed.unresolvedOperations ?: 0) > 0 || observed.originalCode in ToolResultEnvelope.unknownOutcomeCodes) return true
        }
        return false
    }
}

/** Request-local evidence from the native aggregation owner; never decoded from provider JSON. */
internal class SettledSearchReadEvidence(private val callId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SettledSearchReadEvidence>

    private data class Observation(
        val result: AgentToolResult,
        val sources: List<JsonObject>,
        val authorized: suspend () -> Boolean
    )

    private var observation: Observation? = null

    fun retain(result: AgentToolResult, sources: List<JsonObject>, authorized: suspend () -> Boolean) {
        if (result.callId == callId && sources.isNotEmpty()) observation = Observation(result, sources.toList(), authorized)
    }

    suspend fun sourcesFor(result: AgentToolResult): List<JsonObject>? {
        currentCoroutineContext().ensureActive()
        val observed = observation ?: return null
        val original = observed.result
        if (result.callId != callId ||
            result.content != original.content ||
            result.isError != original.isError ||
            result.errorCode != original.errorCode ||
            result.outputBudgetExhausted ||
            result.toolCallBudgetExhausted ||
            result.combinedWorkBudgetExhausted ||
            original.executionReceipt.orEmpty().any { (key, value) -> result.executionReceipt?.get(key) != value } ||
            SearchFailureRecovery.settledReadEvidenceVeto(result)
        ) {
            return null
        }
        val allowed = try {
            observed.authorized()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        currentCoroutineContext().ensureActive()
        return observed.sources.takeIf { allowed }
    }
}
