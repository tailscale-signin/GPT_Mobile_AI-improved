package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation

/** Capture presentation once on a new user turn, before the first render or queue handoff to Room. */
internal fun MessageV2.withPromptPresentation(tools: ChatMcpToolConfig, ultraEnabled: Boolean): MessageV2 {
    if (platformType != null) return this
    val voiced = VoiceResponsePresentation.attach(this, tools.voiceResponsePolicy, tools.voicePortuguesePlayback)
    // The public keyword override stays in the protected retry checkpoint. Persist only a route marker here.
    val prompt = if (tools.galleryOnly && voiced.timeline.none { it.galleryRequest }) {
        voiced.copy(timeline = voiced.timeline + AssistantTimelineItem(AssistantTimelineItemType.NOTICE, galleryRequest = true))
    } else {
        voiced
    }
    // The accepted turn owns its appearance, including after a slider change or restore.
    if (prompt.promptPresentationEffort() != null) return prompt
    val effort = tools.intelligenceEffort?.availableWhen(ultraEnabled)
    if (effort != IntelligenceEffort.PRO && effort != IntelligenceEffort.ULTRA) return prompt
    return prompt.copy(
        timeline = prompt.timeline + AssistantTimelineItem(
            AssistantTimelineItemType.NOTICE,
            ultraPrompt = effort == IntelligenceEffort.ULTRA,
            proPrompt = effort == IntelligenceEffort.PRO
        )
    )
}

internal fun MessageV2.isUltraPrompt(): Boolean =
    platformType == null && timeline.any { it.type == AssistantTimelineItemType.NOTICE && it.ultraPrompt }

internal fun MessageV2.promptPresentationEffort(): IntelligenceEffort? = when {
    platformType != null -> null
    isUltraPrompt() -> IntelligenceEffort.ULTRA
    timeline.any { it.type == AssistantTimelineItemType.NOTICE && it.proPrompt } -> IntelligenceEffort.PRO
    else -> null
}
