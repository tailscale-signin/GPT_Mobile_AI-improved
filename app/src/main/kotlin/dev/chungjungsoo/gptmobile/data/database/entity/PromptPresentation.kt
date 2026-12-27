package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePresentation

/** Capture presentation once on a new user turn, before the first render or queue handoff to Room. */
internal fun MessageV2.withPromptPresentation(tools: ChatMcpToolConfig, ultraEnabled: Boolean): MessageV2 {
    if (platformType != null) return this
    val prompt = VoiceResponsePresentation.attach(this, tools.voiceResponsePolicy, tools.voicePortuguesePlayback)
    // Combined's numeric stop of 100 is shared by PRO and Ultra. Only the accepted effort distinguishes them.
    if (tools.intelligenceEffort?.availableWhen(ultraEnabled) != IntelligenceEffort.ULTRA || prompt.isUltraPrompt()) return prompt
    return prompt.copy(timeline = prompt.timeline + AssistantTimelineItem(AssistantTimelineItemType.NOTICE, ultraPrompt = true))
}

internal fun MessageV2.isUltraPrompt(): Boolean =
    platformType == null && timeline.any { it.type == AssistantTimelineItemType.NOTICE && it.ultraPrompt }
