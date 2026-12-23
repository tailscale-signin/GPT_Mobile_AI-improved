package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation

private val summaryWhitespace = Regex("\\s+")
private val legacyActivitySummary = Regex("^I have (?:completed [0-9]+ repository operations\\.|received the request; no repository operation has completed yet\\.) ")

/** Only explicitly public prose can replace a generic activity summary, including retained messages. */
internal fun gitHubPublicSummary(timeline: List<AssistantTimelineItem>): AssistantTimelineItem? =
    timeline.asReversed().asSequence().filter { it.modelAuthored }.mapNotNull(::publicActivityCheckpoint).firstOrNull()

/** The transcript, headline and animated accent all use the same public event boundary. */
private fun publicActivityCheckpoint(item: AssistantTimelineItem): AssistantTimelineItem? {
    if (item.type != AssistantTimelineItemType.NOTICE ||
        !item.progressCheckpoint ||
        item.content.isBlank() ||
        GitHubProgressPresentation.isPresentationChrome(item.content) ||
        item.delegationInvocationId != null ||
        item.delegationProfile != null ||
        item.delegationRemote ||
        item.delegatedTool ||
        item.toolSequence != null ||
        item.toolMetrics != null ||
        item.recalledFacts.isNotEmpty() ||
        isContextDiagnostic(item.content)
    ) {
        return null
    }
    if (!item.modelAuthored) return item
    val text = dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.text(item.content)
    return item.copy(content = text, statusSummary = true).takeIf {
        text.isNotBlank() && !isContextDiagnostic(text) && !GitHubProgressPresentation.isPresentationChrome(text)
    }
}

private fun legacyActivitySummary(text: String): Boolean {
    val normalized = text.replace(summaryWhitespace, " ").trim()
    return legacyActivitySummary.containsMatchIn(normalized) &&
        normalized.contains("Next, I will ") &&
        normalized.endsWith("Any remaining checks or blocked operations stay visible until their results can be verified.")
}

internal data class GitHubResponsePresentation(val text: String, val timeline: List<AssistantTimelineItem>, val progressOnly: Boolean = false)

/** Reuse retained public prose in the normal answer renderer, without certifying it as a final answer. */
internal fun gitHubResponsePresentation(text: String, timeline: List<AssistantTimelineItem>, awaitingDelivery: Boolean = false): GitHubResponsePresentation {
    if (awaitingDelivery) {
        val segments = timeline.filter { it.type == AssistantTimelineItemType.TEXT && it.content.isNotEmpty() }
        // Only publish the committed primary stream. Older unbound text and private handoffs wait for delivery.
        val visible = segments.isNotEmpty() &&
            segments.all {
                it.outputLineage?.origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT &&
                    !it.outputLineage.invocationId.isNullOrBlank() &&
                    !it.progressCheckpoint &&
                    !it.statusSummary &&
                    it.delegationInvocationId == null &&
                    it.delegationProfile == null &&
                    !it.delegatedTool &&
                    !it.delegationRemote &&
                    it.toolSequence == null &&
                    it.toolMetrics == null &&
                    it.recalledFacts.isEmpty()
            } &&
            segments.joinToString("") { it.content } == text &&
            dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.text(text) == text
        return if (visible) GitHubResponsePresentation(text, timeline) else GitHubResponsePresentation("", timeline.filterNot { it.type == AssistantTimelineItemType.TEXT })
    }
    val unchanged = GitHubResponsePresentation(text, timeline)
    val summary = gitHubPublicSummary(timeline) ?: return unchanged
    fun generated(value: String): Boolean {
        val normalized = value.replace(summaryWhitespace, " ").trim()
        if (timeline.any { it.statusSummary && !it.modelAuthored && it.content.replace(summaryWhitespace, " ").trim() == normalized }) return true
        // Older messages sometimes saved this exact ticker template as response
        // text. Do not suppress arbitrary prose merely because it sounds vague.
        return legacyActivitySummary(normalized)
    }
    if (dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.hasAnswer(text) && !generated(text)) return unchanged
    if (timeline.any { it.type == AssistantTimelineItemType.TEXT && dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection.hasAnswer(it.content) && !generated(it.content) }) return unchanged
    return GitHubResponsePresentation(
        summary.content,
        timeline.filterNot { it.type == AssistantTimelineItemType.TEXT } +
            summary.copy(type = AssistantTimelineItemType.TEXT, progressCheckpoint = false, statusSummary = false),
        progressOnly = true
    )
}
