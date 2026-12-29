package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** Restore the writing brief only. Saved chat settings cannot grant access to tools or providers. */
internal fun AcceptedResearchTask.restoreDeliveryTools(current: ChatMcpToolConfig, profileUid: String): ChatMcpToolConfig? {
    val active = current.research ?: return null
    if (schemaVersion != 1 ||
        profileUid !in participantUids ||
        !active.researchToggle ||
        active.depth <= 0 ||
        current.allToolsDisabled ||
        "deep_research" in current.disabledToolIds ||
        current.combined != null ||
        current.github != null ||
        current.voiceResponsePolicy != null
    ) {
        return null
    }
    return runCatching {
        val policy = Json.parseToJsonElement(acceptedPolicyJson) as JsonObject
        val chat = policy.getValue("chat") as JsonObject
        require(chat["combined"] == null || chat["combined"] == JsonNull)
        val saved = Json.decodeFromJsonElement<MultiSearchResearchSelection>(chat.getValue("research"))
        require(saved.researchToggle && saved.depth in 1..100 && saved.intelligence?.supported != false)
        require(sourceScope.isBlank() || sourceScope == saved.scope.name)
        require(effortPreset == null || effortPreset == saved.effortPreset)
        val effort = chat["intelligenceEffort"]?.let { Json.decodeFromJsonElement<IntelligenceEffort?>(it) }
        saved.effortPreset?.let { level ->
            require(effort == null || effort == level)
            require(saved.withEffortPreset(level).depth == saved.depth && saved.presetSourceTarget == targetSources)
        }
        saved.continuation?.let { require(it.questionDigest == researchHash(taskText.trim())) }
        val plan = chat["reviewedResearchPlan"]?.let { Json.decodeFromJsonElement<ReviewedResearchPlan?>(it) } ?: reviewedPlan
        require(reviewedPlan == null || reviewedPlan == plan)
        plan?.contract(taskText)
        current.copy(
            research = saved,
            reviewedResearchPlan = plan,
            intelligenceEffort = saved.effortPreset ?: effort
        )
    }.getOrNull()
}
