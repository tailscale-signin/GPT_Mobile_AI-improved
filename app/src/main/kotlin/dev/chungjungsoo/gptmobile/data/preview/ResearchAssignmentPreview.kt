package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType

/** Public, app-recorded retrieval stages. These identities never imply a model invocation. */
internal data class ResearchAssignmentPreview(val runId: String, val number: Int, val stage: Stage) {
    enum class Stage(val wire: String, val order: Int, val terminal: Boolean) {
        SEARCHING("searching", 0, false),
        READING("reading", 1, false),
        COMPLETE("complete", 2, true),
        UNAVAILABLE("unavailable", 2, true),
        CANCELLED("cancelled", 2, true)
    }

    val id: String get() = "web-acquisition:$runId:$number"

    /** Replays may refresh a live count, but cannot undo reading or a recorded terminal outcome. */
    fun accepts(next: ResearchAssignmentPreview): Boolean =
        id == next.id && !stage.terminal && next.stage.order >= stage.order

    companion object {
        // Matches ResearchAssignmentLedger's maximum admitted capacity, including restored records.
        const val MAX_ASSIGNMENTS = 256
        private val wireId = Regex("^web-acquisition:([A-Za-z0-9][A-Za-z0-9._:-]{0,159}):([1-9][0-9]{0,2}):(searching|reading|complete|unavailable|cancelled)$")

        fun parse(progressId: String?): ResearchAssignmentPreview? {
            val match = progressId?.takeIf { it.length <= 210 }?.let(wireId::matchEntire) ?: return null
            val number = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..MAX_ASSIGNMENTS } ?: return null
            val stage = Stage.entries.firstOrNull { it.wire == match.groupValues[3] } ?: return null
            return ResearchAssignmentPreview(match.groupValues[1], number, stage)
        }

        fun read(item: AssistantTimelineItem): ResearchAssignmentPreview? {
            val publicAssignment = item.type == AssistantTimelineItemType.NOTICE &&
                item.progressCheckpoint &&
                !item.modelAuthored &&
                !item.statusSummary &&
                item.delegationInvocationId == null &&
                item.delegationProfile == null &&
                !item.delegationRemote &&
                !item.delegatedTool &&
                item.runError == null &&
                item.profileFailure == null &&
                item.taskVerificationFailure == null &&
                item.toolSequence == null &&
                item.toolMetrics == null &&
                item.recalledFacts.isEmpty() &&
                item.personalData.isEmpty()
            return if (publicAssignment) parse(item.progressId) else null
        }

        /** Reconstruct from this message's retained timeline; no separate activity or inference store. */
        fun groups(input: PreviewTaskInput): List<PreviewTaskGroup> {
            val retained = LinkedHashMap<Int, Pair<ResearchAssignmentPreview, AssistantTimelineItem>>()
            input.timeline.forEach { item ->
                val next = read(item)?.takeIf { it.runId == input.runId } ?: return@forEach
                val prior = retained[next.number]?.first
                if (prior == null || prior.accepts(next)) retained[next.number] = next to item
            }
            val running = input.active && input.runStatus !in AgentRunStatus.terminal
            return retained.toSortedMap().values.map { (assignment, item) ->
                val state = when (assignment.stage) {
                    Stage.COMPLETE -> PreviewTaskState.COMPLETED
                    Stage.UNAVAILABLE -> PreviewTaskState.FAILED
                    Stage.CANCELLED -> PreviewTaskState.CANCELLED
                    else -> when {
                        running -> PreviewTaskState.ACTIVE
                        input.runStatus == AgentRunStatus.CANCELED -> PreviewTaskState.CANCELLED
                        else -> PreviewTaskState.INTERRUPTED
                    }
                }
                val operation = when (assignment.stage) {
                    Stage.SEARCHING -> PreviewOperation.WEB_SEARCH
                    Stage.READING -> PreviewOperation.WEB_READING
                    else -> PreviewOperation.SOURCE_COLLECTION
                }
                val action = when (state) {
                    PreviewTaskState.ACTIVE -> if (assignment.stage == Stage.SEARCHING) "Searching sources" else "Reading sources"
                    PreviewTaskState.COMPLETED -> "Sources collected"
                    PreviewTaskState.FAILED -> "Retrieval incomplete"
                    PreviewTaskState.CANCELLED -> "Stopped"
                    else -> "Retrieval interrupted"
                }
                val label = "Research agent ${assignment.number}"
                val title = "$label: $action"
                PreviewTaskGroup(
                    id = assignment.id,
                    runId = input.runId,
                    title = title,
                    activeText = title.takeIf { state.live },
                    operation = operation,
                    activeOperation = operation.takeIf { state.live },
                    state = state,
                    activities = listOf(
                        MiniPreviewActivity(
                            id = "${assignment.id}:observation",
                            eventId = assignment.id,
                            text = action,
                            operation = operation,
                            state = state,
                            sequence = assignment.number,
                            detail = PreviewPrivacy.text(item.content, input.privateValues, input.privateChat),
                            agent = label
                        )
                    ),
                    live = state.live
                )
            }
        }
    }
}
