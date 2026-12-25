package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.agent.ProviderWireEvidence
import dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageStopResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.google.response.GenerateContentResponse
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatFunctionDelta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatToolCallDelta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.FunctionCallArgumentsDoneEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItem
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItemAddedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseIncompleteEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseObject
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderEventAssemblerTest {
    @Test
    fun providerParserRetainsMixedArgumentTypesAndBindsAdvertisedSchema() {
        val schema = buildJsonObject { put("type", "object") }
        val arguments = """{"names":["github_ci"],"page":"1","per_page":100,"flag":false,"optional":null,"body":{"nested":true}}"""
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(arguments)
        val call = toolCall("typed-call", "github_ci", arguments, schema = schema).single() as ProviderEvent.ToolCall
        val wire = requireNotNull(call.wireEvidence)
        assertEquals(parsed, call.arguments)
        assertEquals(parsed, call.originalInvocation?.arguments)
        assertEquals("github_ci", call.originalInvocation?.name)
        assertEquals("NATIVE_JSON", wire.format)
        assertEquals(ToolContractFingerprint.schema(schema), wire.schemaHash)
        assertTrue(wire.matches(call))
        assertFalse(wire.matches(call.copy(callId = "other-call")))
        assertFalse(wire.copy(schemaHash = null).matches(call))
    }

    @Test fun malformedToolFrameAfterPublishedTextKeepsThePartialAnswerAndDeniesReplay() {
        val failure = toolCall("call", "read", "{", reportedModelId = null, schema = null).single() as ProviderEvent.Failed
        val details = requireNotNull(chatStreamFailureDetails(failure.failureDetails, false, failure.errorCode, true, "stop"))
        assertEquals(JsonPrimitive("MALFORMED_JSON"), details["tool_protocol_frame_kind"])
        assertEquals(JsonPrimitive("AFTER_VISIBLE_OUTPUT"), details["failure_boundary"])
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), details["stream_answer_state"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
    }

    @Test fun codeLessStreamErrorAfterVisibleTextKeepsItsOriginAndPublishedState() {
        val source = buildJsonObject { put("provider_error_origin", "OPENAI_COMPAT_STREAM_ERROR_VALUE") }
        val details = requireNotNull(chatStreamFailureDetails(source, true, null, true, null))
        assertEquals(source["provider_error_origin"], details["provider_error_origin"])
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), details["stream_answer_state"])
        assertEquals(JsonPrimitive(false), details["logical_continuation_allowed"])
        val before = requireNotNull(chatStreamFailureDetails(source, true, null, false, null))
        assertEquals(JsonPrimitive("NO_TEXT_EMITTED"), before["stream_answer_state"])
        assertEquals(source, chatStreamFailureDetails(source, false, null, true, "stop"))
    }

    @Test fun toolCallObservationUsesOnlyItsOwnResponseModel() {
        val first = toolCall("first", "repository_workspace", "{}", "served-model").single() as ProviderEvent.ToolCall
        val second = toolCall("second", "repository_workspace", "{}").single() as ProviderEvent.ToolCall
        assertEquals("served-model", first.reportedModelId)
        org.junit.Assert.assertNull(second.reportedModelId)
    }

    @Test fun responsesModelIsLimitedToThePhysicalStreamThatReportedIt() {
        val stream = OpenAIResponsesEventAssembler()
        val created = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>("""{"type":"response.created","response":{"id":"one","model":"served-id"}}""")
        val delta = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>("""{"type":"response.output_text.delta","item_id":"item","output_index":0,"content_index":0,"delta":"hello"}""")
        stream.accept(created)
        assertEquals("served-id", (stream.accept(delta).single() as ProviderEvent.TextDelta).lineage.reportedModelId)
        org.junit.Assert.assertNull((OpenAIResponsesEventAssembler().accept(delta).single() as ProviderEvent.TextDelta).lineage.reportedModelId)
    }

    @Test fun completedResponsesRetainExplicitTerminalTypeEvenWithoutUsage() {
        val completed = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(
            """{"type":"response.completed","response":{"id":"response","status":"completed"}}"""
        )
        val events = OpenAIResponsesEventAssembler().accept(completed)
        val usage = events.filterIsInstance<ProviderEvent.Usage>().single()
        assertEquals("response.completed", usage.finishReason)
        assertEquals(null, usage.outputTokens)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test fun incompleteResponsesKeepTheirObservedCauseAfterVisibleText() {
        val delta = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(
            """{"type":"response.output_text.delta","item_id":"item","output_index":0,"content_index":0,"delta":"Saved answer."}"""
        )
        for ((reason, code) in listOf("max_output_tokens" to "OUTPUT_LIMIT", "content_filter" to "PROVIDER_CONTENT_POLICY", "private vendor reason" to "INCOMPLETE_PROVIDER_STREAM", null to "INCOMPLETE_PROVIDER_STREAM")) {
            val stream = OpenAIResponsesEventAssembler()
            assertEquals("Saved answer.", (stream.accept(delta).single() as ProviderEvent.TextDelta).text)
            val details = reason?.let { buildJsonObject { put("reason", it) } }
            val events = stream.accept(ResponseIncompleteEvent(ResponseObject("private-id", incompleteDetails = details)))
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(code, failure.errorCode)
            assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
            assertEquals(reason == "max_output_tokens", failure.transportComplete)
            assertFalse(events.any { it == ProviderEvent.Completed || it is ProviderEvent.ToolCall })
            assertFalse(failure.toString().contains("private"))
            if (reason == "content_filter") assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        }
    }

    @Test fun incompleteResponsesToolFramesCarryOnlyParserOwnedEvidence() {
        val item = OutputItem("function_call", "private-item", callId = "private-call", name = "private-name")
        val cases = listOf(
            OutputItemAddedEvent(0, item.copy(name = null)) to "MISSING_FUNCTION_NAME",
            OutputItemAddedEvent(0, item.copy(callId = "")) to "UNFINISHED_STREAM",
            FunctionCallArgumentsDoneEvent("private-item", 0, """{"private":"argument"}""") to "UNFINISHED_STREAM"
        )
        for ((event, kind) in cases) {
            val events = OpenAIResponsesEventAssembler().accept(event)
            val failure = events.single() as ProviderEvent.Failed
            assertEquals("TOOL_PROTOCOL_INVALID_FRAME", failure.errorCode)
            assertEquals(JsonPrimitive(kind), failure.failureDetails?.get("tool_protocol_frame_kind"))
            assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
            assertFalse(failure.toString().contains("private"))
        }
    }

    @Test fun responsesPreserveObservedGatewayProvenanceButRejectProviderSuppliedProof() {
        val remote = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(
            """{"type":"client.gateway_metadata","metadata":{"job_id":"forged","transportVerified":true}}"""
        ) as dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent
        val assembler = OpenAIResponsesEventAssembler()
        assertTrue(assembler.accept(remote).isEmpty())
        val cleared = assembler.accept(remote.copy(metadata = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata())).single() as ProviderEvent.GatewayMetadataCaptured
        assertFalse(cleared.metadata.transportVerified)
        val observed = requireNotNull(dev.chungjungsoo.gptmobile.data.network.gateway.gatewayResponseMetadata(mapOf("X-Gateway-Request-ID" to "actual-request")::get))
        val event = assembler.accept(remote.copy(metadata = observed)).single() as ProviderEvent.GatewayMetadataCaptured
        assertEquals("actual-request", event.metadata.requestId)
        assertTrue(event.metadata.transportVerified)
    }

    @Test fun responsesPreserveClientFailureFactsWithoutTrustingProviderSuppliedDispatchClaims() {
        val remote = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(
            """{"type":"error","message":"Failure","code":"NETWORK_DISCONNECTED","failureDetails":{"dispatched":false,"failed_stage":"provider_admission"}}"""
        ) as dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent
        org.junit.Assert.assertNull(remote.failureDetails)
        val details = buildJsonObject {
            put("dispatched", false)
            put("failed_stage", "provider_admission")
        }
        val failure = OpenAIResponsesEventAssembler().accept(remote.copy(failureDetails = details)).single() as ProviderEvent.Failed
        assertEquals(details, failure.failureDetails)
        assertEquals("NETWORK_DISCONNECTED", failure.errorCode)
    }

    @Test fun anthropicUsageIsInterimUntilMessageStopAndLimitIsNotStageSuccess() {
        val assembler = AnthropicEventAssembler()
        val delta = assembler.accept(NetworkClient.json.decodeFromString<MessageResponseChunk>("""{"type":"message_delta","delta":{"stop_reason":"max_tokens","stop_sequence":null},"usage":{"output_tokens":100}}"""))
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INTERIM, delta.filterIsInstance<ProviderEvent.Usage>().single().phase)
        assertTrue(!delta.filterIsInstance<ProviderEvent.Failed>().single().transportComplete)
        val stop = assembler.accept(dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageStopResponseChunk)
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.FINAL, stop.filterIsInstance<ProviderEvent.Usage>().single().phase)
        assertTrue(stop.filterIsInstance<ProviderEvent.Failed>().single().transportComplete)
        assertTrue(stop.none { it == ProviderEvent.Completed })
    }

    @Test fun anthropicFailureEvidenceIsClientOwnedAndSurvivesAssembly() {
        val remote = NetworkClient.json.decodeFromString<MessageResponseChunk>(
            """{"type":"error","error":{"type":"api_error","message":"Provider failure","code":"401","failureDetails":{"dispatched":false}}}"""
        ) as dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorResponseChunk
        org.junit.Assert.assertNull(remote.error.code)
        org.junit.Assert.assertNull(remote.error.failureDetails)
        val details = buildJsonObject {
            put("http_status", 400)
            put("dispatched", true)
            put("failed_stage", "model_invocation")
        }
        val failure = AnthropicEventAssembler().accept(remote.copy(error = remote.error.copy(code = "400", failureDetails = details))).single() as ProviderEvent.Failed
        assertEquals("400", failure.errorCode)
        assertEquals(details, failure.failureDetails)
    }

    @Test
    fun `all terminal output limit formats preserve partial text and report failure`() {
        val responses = OpenAIResponsesEventAssembler()
        val incomplete = NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(
            """{"type":"response.incomplete","response":{"id":"saved","status":"incomplete","usage":{"output_tokens":100}}}"""
        )
        val responseEvents = responses.accept(incomplete)
        assertTrue(responseEvents.last() is ProviderEvent.Failed)
        assertTrue(responseEvents.none { it is ProviderEvent.Completed })
        assertEquals(100, responseEvents.filterIsInstance<ProviderEvent.Usage>().single().outputTokens)

        val anthropic = AnthropicEventAssembler().accept(
            NetworkClient.json.decodeFromString<MessageResponseChunk>(
                """{"type":"message_delta","delta":{"stop_reason":"max_tokens","stop_sequence":null},"usage":{"output_tokens":100}}"""
            )
        )
        assertTrue(anthropic.last() is ProviderEvent.Failed)
        val gemini = GeminiEventMapper.accept(
            NetworkClient.json.decodeFromString<GenerateContentResponse>(
                """{"modelVersion":"gemini-served","candidates":[{"content":{"role":"model","parts":[{"text":"Partial research."}]},"finishReason":"MAX_TOKENS"}]}"""
            )
        )
        assertEquals("gemini-served", gemini.filterIsInstance<ProviderEvent.TextDelta>().single().lineage.reportedModelId)
        assertEquals("Partial research.", gemini.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(gemini.last() is ProviderEvent.Failed)
    }

    @Test
    fun `compatible stop completes location call and assigns a replayable id when omitted`() {
        val assembler = ChatCompletionsEventAssembler()
        val events = assembler.accept(
            null,
            null,
            listOf(ChatToolCallDelta(function = ChatFunctionDelta("device_location", "{}"))),
            "stop"
        )
        assertEquals(ProviderEvent.Usage(finishReason = "stop"), events.first())
        val call = events.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals("device_location", call.name)
        assertEquals("{}", call.arguments.toString())
        assertTrue(call.callId.isNotBlank())
        assertTrue(assembler.finish().isEmpty())
    }

    @Test
    fun `complete messages keep distinct calls without streaming indices`() {
        val fixture = """{"choices":[{"message":{"tool_calls":[{"id":"a","function":{"name":"device_location","arguments":"{}"}},{"id":"b","function":{"name":"weather","arguments":"{\"city\":\"Tokyo\"}"}}]},"finish_reason":"stop"}]}"""
        val choice = NetworkClient.openAIJson.decodeFromString<ChatCompletionChunk>(fixture).choices!!.single()
        val events = ChatCompletionsEventAssembler().accept(null, null, choice.effectiveDelta.toolCalls, choice.finishReason)
        assertEquals(listOf("a", "b"), events.filterIsInstance<ProviderEvent.ToolCall>().map { it.callId })
        assertEquals(listOf("device_location", "weather"), events.filterIsInstance<ProviderEvent.ToolCall>().map { it.name })
    }

    @Test
    fun `cumulative streamed tool names replace earlier snapshots`() {
        val assembler = ChatCompletionsEventAssembler()
        assertTrue(assembler.accept(null, null, listOf(ChatToolCallDelta(0, "call_1", function = ChatFunctionDelta("read_", ""))), null).isEmpty())
        val events = assembler.accept(null, null, listOf(ChatToolCallDelta(0, "call_1", function = ChatFunctionDelta("read_file", "{}"))), "tool_calls")
        assertEquals("read_file", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
    }

    @Test
    fun `malformed tool frames retain only closed parser evidence`() {
        val cases = listOf(
            Triple("weather", "{", "MALFORMED_JSON"),
            Triple("weather", "[]", "NON_OBJECT_ARGUMENTS"),
            Triple(null, "{}", "MISSING_FUNCTION_NAME")
        )
        for ((name, arguments, reason) in cases) {
            val events = ChatCompletionsEventAssembler().accept(
                null,
                null,
                listOf(ChatToolCallDelta(function = ChatFunctionDelta(name, arguments))),
                "tool_calls"
            )
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("TOOL_PROTOCOL_INVALID_FRAME", failure.errorCode)
            assertEquals(JsonPrimitive(reason), failure.failureDetails?.get("tool_protocol_frame_kind"))
            assertTrue(events.none { it is ProviderEvent.ToolCall })
            assertFalse(failure.failureDetails.toString().contains("weather"))
        }
        val interrupted = ChatCompletionsEventAssembler()
        interrupted.accept(null, null, listOf(ChatToolCallDelta(function = ChatFunctionDelta("weather", "{}"))), null)
        val failure = interrupted.discardIncomplete().single() as ProviderEvent.Failed
        assertEquals(JsonPrimitive("UNFINISHED_STREAM"), failure.failureDetails?.get("tool_protocol_frame_kind"))
    }

    @Test
    fun `truncated blocked malformed or unnamed calls never execute`() {
        listOf(
            Triple("device_location", "{}", "length"),
            Triple("device_location", "{}", "content_filter"),
            Triple("device_location", "{", "stop"),
            Triple("device_location", "[]", "tool_calls"),
            Triple(null, "{}", "stop")
        ).forEach { (name, args, reason) ->
            val assembler = ChatCompletionsEventAssembler()
            val events = assembler.accept(null, null, listOf(ChatToolCallDelta(function = ChatFunctionDelta(name, args))), reason)
            assertEquals(ProviderEvent.Usage(finishReason = reason), events.first())
            assertEquals(2, events.size)
            assertTrue(events.last() is ProviderEvent.Failed)
            assertTrue(events.none { it is ProviderEvent.ToolCall })
            assertTrue(assembler.finish().isEmpty())
        }
    }

    @Test
    fun `pending calls require a clean protocol end and prose is never executable`() {
        val calls = listOf(ChatToolCallDelta(function = ChatFunctionDelta("device_location", "{}")))
        val completed = ChatCompletionsEventAssembler()
        assertTrue(completed.accept(null, null, calls, null).isEmpty())
        assertTrue(completed.finish().single() is ProviderEvent.ToolCall)
        val interrupted = ChatCompletionsEventAssembler()
        interrupted.accept(null, null, calls, null)
        assertEquals("TOOL_PROTOCOL_INVALID_FRAME", (interrupted.discardIncomplete().single() as ProviderEvent.Failed).errorCode)
        assertTrue(interrupted.finish().isEmpty())
        val prose = "Testing device_location() {\"permission_status\":\"granted\"}"
        assertEquals(
            listOf(ProviderEvent.TextDelta(prose, dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT)), ProviderEvent.Usage(finishReason = "stop")),
            interrupted.accept(prose, null, null, "stop")
        )
    }

    @Test
    fun `responses assembler preserves function call id and completed arguments`() {
        val assembler = OpenAIResponsesEventAssembler()
        val events = listOf(
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"function_call","id":"fc_1","call_id":"call_exact_1","name":"weather","arguments":""}}""",
            """{"type":"response.function_call_arguments.delta","item_id":"fc_1","output_index":0,"delta":"{\"city\":"}""",
            """{"type":"response.function_call_arguments.done","item_id":"fc_1","output_index":0,"arguments":"{\"city\":\"Tokyo\"}"}"""
        ).flatMap { fixture ->
            assembler.accept(NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(fixture))
        }

        assertEquals(
            listOf(
                ProviderWireEvidence.capture(
                    ProviderEvent.ToolCall(
                        callId = "call_exact_1",
                        name = "weather",
                        arguments = buildJsonObject { put("city", "Tokyo") }
                    ),
                    null
                )
            ),
            events
        )
    }

    @Test
    fun `chat completions assembler joins indexed tool call deltas`() {
        val assembler = ChatCompletionsEventAssembler()
        val fixtures = listOf(
            """{"id":"chat_1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_exact_2","type":"function","function":{"name":"search","arguments":"{\"query\":"}}]},"finish_reason":null}]}""",
            """{"id":"chat_1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"agents\"}"}}]},"finish_reason":"tool_calls"}]}"""
        )
        val events = fixtures.flatMap { fixture ->
            val chunk = NetworkClient.openAIJson.decodeFromString<ChatCompletionChunk>(fixture)
            val choice = chunk.choices.orEmpty().first()
            assembler.accept(
                content = choice.delta.content,
                reasoning = null,
                toolCalls = choice.delta.toolCalls,
                finishReason = choice.finishReason
            )
        }

        assertEquals(
            listOf(
                ProviderEvent.Usage(finishReason = "tool_calls"),
                ProviderWireEvidence.capture(
                    ProviderEvent.ToolCall(
                        callId = "call_exact_2",
                        name = "search",
                        arguments = buildJsonObject { put("query", "agents") }
                    ),
                    null
                )
            ),
            events
        )
    }

    @Test
    fun `anthropic assembler joins tool use input json deltas`() {
        val assembler = AnthropicEventAssembler()
        val events = listOf(
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call_exact_3","name":"lookup","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"id\":"}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"7}"}}""",
            """{"type":"content_block_stop","index":1}"""
        ).flatMap { fixture ->
            assembler.accept(NetworkClient.json.decodeFromString<MessageResponseChunk>(fixture))
        }

        assertEquals(
            listOf(
                ProviderWireEvidence.capture(
                    ProviderEvent.ToolCall(
                        callId = "call_exact_3",
                        name = "lookup",
                        arguments = buildJsonObject { put("id", 7) }
                    ),
                    null
                )
            ),
            events
        )
    }

    @Test
    fun `gemini mapper preserves function call id and structured args`() {
        val fixture = """{"candidates":[{"index":0,"content":{"role":"model","parts":[{"functionCall":{"id":"call_exact_4","name":"read_url","args":{"url":"https://example.com"}}}]}}]}"""
        val response = NetworkClient.json.decodeFromString<GenerateContentResponse>(fixture)

        assertEquals(
            listOf(
                ProviderWireEvidence.capture(
                    ProviderEvent.ToolCall(
                        callId = "call_exact_4",
                        name = "read_url",
                        arguments = buildJsonObject { put("url", "https://example.com") }
                    ),
                    null
                )
            ),
            GeminiEventMapper.accept(response)
        )
    }

    @Test
    fun `gemini mapper accepts function calls without provider ids`() {
        val fixture = """{"candidates":[{"index":0,"content":{"role":"model","parts":[{"functionCall":{"name":"read_url","args":{"url":"https://example.com"}}}]}}]}"""
        val response = NetworkClient.json.decodeFromString<GenerateContentResponse>(fixture)

        val event = GeminiEventMapper.accept(response).single() as ProviderEvent.ToolCall

        assertTrue(event.callId.isNotBlank())
        assertEquals("read_url", event.name)
        assertEquals(buildJsonObject { put("url", "https://example.com") }, event.arguments)
    }

    @Test
    fun `Responses completion forwards provider token usage`() {
        val fixture = """{"type":"response.completed","response":{"id":"r1","status":"completed","usage":{"input_tokens":100,"output_tokens":42,"total_tokens":142}}}"""
        val events = OpenAIResponsesEventAssembler().accept(NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(fixture))
        assertEquals(ProviderEvent.Usage(100, 42, 142, finishReason = "response.completed"), events.filterIsInstance<ProviderEvent.Usage>().single())
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `Claude usage includes cached input and cumulative output`() {
        val assembler = AnthropicEventAssembler()
        val start = """{"type":"message_start","message":{"id":"m1","model":"claude","content":[],"usage":{"input_tokens":20,"cache_read_input_tokens":30,"cache_creation_input_tokens":10,"output_tokens":1}}}"""
        val delta = """{"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"output_tokens":25}}"""
        val initial = assembler.accept(NetworkClient.json.decodeFromString<MessageResponseChunk>(start))
        assertEquals(ProviderEvent.Usage(60, 1, 61, phase = ProviderUsagePhase.INITIAL), initial.single())
        val events = assembler.accept(NetworkClient.json.decodeFromString<MessageResponseChunk>(delta))
        assertEquals(ProviderEvent.Usage(60, 25, 85, phase = ProviderUsagePhase.INTERIM), events.single())
        val stopped = assembler.accept(MessageStopResponseChunk)
        assertEquals(ProviderEvent.Usage(60, 25, 85, phase = ProviderUsagePhase.FINAL), stopped.filterIsInstance<ProviderEvent.Usage>().single())
        assertEquals(ProviderEvent.Completed, stopped.last())
    }

    @Test
    fun `Gemini usage includes reasoning output without inventing unknown usage`() {
        val fixture = """{"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":8,"thoughtsTokenCount":6,"totalTokenCount":26}}"""
        val events = GeminiEventMapper.accept(NetworkClient.json.decodeFromString<GenerateContentResponse>(fixture))
        assertEquals(ProviderEvent.Usage(12, 14, 26, reasoningTokens = 6, phase = ProviderUsagePhase.INTERIM), events.filterIsInstance<ProviderEvent.Usage>().single())
        val terminal = """{"candidates":[{"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":8,"thoughtsTokenCount":6,"totalTokenCount":26}}"""
        val finalUsage = GeminiEventMapper.accept(NetworkClient.json.decodeFromString<GenerateContentResponse>(terminal)).filterIsInstance<ProviderEvent.Usage>().single { it.totalTokens != null }
        assertEquals(ProviderEvent.Usage(12, 14, 26, reasoningTokens = 6, phase = ProviderUsagePhase.FINAL), finalUsage)
        assertTrue(GeminiEventMapper.accept(GenerateContentResponse()).filterIsInstance<ProviderEvent.Usage>().isEmpty())
    }

    @Test fun responsesOutputLimitPreservesReasonAndReportedReasoningUsage() {
        val fixture = """{"type":"response.incomplete","response":{"id":"r1","status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":20,"output_tokens":4096,"total_tokens":4116,"output_tokens_details":{"reasoning_tokens":4000}}}}"""
        val events = OpenAIResponsesEventAssembler().accept(NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(fixture))
        assertEquals(4000, events.filterIsInstance<ProviderEvent.Usage>().first().reasoningTokens)
        assertEquals("max_tokens", events.filterIsInstance<ProviderEvent.Usage>().last().finishReason)
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().message.contains("output limit"))
    }
}
