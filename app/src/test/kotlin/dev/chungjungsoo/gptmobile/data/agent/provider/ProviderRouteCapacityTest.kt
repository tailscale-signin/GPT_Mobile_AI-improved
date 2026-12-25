package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.ContextBudgetService
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.EngineeringAdaptivePolicy
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityObservation
import dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityStatus
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReplayAllowance
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.context.ToolOmissionReason
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRouteCapacityTest {
    private val profile = PlatformV2(uid = "selected", name = "Fixture", compatibleType = ClientType.LLAMA, model = "exact-model", apiUrl = "https://fixture.invalid/v1")
    private val readiness = ReasoningCapabilityObservation("selected", "exact-model", ReasoningMode.AUTO, ReasoningCapabilityStatus.SUPPORTED, "configuration", "runtime", 100L, null, true, true, verifiedContextTokens = 5632)

    @Test fun verifiedSmallRouteBoundsToolAndHistoryPlanningBeforeSerialization() {
        val configured = TokenBudgetSettings()
        val context = ProviderRouteCapacity.primaryContext(profile, configured, readiness, githubMode = true)
        assertEquals(5632, context)
        val settings = configured.copy(contextTokens = context, outputTokens = GitHubReasoningPolicy.outputBudget(context, configured.outputTokens, profile.maxTokens))
        val current = ConversationTurn(MessageV2(content = "Inspect this repository and summarize its checks.", platformType = null), null, true)
        val history = ConversationTurn(MessageV2(content = "Previous work ".repeat(3000), platformType = null), null, false)
        val small = AgentToolDefinition("github_context", "Read repository status.", buildJsonObject {})
        val oversized = AgentToolDefinition("large_optional_catalog", "Capability details ".repeat(3000), buildJsonObject {})
        val plan = ContextBudgetService.plan(listOf(history, current), "Preserve the user's task and authorized scope.", listOf(small, oversized), settings)

        assertEquals(listOf(current), plan.turns)
        assertEquals(listOf(small), plan.tools)
        assertEquals(ToolOmissionReason.CONTEXT_BUDGET, plan.toolOmissions[oversized.name])
        assertEquals(1877, plan.outputTokens)
        assertTrue(plan.promptTokens + requireNotNull(plan.outputTokens) + plan.toolResultBytes / 3 + 256 <= context)
        assertTrue(plan.notice.contains("1 earlier turns and 1 tools omitted"))
    }

    @Test fun unverifiedOrDifferentSelectionCannotSupplyAPlanningCapacity() {
        val configured = TokenBudgetSettings()
        for (observation in listOf(null, readiness.copy(routeVerified = false), readiness.copy(profileUid = "other"), readiness.copy(model = "other"), readiness.copy(verifiedContextTokens = 0))) {
            assertEquals(32768, ProviderRouteCapacity.primaryContext(profile, configured, observation, githubMode = true))
        }
        assertEquals(Int.MAX_VALUE, ProviderRouteCapacity.primaryContext(profile, configured, null, githubMode = false))
    }

    @Test fun verifiedCapacityNeverExpandsConfiguredCeilingsOrChangesTheSelectedProfile() {
        val configured = TokenBudgetSettings(contextTokens = 4096, outputTokens = 512, profileContextCeilings = mapOf(profile.uid to 2048))
        assertEquals(2048, ProviderRouteCapacity.primaryContext(profile, configured, readiness, githubMode = true))
        assertEquals(4096, configured.contextTokens)
        assertEquals(512, configured.outputTokens)
        assertEquals("exact-model", profile.model)
    }

    @Test fun planningDecisionRetainsTheConsumedRouteAndTheConfiguredCeilingSeparately() {
        val decision = ProviderRouteCapacity.primaryContextDecision(profile, TokenBudgetSettings(contextTokens = 8192), readiness, githubMode = true)
        assertEquals(5632, decision.tokens)
        assertEquals(8192, decision.configuredTokens)
        assertEquals(5632, decision.verifiedRouteTokens)
        assertEquals(null, decision.catalogTokens)
        assertEquals(CapacityProvenance.VERIFIED_ROUTE, decision.provenance)
        val configured = ProviderRouteCapacity.primaryContextDecision(profile, TokenBudgetSettings(contextTokens = 4096, profileContextCeilings = mapOf(profile.uid to 2048)), readiness, githubMode = true)
        assertEquals(2048, configured.tokens)
        assertEquals(2048, configured.configuredTokens)
        assertEquals(5632, configured.verifiedRouteTokens)
        assertEquals(CapacityProvenance.DECLARED, configured.provenance)
    }

    @Test fun absentOrForeignRouteCapacityRemainsUnobservedInTheDecisionEvidence() {
        for (observation in listOf(null, readiness.copy(routeVerified = false), readiness.copy(profileUid = "other"), readiness.copy(model = "other"))) {
            val decision = ProviderRouteCapacity.primaryContextDecision(profile, TokenBudgetSettings(), observation, githubMode = true)
            assertEquals(32768, decision.tokens)
            assertEquals(null, decision.configuredTokens)
            assertEquals(null, decision.verifiedRouteTokens)
            assertEquals(CapacityProvenance.CONSERVATIVE_POLICY, decision.provenance)
        }
        val unknown = ProviderRouteCapacity.primaryContextDecision(profile, TokenBudgetSettings(), null, githubMode = false)
        assertEquals(Int.MAX_VALUE, unknown.tokens)
        assertEquals(CapacityProvenance.UNKNOWN, unknown.provenance)
    }

    @Test fun gitHubWorkOnAnUnlistedHostedModelGetsAWindowItCanStartIn() {
        for (type in listOf(ClientType.OPENROUTER, ClientType.OPENAI, ClientType.ANTHROPIC, ClientType.GOOGLE, ClientType.GROQ, ClientType.NVIDIA, ClientType.CUSTOM)) {
            val hosted = profile.copy(compatibleType = type, model = "fixture/unlisted-model")
            val decision = ProviderRouteCapacity.primaryContextDecision(hosted, TokenBudgetSettings(), null, githubMode = true)
            assertEquals(type.name, 32_768, decision.tokens)
            assertEquals("An assumption is never reported as a measured limit", CapacityProvenance.CONSERVATIVE_POLICY, decision.provenance)
            assertEquals(null, decision.catalogTokens)
            val chosen = TokenBudgetSettings(contextTokens = 8192)
            assertEquals("The user's own limit still wins", 8192, ProviderRouteCapacity.primaryContext(hosted, chosen, null, githubMode = true))
            assertEquals(Int.MAX_VALUE, ProviderRouteCapacity.primaryContext(hosted, TokenBudgetSettings(), null, githubMode = false))
        }
        for (type in listOf(ClientType.LITERT_LM, ClientType.OLLAMA)) {
            assertEquals(type.name, Int.MAX_VALUE, ProviderRouteCapacity.primaryContext(profile.copy(compatibleType = type), TokenBudgetSettings(), null, githubMode = true))
        }
    }

    /** #4195: 4,557 tokens of instructions and a 23-token question were refused before anything was sent. */
    @Test fun anOrdinaryChatThatNeedsAToolStartsOnAHostedModelOfUnknownSize() {
        val hosted = profile.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "fixture/unlisted-model")
        val configured = TokenBudgetSettings(outputTokens = 12_000)
        val question = ConversationTurn(MessageV2(content = "q".repeat(20), platformType = null), null, true)
        val search = AgentToolDefinition("web_search", "Search the web.", buildJsonObject {})
        fun plan(budget: TokenBudgetSettings) = ContextBudgetService.plan(listOf(question), "s".repeat(4_557 * 3), listOf(search), budget)

        val decision = ProviderRouteCapacity.primaryContextDecision(hosted, configured, null, githubMode = false)
        assertEquals("A chat without tools keeps its unknown size", Int.MAX_VALUE, decision.tokens)
        assertEquals(32_768, decision.unknownToolWindow)
        assertTrue(runCatching { plan(ReplayAllowance.conservativeToolPlanningBudget(configured, true)) }.exceptionOrNull() is RequestCapacityException)

        val budget = ReplayAllowance.conservativeToolPlanningBudget(configured, true, decision.unknownToolWindow)
        assertEquals("The requested reply length is kept", 12_000, budget.outputTokens)
        assertEquals(CapacityProvenance.CONSERVATIVE_POLICY, decision.toolPlanningProvenance(Int.MAX_VALUE, budget.contextTokens))
        assertEquals(listOf(search), plan(budget).tools)
        assertEquals(budget, EngineeringAdaptivePolicy.forResolvedTools(null, "question", configured, decision.tokens, false, true, 1, decision.unknownToolWindow))
        assertEquals("Without a callable tool nothing is assumed", configured, ReplayAllowance.conservativeToolPlanningBudget(configured, false, decision.unknownToolWindow))
        for (type in listOf(ClientType.LITERT_LM, ClientType.OLLAMA, ClientType.LLAMA)) {
            val local = ProviderRouteCapacity.primaryContextDecision(profile.copy(compatibleType = type), configured, null, githubMode = false)
            assertEquals(type.name, ReplayAllowance.UNKNOWN_TOOL_CONTEXT, local.unknownToolWindow)
        }
    }

    @Test fun anExpiredCatalogStillInformsPlanningWithoutBecomingALimit() {
        val now = System.currentTimeMillis()
        val hosted = profile.copy(compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "~fixture/flash-latest")
        fun plan(context: Int, age: Long): ProviderRouteCapacity.PrimaryContextDecision {
            OpenRouterCatalogLimits.remember(emptyList())
            OpenRouterCatalogLimits.rememberContexts(listOf(OpenRouterModelItem(hosted.model, contextLength = context)), now - age, now)
            return ProviderRouteCapacity.primaryContextDecision(hosted, TokenBudgetSettings(), null, githubMode = true)
        }
        try {
            val day = 24 * 3_600_000L
            assertEquals(65_536, plan(1_048_576, day).tokens)
            assertEquals(CapacityProvenance.CONSERVATIVE_POLICY, plan(1_048_576, day).provenance)
            assertEquals(16_384, plan(16_384, day).tokens)
            assertEquals("After 30 days the record is no longer used", 32_768, plan(16_384, 31 * day).tokens)
        } finally {
            OpenRouterCatalogLimits.remember(emptyList())
        }
    }
}
