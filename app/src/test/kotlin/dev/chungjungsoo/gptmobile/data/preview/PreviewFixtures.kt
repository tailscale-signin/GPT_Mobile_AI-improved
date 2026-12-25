package dev.chungjungsoo.gptmobile.data.preview

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus

/** Saved records only, in the form the database and the message timeline keep them. */
internal object PreviewFixtures {
    const val RUN = "run-1"

    fun event(
        sequence: Int,
        tool: String,
        arguments: String = "{}",
        status: String = ToolEventStatus.COMPLETED,
        isError: Boolean = false,
        call: String = "call-$sequence",
        run: String = RUN,
        started: Long? = 100L + sequence,
        completed: Long? = if (status == ToolEventStatus.COMPLETED || status == ToolEventStatus.FAILED) 101L + sequence else null,
        connection: String? = null,
        error: String? = null
    ) = ToolEvent(
        eventId = "$run-event-$sequence",
        runId = run,
        sequence = sequence,
        callId = call,
        connectionUidSnapshot = connection,
        connectionNameSnapshot = null,
        toolName = tool,
        modelToolName = tool,
        arguments = arguments,
        result = "PRIVATE TOOL RESULT",
        resultType = "TEXT",
        status = status,
        isError = isError,
        startedAt = started,
        completedAt = completed,
        error = error
    )

    fun tool(sequence: Int, delegated: Boolean = false) = AssistantTimelineItem(AssistantTimelineItemType.TOOL, toolSequence = sequence, delegatedTool = delegated)
    fun thinking() = AssistantTimelineItem(AssistantTimelineItemType.THINKING, "PRIVATE REASONING")
    fun answer(text: String) = AssistantTimelineItem(AssistantTimelineItemType.TEXT, text)

    fun finding(text: String, modelAuthored: Boolean = true, id: String = "finding-${text.hashCode()}") =
        AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, statusSummary = true, modelAuthored = modelAuthored, progressId = id)

    fun notice(text: String, id: String? = null) = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, progressId = id)

    /** The opening or a summary, with the identity the app reserves for it. */
    fun note(text: String, id: String, modelAuthored: Boolean = false) =
        AssistantTimelineItem(AssistantTimelineItemType.NOTICE, text, progressCheckpoint = true, modelAuthored = modelAuthored, progressId = id)

    fun input(events: List<ToolEvent> = emptyList(), timeline: List<AssistantTimelineItem> = events.map { tool(it.sequence) }, active: Boolean = false, status: String? = null) =
        PreviewTaskInput(RUN, timeline, events, runStatus = status, active = active, stepNotices = true)

    fun project(input: PreviewTaskInput) = PreviewTaskProjector().project(input)
}
