package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveLevel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IntelligenceEffortIntegrationTest {
    @Test
    fun oldAndAcceptedConfigurationsRemainDistinct() {
        val old = Json.decodeFromString(ChatMcpToolConfig.serializer(), "{}")
        assertNull(old.intelligenceEffort)
        val selected = old.copy(intelligenceEffort = IntelligenceEffort.PRO, allToolsDisabled = true)
        val restored = Json.decodeFromString(ChatMcpToolConfig.serializer(), Json.encodeToString(ChatMcpToolConfig.serializer(), selected))
        assertEquals(selected, restored)
        assertEquals(false, restored.isToolEnabled("web_search"))
        assertNull(old.intelligenceEffort)
    }

    @Test
    fun explicitRestrictionsAndHelpersRetainTheirPrecedence() {
        val selected = RequestConstraints(intelligenceEffort = IntelligenceEffort.PRO)
        assertEquals(GitHubReasoningEffort.MAXIMUM, selected.preferredIntelligenceEffort())
        assertNull(selected.copy(allowReasoning = false).preferredIntelligenceEffort())
        assertNull(selected.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF).preferredIntelligenceEffort())
        assertNull(selected.forRole("github-claim-extraction").preferredIntelligenceEffort())
        assertNull(RequestConstraints(allowTools = false, allowReasoning = false, sourceTranslation = true, intelligenceEffort = IntelligenceEffort.PRO).preferredIntelligenceEffort())
        assertNull(RequestConstraints(intelligenceEffort = IntelligenceEffort.BALANCED).preferredIntelligenceEffort())
    }

    @Test
    fun onKeepsSliderIntensityAndEngineeringKeepsItsOwnPolicy() {
        val automatic = RequestConstraints(intelligenceEffort = IntelligenceEffort.INSTANT)
        val explicitOn = automatic.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON)
        val engineering = automatic.copy(maximizeReasoning = true)
        val github = automatic.copy(gitHubEffort = GitHubReasoningEffort.HIGH)
        assertEquals(GitHubReasoningEffort.LOW, automatic.preferredIntelligenceEffort())
        assertEquals(GitHubReasoningEffort.LOW, explicitOn.preferredIntelligenceEffort())
        assertNull(engineering.preferredIntelligenceEffort())
        assertNull(github.preferredIntelligenceEffort())
        assertEquals(IntelligenceEffort.INSTANT, engineering.intelligenceEffort)
        assertEquals("high", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.requestedOpenAiEffort("gpt-5", engineering))
        assertEquals("high", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.requestedOpenAiEffort("gpt-5", github))
        assertEquals("low", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.requestedOpenAiEffort("gpt-5", explicitOn))
    }

    @Test
    fun routerOptionalEffortRequiresExactAdvertisedControlAndNoFallbackCandidates() {
        val advertised = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits.Limits(
            context = 32768,
            output = 8192,
            reasoningControlAdvertised = true,
            reasoningEfforts = setOf("low", "high", "xhigh")
        )
        val expected = listOf("low", "low", null, "high", "xhigh", "xhigh", null)
        for ((index, effort) in IntelligenceEffort.entries.withIndex()) {
            val constraints = RequestConstraints(intelligenceEffort = effort, maxOutputTokens = 4096, allowTools = false)
            fun selected(limits: dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits.Limits?, fallback: Boolean = false) =
                dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.adaptiveRouterEffort(constraints, limits, fallback)
            assertEquals(expected[index], selected(advertised))
            assertNull(selected(null))
            assertNull(selected(advertised, fallback = true))
            assertNull(selected(advertised.copy(reasoningControlAdvertised = false)))
            assertEquals(if (effort == IntelligenceEffort.MEDIUM) "medium" else null, selected(advertised.copy(reasoningEfforts = setOf("medium"))))
            if (effort == IntelligenceEffort.DEEP || effort.isProOrUltra) {
                assertNull(selected(advertised.copy(reasoningEfforts = setOf("low", "minimal"))))
            }
            assertEquals(4096, constraints.outputLimit(8192))
            assertEquals(effort, constraints.intelligenceEffort)
            assertEquals(false, constraints.allowTools)
        }
        val instant = RequestConstraints(intelligenceEffort = IntelligenceEffort.INSTANT)
        val minimalOnly = advertised.copy(reasoningEfforts = setOf("minimal"))
        assertEquals("minimal", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.adaptiveRouterEffort(instant, minimalOnly, false))
        val engineering = instant.copy(gitHubEffort = GitHubReasoningEffort.HIGH)
        val policy = dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy
        assertNull(engineering.preferredIntelligenceEffort())
        assertEquals("high", policy.adaptiveRouterEffort(engineering, advertised, false))
        assertNull(policy.adaptiveRouterEffort(engineering, advertised, true))
        assertNull(policy.adaptiveRouterEffort(engineering, minimalOnly, false))
        assertNull(policy.adaptiveRouterEffort(engineering.copy(allowReasoning = false), advertised, false))
        val pro = instant.copy(intelligenceEffort = IntelligenceEffort.PRO)
        assertEquals("high", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.adaptiveRouterEffort(pro, advertised.copy(reasoningEfforts = setOf("high")), false))
        for (restricted in listOf(
            instant.copy(allowReasoning = false),
            instant.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF),
            instant.copy(maximizeReasoning = true),
            instant.forRole("github-claim-extraction")
        )) {
            assertNull(dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.adaptiveRouterEffort(restricted, advertised, false))
        }
    }

    @Test
    fun requiredEngineeringIsNotReducedToInstantLookup() {
        val saved = GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE
        assertEquals(saved, saved.forEffort(null, "Test all GitHub tools"))
        assertEquals(saved, saved.forEffort(IntelligenceEffort.INSTANT, ""))
        assertEquals(GitHubIntelligenceLevel.INTELLIGENT, saved.forEffort(IntelligenceEffort.INSTANT, "Test all GitHub tools"))
        assertEquals(GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE, saved.forEffort(IntelligenceEffort.PRO, "Test all GitHub tools"))
    }

    @Test
    fun deletingConversationDoesNotLeaveEffortUnderReusableId() {
        val settings = AppFeatureSettings(conversationIntelligenceEffort = mapOf(4 to IntelligenceEffort.DEEP, 5 to IntelligenceEffort.PRO))
        assertEquals(mapOf(5 to IntelligenceEffort.PRO), ConversationCombinedLifecycle.delete(settings, 4).conversationIntelligenceEffort)
    }

    @Test
    fun sharedLevelsResolveCombinedGatewayAndGitHubControls() {
        val legacy = GitHubIntelligenceLevel.DEEP_ENGINEERING
        assertEquals(listOf(0, 25, 50, 75, 100, 100, 38), IntelligenceEffort.entries.map { it.combinedStop })
        assertEquals(
            listOf("instant", "medium", "high", "extra_high", "pro", "ultra", "medium"),
            IntelligenceEffort.entries.map { it.gatewayExclusiveLevel() }
        )
        assertEquals(legacy, legacy.forControls(null))
        assertEquals(
            listOf(
                GitHubIntelligenceLevel.INSTANT,
                GitHubIntelligenceLevel.INTELLIGENT,
                GitHubIntelligenceLevel.INTELLIGENT,
                GitHubIntelligenceLevel.DEEP_ENGINEERING,
                GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE,
                GitHubIntelligenceLevel.MAXIMUM_INTELLIGENCE,
                GitHubIntelligenceLevel.INTELLIGENT
            ),
            IntelligenceEffort.entries.map { legacy.forControls(it) }
        )
    }

    @Test
    fun githubReasoningUsesSelectedEffortWithoutReducingEngineeringRequirements() {
        val expected = listOf(
            GitHubReasoningEffort.LOW,
            GitHubReasoningEffort.LOW,
            GitHubReasoningEffort.MEDIUM,
            GitHubReasoningEffort.HIGH,
            GitHubReasoningEffort.MAXIMUM,
            GitHubReasoningEffort.MAXIMUM,
            GitHubReasoningEffort.MEDIUM
        )
        val investigation = dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringStrategy(
            GitHubIntelligenceLevel.INTELLIGENT,
            dev.chungjungsoo.gptmobile.data.github.GitHubTaskComplexity.INVESTIGATION
        )
        assertEquals(expected, IntelligenceEffort.entries.map { investigation.copy(selectedEffort = it).effort })
        val engineering = investigation.copy(complexity = dev.chungjungsoo.gptmobile.data.github.GitHubTaskComplexity.ENGINEERING)
        assertEquals(GitHubReasoningEffort.HIGH, engineering.copy(selectedEffort = IntelligenceEffort.INSTANT).effort)
    }
}
