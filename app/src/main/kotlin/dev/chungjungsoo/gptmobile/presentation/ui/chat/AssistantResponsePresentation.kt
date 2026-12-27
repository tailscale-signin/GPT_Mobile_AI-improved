package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownFrame
import dev.chungjungsoo.gptmobile.data.agent.CombinedMarkdownPaging
import dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord
import dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection
import dev.chungjungsoo.gptmobile.data.model.VisualFenceAdapter

/** Rendering has a smaller work budget than durable inline storage. No answer bytes are discarded. */
internal const val INLINE_RESPONSE_RENDER_CHARACTERS = 4096

/** Ordinary UI pages are smaller than durable storage pages. A validated visual may occupy its own page. */
internal const val ASSISTANT_RENDER_PAGE_CHARACTERS = 2048

internal fun requiresPagedAssistantResponse(characters: Int): Boolean = characters > INLINE_RESPONSE_RENDER_CHARACTERS

/** Keep a validated visual whole across display pages. Source offsets and durable pages are unchanged. */
internal fun inlineAssistantFrames(text: String): List<CombinedMarkdownFrame> {
    val pages = CombinedMarkdownPaging.frames(text, ASSISTANT_RENDER_PAGE_CHARACTERS).toList()
    if (pages.size < 2) return pages
    // ChatMarkdown can also receive a single JSON object without Markdown delimiters.
    if (text.length <= 32768 + 256 && text.firstOrNull { !it.isWhitespace() } == '{') {
        val payload = text.trim()
        if (payload.length in 2..32768 && payload.endsWith('}') && VisualFenceAdapter.standalone(payload) != null) {
            return listOf(CombinedMarkdownFrame(0, text.length))
        }
    }
    val visuals = (AnswerDatasetProjection.visualRanges(text) + LegacyImageProjection.ranges(text)).sortedBy { it.first }
    if (visuals.isEmpty()) return pages
    return buildList {
        val remaining = pages.iterator()
        var page = remaining.next()
        for (visual in visuals) {
            val end = visual.last + 1
            // Bound the framing overhead too, even for excessively long Markdown delimiters.
            if (end - visual.first > 32768 + 256) continue
            while (page.end <= visual.first) {
                if (page.start < page.end) add(page)
                page = remaining.next()
            }
            if (end <= page.end) continue
            if (page.start < visual.first) add(page.copy(end = visual.first, closingFence = ""))
            add(CombinedMarkdownFrame(visual.first, end))
            while (page.end < end) page = remaining.next()
            page = page.copy(start = end, openingFence = "", tableHeader = "")
        }
        if (page.start < page.end) add(page)
        remaining.forEach { add(it) }
    }
}

/** The terminal record remains usable when the timeline notice was not restored yet. */
internal fun visibleResponseFailure(timelineFailure: String?, terminalFailure: String?, runStatus: String?): String? {
    if (runStatus == "COMPLETED") return null
    if (runStatus == "CANCELED" && terminalFailure.isNullOrBlank()) return null
    return timelineFailure?.takeIf(String::isNotBlank) ?: terminalFailure?.takeIf(String::isNotBlank)
        ?: "Generation was interrupted. Your request, partial response and completed tool operations are saved. Resume restores this task with its original profile.".takeIf { runStatus == "INTERRUPTED" }
}

/** Presentation only. Resume still reconciles saved requests and validates current permissions. */
internal fun showsInterruptedResponseControls(runStatus: String?, failure: ProfileFailureRecord?): Boolean =
    runStatus == "INTERRUPTED" ||
        runStatus in setOf("FAILED", "PARTIAL", "EVIDENCE_MISSING", "BLOCKED") &&
        failure?.category in setOf(
            "CONNECTION", "CONNECTION_ABORTED", "NETWORK_DISCONNECTED", "DNS_RESOLUTION_FAILED",
            "TIMEOUT", "NETWORK_TIMEOUT", "TRANSPORT_EOF", "UPSTREAM_UNAVAILABLE", "STREAM_DEGRADED",
            "APP_EXECUTION", "RATE_LIMIT", "GATEWAY_OUTCOME_UNKNOWN", "TOOL_OUTCOME_UNKNOWN"
        )
