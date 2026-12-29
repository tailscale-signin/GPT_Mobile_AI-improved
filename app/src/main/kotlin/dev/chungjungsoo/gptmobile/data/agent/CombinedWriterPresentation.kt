package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AnswerDataset
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.VisualIntentPlanner
import dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy

/** Presentation is frozen with a new writer snapshot, never retrofitted onto a saved request. */
internal fun PlatformV2.withCombinedVisualPresentation(request: String, voice: VoiceResponsePolicy?, previousDesign: Boolean = false, effort: IntelligenceEffort? = null): PlatformV2 {
    if (voice?.translationOnly == true) return this
    val capacity = ProviderRouteCapacity.context(this) ?: 8192
    val artifact = if (voice == null) HtmlArtifactIntent.instruction(request, capacity, effort) else ""
    val demo = artifact.ifEmpty { UiDemoIntent.instruction(request, capacity, previousDesign) }
    val instruction = if (demo.isNotEmpty() && RequestedFinalOutput.fromRequest(request).kind == "FREE_FORM") {
        demo.trim() + "\nPreserve the delivery protocol. Encode the complete Markdown fence inside one passage text field, escaping JSON and newlines. The preview is an illustration. Keep all source and contributor links in the surrounding factual passages."
    } else {
        if (voice != null || RequestedFinalOutput.fromRequest(request).kind != "FREE_FORM") return this
        val base = AnswerDataset.instruction(request, capacity)
        val chart = if (capacity >= 2048) ChartIntelligence.writerInstruction(request, effort, research = false) else ""
        (base + chart + if (base.isNotBlank()) VisualIntentPlanner.instruction(request) else "").trim()
    }
    if (instruction.isEmpty() || systemPrompt.orEmpty().contains(instruction)) return this
    return copy(systemPrompt = listOf(systemPrompt.orEmpty(), instruction).filter(String::isNotBlank).joinToString("\n\n"))
}

internal fun PlatformV2.withCombinedCollectionScope(quorum: CombinedCollectionQuorum?): PlatformV2 {
    val instruction = quorum?.instruction() ?: return this
    if (systemPrompt.orEmpty().contains(instruction)) return this
    return copy(systemPrompt = listOf(systemPrompt.orEmpty(), instruction).filter(String::isNotBlank).joinToString("\n\n"))
}
