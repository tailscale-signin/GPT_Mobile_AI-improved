package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportCodes
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One bounded, content-free projection per provider run. Capabilities and physical operation
 * identities stay in the authorized tool journal. A timeline, model or cache cannot grant work.
 * Collection follows the stream's single consumer. Only schedule comparisons run upstream.
 */
internal class IntelligenceTurnLedger(
    private val owner: IntelligenceExecutionOwner,
    private val limits: AgentRunLimits,
    private val effectiveLimit: Int,
    private val previousCalls: Int?,
    private val scheduling: Boolean,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private val start = now()
    private val reordered = AtomicInteger()
    private val compared = AtomicInteger()
    val scope = IntelligenceSchedulingScope(scheduling) { moved ->
        compared.incrementAndGet()
        reordered.addAndGet(moved)
    }

    private var receipts = 0
    private var shared = 0
    private var observed = 0
    private var discovery = 0
    private var declined = 0
    private var restored = 0
    private var failed = 0
    private var firstFailure: String? = null
    private var firstStage: String? = null
    private var firstEvidenceMillis: Long? = null
    private var firstAnswerMillis: Long? = null
    private var reconciliation = false
    private var waiting = false
    private var exhausted = false
    private var lowestRemaining: Int? = null
    private var completed = false
    private var terminalFailure = false
    private val evidence = linkedSetOf<String>()

    fun admission(profile: String, route: String, policy: String, effort: String?, persistent: Boolean): JsonObject = buildJsonObject {
        put("schema", "engine21.turn.v1")
        put("owner", owner.name)
        put("persistent", persistent)
        put("profile_sha256", IntelligenceExecutionPolicy.digest(profile))
        put("route_sha256", IntelligenceExecutionPolicy.digest(route))
        put("authority_sha256", IntelligenceExecutionPolicy.digest(policy))
        limits.taskObjective?.let {
            put("objective_version", it.objectiveVersion)
            put("root", it.rootId)
            put("attempt", it.attemptId)
        }
        effort?.let { put("effort", it) }
        put("scheduling", if (scheduling) "READ_ORDER" else "SHADOW")
        put("call_ceiling", effectiveLimit)
        put("reserved_calls", limits.finalResponseToolCallReserve)
        put("reserved_output_tokens", limits.finalResponseReserveTokens)
        put("context_tokens", limits.contextTokens)
        put("timeout_ms", limits.runTimeoutMillis)
        previousCalls?.let { put("calls_already_used", it) }
        put("execution_authority", false)
    }

    fun observe(event: AgentRunEvent) {
        when (event) {
            is AgentRunEvent.ToolFinished -> {
                val result = event.result
                receipts++
                if (result.sharedResult) shared++
                val unresolved = ToolReconciliationEvidence.requiresRetainedReconciliation(result)
                reconciliation = reconciliation || unresolved
                exhausted = exhausted || result.toolCallBudgetExhausted || result.outputBudgetExhausted || result.combinedWorkBudgetExhausted
                val used = result.toolCallBudgetUsed
                val limit = result.toolCallBudgetLimit
                if (used != null && limit != null && used >= 0 && limit >= 0) {
                    lowestRemaining = minOf(lowestRemaining ?: Int.MAX_VALUE, (limit - used).coerceAtLeast(0))
                }
                when {
                    result.callId != event.call.callId || result.isError || unresolved -> {
                        failed++
                        val stage = when {
                            unresolved -> "RECONCILIATION"
                            result.dispatched -> "TOOL_EXECUTION"
                            else -> "ADMISSION"
                        }
                        rememberFailure(result.errorCode, stage)
                        waiting = waiting || ToolFailureMetadata.waitingForUserChoice(result, event.call.name)
                    }
                    event.call.name == ProgressiveToolCatalog.NAME -> discovery++
                    declinedLookup(event.call.name, result.content) -> declined++
                    result.dispatched &&
                        !result.sharedResult &&
                        !result.toolCallBudgetExhausted &&
                        !result.outputBudgetExhausted &&
                        !result.combinedWorkBudgetExhausted -> {
                        observed++
                        if (firstEvidenceMillis == null) firstEvidenceMillis = elapsed()
                        // Never treat an ID as proof. Only native attempt identities can join this
                        // projection to the authorized journal. Unattributed observations stay counted.
                        val receipt = result.executionReceipt
                        val hash = receipt?.get("attempt_hash") as? JsonPrimitive
                        if (hash != null && hash.isString && hash.content.matches(digest) && evidence.size < 32) evidence.add(hash.content)
                    }
                }
            }
            is AgentRunEvent.ToolResultsRestored -> restored += event.count.coerceAtLeast(0)
            is AgentRunEvent.Provider -> when (val value = event.event) {
                ProviderEvent.Completed -> completed = true
                is ProviderEvent.Failed -> {
                    terminalFailure = true
                    rememberFailure(value.errorCode, "PROVIDER_STREAM")
                    reconciliation = reconciliation ||
                        value.failureDetails?.get("requires_reconciliation") == JsonPrimitive(true) ||
                        value.errorCode in setOf("TOOL_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "REMOTE_OUTCOME_UNKNOWN")
                }
                else -> Unit
            }
            else -> Unit
        }
    }

    fun answerEmitted() {
        if (firstAnswerMillis == null) firstAnswerMillis = elapsed()
    }

    private fun declinedLookup(name: String, content: ToolResultContent): Boolean {
        if (content is ToolResultContent.Text && (content.text.length > 32_768 || "refusal_reason" !in content.text)) return false
        if (content is ToolResultContent.ResourceLinks) return false
        return IntelligenceRecovery.declinedLookup(name, ToolResultEnvelope.element(content))
    }

    private fun elapsed() = (now() - start).coerceAtLeast(0)

    private fun rememberFailure(code: String?, stage: String) {
        if (firstFailure != null) return
        firstFailure = IssueReportCodes.known(code) ?: "UNCLASSIFIED"
        firstStage = stage
    }

    /** A useful answer and a successful tool receipt are distinct from a verified user objective. */
    fun receipt(visible: Boolean): JsonObject = buildJsonObject {
        val outcome = when {
            reconciliation -> "RECONCILIATION_REQUIRED"
            waiting && !completed -> "AWAITING_INPUT"
            terminalFailure && (visible || observed > 0 || restored > 0) -> "PARTIAL"
            terminalFailure -> "UNAVAILABLE"
            !completed -> "INTERRUPTED"
            !visible -> "NO_VISIBLE_ANSWER"
            exhausted || failed > 0 || declined > 0 -> "ANSWER_WITH_GAPS"
            else -> "ANSWER_EMITTED"
        }
        put("schema", "engine21.delivery.v1")
        put("owner", owner.name)
        put("outcome", outcome)
        put("tool_receipts", receipts)
        put("fresh_successes", observed)
        put("discovery_receipts", discovery)
        put("declined_lookups", declined)
        put("restored_receipts", restored)
        put("shared_receipts", shared)
        put("tool_failures", failed)
        put("allowance_exhausted", exhausted)
        put("schedule_comparisons", compared.get())
        put("candidate_positions_changed", reordered.get())
        put("read_order_enabled", scheduling)
        put("elapsed_ms", elapsed())
        firstEvidenceMillis?.let { put("first_tool_success_ms", it) }
        firstAnswerMillis?.let { put("first_answer_ms", it) }
        firstFailure?.let { put("first_failure_code", it) }
        firstStage?.let { put("first_failure_stage", it) }
        lowestRemaining?.let { put("minimum_observed_calls_remaining", it) }
        put("attempt_hashes", JsonArray(evidence.map(::JsonPrimitive)))
        put("unlinked_successes", (observed - evidence.size).coerceAtLeast(0))
        put("acceptance_authority", false)
        put("execution_authority", false)
    }

    private companion object {
        val digest = Regex("[a-f0-9]{64}")
    }
}
