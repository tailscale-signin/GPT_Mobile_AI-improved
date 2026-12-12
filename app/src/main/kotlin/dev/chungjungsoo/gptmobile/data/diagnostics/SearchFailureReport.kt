package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import kotlinx.serialization.json.JsonPrimitive

/** Only a same-call native search receipt establishes a search failure or a local cooldown. */
internal object SearchFailureReport {
    fun observation(toolName: String, callId: String, result: AgentToolResult): String? {
        if (callId != result.callId || !result.isError) return null
        val receipt = result.executionReceipt ?: return null
        if (receipt["schema"] != JsonPrimitive("gptmobile.search-operation.v1") ||
            receipt["callId"] != JsonPrimitive(result.callId) ||
            receipt["errorCode"] != JsonPrimitive(result.errorCode) ||
            receipt["state"] != JsonPrimitive(if (result.dispatched) "FAILED" else "PRECHECK_REJECTED")
        ) {
            return null
        }
        val aggregate = toolName == "web_search" &&
            receipt["phase"] == JsonPrimitive("SEARCH_AGGREGATION") &&
            receipt["provider"] == JsonPrimitive("selected_search_engines") &&
            receipt["completedProviders"] == JsonPrimitive(0)
        val directResponse = toolName.substringBefore("__") == "web_search" &&
            receipt["phase"] == JsonPrimitive("PROVIDER_RESPONSE") &&
            (receipt["requestSent"] == JsonPrimitive(true) || receipt["bodyReceived"] == JsonPrimitive(true))
        return when {
            result.errorCode == "CHALLENGE" && result.dispatched && (aggregate || directResponse) -> "UPSTREAM_CHALLENGE"
            aggregate && result.errorCode in setOf("SEARCH_PROVIDERS_UNAVAILABLE", "BUDGET_EXHAUSTED", "COMBINED_BUDGET_EXHAUSTED") -> "NO_ENGINE_SUCCEEDED"
            aggregate &&
                !result.dispatched &&
                result.errorCode == "PROVIDER_COOLDOWN" &&
                receipt["dispatchedAttemptCount"] == JsonPrimitive(0) &&
                receipt["budgetRejectedAttemptCount"] == JsonPrimitive(0) -> "NO_ENGINE_SUCCEEDED"
            else -> null
        }
    }

    fun recoveryFields(toolName: String, callId: String, result: AgentToolResult): Map<String, String> =
        if (result.errorCode == "PROVIDER_COOLDOWN" && observation(toolName, callId, result) == "NO_ENGINE_SUCCEEDED") {
            mapOf("failed_stage" to "tool_precheck", "recovery_action" to "RETRY_AFTER_BACKOFF")
        } else {
            emptyMap()
        }
}
