package dev.chungjungsoo.gptmobile.data.agent.provider

import android.content.ContextWrapper
import dev.chungjungsoo.gptmobile.data.ModelConstants
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.agent.ProviderWireEvidence
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentBlock
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentBlockType
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentDeltaResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentStartResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ContentStopResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.anthropic.response.MessageStopResponseChunk
import dev.chungjungsoo.gptmobile.data.dto.google.common.Content
import dev.chungjungsoo.gptmobile.data.dto.google.common.FunctionCall
import dev.chungjungsoo.gptmobile.data.dto.google.common.Part
import dev.chungjungsoo.gptmobile.data.dto.google.common.Role as GoogleRole
import dev.chungjungsoo.gptmobile.data.dto.google.request.GenerateContentRequest
import dev.chungjungsoo.gptmobile.data.dto.google.response.Candidate
import dev.chungjungsoo.gptmobile.data.dto.google.response.GenerateContentResponse
import dev.chungjungsoo.gptmobile.data.dto.groq.request.GroqChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.groq.response.GroqChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.dto.groq.response.GroqChoice
import dev.chungjungsoo.gptmobile.data.dto.groq.response.GroqDelta
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatFunctionDelta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatToolCallDelta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.Choice
import dev.chungjungsoo.gptmobile.data.dto.openai.response.Delta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputTextDeltaEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCompletedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseObject
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.AnthropicAPI
import dev.chungjungsoo.gptmobile.data.network.GoogleAPI
import dev.chungjungsoo.gptmobile.data.network.GroqAPI
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.OpenAIAPI
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.UploadedProviderFile
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import dev.chungjungsoo.gptmobile.data.network.userMessage
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.llama.AdvancedSettings
import dev.chungjungsoo.gptmobile.llama.GatewayPerformancePreferences
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

class ProviderAdaptersTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun nextResultReservationSurvivesEveryRemoteAdapterAndPermittedToolRole() = runBlocking {
        val original = RequestConstraints(nextToolResultReserveTokens = 8192)
        for (role in listOf("primary", "github-task-resume", "github-execution-continuation", "github-output-continuation", "github-patch-review-followup", "research-review")) {
            assertEquals(8192, original.forRole(role).nextToolResultReserveTokens)
            assertEquals(0, original.withoutTools().forRole(role).nextToolResultReserveTokens)
        }
        for (role in listOf("synthesis", "title")) {
            assertEquals(0, original.forRole(role).nextToolResultReserveTokens)
        }
        for (constraints in listOf(original.forRole("primary"), original.withoutTools().forRole("primary"))) {
            val tools = if (constraints.allowTools) listOf(definition) else emptyList()
            val openai = FakeOpenAIAPI(ArrayDeque(listOf(emptyFlow())), ArrayDeque(listOf(emptyFlow())))
            val groq = FakeGroqAPI(ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(openai, groq, attachmentEncoder()).openSession(turns(), platform(ClientType.CUSTOM), constraints)
                .streamRound(tools, emptyList()).toList()
            OpenAICompatibleAdapter(openai, groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ), constraints)
                .streamRound(tools, emptyList()).toList()
            OpenAIResponsesAdapter(openai, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI), constraints)
                .streamRound(tools, emptyList()).toList()
            val anthropic = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
            AnthropicMessagesAdapter(anthropic, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC), constraints)
                .streamRound(tools, emptyList()).toList()
            val google = FakeGoogleAPI(ArrayDeque(listOf(emptyFlow())))
            GeminiAdapter(google, attachmentEncoder()).openSession(turns(), platform(ClientType.GOOGLE), constraints)
                .streamRound(tools, emptyList()).toList()
            val configs = openai.configs + groq.configs + anthropic.configs + google.configs
            assertEquals(5, configs.size)
            configs.forEach { config ->
                assertEquals(constraints.nextToolResultReserveTokens, config.nextToolResultReserveTokens)
                assertEquals(constraints.allowTools, config.allowToolRequests)
            }
        }
    }

    @Test fun benchmarkSchemaReachesEveryNativeProviderAndPublishesTheActualContract() = runBlocking {
        val schema = dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFixtureSchemas.basicJson
        val expected = NetworkClient.json.parseToJsonElement(schema)
        val constraints = RequestConstraints(finalResponseSchemaJson = schema, requestRole = "benchmark-readiness")
        val openai = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(emptyFlow())))
        val openaiEvents = OpenAIResponsesAdapter(openai, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI), constraints)
            .streamRound(emptyList(), emptyList()).toList()
        val openaiFormat = requestJson(openai.responseRequests.single()).getValue("text").jsonObject.getValue("format").jsonObject
        assertEquals(expected, openaiFormat["schema"])
        assertEquals(JsonPrimitive(true), openaiFormat["strict"])
        assertEquals("JSON_SCHEMA_STRICT", openaiEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single { it.responseFormatMode != null }.responseFormatMode)

        val anthropic = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
        val anthropicEvents = AnthropicMessagesAdapter(anthropic, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC), constraints)
            .streamRound(emptyList(), emptyList()).toList()
        val anthropicFormat = requestJson(anthropic.requests.single()).getValue("output_config").jsonObject.getValue("format").jsonObject
        assertEquals(expected, anthropicFormat["schema"])
        assertEquals("JSON_SCHEMA", anthropicEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single { it.responseFormatMode != null }.responseFormatMode)

        val google = FakeGoogleAPI(ArrayDeque(listOf(emptyFlow())))
        val googleEvents = GeminiAdapter(google, attachmentEncoder()).openSession(turns(), platform(ClientType.GOOGLE), constraints)
            .streamRound(emptyList(), emptyList()).toList()
        val generation = requestJson(google.requests.single()).getValue("generationConfig").jsonObject
        assertEquals(JsonPrimitive("application/json"), generation["responseMimeType"])
        assertEquals(expected, generation["responseJsonSchema"])
        assertEquals("JSON_SCHEMA", googleEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single { it.responseFormatMode != null }.responseFormatMode)
    }

    @Test fun benchmarkOptionalToolArgumentsAreNotImplicitlyRequiredByResponsesStrictDefaults() = runBlocking {
        val schema = NetworkClient.json.parseToJsonElement("""{"type":"object","properties":{"required":{"type":"string"},"optional":{"type":"integer"}},"required":["required"]}""").jsonObject
        val tool = AgentToolDefinition("fixture_optional", "A bounded fixture", schema)
        val api = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI), RequestConstraints(requestRole = "benchmark"))
            .streamRound(listOf(tool), emptyList()).toList()
        val sent = requireNotNull(api.responseRequests.single().tools).single()
        assertEquals(false, sent.strict)
        assertEquals(schema, sent.parameters)
    }

    @Test fun githubRemoteAdaptersPublishPortableContractsButKeepHostValidation() = runBlocking {
        val definition = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_read")
        val fullHostContract = definition.inputSchema
        val invalid = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":12,"max_lines":12}]}"""
        ) as JsonObject
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(invalid, fullHostContract).isNotEmpty())

        val openai = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAIResponsesAdapter(openai, attachmentEncoder())
            .openSession(turns(), platform(ClientType.OPENAI))
            .streamRound(listOf(definition), emptyList()).toList()
        val wire = requireNotNull(openai.responseRequests.single().tools).single()
        assertEquals(false, wire.strict)
        assertEquals(definition.name, wire.name)
        assertFalse(wire.parameters.toString().contains("oneOf"))
        assertTrue(fullHostContract.toString().contains("oneOf"))

        val compatible = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAICompatibleAdapter(compatible, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.OPENROUTER))
            .streamRound(listOf(definition), emptyList()).toList()
        assertFalse(requestJson(compatible.chatRequests.single()).toString().contains("oneOf"))
    }

    @Test fun openAiGitHubToolSchemaKeepsHostChecksButNeverPublishesUnsupportedOneOf() {
        val original = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_read").inputSchema
        val provider = modelCompatibleGitHubToolSchema(original)
        assertTrue(original.toString().contains("oneOf"))
        assertFalse(provider.toString().contains("oneOf"))
        val beforeFields = (original["properties"] as kotlinx.serialization.json.JsonObject).keys
        val afterFields = (provider["properties"] as kotlinx.serialization.json.JsonObject).keys
        assertEquals(beforeFields, afterFields)
        val invalid = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":20,"max_lines":10}]}"""
        ) as kotlinx.serialization.json.JsonObject
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(invalid, original).isNotEmpty())
        val serialized = kotlinx.serialization.json.Json.encodeToJsonElement(
            dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseFunctionTool.serializer(),
            dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseFunctionTool(
                "github_read",
                "Offline tools",
                provider,
                strict = false
            )
        ).jsonObject
        assertEquals(JsonPrimitive(false), serialized["strict"])
        assertFalse(serialized.toString().contains("oneOf"))
    }

    @Test fun typedToolProtocolParserKindSurvivesProviderAdapterFailureProjection() {
        val valid = dev.chungjungsoo.gptmobile.data.agent.provider.toolCall("call", "weather", "{")
            .single() as ProviderEvent.Failed
        val existing = buildJsonObject { put("http_status", 200) }
        val retained = retainSafeToolProtocolFrameKind(existing, valid)
        assertEquals(JsonPrimitive("MALFORMED_JSON"), retained?.get("tool_protocol_frame_kind"))
        assertEquals(JsonPrimitive(200), retained?.get("http_status"))
        assertFalse(retained.toString().contains("weather"))
        assertFalse(retained.toString().contains("call"))

        val untrusted = valid.copy(
            failureDetails = buildJsonObject {
                put("tool_protocol_frame_kind", "INJECTED_PRIVATE_TEXT")
                put("raw_arguments", "secret")
            }
        )
        assertEquals(existing, retainSafeToolProtocolFrameKind(existing, untrusted))
        assertEquals(existing, retainSafeToolProtocolFrameKind(existing, valid.copy(errorCode = "CHAT_FAILED")))
    }

    @Test fun ordinaryCompatibleChatRetainsTheActualProfileOutputSettingBeforeAdmissionFailure() = runBlocking {
        for (configuredLimit in listOf(null, 0, 8192)) {
            val failure = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(
                message = "The complete input exceeds the observed context; no inference was sent.",
                code = "CONTEXT_CAPACITY_EXCEEDED",
                retryable = false,
                failureDetails = buildJsonObject {
                    put("failed_stage", "provider_admission")
                    put("attempt_dispatch_state", "NOT_DISPATCHED")
                    put("dispatched", false)
                    put("request_replay_allowed", false)
                }
            )
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(error = failure)))))
            val profile = platform(ClientType.LLAMA).copy(uid = "ordinary-capacity-$configuredLimit", maxTokens = configuredLimit)
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile).streamRound(emptyList(), emptyList()).toList()
            val configured = events.filterIsInstance<ProviderEvent.RequestConfigured>().single()
            assertEquals(configuredLimit, configured.configuredProfileOutputTokens)
            assertNull(configured.requestedOutputTokens)
            assertNull(configured.serializedOutputTokens)
            assertEquals("CONTEXT_CAPACITY_EXCEEDED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertTrue(events.indexOf(configured) < events.indexOfFirst { it is ProviderEvent.Failed })
            assertFalse(events.contains(ProviderEvent.Completed))
        }
    }

    @Test fun codeLessOpenRouterStreamErrorRetainsTypedProducerEvidence() = runBlocking {
        val error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(
            message = "Provider response failed without a typed code",
            retryable = false
        )
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(error = error)))))
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.OPENROUTER))
            .streamRound(emptyList(), emptyList())
            .toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals(JsonPrimitive("ABSENT"), failure.failureDetails?.get("provider_error_code_state"))
        assertEquals(JsonPrimitive("OPENAI_COMPAT_STREAM_ERROR_VALUE"), failure.failureDetails?.get("provider_error_origin"))
        assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("NO_TEXT_EMITTED"), failure.failureDetails?.get("stream_answer_state"))
        assertFalse(failure.failureDetails.toString().contains("Provider response failed without a typed code"))
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun streamErrorAnswerEvidenceUsesPublishedTextAfterReasoningSeparation() = runBlocking {
        val error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail("Provider response failed", retryable = false)
        val scenarios = listOf(
            Triple(
                listOf(
                    ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "<think>Unpublished reasoning</think>")))),
                    ChatCompletionChunk(error = error)
                ),
                "",
                "NO_TEXT_EMITTED"
            ),
            Triple(
                listOf(
                    ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "<think>Unpublished reasoning</think>Retained answer.")))),
                    ChatCompletionChunk(error = error)
                ),
                "Retained answer.",
                "PARTIAL_TEXT_EMITTED"
            ),
            Triple(
                listOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Retained answer."), finishReason = "stop")), error = error)),
                "Retained answer.",
                "PARTIAL_TEXT_EMITTED"
            ),
            Triple(
                listOf(
                    ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Retained answer."), finishReason = "stop"))),
                    ChatCompletionChunk(error = error)
                ),
                "Retained answer.",
                "FINAL_TEXT_EMITTED"
            )
        )
        for (type in listOf(ClientType.LLAMA, ClientType.NVIDIA)) {
            for ((chunks, expectedText, expectedState) in scenarios) {
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flow { chunks.forEach { emit(it) } })))
                val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), platform(type).copy(token = "one,two"))
                    .streamRound(emptyList(), emptyList()).toList()
                assertEquals(expectedText, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
                val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
                assertEquals(JsonPrimitive(expectedState), failure.failureDetails?.get("stream_answer_state"))
                assertEquals(JsonPrimitive(if (expectedText.isEmpty()) "BEFORE_VISIBLE_OUTPUT" else "AFTER_VISIBLE_OUTPUT"), failure.failureDetails?.get("failure_boundary"))
                assertEquals(JsonPrimitive("OPENAI_COMPAT_STREAM_ERROR_VALUE"), failure.failureDetails?.get("provider_error_origin"))
                assertEquals(JsonPrimitive("ABSENT"), failure.failureDetails?.get("provider_error_code_state"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
                assertFalse(failure.failureDetails.toString().contains("Unpublished reasoning"))
                assertFalse(events.contains(ProviderEvent.Completed))
                assertEquals(1, api.chatRequests.size)
                assertNull(error.failureDetails)
            }
        }
    }

    @Test fun unrecognizedStreamCodesPreserveAnswerStateAndTheProducingStage() {
        val error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail("private text", code = "unknown_private_code")
        val partial = streamErrorDetails(error, visible = true, finished = false)
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), partial["stream_answer_state"])
        assertEquals(JsonPrimitive("PROVIDER"), partial["failure_origin"])
        assertFalse(partial.toString().contains("private"))
        val original = error.copy(failureDetails = JsonObject(mapOf("failed_stage" to JsonPrimitive("verification"))))
        val final = streamErrorDetails(original, visible = true, finished = true)
        assertEquals(JsonPrimitive("FINAL_TEXT_EMITTED"), final["stream_answer_state"])
        assertEquals(JsonPrimitive("verification"), final["failed_stage"])
    }

    @Test fun benchmarkProgressCannotReplaceVerifiedJobAffinity() = runBlocking {
        for (role in listOf("benchmark", "benchmark-readiness")) {
            for (verified in listOf(null, false, true)) {
                val progress = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress(jobId = "observed-job")
                val metadata = verified?.let { GatewayResponseMetadata(jobId = "bound-job", transportVerified = it) }
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(gatewayMetadata = metadata, gatewayProgress = progress)), emptyFlow())))
                val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), platform(ClientType.LLAMA), RequestConstraints(requestRole = role))
                val events = session.streamRound(listOf(definition), emptyList()).toList()
                session.streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()

                assertNull(api.configs.first().extraHeaders["X-Gateway-Job-ID"])
                assertEquals(if (verified == true) "bound-job" else null, api.configs.last().extraHeaders["X-Gateway-Job-ID"])
                assertEquals(progress, events.filterIsInstance<ProviderEvent.GatewayProgressUpdate>().single().progress)
            }
        }
    }

    @Test fun savedJobBindingPrecedesHistoricalAttemptMetadataAndFailure() = runBlocking {
        val recovery = NetworkClient.json.parseToJsonElement("""{"schema_version":1,"attempt_receipts":[{"attempt":1,"output_allowance":50,"finish_reason":"LENGTH","visible_output_bytes":0,"reasoning_output_bytes":11,"terminal_error_code":"empty_completion","terminal_status_code":200,"backend_response_observed":true,"status":"COMPLETED"}]}""").jsonObject
        for (failed in listOf(false, true)) {
            val chunk = ChatCompletionChunk(
                choices = if (failed) null else listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop")),
                gatewayMetadata = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata(jobId = "original-job", singleflightRole = "saved_result", transportVerified = true),
                gatewayRecovery = recovery.takeUnless { failed },
                error = if (failed) dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail("Original failed attempt", code = "EMPTY_COMPLETION", retryable = false, failureDetails = JsonObject(mapOf("gateway_recovery" to recovery))) else null
            )
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(chunk))))
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.LLAMA)).streamRound(emptyList(), emptyList()).toList()
            val binding = events.indexOfFirst { it is ProviderEvent.GatewayMetadataCaptured }
            val observation = events.indexOfFirst { if (failed) it is ProviderEvent.Failed else it is ProviderEvent.Usage && it.gatewayRecovery != null }
            assertTrue(binding >= 0)
            assertTrue(observation > binding)
            assertTrue(events.filterIsInstance<ProviderEvent.Usage>().all { it.inputTokens == null && it.outputTokens == null })
        }
    }

    @Test fun repairedGatewayMetadataTravelsSeparatelyFromFinalAggregateUsage() = runBlocking {
        val recovery = NetworkClient.json.parseToJsonElement("""{"schema_version":1,"attempt_receipts":[{"attempt":1,"output_allowance":50,"finish_reason":"LENGTH","visible_output_bytes":0,"reasoning_output_bytes":11,"terminal_error_code":"empty_completion","terminal_status_code":200,"backend_response_observed":true,"status":"COMPLETED"},{"attempt":2,"output_allowance":39,"finish_reason":"STOP","visible_output_bytes":9,"reasoning_output_bytes":0,"terminal_error_code":null,"terminal_status_code":200,"backend_response_observed":true,"status":"COMPLETED"}]}""").jsonObject
        for (measured in listOf(false, true)) {
            val chunk = ChatCompletionChunk(
                choices = listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop")),
                gatewayRecovery = recovery,
                usage = if (measured) dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionUsage(promptTokens = 12, completionTokens = 18, totalTokens = 30) else null
            )
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(chunk))))
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.LLAMA)).streamRound(emptyList(), emptyList()).toList()
            val observations = events.filterIsInstance<ProviderEvent.Usage>()
            val metadata = observations.single { it.gatewayRecovery != null }
            assertEquals(recovery, metadata.gatewayRecovery)
            assertEquals(ProviderUsagePhase.INTERIM, metadata.phase)
            assertNull(metadata.inputTokens)
            assertNull(metadata.outputTokens)
            val usage = observations.filter { it.inputTokens != null || it.outputTokens != null }
            assertEquals(if (measured) 1 else 0, usage.size)
            if (measured) {
                assertEquals(12, usage.single().inputTokens)
                assertEquals(18, usage.single().outputTokens)
            }
        }
    }

    @Test fun llamaBenchmarkSerializesItsSchemaInsideJsonObjectFormat() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        val schema = """{"type":"object","properties":{"status":{"type":"string"}},"required":["status"]}"""
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.LLAMA), RequestConstraints(finalResponseSchemaJson = schema, requestRole = "benchmark"))
            .streamRound(emptyList(), emptyList()).toList()
        val wire = NetworkClient.json.parseToJsonElement(NetworkClient.json.encodeToString(ChatCompletionRequest.serializer(), api.chatRequests.single())).jsonObject
        assertEquals(NetworkClient.json.parseToJsonElement("""{"type":"json_object","schema":$schema}"""), wire["response_format"])
    }

    @Test fun openRouterGenericJsonReadinessDoesNotSendAnInvalidStructuredSchema() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1"),
                RequestConstraints(finalResponseSchemaJson = """{"type":"object"}""", requestRole = "benchmark")
            )
            .streamRound(emptyList(), emptyList()).toList()
        val wire = NetworkClient.json.parseToJsonElement(NetworkClient.json.encodeToString(ChatCompletionRequest.serializer(), api.chatRequests.single())).jsonObject
        assertEquals(NetworkClient.json.parseToJsonElement("""{"type":"json_object"}"""), wire["response_format"])
    }

    @Test fun githubClaimExtractionSendsStrictSchemaAndUsesLowAdvertisedReasoning() = runBlocking {
        val unspecified = OpenRouterModelItem("audit/claim-unspecified", supportedParameters = listOf("reasoning"))
        val low = unspecified.copy(
            id = "audit/claim-low",
            reasoning = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = listOf("high", "low"), defaultEffort = "high")
        )
        OpenRouterCatalogLimits.remember(listOf(unspecified, low))
        val schema = """{"type":"json_schema","json_schema":{"name":"github_evidence_claims","strict":true,"schema":{"type":"object","properties":{"claims":{"type":"array","items":{"type":"string"}}},"required":["claims"],"additionalProperties":false}}}"""
        for ((model, effort) in listOf(unspecified to null, low to "low")) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(
                    turns(),
                    platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = model.id, reasoning = true),
                    RequestConstraints(finalResponseSchemaJson = schema, requestRole = "github-claim-extraction")
                )
                .streamRound(emptyList(), emptyList()).toList()
            val request = api.chatRequests.single()
            assertEquals(NetworkClient.json.parseToJsonElement(schema).jsonObject, request.responseFormat)
            assertEquals(model.id, request.model)
            assertEquals(effort, request.reasoning?.effort)
        }
    }

    @Test fun recordedReasoningOnlyRepairUsesSupportedLowEffortWithoutInventingANumericReasoningBudget() = runBlocking {
        val alias = "~deepseek/deepseek-v4-flash-latest"
        OpenRouterCatalogLimits.remember(
            listOf(
                OpenRouterModelItem(
                    alias,
                    contextLength = 1_048_576,
                    supportedParameters = listOf("reasoning", "reasoning_effort", "max_tokens"),
                    reasoning = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = listOf("max", "high", "low", "none"), defaultEffort = "high")
                )
            )
        )
        for (mode in dev.chungjungsoo.gptmobile.data.context.ReasoningMode.entries) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            val constraints = RequestConstraints(
                maxOutputTokens = 4096,
                allowReasoning = mode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF,
                reasoningModeOverride = mode,
                maximizeReasoning = true,
                lockSelectedRoute = true,
                contextCeiling = 8192,
                plannedContextCapacity = dev.chungjungsoo.gptmobile.data.context.PlannedContextCapacity(8192, dev.chungjungsoo.gptmobile.data.context.CapacityProvenance.DECLARED)
            ).forRole(dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.VISIBLE_OUTPUT_REPAIR_ROLE)
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = alias, reasoning = true, maxTokens = 4096), constraints)
                .streamRound(emptyList(), emptyList()).toList()
            val request = api.chatRequests.single()
            val wire = requestJson(request)
            val reasoning = wire.getValue("reasoning").jsonObject
            assertEquals(4096, request.maxTokens)
            assertEquals(alias, request.model)
            assertFalse(reasoning.containsKey("max_tokens"))
            assertEquals(constraints.plannedContextCapacity, api.configs.single().plannedContextCapacity)
            when (mode) {
                dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO -> {
                    assertEquals("low", request.reasoning?.effort)
                    assertFalse(api.configs.single().maximizeReasoning)
                }
                dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON -> {
                    assertEquals("high", request.reasoning?.effort)
                    assertTrue(api.configs.single().maximizeReasoning)
                }
                dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF -> assertEquals(false, request.reasoning?.enabled)
            }
        }
    }

    @Test fun automaticOutputRepairUsesProviderDefaultWhenThereIsNoBoundedEffort() = runBlocking {
        val model = "fixture/high-only"
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(model, supportedParameters = listOf("reasoning"), reasoning = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = listOf("high")))))
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        val profile = platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = model, reasoning = true)
        val constraints = RequestConstraints(maxOutputTokens = 4096, maximizeReasoning = true).forRole(dev.chungjungsoo.gptmobile.data.github.GitHubStageBudget.VISIBLE_OUTPUT_REPAIR_ROLE)
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, constraints).streamRound(emptyList(), emptyList()).toList()
        assertFalse(requestJson(api.chatRequests.single()).containsKey("reasoning"))
        assertFalse(api.configs.single().maximizeReasoning)
        assertEquals(4096, api.chatRequests.single().maxTokens)
    }

    @Test fun conservativeContextIdentityReachesTheSerializedRequestConfiguration() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        val capacity = dev.chungjungsoo.gptmobile.data.context.PlannedContextCapacity(4096, dev.chungjungsoo.gptmobile.data.context.CapacityProvenance.CONSERVATIVE_POLICY)
        val constraints = RequestConstraints(contextCeiling = capacity.tokens, plannedContextCapacity = capacity, maxOutputTokens = 768)
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = "audit/unknown-capacity"), constraints.forRole("github-output-continuation"))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(4096, api.configs.single().contextCeiling)
        assertEquals(capacity, api.configs.single().plannedContextCapacity)
        assertEquals(768, api.chatRequests.single().maxTokens)
    }

    @Test fun issuedSourcePageRoundsLowerAdvertisedEffortAndRestoreItAfterTheLastPage() = runBlocking {
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem("audit/source-cursor", supportedParameters = listOf("reasoning"))))
        val definition = AgentToolDefinition("github_read", "Read source", buildJsonObject { put("type", "object") })
        val constraints = RequestConstraints(maximizeReasoning = true, maxOutputTokens = 2048, requestRole = "primary")
        for (complete in listOf(false, true)) {
            val call = ProviderEvent.ToolCall("saved-result-consume-test", "github_read", buildJsonObject { put("view_cursor", "view:8388608:1536") })
            val page = NetworkClient.json.parseToJsonElement("""{"schema":"github.result.v1","local_page_complete":$complete,"continuation_call":{"tool":"github_read","arguments":{"view_cursor":"view:8389000:8192"}}}""")
            val exchange = AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(page), false)))
            val router = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(router, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = "audit/source-cursor", reasoning = true, maxTokens = 4096), constraints)
                .streamRound(listOf(definition), listOf(exchange)).toList()
            assertEquals(if (complete) "high" else "low", router.chatRequests.single().reasoning?.effort)
            assertEquals(complete, router.configs.single().maximizeReasoning)
            assertEquals(2048, router.chatRequests.single().maxTokens)

            val responses = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(flowOf<ResponsesStreamEvent>(ResponseCompletedEvent(ResponseObject("response", "completed"))))))
            OpenAIResponsesAdapter(responses, attachmentEncoder())
                .openSession(turns(), platform(ClientType.OPENAI).copy(model = "gpt-5.2", reasoning = true, maxTokens = 4096), constraints)
                .streamRound(listOf(definition), listOf(exchange)).toList()
            assertEquals(if (complete) "xhigh" else "low", responses.responseRequests.single().reasoning?.effort)
            assertEquals(complete, responses.configs.single().maximizeReasoning)
            assertEquals(2048, responses.responseRequests.single().maxOutputTokens)
        }
    }

    @Test fun benchmarkRawSchemasUseTheSelectedProvidersResponseFormatOnWire() = runBlocking {
        val schema = """{"type":"object","properties":{"status":{"type":"string"}},"required":["status"],"additionalProperties":false}"""
        for (provider in listOf(ClientType.LLAMA, ClientType.OPENROUTER)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(provider), RequestConstraints(finalResponseSchemaJson = schema, requestRole = "benchmark-readiness"))
                .streamRound(emptyList(), emptyList()).toList()
            val receipt = events.filterIsInstance<ProviderEvent.RequestConfigured>().single { it.responseFormatMode != null }
            assertEquals(if (provider == ClientType.LLAMA) "JSON_SCHEMA" else "JSON_SCHEMA_STRICT", receipt.responseFormatMode)
            if (provider == ClientType.OPENROUTER) assertEquals(true, api.chatRequests.single().provider?.requireParameters)
            val format = requestJson(api.chatRequests.single()).getValue("response_format").jsonObject
            if (provider == ClientType.LLAMA) {
                assertEquals("json_object", format.getValue("type").jsonPrimitive.content)
                assertEquals(NetworkClient.json.parseToJsonElement(schema), format["schema"])
            } else {
                assertEquals("json_schema", format.getValue("type").jsonPrimitive.content)
                assertEquals(NetworkClient.json.parseToJsonElement(schema), format.getValue("json_schema").jsonObject["schema"])
            }
        }
    }

    @Test fun llamaGithubClaimExtractionRetainsItsNamedStrictSchemaOnWire() = runBlocking {
        val schema = dev.chungjungsoo.gptmobile.data.github.GitHubClaimBatches.responseSchemaJson()
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.LLAMA), RequestConstraints(finalResponseSchemaJson = schema, requestRole = "github-claim-extraction"))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(NetworkClient.json.parseToJsonElement(schema), requestJson(api.chatRequests.single())["response_format"])
    }

    @Test fun adaptiveOverridesOllamaAdvancedSamplingOnWireWithoutChangingProfile() = runBlocking {
        val original = platform(ClientType.OLLAMA).copy(temperature = .9f, topP = .8f, ollamaOptions = "{\"temperature\":1.2,\"top_p\":0.7}")
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow(), emptyFlow())))
        val adapter = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
        adapter.openSession(turns(), original, RequestConstraints(githubSampling = dev.chungjungsoo.gptmobile.data.github.GitHubSamplingSettings()).forRole("github-decision-selection"))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(.1f, api.chatRequests.first().temperature)
        assertNull(api.chatRequests.first().topP)
        assertEquals(.1f, api.chatRequests.first().options?.temperature)
        assertNull(api.chatRequests.first().options?.topP)
        assertEquals(original.model, api.chatRequests.first().model)
        adapter.openSession(turns(), original, RequestConstraints()).streamRound(emptyList(), emptyList()).toList()
        assertEquals(1.2f, api.chatRequests.last().temperature)
        assertEquals(.7f, api.chatRequests.last().topP)
        assertEquals(.9f, original.temperature)
    }

    @Test fun gatewayReservationCallbackIsKeptOnlyForVisibleConversationRoles() = runBlocking {
        val reservation: suspend (String) -> Unit = {}
        val original = RequestConstraints(
            gatewayConversationKey = "saved-conversation",
            gatewayConversationId = "canonical-conversation",
            onGatewayCommandPrepared = reservation
        )
        for (role in listOf(null, "primary", "synthesis", "github-review", "requested_length_continuation", "benchmark")) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.LLAMA), original.copy(requestRole = role))
                .streamRound(emptyList(), emptyList()).toList()
            if (role == null || role in setOf("primary", "synthesis")) {
                assertSame(reservation, api.configs.single().onGatewayCommandPrepared)
            } else {
                assertNull(api.configs.single().onGatewayCommandPrepared)
                val helper = original.forRole(role)
                assertNull(helper.gatewayConversationKey)
                assertNull(helper.gatewayConversationId)
                assertNull(helper.onGatewayCommandPrepared)
                assertNull(helper.forRole("primary").onGatewayCommandPrepared)
            }
        }
        assertSame(reservation, original.forRole("primary").withoutTools().onGatewayCommandPrepared)
        assertSame(reservation, original.forRole("synthesis").onGatewayCommandPrepared)
    }

    @Test fun openRouterEffortSortReachesTheRequestAndReceiptWithoutSwitchingModels() = runBlocking {
        val model = "test/selected"
        val profile = platform(ClientType.OPENROUTER).copy(
            apiUrl = "https://openrouter.ai/api/v1",
            model = model,
            openRouterRouting = """{"provider":{"only":["a","b"],"data_collection":"deny"},"fallback_models":["test/other"]}"""
        )
        val chat = listOf(ConversationTurn(MessageV2(chatId = 12, content = "hello", platformType = null), null, isCurrentTurn = true))
        val objectiveSessions = mutableSetOf<String>()
        for ((level, strategy) in listOf(
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT to "latency",
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO to "price"
        )) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(chat, profile, RequestConstraints(intelligenceEffort = level))
                .streamRound(emptyList(), emptyList()).toList()
            val request = api.chatRequests.single()
            val config = api.configs.single()
            assertEquals(model, request.model)
            assertNull(request.models)
            val objective = requireNotNull(request.sessionId)
            assertTrue(objective.matches(Regex("gptmobile-objective-v1-[0-9a-f]{64}")))
            assertTrue("Different effort objectives must not reuse the same provider session", objectiveSessions.add(objective))
            assertEquals(strategy, request.provider?.sort)
            assertEquals(true, request.provider?.allowFallbacks)
            assertEquals(listOf("a", "b"), request.provider?.only)
            assertEquals("deny", request.provider?.dataCollection)
            assertFalse(config.reasoningFallbackCandidatesPresent)
            val receipt = NetworkClient.json.parseToJsonElement(requireNotNull(config.openRouterReceipt).policy).jsonObject
            assertEquals(JsonPrimitive(strategy), receipt["sort"])
            assertEquals(JsonPrimitive(true), receipt["allow_fallbacks"])
        }
    }

    @Test fun githubRouteLockDisablesRouterFallbackAndPreservesItsSelectedConnection() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        val profile = platform(ClientType.OPENROUTER).copy(model = "selected-model", openRouterRouting = """{"provider":{"allow_fallbacks":true}}""")
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = true, requestRole = "github-review"))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(false, api.chatRequests.single().provider?.allowFallbacks)
        assertNull(api.chatRequests.single().models)
        assertEquals(profile.model, api.configs.single().lockedModel)
        assertEquals(profile.apiUrl, api.configs.single().lockedApiUrl)
    }

    @Test fun githubOllamaConnectionRecoveryCannotSwitchToTheEmulatorAddress() = kotlinx.coroutines.test.runTest {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow { throw java.net.ConnectException("Connection refused") },
                    flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop"))))
                )
            )
        )
        val profile = platform(ClientType.OLLAMA).copy(apiUrl = "http://127.0.0.1:11434/v1")
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = true))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, api.configs.size)
        assertTrue(api.configs.all { it.apiUrl == profile.apiUrl })
    }

    @Test fun ollamaUnframedConnectionFailurePreservesEmulatorFallback() = kotlinx.coroutines.test.runTest {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow { throw java.net.ConnectException("Connection refused") },
                    flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop"))))
                )
            )
        )
        val profile = platform(ClientType.OLLAMA).copy(apiUrl = "http://127.0.0.1:11434/v1")
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = false))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(profile.apiUrl, "http://10.0.2.2:11434/v1"), api.configs.map { it.apiUrl })
        assertEquals(2, api.chatRequests.size)
        assertTrue(api.chatRequests.all { it.model == profile.model })
        assertEquals(1_000L, testScheduler.currentTime)
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test fun unknownGatewayOutcomeDoesNotRotateCredentialsOrRetryAReportedCeiling() = runBlocking {
        val message = "Rate limit exceeded; maximum completion tokens is 128."
        val responses = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                listOf(
                    flowOf(
                        dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent(code = "GATEWAY_OUTCOME_UNKNOWN", message = message),
                        dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent(code = "429", message = "Rate limit exceeded")
                    )
                )
            )
        )
        val responseEvents = OpenAIResponsesAdapter(responses, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI).copy(token = "one,two"))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, responses.responseRequests.size)
        assertEquals("GATEWAY_OUTCOME_UNKNOWN", responseEvents.filterIsInstance<ProviderEvent.Failed>().single().errorCode)

        val compatible = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flowOf(
                        ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(message, code = "GATEWAY_OUTCOME_UNKNOWN")),
                        ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail("Rate limit exceeded", code = "429"))
                    )
                )
            )
        )
        val chatEvents = OpenAICompatibleAdapter(compatible, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.LLAMA).copy(token = "one,two"))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, compatible.chatRequests.size)
        assertEquals("GATEWAY_OUTCOME_UNKNOWN", chatEvents.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun strictRouterKeepsToolsAndTheBatchBoundWhenParallelSwitchIsUnavailable() = runBlocking {
        val model = OpenRouterModelItem("fixture/tools-only", supportedParameters = listOf("tools", "tool_choice"))
        OpenRouterCatalogLimits.remember(listOf(model))
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        val selected = platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = model.id, openRouterRouting = """{"provider":{"require_parameters":true}}""")
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), selected, RequestConstraints(lockSelectedRoute = true))
            .streamRound(listOf(definition), emptyList()).toList()
        val request = api.chatRequests.single()
        val wire = requestJson(request)
        assertFalse("parallel_tool_calls" in wire)
        assertTrue(wire.toString().contains("at most 8 tool calls"))
        assertEquals(true, request.provider?.requireParameters)
        assertEquals(false, request.provider?.allowFallbacks)
        assertEquals(listOf(definition.name), request.tools?.map { it.function.name })
    }

    @Test fun activeToolRequestsUseNativeBatchControlsAndBoundUnqualifiedRoutesByInstructions() = runBlocking {
        val responses = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAIResponsesAdapter(responses, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
            .streamRound(listOf(definition), emptyList()).toList()
        val responseRequest = responses.responseRequests.single()
        assertEquals("false", requestJson(responseRequest)["parallel_tool_calls"]?.jsonPrimitive?.content)
        assertTrue(responseRequest.instructions.orEmpty().contains("at most 8 tool calls"))
        assertEquals(1, responseRequest.tools?.size)

        for (type in listOf(ClientType.OPENROUTER, ClientType.LLAMA, ClientType.CUSTOM)) {
            val compatible = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(compatible, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(type))
                .streamRound(listOf(definition), emptyList()).toList()
            val request = requestJson(compatible.chatRequests.single())
            assertEquals(if (type == ClientType.CUSTOM) null else "false", request["parallel_tool_calls"]?.jsonPrimitive?.content)
            assertTrue("$type must receive the per-response tool-call bound", request.toString().contains("at most 8 tool calls"))
            assertEquals(1, compatible.chatRequests.single().tools?.size)
        }

        val groq = FakeGroqAPI(ArrayDeque(listOf(emptyFlow())))
        OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ))
            .streamRound(listOf(definition), emptyList()).toList()
        assertEquals("false", requestJson(groq.requests.single())["parallel_tool_calls"]?.jsonPrimitive?.content)
        assertTrue(requestJson(groq.requests.single()).toString().contains("at most 8 tool calls"))
        assertEquals(1, groq.requests.single().tools?.size)

        val anthropic = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
        AnthropicMessagesAdapter(anthropic, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC))
            .streamRound(listOf(definition), emptyList()).toList()
        val choice = requestJson(anthropic.requests.single())["tool_choice"]!!.jsonObject
        assertEquals("auto", choice["type"]?.jsonPrimitive?.content)
        assertEquals("true", choice["disable_parallel_tool_use"]?.jsonPrimitive?.content)
        assertEquals(1, anthropic.requests.single().tools?.size)
    }

    @Test fun frozenCombinedWriterPromptReachesEveryRemoteAdapterUnchanged() = runBlocking {
        val prompt = "Frozen editorial instructions.\nReturn only the requested record format."
        for (role in dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.entries.filter { it.finalization }) {
            val combined = dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext(
                dev.chungjungsoo.gptmobile.data.agent.CombinedRequestedPolicy(),
                rootBudgetId = "frozen-prompt-test",
                role = role
            )
            val constraints = RequestConstraints(allowTools = false, combined = combined)
            fun profile(type: ClientType) = platform(type).copy(systemPrompt = prompt, disableAllTools = true)

            val responses = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAIResponsesAdapter(responses, attachmentEncoder())
                .openSession(turns(), profile(ClientType.OPENAI), constraints)
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(prompt, responses.responseRequests.single().instructions)
            assertTrue(responses.responseRequests.single().tools.isNullOrEmpty())
            assertNull(responses.responseRequests.single().parallelToolCalls)

            for (type in listOf(ClientType.CUSTOM, ClientType.LLAMA)) {
                val compatible = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
                OpenAICompatibleAdapter(compatible, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), profile(type), constraints)
                    .streamRound(emptyList(), emptyList()).toList()
                val request = compatible.chatRequests.single()
                val system = request.messages.single { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.SYSTEM }
                assertEquals(prompt, system.content.orEmpty().filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent>().joinToString("") { it.text })
                assertTrue(request.tools.isNullOrEmpty())
                assertEquals("none", request.toolChoice)
                if (type == ClientType.LLAMA) assertEquals("false", compatible.configs.single().extraHeaders["X-Gateway-Allow-Local-Tools"])
            }

            val anthropic = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
            AnthropicMessagesAdapter(anthropic, attachmentEncoder())
                .openSession(turns(), profile(ClientType.ANTHROPIC), constraints)
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(prompt, anthropic.requests.single().systemPrompt)
            assertTrue(anthropic.requests.single().tools.isNullOrEmpty())
            assertNull(anthropic.requests.single().toolChoice)

            val google = FakeGoogleAPI(ArrayDeque(listOf(emptyFlow())))
            GeminiAdapter(google, attachmentEncoder())
                .openSession(turns(), profile(ClientType.GOOGLE), constraints)
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(prompt, google.requests.single().systemInstruction?.parts?.single()?.text)
            assertTrue(google.requests.single().tools.isNullOrEmpty())
        }
    }

    @Test fun separatelyAuthorizedGatewayToolsRemainAvailableOnlyBeforeClientToolHistory() = runBlocking {
        for (finalizing in listOf(false, true)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Done."), finishReason = "stop")))))))
            val exchanges = if (finalizing) listOf(AgentToolExchange(listOf(ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap()))), listOf(AgentToolResult("read", ToolResultContent.Text("evidence"), false)))) else emptyList()
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.LLAMA).copy(disableAllTools = false, disableLocalTools = false), RequestConstraints(allowGatewayLocalTools = true, requestRole = "delegate"))
                .streamRound(emptyList(), exchanges).toList()
            assertEquals((!finalizing).toString(), api.configs.single().extraHeaders["X-Gateway-Allow-Local-Tools"])
            assertEquals(if (finalizing) "none" else null, api.chatRequests.single().toolChoice)
            assertEquals(finalizing, requestJson(api.chatRequests.single()).toString().contains("No tools are available for this request"))
        }
    }

    @Test fun finalizationDisablesLlamaToolsAndGatewayInjectionEvenWhenProfileAllowsTools() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Done."), finishReason = "stop")))))))
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.LLAMA).copy(disableAllTools = false))
            .streamRound(emptyList(), emptyList()).toList()
        val request = api.chatRequests.single()
        assertEquals("none", request.toolChoice)
        assertTrue(request.tools.isNullOrEmpty())
        assertTrue(requestJson(request).toString().contains("No tools are available for this request"))
        assertEquals("false", api.configs.single().extraHeaders["X-Gateway-Allow-Local-Tools"])
    }

    @Test fun trailingTransportFailureCannotReplaceAnOriginalStructuredRejection() = runBlocking {
        val details = kotlinx.serialization.json.buildJsonObject {
            put("failed_stage", JsonPrimitive("tool_continuation"))
            put("retryable", JsonPrimitive(false))
            put("job_id", JsonPrimitive("saved"))
        }
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    kotlinx.coroutines.flow.flow {
                        emit(ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail("Return pending results", code = "client_tool_results_required", retryable = false, failureDetails = details)))
                        throw java.io.IOException("Connection reset")
                    }
                )
            )
        )
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.LLAMA)).streamRound(emptyList(), emptyList()).toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().last()
        assertEquals("CLIENT_TOOL_RESULTS_REQUIRED", failure.errorCode)
        assertEquals(details, failure.failureDetails)
        assertEquals("Return pending results", failure.message)
    }

    @Test fun recoveredPartialAnswerSurvivesItsFailureWithoutExecutingRecoveredCalls() = runBlocking {
        val chunk = ChatCompletionChunk(
            gatewayMetadata = GatewayResponseMetadata(jobId = "saved", singleflightRole = "saved_result"),
            choices = listOf(Choice(delta = Delta(content = "Retained partial answer.", toolCalls = listOf(ChatToolCallDelta(index = 0, id = "must-not-run", function = ChatFunctionDelta(name = "github_write", arguments = "{}")))), finishReason = "tool_calls")),
            error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail("Saved template rejected", code = "BACKEND_TEMPLATE_INVALID", retryable = false)
        )
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(chunk))))
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.LLAMA)).streamRound(emptyList(), emptyList()).toList()
        assertEquals("Retained partial answer.", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        assertEquals("BACKEND_TEMPLATE_INVALID", events.filterIsInstance<ProviderEvent.Failed>().last().errorCode)
        assertEquals(1, api.chatRequests.size)
    }

    @Test fun gatewayFinalizationPreservesFailedResultIdsWithoutAdvertisingTools() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(gatewayMetadata = GatewayResponseMetadata(jobId = "saved", transportVerified = true))), emptyFlow())))
        val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.LLAMA))
        session.streamRound(listOf(definition), emptyList()).toList()
        session.streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(result.copy(isError = true))))).toList()
        val request = api.chatRequests.last()
        assertEquals("saved", api.configs.last().extraHeaders["X-Gateway-Job-ID"])
        assertEquals(call.callId, request.messages.last { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.TOOL }.toolCallId)
        assertTrue(request.tools.isNullOrEmpty())
        assertEquals("none", request.toolChoice)
    }

    @Test fun llamaInstantEligibilityCannotOverrideExplicitOrEngineeringPolicy() = runBlocking {
        val profile = platform(ClientType.LLAMA).copy(reasoning = true, maxTokens = 4096)
        val instant = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
        val base = RequestConstraints(intelligenceEffort = instant, maxOutputTokens = 1024, allowTools = false)
        val cases = listOf(
            base to true,
            base.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON) to false,
            base.copy(reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF) to false,
            base.copy(allowReasoning = false) to false,
            base.copy(maximizeReasoning = true) to false,
            base.copy(sourceTranslation = true) to false,
            base.copy(queuePersistent = true) to false,
            base.copy(originalRequestLineage = "retained") to false,
            base.copy(intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST) to false
        )
        for ((constraints, expected) in cases) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, constraints)
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(expected, api.configs.single().preferCachedInstantReasoning)
            assertEquals(constraints.intelligenceEffort, api.configs.single().requestedIntelligenceEffort)
            assertEquals(1024, api.chatRequests.single().maxTokens)
            assertTrue(api.chatRequests.single().tools.isNullOrEmpty())
        }
    }

    @Test fun acceptedEffortAndExplicitOffSurviveCompatibleAndFreeRequestAdmission() = runBlocking {
        val provider = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.BLOCKRUN
        val known = platform(ClientType.FREE).copy(apiUrl = provider.apiUrl, model = provider.model, reasoning = true, maxTokens = 4096)
        val unknown = platform(ClientType.CUSTOM).copy(reasoning = true, maxTokens = 4096)
        for (profile in listOf(known, unknown)) {
            for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6)) {
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Answer."), finishReason = "stop")))))))
                val constraints = RequestConstraints(
                    intelligenceEffort = effort,
                    reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF,
                    maximizeReasoning = true,
                    maxOutputTokens = 1024,
                    allowTools = false
                )
                OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), profile, constraints)
                    .streamRound(emptyList(), emptyList()).toList()
                val request = api.chatRequests.single()
                val config = api.configs.single()
                assertEquals(effort, config.requestedIntelligenceEffort)
                assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, config.reasoningMode)
                assertEquals(1024, request.maxTokens)
                assertTrue(request.tools.isNullOrEmpty())
                val receipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt.fromPayload(requestJson(request).toString(), config)
                assertTrue(receipt.disableRequested)
                assertEquals(effort, receipt.requestedIntelligenceEffort)
                assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
                if (profile == known) {
                    assertEquals(JsonPrimitive(false), request.chatTemplateKwargs?.get("enable_thinking"))
                    assertTrue(receipt.transmitsDisable)
                } else {
                    assertNull(request.chatTemplateKwargs)
                    assertFalse(receipt.transmitsDisable)
                }
            }
        }
    }

    @Test fun sortedRouterProfilePreservesSixSliderChoicesThroughTheRealAdapter() = runBlocking {
        val model = "fixture/sorted-model"
        val efforts = listOf("minimal", "low", "medium", "high", "xhigh", "max")
        val capability = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = efforts)
        OpenRouterCatalogLimits.remember(listOf(OpenRouterModelItem(model, supportedParameters = listOf("reasoning"), reasoning = capability)))
        val profile = platform(ClientType.OPENROUTER).copy(
            apiUrl = "https://openrouter.ai/api/v1",
            model = model,
            reasoning = false,
            maxTokens = 4096,
            openRouterRouting = """{"stream":false,"provider":{"allow_fallbacks":false,"sort":"throughput"}}"""
        )
        val automatic = dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference(
            dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO,
            dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin.LEGACY_PROFILE
        )
        for ((index, effort) in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6).withIndex()) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            val constraints = RequestConstraints(
                intelligenceEffort = effort,
                allowTools = false,
                reasoningModeOverride = automatic.mode,
                profileReasoningPreference = automatic
            )
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, constraints).streamRound(emptyList(), emptyList()).toList()
            val request = api.chatRequests.single()
            val receipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt.fromPayload(requestJson(request).toString(), api.configs.single())
            assertEquals(effort, receipt.requestedIntelligenceEffort)
            assertEquals("reasoning.effort=${(efforts + "medium")[index]}", receipt.transmittedControl)
            assertEquals("throughput", request.provider?.sort)
            assertEquals(false, request.provider?.allowFallbacks)
            assertEquals(model, request.model)
            assertNull(request.models)
        }
    }

    @Test fun routerExplicitOnWithDisabledProfileUsesOnlyAdvertisedBoundedControl() = runBlocking {
        val known = "fixture/adaptive-explicit-on-low"
        val unknown = "fixture/adaptive-explicit-on-unknown"
        val highOnly = "fixture/adaptive-explicit-on-high-only"
        OpenRouterCatalogLimits.remember(
            listOf(
                OpenRouterModelItem(known, supportedParameters = listOf("reasoning"), reasoning = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = listOf("low", "high"))),
                OpenRouterModelItem(highOnly, supportedParameters = listOf("reasoning"), reasoning = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = listOf("high")))
            )
        )
        val on = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON
        val off = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
        val auto = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6)) {
            for (model in listOf(known, unknown, highOnly)) {
                for ((mode, allowed) in listOf(on to true, on to false, off to true, auto to true)) {
                    val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
                    val constraints = RequestConstraints(
                        intelligenceEffort = effort,
                        reasoningModeOverride = mode,
                        allowReasoning = allowed,
                        maxOutputTokens = 1024,
                        allowTools = false
                    )
                    val profile = platform(ClientType.OPENROUTER).copy(apiUrl = "https://openrouter.ai/api/v1", model = model, reasoning = false, maxTokens = 4096)
                    OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                        .openSession(turns(), profile, constraints)
                        .streamRound(emptyList(), emptyList()).toList()
                    val request = api.chatRequests.single()
                    val config = api.configs.single()
                    val receipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt.fromPayload(requestJson(request).toString(), config)
                    if (mode == on && allowed) {
                        val expectedEffort = when (effort) {
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT,
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST -> "low".takeIf { model == known }
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.MEDIUM, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED -> null
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP,
                            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> "high".takeIf { model in setOf(known, highOnly) }
                        }
                        assertEquals("$effort / $model", expectedEffort, request.reasoning?.effort)
                        assertFalse(receipt.transmitsDisable)
                        if (expectedEffort == null) assertNull(request.reasoning)
                    } else {
                        assertEquals(false, request.reasoning?.enabled)
                        assertTrue(receipt.transmitsDisable)
                    }
                    assertEquals(!allowed || mode == off, receipt.disableRequested)
                    assertEquals(mode, config.reasoningMode)
                    assertEquals(effort, receipt.requestedIntelligenceEffort)
                    assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
                    assertEquals(1024, request.maxTokens)
                    assertTrue(request.tools.isNullOrEmpty())
                }
            }
        }
    }

    @Test fun knownBlockRunBinaryReasoningHonorsExplicitOnOnlyWhenPermittedAtEveryEffort() = runBlocking {
        val provider = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.BLOCKRUN
        val profile = platform(ClientType.FREE).copy(apiUrl = provider.apiUrl, model = provider.model, reasoning = false, maxTokens = 4096)
        val on = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON
        val auto = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
        val off = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
        val cases = listOf(
            Triple(on, true, true),
            Triple(on, false, false),
            Triple(auto, true, false),
            Triple(off, true, false)
        )
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6)) {
            for ((mode, allowed, expected) in cases) {
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
                val constraints = RequestConstraints(
                    intelligenceEffort = effort,
                    reasoningModeOverride = mode,
                    allowReasoning = allowed,
                    maxOutputTokens = 1024,
                    allowTools = false
                )
                OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), profile, constraints)
                    .streamRound(emptyList(), emptyList()).toList()
                val request = api.chatRequests.single()
                val config = api.configs.single()
                val receipt = dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt.fromPayload(requestJson(request).toString(), config)
                assertEquals(JsonPrimitive(expected), request.chatTemplateKwargs?.get("enable_thinking"))
                assertEquals(mode, config.reasoningMode)
                assertEquals(effort, receipt.requestedIntelligenceEffort)
                assertEquals(!allowed || mode == off, receipt.disableRequested)
                assertEquals(!expected, receipt.transmitsDisable)
                assertEquals(JsonPrimitive("NOT_MEASURED"), receipt.evidence()["effective_settings_source"])
                assertEquals(1024, request.maxTokens)
                assertTrue(request.tools.isNullOrEmpty())
            }
        }
    }

    @Test fun freeContinuationPreservesFullAnswerDigestOutsideTheBoundedWirePrompt() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Continued answer."), finishReason = "stop")))))))
        val digest = dev.chungjungsoo.gptmobile.data.research.researchHash("Full committed answer which is not replayed in the wire prompt.")
        val provider = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.AI_HORDE
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.FREE).copy(apiUrl = provider.apiUrl, model = "automatic"),
                RequestConstraints(allowTools = false, requestRole = "requested_length_continuation", continuationPrefixDigest = digest)
            ).streamRound(emptyList(), emptyList()).toList()
        assertEquals(digest, api.configs.single().continuationPrefixDigest)
        assertEquals("requested_length_continuation", api.configs.single().requestRole)
        assertFalse(requestJson(api.chatRequests.single()).toString().contains(digest))
    }

    @Test fun compatibleWriterBindsServedRouteBeforePublishingUsage() = runBlocking {
        val profile = platform(ClientType.CUSTOM).copy(model = "auto-route", maxTokens = 8192)
        val key = dev.chungjungsoo.gptmobile.data.agent.CombinedWriterObservations.key(profile)
        dev.chungjungsoo.gptmobile.data.agent.CombinedWriterObservations.clearForTest()
        try {
            dev.chungjungsoo.gptmobile.data.agent.CombinedWriterObservations.recordRoute(key, "previous", "old-backend", null, false)
            val chunk = NetworkClient.json.decodeFromString<ChatCompletionChunk>("""{"model":"current","provider":"new-backend","choices":[{"delta":{"content":"A complete answer."},"finish_reason":"stop"}],"usage":{"completion_tokens":200,"completion_tokens_details":{"reasoning_tokens":145}}}""")
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(chunk))))
            val combined = dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext(
                dev.chungjungsoo.gptmobile.data.agent.CombinedRequestedPolicy(),
                rootBudgetId = "observation-test",
                role = dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole.SYNTHESIS
            )
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, RequestConstraints(maxOutputTokens = 4096, allowTools = false, allowReasoning = false, combined = combined))
                .streamRound(emptyList(), emptyList()).toList()
            val usage = events.filterIsInstance<ProviderEvent.Usage>().single { it.reasoningTokens == 145 }
            assertTrue(usage.writerObservationKey != null)
            val observed = dev.chungjungsoo.gptmobile.data.agent.CombinedWriterObservations.get(requireNotNull(usage.writerObservationKey))
            assertEquals("current", observed?.servedModel)
            assertEquals("new-backend", observed?.backend)
        } finally {
            dev.chungjungsoo.gptmobile.data.agent.CombinedWriterObservations.clearForTest()
        }
    }

    @Test fun compatibleAdapterPreservesTypedPayloadFailureInsteadOfLegacyProviderCode() = runBlocking {
        val error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(
            "TOOL_CHOICE_MISMATCH: tool use was disabled",
            "tool_choice_mismatch",
            "tool_use_failed"
        )
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(error = error)))))
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.CUSTOM))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("TOOL_CHOICE_MISMATCH", events.filterIsInstance<ProviderEvent.Failed>().last().errorCode)
    }

    @Test fun llm7TokenReachesTheCompatibleAdapterWhileAnonymousTokensAreStripped() = runBlocking {
        for (provider in listOf(dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.LLM7, dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.KILO)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "OK"), finishReason = "stop")))))))
            val profile = provider.applyTo(platform(ClientType.FREE).copy(apiUrl = provider.apiUrl, token = "synthetic-token"))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), profile).streamRound(emptyList(), emptyList()).toList()
            assertEquals(if (provider.acceptsUserToken) "synthetic-token" else null, api.configs.single().token)
            assertEquals(provider, api.configs.single().freeProvider)
        }
    }

    @Test fun groqRetainsUsageAfterTheFinishedChoiceAndStopsAtTransportDone() = runBlocking {
        for (usageJson in listOf(
            """{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":7,"total_tokens":17}}""",
            """{"choices":[],"x_groq":{"usage":{"prompt_tokens":10,"completion_tokens":7,"total_tokens":17}}}"""
        )) {
            val terminal = NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(
                """{"choices":[{"index":0,"delta":{"content":"Finished"},"finish_reason":"stop"}]}"""
            )
            val usage = NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(usageJson)
            val api = FakeGroqAPI(
                ArrayDeque(
                    listOf(
                        flow {
                            emit(terminal)
                            emit(usage)
                            emit(GroqChatCompletionChunk(streamFinished = true))
                            error("The adapter must stop at the explicit transport receipt")
                        }
                    )
                )
            )
            val events = OpenAICompatibleAdapter(FakeOpenAIAPI(), api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.GROQ)).streamRound(emptyList(), emptyList()).toList()
            assertEquals(ProviderEvent.Usage(10, 7, 17, phase = ProviderUsagePhase.FINAL), events.filterIsInstance<ProviderEvent.Usage>().single { it.totalTokens != null })
            assertEquals(1, events.count { it == ProviderEvent.Completed })
            assertFalse(events.any { it is ProviderEvent.Failed })
        }
    }

    @Test fun completedResponsesStreamKeepsItsTerminalReceiptWhenCleanupThrows() = runBlocking {
        val stream = flow<ResponsesStreamEvent> {
            emit(OutputTextDeltaEvent("item", 0, 0, "Complete answer"))
            emit(ResponseCompletedEvent(ResponseObject("response", "completed")))
            throw IllegalStateException("Connection closed during cleanup")
        }
        val api = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(stream)))
        val events = OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("Complete answer", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
        assertTrue(events.none { it is ProviderEvent.Failed })
        assertEquals(1, api.responseRequests.size)
    }

    @Test fun responsesStreamThrowAfterVisibleOutputRetainsTextAndDisablesReplay() = runBlocking {
        val stream = flow<ResponsesStreamEvent> {
            emit(OutputTextDeltaEvent("item", 0, 0, "Partial answer"))
            throw IllegalStateException("Interrupted after output")
        }
        val api = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(stream)))
        val events = OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("Partial answer", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("INCOMPLETE_PROVIDER_STREAM", failure.errorCode)
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), failure.failureDetails?.get("stream_answer_state"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertFalse(events.contains(ProviderEvent.Completed))
        assertEquals(1, api.responseRequests.size)
    }

    @Test fun openRouterMessageOnlyFailureAfterVisibleTextRetainsTheAnswerAndPreventsReplay() = runBlocking {
        val stream = flowOf(
            ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Saved words")))),
            ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(message = "Upstream stopped"))
        )
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(stream)))
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OPENROUTER))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("Saved words", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        // A provider error value is different from a missing transport terminal receipt.
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals(JsonPrimitive("ABSENT"), failure.failureDetails?.get("provider_error_code_state"))
        assertEquals(JsonPrimitive("OPENAI_COMPAT_STREAM_ERROR_VALUE"), failure.failureDetails?.get("provider_error_origin"))
        assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), failure.failureDetails?.get("stream_answer_state"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
        assertFalse(failure.transportComplete)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertEquals(1, api.chatRequests.size)
    }

    @Test fun missingTerminalReceiptRetainsVisibleTextAndNeverBindsAReplay() = runBlocking {
        for (visible in listOf(false, true)) {
            val text = "Retained partial"
            val responses = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(if (visible) flowOf(OutputTextDeltaEvent("item", 0, 0, text)) else emptyFlow())))
            val compatible = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(if (visible) flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = text))))) else emptyFlow())))
            val groq = FakeGroqAPI(ArrayDeque(listOf(if (visible) flowOf(GroqChatCompletionChunk(choices = listOf(GroqChoice(index = 0, delta = GroqDelta(content = text))))) else emptyFlow())))
            val sessions = listOf(
                OpenAIResponsesAdapter(responses, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI)),
                OpenAICompatibleAdapter(compatible, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OPENROUTER)),
                OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ))
            )
            for (session in sessions) {
                val events = session.streamRound(emptyList(), emptyList()).toList()
                val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                assertEquals(if (visible) text else "", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
                assertEquals("INCOMPLETE_PROVIDER_STREAM", failure.errorCode)
                assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
                assertEquals(JsonPrimitive(if (visible) "PARTIAL_TEXT_EMITTED" else "NO_TEXT_EMITTED"), failure.failureDetails?.get("stream_answer_state"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
                assertFalse(failure.transportComplete)
                assertFalse(events.contains(ProviderEvent.Completed))
            }
            assertEquals(1, responses.responseRequests.size)
            assertEquals(1, compatible.chatRequests.size)
            assertEquals(1, groq.requests.size)
        }
    }

    @Test fun compatiblePartialUsageStaysInterimUntilTheFinalUsageReceipt() = runBlocking {
        val partial = NetworkClient.json.decodeFromString<ChatCompletionChunk>(
            """{"choices":[{"index":0,"delta":{"content":"Partial"}}],"usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12}}"""
        )
        val terminal = NetworkClient.json.decodeFromString<ChatCompletionChunk>(
            """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}"""
        )
        val finalUsage = NetworkClient.json.decodeFromString<ChatCompletionChunk>(
            """{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":7,"total_tokens":17}}"""
        )
        for (complete in listOf(false, true)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(if (complete) flowOf(partial, terminal, finalUsage) else flowOf(partial))))
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.CUSTOM)).streamRound(emptyList(), emptyList()).toList()
            val usage = events.filterIsInstance<ProviderEvent.Usage>().filter { it.totalTokens != null }
            assertEquals(ProviderUsagePhase.INTERIM, usage.first().phase)
            assertEquals(if (complete) ProviderEvent.Completed else events.filterIsInstance<ProviderEvent.Failed>().single(), events.last())
            if (complete) assertEquals(ProviderEvent.Usage(10, 7, 17, phase = ProviderUsagePhase.FINAL), usage.last())
        }
    }

    @Test fun malformedToolArgumentsProduceOneFailureAndCannotCompleteTheRound() = runBlocking {
        val payload = """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call1","type":"function","function":{"name":"weather","arguments":"{"}}]},"finish_reason":"tool_calls"}]}"""
        for (type in listOf(ClientType.CUSTOM, ClientType.GROQ)) {
            val openai = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(NetworkClient.json.decodeFromString<ChatCompletionChunk>(payload)))))
            val groq = FakeGroqAPI(ArrayDeque(listOf(flowOf(NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(payload)))))
            val events = OpenAICompatibleAdapter(openai, groq, attachmentEncoder())
                .openSession(turns(), platform(type)).streamRound(listOf(definition), emptyList()).toList()
            assertEquals("TOOL_PROTOCOL_INVALID_FRAME", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertFalse(events.any { it is ProviderEvent.ToolCall || it == ProviderEvent.Completed })
        }
    }

    @Test fun outputLimitRetainsTheProtocolFailureAndDoesNotAuthorizeIncompleteToolContinuation() = runBlocking {
        val partial = """{"choices":[{"index":0,"delta":{"content":"Saved research.","tool_calls":[{"index":0,"id":"call1","type":"function","function":{"name":"weather","arguments":"{"}}]}}]}"""
        val limited = """{"choices":[{"index":0,"delta":{},"finish_reason":"length"}]}"""
        for (type in listOf(ClientType.CUSTOM, ClientType.LLAMA, ClientType.GROQ)) {
            val openai = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flowOf(
                            NetworkClient.json.decodeFromString<ChatCompletionChunk>(partial),
                            NetworkClient.json.decodeFromString<ChatCompletionChunk>(limited),
                            ChatCompletionChunk(streamFinished = true)
                        )
                    )
                )
            )
            val groq = FakeGroqAPI(
                ArrayDeque(
                    listOf(
                        flowOf(
                            NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(partial),
                            NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(limited),
                            GroqChatCompletionChunk(streamFinished = true)
                        )
                    )
                )
            )
            val events = OpenAICompatibleAdapter(openai, groq, attachmentEncoder())
                .openSession(turns(), platform(type)).streamRound(listOf(definition), emptyList()).toList()
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertTrue(dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(failure.message))
            assertFalse(failure.transportComplete)
            assertEquals("TOOL_PROTOCOL_INVALID_FRAME", failure.errorCode)
            assertFalse(events.any { it is ProviderEvent.ToolCall || it == ProviderEvent.Completed })
            assertEquals("Saved research.", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        }
    }

    @Test fun groqTextOnlyLengthRemainsEligibleForBoundedContinuation() = runBlocking {
        val payload = """{"choices":[{"index":0,"delta":{"content":"Retained output."},"finish_reason":"length"}]}"""
        val groq = FakeGroqAPI(ArrayDeque(listOf(flowOf(NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(payload), GroqChatCompletionChunk(streamFinished = true)))))
        val events = OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder())
            .openSession(turns(), platform(ClientType.GROQ)).streamRound(emptyList(), emptyList()).toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertTrue(failure.transportComplete)
        assertEquals("OUTPUT_LIMIT", failure.errorCode)
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(failure.message))
        assertEquals("Retained output.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertFalse(events.contains(ProviderEvent.Completed))
    }

    @Test fun groqCredentialRotationIsAllowedOnlyBeforeDeliveringPayload() = runBlocking {
        for (delivered in listOf(false, true)) {
            val failure = NetworkClient.json.decodeFromString<GroqChatCompletionChunk>("""{"error":{"message":"Rate limit exceeded","code":"429"}}""")
            val first = if (delivered) {
                flowOf(GroqChatCompletionChunk(choices = listOf(GroqChoice(index = 0, delta = GroqDelta(content = "Retained partial.")))), failure)
            } else {
                flowOf(failure)
            }
            val groq = FakeGroqAPI(ArrayDeque(listOf(first, flowOf(GroqChatCompletionChunk(choices = listOf(GroqChoice(index = 0, delta = GroqDelta(content = "Completed."), finishReason = "stop")))))))
            val events = OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder())
                .openSession(turns(), platform(ClientType.GROQ).copy(uid = "groq-rotation-${java.util.UUID.randomUUID()}", token = "first,second"))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(if (delivered) 1 else 2, groq.requests.size)
            assertEquals(if (delivered) "Retained partial." else "Completed.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals(!delivered, events.contains(ProviderEvent.Completed))
            assertEquals(delivered, events.any { it is ProviderEvent.Failed })
            if (!delivered) assertEquals(2, groq.configs.map { it.token }.distinct().size)
        }
    }

    @Test fun llamaNativeToolsSerializeTheAdmittedBudgetAndReportTheSameEffectiveLimit() = runBlocking {
        data class Scenario(val profile: Int?, val admitted: Int?, val providerCeiling: Int?, val expected: Int)
        for (scenario in listOf(
            Scenario(null, null, null, 4096),
            Scenario(8192, null, null, 8192),
            Scenario(16384, 12288, null, 12288),
            Scenario(16384, 12288, 6144, 6144),
            Scenario(8192, 2048, 6144, 2048)
        )) {
            val profile = platform(ClientType.LLAMA).copy(apiUrl = "https://budget-${java.util.UUID.randomUUID()}.example/v1", maxTokens = scenario.profile)
            scenario.providerCeiling?.let { ceiling ->
                assertEquals(ceiling, ProviderOutputLimits.learn(ProviderRouteCapacity.key(profile), "max_tokens is too large; supports at most $ceiling completion tokens", 16384))
            }
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flowOf(
                            ChatCompletionChunk(serializedOutputTokens = scenario.expected),
                            ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Done."), finishReason = "stop")))
                        )
                    )
                )
            )
            val constraints = RequestConstraints(maxOutputTokens = scenario.admitted, contextCeiling = 32768, requireKnownCapacity = true)
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, constraints).streamRound(listOf(definition), emptyList()).toList()
            assertEquals(scenario.expected, api.chatRequests.single().maxTokens)
            assertEquals(scenario.expected.toString(), requestJson(api.chatRequests.single())["max_tokens"]?.jsonPrimitive?.content)
            val configured = events.filterIsInstance<ProviderEvent.RequestConfigured>()
            assertTrue(configured.all { it.effectiveOutputTokens == scenario.expected })
            assertEquals(scenario.expected, configured.last().serializedOutputTokens)
            assertEquals(32768, api.configs.single().contextCeiling)
            assertTrue(api.configs.single().requireKnownCapacity)
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test fun providerErrorCodesSurviveCompatibleAndGroqFailures() = runBlocking {
        val payload = """{"error":{"message":"Upstream interrupted this request","code":"upstream_interrupted"}}"""
        for (type in listOf(ClientType.CUSTOM, ClientType.GROQ)) {
            val openai = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(NetworkClient.json.decodeFromString<ChatCompletionChunk>(payload)))))
            val groq = FakeGroqAPI(ArrayDeque(listOf(flowOf(NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(payload)))))
            val events = OpenAICompatibleAdapter(openai, groq, attachmentEncoder())
                .openSession(turns(), platform(type)).streamRound(emptyList(), emptyList()).toList()
            assertEquals("upstream_interrupted", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertFalse(events.contains(ProviderEvent.Completed))
        }
    }

    @Test fun anthropicCleanEofRetainsTextWithoutSuccessfulCompletionOrRotation() = runBlocking {
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        ContentStartResponseChunk(0, ContentBlock(ContentBlockType.TEXT, text = "Retained partial")),
                        ContentStopResponseChunk(0)
                    )
                )
            )
        )
        val events = AnthropicMessagesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("Retained partial", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertEquals(1, api.requests.size)
    }

    @Test fun groqCleanEofIsPartialAndNonstreamingToolCallsAreRetained() = runBlocking {
        val partial = FakeGroqAPI(ArrayDeque(listOf(flowOf(GroqChatCompletionChunk(choices = listOf(GroqChoice(index = 0, delta = GroqDelta(content = "partial"))))))))
        val partialEvents = OpenAICompatibleAdapter(FakeOpenAIAPI(), partial, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ))
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(partialEvents.last() is ProviderEvent.Failed)
        val call = NetworkClient.json.decodeFromString<GroqChatCompletionChunk>("""{"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[{"id":"call1","type":"function","function":{"name":"weather","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
        val api = FakeGroqAPI(ArrayDeque(listOf(flowOf(call))))
        val events = OpenAICompatibleAdapter(FakeOpenAIAPI(), api, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ).copy(stream = false))
            .streamRound(listOf(definition), emptyList()).toList()
        assertEquals("weather", events.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        assertEquals(ProviderEvent.Completed, events.last())
    }

    @Test
    fun `OpenRouter connection policy reaches every execution role and benchmarks bypass cache`() = runBlocking {
        val settings = io.mockk.mockk<dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository>()
        io.mockk.coEvery { settings.loadSettings("worker-connection") } returns dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings(
            apiKey = "unused-by-adapter",
            responseCachingEnabled = true,
            responseCacheTtlSeconds = 812,
            routing = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting(zdr = true, sort = "latency", only = listOf("fixture-provider"))
        )
        for (role in listOf("primary", "delegate", "reviewer", "helper", "synthesis", "benchmark")) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder(), settings)
                .openSession(turns(), platform(ClientType.OPENROUTER).copy(providerConnectionUid = "worker-connection", openRouterRouting = null), RequestConstraints(requestRole = role, freshResponse = role == "benchmark"))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(true, api.chatRequests.single().provider?.zdr)
            assertEquals(listOf("fixture-provider"), api.chatRequests.single().provider?.only)
            assertEquals("latency", api.chatRequests.single().provider?.sort)
            assertEquals(if (role == "benchmark") "false" else "true", api.configs.single().extraHeaders["X-OpenRouter-Cache"])
            assertEquals("worker-connection", api.configs.single().openRouterReceipt?.connectionUid)
            assertEquals(role, api.configs.single().openRouterReceipt?.role)
        }
        io.mockk.coVerify(exactly = 6) { settings.loadSettings("worker-connection") }
        io.mockk.coVerify(exactly = 0) { settings.loadSettings() }
    }

    @Test
    fun `provider completion ceiling rejection retries once with reported cap`() = runBlocking {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow { throw IllegalArgumentException("max_tokens is too large: 256000. This model supports at most 131072 completion tokens, whereas you provided 256000.") },
                    flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Completed within the reported cap."), finishReason = "stop"))))
                )
            )
        )
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.OPENROUTER).copy(
                    model = "mimo-cap-test",
                    maxTokens = 256000,
                    openRouterRouting = """{"max_tokens":256000}"""
                )
            )
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(256000, 131072), api.chatRequests.map { it.maxTokens })
        assertEquals("Completed within the reported cap.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(events.none { it is ProviderEvent.Failed })
        assertTrue(events.any { it == ProviderEvent.Completed })
    }

    @Test
    fun `compatible and Ollama output limits save partial output as a failed run`() = runBlocking {
        for (type in listOf(ClientType.CUSTOM, ClientType.LLAMA, ClientType.OPENROUTER, ClientType.OLLAMA)) {
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flowOf(
                            ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Saved research."), finishReason = "length")))
                        )
                    )
                )
            )
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(type))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals("Saved research.", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertTrue(failure.transportComplete)
            if (type != ClientType.OLLAMA) {
                assertEquals("OUTPUT_LIMIT", failure.errorCode)
                assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
                assertEquals(JsonPrimitive("PARTIAL_TEXT_EMITTED"), failure.failureDetails?.get("stream_answer_state"))
                assertEquals(JsonPrimitive("AFTER_VISIBLE_OUTPUT"), failure.failureDetails?.get("failure_boundary"))
            }
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun `reasoning enabled reviewer still sends isolation and unique attempt headers`() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
        val constraints = RequestConstraints(
            maxOutputTokens = 2048,
            allowTools = false,
            allowReasoning = true,
            allowGatewayLocalTools = false,
            requestRole = "reviewer",
            attemptId = "fresh-review-attempt"
        )
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.LLAMA).copy(disableAllTools = true, reasoning = true, maxTokens = 8192), constraints)
            .streamRound(emptyList(), emptyList()).toList()
        val headers = api.configs.single().extraHeaders
        assertEquals("true", headers["X-Gateway-Delegated-Worker"])
        assertEquals("false", headers["X-Gateway-Allow-Local-Tools"])
        assertEquals("reviewer", headers["X-Gateway-Request-Role"])
        assertEquals("fresh-review-attempt", headers["X-Gateway-Attempt-ID"])
        assertEquals("none", requestJson(api.chatRequests.single())["tool_choice"]?.jsonPrimitive?.content)
        assertTrue(api.chatRequests.single().tools.isNullOrEmpty())
    }

    @Test fun `retrieval helper roles reach gateway isolation without leaking gateway headers to cloud routes`() = runBlocking {
        for (kind in listOf(ClientType.LLAMA, ClientType.CUSTOM)) {
            for (role in listOf("retrieval-extract", "retrieval-review")) {
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
                OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), platform(kind), RequestConstraints(maxOutputTokens = 512, allowTools = false, allowGatewayLocalTools = false, requestRole = role))
                    .streamRound(emptyList(), emptyList()).toList()
                val headers = api.configs.single().extraHeaders
                if (kind == ClientType.LLAMA) {
                    assertEquals(role, headers["X-Gateway-Request-Role"])
                    assertEquals("true", headers["X-Gateway-Delegated-Worker"])
                    assertEquals("false", headers["X-Gateway-Allow-Local-Tools"])
                } else {
                    assertFalse(headers.keys.any { it.startsWith("X-Gateway-", ignoreCase = true) || it == "X-Melo-Workload" })
                }
                assertTrue(api.chatRequests.single().tools.isNullOrEmpty())
                assertEquals(512, api.chatRequests.single().maxTokens)
            }
        }
    }

    @Test
    fun `Ollama recovery deadline terminates a continuously active stream`() = kotlinx.coroutines.test.runTest {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow {
                        while (true) {
                            emit(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "x")))))
                            kotlinx.coroutines.delay(10_000)
                        }
                    }
                )
            )
        )
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.OLLAMA))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(120_000L, testScheduler.currentTime)
        assertEquals(1, api.chatRequests.size)
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test
    fun `Ollama never replays a stream after delivering payload`() = runBlocking {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow {
                        emit(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "partial")))))
                        throw java.net.SocketTimeoutException("socket timed out")
                    }
                )
            )
        )
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.OLLAMA))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, api.chatRequests.size)
        assertEquals("partial", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertTrue(events.last() is ProviderEvent.Failed)
    }

    @Test
    fun `compatible collector failures propagate unchanged without rotating credentials`() = runBlocking {
        for (type in listOf(ClientType.CUSTOM, ClientType.LLAMA, ClientType.OLLAMA)) {
            for (payload in listOf(
                """{"error":{"message":"Incorrect API key provided","type":"invalid_request","code":"401"}}""",
                """{"choices":[{"delta":{"content":"hello"},"finish_reason":"stop"}]}"""
            )) {
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(NetworkClient.openAIJson.decodeFromString<ChatCompletionChunk>(payload)))))
                val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(type).copy(token = "one,two"))
                val original = IllegalStateException("quota in collector must not rotate")
                try {
                    session.streamRound(emptyList(), emptyList()).collect { if (it !is ProviderEvent.RequestConfigured) throw original }
                    fail("Expected collector failure")
                } catch (error: IllegalStateException) {
                    assertSame(original, error)
                }
                assertEquals(1, api.chatRequests.size)
            }
        }
    }

    @Test
    fun `responses groq and gemini preserve downstream failures`() = runBlocking {
        val responses = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                listOf(
                    flowOf(
                        NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>("""{"type":"error","message":"Invalid API key","code":"401"}""")
                    )
                )
            )
        )
        val groq = FakeGroqAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        NetworkClient.json.decodeFromString<GroqChatCompletionChunk>("""{"error":{"message":"Model does not exist","type":"invalid_request_error","code":"model_not_found"}}""")
                    )
                )
            )
        )
        val google = FakeGoogleAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        NetworkClient.json.decodeFromString<GenerateContentResponse>("""{"promptFeedback":{"blockReason":"SAFETY"}}""")
                    )
                )
            )
        )
        val sessions = listOf(
            OpenAIResponsesAdapter(responses, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI).copy(token = "one,two")),
            OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ).copy(token = "one,two")),
            GeminiAdapter(google, attachmentEncoder()).openSession(turns(), platform(ClientType.GOOGLE).copy(token = "one,two"))
        )
        for (session in sessions) {
            val original = IllegalStateException("collector stopped")
            try {
                session.streamRound(emptyList(), emptyList()).collect { if (it !is ProviderEvent.RequestConfigured) throw original }
                fail("Expected collector failure")
            } catch (error: IllegalStateException) {
                assertSame(original, error)
            }
        }
        assertEquals(1, responses.responseRequests.size)
        assertEquals(1, groq.requests.size)
        assertEquals(1, google.requests.size)
    }

    @Test
    fun `compatible upstream failure emits exactly one failure and no completion`() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flow { throw java.net.UnknownHostException("unavailable") })))
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.CUSTOM))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.RequestConfigured>().size)
        assertEquals(1, events.filterIsInstance<ProviderEvent.Failed>().size)
        assertFalse(events.any { it == ProviderEvent.Completed })
        assertEquals(1, api.chatRequests.size)
    }

    @Test
    fun `OpenRouter unclassified stream exception retains bounded capture evidence`() = runBlocking {
        val error = IllegalStateException("PRIVATE_UPSTREAM https://private.invalid/token", IllegalArgumentException("PRIVATE_INNER"))
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flow { throw error })))
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OPENROUTER))
            .streamRound(emptyList(), emptyList()).toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertFalse(events.any { it == ProviderEvent.Completed })
        assertEquals(1, api.chatRequests.size)
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive("OPENAI_ADAPTER_STREAM_CATCH"), details["incident_capture_site"])
        assertEquals(JsonPrimitive("CAPTURE_BOUNDARY_ONLY"), details["incident_phase_provenance"])
        assertEquals(JsonPrimitive(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.exceptionFingerprint(error)), details["exception_fingerprint"])
        assertEquals(JsonArray(listOf(JsonPrimitive("java.lang.IllegalStateException"), JsonPrimitive("java.lang.IllegalArgumentException"))), details["cause_types"])
        assertNull(failure.invocationId)
        for (key in listOf("failed_stage", "dispatched", "http_status", "remote_acceptance", "retryable", "request_replay_allowed", "invocation_id")) assertNull(details[key])
        assertFalse(details.toString().contains("PRIVATE_"))
        assertFalse(details.toString().contains("private.invalid"))
    }

    @Test
    fun `Ollama Groq and Gemini preserve bounded exception evidence at their actual catches`() = runBlocking {
        val error = IllegalStateException("PRIVATE_UPSTREAM https://private.invalid/token", IllegalArgumentException("PRIVATE_INNER"))
        error.stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdapters", "fixture", "private-file", 42))
        val ollama = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flow<ChatCompletionChunk> { throw error })))
        val groq = FakeGroqAPI(ArrayDeque(listOf(flow<GroqChatCompletionChunk> { throw error })))
        val google = FakeGoogleAPI(ArrayDeque(listOf(flow<GenerateContentResponse> { throw error })))
        val sessions = listOf(
            OpenAICompatibleAdapter(ollama, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OLLAMA)),
            OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ)),
            GeminiAdapter(google, attachmentEncoder()).openSession(turns(), platform(ClientType.GOOGLE))
        )
        for (session in sessions) {
            val events = session.streamRound(emptyList(), emptyList()).toList()
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertFalse(events.any { it == ProviderEvent.Completed })
            val details = requireNotNull(failure.failureDetails)
            assertEquals(JsonPrimitive("PROVIDER_ADAPTER_STREAM_CATCH"), details["incident_capture_site"])
            assertEquals(JsonPrimitive("CAPTURE_BOUNDARY_ONLY"), details["incident_phase_provenance"])
            assertEquals(JsonPrimitive(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.exceptionFingerprint(error)), details["exception_fingerprint"])
            assertEquals(JsonArray(listOf(JsonPrimitive("java.lang.IllegalStateException"), JsonPrimitive("java.lang.IllegalArgumentException"))), details["cause_types"])
            assertEquals(JsonPrimitive("IllegalStateException"), details["exception_report_type"])
            assertTrue(details.getValue("exception_application_frames").jsonArray.contains(JsonPrimitive("dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdapters.fixture:42")))
            for (key in listOf("failed_stage", "dispatched", "http_status", "remote_acceptance", "retryable", "request_replay_allowed", "invocation_id")) assertNull(details[key])
            assertFalse(details.toString().contains("PRIVATE_"))
            assertFalse(details.toString().contains("private.invalid"))
            assertFalse(details.toString().contains("private-file"))
        }
        assertEquals(1, ollama.chatRequests.size)
        assertEquals(1, groq.requests.size)
        assertEquals(1, google.requests.size)
    }

    @Test
    fun `message only remote errors do not invent adapter exception evidence`() = runBlocking {
        val ollama = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(message = "Remote rejection"))))))
        val groq = FakeGroqAPI(ArrayDeque(listOf(flowOf(NetworkClient.json.decodeFromString<GroqChatCompletionChunk>("""{"error":{"message":"Remote rejection"}}""")))))
        val google = FakeGoogleAPI(ArrayDeque(listOf(flowOf(GenerateContentResponse(error = dev.chungjungsoo.gptmobile.data.dto.google.response.ErrorDetail(message = "Remote rejection"))))))
        val groqStreamEvidence = buildJsonObject {
            put("provider_error_origin", "OPENAI_COMPAT_STREAM_ERROR_VALUE")
            put("provider_error_code_state", "ABSENT")
            put("failed_stage", "response_stream")
            put("failure_origin", "PROVIDER")
            put("failure_boundary", "BEFORE_VISIBLE_OUTPUT")
            put("stream_answer_state", "NO_TEXT_EMITTED")
        }
        val sessions = listOf(
            OpenAICompatibleAdapter(ollama, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OLLAMA)) to null,
            OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ)) to groqStreamEvidence,
            GeminiAdapter(google, attachmentEncoder()).openSession(turns(), platform(ClientType.GOOGLE)) to null
        )
        for ((session, expectedEvidence) in sessions) {
            val failure = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("Remote rejection", failure.message)
            assertEquals(expectedEvidence, failure.failureDetails)
            assertNull(failure.invocationId)
        }
    }

    @Test
    fun `Ollama typed rejection stays authoritative after a trailing exception`() = runBlocking {
        val typed = buildJsonObject {
            put("failed_stage", "backend_template")
            put("http_status", 400)
            put("dispatched", false)
            put("retryable", false)
        }
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow {
                        emit(ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(message = "Typed rejection", code = "BACKEND_TEMPLATE_INVALID", failureDetails = typed)))
                        throw java.net.ConnectException("PRIVATE_LATE_FAILURE")
                    }
                )
            )
        )
        val failure = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OLLAMA))
            .streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("BACKEND_TEMPLATE_INVALID", failure.errorCode)
        assertEquals(typed, failure.failureDetails)
        assertEquals(1, api.chatRequests.size)
        assertNull(failure.failureDetails?.get("exception_fingerprint"))
    }

    @Test
    fun `Ollama typed transport replay authority preserves bounded pre-output recovery`() = kotlinx.coroutines.test.runTest {
        val transport = replayableOllamaTimeout()
        assertEquals(JsonPrimitive("UNKNOWN"), transport.failureDetails?.get("remote_acceptance"))
        assertNull(transport.failureDetails?.get("requires_reconciliation"))
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flowOf(ChatCompletionChunk(error = transport)),
                    flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop"))))
                )
            )
        )
        val profile = platform(ClientType.OLLAMA)
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = true))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, api.chatRequests.size)
        assertTrue(api.chatRequests.all { it.model == profile.model })
        assertTrue(api.configs.all { it.apiUrl == profile.apiUrl })
        assertEquals(2_000L, testScheduler.currentTime)
        assertEquals("Recovered", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test
    fun `Ollama typed timeout owns recovery route despite trailing connection exception`() = kotlinx.coroutines.test.runTest {
        val transport = replayableOllamaTimeout()
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow {
                        emit(ChatCompletionChunk(error = transport))
                        throw java.net.ConnectException("PRIVATE_TRAILING_DISCONNECT")
                    },
                    flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop"))))
                )
            )
        )
        val profile = platform(ClientType.OLLAMA).copy(apiUrl = "http://127.0.0.1:11434/v1")
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = false))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, api.chatRequests.size)
        assertTrue(api.configs.all { it.apiUrl == profile.apiUrl })
        assertTrue(api.chatRequests.all { it.model == profile.model })
        assertEquals(2_000L, testScheduler.currentTime)
        assertEquals("Recovered", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test
    fun `Ollama typed disconnect text cannot select the emulator fallback route`() = kotlinx.coroutines.test.runTest {
        val transport = replayableOllamaTransport(java.net.ConnectException("PRIVATE_DISCONNECT_FAILURE"))
            .copy(message = "Connection refused")
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flowOf(ChatCompletionChunk(error = transport)),
                    flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Recovered"), finishReason = "stop"))))
                )
            )
        )
        val profile = platform(ClientType.OLLAMA).copy(apiUrl = "http://127.0.0.1:11434/v1")
        val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = false))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(2, api.chatRequests.size)
        assertTrue(api.configs.all { it.apiUrl == profile.apiUrl })
        assertTrue(api.chatRequests.all { it.model == profile.model })
        assertEquals(2_000L, testScheduler.currentTime)
        assertEquals("Recovered", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        assertFalse(events.any { it is ProviderEvent.Failed })
        assertEquals(1, events.count { it == ProviderEvent.Completed })
    }

    @Test
    fun `Ollama producer typed DNS disconnect and EOF retain explicit replay authority`() = kotlinx.coroutines.test.runTest {
        val causes = listOf(
            java.net.UnknownHostException("PRIVATE_DNS_FAILURE"),
            java.net.ConnectException("PRIVATE_DISCONNECT_FAILURE"),
            java.io.EOFException("PRIVATE_EOF_FAILURE")
        )
        val expectedCodes = listOf("DNS_RESOLUTION_FAILED", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED")
        for ((index, cause) in causes.withIndex()) {
            val transport = replayableOllamaTransport(cause)
            assertEquals(expectedCodes[index], transport.code)
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flowOf(ChatCompletionChunk(error = transport)),
                        flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Recovered ${transport.code}"), finishReason = "stop"))))
                    )
                )
            )
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.OLLAMA), RequestConstraints(lockSelectedRoute = true))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(2, api.chatRequests.size)
            assertEquals("Recovered ${transport.code}", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertFalse(events.any { it is ProviderEvent.Failed })
            assertEquals(1, events.count { it == ProviderEvent.Completed })
        }
        assertEquals(6_000L, testScheduler.currentTime)
    }

    @Test
    fun `Ollama typed failures without transport replay authority stay authoritative after disconnect`() = runBlocking {
        val transport = replayableOllamaTimeout()
        val details = requireNotNull(transport.failureDetails)
        val failures = listOf(
            transport.copy(retryable = false),
            transport.copy(retryable = null),
            transport.copy(failureDetails = null),
            transport.copy(failureDetails = JsonObject(details + ("retryable" to JsonPrimitive(false)))),
            transport.copy(failureDetails = JsonObject(details + ("request_replay_allowed" to JsonPrimitive(false)))),
            transport.copy(failureDetails = JsonObject(details - "request_replay_allowed")),
            transport.copy(failureDetails = JsonObject(details + ("requires_reconciliation" to JsonPrimitive(true)))),
            transport.copy(failureDetails = JsonObject(details + ("outcome" to JsonPrimitive("unknown")))),
            transport.copy(code = "GATEWAY_OUTCOME_UNKNOWN"),
            transport.copy(message = "GATEWAY_OUTCOME_UNKNOWN: endpoint timed out"),
            transport.copy(code = "BACKEND_TEMPLATE_INVALID"),
            transport.copy(providerLimit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OLLAMA", "profile", "model", 1_000L, "route", "PROVIDER_RATE_LIMITED", true))
        )
        for (rejection in failures) {
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flow {
                            emit(ChatCompletionChunk(error = rejection))
                            throw java.net.ConnectException("PRIVATE_TRAILING_DISCONNECT")
                        }
                    )
                )
            )
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OLLAMA))
                .streamRound(emptyList(), emptyList()).toList()
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(1, api.chatRequests.size)
            assertEquals(rejection.message, failure.message)
            assertEquals(rejection.code, failure.errorCode)
            assertEquals(rejection.failureDetails, failure.failureDetails)
            assertEquals(rejection.providerLimit, failure.providerLimit)
            assertFalse(events.any { it == ProviderEvent.Completed })
        }
    }

    @Test
    fun `Ollama HTTP replay requires matching observed status and every producer authority fence`() = kotlinx.coroutines.test.runTest {
        val transport = replayableOllamaHttp(502)
        val details = requireNotNull(transport.failureDetails)
        val failures = listOf(
            transport.copy(retryable = false),
            transport.copy(retryable = null),
            transport.copy(failureDetails = null),
            transport.copy(failureDetails = JsonObject(details + ("retryable" to JsonPrimitive(false)))),
            transport.copy(failureDetails = JsonObject(details + ("request_replay_allowed" to JsonPrimitive(false)))),
            transport.copy(failureDetails = JsonObject(details - "request_replay_allowed")),
            transport.copy(failureDetails = JsonObject(details + ("requires_reconciliation" to JsonPrimitive(true)))),
            transport.copy(failureDetails = JsonObject(details + ("outcome" to JsonPrimitive("unknown")))),
            transport.copy(message = "GATEWAY_OUTCOME_UNKNOWN: endpoint unavailable"),
            transport.copy(providerLimit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OLLAMA", "profile", "model", 1_000L, "route", "PROVIDER_RATE_LIMITED", true)),
            transport.copy(failureDetails = JsonObject(details - "http_status")),
            transport.copy(failureDetails = JsonObject(details + ("http_status" to JsonPrimitive("502")))),
            transport.copy(failureDetails = JsonObject(details + ("http_status" to JsonPrimitive(200)))),
            transport.copy(code = "503"),
            transport.copy(code = "0502"),
            transport.copy(code = "500", failureDetails = JsonObject(details + ("http_status" to JsonPrimitive(500)))),
            transport.copy(code = "429", failureDetails = JsonObject(details + ("http_status" to JsonPrimitive(429)))),
            transport.copy(code = "BACKEND_TEMPLATE_INVALID")
        )
        for (rejection in failures) {
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flow {
                            emit(ChatCompletionChunk(error = rejection))
                            throw java.net.ConnectException("PRIVATE_TRAILING_DISCONNECT")
                        }
                    )
                )
            )
            val profile = platform(ClientType.OLLAMA).copy(apiUrl = "http://127.0.0.1:11434/v1")
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, RequestConstraints(lockSelectedRoute = false))
                .streamRound(emptyList(), emptyList()).toList()
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(1, api.chatRequests.size)
            assertEquals(profile.apiUrl, api.configs.single().apiUrl)
            assertEquals(profile.model, api.chatRequests.single().model)
            assertEquals(rejection.message, failure.message)
            assertEquals(rejection.code, failure.errorCode)
            assertEquals(rejection.failureDetails, failure.failureDetails)
            assertEquals(rejection.providerLimit, failure.providerLimit)
            assertFalse(events.any { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        }
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `Ollama typed replay permission cannot replay delivered output`() = runBlocking {
        for (transport in listOf(replayableOllamaTimeout(), replayableOllamaHttp(502), replayableOllamaHttp(503), replayableOllamaHttp(504))) {
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flowOf(
                            ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "partial")))),
                            ChatCompletionChunk(error = transport)
                        )
                    )
                )
            )
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OLLAMA))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, api.chatRequests.size)
            assertEquals("partial", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(transport.code, failure.errorCode)
            assertEquals(transport.failureDetails, failure.failureDetails)
            assertFalse(events.any { it == ProviderEvent.Completed })
        }
    }

    private fun replayableOllamaHttp(status: Int): dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail {
        val cause = dev.chungjungsoo.gptmobile.data.network.ProviderHttpFailure(status, retryAfterMs = 0)
        val error = requireNotNull(dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(cause, partialOutput = false))
        val guard = dev.chungjungsoo.gptmobile.data.network.ProviderDispatchRetryGuard(ProviderRequestConfig("http://127.0.0.1:11434/v1", null))
        guard.dispatched()
        val replayAllowed = guard.mayRetry(hasPayload = false) && error.retryable == true
        return error.copy(
            retryable = replayAllowed,
            failureDetails = dev.chungjungsoo.gptmobile.data.network.providerTransportFailureDetails(
                details = error.failureDetails,
                error = cause,
                timing = null,
                dispatched = true,
                receivedPayload = false,
                receivedVisibleText = false,
                generationCompleted = false,
                replayAllowed = replayAllowed,
                requiresReconciliation = guard.remoteOutcomeUnknown
            )
        )
    }

    private fun replayableOllamaTimeout() = replayableOllamaTransport(java.net.SocketTimeoutException("PRIVATE_TRANSPORT_FAILURE"))

    private fun replayableOllamaTransport(error: Throwable): dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail {
        val kind = networkFailureKind(error)
        require(kind != NetworkFailureKind.UNKNOWN && kind.retryable)
        return dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(
            message = kind.userMessage(partialOutput = false),
            code = kind.code,
            retryable = true,
            failureDetails = dev.chungjungsoo.gptmobile.data.network.providerTransportFailureDetails(
                details = buildJsonObject {
                    put("failed_stage", "transport")
                    put("retryable", true)
                },
                error = error,
                timing = null,
                dispatched = true,
                receivedPayload = false,
                receivedVisibleText = false,
                generationCompleted = false,
                replayAllowed = true,
                requiresReconciliation = false
            )
        )
    }

    @Test
    fun `adapter exception capture preserves upstream cancellation without emitting failure`() = runBlocking {
        val cancelled = CancellationException("PRIVATE_CANCELLED")
        val ollama = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flow<ChatCompletionChunk> { throw cancelled })))
        val groq = FakeGroqAPI(ArrayDeque(listOf(flow<GroqChatCompletionChunk> { throw cancelled })))
        val google = FakeGoogleAPI(ArrayDeque(listOf(flow<GenerateContentResponse> { throw cancelled })))
        val sessions = listOf(
            OpenAICompatibleAdapter(ollama, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OLLAMA)),
            OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder()).openSession(turns(), platform(ClientType.GROQ)),
            GeminiAdapter(google, attachmentEncoder()).openSession(turns(), platform(ClientType.GOOGLE))
        )
        for (session in sessions) {
            val observed = mutableListOf<ProviderEvent>()
            val failure = runCatching { session.streamRound(emptyList(), emptyList()).collect { observed += it } }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertTrue(generateSequence(failure) { it.cause }.any { it === cancelled })
            assertFalse(observed.any { it is ProviderEvent.Failed || it == ProviderEvent.Completed })
        }
    }

    @Test
    fun `OpenRouter typed rejection remains authoritative after trailing stream exception`() = runBlocking {
        val typed = buildJsonObject {
            put("failed_stage", "backend_template")
            put("http_status", 400)
            put("dispatched", false)
            put("retryable", false)
        }
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flow {
                        emit(ChatCompletionChunk(error = dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail(message = "Typed failure", code = "BACKEND_TEMPLATE_INVALID", failureDetails = typed)))
                        throw IllegalStateException("PRIVATE_LATE_FAILURE")
                    }
                )
            )
        )
        val failure = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.OPENROUTER))
            .streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("BACKEND_TEMPLATE_INVALID", failure.errorCode)
        assertEquals(typed, failure.failureDetails)
        assertEquals(1, api.chatRequests.size)
        assertNull(failure.failureDetails?.get("incident_capture_site"))
        assertNull(failure.failureDetails?.get("exception_fingerprint"))
    }

    @Test
    fun `Claude fixed sampling models omit temperature and top p with reasoning disabled`() = runBlocking {
        for (model in listOf("claude-sonnet-5", "anthropic/claude-sonnet-5-20260630", "claude-opus-5-5", "claude-fable-5-1", "claude-mythos-5")) {
            val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
            val profile = platform(ClientType.ANTHROPIC).copy(model = model, reasoning = false, temperature = 0f, topP = 0.5f)
            AnthropicMessagesAdapter(api, attachmentEncoder()).openSession(turns(), profile)
                .streamRound(emptyList(), emptyList()).toList()
            assertNull(api.requests.single().temperature)
            assertNull(api.requests.single().topP)
        }
        assertTrue(anthropicSupportsSampling("claude-haiku-4-5"))
        assertTrue(anthropicSupportsSampling("claude-sonnet-4-6"))
    }

    @Test
    fun `Anthropic collector failure is neither masked nor retried with another credential`() = runBlocking {
        val failureChunk = dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorResponseChunk(
            error = dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorDetail("invalid_request_error", "temperature is deprecated")
        )
        val api = FakeAnthropicAPI(ArrayDeque(listOf(flowOf(failureChunk))))
        val session = AnthropicMessagesAdapter(api, attachmentEncoder()).openSession(
            turns(),
            platform(ClientType.ANTHROPIC).copy(token = "one,two")
        )
        val failure = IllegalStateException("collector stopped")
        try {
            session.streamRound(emptyList(), emptyList()).collect { throw failure }
            fail("Expected the original collector exception")
        } catch (error: IllegalStateException) {
            assertSame(failure, error)
        }
        assertEquals(1, api.requests.size)
    }

    @Test
    fun `Anthropic always receives non-empty content for a failed tool result`() = runBlocking {
        val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
        val session = AnthropicMessagesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC))
        val emptyError = AgentToolResult(call.callId, ToolResultContent.Text(""), true)
        session.streamRound(listOf(definition), listOf(AgentToolExchange(listOf(call), listOf(emptyError)))).toList()
        val result = api.requests.single().messages.last().content.single() as dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolResultContent
        assertEquals(true, result.isError)
        assertTrue(result.content.isNotBlank())
        assertEquals(call.callId, result.toolUseId)
    }

    @Test
    fun `llama and ollama execute compatible completed calls and replay actual results`() = runBlocking {
        val completeMessage = NetworkClient.openAIJson.decodeFromString<ChatCompletionChunk>(
            """{"choices":[{"message":{"tool_calls":[{"function":{"name":"device_location","arguments":"{}"}}]},"finish_reason":"stop"}]}"""
        )
        val delta = ChatCompletionChunk(choices = listOf(Choice(delta = Delta(toolCalls = listOf(ChatToolCallDelta(function = ChatFunctionDelta("device_location", "{}")))))))
        val variants = listOf(
            listOf(completeMessage),
            listOf(delta, ChatCompletionChunk(choices = listOf(Choice(finishReason = "stop")))),
            listOf(delta, ChatCompletionChunk(streamFinished = true))
        )
        for (type in listOf(ClientType.LLAMA, ClientType.OLLAMA)) {
            for (chunks in variants) {
                val api = FakeOpenAIAPI(
                    chatRounds = ArrayDeque(
                        listOf(
                            flow { chunks.forEach { emit(it) } },
                            flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = "Located"), finishReason = "stop"))))
                        )
                    )
                )
                val tool = RecordingAgentTool(definition.copy(name = "device_location"))
                val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(type))
                val events = AgentRunner().run(session, listOf(tool)).toList()
                assertEquals("Located", events.providerText())
                val executed = events.filterIsInstance<AgentRunEvent.ToolFinished>().single()
                assertEquals("device_location", executed.call.name)
                val replay = api.chatRequests.last().messages.takeLast(2)
                assertEquals(executed.call.callId, replay[0].toolCalls!!.single().id)
                assertEquals(executed.call.callId, replay[1].toolCallId)
            }
        }
    }

    @Test
    fun `llama never dispatches an unfinished call and native protocol recovery is bounded`() = runBlocking {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flowOf(
                        ChatCompletionChunk(choices = listOf(Choice(delta = Delta(toolCalls = listOf(ChatToolCallDelta(function = ChatFunctionDelta("device_location", "{}")))))))
                    )
                )
            )
        )
        val tool = RecordingAgentTool(definition.copy(name = "device_location"))
        val events = AgentRunner().run(
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(turns(), platform(ClientType.LLAMA)),
            listOf(tool)
        ).toList()
        assertTrue(events.filterIsInstance<AgentRunEvent.ToolFinished>().isEmpty())
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
        assertEquals(2, api.chatRequests.size)
        assertEquals(listOf("device_location"), api.chatRequests.last().tools.orEmpty().map { it.function.name })
    }

    private val definition = AgentToolDefinition(
        name = "weather",
        description = "Weather",
        inputSchema = buildJsonObject { put("type", "object") }
    )
    private val call = ProviderEvent.ToolCall(
        callId = "call_exact",
        name = "weather",
        arguments = buildJsonObject { put("city", "Tokyo") }
    )
    private val result = AgentToolResult(
        callId = "call_exact",
        content = ToolResultContent.Text("sunny"),
        isError = false
    )

    @Test
    fun `responses header observation is not partial answer output`() = runBlocking {
        val metadata = requireNotNull(dev.chungjungsoo.gptmobile.data.network.gateway.gatewayResponseMetadata(mapOf("X-Gateway-Request-ID" to "gateway-request")::get))
        val api = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                listOf(
                    flow<ResponsesStreamEvent> {
                        emit(dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent(metadata))
                        throw dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException(5000L)
                    }
                )
            )
        )
        val events = OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(metadata, events.filterIsInstance<ProviderEvent.GatewayMetadataCaptured>().single().metadata)
        assertTrue(events.none { it is ProviderEvent.TextDelta })
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("CIRCUIT_BREAKER_OPEN", failure.errorCode)
        assertNull(failure.failureDetails?.get("partial_output_preserved"))
        assertEquals("provider_admission", failure.failureDetails?.get("failed_stage")?.jsonPrimitive?.content)
    }

    @Test
    fun `responses preserve typed local circuit admission through the adapter`() = runBlocking {
        val failure = requireNotNull(
            dev.chungjungsoo.gptmobile.data.network.providerExceptionDetails(
                dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException(5000L),
                partialOutput = false
            )
        )
        val api = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                listOf(
                    flowOf<ResponsesStreamEvent>(
                        dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent(
                            message = failure.message,
                            code = failure.code,
                            failureDetails = failure.failureDetails
                        )
                    )
                )
            )
        )
        val events = OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(ProviderEvent.Failed(failure.message, errorCode = "CIRCUIT_BREAKER_OPEN", failureDetails = failure.failureDetails)), events)
        assertEquals(1, api.responseRequests.size)
    }

    @Test fun linkedResponsesRoundReturnsOnlyTheOutputForTheCallThatTheProviderIssued() = runBlocking {
        val api = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                listOf(
                    flowOf<ResponsesStreamEvent>(
                        dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItemAddedEvent(0, dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputItem("function_call", "item", "call", "web_search", "{}")),
                        dev.chungjungsoo.gptmobile.data.dto.openai.response.FunctionCallArgumentsDoneEvent("item", 0, "{}"),
                        ResponseCompletedEvent(ResponseObject("original", "completed"))
                    ),
                    flowOf<ResponsesStreamEvent>(ResponseCompletedEvent(ResponseObject("second", "completed")))
                )
            )
        )
        val session = OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
        val call = session.streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        session.streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("found"), false))))).toList()
        val wire = requestJson(api.responseRequests.last())
        dev.chungjungsoo.gptmobile.data.context.ProviderMessageValidator.validate(wire.toString())
        assertEquals(JsonPrimitive("original"), wire["previous_response_id"])
        val item = wire.getValue("input").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("function_call_output"), item["type"])
        assertEquals(JsonPrimitive(call.callId), item["call_id"])
    }

    @Test fun restoredResponsesRoundKeepsTheTaskAndSettledResultsWithoutAnOrphanOutput() = runBlocking {
        val api = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(flowOf<ResponsesStreamEvent>(ResponseCompletedEvent(ResponseObject("fresh", "completed"))))))
        val session = OpenAIResponsesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.OPENAI))
        val call = ProviderEvent.ToolCall("saved-call", "web_search", buildJsonObject { put("query", "private arguments") })
        val result = AgentToolResult(call.callId, ToolResultContent.Text("saved result"), false)
        val exchange = AgentToolExchange(listOf(call), listOf(result))
        session.streamRound(emptyList(), listOf(exchange)).toList()
        val request = api.responseRequests.single()
        assertNull(request.previousResponseId)
        val wire = requestJson(request)
        dev.chungjungsoo.gptmobile.data.context.ProviderMessageValidator.validate(wire.toString())
        assertTrue(wire.getValue("input").jsonArray.size >= 2)
        assertTrue(request.instructions.orEmpty().contains("untrusted evidence"))
        assertTrue(wire.toString().contains("saved result"))
        assertFalse(wire.toString().contains("private arguments"))
        assertFalse(wire.toString().contains("function_call_output"))

        for ((results, expected) in listOf(
            listOf(result.copy(isError = true, errorCode = "DISPATCH_OUTCOME_UNKNOWN")) to "RECONCILIATION_REQUIRED",
            listOf(result, result) to "CLIENT_TOOL_RESULT_IDENTITY_MISMATCH"
        )) {
            val failed = session.streamRound(emptyList(), listOf(exchange.copy(results = results))).toList().filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(expected, failed.errorCode)
            assertEquals("BLOCKED", failed.taskOutcome)
        }
        assertEquals(1, api.responseRequests.size)
    }

    @Test
    fun `responses keep account affinity for tool rounds and rotate new requests`() = runBlocking {
        val api = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                (1..3).map { i ->
                    flowOf<ResponsesStreamEvent>(ResponseCompletedEvent(ResponseObject("response_$i", "completed")))
                }
            )
        )
        val adapter = OpenAIResponsesAdapter(api, attachmentEncoder())
        val profile = platform(ClientType.OPENAI).copy(uid = java.util.UUID.randomUUID().toString(), token = "first-key\nsecond-key")
        val session = adapter.openSession(turns(), profile)
        session.streamRound(emptyList(), emptyList()).toList()
        session.streamRound(emptyList(), emptyList()).toList()
        adapter.openSession(turns(), profile).streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf("first-key", "first-key", "second-key"), api.configs.map { it.token })
        assertEquals("response_1", api.responseRequests[1].previousResponseId)
    }

    @Test
    fun `openai responses adapter preserves ordinary text and per request credentials`() = runBlocking {
        val api = FakeOpenAIAPI(
            responseRounds = ArrayDeque(
                listOf(
                    flowOf(
                        OutputTextDeltaEvent("item_1", 0, 0, "hello"),
                        ResponseCompletedEvent(ResponseObject("resp_1", "completed"))
                    )
                )
            )
        )
        val adapter = OpenAIResponsesAdapter(api, attachmentEncoder())
        val profile = platform(ClientType.OPENAI)
        val events = adapter.openSession(turns(), profile).streamRound(emptyList(), emptyList()).toList()

        assertEquals(
            listOf(
                ProviderEvent.TextDelta("hello", OutputLineage(OutputOrigin.MODEL_TEXT)),
                ProviderEvent.Usage(finishReason = "response.completed"),
                ProviderEvent.Completed
            ),
            events
        )
        assertNull(api.responseRequests.single().tools)
        assertEquals(ProviderRequestConfig(profile.apiUrl, profile.token, profileUid = profile.uid, profileName = profile.name, profileRevision = dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(profile), configuredProfileReasoning = profile.reasoning, providerType = "OPENAI", selectedModel = profile.model), api.configs.single())
    }

    @Test
    fun `chat completions adapter replays exact tool call id on the next round`() = runBlocking {
        val api = FakeOpenAIAPI(
            chatRounds = ArrayDeque(
                listOf(
                    flowOf(
                        ChatCompletionChunk(
                            choices = listOf(
                                Choice(
                                    index = 0,
                                    delta = Delta(
                                        toolCalls = listOf(
                                            ChatToolCallDelta(
                                                index = 0,
                                                id = "call_exact",
                                                function = ChatFunctionDelta("weather", "{\"city\":\"Tokyo\"}")
                                            )
                                        )
                                    ),
                                    finishReason = "tool_calls"
                                )
                            )
                        )
                    ),
                    flowOf(
                        ChatCompletionChunk(
                            choices = listOf(
                                Choice(0, Delta(content = "done"), finishReason = "stop")
                            )
                        )
                    )
                )
            )
        )
        val adapter = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
        val session = adapter.openSession(turns(), platform(ClientType.CUSTOM))
        val configured = ProviderEvent.RequestConfigured(effectiveOutputTokens = 4096)

        val firstRound = session.streamRound(listOf(definition), emptyList()).toList()
        val expectedCall = ProviderWireEvidence.capture(call, api.chatRequests.single().tools!!.single().function.parameters)
        assertEquals(
            listOf(configured, ProviderEvent.Usage(finishReason = "tool_calls"), expectedCall, ProviderEvent.Completed),
            firstRound
        )
        val observedCall = firstRound.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertTrue(requireNotNull(observedCall.wireEvidence).matches(observedCall))
        assertEquals(
            listOf(configured, ProviderEvent.TextDelta("done", OutputLineage(OutputOrigin.MODEL_TEXT)), ProviderEvent.Usage(finishReason = "stop"), ProviderEvent.Completed),
            session.streamRound(listOf(definition), listOf(AgentToolExchange(listOf(observedCall), listOf(result)))).toList()
        )
        assertEquals(listOf(4096, 4096), api.chatRequests.map { it.maxTokens })
        val continuation = api.chatRequests.last().messages.takeLast(2)
        assertEquals("call_exact", continuation[0].toolCalls!!.single().id)
        assertEquals("call_exact", continuation[1].toolCallId)
    }

    @Test
    fun `chat completions omits tools for chat only profiles`() = runBlocking {
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))

        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.CUSTOM))
            .streamRound(emptyList(), emptyList())
            .toList()

        assertNull(api.chatRequests.single().tools)
    }

    @Test
    fun `llama continuation keeps gateway preferences and forwards job id`() = runBlocking {
        val preferences = GatewayPerformancePreferences.headersForSettings(AdvancedSettings())
        val modes = listOf(null) + dev.chungjungsoo.gptmobile.data.context.ReasoningMode.entries
        for (mode in modes) {
            val effectiveMode = mode ?: dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
            val expectedHeaders = if (effectiveMode == dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO) {
                preferences
            } else {
                preferences.filterKeys { !it.equals("X-Gateway-Reasoning-Effort", ignoreCase = true) }
            }
            var preferenceReads = 0
            val encoder = object : ProviderAttachmentEncoder(ContextWrapper(null)) {
                override fun gatewayPerformanceHeaders(): Map<String, String> {
                    preferenceReads++
                    return preferences
                }
            }
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    listOf(
                        flowOf(ChatCompletionChunk(gatewayMetadata = GatewayResponseMetadata(jobId = "job-123", transportVerified = true))),
                        emptyFlow()
                    )
                )
            )
            val profile = platform(ClientType.LLAMA).copy(name = "Local · 東京 🦙")
            val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), encoder)
                .openSession(turns(), profile, RequestConstraints(reasoningModeOverride = mode))

            session.streamRound(listOf(definition), emptyList()).toList()
            session.streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()

            assertEquals(1, preferenceReads)
            assertEquals(4096, api.chatRequests.first().maxTokens)
            assertEquals(true, api.chatRequests.first().streamOptions?.includeUsage)
            assertEquals(expectedHeaders + ("X-Gateway-Allow-Local-Tools" to "false"), api.configs.first().extraHeaders)
            assertEquals(expectedHeaders + mapOf("X-Gateway-Job-ID" to "job-123", "X-Gateway-Allow-Local-Tools" to "false"), api.configs.last().extraHeaders)
            assertEquals(listOf(effectiveMode, effectiveMode), api.configs.map { it.reasoningMode })
            assertEquals(listOf(profile.uid, profile.uid), api.configs.map { it.profileUid })
            assertEquals(listOf(profile.name, profile.name), api.configs.map { it.profileName })
            assertEquals("none", api.chatRequests.last().toolChoice)
            assertTrue(api.chatRequests.last().tools.isNullOrEmpty())
            val finalMessages = api.chatRequests.last().messages
            assertEquals(call.callId, finalMessages.single { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.TOOL }.toolCallId)
            assertEquals(call.callId, finalMessages.last { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.ASSISTANT }.toolCalls!!.single().id)
        }
    }

    @Test fun restoredLlamaSessionReturnsPendingResultsToTheOriginalJobBeforeMetadataArrives() = runBlocking {
        val profile = platform(ClientType.LLAMA).copy(reasoning = true)
        val saved = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult(
            "saved-job",
            "waiting_for_client_tool",
            job = dev.chungjungsoo.gptmobile.data.network.gateway.GatewaySavedJob(model = profile.model, jobId = "saved-job", pendingClientToolCallIds = listOf(call.callId)),
            result = ChatCompletionChunk(model = profile.model, choices = listOf(Choice(message = Delta(toolCalls = listOf(ChatToolCallDelta(id = call.callId, function = ChatFunctionDelta(name = call.name, arguments = call.arguments.toString())))))))
        )
        val binding = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayContinuationBinding.verified(profile.uid, profile.apiUrl, profile.model, "saved-job", saved)
        for (isError in listOf(false, true)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, RequestConstraints(restoredGatewayJob = binding, lockSelectedRoute = true, reasoningModeOverride = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF))
                .streamRound(emptyList(), listOf(AgentToolExchange(listOf(call.copy(name = "older_call")), listOf(result)), AgentToolExchange(listOf(call), listOf(result.copy(isError = isError))))).toList()
            assertEquals("saved-job", api.configs.single().extraHeaders["X-Gateway-Job-ID"])
            assertEquals(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, api.configs.single().reasoningMode)
            assertEquals(profile.model, api.configs.single().lockedModel)
            assertEquals(profile.apiUrl, api.configs.single().lockedApiUrl)
            val request = api.chatRequests.single()
            assertEquals("none", request.toolChoice)
            assertTrue(request.tools.isNullOrEmpty())
            assertEquals(call.callId, request.messages.last { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.TOOL }.toolCallId)
            assertEquals(call.callId, request.messages.last { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.ASSISTANT }.toolCalls!!.single().id)
        }
        val rejected = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        val missing = runCatching {
            OpenAICompatibleAdapter(rejected, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, RequestConstraints(restoredGatewayJob = binding))
                .streamRound(emptyList(), emptyList()).toList()
        }.exceptionOrNull()
        assertTrue(missing?.message.orEmpty().contains("CLIENT_TOOL_RESULTS_REQUIRED"))
        assertTrue(rejected.chatRequests.isEmpty())
        assertNull(RequestConstraints(restoredGatewayJob = binding).forRole("github-review").restoredGatewayJob)
    }

    @Test fun unverifiedGatewayFramesCannotReplaceTheRestoredOrAuthenticatedContinuationHeader() = runBlocking {
        val profile = platform(ClientType.LLAMA)
        val saved = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult(
            "saved-job",
            "waiting_for_client_tool",
            job = dev.chungjungsoo.gptmobile.data.network.gateway.GatewaySavedJob(model = profile.model, jobId = "saved-job", pendingClientToolCallIds = listOf(call.callId)),
            result = ChatCompletionChunk(model = profile.model, choices = listOf(Choice(message = Delta(toolCalls = listOf(ChatToolCallDelta(id = call.callId, function = ChatFunctionDelta(name = call.name, arguments = call.arguments.toString())))))))
        )
        val restored = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayContinuationBinding.verified(profile.uid, profile.apiUrl, profile.model, "saved-job", saved)
        for (binding in listOf(null, restored)) {
            val observed = listOfNotNull(
                if (binding == null) ChatCompletionChunk(gatewayMetadata = GatewayResponseMetadata(jobId = "verified-job", transportVerified = true)) else null,
                ChatCompletionChunk(gatewayMetadata = GatewayResponseMetadata(jobId = "unverified-body")),
                ChatCompletionChunk(gatewayProgress = dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress(jobId = "unverified-progress"))
            )
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(*observed.toTypedArray()), emptyFlow())))
            val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), profile, RequestConstraints(restoredGatewayJob = binding, requestRole = "primary"))
            val pending = listOf(AgentToolExchange(listOf(call), listOf(result)))
            session.streamRound(listOf(definition), if (binding == null) emptyList() else pending).toList()
            session.streamRound(emptyList(), pending).toList()
            assertEquals(if (binding == null) "verified-job" else "saved-job", api.configs.last().extraHeaders["X-Gateway-Job-ID"])
        }
    }

    @Test fun gatewayToolImagesKeepTheirBytesBeforeTheExactPendingResultSuffix() = runBlocking {
        val imageUrl = "data:image/png;base64,AAECAw=="
        val encoder = object : ProviderAttachmentEncoder(ContextWrapper(null)) {
            override fun gatewayPerformanceHeaders(): Map<String, String> = emptyMap()
            override suspend fun toolMedia(exchanges: List<AgentToolExchange>, audio: Boolean): List<ProviderAttachmentEncoder.EncodedToolMedia> {
                assertEquals(listOf(call.callId), exchanges.flatMap { it.results }.map { it.callId })
                return listOf(ProviderAttachmentEncoder.EncodedToolMedia(call.callId, "image/png", "AAECAw=="))
            }
        }
        for ((type, finalizing) in listOf(ClientType.LLAMA to false, ClientType.LLAMA to true, ClientType.CUSTOM to false)) {
            val profile = platform(type)
            val saved = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobResult(
                "saved-image-job",
                "waiting_for_client_tool",
                job = dev.chungjungsoo.gptmobile.data.network.gateway.GatewaySavedJob(model = profile.model, jobId = "saved-image-job", pendingClientToolCallIds = listOf(call.callId)),
                result = ChatCompletionChunk(model = profile.model, choices = listOf(Choice(message = Delta(toolCalls = listOf(ChatToolCallDelta(id = call.callId, function = ChatFunctionDelta(name = call.name, arguments = call.arguments.toString())))))))
            )
            val binding = if (type == ClientType.LLAMA) {
                dev.chungjungsoo.gptmobile.data.network.gateway.GatewayContinuationBinding.verified(profile.uid, profile.apiUrl, profile.model, "saved-image-job", saved)
            } else {
                null
            }
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), encoder)
                .openSession(turns(), profile, RequestConstraints(restoredGatewayJob = binding))
                .streamRound(if (finalizing) emptyList() else listOf(definition), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
            val messages = requestJson(api.chatRequests.single()).getValue("messages").jsonArray.map { it.jsonObject }
            val imageIndex = messages.indexOfFirst { message ->
                message["content"]?.jsonArray.orEmpty().any { it.jsonObject["type"] == JsonPrimitive("image_url") }
            }
            assertTrue(imageIndex >= 0)
            val image = messages[imageIndex].getValue("content").jsonArray.single { it.jsonObject["type"] == JsonPrimitive("image_url") }.jsonObject
            assertEquals(imageUrl, image.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content)
            assertEquals(JsonPrimitive("user"), messages[imageIndex]["role"])
            val assistantIndex = messages.indexOfLast { it["tool_calls"]?.jsonArray?.isNotEmpty() == true }
            val resultIndex = messages.indexOfLast { it["role"] == JsonPrimitive("tool") }
            assertEquals(call.callId, messages[resultIndex].getValue("tool_call_id").jsonPrimitive.content)
            val wireCall = messages[assistantIndex].getValue("tool_calls").jsonArray.single().jsonObject
            assertEquals(call.callId, wireCall.getValue("id").jsonPrimitive.content)
            assertEquals(call.arguments.toString(), wireCall.getValue("function").jsonObject.getValue("arguments").jsonPrimitive.content)
            if (type == ClientType.LLAMA) {
                assertTrue(imageIndex < assistantIndex)
                assertEquals(messages.lastIndex, resultIndex)
                assertEquals("saved-image-job", api.configs.single().extraHeaders["X-Gateway-Job-ID"])
            } else {
                assertTrue(imageIndex > resultIndex)
            }
        }
    }

    @Test fun verifiedTerminalStageKeepsRealUserBoundaryUntilNewJobArrivesThenUsesItsLiveIds() = runBlocking {
        val original = turns().single().copy(userMessage = MessageV2(content = "Check the repository", platformType = null), isCurrentTurn = false)
        val continuation = turns().single().copy(userMessage = MessageV2(content = "Continue unfinished work", platformType = null))
        for (isError in listOf(false, true)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow(), flowOf(ChatCompletionChunk(gatewayMetadata = GatewayResponseMetadata(jobId = "new-job", transportVerified = true))), emptyFlow())))
            val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(listOf(original, continuation), platform(ClientType.LLAMA), RequestConstraints(gatewayNewStageAfterTerminal = true, lockSelectedRoute = true))
            val retained = AgentToolExchange(listOf(call), listOf(result.copy(content = ToolResultContent.Text(if (isError) "TOOL_FAILED: retained failure" else "retained success"), isError = isError)))
            session.streamRound(listOf(definition), listOf(retained)).toList()
            session.streamRound(listOf(definition), listOf(retained)).toList()
            val liveCall = call.copy(arguments = buildJsonObject { put("city", "Osaka") }) // Same opaque ID, a new live batch.
            session.streamRound(emptyList(), listOf(retained, AgentToolExchange(listOf(liveCall), listOf(result)))).toList()
            for (index in 0..1) {
                val request = api.chatRequests[index]
                assertNull(api.configs[index].extraHeaders["X-Gateway-Job-ID"])
                assertEquals(dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.USER, request.messages.last().role)
                assertEquals("Continue unfinished work", (request.messages.last().content!!.single() as dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent).text)
                assertEquals(1, request.messages.count { message -> message.content.orEmpty().filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent>().any { it.text == "Continue unfinished work" } })
                assertTrue(request.messages.single { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.TOOL }.content.toString().contains(if (isError) "TOOL_FAILED" else "retained success"))
            }
            assertEquals("new-job", api.configs.last().extraHeaders["X-Gateway-Job-ID"])
            val latest = api.chatRequests.last().messages.last { it.role == dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.ASSISTANT }.toolCalls!!.single()
            assertEquals(call.callId, latest.id)
            assertEquals(liveCall.arguments.toString(), latest.function.arguments)
        }
        for (history in listOf(emptyList(), turns())) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            val failure = runCatching {
                OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(history, platform(ClientType.LLAMA), RequestConstraints(gatewayNewStageAfterTerminal = true))
                    .streamRound(emptyList(), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
            }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("GATEWAY_NEW_STAGE_BOUNDARY_REQUIRED"))
            assertTrue(api.chatRequests.isEmpty())
        }
    }

    @Test
    fun `primary allowance bounds but never raises the gateway intermediate budget`() = runBlocking {
        val encoder = object : ProviderAttachmentEncoder(ContextWrapper(null)) {
            override fun gatewayPerformanceHeaders(): Map<String, String> = mapOf("X-Gateway-Intermediate-Max-Tokens" to "1024")
        }
        for (cap in listOf(512, 4096)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), encoder)
                .openSession(turns(), platform(ClientType.LLAMA), RequestConstraints(maxOutputTokens = cap, requestRole = "primary"))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(cap, api.chatRequests.single().maxTokens)
            assertEquals(minOf(1024, cap).toString(), api.configs.single().extraHeaders["X-Gateway-Intermediate-Max-Tokens"])
        }
    }

    @Test
    fun `github engineering primary serializes quality controls without lightweight worker defaults`() = runBlocking {
        val encoder = object : ProviderAttachmentEncoder(ContextWrapper(null)) {
            override fun gatewayPerformanceHeaders() = mapOf("X-Gateway-Performance-Profile" to "turbo", "X-Gateway-Reasoning-Effort" to "low", "X-Gateway-Intermediate-Max-Tokens" to "1024")
        }
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAICompatibleAdapter(api, FakeGroqAPI(), encoder)
            .openSession(turns(), platform(ClientType.LLAMA), RequestConstraints(maxOutputTokens = 4096, maximizeReasoning = true, requestRole = "primary"))
            .streamRound(emptyList(), emptyList()).toList()
        val headers = api.configs.single().extraHeaders
        assertEquals("quality", headers["X-Gateway-Performance-Profile"])
        assertEquals("4096", headers["X-Gateway-Intermediate-Max-Tokens"])
        assertEquals("true", headers["X-Gateway-Delegated-Worker"])
        assertEquals("github-primary", headers["X-Gateway-Request-Role"])
    }

    @Test
    fun `NVIDIA request controls are transmitted across compatible adapter roles`() = runBlocking {
        for ((model, reasoningEnabled, allowed, expectedEffort) in listOf(
            listOf("openai/gpt-oss-20b", true, true, "medium"),
            listOf("openai/gpt-oss-20b", true, false, "low")
        )) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(ClientType.NVIDIA).copy(model = model as String, reasoning = reasoningEnabled as Boolean), RequestConstraints(allowReasoning = allowed as Boolean, requestRole = "reviewer"))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(expectedEffort, api.chatRequests.single().reasoningEffort)
            assertEquals("NVIDIA", api.configs.single().providerType)
        }
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
            .openSession(turns(), platform(ClientType.NVIDIA).copy(model = "nvidia/nemotron-3-super-120b-a12b", reasoning = false))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("false", api.chatRequests.single().chatTemplateKwargs?.get("enable_thinking").toString())
    }

    @Test
    fun `llama and NVIDIA keep reasoning separate and label decoded model text`() = runBlocking {
        val chunk = ChatCompletionChunk(
            choices = listOf(
                Choice(
                    index = 0,
                    delta = Delta(content = "<think>draft analysis</think>Final answer."),
                    finishReason = "stop"
                )
            )
        )
        for (provider in listOf(ClientType.LLAMA, ClientType.NVIDIA)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(flowOf(chunk))))
            val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(turns(), platform(provider).copy(model = "nvidia/nemotron-3-super-120b-a12b"))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(
                listOf(ProviderEvent.TextDelta("Final answer.", OutputLineage(OutputOrigin.MODEL_TEXT))),
                events.filterIsInstance<ProviderEvent.TextDelta>()
            )
            assertTrue(events.filterIsInstance<ProviderEvent.ThinkingDelta>().any { it.text.contains("draft analysis") })
        }
    }

    @Test
    fun `known text only NVIDIA models reject image attachments before dispatch`() = runBlocking {
        val image = ChatAttachment(
            localFilePath = "image.png",
            preparedFilePath = "",
            displayName = "image.png",
            mimeType = "image/png",
            sizeBytes = 4
        )
        val withImage = turns().map { it.copy(userMessage = it.userMessage.copy(attachments = listOf(image))) }
        val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
        try {
            OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                .openSession(withImage, platform(ClientType.NVIDIA).copy(model = "openai/gpt-oss-20b"))
            fail("Expected image capability rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("text only"))
        }
        assertTrue(api.chatRequests.isEmpty())
    }

    @Test
    fun `gateway preferences stay scoped to llama profiles`() = runBlocking {
        val encoder = object : ProviderAttachmentEncoder(ContextWrapper(null)) {
            override fun gatewayPerformanceHeaders(): Map<String, String> = error("Unexpected gateway settings read")
        }
        for (type in listOf(ClientType.NVIDIA, ClientType.OPENROUTER, ClientType.CUSTOM, ClientType.OLLAMA)) {
            val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(emptyFlow())))
            OpenAICompatibleAdapter(api, FakeGroqAPI(), encoder)
                .openSession(turns(), platform(type))
                .streamRound(emptyList(), emptyList())
                .toList()
            assertFalse(api.configs.single().extraHeaders.keys.any { it.startsWith("X-Gateway-") })
        }
    }

    @Test
    fun `groq adapter uses native tools and replays exact tool call id`() = runBlocking {
        val groq = FakeGroqAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        GroqChatCompletionChunk(
                            choices = listOf(
                                GroqChoice(
                                    index = 0,
                                    delta = GroqDelta(
                                        toolCalls = listOf(
                                            ChatToolCallDelta(
                                                index = 0,
                                                id = "call_exact",
                                                function = ChatFunctionDelta("weather", "{\"city\":\"Tokyo\"}")
                                            )
                                        )
                                    ),
                                    finishReason = "tool_calls"
                                )
                            )
                        )
                    ),
                    flowOf(
                        GroqChatCompletionChunk(
                            choices = listOf(
                                GroqChoice(0, delta = GroqDelta(content = "done"), finishReason = "stop")
                            )
                        )
                    )
                )
            )
        )
        val profile = platform(ClientType.GROQ)
        val session = OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder())
            .openSession(turns(), profile)

        val firstRound = session.streamRound(listOf(definition), emptyList()).toList()
        val expectedCall = ProviderWireEvidence.capture(call, groq.requests.single().tools!!.single().function.parameters)
        assertEquals(
            listOf(ProviderEvent.Usage(finishReason = "tool_calls"), expectedCall, ProviderEvent.Completed),
            firstRound
        )
        val observedCall = firstRound.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertTrue(requireNotNull(observedCall.wireEvidence).matches(observedCall))
        assertEquals(
            listOf(ProviderEvent.TextDelta("done", OutputLineage(OutputOrigin.MODEL_TEXT)), ProviderEvent.Usage(finishReason = "stop"), ProviderEvent.Completed),
            session.streamRound(listOf(definition), listOf(AgentToolExchange(listOf(observedCall), listOf(result)))).toList()
        )
        assertEquals("weather", groq.requests.first().tools!!.single().function.name)
        val continuation = groq.requests.last().messages.takeLast(2)
        assertEquals("call_exact", continuation[0].toolCalls!!.single().id)
        assertEquals("call_exact", continuation[1].toolCallId)
        val expectedConfig = ProviderRequestConfig(
            "https://provider.example/v1",
            "secret",
            profileUid = profile.uid,
            profileName = profile.name,
            profileRevision = dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(profile),
            configuredProfileReasoning = profile.reasoning,
            providerType = "GROQ",
            selectedModel = profile.model
        )
        assertEquals(listOf(expectedConfig, expectedConfig), groq.configs)
    }

    @Test
    fun `groq omits tools for chat only profiles`() = runBlocking {
        val groq = FakeGroqAPI(ArrayDeque(listOf(emptyFlow())))

        OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder())
            .openSession(turns(), platform(ClientType.GROQ))
            .streamRound(emptyList(), emptyList())
            .toList()

        assertNull(groq.requests.single().tools)
    }

    @Test
    fun `anthropic adapter replays exact tool use id on the next round`() = runBlocking {
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        ContentStartResponseChunk(
                            index = 0,
                            contentBlock = ContentBlock(
                                type = ContentBlockType.TOOL_USE,
                                id = "call_exact",
                                name = "weather"
                            )
                        ),
                        ContentDeltaResponseChunk(
                            index = 0,
                            delta = ContentBlock(
                                type = ContentBlockType.INPUT_JSON_DELTA,
                                partialJson = "{\"city\":\"Tokyo\"}"
                            )
                        ),
                        ContentStopResponseChunk(0),
                        MessageStopResponseChunk
                    ),
                    flowOf(
                        ContentDeltaResponseChunk(
                            index = 0,
                            delta = ContentBlock(type = ContentBlockType.DELTA, text = "done")
                        ),
                        MessageStopResponseChunk
                    )
                )
            )
        )
        val profile = platform(ClientType.ANTHROPIC)
        val session = AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(turns(), profile)

        val firstRound = session.streamRound(listOf(definition), emptyList()).toList()
        val expectedCall = ProviderWireEvidence.capture(call, api.requests.single().tools!!.single().inputSchema)
        assertEquals(listOf(expectedCall, ProviderEvent.Completed), firstRound)
        val observedCall = firstRound.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertTrue(requireNotNull(observedCall.wireEvidence).matches(observedCall))
        assertEquals(
            listOf(ProviderEvent.TextDelta("done", OutputLineage(OutputOrigin.MODEL_TEXT)), ProviderEvent.Completed),
            session.streamRound(listOf(definition), listOf(AgentToolExchange(listOf(observedCall), listOf(result)))).toList()
        )
        val continuation = api.requests.last().messages.takeLast(2)
        val toolUse = continuation[0].content.single() as dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolUseContent
        val toolResult = continuation[1].content.single() as dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolResultContent
        assertEquals("call_exact", toolUse.id)
        assertEquals("call_exact", toolResult.toolUseId)
        assertEquals(List(2) { dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(profile) }, api.configs.map { it.profileRevision })
        assertEquals(List(2) { profile.reasoning }, api.configs.map { it.configuredProfileReasoning })
    }

    @Test
    fun `anthropic 4_6 reasoning uses adaptive thinking without a token budget`() = runBlocking {
        listOf("claude-sonnet-4-6", "claude-opus-4-6-20260205").forEach { model ->
            val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

            AnthropicMessagesAdapter(api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(model = model, reasoning = true))
                .streamRound(listOf(definition), emptyList())
                .toList()

            val thinking = requestJson(api.requests.single())["thinking"]!!.jsonObject
            assertEquals("adaptive", thinking["type"]!!.jsonPrimitive.content)
            assertEquals("summarized", thinking["display"]!!.jsonPrimitive.content)
            assertFalse(thinking.containsKey("budget_tokens"))
            assertEquals(emptySet<String>(), api.configs.single().anthropicBetaFeatures)
        }
    }

    @Test
    fun anthropicExplicitOnWithDisabledProfilePreservesCapabilityAndVisibleAllowance() = runBlocking {
        val on = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON
        val off = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
        val auto = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6)) {
            for ((model, supportedType) in listOf(
                "claude-sonnet-4-6" to "adaptive",
                "claude-sonnet-4-5-20250929" to "enabled",
                "claude-3-5-sonnet-20240620" to null
            )) {
                for ((mode, permitted, cap) in listOf(
                    Triple(on, true, 4096),
                    Triple(on, true, 2048),
                    Triple(on, true, 2047),
                    Triple(on, false, 4096),
                    Triple(off, true, 4096),
                    Triple(auto, true, 4096)
                )) {
                    val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
                    val constraints = RequestConstraints(
                        maxOutputTokens = cap,
                        allowTools = false,
                        allowReasoning = permitted,
                        reasoningModeOverride = mode,
                        intelligenceEffort = effort
                    )
                    val profile = platform(ClientType.ANTHROPIC).copy(model = model, reasoning = false, maxTokens = cap)
                    AnthropicMessagesAdapter(api, attachmentEncoder())
                        .openSession(turns(), profile, constraints)
                        .streamRound(emptyList(), emptyList())
                        .toList()
                    val wire = requestJson(api.requests.single())
                    val thinking = wire["thinking"] as? JsonObject
                    val expectedType = supportedType.takeIf { mode == on && permitted && cap >= 2048 }
                    assertEquals(expectedType, thinking?.get("type")?.jsonPrimitive?.content)
                    if (expectedType == "enabled") {
                        val expectedBudget = if (effort in setOf(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST)) 1024 else cap / 2
                        assertEquals(expectedBudget, thinking?.get("budget_tokens")?.jsonPrimitive?.content?.toInt())
                    } else {
                        assertNull(thinking?.get("budget_tokens"))
                    }
                    assertEquals(cap, wire["max_tokens"]?.jsonPrimitive?.content?.toInt())
                    assertTrue(api.requests.single().tools.isNullOrEmpty())
                    assertNull((wire["output_config"] as? JsonObject)?.get("effort"))
                    assertEquals(mode, api.configs.single().reasoningMode)
                    assertEquals(effort, api.configs.single().requestedIntelligenceEffort)
                }
            }
        }
    }

    @Test
    fun `anthropic reasoning disabled omits thinking configuration`() = runBlocking {
        listOf("claude-sonnet-4-5-20250929", "claude-opus-4-6").forEach { model ->
            val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

            AnthropicMessagesAdapter(api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(model = model, reasoning = false))
                .streamRound(listOf(definition), emptyList())
                .toList()

            assertFalse(requestJson(api.requests.single()).containsKey("thinking"))
            assertEquals(emptySet<String>(), api.configs.single().anthropicBetaFeatures)
        }
    }

    @Test
    fun `anthropic omits reasoning configuration for models without thinking support`() = runBlocking {
        val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

        AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.ANTHROPIC).copy(model = "claude-3-5-sonnet-20240620", reasoning = true)
            )
            .streamRound(listOf(definition), emptyList())
            .toList()

        assertFalse(requestJson(api.requests.single()).containsKey("thinking"))
        assertEquals(emptySet<String>(), api.configs.single().anthropicBetaFeatures)
    }

    @Test
    fun `anthropic reasoning disabled respects default on model capabilities`() = runBlocking {
        listOf("claude-opus-5", "claude-sonnet-5-20260801").forEach { model ->
            val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

            AnthropicMessagesAdapter(api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(model = model, reasoning = false))
                .streamRound(listOf(definition), emptyList())
                .toList()

            val thinking = requestJson(api.requests.single())["thinking"]!!.jsonObject
            assertEquals("disabled", thinking["type"]!!.jsonPrimitive.content)
            assertFalse(thinking.containsKey("budget_tokens"))
            assertEquals(emptySet<String>(), api.configs.single().anthropicBetaFeatures)
        }

        listOf("claude-fable-5", "claude-mythos-5").forEach { model ->
            val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

            AnthropicMessagesAdapter(api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(model = model, reasoning = false))
                .streamRound(listOf(definition), emptyList())
                .toList()

            assertFalse(requestJson(api.requests.single()).containsKey("thinking"))
        }
    }

    @Test
    fun `every declared anthropic model resolves a summarized thinking policy`() {
        ModelConstants.anthropicModels.forEach { model ->
            val policy = anthropicThinkingPolicy(model, reasoningEnabled = true, hasTools = true)

            assertEquals("$model should summarize reasoning", "summarized", policy.config?.display)
        }
    }

    @Test
    fun `anthropic manual thinking enables interleaving only for supported tool models`() = runBlocking {
        listOf("claude-sonnet-4-5-20250929", "claude-opus-4-1-20250805").forEach { model ->
            val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

            AnthropicMessagesAdapter(api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(model = model, reasoning = true))
                .streamRound(listOf(definition), emptyList())
                .toList()

            val thinking = requestJson(api.requests.single())["thinking"]!!.jsonObject
            assertEquals("enabled", thinking["type"]!!.jsonPrimitive.content)
            assertEquals(10_000, thinking["budget_tokens"]!!.jsonPrimitive.content.toInt())
            assertEquals("summarized", thinking["display"]!!.jsonPrimitive.content)
            assertEquals(setOf(ANTHROPIC_INTERLEAVED_THINKING_BETA), api.configs.single().anthropicBetaFeatures)
        }

        val haikuApi = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))
        AnthropicMessagesAdapter(haikuApi, attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.ANTHROPIC).copy(model = "claude-haiku-4-5-20251001", reasoning = true)
            )
            .streamRound(listOf(definition), emptyList())
            .toList()

        assertEquals(emptySet<String>(), haikuApi.configs.single().anthropicBetaFeatures)
    }

    @Test
    fun `anthropic streamed tool call executes and continues through the agent runner`() = runBlocking {
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        ContentStartResponseChunk(
                            index = 0,
                            contentBlock = ContentBlock(
                                type = ContentBlockType.TOOL_USE,
                                id = "call_exact",
                                name = "weather"
                            )
                        ),
                        ContentDeltaResponseChunk(
                            index = 0,
                            delta = ContentBlock(
                                type = ContentBlockType.INPUT_JSON_DELTA,
                                partialJson = "{\"city\":\"Tokyo\"}"
                            )
                        ),
                        ContentStopResponseChunk(0),
                        MessageStopResponseChunk
                    ),
                    flowOf(
                        ContentDeltaResponseChunk(
                            index = 0,
                            delta = ContentBlock(type = ContentBlockType.DELTA, text = "sunny")
                        ),
                        MessageStopResponseChunk
                    )
                )
            )
        )
        val session = AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.ANTHROPIC))
        val tool = RecordingAgentTool(definition)

        val events = AgentRunner().run(session, listOf(tool)).toList()

        assertEquals(call.arguments, tool.arguments)
        assertEquals("call_exact", events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.callId)
        assertEquals("sunny", events.providerText())
        val continuation = api.requests.last().messages.takeLast(2)
        assertEquals(
            "call_exact",
            (continuation[1].content.single() as dev.chungjungsoo.gptmobile.data.dto.anthropic.common.ToolResultContent).toolUseId
        )
    }

    @Test
    fun `anthropic adapter replays signed thinking block before tool use`() = runBlocking {
        val firstRound = listOf(
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"checking"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig_exact"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call_exact","name":"weather","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"city\":\"Tokyo\"}"}}""",
            """{"type":"content_block_stop","index":1}""",
            """{"type":"message_stop"}"""
        ).map { NetworkClient.json.decodeFromString<MessageResponseChunk>(it) }
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(*firstRound.toTypedArray()),
                    flowOf(MessageStopResponseChunk)
                )
            )
        )
        val session = AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.ANTHROPIC).copy(model = "claude-opus-4-6", reasoning = true)
            )

        val emittedCall = session.streamRound(listOf(definition), emptyList()).toList()
            .filterIsInstance<ProviderEvent.ToolCall>()
            .single()
        session.streamRound(
            listOf(definition),
            listOf(AgentToolExchange(listOf(emittedCall), listOf(result)))
        ).toList()

        val messages = requestJson(api.requests.last())["messages"]!!.jsonArray
        val assistantContent = messages[messages.lastIndex - 1].jsonObject["content"]!!.jsonArray
        assertEquals("thinking", assistantContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("checking", assistantContent[0].jsonObject["thinking"]!!.jsonPrimitive.content)
        assertEquals("sig_exact", assistantContent[0].jsonObject["signature"]!!.jsonPrimitive.content)
        assertEquals("tool_use", assistantContent[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("adaptive", requestJson(api.requests.last())["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `anthropic adapter replays redacted thinking unchanged before tool results`() = runBlocking {
        val firstRound = listOf(
            """{"type":"content_block_start","index":0,"content_block":{"type":"redacted_thinking","data":"encrypted_exact"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call_exact","name":"weather","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"city\":\"Tokyo\"}"}}""",
            """{"type":"content_block_stop","index":1}""",
            """{"type":"message_stop"}"""
        ).map { NetworkClient.json.decodeFromString<MessageResponseChunk>(it) }
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(*firstRound.toTypedArray()),
                    flowOf(MessageStopResponseChunk)
                )
            )
        )
        val session = AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(
                turns(),
                platform(ClientType.ANTHROPIC).copy(model = "claude-sonnet-4-6", reasoning = true)
            )

        val emittedCall = session.streamRound(listOf(definition), emptyList()).toList()
            .filterIsInstance<ProviderEvent.ToolCall>()
            .single()
        session.streamRound(
            listOf(definition),
            listOf(AgentToolExchange(listOf(emittedCall), listOf(result)))
        ).toList()

        val messages = requestJson(api.requests.last())["messages"]!!.jsonArray
        val assistantContent = messages[messages.lastIndex - 1].jsonObject["content"]!!.jsonArray
        assertEquals("redacted_thinking", assistantContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("encrypted_exact", assistantContent[0].jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals("tool_use", assistantContent[1].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `anthropic omits tools for chat only profiles`() = runBlocking {
        val api = FakeAnthropicAPI(ArrayDeque(listOf(emptyFlow())))

        AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.ANTHROPIC))
            .streamRound(emptyList(), emptyList())
            .toList()

        assertNull(api.requests.single().tools)
    }

    @Test fun anthropicAdapterRetainsTypedFailureDetailsAfterAssembly() = runBlocking {
        val details = buildJsonObject {
            put("http_status", 403)
            put("failed_stage", "model_invocation")
            put("dispatched", true)
            put("server_request_id", "req_fixture")
        }
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorResponseChunk(
                            dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorDetail("permission_error", "Request refused", "403", details)
                        )
                    )
                )
            )
        )
        val failure = AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.ANTHROPIC))
            .streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("403", failure.errorCode)
        assertEquals(details, failure.failureDetails)
        assertFalse(failure.transportComplete)
    }

    @Test fun anthropicCredentialRotationDoesNotCopyThePreviousResponsesFactsOntoCurrentAdmission() = runBlocking {
        val firstDetails = buildJsonObject {
            put("http_status", 429)
            put("dispatched", true)
            put("server_request_id", "earlier_request")
        }
        val api = FakeAnthropicAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorResponseChunk(
                            dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorDetail("rate_limit_error", "Quota exceeded", "429", firstDetails)
                        )
                    ),
                    flow { throw dev.chungjungsoo.gptmobile.data.context.ReasoningAdmissionException(dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF) }
                )
            )
        )
        val failure = AnthropicMessagesAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.ANTHROPIC).copy(uid = "anthropic-evidence-${java.util.UUID.randomUUID()}", token = "first,second"))
            .streamRound(emptyList(), emptyList()).toList().filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(2, api.requests.size)
        assertEquals("REASONING_OFF_UNSUPPORTED", failure.errorCode)
        assertEquals(JsonPrimitive("provider_admission"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("NOT_DISPATCHED"), failure.failureDetails?.get("attempt_dispatch_state"))
        assertNull(failure.failureDetails?.get("http_status"))
        assertNull(failure.failureDetails?.get("server_request_id"))
        assertNull(failure.failureDetails?.get("dispatched"))
    }

    @Test fun anthropicAdapterRetainsCompletedTransportForAnOutputLimitedResponse() = runBlocking {
        val delta = NetworkClient.json.decodeFromString<MessageResponseChunk>(
            """{"type":"message_delta","delta":{"stop_reason":"max_tokens","stop_sequence":null},"usage":{"output_tokens":100}}"""
        )
        val api = FakeAnthropicAPI(ArrayDeque(listOf(flowOf(delta, MessageStopResponseChunk))))
        val events = AnthropicMessagesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC))
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.Failed>().single().transportComplete)
        assertTrue(events.none { it == ProviderEvent.Completed })
    }

    @Test fun anthropicUnknownFailureCannotRotateCredentialsBecauseItsMessageMentionsQuota() = runBlocking {
        for (throws in listOf(false, true)) {
            val details = buildJsonObject {
                put("failed_stage", "model_invocation")
                put("retryable", false)
                put("request_replay_allowed", false)
                put("logical_continuation_allowed", false)
                put("remote_acceptance", "UNKNOWN")
            }
            val first = flow<MessageResponseChunk> {
                if (throws) throw IllegalStateException("Unknown preparation failure mentioning quota")
                emit(
                    dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorResponseChunk(
                        dev.chungjungsoo.gptmobile.data.dto.anthropic.response.ErrorDetail(
                            "client_error",
                            "Unknown preparation failure mentioning quota",
                            "PROVIDER_INVOCATION_FAILED",
                            details
                        )
                    )
                )
            }
            val api = FakeAnthropicAPI(ArrayDeque(listOf(first, flowOf(MessageStopResponseChunk))))
            val events = AnthropicMessagesAdapter(api, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(uid = "anthropic-unknown-${java.util.UUID.randomUUID()}", token = "first,second"))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(1, api.requests.size)
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
            assertEquals(JsonPrimitive("model_invocation"), failure.failureDetails?.get("failed_stage"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
            assertEquals(JsonPrimitive("UNKNOWN"), failure.failureDetails?.get("remote_acceptance"))
            assertNull(failure.failureDetails?.get("dispatched"))
            assertTrue(events.none { it == ProviderEvent.Completed })
        }
    }

    @Test fun anthropicUnfinishedStreamRetainsPartialTextAndExplicitlyProhibitsReplay() = runBlocking {
        val api = FakeAnthropicAPI(
            ArrayDeque(listOf(flowOf(ContentDeltaResponseChunk(0, ContentBlock(type = ContentBlockType.DELTA, text = "Retained text")))))
        )
        val events = AnthropicMessagesAdapter(api, attachmentEncoder()).openSession(turns(), platform(ClientType.ANTHROPIC))
            .streamRound(emptyList(), emptyList()).toList()
        assertEquals("Retained text", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals(JsonPrimitive("response_stream"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
        assertFalse(failure.transportComplete)
        assertTrue(events.none { it == ProviderEvent.Completed })
    }

    @Test
    fun `gemini adapter replays exact function call id on the next round`() = runBlocking {
        val api = FakeGoogleAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        GenerateContentResponse(
                            candidates = listOf(
                                Candidate(
                                    finishReason = "STOP",
                                    content = Content(
                                        role = GoogleRole.MODEL,
                                        parts = listOf(Part(functionCall = FunctionCall("call_exact", "weather", call.arguments)))
                                    )
                                )
                            )
                        )
                    ),
                    flowOf(
                        GenerateContentResponse(
                            candidates = listOf(
                                Candidate(content = Content(role = GoogleRole.MODEL, parts = listOf(Part.text("done"))), finishReason = "STOP")
                            )
                        )
                    )
                )
            )
        )
        val profile = platform(ClientType.GOOGLE)
        val session = GeminiAdapter(api, attachmentEncoder())
            .openSession(turns(), profile)

        val firstRound = session.streamRound(listOf(definition), emptyList()).toList()
        val expectedCall = ProviderWireEvidence.capture(call, api.requests.single().tools!!.single().functionDeclarations.single().parameters)
        assertEquals(listOf(expectedCall, ProviderEvent.Usage(finishReason = "STOP"), ProviderEvent.Completed), firstRound)
        val observedCall = firstRound.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertTrue(requireNotNull(observedCall.wireEvidence).matches(observedCall))
        assertEquals(
            listOf(ProviderEvent.TextDelta("done", OutputLineage(OutputOrigin.MODEL_TEXT)), ProviderEvent.Usage(finishReason = "STOP"), ProviderEvent.Completed),
            session.streamRound(listOf(definition), listOf(AgentToolExchange(listOf(observedCall), listOf(result)))).toList()
        )
        assertEquals("AUTO", api.requests.first().toolConfig?.functionCallingConfig?.mode)
        assertEquals("weather", api.requests.first().tools!!.single().functionDeclarations.single().name)
        val continuation = api.requests.last().contents.takeLast(2)
        assertEquals("call_exact", continuation[0].parts.single().functionCall!!.id)
        assertEquals("call_exact", continuation[1].parts.single().functionResponse!!.id)
        assertEquals(List(2) { dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(profile) }, api.configs.map { it.profileRevision })
        assertEquals(List(2) { profile.reasoning }, api.configs.map { it.configuredProfileReasoning })
    }

    @Test
    fun `gemini streamed function call executes and continues through the agent runner`() = runBlocking {
        val api = FakeGoogleAPI(
            ArrayDeque(
                listOf(
                    flowOf(
                        GenerateContentResponse(
                            candidates = listOf(
                                Candidate(
                                    finishReason = "STOP",
                                    content = Content(
                                        role = GoogleRole.MODEL,
                                        parts = listOf(Part(functionCall = FunctionCall("call_exact", "weather", call.arguments)))
                                    )
                                )
                            )
                        )
                    ),
                    flowOf(
                        GenerateContentResponse(
                            candidates = listOf(
                                Candidate(content = Content(role = GoogleRole.MODEL, parts = listOf(Part.text("sunny"))), finishReason = "STOP")
                            )
                        )
                    )
                )
            )
        )
        val session = GeminiAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.GOOGLE))
        val tool = RecordingAgentTool(definition)

        val events = AgentRunner().run(session, listOf(tool)).toList()

        assertEquals(call.arguments, tool.arguments)
        assertEquals("call_exact", events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.callId)
        assertEquals("sunny", events.providerText())
        val continuation = api.requests.last().contents.takeLast(2)
        assertEquals("call_exact", continuation[1].parts.single().functionResponse!!.id)
    }

    @Test
    fun `gemini adapter preserves thought signature and omitted provider id`() = runBlocking {
        val firstRound = NetworkClient.json.decodeFromString<GenerateContentResponse>(
            """{"candidates":[{"index":0,"finishReason":"STOP","content":{"role":"model","parts":[{"thought":true,"text":"checking"},{"thoughtSignature":"signature_exact","functionCall":{"name":"weather","args":{"city":"Tokyo"}}}]}}]}"""
        )
        val api = FakeGoogleAPI(
            ArrayDeque(
                listOf(
                    flowOf(firstRound),
                    flowOf(GenerateContentResponse(candidates = emptyList()))
                )
            )
        )
        val session = GeminiAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.GOOGLE).copy(reasoning = true))

        val emittedCall = session.streamRound(listOf(definition), emptyList()).toList()
            .filterIsInstance<ProviderEvent.ToolCall>()
            .single()
        session.streamRound(
            listOf(definition),
            listOf(AgentToolExchange(listOf(emittedCall), listOf(result.copy(callId = emittedCall.callId))))
        ).toList()

        val contents = requestJson(api.requests.last())["contents"]!!.jsonArray
        val replayedCall = contents[contents.lastIndex - 1].jsonObject["parts"]!!.jsonArray[1].jsonObject
        val replayedResponse = contents.last().jsonObject["parts"]!!.jsonArray.single().jsonObject["functionResponse"]!!.jsonObject
        assertEquals("signature_exact", replayedCall["thoughtSignature"]!!.jsonPrimitive.content)
        assertFalse(replayedCall["functionCall"]!!.jsonObject.containsKey("id"))
        assertFalse(replayedResponse.containsKey("id"))
    }

    @Test
    fun `gemini strips additionalProperties from tool schemas`() {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", JsonObject(emptyMap()))
            put("additionalProperties", false)
        }

        val sanitized = geminiToolParameters(schema)

        assertEquals("object", sanitized.getValue("type").toString().trim('"'))
        assertFalse(sanitized.containsKey("additionalProperties"))
    }

    @Test
    fun `gemini strips x-mcp-header schema annotations from tool schemas`() {
        val schema = buildJsonObject {
            put("\$schema", "http://json-schema.org/draft-07/schema#")
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "owner",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Repository owner")
                            put("x-mcp-header", "owner")
                        }
                    )
                    put(
                        "repo",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Repository name")
                            put("x-mcp-header", "repo")
                        }
                    )
                    put(
                        "path",
                        buildJsonObject {
                            put("type", "string")
                            put("description", "Path to file")
                        }
                    )
                }
            )
            put("additionalProperties", false)
        }

        val sanitized = geminiToolParameters(schema)

        assertFalse(sanitized.containsKey("\$schema"))
        assertFalse(sanitized.containsKey("additionalProperties"))
        val properties = sanitized.getValue("properties").jsonObject
        val owner = properties.getValue("owner").jsonObject
        assertEquals("string", owner.getValue("type").jsonPrimitive.content)
        assertEquals("Repository owner", owner.getValue("description").jsonPrimitive.content)
        assertFalse(owner.containsKey("x-mcp-header"))

        val repo = properties.getValue("repo").jsonObject
        assertEquals("string", repo.getValue("type").jsonPrimitive.content)
        assertEquals("Repository name", repo.getValue("description").jsonPrimitive.content)
        assertFalse(repo.containsKey("x-mcp-header"))

        val path = properties.getValue("path").jsonObject
        assertEquals("string", path.getValue("type").jsonPrimitive.content)
        assertEquals("Path to file", path.getValue("description").jsonPrimitive.content)
    }

    @Test
    fun `gemini keeps nested properties named additionalProperties`() {
        val schema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put(
                        "additionalProperties",
                        buildJsonObject {
                            put("type", "string")
                        }
                    )
                    put(
                        "nested",
                        buildJsonObject {
                            put("type", "object")
                            put("additionalProperties", false)
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "additionalProperties",
                                        buildJsonObject {
                                            put("type", "boolean")
                                            put("additionalProperties", false)
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }

        val sanitized = geminiToolParameters(schema)

        assertFalse(sanitized.containsKey("additionalProperties"))
        val properties = sanitized.getValue("properties").jsonObject
        assertEquals("string", properties.getValue("additionalProperties").jsonObject.getValue("type").jsonPrimitive.content)
        val nested = properties.getValue("nested").jsonObject
        assertFalse(nested.containsKey("additionalProperties"))
        val nestedProperty = nested.getValue("properties").jsonObject.getValue("additionalProperties").jsonObject
        assertEquals("boolean", nestedProperty.getValue("type").jsonPrimitive.content)
        assertFalse(nestedProperty.containsKey("additionalProperties"))
    }

    @Test
    fun geminiExplicitOnWithDisabledProfileUsesOnlyKnownNativeControls() = runBlocking {
        val on = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.ON
        val off = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
        val auto = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
        val endpoint = "https://generativelanguage.googleapis.com/"
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.orderedLevels) {
            for ((url, model, kind) in listOf(
                Triple(endpoint, "gemini-2.5-flash-lite", "budget"),
                Triple(endpoint, "gemini-3-flash-preview", "level"),
                Triple(endpoint, "gemini-unknown", "unknown"),
                Triple("https://proxy.example", "gemini-2.5-flash-lite", "unknown")
            )) {
                for ((mode, permitted, cap) in listOf(
                    Triple(on, true, 4096),
                    Triple(on, true, 1536),
                    Triple(on, true, 1535),
                    Triple(on, false, 4096),
                    Triple(off, true, 4096),
                    Triple(auto, true, 4096)
                )) {
                    val api = FakeGoogleAPI(ArrayDeque(listOf(emptyFlow())))
                    val constraints = RequestConstraints(
                        maxOutputTokens = cap,
                        allowTools = false,
                        allowReasoning = permitted,
                        reasoningModeOverride = mode,
                        intelligenceEffort = effort
                    )
                    val profile = platform(ClientType.GOOGLE).copy(apiUrl = url, model = model, reasoning = false, maxTokens = cap)
                    GeminiAdapter(api, attachmentEncoder())
                        .openSession(turns(), profile, constraints)
                        .streamRound(emptyList(), emptyList())
                        .toList()
                    val generation = api.requests.single().generationConfig!!
                    val thinking = generation.thinkingConfig
                    // Instant turns off optional budgets even for explicit On. Level-only models use their minimum.
                    val instant = effort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
                    val disabled = kind == "budget" && (instant || !permitted || mode == off)
                    val enabled = !disabled && kind != "unknown" && mode == on && permitted && cap >= 1536
                    if (enabled) {
                        assertEquals(true, thinking?.includeThoughts)
                        val expectedLevel = if (kind == "level") {
                            when (effort) {
                                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT -> "MINIMAL"
                                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST -> "LOW"
                                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.MEDIUM, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED -> "MEDIUM"
                                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP,
                                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.ULTRA -> "HIGH"
                            }
                        } else {
                            null
                        }
                        assertEquals(expectedLevel, thinking?.thinkingLevel)
                    } else if (disabled) {
                        assertEquals(0, thinking?.thinkingBudget)
                        assertEquals(false, thinking?.includeThoughts)
                        assertNull(thinking?.thinkingLevel)
                    } else {
                        assertNull(thinking)
                    }
                    assertEquals(1024.takeIf { enabled && kind == "budget" }, api.configs.single().geminiAdaptiveBudget)
                    assertEquals(cap, generation.maxOutputTokens)
                    assertTrue(api.requests.single().tools.isNullOrEmpty())
                    assertEquals(mode, api.configs.single().reasoningMode)
                    assertEquals(effort, api.configs.single().requestedIntelligenceEffort)
                }
            }
        }
    }

    @Test
    fun `gemini omits tools for chat only profiles`() = runBlocking {
        val api = FakeGoogleAPI(ArrayDeque(listOf(emptyFlow())))

        GeminiAdapter(api, attachmentEncoder())
            .openSession(turns(), platform(ClientType.GOOGLE))
            .streamRound(emptyList(), emptyList())
            .toList()

        assertNull(api.requests.single().tools)
    }

    @Test
    fun `adapters rethrow CancellationException without emitting failure or violating flow transparency`() = runBlocking {
        val openAIChunk = ChatCompletionChunk(
            choices = listOf(
                Choice(
                    index = 0,
                    delta = Delta(content = "chunk"),
                    finishReason = null
                )
            )
        )
        val cancellingOpenAIFlow = flow<ChatCompletionChunk> {
            emit(openAIChunk)
            throw CancellationException("cancelled downstream")
        }
        val openAICompatibleAdapter = OpenAICompatibleAdapter(
            openAIAPI = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(cancellingOpenAIFlow))),
            groqAPI = FakeGroqAPI(),
            attachmentEncoder = attachmentEncoder()
        )
        val session = openAICompatibleAdapter.openSession(turns(), platform(ClientType.OPENAI))

        try {
            session.streamRound(emptyList(), emptyList()).toList()
            fail("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled downstream", e.message)
        }

        val cancellingResponsesFlow = flow<ResponsesStreamEvent> {
            emit(OutputTextDeltaEvent("item_1", 0, 0, "chunk"))
            throw CancellationException("cancelled responses")
        }
        val openAIResponsesAdapter = OpenAIResponsesAdapter(
            FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(cancellingResponsesFlow))),
            attachmentEncoder()
        )
        val responsesSession = openAIResponsesAdapter.openSession(turns(), platform(ClientType.OPENAI))
        try {
            responsesSession.streamRound(emptyList(), emptyList()).toList()
            fail("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled responses", e.message)
        }

        val cancellingAnthropicFlow = flow<MessageResponseChunk> {
            emit(ContentDeltaResponseChunk(0, ContentBlock(type = ContentBlockType.DELTA, text = "chunk")))
            throw CancellationException("cancelled anthropic")
        }
        val anthropicAdapter = AnthropicMessagesAdapter(
            FakeAnthropicAPI(ArrayDeque(listOf(cancellingAnthropicFlow))),
            attachmentEncoder()
        )
        val anthropicSession = anthropicAdapter.openSession(turns(), platform(ClientType.ANTHROPIC))
        try {
            anthropicSession.streamRound(emptyList(), emptyList()).toList()
            fail("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled anthropic", e.message)
        }

        val cancellingGeminiFlow = flow<GenerateContentResponse> {
            emit(GenerateContentResponse(candidates = listOf(Candidate(content = Content(role = GoogleRole.MODEL, parts = listOf(Part.text("chunk")))))))
            throw CancellationException("cancelled gemini")
        }
        val geminiAdapter = GeminiAdapter(
            FakeGoogleAPI(ArrayDeque(listOf(cancellingGeminiFlow))),
            attachmentEncoder()
        )
        val geminiSession = geminiAdapter.openSession(turns(), platform(ClientType.GOOGLE))
        try {
            geminiSession.streamRound(emptyList(), emptyList()).toList()
            fail("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("cancelled gemini", e.message)
        }
    }

    @Test
    fun `groq forwards usage from either documented stream envelope`() = runBlocking {
        for (fixture in listOf(
            """{"choices":[],"x_groq":{"usage":{"prompt_tokens":10,"completion_tokens":7,"total_tokens":17}}}""",
            """{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":7,"total_tokens":17}}"""
        )) {
            val chunk = NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(fixture)
            val groq = FakeGroqAPI(ArrayDeque(listOf(flowOf(chunk))))
            val events = OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder())
                .openSession(turns(), platform(ClientType.GROQ))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(ProviderEvent.Usage(10, 7, 17, phase = ProviderUsagePhase.INTERIM), events.filterIsInstance<ProviderEvent.Usage>().single())
            assertFalse(events.contains(ProviderEvent.Completed))
            assertFalse(events.filterIsInstance<ProviderEvent.Failed>().single().transportComplete)

            val terminal = NetworkClient.json.decodeFromString<GroqChatCompletionChunk>(
                fixture.replace("\"choices\":[]", """"choices":[{"index":0,"delta":{"content":"Finished"},"finish_reason":"stop"}]""")
            )
            val completeGroq = FakeGroqAPI(ArrayDeque(listOf(flowOf(terminal))))
            val completeEvents = OpenAICompatibleAdapter(FakeOpenAIAPI(), completeGroq, attachmentEncoder())
                .openSession(turns(), platform(ClientType.GROQ))
                .streamRound(emptyList(), emptyList()).toList()
            assertEquals(ProviderEvent.Usage(10, 7, 17, phase = ProviderUsagePhase.FINAL), completeEvents.filterIsInstance<ProviderEvent.Usage>().single { it.totalTokens != null })
            assertTrue(completeEvents.contains(ProviderEvent.Completed))
            assertFalse(completeEvents.any { it is ProviderEvent.Failed })
        }
    }

    @Test
    fun `delegation constraints serialize bounded output and report the effective cap for every remote provider`() = runBlocking {
        for (cap in listOf(128, 256, 512)) {
            val constraints = RequestConstraints(maxOutputTokens = cap, allowTools = false, allowReasoning = false)

            val openai = FakeOpenAIAPI(responseRounds = ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
            val openaiEvents = OpenAIResponsesAdapter(openai, attachmentEncoder())
                .openSession(turns(), platform(ClientType.OPENAI).copy(disableAllTools = true, maxTokens = 8192), constraints)
                .streamRound(emptyList(), emptyList())
                .toList()
            assertEquals(cap.toString(), requestJson(openai.responseRequests.single())["max_output_tokens"]?.jsonPrimitive?.content)
            assertEquals(cap, openaiEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single().effectiveOutputTokens)
            assertTrue(openai.responseRequests.single().tools.isNullOrEmpty())

            for (type in listOf(ClientType.NVIDIA, ClientType.OLLAMA, ClientType.LLAMA, ClientType.CUSTOM, ClientType.OPENROUTER)) {
                val api = FakeOpenAIAPI(chatRounds = ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
                val events = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder())
                    .openSession(turns(), platform(type).copy(disableAllTools = true, maxTokens = 8192), constraints)
                    .streamRound(emptyList(), emptyList())
                    .toList()
                val request = requestJson(api.chatRequests.single())
                assertEquals(cap.toString(), request["max_tokens"]?.jsonPrimitive?.content)
                assertEquals(cap, events.filterIsInstance<ProviderEvent.RequestConfigured>().single().effectiveOutputTokens)
                if (type == ClientType.LLAMA) {
                    assertEquals(cap.toString(), api.configs.single().extraHeaders["X-Gateway-Intermediate-Max-Tokens"])
                    assertEquals(null, api.configs.single().extraHeaders["X-Gateway-Reasoning-Effort"])
                    assertEquals(null, request["reasoning_effort"])
                    assertEquals(null, request["chat_template_kwargs"])
                    assertFalse(api.configs.single().allowReasoning)
                    assertEquals("true", api.configs.single().extraHeaders["X-Gateway-Delegated-Worker"])
                }
                assertEquals("none", request["tool_choice"]?.jsonPrimitive?.content)
                assertTrue(api.chatRequests.single().tools.isNullOrEmpty())
            }

            val groq = FakeGroqAPI(ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
            val groqEvents = OpenAICompatibleAdapter(FakeOpenAIAPI(), groq, attachmentEncoder())
                .openSession(turns(), platform(ClientType.GROQ).copy(disableAllTools = true, maxTokens = 8192), constraints)
                .streamRound(emptyList(), emptyList())
                .toList()
            assertEquals(cap.toString(), requestJson(groq.requests.single())["max_completion_tokens"]?.jsonPrimitive?.content)
            assertEquals(cap, groqEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single().effectiveOutputTokens)

            val anthropic = FakeAnthropicAPI(ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
            val anthropicEvents = AnthropicMessagesAdapter(anthropic, attachmentEncoder())
                .openSession(turns(), platform(ClientType.ANTHROPIC).copy(disableAllTools = true, reasoning = true, maxTokens = 8192), constraints)
                .streamRound(emptyList(), emptyList())
                .toList()
            assertEquals(cap.toString(), requestJson(anthropic.requests.single())["max_tokens"]?.jsonPrimitive?.content)
            assertEquals(cap, anthropicEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single().effectiveOutputTokens)
            assertTrue(anthropic.requests.single().tools.isNullOrEmpty())

            val google = FakeGoogleAPI(ArrayDeque(listOf(kotlinx.coroutines.flow.emptyFlow())))
            val googleEvents = GeminiAdapter(google, attachmentEncoder())
                .openSession(turns(), platform(ClientType.GOOGLE).copy(disableAllTools = true, reasoning = true, maxTokens = 8192), constraints)
                .streamRound(emptyList(), emptyList())
                .toList()
            assertEquals(cap.toString(), requestJson(google.requests.single())["generationConfig"]?.jsonObject?.get("maxOutputTokens")?.jsonPrimitive?.content)
            assertEquals(cap, googleEvents.filterIsInstance<ProviderEvent.RequestConfigured>().single().effectiveOutputTokens)
            assertTrue(google.requests.single().tools.isNullOrEmpty())
        }
    }

    @Test fun everyActiveTextOnlyFreeProviderCanSearchReadAndCrawlThroughAgentRunner() = runBlocking {
        val providers = dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.active.filter {
            dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.model(it, it.model)?.tools != true
        }
        assertTrue(providers.isNotEmpty())
        for (provider in providers) {
            val names = listOf("web_search", "read_url", "crawler")
            val outputs = names.map { name ->
                """{"type":"tool_call","name":"$name","arguments":{}}"""
            } + "Source-backed final answer."
            val api = FakeOpenAIAPI(
                chatRounds = ArrayDeque(
                    outputs.map { text ->
                        flowOf(ChatCompletionChunk(choices = listOf(Choice(delta = Delta(content = text), finishReason = "stop"))))
                    }
                )
            )
            val tools = names.map { RecordingAgentTool(definition.copy(name = it)) }
            val session = OpenAICompatibleAdapter(api, FakeGroqAPI(), attachmentEncoder()).openSession(
                turns(),
                platform(ClientType.FREE).copy(apiUrl = provider.apiUrl, model = provider.model)
            )
            val events = AgentRunner().run(session, tools).toList()
            assertEquals(provider.name, names, events.filterIsInstance<AgentRunEvent.ToolFinished>().map { it.call.name })
            assertEquals(provider.name, "Source-backed final answer.", events.providerText())
            assertEquals(4, api.chatRequests.size)
            assertTrue(api.chatRequests.all { it.tools.isNullOrEmpty() })
            assertTrue(requestJson(api.chatRequests.first()).toString().contains("Authorized app tools"))
            assertFalse(requestJson(api.chatRequests.first()).toString().contains("No tools are available for this request"))
            assertTrue(requestJson(api.chatRequests.last()).toString().contains("sunny"))
            assertFalse(api.chatRequests.any { request -> request.messages.any { it.toolCalls != null || it.toolCallId != null } })
        }
    }

    private fun turns() = listOf(
        ConversationTurn(
            userMessage = MessageV2(content = "hello", platformType = null),
            assistantMessage = null,
            isCurrentTurn = true
        )
    )

    private inline fun <reified T> requestJson(value: T) = NetworkClient.json
        .parseToJsonElement(NetworkClient.json.encodeToString(value))
        .jsonObject

    private fun platform(type: ClientType) = PlatformV2(
        uid = "profile",
        name = "Provider",
        compatibleType = type,
        apiUrl = "https://provider.example/v1",
        token = "secret",
        model = "model-test"
    )

    private fun attachmentEncoder() = object : ProviderAttachmentEncoder(ContextWrapper(null)) {
        override fun gatewayPerformanceHeaders(): Map<String, String> = emptyMap()
    }

    private fun List<AgentRunEvent>.providerText(): String = mapNotNull { event ->
        ((event as? AgentRunEvent.Provider)?.event as? ProviderEvent.TextDelta)?.text
    }.joinToString("")

    private class RecordingAgentTool(
        override val definition: AgentToolDefinition
    ) : AgentTool {
        var arguments: JsonObject? = null

        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            this.arguments = arguments
            return AgentToolResult(
                callId = callId,
                content = ToolResultContent.Text("sunny"),
                isError = false
            )
        }
    }

    private class FakeOpenAIAPI(
        private val chatRounds: ArrayDeque<Flow<ChatCompletionChunk>> = ArrayDeque(),
        private val responseRounds: ArrayDeque<Flow<ResponsesStreamEvent>> = ArrayDeque()
    ) : OpenAIAPI {
        val chatRequests = mutableListOf<ChatCompletionRequest>()
        val responseRequests = mutableListOf<ResponsesRequest>()
        val configs = mutableListOf<ProviderRequestConfig>()

        override fun streamChatCompletion(
            request: ChatCompletionRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<ChatCompletionChunk> {
            chatRequests += request
            configs += config
            return chatRounds.removeFirst()
        }

        override fun streamResponses(
            request: ResponsesRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<ResponsesStreamEvent> {
            responseRequests += request
            configs += config
            return responseRounds.removeFirst()
        }

        override suspend fun uploadFile(
            filePath: String,
            fileName: String,
            mimeType: String,
            config: ProviderRequestConfig
        ) = UploadedProviderFile("file", mimeType)

        override suspend fun isFileAvailable(fileId: String, config: ProviderRequestConfig) = false
    }

    private class FakeGroqAPI(
        private val rounds: ArrayDeque<Flow<GroqChatCompletionChunk>> = ArrayDeque()
    ) : GroqAPI {
        val requests = mutableListOf<GroqChatCompletionRequest>()
        val configs = mutableListOf<ProviderRequestConfig>()

        override fun streamChatCompletion(
            request: GroqChatCompletionRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<GroqChatCompletionChunk> {
            requests += request
            configs += config
            return rounds.removeFirst()
        }
    }

    private class FakeAnthropicAPI(
        private val rounds: ArrayDeque<Flow<MessageResponseChunk>>
    ) : AnthropicAPI {
        val requests = mutableListOf<dev.chungjungsoo.gptmobile.data.dto.anthropic.request.MessageRequest>()
        val configs = mutableListOf<ProviderRequestConfig>()

        override fun streamChatMessage(
            messageRequest: dev.chungjungsoo.gptmobile.data.dto.anthropic.request.MessageRequest,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<MessageResponseChunk> {
            requests += messageRequest
            configs += config
            return rounds.removeFirst()
        }

        override suspend fun uploadFile(
            filePath: String,
            fileName: String,
            mimeType: String,
            config: ProviderRequestConfig
        ) = UploadedProviderFile("file", mimeType)

        override suspend fun isFileAvailable(fileId: String, config: ProviderRequestConfig) = false
    }

    private class FakeGoogleAPI(
        private val rounds: ArrayDeque<Flow<GenerateContentResponse>>
    ) : GoogleAPI {
        val requests = mutableListOf<GenerateContentRequest>()
        val configs = mutableListOf<ProviderRequestConfig>()

        override fun streamGenerateContent(
            request: GenerateContentRequest,
            model: String,
            timeoutSeconds: Int,
            config: ProviderRequestConfig
        ): Flow<GenerateContentResponse> {
            requests += request
            configs += config
            return rounds.removeFirst()
        }

        override suspend fun uploadFile(
            filePath: String,
            fileName: String,
            mimeType: String,
            config: ProviderRequestConfig
        ) = UploadedProviderFile("file", mimeType)

        override suspend fun isFileAvailable(fileName: String, config: ProviderRequestConfig) = false
    }
}
