package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Evidence projection only. Neither this record nor its decoder grants dispatch or budget authority. */
internal data class ObservedExecutionOutcome(
    val dispatch: Dispatch = Dispatch.UNKNOWN,
    val dispatchScope: String? = null,
    val acceptance: Acceptance = Acceptance.UNKNOWN,
    val effect: ToolOperationEffect = ToolOperationEffect.UNKNOWN,
    val recovery: Recovery = Recovery.UNKNOWN,
    val recoveryReason: String? = null,
    val completion: Completion = Completion.UNKNOWN,
    val delivery: Delivery = Delivery.UNKNOWN,
    val originalCode: String? = null,
    val observedStage: String? = null,
    val operationHash: String? = null,
    val attemptHash: String? = null,
    val originalAttemptHash: String? = null,
    val parentAttemptHash: String? = null,
    val owner: String? = null,
    val callsUsed: Int? = null,
    val callsLimit: Int? = null,
    val outputBytesUsed: Int? = null,
    val outputBytesLimit: Int? = null,
    val unresolvedOperations: Int? = null,
    val requiredCriteria: Int? = null,
    val verifiedCriteria: Int? = null,
    val supported: Boolean = true,
    private val retained: JsonObject? = null,
    val localOperationCompletion: String? = null,
    val remoteDispatch: String? = null
) {
    enum class Dispatch { UNKNOWN, NOT_DISPATCHED, DISPATCHED, NOT_APPLICABLE }
    enum class Acceptance { UNKNOWN, ACCEPTED, REJECTED }
    enum class Recovery { UNKNOWN, NONE, RETRY_READ_ELIGIBLE, RECONCILE, WAIT_FOR_CAPABILITY, WAIT_FOR_USER, RESTORE_SAVED_ANSWER, SYNTHESIZE_ANSWER, BLOCKED }
    enum class Completion { UNKNOWN, INCOMPLETE, VERIFIED }
    enum class Delivery { UNKNOWN, NONE, BUFFERED, EMITTED, PERSISTED, STATUS_PERSISTED, RENDERED }

    /** Unknown future records survive byte-for-byte at the enclosing durable store. */
    fun toJson(): JsonObject {
        if (!supported && retained != null) return retained
        return JsonObject(
            (retained.orEmpty() - knownFields) + buildJsonObject {
                put("schema", SCHEMA)
                put("version", VERSION)
                put("dispatch", dispatch.name)
                dispatchScope?.let { put("dispatch_scope", it) }
                put("acceptance", acceptance.name)
                put("effect", effect.name)
                put("recovery", recovery.name)
                recoveryReason?.let { put("recovery_reason", it) }
                put("completion", completion.name)
                put("delivery", delivery.name)
                localOperationCompletion?.let { put("local_operation_completion", it) }
                remoteDispatch?.let { put("remote_dispatch", it) }
                originalCode?.let { put("original_code", it) }
                observedStage?.let { put("observed_stage", it) }
                operationHash?.let { put("operation_hash", it) }
                attemptHash?.let { put("attempt_hash", it) }
                originalAttemptHash?.let { put("original_attempt_hash", it) }
                parentAttemptHash?.let { put("parent_attempt_hash", it) }
                owner?.let { put("owner", it) }
                callsUsed?.let { put("calls_used", it) }
                callsLimit?.let { put("calls_limit", it) }
                outputBytesUsed?.let { put("output_bytes_used", it) }
                outputBytesLimit?.let { put("output_bytes_limit", it) }
                unresolvedOperations?.let { put("unresolved_operations", it) }
                requiredCriteria?.let { put("required_criteria", it) }
                verifiedCriteria?.let { put("verified_criteria", it) }
                put("execution_authority", false)
                put("budget_authority", false)
            }
        )
    }

    companion object {
        const val FIELD = "observed_outcome"
        const val SCHEMA = "gptmobile.observed-outcome.v1"
        const val VERSION = 1
        private val digest = Regex("[a-f0-9]{64}")
        private val knownFields = setOf("schema", "version", "dispatch", "dispatch_scope", "acceptance", "effect", "recovery", "recovery_reason", "completion", "delivery", "local_operation_completion", "remote_dispatch", "original_code", "observed_stage", "operation_hash", "attempt_hash", "original_attempt_hash", "parent_attempt_hash", "owner", "calls_used", "calls_limit", "output_bytes_used", "output_bytes_limit", "unresolved_operations", "required_criteria", "verified_criteria", "execution_authority", "budget_authority")
        private val code = Regex("[A-Za-z0-9_:.\\-]{1,96}")

        fun fromJson(value: JsonObject?): ObservedExecutionOutcome {
            if (value == null) return ObservedExecutionOutcome(supported = false)
            if (value["schema"] != JsonPrimitive(SCHEMA) || (value["version"] as? JsonPrimitive)?.intOrNull != VERSION) {
                return ObservedExecutionOutcome(supported = false, retained = value)
            }
            fun text(key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun number(key: String) = (value[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }
            fun label(key: String) = text(key)?.takeIf(code::matches)
            fun hash(key: String) = text(key)?.takeIf(digest::matches)
            return ObservedExecutionOutcome(
                dispatch = enumValue(text("dispatch"), Dispatch.UNKNOWN),
                dispatchScope = label("dispatch_scope"),
                acceptance = enumValue(text("acceptance"), Acceptance.UNKNOWN),
                effect = enumValue(text("effect"), ToolOperationEffect.UNKNOWN),
                recovery = enumValue(text("recovery"), Recovery.UNKNOWN),
                recoveryReason = label("recovery_reason"),
                completion = enumValue(text("completion"), Completion.UNKNOWN),
                delivery = enumValue(text("delivery"), Delivery.UNKNOWN),
                localOperationCompletion = text("local_operation_completion")?.takeIf { it in setOf("COMPLETED", "WAITING_FOR_USER") },
                remoteDispatch = text("remote_dispatch")?.takeIf { it == "NOT_APPLICABLE" },
                originalCode = label("original_code"),
                observedStage = label("observed_stage"),
                operationHash = hash("operation_hash"),
                attemptHash = hash("attempt_hash"),
                originalAttemptHash = hash("original_attempt_hash"),
                parentAttemptHash = hash("parent_attempt_hash"),
                owner = label("owner"),
                callsUsed = number("calls_used"),
                callsLimit = number("calls_limit"),
                outputBytesUsed = number("output_bytes_used"),
                outputBytesLimit = number("output_bytes_limit"),
                unresolvedOperations = number("unresolved_operations"),
                requiredCriteria = number("required_criteria"),
                verifiedCriteria = number("verified_criteria"),
                retained = value
            )
        }

        private inline fun <reified T : Enum<T>> enumValue(value: String?, unknown: T): T = enumValues<T>().firstOrNull { it.name == value } ?: unknown

        fun isReadTransportCode(code: String?): Boolean =
            code in setOf("TIMEOUT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN")

        /** A failed read has no write to reconcile. This is never retry or delivery authority. */
        fun provesReadTransportFailure(code: String?, receipt: JsonObject?): Boolean {
            if (!isReadTransportCode(code) || receipt == null) return false
            val raw = receipt[FIELD] as? JsonObject ?: return false
            val observed = fromJson(raw)
            if (!observed.supported ||
                observed.effect != ToolOperationEffect.READ_ONLY ||
                observed.originalCode != code ||
                observed.recovery !in setOf(Recovery.BLOCKED, Recovery.RETRY_READ_ELIGIBLE) ||
                raw["unresolved_operations"]?.let { it != JsonPrimitive(0) } == true
            ) {
                return false
            }
            if (listOf("requires_reconciliation", "mutation", "command_outcome_unknown", "remote_outcome_unknown").any { key ->
                    key in receipt && receipt[key] != JsonPrimitive(false)
                }
            ) {
                return false
            }
            if (listOf("mutation_requests", "accepted_mutations", "unknown_mutations", "reconciliation_tracked_operation_count").any { key -> key in receipt && receipt[key] != JsonPrimitive(0) }) return false
            if ("reconciliation_original_code" in receipt ||
                receipt["read_only"] == JsonPrimitive(false) ||
                receipt["mutation_state"]?.let { it != JsonPrimitive("NOT_APPLICABLE_READ_ONLY") } == true
            ) {
                return false
            }
            if (listOf("phase", "state", "execution_state").any { key ->
                    (receipt[key] as? JsonPrimitive)?.content in setOf("UNKNOWN_OUTCOME", "UNKNOWN_REMOTE_OUTCOME", "WAITING_FOR_RECEIPT_RECONCILIATION", "RECONCILIATION_REQUIRED")
                }
            ) {
                return false
            }
            return listOf("error_code", "errorCode", "cause_code", "causal_failure_code").all { key -> key !in receipt || receipt[key] == JsonPrimitive(code) }
        }

        fun tool(result: AgentToolResult, effect: ToolOperationEffect, owner: String? = null): ObservedExecutionOutcome {
            val receipt = result.executionReceipt
            // A locally proven read cannot leave its own mutation outcome unknown.
            // Explicit nested reconciliation receipts still take precedence.
            val readTransportFailure = effect == ToolOperationEffect.READ_ONLY &&
                isReadTransportCode(result.errorCode)
            val unresolved = result.errorCode in ToolResultEnvelope.unknownOutcomeCodes &&
                !readTransportFailure ||
                receipt?.get("requires_reconciliation") == JsonPrimitive(true) ||
                (receipt?.get("reconciliation_original_code") as? JsonPrimitive)?.contentOrNull in ToolResultEnvelope.unknownOutcomeCodes
            val dispatch = (receipt?.get("dispatched") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            val retry = ToolFailureMetadata.retryable(result)
            val waiting = ToolFailureMetadata.waitingForUserChoice(result)
            val local = ToolFailureMetadata.localOperationCompleted(result)
            return ObservedExecutionOutcome(
                dispatch = if (local || waiting) {
                    Dispatch.NOT_APPLICABLE
                } else {
                    when (dispatch) {
                        true -> Dispatch.DISPATCHED
                        false -> Dispatch.NOT_DISPATCHED
                        null -> Dispatch.UNKNOWN
                    }
                },
                dispatchScope = if (local || waiting) "REMOTE_OPERATION" else "TOOL_INVOCATION",
                effect = effect,
                recovery = when {
                    unresolved -> Recovery.RECONCILE
                    waiting -> Recovery.WAIT_FOR_USER
                    !result.isError -> Recovery.NONE
                    effect == ToolOperationEffect.READ_ONLY && retry -> Recovery.RETRY_READ_ELIGIBLE
                    else -> Recovery.BLOCKED
                },
                recoveryReason = result.errorCode,
                localOperationCompletion = when {
                    waiting -> "WAITING_FOR_USER"
                    local -> "COMPLETED"
                    else -> null
                },
                remoteDispatch = "NOT_APPLICABLE".takeIf { local || waiting },
                originalCode = (receipt?.get("reconciliation_original_code") as? JsonPrimitive)?.contentOrNull ?: (receipt?.get("cause_code") as? JsonPrimitive)?.contentOrNull ?: result.errorCode,
                observedStage = (receipt?.get("failed_stage") as? JsonPrimitive)?.contentOrNull,
                operationHash = (receipt?.get("operation_hash") as? JsonPrimitive)?.contentOrNull,
                attemptHash = (receipt?.get("attempt_hash") as? JsonPrimitive)?.contentOrNull,
                originalAttemptHash = (receipt?.get("original_attempt_hash") as? JsonPrimitive)?.contentOrNull,
                parentAttemptHash = (receipt?.get("parent_attempt_hash") as? JsonPrimitive)?.contentOrNull,
                owner = owner,
                callsUsed = result.toolCallBudgetUsed,
                callsLimit = result.toolCallBudgetLimit,
                outputBytesUsed = result.toolResultBudgetUsedBytes,
                outputBytesLimit = result.toolResultBudgetLimitBytes,
                unresolvedOperations = when {
                    unresolved -> 1
                    readTransportFailure -> 0
                    else -> null
                }
            )
        }

        /** Original and current attempts stay distinct, including a later local refusal. */
        fun withLineage(result: AgentToolResult, operationHash: String, attemptHash: String, originalAttemptHash: String? = null, parentAttemptHash: String? = null): AgentToolResult {
            require(listOfNotNull(operationHash, attemptHash, originalAttemptHash, parentAttemptHash).all(digest::matches))
            val old = result.executionReceipt.orEmpty()
            val projection = (old[FIELD] as? JsonObject)?.let(::fromJson)
            val lineage = buildJsonObject {
                put("operation_hash", operationHash)
                put("attempt_hash", attemptHash)
                originalAttemptHash?.let { put("original_attempt_hash", it) }
                parentAttemptHash?.let { put("parent_attempt_hash", it) }
                if (projection?.supported == true) put(FIELD, projection.copy(operationHash = operationHash, attemptHash = attemptHash, originalAttemptHash = originalAttemptHash, parentAttemptHash = parentAttemptHash).toJson())
            }
            return result.copy(executionReceipt = JsonObject(old + lineage))
        }

        fun attach(result: AgentToolResult, effect: ToolOperationEffect, owner: String? = null): AgentToolResult {
            val previous = result.executionReceipt?.get(FIELD) as? JsonObject
            // An older reader must never rewrite a projection it cannot interpret.
            if (previous != null && !fromJson(previous).supported) return result
            return result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + (FIELD to tool(result, effect, owner).toJson())))
        }
    }
}
