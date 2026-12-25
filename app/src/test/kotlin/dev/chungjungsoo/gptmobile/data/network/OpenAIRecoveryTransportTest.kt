package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.provider.OpenAICompatibleAdapter
import dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesEventAssembler
import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAttachmentEncoder
import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ReasoningConfig
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCompletedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent
import dev.chungjungsoo.gptmobile.data.model.ClientType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeStringUtf8
import io.mockk.every
import io.mockk.mockk
import java.net.UnknownHostException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OpenAIRecoveryTransportTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun customCapRepairPreservesAnAdmittedLimitThatStillFits() = runBlocking {
        val (first, changed) = repairedCustomCaps(768)
        assertEquals(768, first)
        assertEquals(first, changed)
    }

    @Test fun customCapRepairRechecksAdmissionAndOnlyChangesTheRejectedField() = runBlocking {
        val (first, changed) = repairedCustomCaps(4096)
        assertTrue(first in 1..2048)
        // The longer field name consumes a few more prompt tokens at a tight ceiling.
        assertTrue(changed in 1 until first)
    }

    private suspend fun repairedCustomCaps(requested: Int): Pair<Int, Int> {
        val attempts = mutableListOf<kotlinx.serialization.json.JsonObject>()
        val rejected = """{"error":{"message":"Unsupported parameter: 'max_tokens'. Use 'max_completion_tokens' instead.","type":"invalid_request_error","param":"max_tokens","code":"unsupported_parameter"}}"""
        withApi(
            MockEngine { wire ->
                attempts += kotlinx.serialization.json.Json.parseToJsonElement((wire.body as TextContent).text).jsonObject
                respond(rejected, HttpStatusCode.BadRequest)
            }
        ) { api ->
            val result = api.streamChatCompletion(request.copy(maxTokens = requested), 30, config.copy(providerType = "CUSTOM", contextCeiling = 2048, queuePersistent = true, gatewayConversationKey = "local-only")).toList()
            assertEquals("unsupported_parameter", result.last().error?.code)
        }
        assertEquals(2, attempts.size)
        val first = attempts.first()
        val changed = attempts.last()
        assertEquals(first - "max_tokens", changed - "max_completion_tokens")
        return first.getValue("max_tokens").jsonPrimitive.content.toInt() to changed.getValue("max_completion_tokens").jsonPrimitive.content.toInt()
    }

    @Test fun customOutputRepairRequiresAnExplicitUnboundRejectionAndNeverReplaysGatewayWork() = runBlocking {
        val rejected = """{"error":{"message":"Use 'max_completion_tokens' instead.","type":"invalid_request_error","param":"max_tokens","code":"unsupported_parameter"}}"""
        val direct = config.copy(providerType = "CUSTOM")
        for ((route, body) in listOf(
            direct to """{"error":{"message":"Bad Request"}}""",
            direct to rejected.replace("max_tokens", "tools"),
            direct to rejected.replace("unsupported_parameter", "invalid_value"),
            direct to rejected.replaceFirst("{", """{"job_id":"pending","""),
            direct.copy(gatewayConversationId = "stored") to rejected,
            direct.copy(extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "true")) to rejected,
            config.copy(providerType = "OPENROUTER") to rejected
        )) {
            var attempts = 0
            withApi(
                MockEngine {
                    attempts++
                    respond(body, HttpStatusCode.BadRequest)
                }
            ) { api ->
                val result = api.streamChatCompletion(request.copy(maxTokens = 768), 30, route).toList()
                assertEquals(1, attempts)
                assertTrue(result.last().error != null)
                if ("Bad Request" in body) assertTrue(result.last().error!!.message.contains("custom endpoint"))
            }
        }
    }

    @Test fun retiredNvidiaEndpointRequiresAConfigurationChangeWithoutCredentialRetry() = runBlocking {
        var attempts = 0
        withApi(
            MockEngine {
                attempts++
                respond("""{"error":{"message":"Gone"}}""", HttpStatusCode.Gone)
            }
        ) { api ->
            val result = api.streamChatCompletion(request.copy(maxTokens = 768), 30, config.copy(providerType = "NVIDIA")).toList()
            val failure = requireNotNull(result.last().error)
            assertEquals(1, attempts)
            assertEquals(false, failure.retryable)
            assertTrue(failure.message.contains("NVIDIA"))
            assertTrue(failure.message.contains("HTTP 410"))
            assertEquals("RETRY_AFTER_CONFIGURATION_CHANGE", failure.failureDetails?.get("recovery_action")?.jsonPrimitive?.content)
        }
    }

    @Test fun firstStreamFrameWithOutputUsageAndAnUnclassifiedTransientErrorRetainsThePayload() = runBlocking {
        var attempts = 0
        withApi(
            MockEngine {
                attempts++
                respond(
                    """data: {"choices":[{"delta":{"content":"Retained text"}}],"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18},"error":{"message":"connection closed","retryable":true}}

                    """.trimIndent(),
                    headers = headersOf(HttpHeaders.ContentType, "text/event-stream")
                )
            }
        ) { api ->
            val result = api.streamChatCompletion(request, 30, config.copy(providerType = "OPENROUTER")).toList()
            val failed = result.single { it.error != null }
            assertEquals(1, attempts)
            assertEquals("Retained text", failed.choices?.single()?.effectiveDelta?.content)
            assertEquals(7, failed.usage?.completionTokens)
            assertEquals(false, failed.error?.retryable)
            assertFalse(result.any { it.streamFinished })
        }
    }

    @Test fun failed429EndsBothActualAdaptersWithoutReadingAHeldOpenOrFailingTail() = runBlocking {
        for (responses in listOf(false, true)) {
            for (failTail in listOf(false, true)) {
                val failureObserved = java.util.concurrent.atomic.AtomicBoolean(false)
                val lateReads = java.util.concurrent.atomic.AtomicInteger(0)
                val stream = ByteChannel(autoFlush = true)
                val responseBody = object : ByteReadChannel by stream {
                    override suspend fun awaitContent(min: Int): Boolean {
                        if (failureObserved.get()) {
                            lateReads.incrementAndGet()
                            if (failTail) throw java.io.IOException("Fixture tail failed after the original rejection")
                        }
                        return stream.awaitContent(min)
                    }
                }
                val body = if (responses) {
                    """data: {"type":"response.failed","response":{"id":"failed_held","status":"failed","usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18},"error":{"code":"429","message":"Provider capacity"}}}"""
                } else {
                    """data: {"id":"failed_held","usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18},"error":{"code":429,"message":"Provider capacity"}}"""
                }
                stream.writeStringUtf8("$body\n\n")
                var attempts = 0
                val selected = PlatformV2(uid = "held-$responses-$failTail", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://held-$responses-$failTail.$fixtureHost/v1/", model = "fixture", timeout = 30)
                try {
                    withApi(
                        MockEngine {
                            attempts++
                            respond(responseBody, headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
                        }
                    ) { api ->
                        val observingApi = object : OpenAIAPI by api {
                            override fun streamChatCompletion(request: ChatCompletionRequest, timeoutSeconds: Int, config: ProviderRequestConfig) =
                                api.streamChatCompletion(request, timeoutSeconds, config).onEach { if (it.error?.code == "429") failureObserved.set(true) }

                            override fun streamResponses(request: ResponsesRequest, timeoutSeconds: Int, config: ProviderRequestConfig) =
                                api.streamResponses(request, timeoutSeconds, config).onEach { if (it is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent && it.code == "429") failureObserved.set(true) }
                        }
                        withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                            val session = if (responses) {
                                dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(observingApi, transportEncoder()).openSession(transportTurns(), selected)
                            } else {
                                OpenAICompatibleAdapter(observingApi, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                            }
                            val events = kotlinx.coroutines.withTimeout(3_000) { session.streamRound(emptyList(), emptyList()).toList() }
                            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                            val decision = requireNotNull(failure.providerLimit)
                            assertEquals(1, attempts)
                            assertEquals(0, lateReads.get())
                            assertTrue(failureObserved.get())
                            assertEquals("429", failure.errorCode)
                            assertFalse(decision.knownNotAccepted)
                            assertTrue(decision.checkpointContinuationAllowed)
                            assertFalse(decision.mayWait)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive("failed_held"), failure.failureDetails?.get("provider_response_id"))
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("generation_completed"))
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                            assertTrue(events.filterIsInstance<ProviderEvent.Usage>().any { it.inputTokens == 11 && it.outputTokens == 7 })
                            assertFalse(events.any { it is ProviderEvent.Completed })
                        }
                    }
                } finally {
                    stream.cancel(kotlinx.coroutines.CancellationException("Fixture cleanup"))
                }
            }
        }
    }

    @Test fun sameFrame429RetainsAcceptedOutputAndUsageBeforeCheckpointOnlyAdapterHandoff() = runBlocking {
        for (payload in listOf("text", "tools", "usage")) {
            var attempts = 0
            val selected = PlatformV2(uid = "frame-$payload", name = "Fixture", compatibleType = ClientType.OPENROUTER, apiUrl = "https://frame-$payload.$fixtureHost/v1/", model = "fixture", timeout = 30)
            val choices = when (payload) {
                "text" -> """, "choices":[{"delta":{"content":"Retained same-frame answer"}}]"""
                "tools" -> """, "choices":[{"delta":{"tool_calls":[{"index":0,"id":"uncommitted","type":"function","function":{"name":"mutate","arguments":"{}"}}]},"finish_reason":"tool_calls"}]"""
                else -> ""
            }
            withApi(
                MockEngine {
                    attempts++
                    respond(
                        """data: {"id":"generation_same_frame","usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18},"error":{"code":429,"message":"Provider capacity"}$choices}

                        """.trimIndent(),
                        headers = headersOf(HttpHeaders.ContentType, "text/event-stream")
                    )
                }
            ) { api ->
                withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                    val events = OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder())
                        .openSession(transportTurns(), selected, RequestConstraints(lockSelectedRoute = true, queuePersistent = true, gatewayConversationKey = "saved-chat"))
                        .streamRound(emptyList(), emptyList()).toList()
                    val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                    val limit = requireNotNull(failure.providerLimit)
                    assertEquals(1, attempts)
                    assertEquals("429", failure.errorCode)
                    assertFalse(limit.knownNotAccepted)
                    assertTrue(limit.checkpointContinuationAllowed)
                    assertFalse(limit.mayWait)
                    assertEquals(if (payload == "text") "Retained same-frame answer" else "", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
                    assertTrue(events.filterIsInstance<ProviderEvent.Usage>().any { it.inputTokens == 11 && it.outputTokens == 7 })
                    assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("generation_completed"))
                }
            }
        }
    }

    @Test fun sameFrameGatewayActivityAnd429KeepReconciliationAndNeverOfferAProviderWait() = runBlocking {
        var attempts = 0
        val selected = PlatformV2(uid = "gateway-frame", name = "Fixture", compatibleType = ClientType.CUSTOM, apiUrl = "https://gateway-frame.$fixtureHost/v1/", model = "fixture", timeout = 30)
        withApi(
            MockEngine {
                attempts++
                respond(
                    """data: {"gateway_progress":{"event":"tool_started"},"choices":[{"delta":{"content":"Saved gateway finding"}}],"usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18},"error":{"code":429,"message":"Provider capacity"}}

                    """.trimIndent(),
                    headers = headersOf(HttpHeaders.ContentType, "text/event-stream")
                )
            }
        ) { api ->
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val events = OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                    .streamRound(emptyList(), emptyList()).toList()
                val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                assertEquals(1, attempts)
                assertEquals("GATEWAY_OUTCOME_UNKNOWN", failure.errorCode)
                assertNull(failure.providerLimit)
                assertEquals(kotlinx.serialization.json.JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive("REMOTE_OUTCOME_UNKNOWN"), failure.failureDetails?.get("provider_wait_no_wait_reason"))
                assertTrue(events.filterIsInstance<ProviderEvent.Usage>().any { it.inputTokens == 11 && it.outputTokens == 7 })
                assertEquals("Saved gateway finding", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
                assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
            }
        }
    }

    @Test fun responsesFailed429RetainsItsReportedUsageAndIdentityThroughTheActualAdapter() = runBlocking {
        var attempts = 0
        val selected = PlatformV2(uid = "failed-response", name = "Fixture", compatibleType = ClientType.OPENAI, apiUrl = "https://failed-response.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
        withApi(
            MockEngine {
                attempts++
                respond(
                    """data: {"type":"response.failed","response":{"id":"resp_failed_usage","status":"failed","usage":{"input_tokens":11,"output_tokens":7,"total_tokens":18},"error":{"code":"429","message":"Provider capacity"}}}

                    """.trimIndent(),
                    headers = headersOf(HttpHeaders.ContentType, "text/event-stream")
                )
            }
        ) { api ->
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val events = dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                    .streamRound(emptyList(), emptyList()).toList()
                val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                val limit = requireNotNull(failure.providerLimit)
                assertEquals(1, attempts)
                assertFalse(limit.knownNotAccepted)
                assertTrue(limit.checkpointContinuationAllowed)
                assertFalse(limit.mayWait)
                assertTrue(events.filterIsInstance<ProviderEvent.Usage>().any { it.inputTokens == 11 && it.outputTokens == 7 })
                assertEquals(kotlinx.serialization.json.JsonPrimitive("resp_failed_usage"), failure.failureDetails?.get("provider_response_id"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive("response.failed"), failure.failureDetails?.get("stream_event_type"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                assertFalse(events.any { it is ProviderEvent.Completed })
            }
        }
    }

    @Test fun typed402CannotRotateEitherActualAdapterToAnotherConfiguredCredential() = runBlocking {
        for (responses in listOf(false, true)) {
            for (source in listOf("openrouter_credits", "openrouter_key_limit", "openrouter_in_flight_budget")) {
                var attempts = 0
                val selected = PlatformV2(uid = "billing-$responses-$source", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://billing-keys-$responses-$source.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                withApi(
                    MockEngine {
                        attempts++
                        respond("""{"error":{"code":402,"message":"Insufficient credits","metadata":{"limit_source":"$source"}}}""", HttpStatusCode.PaymentRequired, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("12")))
                    }
                ) { api ->
                    val session = if (responses) {
                        dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                    } else {
                        OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                    }
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                    assertEquals(1, attempts)
                    assertEquals("BILLING_UNAVAILABLE", failure.errorCode)
                    assertNull(failure.providerLimit)
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("retryable"))
                    assertFalse(events.any { it is ProviderEvent.Completed })
                }
            }
        }
    }

    @Test fun repeatedCollectionOwnsFreshOutputAndDispatchStateForBothProviderApis() = runTest {
        for (responses in listOf(false, true)) {
            var calls = 0
            val selected = config.copy(apiUrl = "https://cold-stream-$responses.$fixtureHost/v1/", profileUid = "saved")
            withApi(
                MockEngine {
                    calls++
                    if (calls == 1) {
                        val body = if (responses) {
                            "data: {\"type\":\"response.output_text.delta\",\"item_id\":\"text\",\"output_index\":0,\"content_index\":0,\"delta\":\"First answer\"}\n\ndata: {\"type\":\"response.completed\",\"response\":{\"id\":\"first\",\"status\":\"completed\"}}\n\n"
                        } else {
                            "data: {\"choices\":[{\"delta\":{\"content\":\"First answer\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                        }
                        respond(body, headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
                    } else {
                        respond("""{"error":{"code":429,"message":"Provider capacity"}}""", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "600"))
                    }
                }
            ) { api ->
                withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                    val decision = if (responses) {
                        val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                        val flow = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected)
                        assertEquals(1, flow.toList().filterIsInstance<ResponseCompletedEvent>().size)
                        flow.toList().filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single().providerLimit
                    } else {
                        val flow = api.streamChatCompletion(request, 5, selected)
                        val first = flow.toList()
                        assertTrue(first.none { it.error != null })
                        assertEquals("First answer", first.flatMap { it.choices.orEmpty() }.single().effectiveDelta.content)
                        flow.toList().mapNotNull { it.error }.single().providerLimit
                    }
                    assertEquals(2, calls)
                    assertTrue(requireNotNull(decision).knownNotAccepted)
                    assertTrue(decision.mayWait)
                }
            }
        }
    }

    @Test fun httpGoneRetainsObservedCategoryAndPayloadContractWithoutGuessingModelReplacement() = runTest {
        var requests = 0
        withApi(
            MockEngine {
                requests++
                respond(
                    """{"error":{"type":"endpoint_gone","message":"private endpoint detail","param":"model"}}""",
                    HttpStatusCode.Gone,
                    headersOf(HttpHeaders.ContentType, "application/json")
                )
            }
        ) { api ->
            val error = api.streamChatCompletion(request, 5, config).toList().mapNotNull { it.error }.single()
            assertEquals(1, requests)
            assertEquals("410", error.code)
            val details = requireNotNull(error.failureDetails)
            assertEquals(kotlinx.serialization.json.JsonPrimitive("model_invocation"), details["failed_stage"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(410), details["http_status"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("GONE"), details["provider_rejection_category"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("CHAT_COMPLETIONS"), details["payload_contract"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive("model"), details["provider_parameter"])
            assertTrue(details.containsKey("provider_error_type_hash"))
            assertFalse(details.toString().contains("private endpoint detail"))
        }
    }

    @Test fun secondBackendRejectionRetainsPriorAttemptsWithoutReplayOrNestedCauseReclassification() = runTest {
        for (stream in listOf(false, true)) {
            for (status in listOf(429, 503)) {
                for (measured in listOf(false, true)) {
                    var requests = 0
                    val usage = if (measured) """, "usage_origin":"PROVIDER_REPORTED","usage_estimated":false,"completed_attempts":1,"failed_attempt":2,"failed_attempt_usage_available":false,"attempt_usage":[{"prompt_tokens":12,"completion_tokens":7,"total_tokens":19}]""" else ""
                    val body = """{"error":{"code":"$status","message":"Backend unavailable","gateway_recovery":{"schema_version":1,"attempt_receipts":[{"attempt":1,"output_allowance":50,"finish_reason":"LENGTH","visible_output_bytes":0,"reasoning_output_bytes":11,"terminal_error_code":"empty_completion","terminal_status_code":200,"backend_response_observed":true,"status":"COMPLETED"},{"attempt":2,"output_allowance":43,"finish_reason":"UNKNOWN","visible_output_bytes":null,"reasoning_output_bytes":null,"terminal_error_code":"backend_http_error","terminal_status_code":$status,"backend_response_observed":true,"status":"FAILED"}]$usage}}}"""
                    withApi(
                        MockEngine {
                            requests++
                            respond(if (stream) "data: $body\n\n" else body, if (stream) HttpStatusCode.OK else HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, if (stream) "text/event-stream" else "application/json"))
                        }
                    ) { api ->
                        withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                            val error = api.streamChatCompletion(request, 5, config).toList().mapNotNull { it.error }.single()
                            assertEquals(1, requests)
                            assertEquals(if (stream && status == 503) "PROVIDER_UNAVAILABLE" else status.toString(), error.code)
                            assertEquals(false, error.retryable)
                            assertFalse(error.providerLimit?.knownNotAccepted == true)
                            val details = requireNotNull(error.failureDetails)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(if (stream) 200 else status), details["http_status"])
                            if (stream) {
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(if (status == 429) "RATE_LIMIT" else "UNAVAILABLE"), details["provider_failure_kind"])
                                if (status == 503) assertEquals(kotlinx.serialization.json.JsonPrimitive("503"), details["upstream_error_code"])
                            }
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                            assertFalse(details.containsKey("cause_types"))
                            val recovery = details.getValue("gateway_recovery").jsonObject
                            val receipts = recovery.getValue("attempt_receipts") as kotlinx.serialization.json.JsonArray
                            assertEquals(2, receipts.size)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(11), receipts.first().jsonObject["reasoning_output_bytes"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(status), receipts.last().jsonObject["terminal_status_code"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive("backend_http_error"), receipts.last().jsonObject["terminal_error_code"])
                            val known = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryUsage.from(details)
                            assertEquals(if (measured) 7 else null, known?.outputTokens)
                            assertFalse(known?.outputComplete == true)
                        }
                    }
                }
            }
        }
    }

    @Test fun responsesHttp429RetainsEarlierBackendAttemptsWithoutReplayOrCredentialRotation() = runBlocking {
        for (measured in listOf(false, true)) {
            val credentials = mutableListOf<String?>()
            val selected = PlatformV2(uid = "responses-retained-$measured-$fixtureHost", name = "Fixture", compatibleType = ClientType.OPENAI, apiUrl = "https://responses-retained-$measured.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
            val usage = if (measured) """, "usage_origin":"PROVIDER_REPORTED","usage_estimated":false,"completed_attempts":1,"failed_attempt":2,"failed_attempt_usage_available":false,"attempt_usage":[{"prompt_tokens":12,"completion_tokens":7,"total_tokens":19}]""" else ""
            val body = """{"error":{"code":"429","message":"Rate limit exceeded","gateway_recovery":{"schema_version":1,"attempt_receipts":[{"attempt":1,"output_allowance":50,"finish_reason":"LENGTH","visible_output_bytes":0,"reasoning_output_bytes":11,"terminal_error_code":"empty_completion","terminal_status_code":200,"backend_response_observed":true,"status":"COMPLETED"},{"attempt":2,"output_allowance":43,"finish_reason":"UNKNOWN","visible_output_bytes":null,"reasoning_output_bytes":null,"terminal_error_code":"backend_http_error","terminal_status_code":429,"backend_response_observed":true,"status":"FAILED"}]$usage}}}"""
            val expectedRecovery = NetworkClient.json.parseToJsonElement(body).jsonObject.getValue("error").jsonObject.getValue("gateway_recovery")
            withApi(
                MockEngine { outgoing ->
                    credentials += outgoing.headers[HttpHeaders.Authorization]
                    assertEquals("/v1/responses", outgoing.url.encodedPath)
                    assertFalse(NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject.containsKey("gateway"))
                    respond(body, HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("600")))
                }
            ) { api ->
                withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                    val events = dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder())
                        .openSession(transportTurns(), selected).streamRound(emptyList(), emptyList()).toList()
                    val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                    assertEquals(listOf("Bearer one"), credentials)
                    assertEquals("429", failure.errorCode)
                    assertNull(failure.providerLimit)
                    assertFalse(failure.transportComplete)
                    assertFalse(events.any { it is ProviderEvent.Completed })
                    val timingUsage = events.filterIsInstance<ProviderEvent.Usage>().single()
                    assertEquals(dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INITIAL, timingUsage.phase)
                    assertEquals(429, timingUsage.providerResponseTiming?.httpStatus)
                    assertNull(timingUsage.inputTokens)
                    assertNull(timingUsage.outputTokens)
                    assertNull(timingUsage.totalTokens)
                    assertNull(timingUsage.reasoningTokens)
                    assertNull(timingUsage.finishReason)
                    val details = requireNotNull(failure.failureDetails)
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(429), details["http_status"])
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                    assertFalse(details["logical_continuation_allowed"] == kotlinx.serialization.json.JsonPrimitive(true))
                    assertFalse(details["remote_acceptance"] == kotlinx.serialization.json.JsonPrimitive("NO"))
                    assertFalse(details["generation_completed"] == kotlinx.serialization.json.JsonPrimitive(true))
                    assertFalse(details.containsKey("cause_types"))
                    assertEquals(expectedRecovery, details["gateway_recovery"])
                    val retained = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.fromDetails(details)
                    assertTrue(dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.observedBackendExecution(retained))
                    val known = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryUsage.from(details)
                    assertEquals(if (measured) 12 else null, known?.inputTokens)
                    assertEquals(if (measured) 7 else null, known?.outputTokens)
                    assertFalse(known?.inputComplete == true)
                    assertFalse(known?.outputComplete == true)
                    if (!measured) assertNull(known)
                }
            }
        }
    }

    @org.junit.Before fun resetConnectivity() = LocalServiceHealth.networkChanged()

    @org.junit.After fun clearConnectivity() = LocalServiceHealth.networkChanged()

    // Gateway identity survives network epochs; independent mock routes must not inherit it.
    private val fixtureHost = "recovery-${java.util.UUID.randomUUID()}.fixture.invalid"
    private val config = ProviderRequestConfig("https://$fixtureHost/v1/", null)
    private val request = ChatCompletionRequest(model = "fixture", messages = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatMessage(role = dev.chungjungsoo.gptmobile.data.dto.openai.common.Role.USER, content = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.common.TextContent("Transport fixture request.")))))

    @Test fun knownDeviceOutageRetainsTypedPrecheckEvidenceWithoutProviderDispatch() = runTest {
        DeviceNetworkDiagnostics.episodes.networkChanged("test-disconnected", "DISCONNECTED")
        var calls = 0
        try {
            for (knownGateway in listOf(false, true)) {
                val selected = config.copy(apiUrl = "https://outage-$knownGateway.$fixtureHost/v1/")
                if (knownGateway) dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics.observeInstance(selected, "a".repeat(32))
                withApi(
                    MockEngine {
                        calls++
                        error("No request should be sent")
                    }
                ) { api ->
                    val error = requireNotNull(api.streamChatCompletion(request, 5, selected).toList().last().error)
                    assertEquals(0, calls)
                    assertEquals("NETWORK_DISCONNECTED", error.code)
                    val failure = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                    assertEquals(false, failure.dispatched)
                    assertEquals("provider_admission", failure.phase)
                    val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                    val responseError = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                        .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                    val providerFailure = dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesEventAssembler().accept(responseError).single() as dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed
                    val responseFailure = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(providerFailure.message, providerFailure.errorCode, providerFailure.failureDetails)
                    assertEquals(0, calls)
                    assertEquals(false, responseFailure.dispatched)
                    assertEquals("provider_admission", responseFailure.phase)
                }
            }
        } finally {
            DeviceNetworkDiagnostics.episodes.networkChanged(null, "UNKNOWN")
        }
    }

    @Test
    fun `transient DNS failure gets bounded retries before primary handoff fails`() = runTest {
        var attempts = 0
        val engine = MockEngine {
            if (++attempts < 3) throw UnknownHostException("Unable to resolve host openrouter.ai")
            respond("""{"choices":[{"message":{"content":"recovered"}}]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        withApi(engine) { api ->
            val chunks = api.streamChatCompletion(request, 5, config).toList()
            assertEquals(3, attempts)
            assertEquals("recovered", chunks.single { it.choices != null }.choices!!.single().effectiveDelta.content)
            assertEquals(listOf(1, 2), chunks.mapNotNull { it.retryAttempts })
            assertTrue(chunks.filter { it.retryAttempts != null }.all { (it.retryDurationMs ?: -1) >= 0 })
            assertTrue(chunks.none { it.error != null })
        }
    }

    @Test fun responsesCanRecoverFromATransientDnsFailureWithinTheSameOperation() = runTest {
        var attempts = 0
        withApi(
            MockEngine {
                if (++attempts == 1) throw UnknownHostException("Temporary DNS failure")
                respond("data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r\",\"status\":\"completed\"}}\n\n", headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
            }
        ) { api ->
            val input = listOf(ResponseInputMessage("user", ResponseInputContent.text("Transport fixture request.")))
            val events = api.streamResponses(ResponsesRequest(model = "fixture", input = input, maxOutputTokens = 128), 5, config).toList()
            assertEquals(2, attempts)
            assertTrue(events.last() is ResponseCompletedEvent)
        }
    }

    @Test
    fun `permanent DNS outage stops after three attempts`() = runTest {
        var attempts = 0
        withApi(
            MockEngine {
                attempts++
                throw UnknownHostException("Unable to resolve host openrouter.ai")
            }
        ) { api ->
            val chunks = api.streamChatCompletion(request, 5, config).toList()
            assertEquals("DNS_RESOLUTION_FAILED", chunks.last().error?.code)
            assertEquals("dns", chunks.last().error?.failureDetails?.get("failed_stage")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
            assertEquals(1, chunks.count { it.error != null })
            assertEquals(listOf(1, 2), chunks.mapNotNull { it.retryAttempts })
            assertTrue(chunks.none { it.choices != null })
            assertEquals(3, attempts)

            // Exhaustion publishes the host cooldown before another operation can dispatch.
            val blocked = requireNotNull(api.streamChatCompletion(request, 5, config).toList().last().error)
            assertEquals("DNS_RESOLUTION_FAILED", blocked.code)
            assertEquals("provider_admission", blocked.failureDetails?.get("failed_stage")?.jsonPrimitive?.content)
            assertEquals("false", blocked.failureDetails?.get("dispatched")?.jsonPrimitive?.content)
            assertEquals(3, attempts)
        }
    }

    @Test
    fun `partial stream ends as transport error and is never replayed`() = runTest {
        var attempts = 0
        withApi(
            MockEngine {
                attempts++
                respond("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n", headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
            }
        ) { api ->
            val chunks = api.streamChatCompletion(request, 5, config).toList()
            assertEquals(1, attempts)
            assertEquals("CONNECTION_ABORTED", chunks.last().error?.code)
            assertTrue(chunks.last().error?.message.orEmpty().contains("partial response has been retained"))
            assertEquals("partial", chunks.flatMap { it.choices.orEmpty() }.mapNotNull { it.effectiveDelta.content }.joinToString(""))
            assertEquals(false, chunks.last().error?.retryable)
            assertFalse(chunks.any { it.streamFinished })
        }
    }

    @Test fun transientHttp502RecoversInsideTransportBeforeAnAdapterFailure() = runTest {
        var attempts = 0
        withApi(
            MockEngine {
                if (++attempts == 1) {
                    respond("""{"error":{"message":"Temporarily unavailable"}}""", HttpStatusCode.BadGateway, headersOf(HttpHeaders.RetryAfter, "0"))
                } else {
                    respond("""{"choices":[{"message":{"content":"Recovered after HTTP 502"}}]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }
        ) { api ->
            val chunks = api.streamChatCompletion(request, 5, config).toList()
            assertEquals(2, attempts)
            assertEquals("Recovered after HTTP 502", chunks.single { it.choices != null }.choices!!.single().effectiveDelta.content)
            assertEquals(listOf(1), chunks.mapNotNull { it.retryAttempts })
            assertTrue(chunks.none { it.error != null })
        }
    }

    // The real producer uses Dispatchers.IO; keep the adapter deadline on real time too.
    @Test fun ollamaRecoversAfterBoundedHttpAttemptsOnlyWithTheActualProducerReplayGrant() = runBlocking {
        for (status in listOf(HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable, HttpStatusCode.GatewayTimeout)) {
            val profile = PlatformV2(
                uid = "ollama-http-${status.value}",
                name = "Ollama",
                compatibleType = ClientType.OLLAMA,
                apiUrl = "https://ollama-${status.value}.$fixtureHost/v1/",
                model = "selected-model",
                timeout = 30
            )
            val capabilityUrls = mutableListOf<String>()
            val wireUrls = mutableListOf<String>()
            val wireModels = mutableListOf<String>()
            withApi(
                MockEngine { outgoing ->
                    if (outgoing.url.encodedPath == "/v1/gateway/capabilities") {
                        assertEquals(io.ktor.http.HttpMethod.Get, outgoing.method)
                        capabilityUrls += outgoing.url.toString()
                        // Direct Ollama has no gateway capability surface; discovery precedes inference.
                        respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
                    } else {
                        assertEquals(io.ktor.http.HttpMethod.Post, outgoing.method)
                        assertEquals("/v1/chat/completions", outgoing.url.encodedPath)
                        wireUrls += outgoing.url.toString()
                        wireModels += NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject.getValue("model").jsonPrimitive.content
                        check(wireUrls.size <= 4) { "Recovery dispatched more than the three failed attempts and one success" }
                        if (wireUrls.size <= 3) {
                            respond("""{"error":{"message":"Temporarily unavailable"}}""", status, headersOf(HttpHeaders.RetryAfter, "0"))
                        } else {
                            respond("""{"choices":[{"index":0,"message":{"role":"assistant","content":"Recovered after HTTP ${status.value}"},"finish_reason":"stop"}]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                    }
                }
            ) { api ->
                val failures = mutableListOf<ErrorDetail>()
                val configs = mutableListOf<ProviderRequestConfig>()
                val observingApi = object : OpenAIAPI by api {
                    override fun streamChatCompletion(request: ChatCompletionRequest, timeoutSeconds: Int, config: ProviderRequestConfig): Flow<ChatCompletionChunk> {
                        configs += config
                        assertTrue(timeoutSeconds in 1..30)
                        return api.streamChatCompletion(request, timeoutSeconds, config).onEach { chunk -> chunk.error?.let(failures::add) }
                    }
                }
                val encoder = object : ProviderAttachmentEncoder(null as android.content.Context?) {
                    override fun gatewayPerformanceHeaders(): Map<String, String> = emptyMap()
                    override suspend fun openAIChatMessages(turns: List<ConversationTurn>, systemPrompt: String?): List<ChatMessage> = request.messages
                }
                val turns = listOf(ConversationTurn(MessageV2(content = "Transport fixture request.", platformType = null), null, isCurrentTurn = true))
                val events = OpenAICompatibleAdapter(observingApi, mockk<GroqAPI>(), encoder)
                    .openSession(turns, profile, RequestConstraints(lockSelectedRoute = true))
                    .streamRound(emptyList(), emptyList()).toList()
                val failure = failures.single()
                assertEquals(status.value.toString(), failure.code)
                assertEquals(true, failure.retryable)
                assertEquals(kotlinx.serialization.json.JsonPrimitive(status.value), failure.failureDetails?.get("http_status"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(true), failure.failureDetails?.get("request_replay_allowed"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(true), failure.failureDetails?.get("retryable"))
                assertNull(failure.providerLimit)
                assertEquals(2, configs.size)
                assertTrue(configs.all { it.apiUrl == profile.apiUrl })
                assertEquals(listOf(profile.apiUrl + "gateway/capabilities"), capabilityUrls)
                assertEquals(List(4) { profile.apiUrl + "chat/completions" }, wireUrls)
                assertEquals(List(4) { profile.model }, wireModels)
                assertEquals("Recovered after HTTP ${status.value}", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
                assertFalse(events.any { it is ProviderEvent.Failed })
                assertEquals(1, events.count { it == ProviderEvent.Completed })
            }
        }
    }

    @Test fun boundedHttpRetriesRetainKnownProviderFailureInBothTransports() = runTest {
        for (responses in listOf(false, true)) {
            for (status in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.BadGateway, HttpStatusCode.ServiceUnavailable)) {
                var attempts = 0
                val isolated = config.copy(apiUrl = "https://http-${status.value}-$responses.$fixtureHost/v1/")
                withApi(
                    MockEngine {
                        attempts++
                        respond("""{"error":{"message":"Temporarily unavailable"}}""", status, headersOf(HttpHeaders.RetryAfter, "0"))
                    }
                ) { api ->
                    val code: String?
                    val details: kotlinx.serialization.json.JsonObject?
                    if (responses) {
                        val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                        val failure = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, isolated).toList()
                            .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                        code = failure.code
                        details = failure.failureDetails
                    } else {
                        val failure = requireNotNull(api.streamChatCompletion(request, 5, isolated).toList().last().error)
                        code = failure.code
                        details = failure.failureDetails
                        assertEquals(true, failure.retryable)
                        assertEquals("http_error", failure.type)
                    }
                    assertEquals(3, attempts)
                    assertEquals(status.value.toString(), code)
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(status.value), details?.get("http_status"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(0), details?.get("retry_after_ms"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details?.get("retryable"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive("model_invocation"), details?.get("failed_stage"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details?.get("dispatched"))
                }
            }
        }
    }

    @Test fun successfulHttpChatErrorsRetainSemanticCauseWithoutCreatingARateWaitOrTransportRetry() = runTest {
        for (streaming in listOf(false, true)) {
            for ((code, type, expected) in listOf(Triple("429", "insufficient_quota", "BILLING_UNAVAILABLE"), Triple("server_error", "server_error", "UPSTREAM_UNAVAILABLE"))) {
                var requests = 0
                val selected = config.copy(apiUrl = "https://semantic-$streaming-$code.$fixtureHost/v1/", profileUid = "semantic-profile")
                val failureBody = """{"id":"response_semantic_fixture","error":{"code":"$code","type":"$type","message":"An error occurred while processing your request"}}"""
                val body = if (streaming) "data: $failureBody\n\ndata: [DONE]\n\n" else failureBody
                withApi(
                    MockEngine {
                        requests++
                        respond(body, headers = headersOf(HttpHeaders.ContentType to listOf(if (streaming) "text/event-stream" else "application/json"), "X-Request-Id" to listOf("req_semantic_fixture")))
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        val failure = requireNotNull(api.streamChatCompletion(request.copy(stream = streaming), 5, selected).toList().last().error)
                        val record = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(failure.message, failure.code, failure.failureDetails)
                        assertEquals(expected, record.category)
                        assertEquals("response_stream", record.phase)
                        assertEquals("req_semantic_fixture", record.serverRequestId)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(200), record.providerFailure?.get("http_status"))
                        assertEquals(expected != "BILLING_UNAVAILABLE", record.retryAllowed)
                        assertNull(failure.providerLimit)
                        assertNull(record.retryAfterMillis)
                        assertEquals(1, requests)
                    }
                }
            }
        }
    }

    @Test fun structuredUnknownOutcomeCannotBecomeASemanticRateLimitWait() = runTest {
        val body = """data: {"type":"response.failed","response":{"id":"resp_unknown","status":"failed","error":{"code":"429","type":"rate_limit_error","message":"Current request rejected","command_outcome_unknown":true,"retryable":true}}}

        """.trimIndent()
        withApi(MockEngine { respond(body, headers = headersOf(HttpHeaders.ContentType, "text/event-stream")) }) { api ->
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                val error = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, config).toList().filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                assertEquals("GATEWAY_OUTCOME_UNKNOWN", error.code)
                assertNull(error.providerLimit)
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), error.failureDetails?.get("request_replay_allowed"))
            }
        }
    }

    @Test fun responsesFailureRetainsItsResponseIdentityAndUsageAfterPartialText() = runTest {
        val body = """
            data: {"type":"response.created","response":{"id":"resp_failed_fixture","status":"in_progress"}}

            data: {"type":"response.output_text.delta","item_id":"text","output_index":0,"content_index":0,"delta":"Saved prefix"}

            data: {"type":"response.failed","response":{"id":"resp_failed_fixture","status":"failed","error":{"code":"server_error","message":"Internal error"},"usage":{"input_tokens":21,"output_tokens":13,"total_tokens":34,"output_tokens_details":{"reasoning_tokens":8}}}}

        """.trimIndent()
        var requests = 0
        withApi(
            MockEngine {
                requests++
                respond(body, headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), "X-Request-Id" to listOf("req_failed_fixture")))
            }
        ) { api ->
            val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
            val assembler = dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesEventAssembler()
            val events = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, config).toList().flatMap(assembler::accept)
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            val record = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails)
            assertEquals("Saved prefix", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals(13, events.filterIsInstance<ProviderEvent.Usage>().last().outputTokens)
            assertEquals(8, events.filterIsInstance<ProviderEvent.Usage>().last().reasoningTokens)
            assertEquals("UPSTREAM_UNAVAILABLE", record.category)
            assertEquals("req_failed_fixture", record.serverRequestId)
            assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.YES, record.remoteAcceptance)
            assertEquals(false, record.requestReplayAllowed)
            assertEquals(kotlinx.serialization.json.JsonPrimitive("response.failed"), record.providerFailure?.get("stream_event_type"))
            assertEquals(kotlinx.serialization.json.JsonPrimitive("resp_failed_fixture"), failure.failureDetails?.get("provider_response_id"))
            assertTrue(record.providerFailure?.get("provider_response_id_hash") != null)
            assertEquals(1, requests)
        }
    }

    @Test fun persistedDirectChatsHandOffHttpAndStreamedRateLimitsForBothApis() = runTest {
        for (responses in listOf(false, true)) {
            for (streamed in listOf(false, true)) {
                val selectedEndpoint = "https://saved-limit-$responses-$streamed.$fixtureHost/v1/"
                val selected = config.copy(
                    apiUrl = selectedEndpoint,
                    profileUid = "saved-chat",
                    providerType = "OPENROUTER",
                    lockedModel = "fixture",
                    lockedApiUrl = selectedEndpoint,
                    queuePersistent = true,
                    gatewayConversationKey = "local-chat-identity"
                )
                var attempts = 0
                val rejected = """{"error":{"code":429,"message":"Provider capacity"}}"""
                val body = if (!streamed) {
                    rejected
                } else if (responses) {
                    "data: {\"type\":\"error\",\"code\":\"429\",\"message\":\"Provider capacity\"}\n\n"
                } else {
                    "data: $rejected\n\n"
                }
                withApi(
                    MockEngine { outgoing ->
                        attempts++
                        assertFalse(NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject.containsKey("gateway"))
                        respond(
                            body,
                            if (streamed) HttpStatusCode.OK else HttpStatusCode.TooManyRequests,
                            headersOf(HttpHeaders.ContentType to listOf(if (streamed) "text/event-stream" else "application/json"), HttpHeaders.RetryAfter to listOf("600"))
                        )
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        val decision = if (responses) {
                            val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                            api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                                .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single().providerLimit
                        } else {
                            api.streamChatCompletion(request, 5, selected).toList().mapNotNull { it.error }.single().providerLimit
                        }
                        assertTrue(requireNotNull(decision).knownNotAccepted)
                        assertTrue(decision.mayWait)
                        assertEquals("saved-chat", decision.profileUid)
                        assertEquals("fixture", decision.model)
                        assertEquals("RETRY_AFTER", decision.retrySource)
                        assertEquals(1, decision.consecutiveRejections)
                        assertEquals(1, attempts)
                    }
                }
            }
        }
    }

    @Test fun savedChatRateLimitSurvivesTheActualTransportAndAdapterWithoutCredentialRotation() = runBlocking {
        val profile = PlatformV2(uid = "saved-router", name = "OpenRouter", compatibleType = ClientType.OPENROUTER, apiUrl = "https://adapter-limit.$fixtureHost/v1/", model = "fixture", token = "fixture-key", timeout = 30)
        var attempts = 0
        withApi(
            MockEngine { outgoing ->
                attempts++
                assertFalse(NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject.containsKey("gateway"))
                respond("""{"error":{"code":429,"message":"Provider capacity"}}""", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "600"))
            }
        ) { api ->
            val encoder = object : ProviderAttachmentEncoder(null as android.content.Context?) {
                override fun gatewayPerformanceHeaders(): Map<String, String> = emptyMap()
                override suspend fun openAIChatMessages(turns: List<ConversationTurn>, systemPrompt: String?): List<ChatMessage> = request.messages
            }
            val turns = listOf(ConversationTurn(MessageV2(content = "Saved task", platformType = null), null, isCurrentTurn = true))
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val events = OpenAICompatibleAdapter(api, mockk<GroqAPI>(), encoder)
                    .openSession(turns, profile, RequestConstraints(lockSelectedRoute = true, queuePersistent = true, gatewayConversationKey = "local-chat-identity"))
                    .streamRound(emptyList(), emptyList()).toList()
                val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                val decision = requireNotNull(failure.providerLimit)
                assertEquals(1, attempts)
                assertTrue(decision.mayWait)
                assertEquals(profile.uid, decision.profileUid)
                assertEquals(profile.model, decision.model)
                assertEquals("RETRY_AFTER", decision.retrySource)
                assertFalse(events.any { it is ProviderEvent.Completed })
            }
        }
    }

    @Test fun dispatchedGatewayCommandsAndObservedJobsRefuseRateWaitWithoutRetryForBothApis() = runTest {
        for (responses in listOf(false, true)) {
            for (command in listOf(false, true)) {
                for (streamed in listOf(false, true)) {
                    var attempts = 0
                    val reserved = mutableListOf<String>()
                    val selected = config.copy(
                        apiUrl = "https://gateway-limit-$responses-$command-$streamed.$fixtureHost/v1/",
                        profileUid = "saved-chat",
                        providerType = if (command) "OLLAMA" else "OPENAI",
                        queuePersistent = true,
                        queueScope = "saved-turn",
                        gatewayConversationKey = "local-chat-identity",
                        onGatewayCommandPrepared = { reserved += it },
                        onGatewayCommandDispatching = {}
                    )
                    withApi(
                        MockEngine { outgoing ->
                            if (outgoing.url.encodedPath.endsWith("gateway/capabilities")) {
                                respond("""{"gatewayVersion":"15.0.0","features":{"conversation_sync_v1":true}}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                            } else {
                                attempts++
                                val payload = NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject
                                assertEquals(command, payload.containsKey("gateway"))
                                val headers = mapOf(HttpHeaders.RetryAfter to listOf("600"), HttpHeaders.ContentType to listOf(if (streamed) "text/event-stream" else "application/json")) + if (command) emptyMap() else mapOf("X-Gateway-Job-ID" to listOf("owned-job"))
                                val body = when {
                                    !streamed -> """{"error":{"code":429,"message":"Provider capacity"}}"""
                                    responses -> "data: {\"type\":\"error\",\"code\":\"429\",\"message\":\"Provider capacity\"}\n\n"
                                    else -> "data: {\"error\":{\"code\":429,\"message\":\"Provider capacity\"}}\n\n"
                                }
                                respond(body, if (streamed) HttpStatusCode.OK else HttpStatusCode.TooManyRequests, headersOf(*headers.toList().toTypedArray()))
                            }
                        }
                    ) { api ->
                        withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                            val failure = if (responses) {
                                val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                                val error = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                                    .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                                assertNull(error.providerLimit)
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), error.failureDetails?.get("logical_continuation_allowed"))
                                dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                            } else {
                                val error = api.streamChatCompletion(request, 5, selected).toList().mapNotNull { it.error }.single()
                                assertNull(error.providerLimit)
                                assertEquals(false, error.retryable)
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), error.failureDetails?.get("logical_continuation_allowed"))
                                dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                            }
                            assertEquals(1, attempts)
                            assertEquals(if (command) 1 else 0, reserved.size)
                            assertFalse(failure.retryAllowed)
                            assertEquals(false, failure.requestReplayAllowed)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(if (command) "GATEWAY_COMMAND_PRESENT" else "REMOTE_JOB_PRESENT"), failure.recoveryDetails?.get("provider_wait_no_wait_reason"))
                        }
                    }
                }
            }
        }
    }

    @Test fun structuredJobAndUnknownOutcomeRefuseStreamed429WaitsAndCredentialRotationInBothAdapters() = runBlocking {
        for (event in listOf("chat", "error", "response.failed")) {
            for (evidence in listOf("job", "unknown")) {
                val responses = event != "chat"
                var attempts = 0
                val selected = PlatformV2(uid = "structured-$event-$evidence", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://structured-$event-$evidence.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                val detail = if (evidence == "job") "\"job_id\":\"owned-job\"" else "\"command_outcome_unknown\":true"
                val error = """{"code":"429","message":"Provider capacity",$detail}"""
                val body = when (event) {
                    "chat" -> """data: {"error":$error}"""
                    "response.failed" -> """data: {"type":"response.failed","response":{"id":"structured_failed","status":"failed","error":$error}}"""
                    else -> """data: {"type":"error","code":"429","message":"Provider capacity",$detail}"""
                }
                withApi(
                    MockEngine {
                        attempts++
                        respond("$body\n\n", headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), HttpHeaders.RetryAfter to listOf("600")))
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        val session = if (responses) {
                            dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                        } else {
                            OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                        }
                        val events = session.streamRound(emptyList(), emptyList()).toList()
                        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                        assertEquals(1, attempts)
                        assertEquals(if (evidence == "job") "429" else "GATEWAY_OUTCOME_UNKNOWN", failure.errorCode)
                        assertNull(failure.providerLimit)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("retryable"))
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(if (evidence == "job") "REMOTE_JOB_PRESENT" else "REMOTE_OUTCOME_UNKNOWN"), failure.failureDetails?.get("provider_wait_no_wait_reason"))
                        if (evidence == "job") {
                            assertEquals(kotlinx.serialization.json.JsonPrimitive("owned-job"), failure.failureDetails?.get("job_id"))
                        } else {
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
                        }
                        assertFalse(events.any { it is ProviderEvent.Completed })
                    }
                }
            }
        }
    }

    @Test fun bodyOnlyRemoteEvidenceRefusesHttp429ThroughBothActualAdapters() = runBlocking {
        val cases = listOf(
            Triple("job", "\"job_id\":\"owned-job\"", "429"),
            Triple("reconciliation", "\"requires_reconciliation\":true", "GATEWAY_OUTCOME_UNKNOWN"),
            Triple("command", "\"command_outcome_unknown\":true", "GATEWAY_OUTCOME_UNKNOWN"),
            Triple("stricter", "\"requires_reconciliation\":true", "TOOL_OUTCOME_UNKNOWN")
        )
        for (responses in listOf(false, true)) {
            for ((name, evidence, expectedCode) in cases) {
                var attempts = 0
                val selected = PlatformV2(uid = "http-body-$responses-$name", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://http-body-$responses-$name.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                val reportedCode = if (name == "stricter") expectedCode else "429"
                withApi(
                    MockEngine { outgoing ->
                        attempts++
                        assertFalse(NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject.containsKey("gateway"))
                        respond("""{"error":{"code":"$reportedCode","message":"Provider capacity",$evidence}}""", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("600")))
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        val session = if (responses) {
                            dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                        } else {
                            OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                        }
                        val events = session.streamRound(emptyList(), emptyList()).toList()
                        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                        assertEquals(1, attempts)
                        assertEquals(expectedCode, failure.errorCode)
                        assertNull(failure.providerLimit)
                        val details = requireNotNull(failure.failureDetails)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(429), details["http_status"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive("UNKNOWN"), details["remote_acceptance"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["logical_continuation_allowed"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(if (name == "job") "REMOTE_JOB_PRESENT" else "REMOTE_OUTCOME_UNKNOWN"), details["provider_wait_no_wait_reason"])
                        if (name == "job") {
                            assertEquals(kotlinx.serialization.json.JsonPrimitive("owned-job"), details["job_id"])
                        } else {
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details["requires_reconciliation"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), details["next_action"])
                        }
                        assertFalse(events.any { it is ProviderEvent.Completed })
                    }
                }
            }
        }
    }

    @Test fun cleanHttp429StillCreatesADurableWaitThroughBothActualAdapters() = runBlocking {
        for (responses in listOf(false, true)) {
            var attempts = 0
            val selected = PlatformV2(uid = "http-clean-$responses", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://http-clean-$responses.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
            withApi(
                MockEngine {
                    attempts++
                    respond("""{"error":{"code":"429","message":"Provider capacity"}}""", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "600"))
                }
            ) { api ->
                withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                    val session = if (responses) {
                        dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                    } else {
                        OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                    }
                    val events = session.streamRound(emptyList(), emptyList()).toList()
                    val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                    val decision = requireNotNull(failure.providerLimit)
                    assertEquals(1, attempts)
                    assertTrue(decision.knownNotAccepted)
                    assertTrue(decision.mayWait)
                    assertEquals(selected.uid, decision.profileUid)
                    assertEquals(selected.model, decision.model)
                    assertEquals("RETRY_AFTER", decision.retrySource)
                    assertNull(failure.failureDetails?.get("provider_wait_no_wait_reason"))
                    assertFalse(events.any { it is ProviderEvent.Completed })
                }
            }
        }
    }

    @Test fun bodyOnlyRemoteEvidencePreventsManual402TimingThroughBothActualAdapters() = runBlocking {
        for (responses in listOf(false, true)) {
            for ((name, evidence) in listOf("clean" to "", "job" to ",\"job_id\":\"owned-job\"", "reconciliation" to ",\"requires_reconciliation\":true", "command" to ",\"command_outcome_unknown\":true")) {
                var attempts = 0
                val selected = PlatformV2(uid = "http-budget-$responses-$name", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://http-budget-$responses-$name.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                withApi(
                    MockEngine {
                        attempts++
                        respond("""{"error":{"code":402,"message":"Provider capacity","metadata":{"limit_source":"openrouter_in_flight_budget","reason":"in_flight_budget_exhausted"}$evidence}}""", HttpStatusCode.PaymentRequired, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("12")))
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        val session = if (responses) {
                            dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                        } else {
                            OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                        }
                        val events = session.streamRound(emptyList(), emptyList()).toList()
                        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                        val details = requireNotNull(failure.failureDetails)
                        assertEquals(1, attempts)
                        assertNull(failure.providerLimit)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(if (name == "clean") "NO" else "UNKNOWN"), details["remote_acceptance"])
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(if (name == "clean") "MANUAL_AFTER_PROVIDER_DELAY" else "REVIEW_SAVED_WORK"), details["provider_budget_retry"])
                        assertEquals(if (name == "clean") kotlinx.serialization.json.JsonPrimitive(12_000) else null, details["retry_after_ms"])
                        if (name == "job") assertEquals(kotlinx.serialization.json.JsonPrimitive("owned-job"), details["job_id"])
                        if (name in setOf("reconciliation", "command")) assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details["requires_reconciliation"])
                        assertFalse(events.any { it is ProviderEvent.Completed })
                    }
                }
            }
        }
    }

    @Test fun standaloneAcceptanceAndUnknownCodesRefuseHttpWaitsThroughBothAdapters() = runBlocking {
        val codes = listOf("GATEWAY_OUTCOME_UNKNOWN", "EXECUTION_OPERATION_UNKNOWN_OUTCOME", "TOOL_OUTCOME_UNKNOWN", "TIMEOUT_OUTCOME_UNKNOWN", "DISPATCH_OUTCOME_UNKNOWN", "TOOL_RESULT_ID_MISMATCH", "RECONCILIATION_REQUIRED", "GATEWAY_TOOL_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN")
        val cases = listOf(
            Triple<String?, String, String>(null, ",\"remote_acceptance\":\"YES\"", "YES"),
            Triple<String?, String, String>(null, ",\"remote_acceptance\":\"UNKNOWN\"", "UNKNOWN")
        ) + codes.map { Triple(it, "", "UNKNOWN") }
        for (responses in listOf(false, true)) {
            for (status in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.PaymentRequired)) {
                for ((index, observation) in cases.withIndex()) {
                    val (code, evidence, acceptance) = observation
                    var attempts = 0
                    val selected = PlatformV2(uid = "standalone-$responses-${status.value}-$index", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://standalone-$responses-${status.value}-$index.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                    val budget = if (status == HttpStatusCode.PaymentRequired) ",\"metadata\":{\"limit_source\":\"openrouter_in_flight_budget\",\"reason\":\"in_flight_budget_exhausted\"}" else ""
                    val body = """{"error":{"code":"${code ?: status.value}","message":"Provider capacity"$evidence$budget}}"""
                    assertFalse(body.contains("job_id") || body.contains("requires_reconciliation"))
                    withApi(
                        MockEngine {
                            attempts++
                            respond(body, status, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("600")))
                        }
                    ) { api ->
                        withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                            val session = if (responses) {
                                dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                            } else {
                                OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                            }
                            val events = session.streamRound(emptyList(), emptyList()).toList()
                            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                            val details = requireNotNull(failure.failureDetails)
                            assertEquals(1, attempts)
                            val expectedCode = if (!responses && code == "REMOTE_OUTCOME_UNKNOWN") "GATEWAY_OUTCOME_UNKNOWN" else code ?: if (status == HttpStatusCode.TooManyRequests) "429" else "BILLING_UNAVAILABLE"
                            assertEquals(expectedCode, failure.errorCode)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(acceptance), details["remote_acceptance"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(status.value), details["http_status"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                            assertNull(failure.providerLimit)
                            assertNull(details["retry_after_ms"])
                            if (status == HttpStatusCode.TooManyRequests) {
                                assertEquals(kotlinx.serialization.json.JsonPrimitive("REMOTE_OUTCOME_UNKNOWN"), details["provider_wait_no_wait_reason"])
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["logical_continuation_allowed"])
                            } else {
                                assertEquals(kotlinx.serialization.json.JsonPrimitive("REVIEW_SAVED_WORK"), details["provider_budget_retry"])
                            }
                            if (code != null) {
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(code), details["code"])
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details["requires_reconciliation"])
                            }
                            assertFalse(events.any { it is ProviderEvent.Completed })
                        }
                    }
                }
            }
        }
    }

    @Test fun explicitHttpRetryRefusalCannotCreateAWaitOrRotateEitherAdapter() = runBlocking {
        for (responses in listOf(false, true)) {
            for (status in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.PaymentRequired)) {
                for ((refusalIndex, refusalField) in listOf("retryable", "request_replay_allowed").withIndex()) {
                    var attempts = 0
                    val selected = PlatformV2(uid = "no-retry-$responses-${status.value}-$refusalIndex", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://no-retry-$responses-${status.value}-$refusalIndex.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                    val budget = if (status == HttpStatusCode.PaymentRequired) ",\"metadata\":{\"limit_source\":\"openrouter_in_flight_budget\",\"reason\":\"in_flight_budget_exhausted\"}" else ""
                    withApi(
                        MockEngine {
                            attempts++
                            respond("""{"error":{"code":${status.value},"message":"Provider capacity","$refusalField":false$budget}}""", status, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("600")))
                        }
                    ) { api ->
                        withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                            val session = if (responses) {
                                dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                            } else {
                                OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                            }
                            val events = session.streamRound(emptyList(), emptyList()).toList()
                            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                            val details = requireNotNull(failure.failureDetails)
                            assertEquals(1, attempts)
                            assertNull(failure.providerLimit)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                            assertNull(details["retry_after_ms"])
                            if (status == HttpStatusCode.TooManyRequests) {
                                assertEquals(kotlinx.serialization.json.JsonPrimitive("REJECTION_NOT_REPLAY_SAFE"), details["provider_wait_no_wait_reason"])
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["logical_continuation_allowed"])
                            } else {
                                assertEquals(kotlinx.serialization.json.JsonPrimitive("REVIEW_SAVED_WORK"), details["provider_budget_retry"])
                            }
                            assertFalse(events.any { it is ProviderEvent.Completed })
                        }
                    }
                }
            }
        }
    }

    @Test fun explicitUnacceptedHttpErrorsRetainSafeWaitAndManualDelayInBothAdapters() = runBlocking {
        for (responses in listOf(false, true)) {
            for (status in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.PaymentRequired)) {
                for ((variant, replayField) in listOf("", ",\"request_replay_allowed\":true", ",\"request_replay_allowed\":\"false\"").withIndex()) {
                    var attempts = 0
                    val selected = PlatformV2(uid = "explicit-no-$responses-${status.value}-$variant", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://explicit-no-$responses-${status.value}-$variant.$fixtureHost/v1/", model = "fixture", token = "one,two", timeout = 30)
                    val budget = if (status == HttpStatusCode.PaymentRequired) ",\"metadata\":{\"limit_source\":\"openrouter_in_flight_budget\",\"reason\":\"in_flight_budget_exhausted\"}" else ""
                    val body = """{"error":{"code":${status.value},"message":"Provider capacity","remote_acceptance":"NO"$replayField$budget}}"""
                    assertNull(structuredProviderFailure(body, status.value)?.get("request_replay_allowed"))
                    withApi(
                        MockEngine {
                            attempts++
                            respond(body, status, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("12")))
                        }
                    ) { api ->
                        withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                            val session = if (responses) {
                                dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                            } else {
                                OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                            }
                            val events = session.streamRound(emptyList(), emptyList()).toList()
                            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                            val details = requireNotNull(failure.failureDetails)
                            assertEquals(1, attempts)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive("NO"), details["remote_acceptance"])
                            assertNull(details["provider_wait_no_wait_reason"])
                            if (status == HttpStatusCode.TooManyRequests) {
                                val decision = requireNotNull(failure.providerLimit)
                                assertTrue(decision.knownNotAccepted)
                                assertTrue(decision.mayWait)
                                assertEquals(selected.uid, decision.profileUid)
                                assertEquals(selected.model, decision.model)
                            } else {
                                assertNull(failure.providerLimit)
                                assertEquals(kotlinx.serialization.json.JsonPrimitive("MANUAL_AFTER_PROVIDER_DELAY"), details["provider_budget_retry"])
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(12_000), details["retry_after_ms"])
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                            }
                            assertFalse(events.any { it is ProviderEvent.Completed })
                        }
                    }
                }
            }
        }
    }

    @Test fun typedInFlight402RetainsManualTimingWithoutAutomaticWaitOrCredentialRetryForEitherApi() = runTest {
        for (responses in listOf(false, true)) {
            for (retryAfter in listOf("12", "invalid", "0")) {
                var attempts = 0
                val selected = config.copy(apiUrl = "https://budget-$responses-$retryAfter.$fixtureHost/v1/", providerType = "OPENROUTER", profileUid = "budget-profile", gatewayConversationKey = "local-chat-identity")
                withApi(
                    MockEngine {
                        attempts++
                        respond("""{"error":{"code":402,"message":"private provider message","metadata":{"limit_source":"openrouter_in_flight_budget","reason":"in_flight_budget_exhausted","remedy_hint":"private account link"}}}""", HttpStatusCode.PaymentRequired, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf(retryAfter)))
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        val record = if (responses) {
                            val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                            val error = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                                .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                            assertNull(error.providerLimit)
                            assertTrue(error.message.contains("temporarily committed"))
                            dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                        } else {
                            val error = api.streamChatCompletion(request, 5, selected).toList().mapNotNull { it.error }.single()
                            assertNull(error.providerLimit)
                            assertEquals(false, error.retryable)
                            assertTrue(error.message.contains("temporarily committed"))
                            dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                        }
                        assertEquals(1, attempts)
                        assertEquals("BILLING_UNAVAILABLE", record.category)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive("IN_FLIGHT_BUDGET"), record.providerFailure?.get("provider_budget_kind"))
                        assertEquals(kotlinx.serialization.json.JsonPrimitive(if (retryAfter == "12") "MANUAL_AFTER_PROVIDER_DELAY" else "PROVIDER_TIMING_UNAVAILABLE"), record.providerFailure?.get("provider_budget_retry"))
                        assertEquals(retryAfter == "12", record.retryAfterMillis != null)
                        assertFalse(record.retryAllowed)
                        assertEquals(false, record.requestReplayAllowed)
                        assertFalse(record.providerFailure.toString().contains("private"))
                    }
                }
            }
        }
    }

    @Test fun explicitBillingDenialDoesNotCreateADurableRateWaitForEitherApi() = runTest {
        val bodies = listOf(
            """{"error":{"code":"insufficient_quota","message":"The account allowance is exhausted"}}""",
            """{"code":"insufficient_credits","error":{"message":"Allowance unavailable"}}""",
            """{"error":{"message":"You have no credits remaining"}}"""
        )
        for (responses in listOf(false, true)) {
            for ((index, body) in bodies.withIndex()) {
                var requests = 0
                val selected = config.copy(apiUrl = "https://billing-$responses-$index.$fixtureHost/v1/", profileUid = "billing-profile", providerType = "OPENAI")
                withApi(
                    MockEngine {
                        requests++
                        respond(body, HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("600"), "X-Request-Id" to listOf("req_billing_fixture")))
                    }
                ) { api ->
                    withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                        repeat(2) {
                            val record = if (responses) {
                                val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                                val error = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                                    .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                                assertNull(error.providerLimit)
                                dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                            } else {
                                val error = api.streamChatCompletion(request, 5, selected).toList().mapNotNull { chunk -> chunk.error }.single()
                                assertNull(error.providerLimit)
                                assertEquals(false, error.retryable)
                                dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                            }
                            assertEquals("BILLING_UNAVAILABLE", record.category)
                            assertFalse(record.retryAllowed)
                            assertEquals(false, record.requestReplayAllowed)
                            assertNull(record.retryAfterMillis)
                            assertEquals(kotlinx.serialization.json.JsonPrimitive(429), record.providerFailure?.get("http_status"))
                            assertEquals("req_billing_fixture", record.serverRequestId)
                            assertEquals("An explicit next attempt must not inherit a rate cooldown", it + 1, requests)
                        }
                    }
                }
            }
        }
    }

    @Test fun billingDenialCannotReplaceAnUnknownGatewayOperationInEitherApi() = runTest {
        for (responses in listOf(false, true)) {
            var requests = 0
            val selected = config.copy(apiUrl = "https://billing-gateway-$responses.$fixtureHost/v1/", extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "true"))
            withApi(
                MockEngine { incoming ->
                    if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                        respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""")
                    } else {
                        requests++
                        respond("""{"error":{"code":"insufficient_quota","message":"No credits remaining"}}""", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "600"))
                    }
                }
            ) { api ->
                withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                    val record = if (responses) {
                        val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                        val error = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                            .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                        assertNull(error.providerLimit)
                        dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                    } else {
                        val error = api.streamChatCompletion(request, 5, selected).toList().mapNotNull { it.error }.single()
                        assertNull(error.providerLimit)
                        dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(error.message, error.code, error.failureDetails)
                    }
                    assertEquals(1, requests)
                    assertEquals("GATEWAY_OUTCOME_UNKNOWN", record.category)
                    assertFalse(record.retryAllowed)
                    assertEquals(false, record.requestReplayAllowed)
                }
            }
        }
    }

    @Test fun durableRateLimitKeepsTheServerDeadlineAndBlocksTheNextRequestOnThatCredential() = runTest {
        var attempts = 0
        val selected = config.copy(profileUid = "selected", providerType = "OPENROUTER")
        val start = System.currentTimeMillis()
        withApi(
            MockEngine {
                attempts++
                respond("""{"error":{"code":429,"type":"rate_limit_exceeded","message":"Wait for capacity"}}""", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "600"))
            }
        ) { api ->
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val rejection = requireNotNull(api.streamChatCompletion(request, 5, selected).toList().last().error?.providerLimit)
                assertEquals("RETRY_AFTER", rejection.retrySource)
                assertTrue(rejection.knownNotAccepted)
                assertTrue(rejection.retryAt >= start + 600_000)
                val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                val cooldown = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                    .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                assertEquals("SHARED_COOLDOWN", cooldown.providerLimit?.retrySource)
                assertTrue(requireNotNull(cooldown.providerLimit).retryAt >= start + 600_000)
                assertEquals(1, attempts)
            }
        }
    }

    @Test fun rateLimitFrameAfterTextKeepsThePrefixAndRequiresACheckpoint() = runTest {
        var attempts = 0
        val body = """
            data: {"choices":[{"delta":{"content":"Saved prefix"}}]}

            data: {"error":{"code":429,"message":"Provider capacity"}}

        """.trimIndent()
        withApi(
            MockEngine {
                attempts++
                respond(body, headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
            }
        ) { api ->
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val chunks = api.streamChatCompletion(request, 5, config.copy(profileUid = "selected")).toList()
                assertEquals("Saved prefix", chunks.flatMap { it.choices.orEmpty() }.single().effectiveDelta.content)
                val decision = requireNotNull(chunks.last().error?.providerLimit)
                assertTrue(decision.checkpointContinuationAllowed)
                assertFalse(decision.knownNotAccepted)
                assertFalse(decision.mayWait)
                assertEquals("APP_BACKOFF", decision.retrySource)
                assertEquals(1, attempts)
            }
        }
    }

    @Test fun knownHttpFailureDoesNotOverrideAnAmbiguousGatewayMutation() = runTest {
        for (responses in listOf(false, true)) {
            var attempts = 0
            val gatewayConfig = config.copy(apiUrl = "https://http-gateway-$responses.$fixtureHost/v1/", extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "true"))
            withApi(
                MockEngine { incoming ->
                    if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                        respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""")
                    } else {
                        attempts++
                        respond("""{"error":{"message":"Temporarily unavailable"}}""", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.RetryAfter, "0"))
                    }
                }
            ) { api ->
                if (responses) {
                    val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                    val failure = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, gatewayConfig).toList()
                        .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                    assertEquals("GATEWAY_OUTCOME_UNKNOWN", failure.code)
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("replay_safe"))
                } else {
                    val failure = requireNotNull(api.streamChatCompletion(request, 5, gatewayConfig).toList().last().error)
                    assertEquals("GATEWAY_OUTCOME_UNKNOWN", failure.code)
                    assertEquals(false, failure.retryable)
                }
                assertEquals(1, attempts)
            }
        }
    }

    @Test fun unclassifiedProviderExceptionDoesNotInventATransportStage() = runTest {
        for (responses in listOf(false, true)) {
            withApi(MockEngine { throw IllegalStateException("Fixture provider preparation failed") }) { api ->
                val code: String?
                val details: kotlinx.serialization.json.JsonObject?
                if (responses) {
                    val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt")))
                    val failure = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, config).toList()
                        .filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single()
                    code = failure.code
                    details = failure.failureDetails
                } else {
                    val failure = requireNotNull(api.streamChatCompletion(request, 5, config).toList().last().error)
                    code = failure.code
                    details = failure.failureDetails
                    assertEquals("provider_error", failure.type)
                }
                assertEquals("PROVIDER_INVOCATION_FAILED", code)
                assertEquals(kotlinx.serialization.json.JsonPrimitive("stage_not_recorded"), details?.get("failed_stage"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details?.get("retryable"))
                // The mock engine was entered, but no HTTP response or transport
                // cause was observed. Do not conflate that with non-dispatch.
                assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details?.get("dispatched"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive("UNKNOWN"), details?.get("remote_acceptance"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details?.get("logical_continuation_allowed"))
                assertFalse(requireNotNull(details).containsKey("failure_kind"))
                assertFalse(details.containsKey("http_status"))
            }
        }
    }

    @Test fun retainedSamplingRejectionCannotReplayOrDropBackendWorkThroughEitherAdapter() = runBlocking {
        for (responses in listOf(false, true)) {
            for (measured in listOf(false, true)) {
                assertRetainedHttpRejection(responses, 400, measured, "temperature")
            }
        }
    }

    @Test fun retainedToolRejectionCannotEscapeAsAReplayableCapabilityFailureThroughEitherAdapter() = runBlocking {
        for (responses in listOf(false, true)) {
            for (measured in listOf(false, true)) {
                assertRetainedHttpRejection(responses, 400, measured, "tools")
            }
        }
    }

    @Test fun retainedTransientHttpRejectionCannotReplayOrDropBackendWorkThroughEitherAdapter() = runBlocking {
        for (responses in listOf(false, true)) {
            for (status in listOf(502, 503, 504)) {
                for (measured in listOf(false, true)) {
                    assertRetainedHttpRejection(responses, status, measured, null)
                }
            }
        }
    }

    private suspend fun assertRetainedHttpRejection(responses: Boolean, status: Int, measured: Boolean, parameter: String?) {
        val credentials = mutableListOf<String?>()
        val rejectedParameter = parameter.orEmpty()
        val kind = parameter ?: "transient"
        val selected = PlatformV2(uid = "retained-$responses-$status-$kind-$measured-$fixtureHost", name = "Fixture", compatibleType = if (responses) ClientType.OPENAI else ClientType.OPENROUTER, apiUrl = "https://retained-$responses-$status-$kind-$measured.$fixtureHost/v1/", model = "fixture", token = "one,two", temperature = .4f, timeout = 30)
        val usage = if (measured) """, "usage_origin":"PROVIDER_REPORTED","usage_estimated":false,"completed_attempts":1,"failed_attempt":2,"failed_attempt_usage_available":false,"attempt_usage":[{"prompt_tokens":12,"completion_tokens":7,"total_tokens":19}]""" else ""
        val message = if (parameter != null) "Unsupported parameter: '$parameter' is not supported with this model." else "Backend unavailable"
        val body = """{"error":{"code":"$status","message":"$message","param":"$rejectedParameter","failed_stage":"gateway_recovery","http_status":599,"retryable":true,"request_replay_allowed":true,"gateway_recovery":{"schema_version":1,"attempt_receipts":[{"attempt":1,"output_allowance":50,"finish_reason":"LENGTH","visible_output_bytes":0,"reasoning_output_bytes":11,"terminal_error_code":"empty_completion","terminal_status_code":200,"backend_response_observed":true,"status":"COMPLETED"},{"attempt":2,"output_allowance":43,"finish_reason":"UNKNOWN","visible_output_bytes":null,"reasoning_output_bytes":null,"terminal_error_code":"backend_http_error","terminal_status_code":$status,"backend_response_observed":true,"status":"FAILED"}]$usage}}}"""
        val expectedRecovery = NetworkClient.json.parseToJsonElement(body).jsonObject.getValue("error").jsonObject.getValue("gateway_recovery")
        assertFalse(body.contains("job_id") || body.contains("requires_reconciliation") || body.contains("command_outcome_unknown"))
        val tools = if (parameter == "tools") {
            listOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("fixture_read", "Read a fictional value.", NetworkClient.json.parseToJsonElement("""{"type":"object","properties":{}}""").jsonObject))
        } else {
            emptyList()
        }
        withApi(
            MockEngine { outgoing ->
                credentials += outgoing.headers[HttpHeaders.Authorization]
                assertEquals(io.ktor.http.HttpMethod.Post, outgoing.method)
                assertEquals(if (responses) "/v1/responses" else "/v1/chat/completions", outgoing.url.encodedPath)
                val sent = NetworkClient.json.parseToJsonElement((outgoing.body as TextContent).text).jsonObject
                assertEquals(kotlinx.serialization.json.JsonPrimitive(.4f), sent["temperature"])
                assertFalse(sent.containsKey("gateway"))
                if (parameter == "tools") assertEquals(1, (sent["tools"] as kotlinx.serialization.json.JsonArray).size)
                respond(body, HttpStatusCode.fromValue(status), headersOf(HttpHeaders.ContentType, "application/json"))
            }
        ) { api ->
            withContext(ProviderWaitContext(durableRateLimits = true) {}) {
                val session = if (responses) {
                    dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesAdapter(api, transportEncoder()).openSession(transportTurns(), selected)
                } else {
                    OpenAICompatibleAdapter(api, mockk<GroqAPI>(), transportEncoder()).openSession(transportTurns(), selected)
                }
                val events = session.streamRound(tools, emptyList()).toList()
                val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
                assertEquals(listOf("Bearer one"), credentials)
                assertEquals(status.toString(), failure.errorCode)
                assertNull(failure.providerLimit)
                assertFalse(failure.transportComplete)
                assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.TextDelta || it is ProviderEvent.ToolCall })
                val timingUsage = events.filterIsInstance<ProviderEvent.Usage>().single { it.providerResponseTiming != null }
                assertEquals(status, timingUsage.providerResponseTiming?.httpStatus)
                assertEquals(dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INITIAL, timingUsage.phase)
                events.filterIsInstance<ProviderEvent.Usage>().forEach {
                    assertNull(it.inputTokens)
                    assertNull(it.outputTokens)
                    assertNull(it.totalTokens)
                    assertNull(it.reasoningTokens)
                    assertNull(it.finishReason)
                }
                val details = requireNotNull(failure.failureDetails)
                assertEquals(kotlinx.serialization.json.JsonPrimitive(status), details["http_status"])
                assertEquals(kotlinx.serialization.json.JsonPrimitive("gateway_recovery"), details["failed_stage"])
                assertEquals(kotlinx.serialization.json.JsonPrimitive(if (responses) "OPENAI_RESPONSES" else "CHAT_COMPLETIONS"), details["payload_contract"])
                parameter?.let { assertEquals(kotlinx.serialization.json.JsonPrimitive(it), details["provider_parameter"]) }
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["retryable"])
                assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details["request_replay_allowed"])
                assertFalse(details["logical_continuation_allowed"] == kotlinx.serialization.json.JsonPrimitive(true))
                assertFalse(details["remote_acceptance"] == kotlinx.serialization.json.JsonPrimitive("NO"))
                assertFalse(details["generation_completed"] == kotlinx.serialization.json.JsonPrimitive(true))
                assertFalse(details.containsKey("cause_types"))
                assertEquals(expectedRecovery, details["gateway_recovery"])
                val retained = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.fromDetails(details)
                assertTrue(dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryEvidence.observedBackendExecution(retained))
                val known = dev.chungjungsoo.gptmobile.data.accounting.GatewayRecoveryUsage.from(details)
                assertEquals(if (measured) 12 else null, known?.inputTokens)
                assertEquals(if (measured) 7 else null, known?.outputTokens)
                assertFalse(known?.inputComplete == true)
                assertFalse(known?.outputComplete == true)
                if (!measured) assertNull(known)
            }
        }
    }

    @Test fun responsesTransportBindsAdmittedControlsAndProviderEffortToTerminalUsage() = runTest {
        val variants = listOf(
            Triple("resp_owned", """{"effort":"high","summary":"private detail"}""", "high"),
            Triple("resp_owned", """{"effort":"private value"}""", null),
            Triple("resp_other", """{"effort":"none"}""", null)
        )
        for ((terminalId, responseReasoning, acknowledged) in variants) {
            withApi(
                MockEngine { incoming ->
                    val body = NetworkClient.openAIJson.parseToJsonElement((incoming.body as TextContent).text).jsonObject
                    assertEquals("none", body.getValue("reasoning").jsonObject.getValue("effort").jsonPrimitive.content)
                    assertEquals("1024", body.getValue("max_output_tokens").jsonPrimitive.content)
                    respond(
                        """
                        data: {"type":"response.created","response":{"id":"resp_owned"}}

                        data: {"type":"response.completed","response":{"id":"$terminalId","reasoning":$responseReasoning,"usage":{"input_tokens":4,"output_tokens":12,"total_tokens":16,"output_tokens_details":{"reasoning_tokens":9}}}}

                        """.trimIndent() + "\n",
                        headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), "X-Request-ID" to listOf("req_owned"))
                    )
                }
            ) { api ->
                val dispatch = RequestDispatchContext(emptySet(), invocationId = "fixture-invocation")
                val request = ResponsesRequest(
                    model = "gpt-5.6",
                    input = listOf(ResponseInputMessage("user", ResponseInputContent.text("Fixture."))),
                    maxOutputTokens = 1024,
                    reasoning = ReasoningConfig(effort = "none")
                )
                val events = withContext(dispatch) {
                    api.streamResponses(request, 5, config.copy(reasoningMode = ReasoningMode.OFF)).toList()
                }.flatMap(OpenAIResponsesEventAssembler()::accept)
                val attempt = requireNotNull(dispatch.receipts.single().physicalAttemptId)
                val admitted = events.filterIsInstance<ProviderEvent.Usage>().first()
                assertEquals(attempt, admitted.reasoningControlReceipt?.physicalAttemptId)
                assertTrue(admitted.reasoningControlReceipt?.transmitsDisable == true)
                assertNull(admitted.reasoningControlReceipt?.acknowledgedEffort)
                assertTrue(events.filterIsInstance<ProviderEvent.RequestConfigured>().any { it.effectiveOutputTokens == 1024 })
                val terminal = events.filterIsInstance<ProviderEvent.Usage>().single { it.finishReason == "response.completed" }
                assertEquals(9, terminal.reasoningTokens)
                if (terminalId == "resp_owned") {
                    val receipt = requireNotNull(terminal.reasoningControlReceipt)
                    assertEquals(attempt, receipt.physicalAttemptId)
                    assertEquals(acknowledged, receipt.acknowledgedEffort)
                    assertEquals("req_owned", terminal.providerResponseTiming?.serverRequestId)
                    assertEquals("resp_owned", terminal.providerResponseTiming?.generationId)
                    assertEquals("NOT_MEASURED", receipt.evidence().getValue("effective_settings_source").jsonPrimitive.content)
                } else {
                    assertNull(terminal.reasoningControlReceipt)
                }
            }
        }
    }

    @Test
    fun `responses capability rejection removes only unsupported sampling and retries`() = runTest {
        val bodies = mutableListOf<String>()
        withApi(
            MockEngine { incoming ->
                bodies += (incoming.body as TextContent).text
                if (bodies.size == 1) {
                    respond("""{"error":{"message":"Unsupported parameter: 'temperature' is not supported with this model."}}""", HttpStatusCode.BadRequest)
                } else {
                    respond("data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r\",\"status\":\"completed\"}}\n\n", headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
                }
            }
        ) { api ->
            val events = api.streamResponses(ResponsesRequest(model = "fixture", input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Transport fixture request."))), temperature = .4f, maxOutputTokens = 128), 5, config).toList()
            assertEquals(5, events.size)
            assertInitialResponsesHeaders(events, 400)
            assertInitialResponsesHeaders(events.drop(1), 200)
            val observed = events.filterIsInstance<ResponseGatewayMetadataEvent>()
            assertEquals(listOf(400, 200, 200), observed.mapNotNull { it.providerResponseTiming?.httpStatus })
            val route = observed.single { it.metadata != null }
            assertEquals(2, events.indexOf(route))
            assertFalse(requireNotNull(route.metadata).transportVerified)
            // The terminal SSE frame is a parsed event, not assistant payload or another HTTP attempt.
            val admitted = requireNotNull(observed[1].providerResponseTiming)
            val parsed = requireNotNull(observed[3].providerResponseTiming)
            assertEquals(3, events.indexOf(observed[3]))
            assertNull(admitted.firstParsedEventMs)
            assertEquals(admitted.responseHeadersMs, parsed.responseHeadersMs)
            assertTrue(requireNotNull(parsed.firstParsedEventMs) >= requireNotNull(admitted.responseHeadersMs))
            assertNull(parsed.firstParsedPayloadMs)
            assertTrue(events.last() is ResponseCompletedEvent)
            assertEquals(2, bodies.size)
            val second = NetworkClient.openAIJson.parseToJsonElement(bodies.last()).jsonObject
            assertFalse(second.containsKey("temperature"))
            assertTrue(second.containsKey("max_output_tokens"))
        }
    }

    @Test
    fun `accepted transient stream failures never replay with or without tool activity`() = runTest {
        for (toolStarted in listOf(false, true)) {
            var attempts = 0
            withApi(
                MockEngine {
                    attempts++
                    val body = if (attempts == 1) {
                        val progress = if (toolStarted) "data: {\"gateway_progress\":{\"event\":\"tool_started\"}}\n\n" else ""
                        progress + "data: {\"error\":{\"message\":\"Software caused connection abort\"}}\n\ndata: [DONE]\n\n"
                    } else {
                        "data: {\"choices\":[{\"delta\":{\"content\":\"recovered\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                    }
                    respond(body, headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
                }
            ) { api ->
                val chunks = api.streamChatCompletion(request, 5, config).toList()
                assertEquals(1, attempts)
                assertInitialChatHeaders(chunks, 200)
                val failure = chunks.single { it.error != null }.error!!
                assertTrue(chunks.mapNotNull { it.retryAttempts }.isEmpty())
                assertTrue(chunks.flatMap { it.choices.orEmpty() }.isEmpty())
                assertEquals(if (toolStarted) 1 else 0, chunks.count { it.gatewayProgress != null })
                assertTrue(chunks.all { it.reasoningControlReceipt != null && it.providerResponseTiming?.responseHeadersMs != null })
                if (!toolStarted) {
                    assertEquals("CONNECTION_ABORTED", failure.code)
                    assertEquals(kotlinx.serialization.json.JsonPrimitive("YES"), failure.failureDetails?.get("remote_acceptance"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(true), failure.failureDetails?.get("logical_continuation_allowed"))
                } else {
                    assertEquals("GATEWAY_OUTCOME_UNKNOWN", failure.code)
                    assertEquals(false, failure.retryable)
                    assertEquals(kotlinx.serialization.json.JsonPrimitive("YES"), failure.failureDetails?.get("remote_acceptance"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
                }
            }
        }
    }

    @Test fun gatewayToolRequestIsNotReplayedWhenConnectionClosesBeforeAnyProgress() = runTest {
        for (responses in listOf(false, true)) {
            var dispatches = 0
            withApi(
                MockEngine { incoming ->
                    if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                        respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    } else {
                        dispatches++
                        throw java.io.EOFException("Connection closed before its first stream frame")
                    }
                }
            ) { api ->
                val gatewayConfig = config.copy(extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "true"))
                if (responses) {
                    val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Check the repository.")))
                    val events = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, gatewayConfig).toList()
                    assertEquals("GATEWAY_OUTCOME_UNKNOWN", events.filterIsInstance<dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent>().single().code)
                } else {
                    val chunks = api.streamChatCompletion(request, 5, gatewayConfig).toList()
                    val error = requireNotNull(chunks.last().error)
                    assertEquals("GATEWAY_OUTCOME_UNKNOWN", error.code)
                    assertEquals(false, error.retryable)
                    assertEquals("unknown", error.failureDetails?.get("outcome")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
                }
                assertEquals(1, dispatches)
            }
        }
    }

    @Test fun acceptedChatErrorsWithoutProgressReconcileOnlyWhenServerToolsWereAllowed() = runTest {
        for (serverTools in listOf(false, true)) {
            for (transport in listOf("sse", "buffered", "json-for-stream")) {
                var dispatches = 0
                val payload = """{"error":{"message":"Fixture backend failed","code":"backend_failed","retryable":false,"failed_stage":"precheck","dispatched":false,"dispatch_state":"PRECHECK_REJECTED"}}"""
                val requestId = "chat-$serverTools-$transport"
                withApi(
                    MockEngine { incoming ->
                        if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                            respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        } else {
                            dispatches++
                            respond(
                                if (transport == "sse") "data: $payload\n\ndata: [DONE]\n\n" else payload,
                                headers = headersOf(
                                    HttpHeaders.ContentType to listOf(if (transport == "sse") "text/event-stream" else "application/json"),
                                    "X-Request-ID" to listOf(requestId),
                                    "X-Generation-ID" to listOf("generation-$requestId")
                                )
                            )
                        }
                    }
                ) { api ->
                    val selected = config.copy(extraHeaders = if (serverTools) mapOf("X-Gateway-Allow-Local-Tools" to "true") else emptyMap())
                    val chunks = api.streamChatCompletion(request.copy(stream = transport != "buffered"), 5, selected).toList()
                    assertInitialChatHeaders(chunks, 200)
                    assertEquals(1, dispatches)
                    assertTrue(chunks.mapNotNull { it.retryAttempts }.isEmpty())
                    val failure = chunks.single { it.error != null }.error!!
                    assertTrue(failure.message.contains("Fixture backend failed"))
                    if (serverTools) {
                        assertUncertainAcceptedFailure(failure.code, failure.failureDetails, requestId)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive("backend_failed"), failure.failureDetails?.get("upstream_error_code"))
                        assertRetainedServerPrecheck(failure.failureDetails)
                    } else {
                        assertEquals("backend_failed", failure.code)
                        assertFalse(failure.failureDetails?.get("requires_reconciliation") == kotlinx.serialization.json.JsonPrimitive(true))
                    }
                }
            }
        }
    }

    @Test fun configuredServerToolsRetainATransientServerReportBeforeAnyProgress() = runTest {
        var dispatches = 0
        withApi(
            MockEngine { incoming ->
                if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                    respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                } else {
                    dispatches++
                    respond(
                        "data: {\"error\":{\"message\":\"Software caused connection abort\",\"code\":\"backend_failed\",\"retryable\":true}}\n\ndata: [DONE]\n\n",
                        headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), "X-Request-ID" to listOf("server-report"), "X-Generation-ID" to listOf("generation-server-report"))
                    )
                }
            }
        ) { api ->
            val chunks = api.streamChatCompletion(request, 5, config.copy(extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to "true"))).toList()
            assertEquals(1, dispatches)
            val failure = chunks.single { it.error != null }.error!!
            assertUncertainAcceptedFailure(failure.code, failure.failureDetails, "server-report")
            assertTrue(failure.message.contains("Software caused connection abort"))
            assertEquals(kotlinx.serialization.json.JsonPrimitive("backend_failed"), failure.failureDetails?.get("upstream_error_code"))
        }
    }

    @Test fun toolActivityInTheSameErrorFrameIsObservedBeforeTransientErrorClassification() = runTest {
        var dispatches = 0
        withApi(
            MockEngine {
                dispatches++
                respond(
                    "data: {\"gateway_progress\":{\"event\":\"tool_started\"},\"error\":{\"message\":\"Software caused connection abort\"}}\n\ndata: [DONE]\n\n",
                    headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), "X-Request-ID" to listOf("combined-frame"), "X-Generation-ID" to listOf("generation-combined-frame"))
                )
            }
        ) { api ->
            val chunks = api.streamChatCompletion(request, 5, config).toList()
            assertEquals(1, dispatches)
            val failure = chunks.single { it.error != null }.error!!
            assertUncertainAcceptedFailure(failure.code, failure.failureDetails, "combined-frame")
            assertTrue(failure.message.contains("Software caused connection abort"))
        }
    }

    @Test fun acceptedResponsesErrorAndFailedEnvelopesRetainServerToolUncertaintyAndOriginalCode() = runTest {
        for (serverTools in listOf(false, true)) {
            for (type in listOf("error", "response.failed")) {
                var dispatches = 0
                val requestId = "responses-$serverTools-${type.replace('.', '-')}"
                val payload = if (type == "error") {
                    """{"type":"error","message":"Fixture backend failed","code":"backend_failed","failed_stage":"precheck","dispatched":false,"dispatch_state":"PRECHECK_REJECTED"}"""
                } else {
                    """{"type":"response.failed","response":{"id":"response-1","status":"failed","error":{"message":"Fixture backend failed","code":"backend_failed","failed_stage":"precheck","dispatched":false,"dispatch_state":"PRECHECK_REJECTED"}}}"""
                }
                withApi(
                    MockEngine { incoming ->
                        if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                            respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        } else {
                            dispatches++
                            respond(
                                "data: $payload\n\n",
                                headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), "X-Request-ID" to listOf(requestId), "X-Generation-ID" to listOf("generation-$requestId"))
                            )
                        }
                    }
                ) { api ->
                    val selected = config.copy(extraHeaders = if (serverTools) mapOf("X-Gateway-Allow-Local-Tools" to "true") else emptyMap())
                    val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Use the existing results.")))
                    val events = api.streamResponses(ResponsesRequest(model = "fixture", input = input), 5, selected).toList()
                    assertInitialResponsesHeaders(events, 200)
                    assertEquals(1, dispatches)
                    val assembler = dev.chungjungsoo.gptmobile.data.agent.provider.OpenAIResponsesEventAssembler()
                    val failure = events.flatMap(assembler::accept).filterIsInstance<dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed>().single()
                    assertTrue(failure.message.contains("Fixture backend failed"))
                    if (serverTools) {
                        assertUncertainAcceptedFailure(failure.errorCode, failure.failureDetails, requestId)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive("backend_failed"), failure.failureDetails?.get("upstream_error_code"))
                        assertRetainedServerPrecheck(failure.failureDetails)
                    } else {
                        assertEquals("PROVIDER_GENERATION_FAILED", failure.errorCode)
                        assertEquals(kotlinx.serialization.json.JsonPrimitive("UNKNOWN"), failure.failureDetails?.get("provider_failure_kind"))
                        assertNull(failure.failureDetails?.get("upstream_error_code"))
                        assertEquals(
                            kotlinx.serialization.json.JsonPrimitive(requireNotNull(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("provider-error-code", "backend_failed"))),
                            failure.failureDetails?.get("upstream_error_code_hash")
                        )
                        assertFalse(failure.failureDetails?.get("requires_reconciliation") == kotlinx.serialization.json.JsonPrimitive(true))
                    }
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(200), failure.failureDetails?.get("http_status"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(type), failure.failureDetails?.get("stream_event_type"))
                    assertEquals(kotlinx.serialization.json.JsonPrimitive(false), failure.failureDetails?.get("generation_completed"))
                    assertEquals(if (type == "response.failed") kotlinx.serialization.json.JsonPrimitive("response-1") else null, failure.failureDetails?.get("provider_response_id"))
                }
            }
        }
    }

    private fun assertUncertainAcceptedFailure(code: String?, details: kotlinx.serialization.json.JsonObject?, requestId: String) {
        assertEquals("GATEWAY_OUTCOME_UNKNOWN", code)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("YES"), details?.get("remote_acceptance"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(requestId), details?.get("server_request_id"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("generation-$requestId"), details?.get("generation_id"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details?.get("requires_reconciliation"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details?.get("request_replay_allowed"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details?.get("logical_continuation_allowed"))
        assertFalse(requireNotNull(details).containsKey("cause_types"))
        val failure = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed("Remote operation must be reconciled", errorCode = code, failureDetails = details)
        assertEquals(null, dev.chungjungsoo.gptmobile.data.agent.GitHubTaskRecovery.delayMillis(failure, 0, false))
        val classified = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.fromProvider(failure.message, code, details)
        assertFalse(classified.retryAllowed)
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.YES, classified.remoteAcceptance)
        assertEquals(requestId, classified.serverRequestId)
        assertEquals(false, classified.generationCompleted)
        assertEquals(false, classified.requestReplayAllowed)
        val receipt = dev.chungjungsoo.gptmobile.data.diagnostics.ProviderFailureReceipt.from(
            dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "profile", name = "Selected", model = "fixture"),
            "primary",
            failure
        )
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.RemoteRequestAcceptance.YES, receipt.remoteAcceptance)
        assertEquals(requestId, receipt.serverRequestId)
        assertEquals("generation-$requestId", receipt.generationId)
        assertEquals(false, receipt.requestReplayAllowed)
        assertEquals(false, receipt.logicalContinuationAllowed)
    }

    private fun assertRetainedServerPrecheck(details: kotlinx.serialization.json.JsonObject?) {
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), details?.get("dispatched"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), details?.get("upstream_dispatched"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("precheck"), details?.get("upstream_failed_stage"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("PRECHECK_REJECTED"), details?.get("dispatch_state"))
    }

    @Test fun samplingRejectionAfterPossibleGatewayMutationDoesNotReplayEitherPhysicalTransport() = runTest {
        for (responses in listOf(false, true)) {
            for (serverTools in listOf(false, true)) {
                val bodies = mutableListOf<String>()
                withApi(
                    MockEngine { incoming ->
                        if (incoming.url.encodedPath.endsWith("gateway/capabilities")) {
                            respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Allow-Local-Tools"]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        } else {
                            assertEquals(serverTools.toString(), incoming.headers["X-Gateway-Allow-Local-Tools"])
                            bodies += (incoming.body as TextContent).text
                            if (bodies.size == 1) {
                                respond("""{"error":{"message":"Unsupported parameter: 'temperature' is not supported with this model."}}""", HttpStatusCode.BadRequest)
                            } else if (responses) {
                                respond("data: {\"type\":\"response.completed\",\"response\":{\"id\":\"r\",\"status\":\"completed\"}}\n\n", headers = headersOf(HttpHeaders.ContentType, "text/event-stream"))
                            } else {
                                respond("""{"choices":[{"message":{"content":"recovered"},"finish_reason":"stop"}]}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
                            }
                        }
                    }
                ) { api ->
                    val gatewayConfig = config.copy(extraHeaders = mapOf("X-Gateway-Allow-Local-Tools" to serverTools.toString()))
                    if (responses) {
                        val input = listOf(dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Check repository state.")))
                        val events = api.streamResponses(ResponsesRequest(model = "fixture", input = input, temperature = .4f, maxOutputTokens = 128), 5, gatewayConfig).toList()
                        assertEquals(serverTools, events.any { it is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent })
                    } else {
                        val chunks = api.streamChatCompletion(request.copy(temperature = .4f, maxTokens = 128), 5, gatewayConfig).toList()
                        assertEquals(serverTools, chunks.any { it.error != null })
                    }
                    assertEquals(if (serverTools) 1 else 2, bodies.size)
                    val first = NetworkClient.openAIJson.parseToJsonElement(bodies.first()).jsonObject
                    assertTrue(first.containsKey("temperature"))
                    if (!serverTools) assertFalse(NetworkClient.openAIJson.parseToJsonElement(bodies.last()).jsonObject.containsKey("temperature"))
                    bodies.forEach { assertEquals("\"fixture\"", NetworkClient.openAIJson.parseToJsonElement(it).jsonObject["model"].toString()) }
                }
            }
        }
    }

    @Test fun initialGatewayDiscoveryFailureNeverDispatchesAnUnisolatedModelRequest() = runTest {
        for (status in listOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.Forbidden)) {
            val paths = mutableListOf<String>()
            withApi(
                MockEngine { incoming ->
                    paths += incoming.url.encodedPath
                    respond("unavailable", status)
                }
            ) { api ->
                val isolated = config.copy(extraHeaders = mapOf("X-Gateway-Delegated-Worker" to "true", "X-Gateway-Allow-Local-Tools" to "false"))
                val chunks = api.streamChatCompletion(request, 5, isolated).toList()
                assertTrue(chunks.last().error?.message.orEmpty().contains("GATEWAY_CAPABILITY_UNAVAILABLE"))
                // Only an unavailable Gateway earns one metadata recheck; a refusal is final.
                val probes = if (status == HttpStatusCode.ServiceUnavailable) 2 else 1
                assertEquals(List(probes) { "/v1/gateway/capabilities" }, paths)
            }
        }
    }

    @Test fun terminalJobConflictReadsItsSavedResultOnceWithoutRepeatingInferenceOrTools() = runTest {
        val paths = mutableListOf<String>()
        val gatewayConfig = config.copy(extraHeaders = mapOf("X-Gateway-Job-ID" to "saved-job", "X-Gateway-Allow-Local-Tools" to "true"))
        withApi(
            MockEngine { incoming ->
                paths += incoming.url.encodedPath
                when {
                    incoming.url.encodedPath.endsWith("gateway/capabilities") -> respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Job-ID","X-Gateway-Allow-Local-Tools"]}""")
                    incoming.url.encodedPath.endsWith("chat/completions") -> respond("""{"error":{"code":"terminal_job_not_resumable","message":"Job already ended","job_id":"saved-job","dispatch_state":"not_dispatched"}}""", HttpStatusCode.Conflict)
                    else -> {
                        assertEquals("/v1/gateway/jobs/saved-job/result", incoming.url.encodedPath)
                        assertEquals(io.ktor.http.HttpMethod.Get, incoming.method)
                        respond("""{"job_id":"saved-job","status":"completed","content":"Retained answer","result_quality":"complete","completed_at":1793844300.182,"job":{"model":"fixture"},"result":{"model":"fixture","choices":[{"message":{"content":"Retained answer"},"finish_reason":"stop"}]}}""")
                    }
                }
            }
        ) { api ->
            val chunks = api.streamChatCompletion(request, 5, gatewayConfig).toList()
            assertEquals("Retained answer", chunks.single { it.choices != null }.choices!!.single().effectiveDelta.content)
            assertTrue(chunks.none { it.error != null })
            assertEquals("saved-job", chunks.single { it.choices != null }.gatewayMetadata?.jobId)
            assertTrue(chunks.single { it.choices != null }.gatewayMetadata?.transportVerified == true)
            assertEquals("completed", chunks.single { it.choices != null }.gatewayMetadata?.terminalStatus)
            assertEquals(listOf("/v1/gateway/capabilities", "/v1/chat/completions", "/v1/gateway/jobs/saved-job/result"), paths)
        }
    }

    @Test fun incompleteFailedMismatchedOrToolOnlyTerminalReceiptsNeverReplayWork() = runTest {
        for (kind in listOf("partial", "failed", "tool_calls", "model_changed", "wrong_job", "missing")) {
            var posts = 0
            var reads = 0
            withApi(
                MockEngine { incoming ->
                    when {
                        incoming.url.encodedPath.endsWith("gateway/capabilities") -> respond("""{"gatewayVersion":"15.0.0","accepted_request_headers":["X-Gateway-Job-ID","X-Gateway-Allow-Local-Tools"]}""")
                        incoming.url.encodedPath.endsWith("chat/completions") -> {
                            posts++
                            respond("""{"error":{"code":"terminal_job_not_resumable","message":"Job already ended","job_id":"saved-job"}}""", HttpStatusCode.Conflict)
                        }
                        else -> {
                            reads++
                            assertEquals(io.ktor.http.HttpMethod.Get, incoming.method)
                            val tool = if (kind == "tool_calls") """, "tool_calls":[{"id":"already-issued","type":"function","function":{"name":"mutate","arguments":"{}"}}]""" else ""
                            val status = if (kind == "failed") "failed" else "completed"
                            val quality = if (kind == "partial") "partial" else "complete"
                            val model = if (kind == "model_changed") "other-model" else "fixture"
                            val id = if (kind == "wrong_job") "unrelated-job" else "saved-job"
                            respond("""{"job_id":"$id","status":"$status","content":"Retained text","result_quality":"$quality","result":{"model":"$model","choices":[{"message":{"content":"Retained text"$tool}}]}}""", if (kind == "missing") HttpStatusCode.NotFound else HttpStatusCode.OK)
                        }
                    }
                }
            ) { api ->
                val chunks = api.streamChatCompletion(request, 5, config.copy(extraHeaders = mapOf("X-Gateway-Job-ID" to "saved-job", "X-Gateway-Allow-Local-Tools" to "true"))).toList()
                assertEquals(kind, 1, posts)
                assertEquals(kind, 1, reads)
                assertEquals(kind, "TERMINAL_JOB_NOT_RESUMABLE", chunks.last().error?.code)
                assertEquals(kind, kotlinx.serialization.json.JsonPrimitive("TERMINAL_JOB_NOT_RESUMABLE"), chunks.last().error?.failureDetails?.get("recovery_code"))
                assertEquals(kind, kotlinx.serialization.json.JsonPrimitive(409), chunks.last().error?.failureDetails?.get("recovery_http_status"))
                assertEquals(kind, false, chunks.last().error?.retryable)
                assertTrue(kind, chunks.none { it.choices.orEmpty().any { choice -> !choice.effectiveDelta.toolCalls.isNullOrEmpty() || choice.finishReason == "stop" } })
                assertEquals(kind, kind in setOf("partial", "failed", "tool_calls"), chunks.any { chunk -> chunk.choices.orEmpty().any { !it.effectiveDelta.content.isNullOrBlank() } })
            }
        }
    }

    @Test fun gatewayObservationsRequireHeaderProofAndRequestSnapshotSurvivesBothResponseFormats() = runTest {
        for (stream in listOf(false, true)) {
            for (verified in listOf(false, true)) {
                val provenance = """"gateway_provenance":{"schema_version":1,"origin":"BACKEND_RESPONSE","requested_model":"fixture","reported_model":"fixture","model_identity":"MATCHED","http_status":200},"gateway_timing":{"measurement_scope":"physical_backend_request","backend_first_output_ms":5,"delivery_mode":"completion_buffered"},"gateway_delivery":{"measurement_scope":"gateway_asgi_stream","delivery_mode":"completion_buffered","first_event_submit_ms":1,"first_event_send_completed_ms":2}"""
                val packet = if (stream) """{"choices":[{"delta":{"content":"answer"},"finish_reason":"stop"}],$provenance}""" else """{"choices":[{"message":{"content":"answer"},"finish_reason":"stop"}],$provenance}"""
                val body = if (stream) "data: $packet\n\ndata: [DONE]\n\n" else packet
                val headers = io.ktor.http.Headers.build {
                    append(HttpHeaders.ContentType, if (stream) "text/event-stream" else "application/json")
                    if (verified) append("X-Gateway-Instance-ID", "a".repeat(32))
                }
                withApi(MockEngine { respond(body, headers = headers) }) { api ->
                    val selected = config.copy(apiUrl = "https://stream-$stream-verified-$verified.$fixtureHost/v1/", profileRevision = "b".repeat(64), configuredProfileReasoning = false)
                    val chunks = api.streamChatCompletion(request.copy(stream = stream), 5, selected).toList()
                    assertEquals("answer", chunks.flatMap { it.choices.orEmpty() }.mapNotNull { it.effectiveDelta.content }.joinToString(""))
                    assertEquals(verified, chunks.any { it.gatewayProvenance != null })
                    assertEquals(verified, chunks.any { it.gatewayTiming != null })
                    assertEquals(verified, chunks.any { it.gatewayDeliveryTiming != null })
                    assertTrue(chunks.any { it.providerResponseTiming?.firstParsedPayloadMs != null })
                    assertTrue(chunks.any { it.reasoningControlReceipt?.profileRevision == "b".repeat(64) && it.reasoningControlReceipt?.configuredProfileReasoning == false })
                    assertTrue(chunks.none { it.error != null })
                }
            }
        }
    }

    private suspend fun withApi(engine: MockEngine, block: suspend (OpenAIAPI) -> Unit) {
        val client = HttpClient(engine) { install(HttpTimeout) }
        val wrapper = mockk<NetworkClient>()
        every { wrapper() } returns client
        every { wrapper.gatewayReadClient() } returns client
        try {
            block(OpenAIAPIImpl(wrapper))
        } finally {
            client.close()
        }
    }

    private fun transportTurns() = listOf(ConversationTurn(MessageV2(content = "Saved task", platformType = null), null, isCurrentTurn = true))

    private fun transportEncoder() = object : ProviderAttachmentEncoder(null as android.content.Context?) {
        override fun gatewayPerformanceHeaders(): Map<String, String> = emptyMap()
        override suspend fun openAIChatMessages(turns: List<ConversationTurn>, systemPrompt: String?): List<ChatMessage> = request.messages
        override suspend fun responsesInput(turns: List<ConversationTurn>, platformUid: String) = listOf(
            dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputMessage("user", dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponseInputContent.text("Saved prompt"))
        )
    }

    @Test fun malformedChunkAfterUsableTextDegradesTheStreamAndDoesNotCommitTools() = runTest {
        val body = """
            data: {"choices":[{"delta":{"content":"Retained answer."}}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call","type":"function","function":{"name":"lookup","arguments":"{}"}}]}}]}

            data: {malformed

            data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}

            data: [DONE]

        """.trimIndent()
        withApi(MockEngine { respond(body, headers = headersOf(HttpHeaders.ContentType, "text/event-stream")) }) { api ->
            val chunks = api.streamChatCompletion(request, 5, config).toList()
            assertEquals("Retained answer.", chunks.flatMap { it.choices.orEmpty() }.mapNotNull { it.effectiveDelta.content }.joinToString(""))
            assertEquals("STREAM_DEGRADED", chunks.last().error?.code)
            assertFalse(chunks.any { it.streamFinished })
            assertFalse(chunks.flatMap { it.choices.orEmpty() }.any { it.finishReason == "tool_calls" })
        }
    }
}
