package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileReasoningDispatchTest {
    private val session = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = emptyFlow()
    }

    @Test fun acceptedPreferencesReachAllProvidersAndChildrenWithoutMutatingProfileIdentity() = runBlocking {
        val automatic = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
        for (type in ClientType.entries) {
            val platform = PlatformV2(name = "selected", uid = "profile", compatibleType = type, reasoning = false)
            val received = mutableListOf<RequestConstraints>()
            val remote = RemoteProviderSessionFactory { _, actual, constraints ->
                assertSame(platform, actual)
                received += constraints
                session
            }
            val dispatcher = ProviderSessionDispatcher(remote, remote, remote, remote) { _, actual, constraints, _ ->
                assertSame(platform, actual)
                received += constraints
                session
            }
            withContext(AcceptedIntelligenceEffortScope(IntelligenceEffort.PRO, mapOf("profile" to automatic))) {
                for (role in listOf("primary", "delegate", "research-review", "reviewer", "intelligence-review")) {
                    dispatcher.openSession(emptyList(), platform, RequestConstraints(requestRole = role))
                }
            }
            for (constraints in received) {
                assertEquals(automatic, constraints.profileReasoningPreference)
                assertEquals(ReasoningMode.AUTO, constraints.reasoningModeOverride)
                assertEquals("PROFILE_USER", constraints.reasoningPreferenceSource)
                assertTrue(constraints.allowReasoning)
                assertTrue(constraints.reasoningEnabled(false))
            }
        }
    }

    @Test fun conversationOffAndHardRestrictionsStillOverrideAcceptedFollowSlider() = runBlocking {
        val received = mutableListOf<RequestConstraints>()
        val remote = RemoteProviderSessionFactory { _, _, constraints ->
            received += constraints
            session
        }
        val dispatcher = ProviderSessionDispatcher(remote, remote, remote, remote) { _, _, constraints, _ ->
            received += constraints
            session
        }
        val preference = ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
        withContext(AcceptedIntelligenceEffortScope(IntelligenceEffort.PRO, mapOf("profile" to preference))) {
            val profile = PlatformV2(name = "selected", uid = "profile", reasoning = true)
            dispatcher.openSession(emptyList(), profile, RequestConstraints(reasoningModeOverride = ReasoningMode.OFF, maximizeReasoning = true))
            dispatcher.openSession(emptyList(), profile, RequestConstraints(reasoningModeOverride = ReasoningMode.ON, allowReasoning = false))
        }
        assertEquals(listOf("CONVERSATION_OFF", "REQUEST_RESTRICTION"), received.map { it.reasoningPreferenceSource })
        received.forEach {
            assertFalse(it.allowReasoning)
            assertFalse(it.maximizeReasoning)
            assertEquals(ReasoningMode.OFF, it.reasoningModeOverride)
        }
    }
}
