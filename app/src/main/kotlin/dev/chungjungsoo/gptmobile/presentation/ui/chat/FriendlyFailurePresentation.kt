package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.authorshipOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage
import dev.chungjungsoo.gptmobile.util.stripAssistantErrorNote

// Commit hashes, receipt IDs and URLs contain these digits. Only a standalone status counts.
private val signInStatus = Regex("(?<![\\w-])40[13](?![\\w-])")
private val allowanceStatus = Regex("(?<![\\w-])402(?![\\w-])")
private val requestSizeStatus = Regex("(?<![\\w-])(?:http |status[ =:]{1,2})413(?![\\w-])")
private val rateLimitStatus = Regex("(?<![\\w-])429(?![\\w-])")

/** A paused or partly finished GitHub task keeps its checkpoint, so it must not read as a failed request. */
private fun savedTaskMessage(text: String): String? = when {
    listOf("dispatch_outcome_unknown", "tool_outcome_unknown", "remote_outcome_unknown", "reconciliation_required").any(text::contains) ->
        "A previous action may have gone through. Check its status before repeating it."
    listOf("github_task_source_mismatch", "github_task_source_required", "github_task_source_schema_required").any(text::contains) ->
        "GitHub could not confirm the selected pull request revision. Review the selected branch and refresh the pull request."
    "output_continuation_budget_exhausted" in text ->
        "The answer reached its length limit. Review the saved progress and ask for the remaining findings."
    "output_continuation_no_progress" in text ->
        "The answer stopped making progress. Review the saved results and ask for the part you still need."
    listOf("github_choice_pending", "waiting_for_approval").any(text::contains) ->
        "Waiting for your choice. Progress is saved, so pick an option to continue."
    listOf("github_circuit_open", "github_transport_wait", "github_secondary_rate_limited", "github_primary_rate_limited").any(text::contains) ->
        "GitHub is limiting requests. Progress is saved. Continue in a few minutes."
    listOf("github_pr_head_changed", "evidence_revision_mismatch").any(text::contains) ->
        "The pull request changed during the check. Continue to refresh the affected results."
    "tool_budget_exhausted" in text ->
        "This task used all of its allowed steps. Progress is saved."
    listOf("github_task_incomplete", "github_evidence_required", "github_evidence_missing", "replay_evidence_required").any(text::contains) ->
        "Some checks are still unfinished. Verified findings are saved. Continue to finish the rest."
    else -> null
}

/** Only fixed, user-facing strings may cross the failure presentation boundary. */
internal fun friendlyFailureMessage(detail: String?): String {
    val text = detail.orEmpty().take(8192).lowercase()
    savedTaskMessage(text)?.let { return it }
    return when {
        // A provider can attach a rate-limit code to a request that never fits. Waiting does not help there.
        requestSizeStatus.containsMatchIn(text) || listOf("payload_size", "request is larger than the provider accepts", "request entity too large").any(text::contains) ->
            "This request is too long for this AI profile. Shorten it, start a new chat or choose another profile."
        listOf("endpoint_retired", "endpoint has been retired", "retired this model", "model_not_found", "model_unavailable", "did not find this model", "selected_model_not_available").any(text::contains) ->
            "This AI model is no longer available. Choose another model or AI profile."
        listOf("insufficient_quota", "insufficient api quota", "provider_quota").any(text::contains) ->
            "This AI profile has no allowance left. Choose another AI profile to continue."
        listOf("java heap", "heap capacity", "local_memory_resume").any(text::contains) ->
            "The phone is low on memory. Your work is saved. Continue when you are ready."
        listOf("reasoning_budget_exhausted", "output_limit", "reached its output limit").any(text::contains) ->
            "The answer reached its length limit. Continue from the saved progress."
        listOf("network_disconnected", "no internet", "not connected to the internet", "unknownhostexception", "unable to resolve host", "network is unreachable", "failed to connect", "connection refused", "connection reset", "dns_resolution_failed").any(text::contains) ->
            "No internet connection. Check your connection and try again."
        listOf("timed out", "timeout", "deadline exceeded").any(text::contains) ->
            "The request took too long. Please try again."
        listOf("rate_limit", "rate limit", "too many requests").any(text::contains) || rateLimitStatus.containsMatchIn(text) ->
            "The AI service is busy. Please try again later."
        listOf("authentication", "unauthorized", "invalid api key", "access forbidden").any(text::contains) || signInStatus.containsMatchIn(text) ->
            "Check your AI service connection in Settings."
        listOf("billing_unavailable", "insufficient credits", "payment required").any(text::contains) || allowanceStatus.containsMatchIn(text) ->
            "Check your AI service allowance in Settings."
        listOf("out of memory", "not enough memory", "local_memory", "memory pressure").any(text::contains) ->
            "There is not enough available memory. Please try again later."
        else -> "Unable to complete the request. Please try again."
    }
}

/** Preserve authored answer text when an older saved message has a failure appended. */
internal fun friendlyLegacyResponse(text: String): String {
    if (isAssistantErrorMessage(text)) return friendlyFailureMessage(text.removePrefix("Error: "))
    val answer = stripAssistantErrorNote(text)
    if (answer == text) return text
    val detail = text.substring(answer.length)
    return answer + "\n\n" + friendlyFailureMessage(detail)
}

internal fun assistantTextForDisplay(item: AssistantTimelineItem, debugMode: Boolean): String {
    if (debugMode) return item.content
    val origin = item.authorshipOrigin()
    if (origin == OutputOrigin.SYSTEM_ERROR) return friendlyFailureMessage(item.content)
    val workNotice = item.content.contains("blocked", ignoreCase = true) || item.content.contains("workload", ignoreCase = true)
    if (origin == OutputOrigin.PROGRESS_NOTICE && workNotice) {
        return ""
    }
    if (item.type != AssistantTimelineItemType.TEXT) return item.content
    // Explicit model output may legitimately begin with "Error:" or discuss failures.
    if (origin == OutputOrigin.MODEL_TEXT || origin == OutputOrigin.APPLICATION_REPORT) {
        val answer = stripAssistantErrorNote(item.content)
        return if (answer == item.content) item.content else answer + "\n\n" + friendlyFailureMessage(item.content.substring(answer.length))
    }
    return friendlyLegacyResponse(item.content)
}
