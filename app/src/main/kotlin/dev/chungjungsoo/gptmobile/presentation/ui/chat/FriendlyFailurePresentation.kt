package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.authorshipOrigin
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage
import dev.chungjungsoo.gptmobile.util.stripAssistantErrorNote

/** Only fixed, user-facing strings may cross the failure presentation boundary. */
internal fun friendlyFailureMessage(detail: String?): String {
    val text = detail.orEmpty().take(8192).lowercase()
    return when {
        listOf("network_disconnected", "no internet", "not connected to the internet", "unknownhostexception", "unable to resolve host", "network is unreachable", "failed to connect", "connection refused", "connection reset", "dns_resolution_failed").any(text::contains) ->
            "No internet connection. Check your connection and try again."
        listOf("timed out", "timeout", "deadline exceeded").any(text::contains) ->
            "The request took too long. Please try again."
        listOf("rate_limit", "rate limit", "too many requests", "429").any(text::contains) ->
            "The AI service is busy. Please try again later."
        listOf("authentication", "unauthorized", "invalid api key", "401", "403", "access forbidden").any(text::contains) ->
            "Check your AI service connection in Settings."
        listOf("billing_unavailable", "insufficient credits", "payment required", "402").any(text::contains) ->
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
