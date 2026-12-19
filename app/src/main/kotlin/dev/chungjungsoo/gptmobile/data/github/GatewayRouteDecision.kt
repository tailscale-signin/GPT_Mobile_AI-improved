package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.Serializable

/** Causal execution receipt. No endpoint, credentials or prompt is included. */
@Serializable
data class GatewayRouteDecision(
    val runId: String,
    val profileUid: String,
    val modelId: String,
    val policy: GatewayExecutionPolicy,
    val scope: String,
    val owner: String,
    val reason: String,
    val gatewayProfileUid: String? = null,
    val capabilityVerified: Boolean = false,
    val jobId: String? = null,
    val dispatched: Boolean? = false
) {
    /** A route preference or owner label cannot substitute for a retained host admission. */
    fun hasAcceptedGatewayJob(): Boolean = owner in setOf("GATEWAY", "EXISTING") && !jobId.isNullOrBlank() && dispatched == true

    fun toolOwnerExplanation(): String = when {
        reason == "TOOLS_DISABLED" -> "Tool execution: disabled for this request."
        hasAcceptedGatewayJob() -> "Tool execution: accepted Gateway job. Model execution requires its own response evidence."
        owner in setOf("CHECKING", "GATEWAY", "EXISTING") -> "Tool execution owner: not confirmed by a current job receipt."
        owner in setOf("BLOCKED", "BLOCKED_PRECHECK") -> "Tool execution: blocked before dispatch."
        owner == "APPLICATION" -> "Tool execution: no new tool work required for this retained report."
        else -> "Tool execution: client-owned enabled tools."
    }

    fun summary(): String = when {
        hasAcceptedGatewayJob() -> "Gateway job accepted"
        owner == "APPLICATION" -> "Application report from retained evidence"
        owner == "CHECKING" -> "Checking execution route"
        owner in setOf("BLOCKED", "BLOCKED_PRECHECK") -> "Execution route blocked"
        owner == "GATEWAY" || reason == "SUBMISSION_UNCONFIRMED" -> "Gateway acceptance unconfirmed"
        owner == "EXISTING" -> "Continuing the saved execution route"
        reason == "PROFILE_UNSUPPORTED" -> "Client execution · Gateway unsupported for this profile"
        reason == "DURABLE_CHAT_UNSUPPORTED" -> "Client execution · saved Gateway jobs unavailable"
        else -> "Client execution · selected profile"
    }

    fun explanation(): String = when (owner) {
        "CHECKING" -> "The selected route has not confirmed an execution owner. ${reasonText()}"
        "GATEWAY" -> if (hasAcceptedGatewayJob()) "Gateway owns this ${scope.replace('_', ' ')} task using the selected model." else "Gateway acceptance is not confirmed by a retained job receipt. Reconcile the original submission before starting another task."
        "BLOCKED" -> "Gateway execution is required. ${reasonText()} No client task was started."
        "BLOCKED_PRECHECK" -> "The selected route was rejected before task dispatch. ${reasonText()}"
        "EXISTING" -> if (reason in setOf("SUBMISSION_UNCONFIRMED", "BOUND_GITHUB_TRANSPORT")) reasonText() else "Continuing the original saved task and its model binding."
        "APPLICATION" -> "The app produced this report from retained evidence. No new model request was needed."
        else -> "The selected profile owns this task. ${reasonText()}"
    }

    private fun reasonText(): String = when (reason) {
        "SELECTED_PROFILE_POLICY" -> "This route keeps the profile's existing execution policy."
        "READ_OR_PLAN_CLIENT" -> "Reads and plans use the selected profile under this policy."
        "GATEWAY_UNSELECTED" -> "Select a Gateway connection in GitHub settings."
        "DURABLE_CHAT_UNSUPPORTED" -> "The selected Gateway does not support saved conversations."
        "PROFILE_UNSUPPORTED" -> "This profile cannot bind a saved Gateway job."
        "TOOLS_DISABLED" -> "Repository tools are disabled for this request."
        "INTEGRATION_HARNESS" -> "The integration harness owns its explicitly scoped operations."
        "PRIVATE_PERSISTENCE_DISABLED" -> "Saved Gateway jobs require persistence, which this conversation does not permit."
        "VOICE_TRANSLATION" -> "The selected translation route handles this voice response."
        "WORKSPACE_PROFILE_MISMATCH" -> "Restore the profile selected for this repository workspace."
        "NOT_REPOSITORY_TASK" -> "No new repository task was identified in this instruction."
        "REQUEST_SCOPE_UNRESOLVED" -> "Make the repository task scope explicit, or choose the selected-profile policy for an ordinary chat."
        "ROUTE_PRECHECK", "ROUTE_ADMISSION" -> "The required route checks have not completed."
        "ORIGINAL_BINDING_CHECK", "COMMAND_SUBMITTING" -> "Check the original request before starting another submission; remote acceptance is not confirmed."
        "BOUND_CONVERSATION" -> "The original Gateway conversation keeps its accepted route."
        "BOUND_GITHUB_TRANSPORT" -> "Continuing the exact saved GitHub read with its accepted task, deadline and remaining allowance."
        "SUBMISSION_UNCONFIRMED" -> "The original submission is being reconciled; it must not be repeated."
        else -> reason.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() } + "."
    }
}

/** A local policy rejection before a new host or client execution is dispatched. */
internal class GatewayRouteRequiredException(val reason: String) :
    IllegalStateException(
        "GATEWAY_REQUIRED_$reason: The required Gateway route is unavailable. Review the saved route explanation and GitHub settings; no client fallback was dispatched."
    )
