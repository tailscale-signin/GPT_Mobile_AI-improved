package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedTurnTest {
    @Test fun mutableCallerInputsCannotChangeThePreparedProviderRound() = runBlocking {
        val schema = linkedMapOf("type" to JsonPrimitive("object"))
        val arguments = linkedMapOf("path" to JsonPrimitive("Original.kt"))
        val body = linkedMapOf("source" to JsonPrimitive("original source"))
        val note = linkedMapOf("instruction" to JsonPrimitive("retain this blocker"))
        val tools = mutableListOf(AgentToolDefinition("github_read", "Read", JsonObject(schema)))
        val calls = mutableListOf(ProviderEvent.ToolCall("call", "github_read", JsonObject(arguments)).captureProviderInvocation())
        val results = mutableListOf(AgentToolResult("call", ToolResultContent.Json(JsonObject(body)), false, assistMetadata = listOf(JsonObject(note))))
        val exchanges = mutableListOf(AgentToolExchange(calls, results))
        val prepared = PreparedTurn.freeze(tools, exchanges)
        val expected = prepared.plan
        schema["type"] = JsonPrimitive("string")
        arguments["path"] = JsonPrimitive("Changed.kt")
        body["source"] = JsonPrimitive("changed source")
        note["instruction"] = JsonPrimitive("erase the blocker")
        tools.clear()
        calls.clear()
        results.clear()
        exchanges.clear()
        var dispatched = false
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                assertEquals(JsonPrimitive("object"), tools.single().inputSchema["type"])
                assertEquals(JsonPrimitive("Original.kt"), exchanges.single().calls.single().providerInvocation().arguments["path"])
                assertEquals(JsonPrimitive("original source"), ((exchanges.single().results.single().content as ToolResultContent.Json).value as JsonObject)["source"])
                assertEquals(JsonPrimitive("retain this blocker"), exchanges.single().results.single().assistMetadata.single()["instruction"])
                assertEquals(expected, currentCoroutineContext()[PreparedTurnScope]?.plan)
                dispatched = true
                emit(ProviderEvent.Completed)
            }
        }
        assertEquals(listOf(ProviderEvent.Completed), prepared.stream(session).toList())
        assertTrue(dispatched)
        assertThrows(UnsupportedOperationException::class.java) { (prepared.tools as MutableList<AgentToolDefinition>).clear() }
        Unit
    }

    @Test fun continuationOwnsItsVerifiedBatchBeforeCollectionAndRejectsReplacement() = runBlocking {
        val tools = mutableListOf(AgentToolDefinition("read", "Read", buildJsonObject { put("type", "object") }))
        val batch = mutableListOf(exchange("original"))
        val expected = PreparedTurn.freeze(tools, batch)
        val session = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                assertEquals(expected.tools, tools)
                assertEquals(expected.exchanges, exchanges)
                assertEquals(expected.plan, currentCoroutineContext()[PreparedTurnScope]?.plan)
                emit(ProviderEvent.RequestConfigured())
                emit(ProviderEvent.Completed)
            }
        }
        val mounted = PreparedContinuationSession(session, tools, batch)
        tools.clear()
        batch.clear()
        val events = mounted.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, (events.first() as ProviderEvent.RequestConfigured).advertisedToolCount)
        assertThrows(IllegalStateException::class.java) { mounted.streamRound(emptyList(), listOf(exchange("replacement"))) }
        Unit
    }

    @Test fun identityIncludesActualSchemaDocumentationAndDeliveredControlMetadata() {
        val tool = AgentToolDefinition("read", "Read exact source", buildJsonObject { put("type", "object") })
        val exchange = exchange("source")
        val first = PreparedTurn.freeze(listOf(tool), listOf(exchange))
        assertEquals(first.plan, PreparedTurn.freeze(listOf(tool.copy()), listOf(exchange.copy())).plan)
        assertNotEquals(first.plan.schemaSha256, PreparedTurn.freeze(listOf(tool.copy(description = "Different wire instructions")), listOf(exchange)).plan.schemaSha256)
        val annotated = exchange.copy(results = exchange.results.map { it.copy(assistMetadata = listOf(buildJsonObject { put("blocker", "unknown remote outcome") })) })
        assertNotEquals(first.plan.replaySha256, PreparedTurn.freeze(listOf(tool), listOf(annotated)).plan.replaySha256)
        assertNotEquals(first.plan.replaySha256, PreparedTurn.freeze(listOf(tool), listOf(exchange("different source"))).plan.replaySha256)
    }

    @Test fun providerFreezeDoesNotRescanBulkEvidenceOmittedFromReplay() {
        val retained = ToolResultContent.Json(JsonObject(mapOf("unread_source" to JsonArray(List(1000) { JsonPrimitive("source-$it") }))))
        val exchange = exchange("bounded provider excerpt")
        val original = exchange.results.single().copy(retainedContent = retained, traceContent = retained)
        val prepared = PreparedTurn.freeze(emptyList(), listOf(exchange.copy(results = listOf(original))))
        assertSame(retained, prepared.exchanges.single().results.single().retainedContent)
        assertSame(retained, prepared.exchanges.single().results.single().traceContent)
        assertNotNull(prepared.plan)
    }

    private fun exchange(text: String): AgentToolExchange = AgentToolExchange(
        listOf(ProviderEvent.ToolCall("call", "read", buildJsonObject { put("path", "Source.kt") })),
        listOf(AgentToolResult("call", ToolResultContent.Text(text), false))
    )
}
