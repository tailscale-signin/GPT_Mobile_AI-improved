package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.VisualIntentPlanner
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy

/** Presentation is frozen with a new writer snapshot, never retrofitted onto a saved request. */
internal fun PlatformV2.withCombinedVisualPresentation(request: String, voice: VoiceResponsePolicy?): PlatformV2 {
    if (voice != null) return this
    val base = AnswerDataset.instruction(request, ProviderRouteCapacity.context(this) ?: 8192)
    val instruction = (base + if (base.isNotBlank()) VisualIntentPlanner.instruction(request) else "").trim()
    if (instruction.isEmpty() || systemPrompt.orEmpty().contains(instruction)) return this
    return copy(systemPrompt = listOf(systemPrompt.orEmpty(), instruction).filter(String::isNotBlank).joinToString("\n\n"))
}

internal fun PlatformV2.withCombinedCollectionScope(quorum: CombinedCollectionQuorum?): PlatformV2 {
    val instruction = quorum?.instruction() ?: return this
    if (systemPrompt.orEmpty().contains(instruction)) return this
    return copy(systemPrompt = listOf(systemPrompt.orEmpty(), instruction).filter(String::isNotBlank).joinToString("\n\n"))
}
