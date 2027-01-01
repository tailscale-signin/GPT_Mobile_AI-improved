package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader
import dev.chungjungsoo.gptmobile.data.agent.ProgressDeadlineSettings
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveScope
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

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
        val localOnly = context[dev.chungjungsoo.gptmobile.data.network.gateway.LocalGatewayTurn]
        localOnly?.requireProfile(platform)
        val exclusive = context[dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExclusiveTurn]
        if (exclusive != null) {
            check(
                constraints.gatewayExclusiveLevel == exclusive.level &&
                    constraints.requireGatewayConversation &&
                    !constraints.allowTools &&
                    !constraints.allowGatewayLocalTools &&
                    constraints.combined == null &&
                    dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.configured(platform)
            ) {
                "GATEWAY_EXCLUSIVE_DISPATCH_BLOCKED: This provider session is outside the exclusive Gateway."
            }
        }
        val objective = taskObjective ?: context[TaskObjectiveScope]
        // These child roles retain accepted-turn metadata for request receipts.
        // Their existing role-specific reasoning policy still owns wire controls.
        val accepted = context[AcceptedIntelligenceEffortScope]
        val acceptedEffort = accepted?.effort
        val withPreference = constraints.copy(
            lockSelectedRoute = constraints.lockSelectedRoute || localOnly != null,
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
        val speculative = InstantParallelReader.speculative(reasoning.requestRole)
        // Reassert the narrow reader contract at the last selected-provider
        // boundary, not just at the optional repository call site.
        if (speculative) {
            require(InstantParallelReader.supportsProfile(platform)) { "INSTANT_READER_ROUTE_UNSUPPORTED" }
            require(exclusive == null && localOnly == null && reasoning.combined == null && !reasoning.requireGatewayConversation && !reasoning.sourceTranslation && reasoning.finalResponseSchemaJson == null) {
                "INSTANT_READER_OWNERSHIP_UNSUPPORTED"
            }
        }
        val admitted = reasoning.forTaskObjective(objective).let { selected ->
            if (speculative) {
                selected.withoutTools().copy(
                    allowReasoning = false,
                    maximizeReasoning = false,
                    reasoningModeOverride = ReasoningMode.OFF,
                    lockSelectedRoute = true,
                    maxOutputTokens = minOf(selected.maxOutputTokens ?: InstantParallelReader.OUTPUT_TOKENS, InstantParallelReader.OUTPUT_TOKENS)
                )
            } else {
                selected
            }
        }
        val objectiveRestrictsTools = objective != null && (!admitted.allowTools || objective.hasToolExclusions)
        val restrictTools = speculative || objectiveRestrictsTools
        fun permitted(definition: AgentToolDefinition): Boolean = admitted.allowTools && objective?.permits(definition) != false
        val session = when (platform.compatibleType) {
            ClientType.OPENAI -> if (exclusive != null) compatible.open(turns, platform, admitted) else openAI.open(turns, platform, admitted)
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
        val delivery = object : AgentProviderSession by bounded {
            // Opaque, Gateway, local, custom and free-provider protocols retain their own
            // delivery owners until they have an equally explicit no-tools contract.
            override val supportsAnswerOnlySynthesis = exclusive == null &&
                bounded.supportsIntelligenceRunControl &&
                !bounded.handlesToolsInternally &&
                !bounded.handlesToolResultRecovery &&
                !admitted.sourceTranslation &&
                admitted.combined == null &&
                platform.compatibleType in setOf(ClientType.OPENAI, ClientType.ANTHROPIC, ClientType.GOOGLE, ClientType.NVIDIA, ClientType.GROQ, ClientType.OPENROUTER)

            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                if (currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.AnswerOnlySynthesisScope] == null) {
                    emitAll(bounded.streamRound(tools, exchanges))
                } else {
                    check(supportsAnswerOnlySynthesis && tools.isEmpty()) { "ANSWER_ONLY_SYNTHESIS_NOT_SUPPORTED" }
                    // Same selected provider, model, original turns and admission. No route
                    // fallback or new allowance; both client and server tool flags are false.
                    val noTools = admitted.withoutTools()
                    val answer = when (platform.compatibleType) {
                        ClientType.OPENAI -> openAI.open(turns, platform, noTools)
                        ClientType.ANTHROPIC -> anthropic.open(turns, platform, noTools)
                        ClientType.GOOGLE -> gemini.open(turns, platform, noTools)
                        ClientType.NVIDIA, ClientType.GROQ, ClientType.OPENROUTER -> compatible.open(turns, platform, noTools)
                        else -> error("ANSWER_ONLY_SYNTHESIS_NOT_SUPPORTED")
                    }
                    emitAll(answer.streamRound(emptyList(), exchanges))
                }
            }
        }
        // Optional Instant work consumes only spare capacity; it never queues
        // behind a foreground request or isolated measurement.
        return if (platform.compatibleType == ClientType.LITERT_LM) {
            delivery
        } else {
            delivery.withRemoteInferenceAdmission(
                dev.chungjungsoo.gptmobile.data.research.researchHash(platform.apiUrl),
                opportunistic = speculative
            )
        }
    }
}
