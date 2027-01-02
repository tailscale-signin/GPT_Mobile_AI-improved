package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort

/** Only these stages continue the accepted task; review and formatting helpers own no job. */
internal fun gatewayTaskRole(role: String): Boolean = role in setOf(
    "primary",
    "github-task-resume",
    "github-execution-continuation",
    dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.CONTINUATION_ROLE,
    dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.VISIBLE_OUTPUT_REPAIR_ROLE
)

/** Per-request hard constraints take precedence over saved provider preferences. */
data class RequestConstraints(
    val maxOutputTokens: Int? = null,
    val githubSampling: dev.chungjungsoo.gptmobile.data.github.GitHubSamplingSettings? = null,
    val allowTools: Boolean = true,
    val allowReasoning: Boolean = true,
    val reasoningModeOverride: dev.chungjungsoo.gptmobile.data.context.ReasoningMode? = null,
    val profileReasoningPreference: dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference? = null,
    /** Resolved at the provider boundary; carried into the admitted-request receipt. */
    val reasoningPreferenceSource: String? = null,
    val maximizeReasoning: Boolean = false,
    val allowGatewayLocalTools: Boolean = false,
    val lockSelectedRoute: Boolean = false,
    val restoredGatewayJob: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayContinuationBinding? = null,
    /** Set only after a same-task terminal result was read under the current authority. */
    val gatewayNewStageAfterTerminal: Boolean = false,
    val requestRole: String? = null,
    val attemptId: String? = null,
    val queueScope: String? = null,
    val queuePersistent: Boolean = false,
    /** Stable logical chat identity; never inferred from a transient request/job ID. */
    val gatewayConversationKey: String? = null,
    val gatewayConversationId: String? = null,
    /** Complete the local turn/command reservation before a gateway model POST can begin. */
    val onGatewayCommandPrepared: (suspend (String) -> Unit)? = null,
    val onGatewayCommandNotDispatched: (suspend (String) -> Unit)? = null,
    val onGatewayCommandDispatching: (suspend (String) -> Unit)? = null,
    val requireGatewayConversation: Boolean = false,
    val gatewayExclusiveLevel: String? = null,
    val freshResponse: Boolean = false,
    val contextCeiling: Int? = null,
    val plannedContextCapacity: dev.chungjungsoo.gptmobile.data.context.PlannedContextCapacity? = null,
    /** Future bounded result only; current replay is part of the serialized prompt. */
    val nextToolResultReserveTokens: Int = 0,
    val permissionRevision: String = "legacy-unverified",
    val requireKnownCapacity: Boolean = false,
    val finalResponseSchemaJson: String? = null,
    val combined: dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext? = null,
    val originalRequestLineage: String? = null,
    val structuredOutputMode: dev.chungjungsoo.gptmobile.data.localruntime.LocalStructuredOutputMode = dev.chungjungsoo.gptmobile.data.localruntime.LocalStructuredOutputMode.NATIVE_JSON_SAFE_V1,
    val structuredOutputCompatibilityKey: String? = null,
    val structuredOutputProbe: Boolean = false,
    val structuredOutputCompatibilityResolver: (suspend (dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec) -> String)? = null,
    /** Identity of the complete retained answer, even when the wire sends only its tail. */
    val continuationPrefixDigest: String? = null,
    val gitHubIntelligenceLevel: GitHubIntelligenceLevel? = null,
    val gitHubEffort: GitHubReasoningEffort? = null,
    /** A selected translation turn treats generated text as source data, never as prompt-tool syntax. */
    val sourceTranslation: Boolean = false,
    /** Soft preference, independent of reasoning permissions and task acceptance. */
    val intelligenceEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    /** Accepted voice turns prefer low first-token latency without changing reasoning or profile policy. */
    val voiceLatencyRouting: Boolean = false,
    /** Local-only identity for consenting saved, unprotected conversations. Never serialize this value. */
    val publicSavedChatId: Int? = null,
    val openAiPromptCacheEpoch: Long? = null,
    /** Explicit GitHub preference for equivalent OpenRouter hosts. Never permits model substitution. */
    val allowSameModelHostFallback: Boolean = false,
    /** A worker may rank the first host for its pinned model. Never grants host or model failover. */
    val rankedWorkerRole: String? = null
) {
    init {
        require(!sourceTranslation || !allowTools && !allowGatewayLocalTools && combined == null) { "Source translation cannot enable tools or Combined execution." }
        finalResponseSchemaJson?.let { schema ->
            require(schema.toByteArray().size <= 32 * 1024) { "Final-response schema exceeds 32 KiB" }
            require(kotlinx.serialization.json.Json.parseToJsonElement(schema) is kotlinx.serialization.json.JsonObject) { "Final-response schema must be an object" }
        }
        require(restoredGatewayJob == null || !gatewayNewStageAfterTerminal)
        require(maxOutputTokens == null || maxOutputTokens > 0)
        require(nextToolResultReserveTokens >= 0)
        require(continuationPrefixDigest == null || continuationPrefixDigest.matches(Regex("[a-f0-9]{64}")))
    }

    /** Extraction is bounded formatting; engineering reasoning must leave room for visible JSON. */
    fun forRole(role: String): RequestConstraints {
        val taskRole = gatewayTaskRole(role)
        val conversationRole = taskRole || role == "synthesis"
        val visibleRepair = role == dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.VISIBLE_OUTPUT_REPAIR_ROLE &&
            reasoningModeOverride in setOf(null, dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO) &&
            gitHubIntelligenceLevel != null &&
            gitHubEffort != null
        val briefHelper = visibleRepair || role in setOf("answer_contract_rewrite", "github-claim-extraction", "github-progress-summary", "github-read-replan", "intelligence-plan", "intelligence-review", "intelligence-repair") || role.startsWith("github-review") && !role.endsWith("repair")
        val outputContinuation = role == dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.CONTINUATION_ROLE
        return copy(
            requestRole = role,
            rankedWorkerRole = rankedWorkerRole?.takeIf { it == role },
            publicSavedChatId = null,
            openAiPromptCacheEpoch = null,
            // Tool-capable review/research stages can own no Gateway job. The
            // final serializer releases this plan when no callable tool remains.
            nextToolResultReserveTokens = nextToolResultReserveTokens.takeIf { allowTools && role !in setOf("synthesis", "title") } ?: 0,
            restoredGatewayJob = restoredGatewayJob.takeIf { taskRole },
            gatewayNewStageAfterTerminal = gatewayNewStageAfterTerminal && taskRole,
            gatewayConversationKey = gatewayConversationKey.takeIf { conversationRole },
            gatewayConversationId = gatewayConversationId.takeIf { conversationRole },
            onGatewayCommandPrepared = onGatewayCommandPrepared.takeIf { conversationRole },
            onGatewayCommandNotDispatched = onGatewayCommandNotDispatched.takeIf { conversationRole },
            onGatewayCommandDispatching = onGatewayCommandDispatching.takeIf { conversationRole },
            requireGatewayConversation = requireGatewayConversation && conversationRole,
            maxOutputTokens = when (role) {
                dev.chungjungsoo.gptmobile.data.github.GitHubReviewCompatibility.PREFLIGHT_ROLE -> minOf(maxOutputTokens ?: Int.MAX_VALUE, dev.chungjungsoo.gptmobile.data.github.GitHubReviewCompatibility.OUTPUT_TOKENS)
                dev.chungjungsoo.gptmobile.data.github.GitHubReviewCompatibility.OUTPUT_RETRY_ROLE -> minOf(maxOutputTokens ?: Int.MAX_VALUE, dev.chungjungsoo.gptmobile.data.github.GitHubReviewCompatibility.OUTPUT_RETRY_TOKENS)
                else -> maxOutputTokens
            },
            gitHubEffort = when {
                gitHubEffort == null || !allowReasoning -> null
                briefHelper -> GitHubReasoningEffort.LOW
                gitHubIntelligenceLevel != GitHubIntelligenceLevel.INSTANT && role == "github-execution-continuation" -> when (gitHubEffort) {
                    GitHubReasoningEffort.LOW -> GitHubReasoningEffort.MEDIUM
                    GitHubReasoningEffort.MEDIUM -> GitHubReasoningEffort.HIGH
                    else -> gitHubEffort
                }
                gitHubIntelligenceLevel != GitHubIntelligenceLevel.INSTANT && role == "github-task-resume" && gitHubEffort == GitHubReasoningEffort.LOW -> GitHubReasoningEffort.MEDIUM
                // The previous reply already ran out of output. More hidden thinking would use up this one too.
                outputContinuation -> if (gitHubEffort in setOf(GitHubReasoningEffort.HIGH, GitHubReasoningEffort.MAXIMUM)) GitHubReasoningEffort.MEDIUM else GitHubReasoningEffort.LOW
                else -> gitHubEffort
            },
            // A short helper is a preference, not a new strict Off requirement. Preserve the
            // user's explicit policy; the serializer chooses verified Off only for Auto helpers.
            allowReasoning = allowReasoning,
            reasoningModeOverride = reasoningModeOverride,
            maximizeReasoning = maximizeReasoning && allowReasoning && !briefHelper && !outputContinuation && !role.startsWith("github-review")
        )
    }

    val ultraHelper: Boolean get() = requestRole?.startsWith("ultra-advisor-") == true

    /** Generic effort is used only by capability-aware serializers, not as a strict reasoning switch. */
    fun preferredIntelligenceEffort(): GitHubReasoningEffort? {
        if (!reasoningEnabled(true) ||
            sourceTranslation ||
            maximizeReasoning ||
            gitHubEffort != null ||
            reasoningModeOverride == dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF ||
            requestRole !in setOf(null, "primary", "synthesis", "benchmark", "benchmark-readiness", "intelligence-plan", "intelligence-review", "intelligence-repair", "answer_contract_rewrite") &&
            dev.chungjungsoo.gptmobile.data.agent.ContinuationTrigger.entries.none { requestRole == it.name.lowercase() + "_continuation" } &&
            !ultraHelper
        ) {
            return null
        }
        // A 120-word note needs little hidden thinking, and the writer waits for it.
        if (intelligenceEffort != null && ultraHelper) return GitHubReasoningEffort.LOW
        // Keep targeted patches and format retries cheap. A full answer rewrite
        // has the same evidence obligations as the original writer.
        if (intelligenceEffort != null &&
            (requestRole == "intelligence-plan" || requestRole == "intelligence-repair" && maxOutputTokens != null && maxOutputTokens <= 2048)
        ) {
            return GitHubReasoningEffort.LOW
        }
        if (intelligenceEffort != null && requestRole == "intelligence-review") {
            return when (intelligenceEffort) {
                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> GitHubReasoningEffort.MAXIMUM
                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP -> GitHubReasoningEffort.HIGH
                else -> GitHubReasoningEffort.LOW
            }
        }
        return when (intelligenceEffort) {
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT,
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST -> GitHubReasoningEffort.LOW
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.MEDIUM, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED -> null
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP -> GitHubReasoningEffort.HIGH
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> GitHubReasoningEffort.MAXIMUM
            null -> null
        }
    }

    /** Saved permissions and supported intensity are separate; no profile mutation is needed. */
    fun reasoningEnabled(legacyEnabled: Boolean): Boolean = when {
        !allowReasoning || reasoningModeOverride == dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF -> false
        reasoningModeOverride == dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON -> true
        profileReasoningPreference != null -> profileReasoningPreference.mode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
        else -> legacyEnabled
    }

    /** Text-only continuation changes tool access, never the accepted reasoning policy. */
    fun withoutTools(): RequestConstraints = copy(allowTools = false, allowGatewayLocalTools = false, nextToolResultReserveTokens = 0)

    fun outputLimit(preferred: Int?): Int? = dev.chungjungsoo.gptmobile.data.context.RequestLimitResolver.output(preferred, maxOutputTokens ?: combined?.let { it.plan?.outputTokens(it.role) }).tokens

    /** Inherited route locks (including saved work) always retain the original routing policy. */
    internal fun pinWorkerRoute(role: String, lockCorrectionRoute: Boolean): RequestConstraints {
        if (lockSelectedRoute || !lockCorrectionRoute && !role.startsWith("ultra-advisor-")) return this
        val rankHost = when (intelligenceEffort) {
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT ->
                role == "primary" || dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.speculative(role)
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> role.startsWith("ultra-advisor-")
            else -> false
        }
        return copy(lockSelectedRoute = true, rankedWorkerRole = role.takeIf { rankHost })
    }
}
