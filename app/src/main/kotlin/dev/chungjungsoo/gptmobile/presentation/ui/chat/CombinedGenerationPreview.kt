package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.preview.PreviewOperation
import dev.chungjungsoo.gptmobile.data.preview.PreviewPrivacy
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummary
import dev.chungjungsoo.gptmobile.data.preview.PreviewSummaryEngine
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskFeed
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskGroup
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjector
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskState
import dev.chungjungsoo.gptmobile.data.privacy.effectivePrivacyProtectedValues

internal fun combinedFailureHelp(category: String?, details: String?): String = when {
    category == "ENDPOINT_RETIRED" -> "This model is no longer available. Choose another model in the profile settings."
    category == "ROUTE_UNAVAILABLE" -> "Check endpoint availability and routing requirements for this model."
    category == "SAMPLING_PARAMETER_REJECTED" -> "Check the model’s Top P and temperature settings."
    category == "OUTPUT_LIMIT" -> "Check the maximum output size in this profile."
    category == "REASONING_BUDGET_EXHAUSTED" -> "Reduce reasoning or raise the profile’s output limit."
    category == "MODEL_UNAVAILABLE" -> "The provider does not offer this model to your account. Choose another model in the profile settings."
    category == "BILLING_UNAVAILABLE" -> "The provider could not use the current allowance. Check the provider account or choose another profile."
    category == "RATE_LIMIT" -> "The provider received too many requests. Wait before trying this profile again."
    category == "PRIVACY_CONFIGURATION" -> "No available provider matched this profile's privacy settings. Review the profile settings."
    category == "TOOL_UNAVAILABLE" -> "A tool needed by this profile was unavailable. Check the profile's tool settings."
    details?.contains("410") == true -> "This provider endpoint is no longer available. Update the profile's model or endpoint."
    details?.contains("timeout", ignoreCase = true) == true || details?.contains("timed out", ignoreCase = true) == true ->
        "The provider took too long to respond. You can try again."
    details?.contains("DNS", ignoreCase = true) == true -> "The app could not find the provider on the network. Check your connection."
    else -> "This profile could not finish its reply. Other profiles can still contribute to the combined answer."
}

/** One row for each profile and one for the merge. Every row opens that profile's own steps. */
@Composable
internal fun CombinedGenerationPreview(
    profiles: List<CombinedResponseProfile>,
    synthesizing: Boolean,
    toolEventsByRun: Map<String, List<ToolEvent>>,
    animate: Boolean,
    modifier: Modifier = Modifier
) {
    val (feed, events) = rememberCombinedPreview(profiles, synthesizing, toolEventsByRun)
    PreviewTaskGroups(feed.groups, events, animate, modifier)
}

@Composable
internal fun rememberCombinedPreview(
    profiles: List<CombinedResponseProfile>,
    synthesizing: Boolean,
    toolEventsByRun: Map<String, List<ToolEvent>>
): Pair<PreviewTaskFeed, List<ToolEvent>> {
    val privateChat = LocalPrivateChat.current
    val projectors = remember(privateChat) { mutableMapOf<String, PreviewTaskProjector>() }
    val groups = remember(profiles, synthesizing, toolEventsByRun, privateChat) {
        profiles.map { profile ->
            val runId = profile.message?.effectiveRunId().orEmpty()
            val privateValues = profile.message?.effectivePrivacyProtectedValues().orEmpty()
            val key = "combined:${profile.uid}:$runId"
            val feed = projectors.getOrPut(key) { PreviewTaskProjector() }.project(
                PreviewTaskInput(
                    runId = runId.ifEmpty { key },
                    timeline = profile.message?.effectiveTimeline().orEmpty(),
                    toolEvents = toolEventsByRun[runId].orEmpty(),
                    active = profile.status == CombinedResponseStatus.GENERATING,
                    privateValues = privateValues,
                    privateChat = privateChat
                )
            )
            combinedPreviewGroup(key, profile.name, profile.status, feed, ConversationSubject.withoutMetadata(profile.message?.effectiveContent().orEmpty()), privateChat, privateValues)
        } + listOfNotNull(combinedSynthesisGroup().takeIf { synthesizing })
    }
    val events = remember(profiles, toolEventsByRun) { profiles.flatMap { profile -> profile.message?.effectiveRunId()?.let(toolEventsByRun::get).orEmpty() } }
    return remember(groups, events) { PreviewTaskFeed(groups) to events }
}

/** Workers keep separate tasks, and each profile's row shows only that worker's newest step. */
internal fun combinedPreviewGroup(id: String, name: String, status: CombinedResponseStatus, feed: PreviewTaskFeed, reply: String, privateChat: Boolean, privateValues: List<String> = emptyList()): PreviewTaskGroup {
    val activities = feed.groups.flatMap { it.activities }
    val work = feed.groups.lastOrNull { group -> group.activities.any { it.toolName != null } }
    val current = feed.groups.lastOrNull { it.live }
    val activity = current?.headline?.takeUnless { current.activeOperation == PreviewOperation.FINAL_ANSWER } ?: "Writing the reply"
    return PreviewTaskGroup(
        id = id,
        runId = feed.groups.firstOrNull()?.runId ?: id,
        title = when (status) {
            CombinedResponseStatus.FAILED -> "$name couldn't respond"
            CombinedResponseStatus.PAUSED -> "$name is waiting"
            else -> if (work == null) "Reply from $name" else "$name · ${work.title}"
        },
        activeText = "$name · $activity".takeIf { status == CombinedResponseStatus.GENERATING },
        operation = work?.operation ?: PreviewOperation.MODEL_CONSULTATION,
        activeOperation = current?.activeOperation,
        state = when (status) {
            CombinedResponseStatus.GENERATING -> PreviewTaskState.ACTIVE
            CombinedResponseStatus.PAUSED -> PreviewTaskState.PAUSED
            CombinedResponseStatus.COMPLETED -> PreviewTaskState.COMPLETED
            CombinedResponseStatus.FAILED -> PreviewTaskState.FAILED
        },
        activities = activities,
        summary = if (status == CombinedResponseStatus.COMPLETED) combinedReplySummary(id, reply, privateChat, privateValues) else null,
        startedAt = activities.firstNotNullOfOrNull { it.startedAt },
        live = status == CombinedResponseStatus.GENERATING
    )
}

/** The opening of a finished reply, quoted from the visible text while the other profiles still work. */
internal fun combinedReplySummary(groupId: String, reply: String, privateChat: Boolean, privateValues: List<String> = emptyList()): PreviewSummary? {
    val opening = ArrayList<String>()
    for (sentence in PreviewSummaryEngine.sentences(reply.take(3000)).dropLast(if (reply.length > 3000) 1 else 0)) {
        if (opening.size == 3 || opening.sumOf { it.length } + sentence.length > 420) break
        opening += sentence
    }
    if (opening.size < PreviewSummaryEngine.MINIMUM_SENTENCES) return null
    val text = PreviewPrivacy.text(opening.joinToString(" "), privateValues, privateChat) ?: return null
    return PreviewSummary("$groupId:summary", groupId, text, listOf(groupId), PreviewSummaryEngine.normalized(text))
}

private fun combinedSynthesisGroup() = PreviewTaskGroup(
    id = "combined:synthesis",
    runId = "combined:synthesis",
    title = "Combined answer",
    activeText = "Combining the replies",
    operation = PreviewOperation.SYNTHESIZING,
    activeOperation = PreviewOperation.SYNTHESIZING,
    state = PreviewTaskState.ACTIVE,
    activities = emptyList(),
    live = true
)
