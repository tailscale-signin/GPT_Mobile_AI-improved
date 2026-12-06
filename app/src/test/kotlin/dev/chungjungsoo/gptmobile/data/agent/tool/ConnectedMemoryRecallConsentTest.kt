package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.context.withRequestAuthorization
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSettings
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectedMemoryRecallConsentTest {
    @Test fun connectedOnlyEvidenceIsRevalidatedAtTheProviderBoundaryIncludingRegrant() = runBlocking {
        for (mode in listOf("allowed", "disabled", "regranted", "scope_changed", "connection_removed", "connector_revoked")) {
            val fixture = Fixture()
            fixture.consent.beginRecall()
            val brief = ConnectedMemoryRecall.recall(listOf(fixture.tool), "My report preferences", fixture.snapshot.settings, "turn", fixture.consent::isCurrent)
            assertTrue(brief.contains("Private connected memory"))
            var dispatched = 0
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                    when (mode) {
                        "disabled" -> fixture.snapshot = fixture.snapshot.copy(enabled = false)
                        "regranted" -> fixture.generation = "0:3"
                        "scope_changed" -> fixture.snapshot = fixture.snapshot.copy(settings = fixture.snapshot.settings.copy(externalMemoryScopes = mapOf("memory" to "another-scope")))
                        "connection_removed" -> fixture.snapshot = fixture.snapshot.copy(settings = fixture.snapshot.settings.copy(externalMemoryConnections = emptySet()))
                        "connector_revoked" -> fixture.connectorAllowed = false
                    }
                    requireNotNull(currentCoroutineContext()[RequestAuthorizationGuard]).validate()
                    dispatched++
                    emit(ProviderEvent.TextDelta("Delivered authorized evidence"))
                }
            }
            val outcome = runCatching { provider.withRequestAuthorization(fixture.consent.revision, validate = fixture.consent::validatePrepared).streamRound(emptyList(), emptyList()).toList() }
            assertEquals(mode, 1, fixture.reads)
            if (mode == "allowed") {
                assertTrue(outcome.toString(), outcome.isSuccess)
                assertEquals(1, dispatched)
            } else {
                assertTrue("$mode: $outcome", outcome.exceptionOrNull()?.message?.startsWith("MEMORY_STALE: Connected memory") == true)
                assertEquals(mode, 0, dispatched)
            }
        }
    }

    @Test fun suspendedConnectorCheckCannotAcceptARegrantAfterTheSettingsRead() = runBlocking {
        val fixture = Fixture()
        fixture.consent.beginRecall()
        fixture.onConnectorCheck = {
            yield()
            fixture.generation = "0:3"
        }
        val failure = runCatching { fixture.consent.validatePrepared() }.exceptionOrNull()
        assertTrue(failure?.message?.startsWith("MEMORY_STALE: Connected memory") == true)
    }

    @Test fun aPathThatNeverStartsConnectedRecallDoesNotAcquireItsConsentFence() = runBlocking {
        val fixture = Fixture()
        fixture.snapshot = fixture.snapshot.copy(enabled = false)
        fixture.generation = "0:2"
        fixture.consent.validatePrepared()
        assertEquals(0, fixture.reads)
    }

    @Test fun cancellationWhileRecheckingAConnectorRemainsCancellation() = runBlocking {
        val fixture = Fixture()
        fixture.consent.beginRecall()
        fixture.onConnectorCheck = { throw CancellationException("Cancelled") }
        assertTrue(runCatching { fixture.consent.validatePrepared() }.exceptionOrNull() is CancellationException)
    }

    private class Fixture {
        var snapshot = FactVaultSnapshot(enabled = true, settings = FactVaultSettings(externalRecallEnabled = true, allowCloudRecall = true, externalMemoryConnections = setOf("memory"), externalMemoryScopes = mapOf("memory" to "project")))
        var generation = "0:1"
        var reads = 0
        var connectorAllowed = true
        var onConnectorCheck: suspend () -> Unit = {}
        val tool = ResolvedAgentTool(
            object : AgentTool {
                override val definition = AgentToolDefinition("memory_search", "", Json.parseToJsonElement("""{"properties":{"query":{"type":"string"},"user_id":{"type":"string"}},"required":["query"]}""").jsonObject)
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    reads++
                    return AgentToolResult(callId, ToolResultContent.Text("Private connected memory"), false)
                }
            },
            "memory",
            "Memory",
            "search_memories",
            "memory_search",
            canReuseResult = {
                onConnectorCheck()
                connectorAllowed
            }
        )
        val consent = ConnectedMemoryRecallConsent(generation, snapshot.settings, listOf(tool), { snapshot }, { generation })
    }
}
