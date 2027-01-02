package dev.chungjungsoo.gptmobile.data.agent

/** Guidance for the next model round. Never grants authority or schedules a dispatch. */
internal object IntelligenceRecovery {
    /** Suggestions for saved failures only. Explicit provider controls always win. */
    fun reviewAction(code: String?, rejectedTool: Boolean = false): String? = when (code) {
        "REASONING_BUDGET_EXHAUSTED", "OUTPUT_LIMIT" -> "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST"
        "SELECTED_MODEL_NOT_AVAILABLE", "SOURCE_PAYMENT_REQUIRED", "LOCAL_INITIALIZATION_FAILED",
        "GATEWAY_CAPABILITY_UNAVAILABLE" -> "RETRY_AFTER_CONFIGURATION_CHANGE"
        "PROVIDER_PAYLOAD_ERROR" -> if (rejectedTool) "REFRESH_TOOL_CATALOG" else "REPLAN_REQUEST_BUDGET"
        "TOOL_CHOICE_MISMATCH", "tool_use_failed" -> "REFRESH_TOOL_CATALOG"
        "GITHUB_TASK_INCOMPLETE", "CHAT_FAILED" -> "INSPECT_VERIFICATION_FAILURE"
        "GITHUB_VALIDATION_FAILED", "GITHUB_TASK_SOURCE_MISMATCH", "GITHUB_PAGINATION_INCOMPLETE" -> "REVIEW_APPLICATION_EVIDENCE"
        "DISPATCH_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED" -> "RECONCILE_TOOL_RECEIPTS"
        "AUTH_REQUIRED", "PERMISSION_DENIED", "GITHUB_FORBIDDEN_UNKNOWN", "SOURCE_ACCESS_BLOCKED" -> "RESTORE_AUTHORIZED_CONFIGURATION"
        "INVALID_ARGUMENTS", "TOOL_UNAVAILABLE" -> "REFRESH_TOOL_CATALOG"
        "NETWORK_TIMEOUT", "SOURCE_UNAVAILABLE", "DNS_RESOLUTION_FAILED", "TLS_FAILURE", "READ_DEADLINE", "PARSING_ERROR", "TOOL_FAILURE" -> "INSPECT_SAVED_PROVIDER_ATTEMPT"
        "ANSWER_REQUEST_UNSATISFIED", "RESEARCH_PARTIAL", "GITHUB_EVIDENCE_REQUIRED" -> "REVIEW_APPLICATION_EVIDENCE"
        else -> null
    }

    fun declinedLookup(tool: String, payload: kotlinx.serialization.json.JsonElement): Boolean {
        val root = payload as? kotlinx.serialization.json.JsonObject ?: return false
        val record = root[tool] as? kotlinx.serialization.json.JsonObject ?: return false
        val answer = record["answer"] ?: return false
        val evidence = record["evidence"] ?: return false
        val emptyAnswer = answer == kotlinx.serialization.json.JsonNull ||
            (answer is kotlinx.serialization.json.JsonPrimitive && answer.isString && answer.content.isBlank())
        val emptyEvidence = evidence == kotlinx.serialization.json.JsonNull ||
            (evidence is kotlinx.serialization.json.JsonArray && evidence.isEmpty())
        val hasRefusalReason = (record["refusal_reason"] as? kotlinx.serialization.json.JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true
        return emptyAnswer && emptyEvidence && hasRefusalReason
    }

    fun guidance(code: String, uncertain: Boolean, readOnly: Boolean): String? {
        if (uncertain || code in setOf("DISPATCH_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED")) {
            return "Reconcile the original receipt before continuing. Do not repeat the operation."
        }
        return when (code) {
            "AUTH_REQUIRED", "PERMISSION_DENIED", "GITHUB_FORBIDDEN_UNKNOWN" ->
                "Stop this operation. Keep verified results and identify the missing access. Never solicit secrets or bypass permissions."
            "GITHUB_TASK_SOURCE_MISMATCH", "GITHUB_VALIDATION_FAILED" ->
                "Keep the selected repository and revision. Verify the exact path and operation against its contract. Do not substitute another branch."
            "GITHUB_PAGINATION_INCOMPLETE" ->
                "Keep the verified pages. Use only the returned continuation for the same revision. Report incomplete coverage until the final page is verified."
            "INVALID_ARGUMENTS" -> if (readOnly) {
                "Check the advertised schema and correct only rejected fields. Preserve the selected target and revision. Never repeat unchanged arguments."
            } else {
                null
            }
            "TOOL_CHOICE_MISMATCH", "tool_use_failed" ->
                "Inspect the saved tool choice and the advertised argument schema. Reconcile prior dispatches before considering a corrected call."
            "TOOL_UNAVAILABLE" ->
                "Use only advertised capabilities. Discovery is not evidence. Answer supported parts now if no authorized alternative remains."
            "SOURCE_PAYMENT_REQUIRED", "SOURCE_UNAVAILABLE", "SOURCE_ACCESS_BLOCKED", "TLS_FAILURE", "DNS_RESOLUTION_FAILED", "READ_DEADLINE", "NETWORK_TIMEOUT",
            "PARSING_ERROR", "READER_FAILED", "OUTPUT_LIMIT", "TOOL_FAILURE" -> when {
                !readOnly -> "Keep successful results. Inspect the original operation before any repeat and report what remains unverified."
                code == "OUTPUT_LIMIT" -> "Use the saved result handle or a smaller page if available. Do not rerun the full query. Mark unread portions explicitly."
                code == "READ_DEADLINE" -> "Keep the available preview. Stop this expired read and preserve the remaining answer time."
                code == "READER_FAILED" -> "Keep verified pages and mark the unread range. Use a supported representation or another permitted source."
                code == "PARSING_ERROR" -> "Keep readable excerpts. Use a supported representation or another authorized source. Do not infer missing fields."
                else -> "Keep useful evidence. Use a different authorized read if available, otherwise report the missing evidence."
            }
            else -> null
        }
    }
}
