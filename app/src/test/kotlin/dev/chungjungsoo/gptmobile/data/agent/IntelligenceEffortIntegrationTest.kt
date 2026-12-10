package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.github.GitHubIntelligenceLevel
import dev.chungjungsoo.gptmobile.data.github.GitHubReasoningEffort
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycle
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
    fun optionalSliderCannotOverrideExplicitOrEngineeringReasoning() {
        val automatic = RequestConstraints(intelligenceEffort = IntelligenceEffort.INSTANT)
        val explicitOn = automatic.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON)
        val engineering = automatic.copy(maximizeReasoning = true)
        val github = automatic.copy(gitHubEffort = GitHubReasoningEffort.HIGH)
        assertEquals(GitHubReasoningEffort.LOW, automatic.preferredIntelligenceEffort())
        assertNull(explicitOn.preferredIntelligenceEffort())
        assertNull(engineering.preferredIntelligenceEffort())
        assertNull(github.preferredIntelligenceEffort())
        assertEquals(IntelligenceEffort.INSTANT, engineering.intelligenceEffort)
        assertEquals("high", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.requestedOpenAiEffort("gpt-5", engineering))
        assertEquals("high", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.requestedOpenAiEffort("gpt-5", github))
        assertEquals("medium", dev.chungjungsoo.gptmobile.data.agent.provider.GitHubReasoningPolicy.requestedOpenAiEffort("gpt-5", explicitOn))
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
}
