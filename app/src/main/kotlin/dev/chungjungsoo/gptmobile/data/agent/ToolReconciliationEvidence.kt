package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Correlation only. A prior unknown result never grants replay or proves remote success. */
internal object ToolReconciliationEvidence {
    private val identityHashes = setOf("reconciliation_original_call_hash", "reconciliation_original_tool_hash", "reconciliation_original_arguments_hash")
    val hashes = identityHashes + setOf("operation_hash", "original_attempt_hash", "parent_attempt_hash")
    val fields = hashes + setOf("reconciliation_identity_state", "reconciliation_tracked_operation_count", "reconciliation_original_code", "reconciliation_original_dispatched")
    private val digest = Regex("[a-f0-9]{64}")

    /** Explicit retained debt overrides a static read trait, even when siblings produced useful output. */
    fun requiresReconciliation(result: AgentToolResult, replayableRead: Boolean = false): Boolean {
        val receipt = result.executionReceipt
        val observed = (receipt?.get(ObservedExecutionOutcome.FIELD) as? JsonObject)?.let(ObservedExecutionOutcome::fromJson)
        // A present but unsupported outcome cannot establish settlement. Match
        // the search aggregator's fail-closed behavior across restoration paths.
        val observedDebt = receipt?.containsKey(ObservedExecutionOutcome.FIELD) == true &&
            (
                observed == null ||
                    !observed.supported ||
                    observed.recovery == ObservedExecutionOutcome.Recovery.RECONCILE ||
                    (observed.unresolvedOperations ?: 0) > 0
                )
        return receipt?.get("requires_reconciliation") == JsonPrimitive(true) ||
            (receipt?.get("reconciliation_original_code") as? JsonPrimitive)?.content in ToolResultEnvelope.unknownOutcomeCodes ||
            observedDebt ||
            !replayableRead &&
            result.errorCode in ToolResultEnvelope.unknownOutcomeCodes
    }

    /** A typed local read receipt can explain a transport failure without asserting remote success. */
    fun isProvenReadTransportFailure(result: AgentToolResult): Boolean {
        val receipt = result.executionReceipt ?: return false
        val observed = (receipt[ObservedExecutionOutcome.FIELD] as? JsonObject)?.let(ObservedExecutionOutcome::fromJson) ?: return false
        return ObservedExecutionOutcome.isReadTransportCode(result.errorCode) &&
            observed.supported &&
            observed.effect == ToolOperationEffect.READ_ONLY &&
            observed.recovery != ObservedExecutionOutcome.Recovery.RECONCILE &&
            (observed.unresolvedOperations ?: 0) == 0 &&
            receipt["requires_reconciliation"] != JsonPrimitive(true) &&
            (receipt["reconciliation_original_code"] as? JsonPrimitive)?.content !in ToolResultEnvelope.unknownOutcomeCodes
    }

    /** Restored results may use the locally recorded read effect, never a tool name alone. */
    fun requiresRetainedReconciliation(result: AgentToolResult): Boolean {
        val observed = (result.executionReceipt?.get(ObservedExecutionOutcome.FIELD) as? JsonObject)
            ?.let(ObservedExecutionOutcome::fromJson)
        val provenRead = isProvenReadTransportFailure(result) ||
            result.errorCode !in ToolResultEnvelope.unknownOutcomeCodes &&
            observed?.supported == true &&
            observed.effect == ToolOperationEffect.READ_ONLY
        return requiresReconciliation(result, replayableRead = provenRead) ||
            GatewayOutcomeRecovery.requiresReconciliation("", result.errorCode)
    }

    /** A delivered answer can remain useful while completion is still blocked by operation debt. */
    fun completionFailure(hasUnresolvedOutcome: Boolean, observations: Collection<JsonObject>, transportComplete: Boolean, answerPresent: Boolean): ProviderEvent.Failed? {
        if (!hasUnresolvedOutcome) return null
        return ProviderEvent.Failed(
            "Some operations still require reconciliation (${observations.size.coerceAtMost(1024)} tracked). Available answer text and successful results are retained; the task remains incomplete. Inspect the original operation receipts or remote state before retrying; an unknown write must not be repeated.",
            errorCode = "RECONCILIATION_REQUIRED",
            taskOutcome = "PARTIAL",
            transportComplete = transportComplete,
            failureDetails = buildJsonObject {
                summary(observations).forEach { (key, value) -> put(key, value) }
                put("failed_stage", "task_verification")
                put("requires_reconciliation", true)
                put("pending_tool_receipt_state", "OUTCOMES_UNRESOLVED")
                put("recovery_action", "RECONCILE_OUTCOME")
                put("retryable", false)
                put("resume_allowed", false)
                put("request_replay_allowed", false)
                put("logical_continuation_allowed", false)
                put("partial_output_preserved", answerPresent)
            }
        )
    }

    fun validValue(key: String, value: JsonElement): JsonElement? {
        val primitive = value as? JsonPrimitive ?: return null
        return when (key) {
            in hashes -> primitive.takeIf { it.isString && digest.matches(it.content) }
            "reconciliation_identity_state" -> primitive.takeIf { it.isString && it.content in setOf("IDENTIFIED", "MULTIPLE", "NOT_RECORDED") }
            "reconciliation_original_code" -> primitive.takeIf { it.isString && it.content in ToolResultEnvelope.unknownOutcomeCodes }
            "reconciliation_original_dispatched" -> primitive.takeUnless { it.isString }?.booleanOrNull?.let(::JsonPrimitive)
            "reconciliation_tracked_operation_count" -> primitive.takeUnless { it.isString }?.intOrNull?.takeIf { it in 0..1024 }?.let(::JsonPrimitive)
            else -> null
        }
    }

    fun retained(code: String?, details: JsonObject?): JsonObject? {
        if (code !in ToolResultEnvelope.unknownOutcomeCodes || details == null) return null
        val safe = JsonObject(details.mapNotNull { (key, value) -> validValue(key, value)?.let { key to it } }.toMap())
        val count = (safe["reconciliation_tracked_operation_count"] as? JsonPrimitive)?.intOrNull ?: return null
        val state = (safe["reconciliation_identity_state"] as? JsonPrimitive)?.contentOrNull
        return when {
            state == "IDENTIFIED" && count == 1 && identityHashes.all { it in safe } -> safe
            state == "MULTIPLE" && count > 1 -> JsonObject(safe.filterKeys { it in setOf("reconciliation_identity_state", "reconciliation_tracked_operation_count") })
            state == "NOT_RECORDED" && count == 0 -> JsonObject(safe.filterKeys { it in setOf("reconciliation_identity_state", "reconciliation_tracked_operation_count") })
            else -> null
        }
    }

    fun observation(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject {
        require(result.callId == call.callId && requiresReconciliation(result))
        val code = (result.executionReceipt?.get("reconciliation_original_code") as? JsonPrimitive)?.content?.takeIf { it in ToolResultEnvelope.unknownOutcomeCodes }
            ?: result.errorCode?.takeIf { it in ToolResultEnvelope.unknownOutcomeCodes } ?: "RECONCILIATION_REQUIRED"
        retained(code, result.executionReceipt)?.takeIf { it["reconciliation_identity_state"] == JsonPrimitive("IDENTIFIED") }?.let { return it }
        val callHash = IssueReportContext.identifierHash("call", call.callId) ?: return summary(emptyList())
        val toolHash = IssueReportContext.identifierHash("tool-name", call.name) ?: return summary(emptyList())
        val argumentsHash = IssueReportContext.identifierHash("tool-arguments", ScopedToolGrant.canonicalHash(call.arguments)) ?: return summary(emptyList())
        return buildJsonObject {
            put("reconciliation_identity_state", "IDENTIFIED")
            put("reconciliation_tracked_operation_count", 1)
            put("reconciliation_original_call_hash", callHash)
            put("reconciliation_original_tool_hash", toolHash)
            put("reconciliation_original_arguments_hash", argumentsHash)
            put("reconciliation_original_code", code)
            result.executionReceipt?.let { receipt ->
                for (key in listOf("operation_hash", "original_attempt_hash")) receipt[key]?.let { value -> validValue(key, value)?.let { put(key, it) } }
                receipt["attempt_hash"]?.let { value -> validValue("parent_attempt_hash", value)?.let { put("parent_attempt_hash", it) } }
            }
            // A local refusal may refer to an older remote action. False here
            // would incorrectly assert that the original action was never sent.
            if (result.dispatched) put("reconciliation_original_dispatched", true)
        }
    }

    fun matchesOriginal(observation: JsonObject, callId: String, name: String, arguments: JsonObject): Boolean =
        observation["reconciliation_original_call_hash"] == IssueReportContext.identifierHash("call", callId)?.let(::JsonPrimitive) &&
            observation["reconciliation_original_tool_hash"] == IssueReportContext.identifierHash("tool-name", name)?.let(::JsonPrimitive) &&
            observation["reconciliation_original_arguments_hash"] == IssueReportContext.identifierHash("tool-arguments", ScopedToolGrant.canonicalHash(arguments))?.let(::JsonPrimitive)

    fun summary(observations: Collection<JsonObject>): JsonObject {
        if (observations.size == 1) retained("RECONCILIATION_REQUIRED", observations.single())?.let { return it }
        return buildJsonObject {
            put("reconciliation_identity_state", if (observations.size <= 1) "NOT_RECORDED" else "MULTIPLE")
            put("reconciliation_tracked_operation_count", if (observations.size <= 1) 0 else observations.size.coerceAtMost(1024))
        }
    }

    /** Restore identities for diagnostics without granting permission to dispatch. */
    fun retainedObservations(recovery: ToolBatchRecoverySnapshot?, replayableRead: (ProviderEvent.ToolCall) -> Boolean): Map<String, JsonObject> {
        if (recovery == null) return emptyMap()
        val observations = linkedMapOf<String, JsonObject>()
        fun retain(call: ProviderEvent.ToolCall, result: AgentToolResult) {
            val signature = call.name + ":" + ScopedToolGrant.canonicalHash(call.arguments)
            observations.putIfAbsent(signature, observation(call, result))
        }
        val completed = (recovery.completedExchanges + listOfNotNull(recovery.pendingCompletedExchange))
            .flatMap { it.results }.associateBy { it.callId }
        recovery.unsettledCalls.filterNot(replayableRead).forEach { call ->
            val result = completed[call.callId]?.takeIf { requiresReconciliation(it) }
                ?: ToolResultEnvelope.error(call.callId, "RECONCILIATION_REQUIRED", "The saved operation has no confirmed result.")
            retain(call, result)
        }
        (recovery.completedExchanges + listOfNotNull(recovery.pendingCompletedExchange)).forEach { exchange ->
            val results = exchange.results.associateBy { it.callId }
            exchange.calls.forEach { call ->
                val result = results[call.callId]
                if (result != null && requiresReconciliation(result, replayableRead(call))) retain(call, result)
            }
        }
        return observations
    }

    fun blocked(callId: String, original: JsonObject): AgentToolResult = ToolResultEnvelope.error(
        callId,
        "RECONCILIATION_REQUIRED",
        "An earlier identical operation requires reconciliation. Inspect its retained execution receipt before another attempt of that operation. This call was not dispatched."
    ).copy(
        executionReceipt = JsonObject(
            retained("RECONCILIATION_REQUIRED", original).orEmpty() + buildJsonObject {
                IssueReportContext.identifierHash("tool-refusal-attempt", callId)?.let { put("attempt_hash", it) }
                put("failed_stage", "tool_precheck")
                put("dispatched", false)
                put("requires_reconciliation", true)
                put("request_replay_allowed", false)
                put("retryable", false)
            }
        )
    )
}
