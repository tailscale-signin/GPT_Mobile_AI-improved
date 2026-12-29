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
    fun requiresReconciliation(result: AgentToolResult, replayableRead: Boolean = false): Boolean =
        mismatchedRead(result) ||
            !settledReadProjection(result.errorCode, result.executionReceipt, result.isError) &&
            requiresReconciliation(result.errorCode, result.executionReceipt, replayableRead)

    // Restored results can be inspected before receipt() binds the outer tool.
    private fun mismatchedRead(result: AgentToolResult, tool: String? = null): Boolean {
        val receipt = result.executionReceipt ?: return false
        if (!result.isError || result.errorCode !in ToolResultEnvelope.unknownOutcomeCodes) return false
        return listOf("call_id", "callId").any { it in receipt && receipt[it] != JsonPrimitive(result.callId) } ||
            tool != null &&
            "tool" in receipt &&
            receipt["tool"] != JsonPrimitive(tool)
    }

    /** Restore only a bound transport failure before adding another layer of receipt metadata. */
    fun unwrapFailedRead(result: AgentToolResult, tool: String): AgentToolResult {
        val receipt = result.executionReceipt ?: return result
        if (mismatchedRead(result, tool)) {
            return result.copy(executionReceipt = JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true)) + ("retryable" to JsonPrimitive(false))))
        }
        if (!settledReadProjection(result.errorCode, receipt, result.isError)) return result
        val observed = ObservedExecutionOutcome.fromJson(receipt[ObservedExecutionOutcome.FIELD] as? JsonObject)
        return result.copy(errorCode = observed.originalCode)
    }

    /** A generic terminal label may wrap a proven failed read. Explicit nested debt still wins. */
    private fun settledReadProjection(code: String?, receipt: JsonObject?, isError: Boolean): Boolean {
        if (!isError || code != "RECONCILIATION_REQUIRED" || receipt == null) return false
        val observed = (receipt[ObservedExecutionOutcome.FIELD] as? JsonObject)?.let(ObservedExecutionOutcome::fromJson) ?: return false
        val original = observed.originalCode ?: return false
        return observed.supported &&
            observed.effect == ToolOperationEffect.READ_ONLY &&
            observed.unresolvedOperations == 0 &&
            ObservedExecutionOutcome.provesReadTransportFailure(original, receipt)
    }

    private fun requiresReconciliation(code: String?, receipt: JsonObject?, replayableRead: Boolean): Boolean {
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
        return receipt?.get("requires_reconciliation")?.let { it != JsonPrimitive(false) } == true ||
            (receipt?.get("reconciliation_original_code") as? JsonPrimitive)?.content in ToolResultEnvelope.unknownOutcomeCodes ||
            observedDebt ||
            code in ToolResultEnvelope.unknownOutcomeCodes &&
            (
                !replayableRead ||
                    !ObservedExecutionOutcome.isReadTransportCode(code) ||
                    observed != null &&
                    !ObservedExecutionOutcome.provesReadTransportFailure(code, receipt)
                )
    }

    fun isProvenReadTransportFailure(result: AgentToolResult): Boolean =
        result.isError && !mismatchedRead(result) && ObservedExecutionOutcome.provesReadTransportFailure(result.errorCode, result.executionReceipt)

    /** The durable journal checks the same facts without parsing or resurrecting an evicted body. */
    fun requiresRetainedReconciliation(code: String?, receipt: JsonObject?, isError: Boolean): Boolean {
        if (settledReadProjection(code, receipt, isError)) return false
        return requiresReconciliation(code, receipt, isError && ObservedExecutionOutcome.provesReadTransportFailure(code, receipt)) ||
            GatewayOutcomeRecovery.requiresReconciliation("", code)
    }

    fun requiresRetainedReconciliation(result: AgentToolResult): Boolean =
        mismatchedRead(result) || requiresRetainedReconciliation(result.errorCode, result.executionReceipt, result.isError)

    /** A changed tool catalog cannot turn a proven historical read into a possible write.
     * This classifies a saved receipt only. Replay still requires current authorization. */
    fun requiresRestoredReconciliation(result: AgentToolResult, replayableRead: Boolean, tool: String? = null): Boolean =
        mismatchedRead(result, tool) ||
            if (replayableRead) requiresReconciliation(result, replayableRead = true) else requiresRetainedReconciliation(result)

    /** A delivered answer can remain useful while completion is still blocked by operation debt. */
    fun completionFailure(hasUnresolvedOutcome: Boolean, observations: Collection<JsonObject>, transportComplete: Boolean, answerPresent: Boolean): ProviderEvent.Failed? {
        if (!hasUnresolvedOutcome) return null
        val evidence = summary(observations)
        val count = evidence.getValue("reconciliation_tracked_operation_count")
        return ProviderEvent.Failed(
            "Some operations still require reconciliation ($count tracked). Available answer text and successful results are retained; the task remains incomplete. Inspect the original operation receipts or remote state before retrying; an unknown write must not be repeated.",
            errorCode = "RECONCILIATION_REQUIRED",
            taskOutcome = "PARTIAL",
            transportComplete = transportComplete,
            failureDetails = buildJsonObject {
                evidence.forEach { (key, value) -> put(key, value) }
                put("recovery_observation", "RECONCILIATION_REQUIRED")
                put("reconciliation_tracked_signature_count", observations.size.coerceAtMost(1024))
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
        val conflict = mismatchedRead(result, call.name)
        require(result.callId == call.callId && (conflict || requiresReconciliation(result)))
        // Do not attach another tool's identity or dispatch evidence to this call.
        val receipt = result.executionReceipt.takeUnless { conflict }
        val code = (receipt?.get("reconciliation_original_code") as? JsonPrimitive)?.content?.takeIf { it in ToolResultEnvelope.unknownOutcomeCodes }
            ?: result.errorCode?.takeIf { it in ToolResultEnvelope.unknownOutcomeCodes } ?: "RECONCILIATION_REQUIRED"
        retained(code, receipt)?.takeUnless { it["reconciliation_identity_state"] == JsonPrimitive("NOT_RECORDED") }?.let { return it }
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
            receipt?.let {
                for (key in listOf("operation_hash", "original_attempt_hash")) receipt[key]?.let { value -> validValue(key, value)?.let { put(key, it) } }
                receipt["attempt_hash"]?.let { value -> validValue("parent_attempt_hash", value)?.let { put("parent_attempt_hash", it) } }
            }
            // A local refusal may refer to an older remote action. False here
            // would incorrectly assert that the original action was never sent.
            if (result.dispatched && !conflict) put("reconciliation_original_dispatched", true)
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
                if (result != null && requiresRestoredReconciliation(result, replayableRead(call), call.name)) retain(call, result)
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
