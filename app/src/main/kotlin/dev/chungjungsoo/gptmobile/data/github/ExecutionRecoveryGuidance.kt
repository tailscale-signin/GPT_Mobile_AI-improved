package dev.chungjungsoo.gptmobile.data.github

/** Shared phone/Gateway presentation. Advice is not authority to replay an operation. */
internal data class ExecutionRecoveryGuidance(val title: String, val explanation: String, val action: Action) {
    enum class Action { SETTINGS, REVIEW_BASELINE, INSPECT_CHECKPOINT, RECONCILE_ORIGINAL }

    companion object {
        fun from(code: String?, detail: String = ""): ExecutionRecoveryGuidance? {
            val known = setOf("CONTINUATION_CONTEXT_CAPACITY", "CONTEXT_CAPACITY_EXCEEDED", "GITHUB_TOOL_CONTEXT_BUDGET", "REPLAY_EVIDENCE_REQUIRED", "SAVED_PAGE_DELIVERY_MISMATCH", "SAVED_PAGE_BODY_UNAVAILABLE", "SAVED_PAGE_EXCEEDS_ALLOWANCE", "GITHUB_SAVED_PAGE_BODY_MISMATCH", "SAVED_PAGE_BODY_MISMATCH", "GITHUB_SAVED_PAGE_INCOMPLETE", "GITHUB_NO_PROGRESS", "OUTPUT_CONTINUATION_NO_PROGRESS", "REVIEW_INPUT_REQUIRED", "BASELINE_REQUIRED", "GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "UNKNOWN_WRITE_RESULT", "EXECUTION_OPERATION_UNKNOWN_OUTCOME", "GATEWAY_ADMISSION_UNCONFIRMED")
            // A different typed failure wins over incidental codes quoted in its message.
            if (code != null && code !in known && !code.startsWith("GATEWAY_REQUIRED_") && code !in setOf("INCOMPATIBLE_CONFIGURATION", "EVIDENCE_REQUIRED", "TASK_INCOMPLETE", "INCOMPLETE", "UNKNOWN")) return null
            val value = code?.takeIf { it in known || it.startsWith("GATEWAY_REQUIRED_") }
                ?: Regex("\\b(?:${known.joinToString("|")}|GATEWAY_REQUIRED_[A-Z_]+)\\b").find(detail)?.value ?: return null
            return when {
                value.startsWith("GATEWAY_REQUIRED_") -> ExecutionRecoveryGuidance("Required Gateway unavailable", "Review the saved Gateway route and connection settings. No client fallback is permitted; restore the original selection before starting new work.", Action.SETTINGS)
                value in setOf("CONTINUATION_CONTEXT_CAPACITY", "CONTEXT_CAPACITY_EXCEEDED", "GITHUB_TOOL_CONTEXT_BUDGET") -> ExecutionRecoveryGuidance("Context capacity needs attention", "The required task and protocol do not fit this model's admitted context. Review the selected model's context settings; retained work and exact pending operations remain saved.", Action.SETTINGS)
                value in setOf("REVIEW_INPUT_REQUIRED", "BASELINE_REQUIRED") -> ExecutionRecoveryGuidance("Choose the comparison baseline", "Select the intended PR or send Baseline: <commit, tag or branch>. The selected main branch cannot be compared with itself.", Action.REVIEW_BASELINE)
                value in setOf("GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED", "UNKNOWN_WRITE_RESULT", "EXECUTION_OPERATION_UNKNOWN_OUTCOME", "GATEWAY_ADMISSION_UNCONFIRMED") -> ExecutionRecoveryGuidance("Reconcile the original operation", "Inspect the retained operation receipt and reconcile the remote result before retrying a write. Keep the original request and route identity.", Action.RECONCILE_ORIGINAL)
                value.contains("SAVED_PAGE") || value == "REPLAY_EVIDENCE_REQUIRED" -> ExecutionRecoveryGuidance("Restore the saved evidence page", "The saved page body must match its receipt before execution continues. Inspect the checkpoint; do not replace it with a summary or repeat an uncertain operation.", Action.INSPECT_CHECKPOINT)
                else -> ExecutionRecoveryGuidance("Review the unfinished checkpoint", "The task stopped making evidence progress. Inspect its outstanding requirement and retained receipts before continuing; completed operations remain saved.", Action.INSPECT_CHECKPOINT)
            }
        }
    }
}
