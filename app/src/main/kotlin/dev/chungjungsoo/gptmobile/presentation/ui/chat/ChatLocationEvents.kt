package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveCombinedSources
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected

/** Keep candidate tool provenance visible after a combined answer replaces its lead response. */
internal fun toolEventsForResponse(
    selected: MessageV2?,
    responses: List<MessageV2>,
    combined: Boolean,
    activeProfileUids: Set<String>,
    eventsByRun: Map<String, List<ToolEvent>>
): List<ToolEvent> {
    if (selected == null) return emptyList()
    if (!combined) return eventsByRun[selected.effectiveRunId()].orEmpty()

    val runIds = mutableSetOf<String>()
    selected.effectiveRunId()?.let(runIds::add)
    val sources = selected.effectiveCombinedSources()
    if (sources.isNotEmpty()) {
        sources.forEach { source ->
            if (!source.attemptId.isNullOrBlank()) {
                runIds.add(source.attemptId)
                return@forEach
            }
            val response = responses.firstOrNull { it.platformType == source.platformUid } ?: return@forEach
            // The lead candidate is saved as a revision when synthesis starts. Match
            // the actual candidate, so a later retry cannot replace its sources or map result.
            val sourceRunId = if (response.content.trim() == source.content.trim()) {
                response.currentRunId
            } else {
                response.revisions.firstOrNull { it.content.trim() == source.content.trim() }?.runId
            }
            sourceRunId?.let(runIds::add)
        }
    } else if (!selected.hasHistoricalRevisionSelected()) {
        responses.filter { it.platformType in activeProfileUids }
            .mapNotNullTo(runIds) { it.effectiveRunId() }
    }
    return runIds.flatMap { eventsByRun[it].orEmpty() }
        .distinctBy { it.runId to it.eventId }
        .sortedWith(compareBy<ToolEvent> { it.completedAt ?: it.startedAt ?: 0L }.thenBy { it.sequence })
}
