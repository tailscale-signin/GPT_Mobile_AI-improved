package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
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

    fun requiresReconciliation(result: AgentToolResult): Boolean {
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
