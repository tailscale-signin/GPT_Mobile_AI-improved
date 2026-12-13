package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineSettings
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveScope
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow

/** Local-only preparation stays lazy: a cloud request must never bind or load a local tool. */
internal data class LocalProviderSessionOptions(
    val tools: List<AgentTool> = emptyList(),
    val fallbackSystemPrompt: String? = null,
    val progressSettings: ProgressDeadlineSettings = ProgressDeadlineSettings(),
    val advertisedTools: List<AgentToolDefinition>? = null,
    val githubMode: Boolean = false
)

internal fun interface RemoteProviderSessionFactory {
    suspend fun open(turns: List<ConversationTurn>, platform: PlatformV2, constraints: RequestConstraints): AgentProviderSession
}

internal fun interface LocalProviderSessionFactory {
    suspend fun open(turns: List<ConversationTurn>, platform: PlatformV2, constraints: RequestConstraints, options: LocalProviderSessionOptions): AgentProviderSession
}

/** Tightens the existing provider gates; no accepted exclusion can grant a disabled capability. */
internal fun RequestConstraints.forTaskObjective(scope: TaskObjectiveScope?): RequestConstraints = when {
    scope == null -> this
    !scope.permitsAnyTools -> withoutTools()
    !scope.permitsOpaqueTools && allowGatewayLocalTools -> copy(allowGatewayLocalTools = false)
    else -> this
}

/**
 * One selected-provider boundary for primary, research, delegate and benchmark sessions.
 * Authorization, accounting and recovery remain with the caller. This boundary never
 * falls back to another model. Accepted task exclusions only narrow existing tool access.
 */
internal class ProviderSessionDispatcher(
    private val openAI: RemoteProviderSessionFactory,
    private val compatible: RemoteProviderSessionFactory,
    private val anthropic: RemoteProviderSessionFactory,
    private val gemini: RemoteProviderSessionFactory,
    private val local: LocalProviderSessionFactory
) {
    suspend fun openSession(
        turns: List<ConversationTurn>,
        platform: PlatformV2,
        constraints: RequestConstraints,
        taskObjective: TaskObjectiveScope? = null,
        localOptions: suspend () -> LocalProviderSessionOptions = { LocalProviderSessionOptions() }
    ): AgentProviderSession {
        val context = currentCoroutineContext()
        val objective = taskObjective ?: context[TaskObjectiveScope]
        // These child roles retain accepted-turn metadata for request receipts.
        // Their existing role-specific reasoning policy still owns wire controls.
        val accepted = context[AcceptedIntelligenceEffortScope]
        val acceptedEffort = accepted?.effort
        val withPreference = constraints.copy(
            profileReasoningPreference = constraints.profileReasoningPreference ?: accepted?.profileReasoningPreferences?.get(platform.uid)
        )
        val attributed = if (acceptedEffort != null &&
            constraints.intelligenceEffort == null &&
            !constraints.sourceTranslation &&
            constraints.requestRole in setOf("delegate", "assist", "reviewer", "combined-verifier", "research-plan", "research-find_gaps", "research-extract", "research-review")
        ) {
            withPreference.copy(intelligenceEffort = acceptedEffort)
        } else {
            withPreference
        }
        // Older llama.cpp turns keep their original independently resolved template policy.
        // Fresh accepted preferences apply to every provider without mutating profile identity.
        val reasoning = if (platform.compatibleType == ClientType.LLAMA && attributed.profileReasoningPreference == null) {
            attributed
        } else {
            val preference = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.capture(platform.reasoning, attributed.profileReasoningPreference)
            val resolved = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.resolve(preference, attributed.reasoningModeOverride, attributed.allowReasoning)
            attributed.copy(
                profileReasoningPreference = preference,
                reasoningModeOverride = resolved.mode,
                reasoningPreferenceSource = resolved.source,
                allowReasoning = attributed.allowReasoning && resolved.mode != ReasoningMode.OFF,
                maximizeReasoning = attributed.maximizeReasoning && resolved.mode != ReasoningMode.OFF
            )
        }
        val admitted = reasoning.forTaskObjective(objective)
        val restrictTools = objective != null && (!admitted.allowTools || objective.hasToolExclusions)
        fun permitted(definition: AgentToolDefinition): Boolean = admitted.allowTools && objective?.permits(definition) != false
        val session = when (platform.compatibleType) {
            ClientType.OPENAI -> openAI.open(turns, platform, admitted)
            ClientType.NVIDIA, ClientType.GROQ, ClientType.OLLAMA, ClientType.OPENROUTER, ClientType.CUSTOM, ClientType.LLAMA, ClientType.FREE -> compatible.open(turns, platform, admitted)
            ClientType.ANTHROPIC -> anthropic.open(turns, platform, admitted)
            ClientType.GOOGLE -> gemini.open(turns, platform, admitted)
            ClientType.LITERT_LM -> {
                val prepared = localOptions()
                val options = if (restrictTools) {
                    prepared.copy(tools = prepared.tools.filter { permitted(it.definition) }, advertisedTools = prepared.advertisedTools?.filter(::permitted))
                } else {
                    prepared
                }
                local.open(turns, platform, admitted, options)
            }
        }
        val bounded = if (restrictTools) {
            object : AgentProviderSession by session {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> =
                    session.streamRound(tools.filter(::permitted), exchanges)
            }
        } else {
            session
        }
        return if (platform.compatibleType == ClientType.LITERT_LM) bounded else bounded.withRemoteInferenceAdmission(dev.chungjungsoo.gptmobile.data.research.researchHash(platform.apiUrl))
    }
}
