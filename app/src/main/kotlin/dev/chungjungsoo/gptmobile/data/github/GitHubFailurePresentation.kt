package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitReview
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Closed presentation only. These descriptions grant no retry, time, tool or publication authority. */
internal object GitHubFailurePresentation {
    data class Explanation(val cause: String, val impact: String, val nextStep: String) {
        fun text(): String = "$cause $impact\n\n$nextStep"
    }

    fun explain(code: String, details: JsonObject?, authorityChanged: Boolean, uncertainOutcome: Boolean): Explanation {
        val gatewayGuidance = ExecutionRecoveryGuidance.gateway(code, details)
        if (uncertainOutcome || gatewayGuidance?.action == ExecutionRecoveryGuidance.Action.RECONCILE_ORIGINAL) {
            return Explanation(
                "An operation may already have reached the service, but its result is not confirmed.",
                "Repeating it could duplicate a change; uncertain writes must not be repeated.",
                if (authorityChanged) {
                    "Restore the selected connection's authorization, then inspect the operation's remote status and saved receipts before deciding whether any further action is needed."
                } else {
                    "Inspect the operation's remote status and saved receipts before deciding whether any further action is needed. Do not repeat the uncertain operation."
                }
            )
        }
        if (authorityChanged) {
            return Explanation(
                "The selected connection or its permissions no longer authorize this task.",
                "Work is paused until the current task scope and connection agree.",
                "Review the changed connection or permissions, then continue the saved task only with valid authorization for its original scope."
            )
        }
        val nextAction = (details?.get("next_action") as? JsonPrimitive)?.content
            ?: (details?.get("recovery_action") as? JsonPrimitive)?.content
        if (details?.get("stop_reason") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED") || nextAction == "AUTHORIZE_NEW_TIME_WINDOW") {
            return Explanation(
                "The task's accepted time window has expired.",
                "The remaining work needs a renewed time allowance.",
                "Extend the saved task's time window, then continue from its checkpoint with the completed findings retained."
            )
        }
        gatewayGuidance?.let {
            return Explanation(it.title + ".", "The saved task has not established its requested result.", it.explanation)
        }
        return when (code) {
            "GITHUB_CHECKPOINT_CAPACITY", "GITHUB_CHECKPOINT_IO", "GITHUB_CHECKPOINT_CORRUPT" -> Explanation(
                "The claim checkpoint could not be durably saved or read.",
                "The last confirmed checkpoint remains the recovery boundary. Unfinished findings are unverified.",
                "Inspect application storage and the saved checkpoint before continuing. Reconcile any uncertain writes without repeating them."
            )
            "CONTEXT_SUBJECT_INCOMPLETE" -> Explanation(
                "The requested saved conversation is not fully available for this analysis.",
                "An incomplete history cannot support a complete conversation-level conclusion.",
                "Restore the requested conversation and its missing history, then continue the analysis from the saved task."
            )
            "PROVIDER_WAIT_CHECKPOINT_CHANGED", "PROVIDER_WAIT_TASK_CHANGED", "PROVIDER_WAIT_INPUT_CHANGED", "PROVIDER_WAIT_PREFIX_CHANGED", "PROVIDER_WAIT_CHECKPOINT_INVALID", "RESEARCH_RECOVERY_ACTION_CHANGED", "WORKSPACE_EVIDENCE_CONFLICT" -> Explanation(
                "The saved recovery state does not match the task's current inputs or checkpoint.",
                "Automatic continuation is paused to avoid applying evidence to the wrong work.",
                "Review the saved checkpoint and the changed prerequisite. Continue the retained task only after its inputs and evidence are reconciled."
            )
            "PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", "REPLAY_EVIDENCE_REQUIRED", "REPLAY_EVIDENCE_NOT_DELIVERED" -> Explanation(
                "The saved evidence needed for the next step could not be verified or delivered.",
                "Earlier observations alone cannot establish the missing finding.",
                "Inspect the saved page or receipt identified in the failure details. Restore that exact authorized source or its pending delivery, then continue the unfinished step."
            )
            "CONTEXT_CAPACITY_EXCEEDED", "GITHUB_TOOL_CONTEXT_BUDGET", "UNDELIVERED_TOOL_RESULT_REPLAY_OVERFLOW", "REPLAY_CONTEXT_CAPACITY_EXCEEDED" -> Explanation(
                "The required instructions and evidence do not fit the current request's context capacity.",
                "The next step cannot proceed with all required evidence intact.",
                "Reduce optional context or select a supported larger context allowance, keeping the saved results and task authorization. Then continue the pending step."
            )
            "GITHUB_EXTRACTION_INPUT_LIMIT", "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID" -> Explanation(
                "The saved evidence could not be converted into valid findings within this extraction attempt's limits.",
                "The unfinished findings are not yet verified.",
                "Review the saved extraction batch and its input or schema limit. Correct that prerequisite before continuing the unfinished batch; retain completed repository reads."
            )
            "GITHUB_EXTRACTION_TIMEOUT", "GITHUB_EXTRACTION_UNAVAILABLE", "GITHUB_EXTRACTION_FAILED", "GITHUB_EXTRACTION_OUTPUT_LIMIT" -> Explanation(
                "The evidence-reading step stopped before it produced verified findings.",
                "The task remains incomplete even if earlier reads succeeded.",
                "Inspect the recorded extraction failure and continue only the unfinished batch when its recorded recovery conditions are satisfied. Keep completed reads and verified findings."
            )
            "INVALID_ARGUMENTS", "ARGUMENT_REPAIR_EXHAUSTED", "DISCOVERY_ARGUMENTS_INVALID" -> Explanation(
                "A tool request did not match the selected connection's accepted argument contract.",
                "That request cannot proceed unchanged.",
                "Correct the recorded selector or argument types within the existing authorized task scope, then continue from the rejected call."
            )
            "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE" -> Explanation(
                "This profile has no active GitHub executor for the requested work.",
                "The tool list alone cannot run repository operations.",
                "If preparation depends on a delegate, check that its selected model is loaded and its reviewer is available. Otherwise refresh the selected GitHub connection and check the profile’s tool settings."
            )
            "REQUIRED_TOOL_SCHEMA_UNAVAILABLE" -> Explanation(
                "The required GitHub operation is missing from this round’s tool definitions.",
                "The current request cannot use that operation.",
                "Refresh the selected connection’s tool catalog and check this profile’s enabled GitHub tools before continuing."
            )
            "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", "CATALOG_NO_GITHUB_CAPABILITIES" -> Explanation(
                "The selected connection cannot currently run a tool required by this task.",
                "The dependent work is blocked.",
                "Restore the required authorized capability on the selected connection, then continue the saved task from the missing step."
            )
            "PROVIDER_WAIT_REVIEW_REQUIRED" -> Explanation(
                "The provider wait needs review.",
                "Automatic continuation could not be confirmed.",
                ProviderWaitReview.guidance(null, (details?.get("provider_wait_no_wait_reason") as? JsonPrimitive)?.content)
            )
            "DNS_RESOLUTION_FAILED" -> Explanation(
                "DNS could not resolve the service address.",
                "A network connection alone cannot confirm that this host is reachable.",
                "Check the connection and the selected service address. Review any scheduled wait and the saved steps before continuing."
            )
            "CONNECTION_ABORTED" -> Explanation(
                "The response stream was interrupted.",
                "The service may have accepted the request even though the answer is incomplete.",
                "Check the saved output and operation receipts before continuing unfinished work. Do not repeat an unconfirmed request."
            )
            "GITHUB_PAGINATION_INCOMPLETE", "GITHUB_PAGINATION_STALLED" -> Explanation(
                "The repository listing stopped before coverage was verified.",
                "The observed entries cover only part of the requested comparison or listing.",
                "Check the pinned revisions and the last confirmed page. Use the saved continuation for that revision, or start a new comparison if the revision changed."
            )
            "OUTPUT_LIMIT", "OUTPUT_CONTINUATION_BUDGET_EXHAUSTED" -> Explanation(
                "The answer reached its length limit.",
                "The unfinished draft still needs verification.",
                "Ask for the remaining findings in a shorter answer or increase the model's output limit."
            )
            "OUTPUT_CONTINUATION_PENDING_TOOLS" -> Explanation(
                "The saved tool batch still has results that need reconciliation.",
                "A final answer cannot treat those operations as settled; uncertain writes must not be repeated.",
                "Match the pending calls to their saved receipts and remote outcomes, then continue from the reconciled checkpoint. Completed operations stay recorded."
            )
            "GITHUB_EVIDENCE_REQUIRED", "GITHUB_EVIDENCE_INCOMPLETE", "GITHUB_TASK_INCOMPLETE" -> Explanation(
                "The retained evidence does not yet prove every requested result.",
                "The task's unfinished requirements remain open.",
                "Continue with the first unverified requirement using the saved findings. Read or verify its missing proof before marking it complete."
            )
            else -> Explanation(
                "The GitHub task stopped before a verified final result was available.",
                "The available status does not establish a more specific cause.",
                "Open the failure details to identify the blocked step and its recovery conditions. Continue from the last confirmed checkpoint if one is available. Reconcile completed actions; uncertain writes must not be repeated."
            )
        }
    }
}
