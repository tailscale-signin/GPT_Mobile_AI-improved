package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Fixed diagnostic metadata travels with the original receipt, including compacted/replayed results. */
internal object ToolFailureMetadata {
    const val POLICY_RECOVERY = "RESTORE_AUTHORIZED_CONFIGURATION"
    private val unavailableCode = setOf("", "none", "null", "unknown")
    val authorityInvalidationCodes = setOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE")

    val authorityStopCodes = authorityInvalidationCodes + dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport.CODE

    fun waitingForUserChoice(call: ProviderEvent.ToolCall, result: AgentToolResult): Boolean =
        result.callId == call.callId && waitingForUserChoice(result, call.name)

    /** A local, bound decision wait keeps its existing control signal without becoming a failed action. */
    fun waitingForUserChoice(result: AgentToolResult, tool: String? = null): Boolean {
        val name = tool ?: (result.executionReceipt?.get("tool") as? JsonPrimitive)?.content
        if (name != "github_decide" || !result.isError || result.dispatched || result.errorCode != "GITHUB_CHOICE_PENDING" || !localOutcomeUncontradicted(result)) return false
        val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return false
        val prompt = (payload["choice_prompt_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        return payload["status"] == JsonPrimitive("GITHUB_CHOICE_PENDING") && prompt.matches(Regex("[a-f0-9]{64}"))
    }

    /** These local handlers completed without a remote dispatch; arbitrary undispatched results remain unknown. */
    fun localOperationCompleted(result: AgentToolResult, tool: String? = null): Boolean {
        val name = tool ?: (result.executionReceipt?.get("tool") as? JsonPrimitive)?.content
        return !result.isError && !result.dispatched && name in setOf("discover_available_tools", "github_decide") && localOutcomeUncontradicted(result)
    }

    private fun localOutcomeUncontradicted(result: AgentToolResult): Boolean {
        if (result.errorCode in ToolResultEnvelope.unknownOutcomeCodes) return false
        val receipt = result.executionReceipt ?: return true
        if (listOf("requires_reconciliation", "dispatched", "checkpoint_dispatched", "command_outcome_unknown", "remote_outcome_unknown").any { key -> key in receipt && receipt[key] != JsonPrimitive(false) }) return false
        if (listOf("reconciliation_original_code", "cause_code", "error_code").any { (receipt[it] as? JsonPrimitive)?.content in ToolResultEnvelope.unknownOutcomeCodes }) return false
        if (listOf("execution_state", "phase").any { receipt[it] == JsonPrimitive("UNKNOWN_OUTCOME") }) return false
        val observed = receipt[ObservedExecutionOutcome.FIELD] as? JsonObject
        return observed?.get("recovery") != JsonPrimitive("RECONCILE") && observed?.get("dispatch") != JsonPrimitive("DISPATCHED")
    }

    fun completionMetadata(result: AgentToolResult, tool: String): JsonObject = buildJsonObject {
        when {
            waitingForUserChoice(result, tool) -> {
                put("tool", tool)
                put("execution_state", "WAITING_FOR_USER")
                put("execution_kind", "LOCAL_USER_DECISION")
                put("remote_dispatch", "NOT_APPLICABLE")
                put("local_operation_completion", "WAITING_FOR_USER")
            }
            localOperationCompleted(result, tool) -> {
                put("tool", tool)
                put("execution_kind", "LOCAL")
                put("remote_dispatch", "NOT_APPLICABLE")
                put("local_operation_completion", "COMPLETED")
            }
        }
    }

    private fun causes(error: Throwable) = generateSequence(error) { current -> current.cause?.takeUnless { it === current } }.take(16)

    fun authorityCode(error: Throwable): String? = causes(error).firstNotNullOfOrNull { cause ->
        when {
            cause is dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport || cause is dev.chungjungsoo.gptmobile.data.network.PrivateMetadataDenied -> dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport.CODE
            cause is dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException -> "DISPATCH_POLICY_CHANGED"
            cause is dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected && cause.code in authorityInvalidationCodes -> cause.code
            cause is IllegalStateException && cause.message?.startsWith("DISPATCH_POLICY_CHANGED:") == true -> "DISPATCH_POLICY_CHANGED"
            else -> null
        }
    }

    /** Only structured local control metadata can stop the authority; payload prose cannot. */
    fun authorityCode(result: AgentToolResult): String? =
        (result.executionReceipt?.get("authority_invalidation_code") as? JsonPrimitive)?.content?.takeIf { it in authorityStopCodes }
            ?: result.errorCode?.takeIf { result.isError && it in authorityStopCodes }
            ?: (result.executionReceipt?.get("cause_code") as? JsonPrimitive)?.content?.takeIf { result.isError && it in authorityStopCodes }

    /** Preserve a stronger observed receipt, including success or uncertainty after invocation. */
    fun withAuthorityFailure(result: AgentToolResult, error: Throwable, stage: String): AgentToolResult? {
        val code = authorityCode(error) ?: return null
        val policy = causes(error).filterIsInstance<dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException>().firstOrNull()
        return result.copy(
            executionReceipt = JsonObject(
                result.executionReceipt.orEmpty() + buildJsonObject {
                    put("authority_invalidation_code", code)
                    put("authority_failed_stage", stage)
                    put("resume_required", true)
                    if (code in authorityInvalidationCodes) {
                        val uncertain = ToolReconciliationEvidence.requiresRetainedReconciliation(result)
                        if (uncertain || result.executionReceipt?.containsKey("recovery_action") != true) {
                            put("recovery_action", if (uncertain) "RECONCILE_REMOTE_OUTCOME" else POLICY_RECOVERY)
                        }
                        put("request_replay_allowed", false)
                    }
                    policy?.let { put("changed_policy_fields", JsonArray(it.fields.map(::JsonPrimitive))) }
                    policy?.gatewaySelectionChange?.let { put("dispatch_gateway_selection_change", it) }
                }
            )
        )
    }

    /** Call only before invoking the tool; exception type alone does not prove non-dispatch. */
    fun authorityPrecheck(callId: String, tool: String, error: Throwable): AgentToolResult? {
        val code = authorityCode(error) ?: return null
        val result = requireNotNull(withAuthorityFailure(ToolResultEnvelope.error(callId, code, error.message.orEmpty()), error, "tool_precheck"))
        return receipt(result, tool, diagnosticCode = code, replaySafe = false)
    }

    fun authorityBlocked(callId: String, tool: String, prior: AgentToolResult): AgentToolResult {
        val code = requireNotNull(authorityCode(prior))
        val result = ToolResultEnvelope.error(callId, code, "The selected execution authority or tool configuration changed. This queued call was not dispatched. Resume under the current settings; completed actions and uncertain outcomes remain recorded.")
        return receipt(
            result.copy(
                executionReceipt = buildJsonObject {
                    put("authority_invalidation_code", code)
                    put("authority_failed_stage", "tool_precheck")
                    put("resume_required", true)
                    prior.executionReceipt?.get("changed_policy_fields")?.let { put("changed_policy_fields", it) }
                    prior.executionReceipt?.get("dispatch_gateway_selection_change")?.let { put("dispatch_gateway_selection_change", it) }
                }
            ),
            tool,
            replaySafe = false
        )
    }

    fun authorityFailure(result: AgentToolResult, hasUnknownOutcome: Boolean): ProviderEvent.Failed {
        val code = requireNotNull(authorityCode(result))
        val unknown = hasUnknownOutcome ||
            result.errorCode in ToolResultEnvelope.unknownOutcomeCodes ||
            ToolReconciliationEvidence.requiresRetainedReconciliation(result)
        val stage = (result.executionReceipt?.get("authority_failed_stage") as? JsonPrimitive)?.content
            ?: if (result.dispatched) "tool_execution" else "tool_precheck"
        val gatewayChange = (result.executionReceipt?.get("dispatch_gateway_selection_change") as? JsonPrimitive)?.content
            ?.takeIf { code == "DISPATCH_POLICY_CHANGED" }
        return ProviderEvent.Failed(
            if (unknown) {
                "Execution authority changed while an earlier operation has an unknown outcome. Reconcile the retained receipts before any mutation; no model or tool continuation was started."
            } else if (stage == "delivery" && result.dispatched && !result.isError && gatewayChange == "SELECTED") {
                "An engineering Gateway was selected after the tool completed. Its result was saved. Resume to authorize it for the remaining work."
            } else if (gatewayChange == "SELECTED") {
                "An engineering Gateway was selected during this task. Resume to authorize it for the remaining work and continue from the saved results."
            } else if (gatewayChange == "CLEARED") {
                "The engineering Gateway was deselected during this task. Resume to check which tools are available for the remaining work."
            } else if (gatewayChange == "REPLACED") {
                "The engineering Gateway selection changed while this task was running. Resume to check the new Gateway and continue from the saved results."
            } else if (code == "DISPATCH_POLICY_CHANGED" &&
                stage == "delivery" &&
                result.dispatched &&
                result.executionReceipt?.get("changed_policy_fields") == JsonArray(listOf(JsonPrimitive("tools")))
            ) {
                "Your tool settings changed after this request was sent. Check the tools enabled for this task, then resume to revalidate the saved results. The request was not repeated."
            } else if (code == dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport.CODE) {
                "Privacy Mode blocked this tool. Choose a verified text profile to continue chatting."
            } else {
                "The selected profile, connection or tool configuration changed. Resume to revalidate the current settings and retained receipts. No further model or tool continuation was started."
            },
            errorCode = if (unknown) "RECONCILIATION_REQUIRED" else code,
            taskOutcome = if (unknown) "PARTIAL" else "CONFIGURATION_INVALIDATED",
            failureDetails = buildJsonObject {
                put("causal_id", result.callId)
                put("causal_provenance", "TOOL_CALL")
                put("causal_failure_code", result.errorCode ?: code)
                put("failed_stage", if (unknown) "tool_dispatch" else stage)
                if (!unknown) put("dispatched", result.dispatched)
                put("authority_invalidation_code", code)
                put("blocked_stage", stage)
                put("blocked_stage_dispatched", result.dispatched)
                put("resume_required", true)
                put("requires_reconciliation", unknown)
                if (unknown || code in authorityInvalidationCodes) {
                    put("recovery_action", if (unknown) "RECONCILE_REMOTE_OUTCOME" else POLICY_RECOVERY)
                    if (!unknown) put("request_replay_allowed", false)
                }
                result.executionReceipt?.get("changed_policy_fields")?.let { put("changed_policy_fields", it) }
                result.executionReceipt?.get("dispatch_gateway_selection_change")?.let { put("dispatch_gateway_selection_change", it) }
            }
        )
    }

    fun normalize(result: AgentToolResult): AgentToolResult {
        if (!result.isError) return result
        val code = result.errorCode?.trim()?.takeUnless { it.lowercase(java.util.Locale.ROOT) in unavailableCode }
            ?: if (result.outputBudgetExhausted || result.toolCallBudgetExhausted) "BUDGET_EXHAUSTED" else classify(Exception(text(result.content)))
        return result.copy(errorCode = code)
    }

    fun classify(error: Throwable): String {
        if (error.isLocalPrivacyPolicyRejection()) return dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport.CODE
        causes(error).filterIsInstance<RequiredToolReadinessFailure>().firstOrNull()?.let { return it.errorCode }
        val classified = ErrorClassification.classify(error)
        if (classified.errorCode in ToolResultEnvelope.unknownOutcomeCodes) return classified.errorCode
        val network = networkFailureKind(error)
        if (network != NetworkFailureKind.UNKNOWN) return network.code
        val details = generateSequence(error) { it.cause }.take(16).joinToString(" ") { it.javaClass.simpleName + " " + it.message.orEmpty() }.lowercase(java.util.Locale.ROOT)
        return when {
            "unknownhostexception" in details || "unable to resolve host" in details || "name or service not known" in details || "dns resolution" in details -> "DNS_RESOLUTION_FAILED"
            "unexpected end of stream" in details || "eofexception" in details -> "TRANSPORT_EOF"
            "connection abort" in details || "connection reset" in details || "socketexception" in details -> "CONNECTION_ABORTED"
            "serializationexception" in details || "jsondecodingexception" in details || "malformedjsonexception" in details -> "PARSING_ERROR"
            classified.errorCode != "UNKNOWN" -> classified.errorCode
            else -> "TOOL_FAILURE"
        }
    }

    fun receipt(result: AgentToolResult, tool: String, diagnosticCode: String? = null, replaySafe: Boolean? = null): AgentToolResult {
        // Re-wrapping a failed read with the generic terminal code used to overwrite
        // its original transport code and manufacture reconciliation debt on restore.
        val normalized = ToolReconciliationEvidence.unwrapFailedRead(normalize(result), tool)
        if (!normalized.isError) {
            val local = completionMetadata(normalized, tool)
            return if (local.isEmpty()) normalized else normalized.copy(executionReceipt = JsonObject(normalized.executionReceipt.orEmpty() + local))
        }
        val classified = if (replaySafe == null) normalized else normalized.copy(executionReceipt = JsonObject(normalized.executionReceipt.orEmpty() + ("replay_safe" to JsonPrimitive(replaySafe))))
        val fields = buildJsonObject {
            put("schema", "gptmobile.tool-execution.v1")
            put("call_id", normalized.callId)
            put("tool", tool)
            put("error_code", requireNotNull(normalized.errorCode))
            diagnosticCode?.let { put("cause_code", it) }
            put("execution_state", ToolResultEnvelope.executionState(normalized))
            put("dispatched", normalized.dispatched)
            put("phase", if (normalized.dispatched) "tool_execution" else "tool_precheck")
            put("retryable", retryable(classified))
            put("requires_reconciliation", ToolReconciliationEvidence.requiresRetainedReconciliation(normalized))
            if (observedGitHubPrecheck(classified)) put("failed_stage", "tool_precheck")
        }
        // Domain receipts carry stronger remote-state evidence and must keep every existing field.
        val merged = fields + classified.executionReceipt.orEmpty() + completionMetadata(classified, tool)
        // An outer local approval can be withdrawn. Historical/domain retry
        // hints cannot restore it; dispatch and outcome evidence stay intact.
        val veto = replaySafe == false ||
            merged["request_replay_allowed"] == JsonPrimitive(false) ||
            merged["requires_reconciliation"] == JsonPrimitive(true) ||
            merged["replay_safe"] == JsonPrimitive(false)
        val currentReplay = if (veto) merged + ("retryable" to JsonPrimitive(false)) else merged
        return normalized.copy(executionReceipt = JsonObject(currentReplay))
    }

    /** Translate the observed GitHub phase without inferring a stage from non-dispatch alone. */
    private fun observedGitHubPrecheck(result: AgentToolResult): Boolean {
        val observed = result.executionReceipt ?: return false
        if (!result.isError ||
            result.dispatched ||
            result.errorCode in ToolResultEnvelope.unknownOutcomeCodes ||
            observed["schema"] != JsonPrimitive("github.dispatch.v1") ||
            observed["phase"] != JsonPrimitive("PREFLIGHT_REJECTED") ||
            observed["requires_reconciliation"] != JsonPrimitive(false)
        ) {
            return false
        }
        if (listOf("failed_stage", "failedStage", "failurePhase", "stage", "authority_failed_stage").any { it in observed }) return false
        if (listOf("dispatched", "requiresReconciliation", "command_outcome_unknown", "remote_outcome_unknown").any { it in observed && observed[it] != JsonPrimitive(false) }) return false
        if (listOf("remote_acceptance", "remoteAcceptance").any { it in observed && observed[it] != JsonPrimitive("NO") }) return false
        if (listOf("error_code", "cause_code", "causal_failure_code").any { (observed[it] as? JsonPrimitive)?.content in ToolResultEnvelope.unknownOutcomeCodes }) return false
        val rejectedStates = setOf(JsonPrimitive("NOT_DISPATCHED"), JsonPrimitive("PRECHECK_REJECTED"), JsonPrimitive("PREFLIGHT_REJECTED"))
        if (listOf("execution_state", "executionState", "dispatch_state", "dispatchState", "attempt_dispatch_state", "state", "outcome").any { it in observed && observed[it] !in rejectedStates }) return false
        return listOf(
            "read_requests", "read_response_observations", "recovered_read_requests", "read_http_failures", "unobserved_read_requests", "observation_mismatches",
            "mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations"
        ).all { observed[it] == JsonPrimitive(0) }
    }

    fun retryable(result: AgentToolResult): Boolean = result.isError &&
        result.errorCode !in ToolResultEnvelope.unknownOutcomeCodes &&
        listOf("retryable", "request_replay_allowed", "replay_safe").none { key ->
            result.executionReceipt?.get(key)?.let { it != JsonPrimitive(true) } == true
        } &&
        (result.executionReceipt?.get("replay_safe") == JsonPrimitive(true) || result.errorCode in setOf("READ_DEADLINE", "READ_FAILED")) &&
        result.executionReceipt?.get("requires_reconciliation") != JsonPrimitive(true) &&
        result.errorCode in setOf("READ_DEADLINE", "READ_FAILED", "PROVIDER_UNAVAILABLE", "DNS_RESOLUTION_FAILED", "NETWORK_TIMEOUT", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "SERVICE_UNAVAILABLE", "DNS_FAILED", "DNS_RECOVERY", "CONNECTION_FAILED", "STREAM_INTERRUPTED", "TIMEOUT", "RATE_LIMITED", "UNAVAILABLE", "SEARCH_PROVIDERS_UNAVAILABLE", "GITHUB_CIRCUIT_OPEN", "GITHUB_TRANSIENT_NETWORK", "GITHUB_TRANSIENT_SERVER")

    private fun text(content: ToolResultContent): String = when (content) {
        is ToolResultContent.Text -> content.text.take(8192)
        is ToolResultContent.Json -> content.value.toString().take(8192)
        is ToolResultContent.ResourceLinks -> "Tool returned an error with resource references"
    }
}
