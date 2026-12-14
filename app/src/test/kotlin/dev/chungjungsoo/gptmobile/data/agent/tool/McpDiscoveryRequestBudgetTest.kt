package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolCallBudgetCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetExceeded
import dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class McpDiscoveryRequestBudgetTest {
    @Test fun deadlineIsRecheckedAfterDurableReservationBeforeHttpSend() = runBlocking {
        var now = 1000L
        var row: JsonObject? = null
        var sends = 0
        val checkpoint = ToolCallBudgetCheckpoint("metadata-reservation-delay", { row }, { value ->
            row = value
            if ((value["metadata_requests"] as? JsonObject)?.get("requests_reserved") == JsonPrimitive(1)) now = 2500
        })
        checkpoint.initialize(1)
        val budget = ToolMetadataBudget(1, 1000, checkpoint) { now }
        val client = HttpClient(
            MockEngine {
                sends++
                respond("ok")
            }
        ) { install(McpDiscoveryRequestBudget) }
        try {
            val failure = withContext(McpDiscoveryRequestScope(budget)) { runCatching { client.get("https://metadata.example/catalogue") }.exceptionOrNull() }
            assertEquals("TOOL_METADATA_DEADLINE_REACHED", failure!!.metadataBudgetFailure()?.code)
            assertEquals(0, sends)
            assertEquals(1, budget.snapshot().used)
        } finally {
            client.close()
        }
    }

    @Test fun physicalMetadataRetriesSpendTheSameOwnerBeforeEachEngineSend() = runBlocking {
        var sends = 0
        var responses = 0
        val budget = ToolMetadataBudget(2, 10_000) { 1000 }
        val client = HttpClient(
            MockEngine {
                sends++
                respond("unavailable", HttpStatusCode.ServiceUnavailable).also { responses++ }
            }
        ) {
            install(McpDiscoveryRequestBudget)
            install(HttpRequestRetry) {
                maxRetries = 3
                retryOnServerErrors()
                constantDelay(1, randomizationMs = 0, respectRetryAfterHeader = false)
            }
        }
        try {
            val failure = withContext(McpDiscoveryRequestScope(budget)) { runCatching { client.get("https://metadata.example/catalogue") }.exceptionOrNull() }
            assertEquals(2, sends)
            assertEquals(2, responses)
            assertEquals(2, budget.snapshot().used)
            assertEquals("TOOL_METADATA_REQUEST_LIMIT", failure!!.metadataBudgetFailure()?.code)
        } finally {
            client.close()
        }
    }

    @Test fun explicitRequestBindingSurvivesAnSdkCoroutineWithoutAnAmbientOwner() = runBlocking {
        var sends = 0
        val budget = ToolMetadataBudget(1, 10_000) { 1000 }
        val owner = McpDiscoveryRequestScope(budget)
        val client = HttpClient(
            MockEngine {
                sends++
                respond("ok")
            }
        ) { install(McpDiscoveryRequestBudget) }
        try {
            client.get("https://metadata.example/catalogue") { markMcpDiscoveryRequest(this, owner) }
            val failure = runCatching { client.get("https://metadata.example/catalogue") { markMcpDiscoveryRequest(this, owner) } }.exceptionOrNull()
            assertTrue(failure is ToolMetadataBudgetExceeded)
            assertEquals(1, sends)
            assertEquals(1, budget.snapshot().used)
        } finally {
            client.close()
        }
    }

    @Test fun anInheritedProducerOwnerSurvivesAChildBudgetAndAnExpiredDeadlineRejectsBeforeSending() = runBlocking {
        var now = 1000L
        var sends = 0
        val original = ToolMetadataBudget(2, 1000) { now }
        val owner = McpDiscoveryRequestScope(original)
        val child = ToolMetadataBudget(256, 60_000) { now }
        assertSame(owner, McpDiscoveryRequestScope.capture(owner + ToolMetadataBudgetScope(child)))
        original.narrowDeadline(100)
        now = 1100
        val client = HttpClient(
            MockEngine {
                sends++
                respond("ok")
            }
        ) { install(McpDiscoveryRequestBudget) }
        try {
            val failure = withContext(owner) { runCatching { client.get("https://metadata.example/catalogue") }.exceptionOrNull() }
            assertEquals("TOOL_METADATA_DEADLINE_REACHED", failure!!.metadataBudgetFailure()?.code)
            assertEquals(0, sends)
            assertEquals(0, original.snapshot().used)
            assertEquals(0, child.snapshot().used)
        } finally {
            client.close()
        }
    }
}
