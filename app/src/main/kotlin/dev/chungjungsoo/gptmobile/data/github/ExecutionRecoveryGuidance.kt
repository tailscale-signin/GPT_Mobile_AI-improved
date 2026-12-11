package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Shared phone/Gateway presentation. Advice is not authority to replay an operation. */
internal data class ExecutionRecoveryGuidance(val title: String, val explanation: String, val action: Action) {
    enum class Action { SETTINGS, REVIEW_BASELINE, INSPECT_CHECKPOINT, RECONCILE_ORIGINAL }

    companion object {
        fun from(code: String?, detail: String = "", failureDetails: JsonObject? = null): ExecutionRecoveryGuidance? {
            gateway(code, failureDetails)?.let { return it }
            val known = setOf("CONTINUATION_CONTEXT_CAPACITY", "CONTEXT_CAPACITY_EXCEEDED", "GITHUB_TOOL_CONTEXT_BUDGET", "REPLAY_EVIDENCE_REQUIRED", "SAVED_PAGE_DELIVERY_MISMATCH", "SAVED_PAGE_BODY_UNAVAILABLE", "SAVED_PAGE_EXCEEDS_ALLOWANCE", "GITHUB_SAVED_PAGE_BODY_MISMATCH", "SAVED_PAGE_BODY_MISMATCH", "GITHUB_SAVED_PAGE_INCOMPLETE", "GITHUB_NO_PROGRESS", "OUTPUT_CONTINUATION_NO_PROGRESS", "REVIEW_INPUT_REQUIRED", "BASELINE_REQUIRED") + GitHubCausalFailure.uncertainOutcomeCodes + GatewayEngineeringPrerequisites.taskCodes
            // A different typed failure wins over incidental codes quoted in its message.
            if (code != null && code !in known && !code.startsWith("GATEWAY_REQUIRED_") && code !in setOf("INCOMPATIBLE_CONFIGURATION", "EVIDENCE_REQUIRED", "TASK_INCOMPLETE", "INCOMPLETE", "UNKNOWN")) return null
            val value = code?.takeIf { it in known || it.startsWith("GATEWAY_REQUIRED_") }
                ?: Regex("\\b(?:${known.joinToString("|")}|GATEWAY_REQUIRED_[A-Z_]+)\\b").find(detail)?.value ?: return null
            gateway(value, null)?.let { return it }
            return when {
                value.startsWith("GATEWAY_REQUIRED_") -> ExecutionRecoveryGuidance("Required Gateway unavailable", "Review the saved Gateway route and connection settings. No client fallback is permitted; restore the original selection before starting new work.", Action.SETTINGS)
                value in setOf("CONTINUATION_CONTEXT_CAPACITY", "CONTEXT_CAPACITY_EXCEEDED", "GITHUB_TOOL_CONTEXT_BUDGET") -> ExecutionRecoveryGuidance("Context capacity needs attention", "The required task and protocol do not fit this model's admitted context. Review the selected model's context settings; retained work and exact pending operations remain saved.", Action.SETTINGS)
                value in setOf("REVIEW_INPUT_REQUIRED", "BASELINE_REQUIRED") -> ExecutionRecoveryGuidance("Choose the comparison baseline", "Select the intended PR or send Baseline: <commit, tag or branch>. The selected main branch cannot be compared with itself.", Action.REVIEW_BASELINE)
                value.contains("SAVED_PAGE") || value == "REPLAY_EVIDENCE_REQUIRED" -> ExecutionRecoveryGuidance("Restore the saved evidence page", "The saved page body must match its receipt before execution continues. Inspect the checkpoint; do not replace it with a summary or repeat an uncertain operation.", Action.INSPECT_CHECKPOINT)
                else -> ExecutionRecoveryGuidance("Review the unfinished checkpoint", "The task stopped making evidence progress. Inspect its outstanding requirement and retained receipts before continuing; completed operations remain saved.", Action.INSPECT_CHECKPOINT)
            }
        }

        /** Only closed failure fields may select recovery advice for an accepted Gateway job. */
        fun gateway(code: String?, details: JsonObject?): ExecutionRecoveryGuidance? {
            val raw = details?.get("failure_classification")
            if (code in GitHubCausalFailure.uncertainOutcomeCodes || details?.get("requires_reconciliation") == JsonPrimitive(true) || (raw as? JsonObject)?.get("requires_reconciliation") == JsonPrimitive(true)) {
                return ExecutionRecoveryGuidance("Reconcile the original operation", "Inspect the retained operation receipt and reconcile the remote result before retrying a write. Keep the original request and route identity.", Action.RECONCILE_ORIGINAL)
            }
            val classification = GitHubCausalFailure.gatewayClassification(raw as? JsonObject)
            when (GatewayEngineeringPrerequisites.taskRecoveryAction(code)) {
                "REVIEW_NEXT_STRATEGY" -> return ExecutionRecoveryGuidance("Review the stalled engineering task", "The saved job stopped because repeated actions added no source, test or execution evidence. Review its outstanding requirement and choose a different authorized strategy within the original task's limits. Keep completed work and the selected model and route; this pause grants no automatic retry.", Action.INSPECT_CHECKPOINT)
                "RESTORE_DURABLE_STORAGE" -> return storage()
            }
            if (raw == null) return null
            return when ((classification?.get("category") as? JsonPrimitive)?.content) {
                "DURABLE_STORAGE" -> storage()
                "AUTHENTICATION", "AUTHORIZATION" -> ExecutionRecoveryGuidance("Restore the original task's authority", "Review the selected account, connection and repository permissions. Inspect the original saved job after restoring its authority; do not submit a replacement or switch accounts automatically.", Action.SETTINGS)
                "PROVIDER_CREDITS" -> ExecutionRecoveryGuidance("Restore provider capacity", "Review credits on the originally selected provider account. Keep the saved task and its remaining time and retry limits; restored credits alone do not authorize replay.", Action.SETTINGS)
                "MODEL_READINESS", "INFERENCE_TRANSPORT", "INFERENCE_ADMISSION" -> ExecutionRecoveryGuidance("Restore the selected inference route", "Check the originally selected model, backend and admitted context capacity. Keep verified findings and the saved job; changing the model or route requires the task's existing authorization policy.", Action.SETTINGS)
                "HOST_LIFECYCLE" -> ExecutionRecoveryGuidance("Inspect the restored Gateway job", "Reconnect to the original saved job and reconcile its last durable stage. Preserve completed operations, the selected route and all accepted time and retry limits before continuing.", Action.INSPECT_CHECKPOINT)
                "PROVIDER_QUOTA", "TRANSPORT" -> ExecutionRecoveryGuidance("Review the saved stage's recovery conditions", "Restore the original connection or wait for its recorded provider capacity deadline, then inspect the saved job. Only its existing retry budget and scheduler may continue the original stage; this diagnosis does not grant another request.", Action.INSPECT_CHECKPOINT)
                "EXECUTION_INTERRUPTED" -> ExecutionRecoveryGuidance("Review cancellation and task limits", "Inspect the original job's cancellation state and accepted time and retry limits. Keep its confirmed work; a recorded interruption cannot reopen canceled or exhausted work.", Action.INSPECT_CHECKPOINT)
                "EXECUTION_CONTRACT", "INPUT_CONTRACT" -> ExecutionRecoveryGuidance("Review the rejected engineering stage", "Inspect the original task's bound execution contract and rejected inputs. Correct the recorded prerequisite within its authorized scope before continuing from the retained checkpoint.", Action.INSPECT_CHECKPOINT)
                else -> ExecutionRecoveryGuidance("Inspect the retained Gateway failure", "Review the original job's saved evidence and supported recovery conditions. An unrecognized or incomplete diagnosis cannot authorize retry, reset the task's limits or establish completion.", Action.INSPECT_CHECKPOINT)
            }
        }

        private fun storage() = ExecutionRecoveryGuidance("Restore Gateway storage", "Restore writable durable storage on the original Gateway, then inspect the saved job and verify its retained checkpoint before continuing. Keep completed work and all accepted task limits; do not start a replacement job or repeat uncertain writes.", Action.SETTINGS)
    }
}
