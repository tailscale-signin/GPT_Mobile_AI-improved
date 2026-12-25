package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderRouteTelemetryTest {
    @Test fun onlyEligibleTerminalFailuresCanNarrowRetriesAndNoProbeIsSent() = runBlocking {
        val selected = PlatformV2(name = "Selected", apiUrl = "https://api.openai.com/v1", model = "gpt-4.1")
        val config = ProviderRequestConfig(selected.apiUrl, null, profileRevision = ConfiguredDispatchAuthority.profileRevision(selected))
        val base = ResilientStreamingClient.RetryConfig(maxAttempts = 3)
        var calls = 0
        var failure = true
        val factory = ProviderRouteTelemetry.observe { _, _, _ ->
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                    calls++
                    if (failure) {
                        emit(ProviderEvent.Failed("Timed out", errorCode = "NETWORK_TIMEOUT"))
                    } else {
                        emit(ProviderEvent.TextDelta("A complete answer"))
                        emit(ProviderEvent.Completed)
                    }
                }
            }
        }
        val saved = RequestConstraints(publicSavedChatId = 11)
        suspend fun run(request: RequestConstraints) = factory.open(emptyList(), selected, request).streamRound(emptyList(), emptyList()).toList()
        withContext(ConversationPrivacyContext(11, true)) { run(saved) }
        withContext(ConversationPrivacyContext(11, false)) {
            run(RequestConstraints())
            run(saved.copy(publicSavedChatId = 12))
            run(saved.copy(requireGatewayConversation = true))
            assertEquals(base, ProviderRouteTelemetry.retries(config, base))
            repeat(3) { run(saved) }
            assertEquals(7, calls)
            assertEquals(1, ProviderRouteTelemetry.retries(config, base).maxAttempts)
            assertEquals(base, ProviderRouteTelemetry.retries(config.copy(requireGatewayConversation = true), base))
            assertEquals(base, ProviderRouteTelemetry.retries(config.copy(profileRevision = "other"), base))
            failure = false
            assertEquals(ProviderEvent.Completed, run(saved).last())
            assertEquals(8, calls)
            assertEquals(base, ProviderRouteTelemetry.retries(config, base))
        }
    }
}
