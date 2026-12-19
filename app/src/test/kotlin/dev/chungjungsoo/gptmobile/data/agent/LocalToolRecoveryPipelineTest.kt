package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.LocalPromptToolBridge
import dev.chungjungsoo.gptmobile.data.agent.provider.LocalPromptToolOutput
import dev.chungjungsoo.gptmobile.data.agent.provider.PromptToolParseResult
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Production protocol/runner qualification; these fixtures do not qualify a physical model artifact. */
class LocalToolRecoveryPipelineTest {
    private val read = AgentToolDefinition(
        "read_recovery_context",
        "Read retained authorized evidence",
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("properties", buildJsonObject { put("offset", buildJsonObject { put("type", "integer") }) })
        }
    )

    private fun decoded(id: String, name: String, arguments: JsonObject, allowed: List<AgentToolDefinition>): ProviderEvent.ToolCall {
        val raw = buildJsonObject {
            put("type", "tool_call")
            put("name", name)
            put("arguments", arguments)
        }.toString()
        val output = LocalPromptToolOutput()
        raw.chunked(3).forEach { assertEquals("Control frames cannot escape into visible answer text", "", output.accept(it)) }
        val parsed = LocalPromptToolBridge.parseResult(output.buffered(), allowed.map { it.name }.toSet())
        assertTrue(parsed.toString(), parsed is PromptToolParseResult.Call)
        val call = (parsed as PromptToolParseResult.Call).value
        return ProviderEvent.ToolCall(id, call.name, Json.parseToJsonElement(call.argumentsJson).jsonObject)
    }

    @Test fun splitEncodedSelectorTraversesCanonicalizationAndRunnerBeforeOneAuthorizedRead() = runTest {
        var executed = 0
        var coldAcquisitions = 0
        val operation = object : AgentTool {
            override val definition = read
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executed++
                assertEquals(JsonPrimitive(0), arguments["offset"])
                return AgentToolResult(callId, ToolResultContent.Text("Retained authorized source evidence"), false)
            }
        }
        val catalog = ProgressiveToolCatalog(listOf(read), "continue", acquireCold = { _, _ ->
            coldAcquisitions++
            error("A local selector must never open a connection")
        })
        val original = buildJsonObject {
            put("action", "names")
            put("names", JsonArray(listOf(JsonPrimitive(read.name))).toString())
        }
        var rounds = 0
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                when (++rounds) {
                    1 -> emit(decoded("select", catalog.definition.name, original, tools))
                    2 -> {
                        val selection = exchanges.last().results.single()
                        assertFalse(selection.isError)
                        assertFalse(selection.dispatched)
                        assertTrue(tools.any { it.name == read.name })
                        emit(decoded("read", read.name, buildJsonObject { put("offset", 0) }, tools))
                    }
                    else -> emit(ProviderEvent.TextDelta("The selected retained evidence was read."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 5, maxToolCalls = 3))
            .run(provider.withToolCatalog(catalog), listOf(operation, catalog)).toList()
        val results = events.filterIsInstance<AgentRunEvent.ToolFinished>()
        assertEquals(2, results.size)
        assertEquals(original, results.first().call.arguments)
        assertEquals(
            buildJsonObject {
                put("names", JsonArray(listOf(JsonPrimitive(read.name))))
                put("catalog_only", true)
            },
            results.first().result.executionReceipt?.get("canonical_arguments")
        )
        assertEquals(1, executed)
        assertEquals(0, coldAcquisitions)
        assertEquals(3, rounds)
    }

    @Test fun wrongSelectorShapesExhaustOnceAndContinueRestoresTheSameBudgetWithoutDispatch() = runTest {
        val invalid: List<JsonElement> = listOf(
            JsonPrimitive("unregistered_read"),
            buildJsonObject { put("name", read.name) },
            JsonArray(listOf(JsonPrimitive(read.name), JsonPrimitive(7)))
        )
        for (shape in invalid) {
            var coldAcquisitions = 0
            val catalog = ProgressiveToolCatalog(listOf(read), "continue", acquireCold = { _, _ ->
                coldAcquisitions++
                error("A local selector correction cannot acquire a connection")
            })
            val arguments = buildJsonObject { put("names", shape) }
            val operation = object : AgentTool {
                override val definition = read
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Rejected selectors cannot dispatch a read")
            }
            fun provider(rejections: Int) = object : AgentProviderSession {
                var rounds = 0
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    if (++rounds <= rejections) {
                        emit(decoded("invalid-$rounds", catalog.definition.name, arguments, tools))
                    } else {
                        assertTrue("Exhausted unchanged constraints must close automatic correction", tools.isEmpty())
                        emit(ProviderEvent.TextDelta("The selector is still invalid; no source read was performed."))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val initialEvents = AgentRunner(AgentRunLimits(githubTask = true, maxRounds = 6))
                .run(provider(2).withToolCatalog(catalog), listOf(operation, catalog)).toList()
                .filterIsInstance<AgentRunEvent.ToolFinished>()
            val initial = initialEvents.filter { it.call.callId.startsWith("invalid-") }.map { it.result }
            val corrections = initialEvents.filter { CatalogMissRecovery.isRecovery(it.call.callId) }
            assertEquals(2, initial.size)
            // A scalar name has one host-issued local lookup recipe. It is a
            // separate catalog observation, not a third rejected model proposal.
            assertEquals(if (shape is JsonPrimitive) 1 else 0, corrections.size)
            assertEquals(initial.size + corrections.size, initialEvents.size)
            corrections.forEach { correction ->
                assertEquals(catalog.definition.name, correction.call.name)
                assertEquals(
                    buildJsonObject {
                        put("names", JsonArray(listOf(JsonPrimitive("unregistered_read"))))
                        put("catalog_only", true)
                    },
                    correction.call.arguments
                )
                assertFalse(correction.result.isError)
                assertFalse(correction.result.dispatched)
            }
            assertTrue(initial.all { it.isError && !it.dispatched })
            assertEquals(JsonPrimitive(true), initial.last().executionReceipt?.get("argument_repair_exhausted"))
            val receipt = requireNotNull(initial.last().executionReceipt)
            val restored = AgentRunner(AgentRunLimits(githubTask = true, maxRounds = 4), recoveredArgumentRepairReceipts = listOf(receipt))
                .run(provider(1).withToolCatalog(catalog), listOf(operation, catalog)).toList()
                .filterIsInstance<AgentRunEvent.ToolFinished>().single().result
            assertFalse(restored.dispatched)
            assertEquals(JsonPrimitive(2), restored.executionReceipt?.get("argument_repair_attempt"))
            assertEquals(receipt["argument_repair_signature_hash"], restored.executionReceipt?.get("argument_repair_signature_hash"))
            val payload = (restored.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive(0), payload["corrected_proposal_limit"])
            assertFalse("correction_call" in payload)
            assertEquals(0, coldAcquisitions)
        }
    }

    @Test fun oneValidCorrectionAfterDecodedWrongTypeRunsTheAuthorizedOperationOnce() = runTest {
        var executed = 0
        var rounds = 0
        val operation = object : AgentTool {
            override val definition = read
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executed++
                assertEquals(buildJsonObject { put("offset", 0) }, arguments)
                return AgentToolResult(callId, ToolResultContent.Text("Retained authorized evidence"), false)
            }
        }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                when (++rounds) {
                    1 -> emit(decoded("wrong-type", read.name, buildJsonObject { put("offset", "zero") }, tools))
                    2 -> {
                        val rejected = exchanges.last().results.single()
                        assertTrue(rejected.isError)
                        assertFalse(rejected.dispatched)
                        assertEquals(0, executed)
                        assertEquals(JsonPrimitive(1), rejected.executionReceipt?.get("argument_repair_attempt"))
                        assertEquals(JsonPrimitive(false), rejected.executionReceipt?.get("argument_repair_exhausted"))
                        emit(decoded("corrected", read.name, buildJsonObject { put("offset", 0) }, tools))
                    }
                    else -> emit(ProviderEvent.TextDelta("The corrected authorized read completed."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val finished = AgentRunner(AgentRunLimits(githubTask = true, maxRounds = 5)).run(provider, listOf(operation)).toList()
            .filterIsInstance<AgentRunEvent.ToolFinished>()
        assertEquals(2, finished.size)
        assertFalse(finished.first().result.dispatched)
        assertTrue(finished.last().result.dispatched)
        assertEquals(1, executed)
        assertEquals(3, rounds)
    }

    @Test fun splitIncompleteAmbiguousAndDisabledFramesNeverBecomeExecutableProposals() {
        val frames = listOf(
            """{"type":"tool_call","name":"read_recovery_context","arguments":{ """,
            """{"type":"tool_call","name":"read_recovery_context","arguments":[],"parameters":{}}""",
            """{"type":"tool_call","name":"read_recovery_context","arguments":"[]"}""",
            """{"type":"tool_call","name":"read_recovery_context","arguments":{},"tool_call":{"name":"read_recovery_context","arguments":{}}}"""
        )
        for (frame in frames) {
            val output = LocalPromptToolOutput()
            frame.chunked(1).forEach { assertEquals("", output.accept(it)) }
            assertTrue(LocalPromptToolBridge.parseResult(output.buffered(), setOf(read.name)) is PromptToolParseResult.Rejected)
        }
        val valid = """{"type":"tool_call","name":"read_recovery_context","arguments":{}}"""
        assertTrue(LocalPromptToolBridge.parseResult(valid, emptySet()) is PromptToolParseResult.Rejected)
        assertTrue(LocalPromptToolBridge.parseResult(valid.replace(read.name, "unregistered_read"), setOf(read.name)) is PromptToolParseResult.Rejected)
    }
}
