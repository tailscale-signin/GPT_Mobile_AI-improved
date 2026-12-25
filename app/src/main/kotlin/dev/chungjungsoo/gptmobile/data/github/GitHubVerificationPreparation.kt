package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Prerequisite failures are planned task outcomes, before another provider request is opened. */
internal object GitHubVerificationPreparation {
    fun toolsDisabled() = ProviderEvent.Failed(
        "Repository inspection is blocked because tools are disabled for this profile or chat. No new GitHub reads were performed in this attempt. Review the tool setting to continue the accepted task.",
        errorCode = "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE",
        taskOutcome = "BLOCKED",
        failureDetails = buildJsonObject {
            put("failed_stage", "tool_readiness")
            put("reason_code", "TOOLS_DISABLED")
            put("dispatch_scope", "BLOCKED_REPOSITORY_ATTEMPT_ONLY")
            put("failure_origin", "APPLICATION")
            put("dispatched", false)
            put("remote_acceptance", "NO")
            put("retryable", false)
            put("resume_allowed", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
            put("recovery_action", "RETRY_AFTER_CONFIGURATION_CHANGE")
        }
    )

    fun capacity(error: RequestCapacityException) = ProviderEvent.Failed(
        error.message.orEmpty(),
        errorCode = error.code,
        taskOutcome = "BLOCKED",
        failureDetails = buildJsonObject {
            put("failed_stage", "continuation_preparation")
            put("failure_origin", "APPLICATION")
            put("dispatched", false)
            put("remote_acceptance", "NO")
            put("retryable", false)
            put("resume_allowed", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
            put("recovery_action", "CHANGE_CONTEXT_PLAN")
            put("prompt_tokens", error.promptTokens)
            put("safety_tokens", error.safetyTokens)
            error.outputTokens?.let { put("output_tokens", it) }
            error.capacityTokens?.let { put("context_tokens", it) }
            error.planningToolResultReserveTokens?.let { put("tool_result_reserve_tokens", it) }
            put("measurement", error.measurement.name)
            put("dispatch_scope", "REJECTED_CORRECTIVE_REQUEST_ONLY")
        }
    )
}
