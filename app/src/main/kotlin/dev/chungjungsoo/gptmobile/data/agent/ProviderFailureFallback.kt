package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Supply the observed boundary only after ordinary round recovery has ended. */
internal fun ProviderEvent.Failed.withObservedInvocationFailure(): ProviderEvent.Failed {
    if (errorCode != null || !failureDetails.isNullOrEmpty() || providerLimit != null || progressDeadline != null || transportComplete || taskOutcome != null) return this
    return copy(
        errorCode = "PROVIDER_INVOCATION_FAILED",
        failureDetails = buildJsonObject {
            put("failed_stage", "model_invocation")
            put("failure_origin", "UNKNOWN")
            put("provider_error_code_state", "ABSENT")
            // Entering a provider stream is not proof of an HTTP dispatch or
            // acceptance. Missing evidence cannot authorize another attempt.
            put("retryable", false)
            put("request_replay_allowed", false)
            put("logical_continuation_allowed", false)
        }
    )
}
