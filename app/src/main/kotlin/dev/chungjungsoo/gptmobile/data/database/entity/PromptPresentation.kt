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
    // Combined's numeric stop of 100 is shared by PRO and Ultra. Only the accepted effort distinguishes them.
    if (tools.intelligenceEffort?.availableWhen(ultraEnabled) != IntelligenceEffort.ULTRA || prompt.isUltraPrompt()) return prompt
    return prompt.copy(timeline = prompt.timeline + AssistantTimelineItem(AssistantTimelineItemType.NOTICE, ultraPrompt = true))
}

internal fun MessageV2.isUltraPrompt(): Boolean =
    platformType == null && timeline.any { it.type == AssistantTimelineItemType.NOTICE && it.ultraPrompt }
