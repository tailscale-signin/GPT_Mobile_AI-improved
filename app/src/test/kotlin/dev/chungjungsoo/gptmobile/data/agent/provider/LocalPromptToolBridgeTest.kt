package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPromptToolBridgeTest {
    @Test fun optionalReceiptCompactionCannotDowngradeAnUnknownNativeOutcome() {
        val result = AgentToolResult(
            "index-call",
            ToolResultContent.Text("Operation needs reconciliation"),
            true,
            errorCode = "GITHUB_OPERATION_FAILED",
            executionReceipt = buildJsonObject {
                put("schema", "gptmobile.repository-graph.v1")
                put("call_id", "index-call")
                put("action", "index")
                put("phase", "UNKNOWN_OUTCOME")
                put("current_index_outcome_unknown", true)
                put("index_outcome_unknown", true)
                put("requires_reconciliation", true)
                put("detail", "optional metadata ".repeat(1000))
            }
        )
        val projected = LocalPromptToolBridge.projectResult("repository_graph", result, 1024)
        val encoded = kotlinx.serialization.json.Json.parseToJsonElement(projected.encoded) as JsonObject
        assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), (encoded["execution"] as JsonObject)["state"])
        assertEquals(JsonPrimitive(true), (encoded["error"] as JsonObject)["reconciliationRequired"])
        assertTrue(projected.encoded.toByteArray(Charsets.UTF_8).size <= 1024)
        assertEquals(result.executionReceipt, projected.retained.executionReceipt)
    }

    @Test fun guidanceMetadataAndEscapedResultSpendTheSameHardEnvelopeAllowance() {
        val original = ToolResultContent.Json(
            buildJsonObject {
                put(
                    "available_next_round",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("name", "lookup")
                                put("recent_failure_guidance", JsonArray(listOf(buildJsonObject { put("guidance", "advice ".repeat(1500)) })))
                            }
                        )
                    )
                )
                put("selected_actions", buildJsonObject { put("lookup", "read") })
                put("catalog_unchanged", true)
            }
        )
        val result = AgentToolResult("catalog", original, false, executionReceipt = buildJsonObject { put("detail", "large ".repeat(2000)) })
        val projected = LocalPromptToolBridge.projectResult(ProgressiveToolCatalog.NAME, result, 768)
        assertTrue(projected.encoded.toByteArray(Charsets.UTF_8).size <= 768)
        assertEquals(setOf("lookup"), LocalPromptToolBridge.discoveredToolNames(projected.encoded))
        assertEquals(mapOf("lookup" to "read"), LocalPromptToolBridge.discoveredToolActions(projected.encoded))
        assertEquals(original, projected.retained.retainedContent)
        assertEquals(result.executionReceipt, projected.retained.executionReceipt)
        val escaped = AgentToolResult("escaped", ToolResultContent.Text("\\\"😀".repeat(2000)), false)
        assertTrue(LocalPromptToolBridge.projectResult("lookup", escaped, 768).encoded.toByteArray(Charsets.UTF_8).size <= 768)
    }

    @Test fun catalogNamesSurviveEvidenceCompactionAfterUnknownDiscovery() = runBlocking {
        val lookup = AgentToolDefinition("lookup", "Look things up", buildJsonObject { put("type", "object") })
        val catalog = ProgressiveToolCatalog(listOf(lookup), "Use lookup")
        for ((name, allowance) in listOf("not_registered" to 1856, "lookup" to 935)) {
            val result = catalog.execute("discovery-$name", buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive(name)))) })
            val compacted = LocalPromptToolBridge.compactResult(catalog.definition.name, result, allowance)
            assertTrue(ToolResultEnvelope.element(compacted).toString().toByteArray(Charsets.UTF_8).size <= allowance)
            val names = LocalPromptToolBridge.discoveredToolNames(ToolResultEnvelope.encode(catalog.definition.name, result.copy(content = compacted)))
            assertEquals(if (name == "lookup") setOf("lookup") else emptySet<String>(), names)
            if (name == "not_registered") assertEquals(JsonArray(listOf(JsonPrimitive(name))), (ToolResultEnvelope.element(compacted) as JsonObject)["unknown_names"])
        }
    }

    @Test fun catalogProjectionPreservesReturnedNamesAndExclusionsWithinItsBudget() {
        val payload = buildJsonObject {
            put(
                "available_next_round",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("name", "lookup")
                            put("description", "large".repeat(1000))
                        }
                    )
                )
            )
            put("schema_budget_excluded", JsonArray(listOf(JsonPrimitive("oversized"))))
            put("coverage", buildJsonObject { put("interpretation", "metadata".repeat(1000)) })
        }
        val original = ToolResultContent.Json(payload)
        val retained = AgentToolResult("discovery", ToolResultContent.Text("Compacted display"), false, dispatched = false, retainedContent = original)
        val compacted = LocalPromptToolBridge.compactResult(ProgressiveToolCatalog.NAME, retained, 512)
        val data = ToolResultEnvelope.element(compacted) as JsonObject
        assertEquals(JsonArray(listOf(JsonPrimitive("oversized"))), data["schema_budget_excluded"])
        assertEquals(setOf("lookup"), LocalPromptToolBridge.discoveredToolNames(ToolResultEnvelope.encode(ProgressiveToolCatalog.NAME, retained.copy(content = compacted))))
        assertTrue(data.toString().toByteArray(Charsets.UTF_8).size <= 512)
        assertEquals(original, retained.retainedContent)
        for ((tool, result) in listOf("other_tool" to retained, ProgressiveToolCatalog.NAME to retained.copy(isError = true))) {
            val projected = LocalPromptToolBridge.compactResult(tool, result, 512)
            assertEquals(emptySet<String>(), LocalPromptToolBridge.discoveredToolNames(ToolResultEnvelope.encode(tool, result.copy(content = projected))))
        }
    }

    @Test fun discoveryUsesOnlySuccessfulCatalogEnvelopeData() {
        val payload = buildJsonObject {
            put("available_next_round", JsonArray(listOf(buildJsonObject { put("name", "lookup") }, buildJsonObject { put("name", 42) })))
        }
        val result = AgentToolResult("discovery", ToolResultContent.Json(payload), false, dispatched = false)
        assertEquals(setOf("lookup"), LocalPromptToolBridge.discoveredToolNames(ToolResultEnvelope.encode(ProgressiveToolCatalog.NAME, result)))
        assertEquals(emptySet<String>(), LocalPromptToolBridge.discoveredToolNames(payload.toString()))
        assertEquals(emptySet<String>(), LocalPromptToolBridge.discoveredToolNames(ToolResultEnvelope.encode("other_tool", result)))
        assertEquals(emptySet<String>(), LocalPromptToolBridge.discoveredToolNames(ToolResultEnvelope.encode(ProgressiveToolCatalog.NAME, result.copy(isError = true))))
    }

    @Test fun progressBeforeZeroArgumentCallStaysSeparateAcrossEveryChunkSize() {
        val progress = "<progress_update>Checking the time.</progress_update>"
        val call = """{"type":"tool_call","name":"current_date","arguments":{}}"""
        val payload = progress + call
        for (size in 1..payload.length) {
            val output = LocalPromptToolOutput()
            assertEquals(progress, payload.chunked(size).joinToString("") { output.accept(it) })
            assertEquals(PromptToolCall("current_date", "{}", observedJson = true), LocalPromptToolBridge.parse(output.buffered(), setOf("current_date")))
            assertEquals(PromptToolParseResult.Rejected("tools_disabled"), LocalPromptToolBridge.parseResult(output.buffered(), emptySet()))
        }
    }

    @Test fun progressDoesNotMakeExamplesOrOrdinaryProseExecutable() {
        val output = LocalPromptToolOutput()
        val text = "<progress_update>Checking.</progress_update>Here is an example: {\"type\":\"tool_call\",\"name\":\"current_date\",\"arguments\":{}}"
        assertEquals(text, text.chunked(1).joinToString("") { output.accept(it) })
        assertEquals(PromptToolParseResult.NoCall, LocalPromptToolBridge.parseResult(output.buffered(), setOf("current_date")))
    }

    @Test fun incompleteProgressAndMalformedJsonAreRejectedInsteadOfCompleted() {
        listOf(
            "<progress_update>Checking",
            "<progress_up",
            """{"type":"tool_call","name":"current_date","arguments":{}""",
            """{"name":"current_date","arguments":""",
            "```json\n{\"name\":\"current_date\",\"arguments\":{}}"
        ).forEach { payload ->
            val output = LocalPromptToolOutput()
            payload.chunked(1).forEach { output.accept(it) }
            assertEquals(PromptToolParseResult.Rejected("malformed_call"), LocalPromptToolBridge.parseResult(output.buffered(), setOf("current_date")))
        }
    }

    @Test fun repairUsesAuthorizedRelevantSchemaAndExactZeroArgumentEnvelope() {
        val date = AgentToolDefinition("current_date", "Current date", buildJsonObject { put("type", "object") })
        val prompt = LocalPromptToolBridge.repairInstruction("malformed_call", "call:current_date", listOf(date, tool), emptySet())
        assertEquals(true, prompt.contains("""{"type":"tool_call","name":"current_date","arguments":{}}"""))
        assertEquals(true, prompt.contains("Parameters for current_date: ${date.inputSchema}"))
        assertEquals(false, prompt.contains("web_search"))
        assertEquals(false, prompt.contains("answer normally"))
    }

    @Test fun truncatedProgressClosesPublicChannelWithoutAcceptingAnIncompleteCall() {
        val output = LocalPromptToolOutput()
        val public = output.accept("<progress_update>Checking") + output.progressClosure()
        assertEquals("<progress_update>Checking</progress_update>", public)
        assertEquals(PromptToolParseResult.Rejected("malformed_call"), LocalPromptToolBridge.parseResult(output.buffered(), setOf("current_date")))
    }

    @Test fun ordinaryCodeAndJsonStreamBeforeCompletionAcrossEverySplit() {
        listOf("```kotlin\nfun greet() = \"Hi\"", "{\"temperature\": 24}", "{\"type\":\"message\",\"content\":\"Hi\"}").forEach { text ->
            for (split in 0..text.length) {
                val output = LocalPromptToolOutput()
                val visible = output.accept(text.take(split)) + output.accept(text.drop(split))
                assertEquals(text, visible)
                assertEquals("", output.buffered())
            }
        }
    }

    @Test fun toolEnvelopeNeverLeaksAcrossChunkBoundariesOrOverflow() {
        val text = "{\"type\":\"tool_call\",\"name\":\"web_search\",\"arguments\":{}}"
        for (split in 0..text.length) {
            val output = LocalPromptToolOutput()
            assertEquals("", output.accept(text.take(split)) + output.accept(text.drop(split)))
        }
        val output = LocalPromptToolOutput()
        assertEquals("", output.accept(text.dropLast(2) + " ".repeat(70000)))
        assertEquals(true, LocalPromptToolBridge.parseResult(output.buffered(), setOf("web_search")) is PromptToolParseResult.Rejected)
    }

    @Test fun reorderedToolEnvelopeDoesNotLeakBeforeRecognition() {
        val text = """{"name":"web_search","arguments":{},"type":"tool_call"}"""
        for (split in 0..text.length) {
            val output = LocalPromptToolOutput()
            assertEquals("", output.accept(text.take(split)) + output.accept(text.drop(split)))
            assertEquals(true, LocalPromptToolBridge.parseResult(output.buffered(), setOf("web_search")) is PromptToolParseResult.Call)
        }
    }

    private val schema = buildJsonObject { put("type", "object") }
    private val tool = AgentToolDefinition("web_search", "Search the web", schema)

    @Test fun instructionListsOnlyRegisteredToolSchemas() {
        val prompt = LocalPromptToolBridge.instruction(listOf(tool))
        assertEquals(true, prompt.contains("web_search"))
        assertEquals(true, prompt.contains("\"parameters\":{\"type\":\"object\"}"))
    }

    @Test fun parsesRegisteredToolCall() {
        val parsed = LocalPromptToolBridge.parse(
            """{"type":"tool_call","name":"web_search","arguments":{"query":"weather"}}""",
            setOf("web_search")
        )
        assertEquals("web_search", parsed?.name)
        assertEquals("""{"query":"weather"}""", parsed?.argumentsJson)
    }

    @Test fun malformedTypeFallsBackWithoutThrowing() {
        listOf("{}", "[]", "null", "42", "true").forEach { type ->
            assertNull(
                LocalPromptToolBridge.parse(
                    """{"type":$type,"name":"web_search","arguments":{}}""",
                    setOf("web_search")
                )
            )
        }
    }

    @Test fun acceptsFencedNestedToolCallButRejectsUnknownAndOrdinaryJson() {
        val parsed = LocalPromptToolBridge.parse(
            """```json
{"tool_call":{"name":"web_search","arguments":{"query":"a { b }"}}}
```""",
            setOf("web_search")
        )
        assertEquals("web_search", parsed?.name)
        assertNull(LocalPromptToolBridge.parse("""{"type":"tool_call","name":"delete_everything","arguments":{}}""", setOf("web_search")))
        assertNull(LocalPromptToolBridge.parse("""{"name":"web_search","arguments":{}}""", setOf("web_search")))
    }

    @Test fun acceptsGemmaStringToolCallAndRejectsUnknownTool() {
        val parsed = LocalPromptToolBridge.parse(
            """{"tool_call":"web_search","arguments":{"query":"weather"}}""",
            setOf("web_search")
        )
        assertEquals("""{"query":"weather"}""", parsed?.argumentsJson)
        assertNull(
            LocalPromptToolBridge.parse(
                """{"tool_call":"delete_everything","arguments":{}}""",
                setOf("web_search")
            )
        )
    }

    @Test fun canOmitSchemasWhenRuntimeHasNativeToolSupport() {
        val prompt = LocalPromptToolBridge.instruction(listOf(tool), includeSchemas = false)
        assertEquals(true, prompt.contains("web_search"))
        assertEquals(false, prompt.contains("\"parameters\":"))
    }

    @Test fun ordinaryAnswerStreamsBeforeCompletionAndDoesNotAccumulate() {
        val output = LocalPromptToolOutput()
        assertEquals("A partial answer", output.accept("A partial answer"))
        assertEquals(" remains visible", output.accept(" remains visible"))
        assertEquals("", output.buffered())
    }

    @Test fun toolRequestsRemainHiddenAcrossEveryChunkSize() {
        val payload = "```json\n{\"tool_call\":\"web_search\",\"arguments\":{\"query\":\"weather\"}}\n```"
        for (size in 1..payload.length) {
            val output = LocalPromptToolOutput()
            assertEquals("", payload.chunked(size).joinToString("") { output.accept(it) })
            assertEquals("web_search", LocalPromptToolBridge.parse(output.buffered(), setOf("web_search"))?.name)
        }
    }

    @Test fun nativeFunctionEnvelopesRemainHiddenAndExecuteAcrossChunkBoundaries() {
        val payloads = listOf(
            """<tool_call>{"name":"web_search","arguments":{"query":"weather"}}</tool_call>""",
            """[TOOL_CALLS][{"name":"web_search","arguments":{"query":"weather"}}]""",
            """{"tool_calls":[{"type":"function","function":{"name":"web_search","arguments":"{\"query\":\"weather\"}"}}]}"""
        )
        payloads.forEach { payload ->
            for (size in 1..payload.length) {
                val output = LocalPromptToolOutput()
                assertEquals("", payload.chunked(size).joinToString("") { output.accept(it) })
                assertEquals("{\"query\":\"weather\"}", LocalPromptToolBridge.parse(output.buffered(), setOf("web_search"))?.argumentsJson)
            }
        }
    }

    @Test fun rejectsUnknownTaggedCallsAndIncompleteOrMultipleFunctionCalls() {
        listOf(
            """<tool_call>{"name":"unknown","arguments":{}}</tool_call>""",
            """<tool_call>{"name":"web_search","arguments":{}}""",
            """{"tool_calls":[{"function":{"name":"web_search","arguments":{}}},{"function":{"name":"web_search","arguments":{}}}]}""",
            """{"tool_calls":[{"function":{"name":"web_search","arguments":"not json"}}]}"""
        ).forEach { assertNull(LocalPromptToolBridge.parse(it, setOf("web_search"))) }
    }

    @Test fun absentToolsProduceNoCatalogAndNonToolTagsStreamNormally() {
        assertEquals(true, LocalPromptToolBridge.instruction(emptyList()).contains("No tools are authorized"))
        val output = LocalPromptToolOutput()
        assertEquals("", output.accept("<"))
        assertEquals("<p>Answer</p>", output.accept("p>Answer</p>"))
    }

    @Test fun parsesGemmaCallMarkupAndClassifiesUnauthorizedCalls() {
        val call = LocalPromptToolBridge.parseResult(
            "<|tool_call>call:web_search{query:latest news on the economy}",
            setOf("web_search")
        ) as PromptToolParseResult.Call
        assertEquals("web_search", call.value.name)
        assertEquals("""{"query":"latest news on the economy"}""", call.value.argumentsJson)
        assertEquals(
            PromptToolParseResult.Rejected("tools_disabled"),
            LocalPromptToolBridge.parseResult("<|tool_call>call:web_search{query:news}", emptySet())
        )
    }

    @Test fun gemmaControlMarkupStaysBufferedAcrossChunkBoundaries() {
        val payload = "<|tool_call>call:web_search{query:news}"
        for (size in 1..payload.length) {
            val output = LocalPromptToolOutput()
            assertEquals("", payload.chunked(size).joinToString("") { output.accept(it) })
            assertEquals("web_search", LocalPromptToolBridge.parse(output.buffered(), setOf("web_search"))?.name)
        }
    }

    @Test fun bareCallsRequireExplicitBridgeModeAndStillEnforceAuthorization() {
        val payload = """{"name":"web_search","arguments":{"query":"news"}}"""
        assertEquals(PromptToolParseResult.NoCall, LocalPromptToolBridge.parseResult(payload, setOf("web_search")))
        for (size in 1..payload.length) {
            val output = LocalPromptToolOutput()
            assertEquals("", payload.chunked(size).joinToString("") { output.accept(it) })
            val parsed = LocalPromptToolBridge.parseResult(output.buffered(), setOf("web_search"), allowBareCalls = true)
            assertEquals("web_search", (parsed as PromptToolParseResult.Call).value.name)
        }
        assertEquals(PromptToolParseResult.Rejected("tools_disabled"), LocalPromptToolBridge.parseResult(payload, emptySet(), allowBareCalls = true))
        assertEquals(PromptToolParseResult.Rejected("tool_unavailable"), LocalPromptToolBridge.parseResult(payload, setOf("read_url"), allowBareCalls = true))
    }

    @Test fun bridgeModeDoesNotExecuteOrdinaryJsonOrOverrideExplicitTypes() {
        listOf(
            """{"name":"web_search","description":"Example","arguments":{}}""",
            """{"type":"message","name":"web_search","arguments":{}}""",
            """{"name":"web_search"}"""
        ).forEach {
            assertEquals(PromptToolParseResult.NoCall, LocalPromptToolBridge.parseResult(it, setOf("web_search"), allowBareCalls = true))
        }
    }

    @Test fun contradictoryToolEnvelopesAreRejectedRatherThanChoosingOne() {
        listOf(
            """{"type":"tool_call","name":"web_search","tool":"read_url","arguments":{}}""",
            """{"type":"tool_call","name":"web_search","arguments":{},"parameters":{"query":"other"}}""",
            """{"tool_call":{"name":"web_search","arguments":{}},"name":"read_url","arguments":{}}""",
            """{"tool_call":{"name":"web_search","arguments":{}},"tool_calls":[]}""",
            """{"tool_calls":[{}],"name":"web_search","arguments":{}}"""
        ).forEach { payload ->
            assertEquals(PromptToolParseResult.Rejected("ambiguous_call"), LocalPromptToolBridge.parseResult(payload, setOf("web_search", "read_url")))
        }
        assertEquals(PromptToolParseResult.Rejected("malformed_call"), LocalPromptToolBridge.parseResult("""{"tool_calls":[{}]}""", setOf("web_search")))
    }

    @Test fun stringNamedToolEnvelopeRemainsSupported() {
        assertEquals(PromptToolCall("web_search", "{\"query\":\"weather\"}", observedJson = true), LocalPromptToolBridge.parse("""{"tool_call":"web_search","arguments":{"query":"weather"}}""", setOf("web_search")))
    }
}
