package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.net.SocketTimeoutException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSelectedProviderDispatchTest {
    @Test fun everyGithubRoleKeepsSelectedLlamaIdentityOnFailureWithoutOpeningCloudOrLocalAlternatives() = runBlocking {
        val selected = PlatformV2(name = "Gateway default", uid = "selected", compatibleType = ClientType.LLAMA, apiUrl = "http://100.64.0.2:8090/v1", model = "")
        val opened = mutableListOf<String>()
        var streams = 0
        val forbidden = RemoteProviderSessionFactory { _, _, _ -> error("An alternative provider was opened") }
        val compatible = RemoteProviderSessionFactory { _, profile, request ->
            assertSame(selected, profile)
            assertEquals("", profile.model)
            opened += requireNotNull(request.requestRole)
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                    streams++
                    throw SocketTimeoutException("selected endpoint")
                }
            }
        }
        val dispatcher = ProviderSessionDispatcher(forbidden, compatible, forbidden, forbidden) { _, _, _, _ -> error("An on-device alternative was opened") }
        val roles = listOf("primary", "github-progress-summary", "github-read-replan", "github-final-explanation", "github-output-continuation", "github-visible-output-repair", "reviewer")
        for (role in roles) {
            val result = runCatching {
                dispatcher.openSession(emptyList(), selected, RequestConstraints(requestRole = role, allowTools = false), localOptions = { error("Local preparation must remain lazy") }).streamRound(emptyList(), emptyList()).toList()
            }
            assertTrue(result.exceptionOrNull() is SocketTimeoutException)
        }
        assertEquals(roles, opened)
        assertEquals(roles.size, streams)
    }
}
