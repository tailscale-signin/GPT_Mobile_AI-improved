package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class ProviderGenerationAdmissionSessionTest {
    @Test fun defaultSessionLeavesTheOptionalAuthorizedCatalogUnread() = runBlocking {
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Catalog planning cannot invoke generation")
        }.withProviderGenerationAdmission { error("Catalog planning cannot invoke provider admission") }
        assertNull(provider.requiredToolAction { error("No evidence-owned prerequisite requests a catalog") })
    }

    @Test fun retainedActionSkipsGenerationButEveryActualRoundRechecksTheOriginalGate() = runBlocking {
        val read = ProviderEvent.ToolCall("retained-read", "github_context", buildJsonObject { put("action", "status") })
        var generations = 0
        var checks = 0
        var allowed = false
        val denied = ProviderEvent.Failed(
            "Provider quota is unavailable",
            errorCode = "BILLING_UNAVAILABLE",
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                put("provider_budget_kind", "PROVIDER_QUOTA")
                put("original_http_status", 429)
                put("dispatched", false)
            }
        )
        val provider = object : AgentProviderSession {
            override suspend fun requiredToolAction(authorized: () -> List<AgentToolDefinition>) = read
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                generations++
                emit(ProviderEvent.TextDelta("Observed answer"))
                emit(ProviderEvent.Completed)
            }
        }.withProviderGenerationAdmission {
            checks++
            if (allowed) null else denied
        }
        assertEquals(read, provider.requiredToolAction { emptyList() })
        assertEquals(read, provider.requiredToolAction { error("The retained action does not require catalog materialization") })
        val prepared = provider.streamRound(emptyList(), emptyList())
        assertEquals(0, checks)
        assertEquals(0, generations)
        assertSame(denied, prepared.toList().single())
        assertEquals(1, checks)
        assertEquals(0, generations)
        allowed = true
        assertEquals(listOf(ProviderEvent.TextDelta("Observed answer"), ProviderEvent.Completed), provider.streamRound(emptyList(), emptyList()).toList())
        assertEquals(2, checks)
        assertEquals(1, generations)
        allowed = false
        assertSame(denied, provider.streamRound(emptyList(), emptyList()).toList().single())
        assertEquals(3, checks)
        assertEquals(1, generations)
    }

    @Test fun cancellationOfAdmissionNeverEntersTheProviderOrBecomesAQuotaFailure() = runBlocking {
        val cancelled = CancellationException("Owner changed")
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Cancelled admission cannot invoke generation")
        }.withProviderGenerationAdmission { throw cancelled }
        try {
            provider.streamRound(emptyList(), emptyList()).toList()
            fail("Cancellation must propagate")
        } catch (observed: CancellationException) {
            assertSame(cancelled, observed)
        }
    }
}
