package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringPrerequisiteRejected
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRequestRejected
import dev.chungjungsoo.gptmobile.data.github.GatewayExecutionRejected
import dev.chungjungsoo.gptmobile.data.network.safeProviderRequestIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Failure delivery and accounting must describe the same invocation, never the latest unrelated call. */
internal object AgentFailureEvidence {
    fun reconcile(failure: ProfileFailureRecord?, runId: String, invocation: ModelInvocation?): ProfileFailureRecord? {
        if (failure == null || invocation == null || failure.invocationId == null || failure.invocationId != invocation.id || invocation.parentRunId != runId) return failure
        val raw = invocation.usageEvidenceJson?.takeIf { it.length <= 1_048_576 } ?: return failure
        val evidence = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return failure
        if (evidence.text("invocation_id") != invocation.id) return failure
        val recorded = (evidence["failure"] as? JsonObject)?.let {
            runCatching { Json.decodeFromJsonElement(ProfileFailureRecord.serializer(), it) }.getOrNull()
        }?.takeIf { it.invocationId == null || it.invocationId == invocation.id }
        val response = (evidence["response_parsing"] as? JsonObject)?.takeIf { it.text("measurement_scope") == "android_http_attempt" }
        val responded = (response?.get("http_status") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull in 100..599
        val accepted = RemoteRequestAcceptance.entries.firstOrNull { it.name == response?.text("remote_acceptance") } ?: RemoteRequestAcceptance.UNKNOWN
        // A later rejected recovery is not evidence that an earlier uncertain
        // mutation was unsent. Existing explicit facts always keep their scope.
        val dispatched = failure.dispatched ?: recorded?.dispatched ?: true.takeIf { responded }
        return failure.copy(
            dispatched = dispatched,
            remoteAcceptance = failure.remoteAcceptance.takeUnless { it == RemoteRequestAcceptance.UNKNOWN }
                ?: recorded?.remoteAcceptance?.takeUnless { it == RemoteRequestAcceptance.UNKNOWN }
                ?: accepted,
            phase = failure.phase.takeUnless { it.isBlank() || it == "stage_not_recorded" }
                ?: recorded?.phase?.takeUnless { it.isBlank() || it == "stage_not_recorded" }
                ?: failure.phase,
            serverRequestId = failure.serverRequestId ?: recorded?.serverRequestId ?: safeProviderRequestIdentity(response?.text("server_request_id")),
            generationCompleted = failure.generationCompleted ?: recorded?.generationCompleted,
            requestReplayAllowed = if (failure.requestReplayAllowed == false || recorded?.requestReplayAllowed == false) false else failure.requestReplayAllowed,
            retryAllowed = failure.retryAllowed && recorded?.retryAllowed != false,
            dispatchState = failure.dispatchState ?: recorded?.dispatchState ?: "DISPATCHED".takeIf { dispatched == true }
        )
    }

    /** A typed binding rejection preserves server facts without logging its response body. */
    fun exception(error: Throwable, partialOutput: Boolean = false): ProviderEvent.Failed? {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var candidate: Throwable? = error
        repeat(8) { depth ->
            val current = candidate ?: return null
            if (!seen.add(current) || current is java.util.concurrent.CancellationException || current is VirtualMachineError || current is ThreadDeath) return null
            directException(current, partialOutput)?.let { failure ->
                if (depth == 0) return failure
                return failure.copy(
                    failureDetails = JsonObject(
                        failure.failureDetails.orEmpty() + buildJsonObject {
                            put("exception_cause_depth", depth)
                            put("exception_wrapped", true)
                            put("exception_lineage", "TYPED_CAUSE_PRESERVED")
                        }
                    )
                )
            }
            candidate = current.cause
        }
        return null
    }

    private fun directException(error: Throwable, partialOutput: Boolean): ProviderEvent.Failed? {
        if (error is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayTurnRejected) {
            return ProviderEvent.Failed(
                error.reason.guidance,
                errorCode = error.reason.code,
                taskOutcome = if (partialOutput) "PARTIAL" else "BLOCKED",
                failureDetails = JsonObject(error.details() + ("partial_output_preserved" to JsonPrimitive(partialOutput)))
            )
        }
        if (error is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReservationFailure) {
            return ProviderEvent.Failed(
                error.message.orEmpty(),
                errorCode = "LOCAL_STORAGE_FAILURE",
                taskOutcome = if (partialOutput) "PARTIAL" else "BLOCKED",
                failureDetails = buildJsonObject {
                    put("failed_stage", "local_reservation")
                    put("storage_operation", error.operation)
                    error.cause?.let { cause ->
                        ToolExceptionEvidence.fields(cause).forEach { (key, value) -> put(key, value) }
                    }
                    put("failure_origin", "APPLICATION")
                    put("dispatched", false)
                    put("remote_acceptance", "NO")
                    put("request_replay_allowed", false)
                    put("retryable", false)
                    put("partial_output_preserved", partialOutput)
                }
            )
        }
        if (error is ProviderRecoveryFailure) return error.event()
        if (error is dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict) return error.event()
        if (error is GitHubTargetSelectionRequired) {
            return ProviderEvent.Failed(
                error.message.orEmpty(),
                errorCode = "REPOSITORY_TARGET_UNVERIFIED",
                taskOutcome = if (partialOutput) "PARTIAL" else "BLOCKED",
                failureDetails = buildJsonObject {
                    put("failed_stage", "repository_admission")
                    put("failure_origin", "APPLICATION")
                    put("recovery_action", "CHANGE_REPOSITORY")
                    put("partial_output_preserved", partialOutput)
                    put("retryable", false)
                    put("request_replay_allowed", false)
                    if (!partialOutput) {
                        put("dispatched", false)
                        put("remote_acceptance", "NO")
                    }
                }
            )
        }
        if (error is dev.chungjungsoo.gptmobile.data.context.GitHubProfileSelectionRejected ||
            error is dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive ||
            error is dev.chungjungsoo.gptmobile.data.github.GitHubRequestRejected
        ) {
            val detail = dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(error as Exception, partialOutput)
                ?: return null
            return ProviderEvent.Failed(
                message = detail.message.orEmpty(),
                errorCode = detail.code,
                taskOutcome = if (partialOutput) "PARTIAL" else "BLOCKED",
                failureDetails = detail.failureDetails
            )
        }
        (error as? dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringInputRejected)?.let { rejected ->
            return ProviderEvent.Failed(
                message = rejected.message.orEmpty(),
                errorCode = if (rejected.commandOutcomeUnknown) GatewayOutcomeRecovery.ERROR_CODE else rejected.errorCode,
                transportComplete = !rejected.commandOutcomeUnknown,
                taskOutcome = if (rejected.commandOutcomeUnknown) "PARTIAL" else "BLOCKED",
                failureDetails = buildJsonObject {
                    rejected.diagnosticDetails.forEach { (key, value) -> put(key, value) }
                    put("failed_stage", requireNotNull(rejected.failedStage))
                    put("http_status", rejected.httpStatus)
                    put("retryable", false)
                    put("partial_output_preserved", partialOutput)
                    put("requires_reconciliation", rejected.commandOutcomeUnknown)
                    put("request_replay_allowed", false)
                }
            )
        }
        val rejected = error as? GatewayExecutionRejected ?: return engineeringRejection(error, partialOutput)
        val unknown = rejected.commandOutcomeUnknown || rejected.code == "EXECUTION_OPERATION_UNKNOWN_OUTCOME"
        val inference = rejected.inferenceAttempted
        return ProviderEvent.Failed(
            message = rejected.message.orEmpty(),
            errorCode = if (unknown) GatewayOutcomeRecovery.ERROR_CODE else rejected.code,
            transportComplete = !unknown,
            taskOutcome = if (unknown) "PARTIAL" else "BLOCKED",
            failureDetails = buildJsonObject {
                rejected.diagnosticDetails?.filterKeys { it in setOf("reasonCode", "missing_fields", "invalid_fields", "unknown_field_count") }
                    ?.forEach { (key, value) -> put(key, value) }
                put("failed_stage", if (unknown) "gateway_dispatch" else rejected.failedStage)
                put("http_status", rejected.httpStatus)
                put("attempt_dispatch_state", "REJECTED")
                put("retryable", !unknown && rejected.retryable == true)
                put("partial_output_preserved", partialOutput)
                inference?.let { put("inference_attempted", it) }
                if (unknown) {
                    put("requires_reconciliation", true)
                    put("request_replay_allowed", false)
                    put("remote_acceptance", "UNKNOWN")
                } else if (!partialOutput && inference != null) {
                    put("dispatched", inference)
                    put("dispatch_state", if (inference) "FAILED" else "NOT_DISPATCHED")
                    put("remote_acceptance", if (inference) "UNKNOWN" else "NO")
                }
            }
        )
    }

    private fun engineeringRejection(error: Throwable, partialOutput: Boolean): ProviderEvent.Failed? {
        val rejected = error as? GatewayEngineeringRequestRejected ?: return null
        val prerequisite = rejected as? GatewayEngineeringPrerequisiteRejected
        val unknown = rejected.commandOutcomeUnknown
        return ProviderEvent.Failed(
            message = rejected.message.orEmpty(),
            errorCode = if (unknown) GatewayOutcomeRecovery.ERROR_CODE else rejected.errorCode ?: "REQUEST_REJECTED",
            transportComplete = !unknown,
            taskOutcome = if (unknown) "PARTIAL" else "BLOCKED",
            failureDetails = buildJsonObject {
                prerequisite?.diagnosticDetails?.forEach { (key, value) -> put(key, value) }
                put("failed_stage", if (unknown) "gateway_dispatch" else rejected.failedStage ?: "provider_admission")
                put("http_status", rejected.httpStatus)
                put("attempt_dispatch_state", "REJECTED")
                put("retryable", false)
                put("partial_output_preserved", partialOutput)
                put("request_replay_allowed", false)
                put("requires_reconciliation", unknown)
                if (unknown) {
                    put("recovery_action", "RECONCILE_REMOTE_OUTCOME")
                    put("remote_acceptance", "UNKNOWN")
                } else if (!partialOutput) {
                    put("dispatched", false)
                    put("dispatch_state", "NOT_DISPATCHED")
                    put("remote_acceptance", "NO")
                }
            }
        )
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
