package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.agent.ToolPayloadMetrics
import dev.chungjungsoo.gptmobile.data.rag.RecalledFactRef
import kotlinx.serialization.Serializable

@Serializable
enum class AssistantTimelineItemType {
    THINKING,
    TEXT,
    TOOL,
    NOTICE,
    LEGACY_ORDER
}

@Serializable
data class AssistantTimelineItem(
    val type: AssistantTimelineItemType,
    val content: String = "",
    val toolSequence: Int? = null,
    val toolMetrics: ToolPayloadMetrics? = null,
    val recalledFacts: List<RecalledFactRef> = emptyList(),
    val progressCheckpoint: Boolean = false,
    val modelAuthored: Boolean = false,
    val delegationInvocationId: String? = null,
    val delegationProfile: String? = null,
    val delegationRemote: Boolean = false,
    val statusSummary: Boolean = false,
    val delegatedTool: Boolean = false,
    val recovery: dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor? = null,
    val assistDiagnostic: dev.chungjungsoo.gptmobile.data.assist.AssistTaskState? = null,
    val progressDeadline: dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineOutcome? = null,
    val combinedQuality: dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport? = null,
    val recoveryBlock: dev.chungjungsoo.gptmobile.data.agent.RecoveryBlock? = null,
    val combinedTurn: dev.chungjungsoo.gptmobile.data.context.CombinedTurnHistory? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val combinedFallback: dev.chungjungsoo.gptmobile.data.agent.CombinedFallbackReceipt? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val combinedFailure: dev.chungjungsoo.gptmobile.data.agent.CombinedRecoveryFailure? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val generation: GenerationReceipt? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val writerIdentity: CombinedWriterIdentity? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val runError: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val profileFailure: dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val taskVerificationFailure: dev.chungjungsoo.gptmobile.data.agent.TaskVerificationFailure? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val researchDeliveryReceipt: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val personalData: List<dev.chungjungsoo.gptmobile.data.permissions.PersonalDataProvenance> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val progressId: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val responseSource: ResponseSource? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val gatewayRoute: dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecision? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val executionRequest: dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val progressSequence: Long? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val outputLineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage? = null,
    // Replayed bytes keep their observed authorship without claiming a new model invocation.
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val retainedOutputLineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val privacyProtection: dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val voiceResponsePolicy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val voicePortuguesePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val voicePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceipt? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val answerDelivery: dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val ultraPrompt: Boolean = false,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val photoGroups: List<dev.chungjungsoo.gptmobile.data.photos.PhotoGroup> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val galleryRequest: Boolean = false,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val proPrompt: Boolean = false
)

// Fallback for callers without a resource context; keep in sync with R.string.legacy_assistant_order_unavailable.
internal const val LEGACY_ORDER_NOTICE =
    "Original event order is unavailable. Reasoning, response text, and tool calls are shown without implying chronology."

internal fun rebuildAssistantTimelineForEdit(
    currentTimeline: List<AssistantTimelineItem>,
    updatedContent: String,
    updatedThoughts: String,
    hasToolTrace: Boolean = currentTimeline.any { it.type == AssistantTimelineItemType.TOOL }
): List<AssistantTimelineItem> {
    val toolMarkers = currentTimeline.filter { it.type == AssistantTimelineItemType.TOOL }
    val noticeItems = currentTimeline.filter { it.type == AssistantTimelineItemType.NOTICE && it.voicePlayback?.matchesBody(updatedContent) != false }
    val chronologyUnavailable = hasToolTrace ||
        toolMarkers.isNotEmpty() ||
        currentTimeline.any { it.type == AssistantTimelineItemType.LEGACY_ORDER }
    if (chronologyUnavailable) {
        return listOf(AssistantTimelineItem(AssistantTimelineItemType.LEGACY_ORDER)) + noticeItems + toolMarkers
    }

    return buildList {
        addAll(noticeItems)
        updatedThoughts.takeIf(String::isNotBlank)?.let {
            add(AssistantTimelineItem(AssistantTimelineItemType.THINKING, content = it))
        }
        updatedContent.takeIf(String::isNotBlank)?.let {
            add(AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = it, responseSource = currentTimeline.uniformResponseSource()))
        }
    }
}

internal fun List<AssistantTimelineItem>.appendChronologicalText(text: String): List<AssistantTimelineItem> {
    if (text.isEmpty()) return this
    val last = lastOrNull()
    return if (last?.type == AssistantTimelineItemType.TEXT && last.toolSequence == null && last.outputLineage?.origin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT) {
        // Application text can share transport participation, never model authorship.
        dropLast(1) + last.copy(content = last.content + text)
    } else {
        val participant = lastOrNull { it.generation?.responseSource != null || it.responseSource != null }?.let { it.generation?.responseSource ?: it.responseSource }
        this + AssistantTimelineItem(AssistantTimelineItemType.TEXT, content = text, responseSource = participant, outputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT))
    }
}

internal fun hasUnavailableAssistantOrder(
    timeline: List<AssistantTimelineItem>,
    content: String,
    thoughts: String,
    hasToolEvents: Boolean
): Boolean = timeline.any { it.type == AssistantTimelineItemType.LEGACY_ORDER } ||
    (timeline.isEmpty() && (hasToolEvents || (content.isNotBlank() && thoughts.isNotBlank())))

/** Transport completion is independent of content completeness or factual support. */
@Serializable
data class GenerationReceipt(
    val finishReason: String? = null,
    val outputTokens: Int? = null,
    val outputAllowance: Int? = null,
    val responseSource: ResponseSource? = null
)

@Serializable
data class CombinedWriterIdentity(val answerSlotProfileUid: String?, val writerProfileUid: String, val writerModel: String, val contributorProfileUids: List<String>)
