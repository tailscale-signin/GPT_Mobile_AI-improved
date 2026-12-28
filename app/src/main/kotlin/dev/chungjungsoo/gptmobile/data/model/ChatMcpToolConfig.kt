package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.delegation.DelegationPolicyResolver
import dev.chungjungsoo.gptmobile.data.github.GitHubDraftRepair
import kotlinx.serialization.Serializable

/**
 * Model representing a tool available for chat execution (built-in or MCP).
 */
@Serializable
data class AvailableChatTool(
    val id: String,
    val name: String,
    val description: String,
    val source: String = "MCP", // "Built-in" or "MCP"
    val isEnabled: Boolean = true
)

/**
 * Per-chat configuration for enabling or disabling specific tools,
 * and user-overridable execution limits (e.g., max tools exposed and max tool calls).
 */
@Serializable
data class ChatMcpToolConfig(
    val enabledToolIds: Set<String> = emptySet(),
    val disabledToolIds: Set<String> = emptySet(),
    val allowAllByDefault: Boolean = true,
    val allToolsDisabled: Boolean = false,
    val maxTools: Int? = null,
    val maxToolCalls: Int? = null,
    val reasoning: Boolean? = null,
    val delegation: ConversationDelegationSettings? = null,
    val research: MultiSearchResearchSelection? = null,
    val combined: CombinedExecutionContext? = null,
    val github: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext? = null,
    val githubDraftRepair: GitHubDraftRepair? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val voiceResponsePolicy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val voicePortuguesePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback? = null,
    @kotlinx.serialization.Transient val githubRecoveryExecutionAllowed: Boolean = false,
    @kotlinx.serialization.Transient val githubPatchReviewAllowed: Boolean = false,
    /** Accepted turn preference; absent in legacy turns. Never conveys permissions. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val intelligenceEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    /** Optional composer override; automatic length is resolved and frozen when a turn is accepted. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val answerDetail: dev.chungjungsoo.gptmobile.data.agent.ResponseDetail? = null,
    /** Accepted profile permissions, including their legacy provenance. Null identifies older turns. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val profileReasoningPreferences: Map<String, dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference>? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val photoTextOnly: Boolean = false,
    /** Accepted only for a matching Research turn. Never stored as a profile or chat preference. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val reviewedResearchPlan: dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan? = null,
    /** Keep the accepted message's restrictions through durable queue restoration. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val webSearch: WebSearchOptions? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val webLinks: List<String> = emptyList(),
    @kotlinx.serialization.Transient val githubReportingAllowed: Boolean = false,
    /** Routes an accepted gallery through the queue. Never grants web access. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val galleryOnly: Boolean = false,
    /** An automatic suggestion may fall through to the accepted model when no gallery was delivered. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val autoGallery: Boolean = false
) {
    val isPhotoTurn: Boolean get() = galleryOnly || autoGallery

    fun withVoicePolicy(
        policy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy?,
        portuguesePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback? = null
    ): ChatMcpToolConfig =
        if (policy?.translationOnly == true) {
            ChatMcpToolConfig(
                allowAllByDefault = false,
                allToolsDisabled = true,
                maxTools = 0,
                maxToolCalls = 0,
                reasoning = reasoning,
                profileReasoningPreferences = profileReasoningPreferences,
                delegation = ConversationDelegationSettings(enabled = false),
                research = MultiSearchResearchSelection(),
                voiceResponsePolicy = policy,
                voicePortuguesePlayback = portuguesePlayback?.validated(policy)
            )
        } else {
            copy(voiceResponsePolicy = policy, voicePortuguesePlayback = portuguesePlayback?.validated(policy))
        }

    fun effectiveDelegation(defaults: ModelDelegationSettings): ModelDelegationSettings =
        (delegation?.applyTo(defaults) ?: defaults.normalized()).let { research?.applyTo(it) ?: it }
            .let { DelegationPolicyResolver.suppressForCombined(it, combined) }
            .let { if (voiceResponsePolicy?.translationOnly == true) it.copy(enabled = false, automaticResearch = false, researchEnabled = false, reviewerEnabled = false, processingOwnership = 100) else it }

    fun isToolEnabled(toolId: String): Boolean = isToolEnabled(listOf(toolId))

    /** A connection, model alias or original tool name may identify the same tool. */
    fun isToolEnabled(candidateIds: Collection<String>): Boolean =
        voiceResponsePolicy?.translationOnly != true &&
            !allToolsDisabled &&
            candidateIds.none { it in disabledToolIds } &&
            (allowAllByDefault || candidateIds.any { it in enabledToolIds })

    fun withToolDisabled(toolId: String): ChatMcpToolConfig = copy(
        disabledToolIds = disabledToolIds + toolId,
        enabledToolIds = enabledToolIds - toolId
    )

    fun withToolEnabled(toolId: String): ChatMcpToolConfig = copy(
        enabledToolIds = enabledToolIds + toolId,
        disabledToolIds = disabledToolIds - toolId,
        allToolsDisabled = false
    )

    fun toggleTool(toolId: String): ChatMcpToolConfig = if (isToolEnabled(toolId)) {
        withToolDisabled(toolId)
    } else {
        withToolEnabled(toolId)
    }

    fun withMaxTools(limit: Int?): ChatMcpToolConfig = copy(maxTools = limit?.coerceAtLeast(0))

    fun withMaxToolCalls(limit: Int?): ChatMcpToolConfig = copy(maxToolCalls = limit?.coerceAtLeast(0))

    /**
     * Applies the maxTools limit to a candidate list of tools.
     * If maxTools is configured (non-null), the list is truncated to at most maxTools items.
     */
    fun <T> limitTools(tools: List<T>): List<T> {
        if (voiceResponsePolicy?.translationOnly == true) return emptyList()
        val limit = maxTools ?: return tools
        return tools.take(limit)
    }
}
