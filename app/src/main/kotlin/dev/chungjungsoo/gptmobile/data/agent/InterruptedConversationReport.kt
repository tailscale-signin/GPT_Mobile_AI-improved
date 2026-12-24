package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.conversation.AnswerProjection
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation
import dev.chungjungsoo.gptmobile.data.preview.PreviewNotes
import kotlinx.coroutines.CancellationException

/** Only public progress and recorded tool sequence numbers may appear in an interrupted answer. */
internal fun interruptedConversationReport(timeline: List<AssistantTimelineItem>): String {
    var progress: String? = null
    var latestSequence: Long? = null
    for (item in timeline) {
        if (item.type != AssistantTimelineItemType.NOTICE ||
            !(item.progressCheckpoint || item.statusSummary) ||
            // The opening says what was asked, not what was reached.
            item.progressId == PreviewNotes.OPENING_ID ||
            item.delegationInvocationId != null ||
            item.delegationProfile != null ||
            item.delegatedTool ||
            item.delegationRemote ||
            item.toolSequence != null ||
            item.toolMetrics != null ||
            item.recalledFacts.isNotEmpty() ||
            item.personalData.isNotEmpty()
        ) {
            continue
        }
        // A live counter can advance in its original slot. Preserve the last
        // legacy notice only when no usable sequenced update exists.
        val sequence = item.progressSequence
        if (latestSequence != null && (sequence == null || sequence <= latestSequence)) continue
        val text = AnswerProjection.text(item.content).trim()
        if (text.isBlank() ||
            text.startsWith("Context:", true) ||
            text.startsWith("Context estimate:", true) ||
            text.startsWith("[telemetry]", true) ||
            GitHubProgressPresentation.isPresentationChrome(text)
        ) {
            continue
        }
        latestSequence = sequence
        progress = text.take(1200).dropLastWhile(Char::isHighSurrogate)
    }
    val operations = timeline.asSequence().filter { it.type == AssistantTimelineItemType.TOOL }.mapNotNull { it.toolSequence }.distinct().count()
    return buildString {
        append("Work was interrupted before a final answer was saved.")
        if (progress != null) append("\n\nLast saved update\n").append(progress)
        if (operations > 0) append("\n\nThe activity history contains ").append(operations).append(if (operations == 1) " tool entry." else " tool entries.")
    }
}

/** Optional summaries must not block the remaining startup reconciliation. */
internal suspend fun restoreInterruptedSummaries(
    candidates: suspend () -> List<String>,
    restore: suspend (String) -> Boolean,
    onFailure: () -> Unit
) {
    val runIds = try {
        candidates()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        onFailure()
        return
    }
    for (runId in runIds) {
        try {
            restore(runId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onFailure()
        }
    }
}
