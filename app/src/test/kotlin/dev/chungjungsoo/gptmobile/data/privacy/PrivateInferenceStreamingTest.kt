package dev.chungjungsoo.gptmobile.data.privacy

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.ModelRequestPreparation
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateInferenceStreamingTest {
    @Test
    fun verifiedRouteAdmitsShortNameProtocolCollisionWithoutSendingTheOriginalName() = runBlocking {
        val fixture = Fixture(input = "My name is An.", categories = setOf(PrivacyCategory.IDENTITIES))
        fixture.serve({ exchange, token ->
            exchange.startStream()
            exchange.responseBody.use { it.write((frame("Hello $token.") + "data: [DONE]\n\n").toByteArray()) }
        }) {
            val events = withTimeout(5_000) { fixture.events() }
            assertEquals("Hello An.", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(1, fixture.calls.get())
            assertEquals(ProviderEvent.Completed, events.last())
            val messages = requireNotNull(fixture.wire)["messages"] as JsonArray
            assertFalse(messages.last().jsonObject["content"]!!.jsonPrimitive.content.contains("An"))
            assertTrue(messages.first().jsonObject["content"]!!.jsonPrimitive.content.contains("an amount"))
            assertEquals(JsonPrimitive(1), fixture.finalWireReceipt?.get("validated_app_owned_public_suffixes"))
        }
    }

    @Test
    fun privateRouteMasksSystemAndEveryHistoryRoleBeforeSerialization() = runBlocking {
        val fixture = Fixture(withHistory = true)
        fixture.serve({ exchange, token ->
            exchange.startStream()
            exchange.responseBody.use { it.write((frame(token) + "data: [DONE]\n\n").toByteArray()) }
        }) {
            val events = fixture.events()
            assertEquals(ProviderEvent.Completed, events.last())
            assertEquals(SECRET, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            val body = requireNotNull(fixture.wire)
            assertFalse(body.toString().contains(SECRET))
            assertFalse(body.containsKey("tools"))
            val messages = (body.getValue("messages") as JsonArray).map { it.jsonObject }
            assertEquals(listOf("system", "user", "assistant", "user"), messages.map { it.getValue("role").jsonPrimitive.content })
            val marker = messages.last().getValue("content").jsonPrimitive.content.removePrefix("value=")
            assertTrue(marker.startsWith("[PRIVATE_"))
            assertTrue(messages.all { marker in it.getValue("content").jsonPrimitive.content })
        }
    }

    @Test
    fun ineligibleDecisionCannotDispatchEvenWhenARouteIsPresent() = runBlocking {
        val fixture = Fixture(eligible = false)
        fixture.serve({ _, _ -> error("Unexpected private transmission") }) {
            val failure = fixture.events().filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("PRIVACY_PROVIDER_INELIGIBLE", failure.errorCode)
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
            assertEquals(0, fixture.calls.get())
        }
    }

    @Test
    fun privateRouteRejectsChangedMaskedPayloadBeforeSendingAnyBytes() = runBlocking {
        val fixture = Fixture()
        fixture.modifyWire = { it.replace("\"messages\"", "\"tools\"") }
        fixture.serve({ _, _ -> error("Unexpected private transmission") }) {
            val failure = fixture.events().filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("DISPATCH_POLICY_CHANGED", failure.errorCode)
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
            assertEquals(0, fixture.calls.get())
        }
    }

    @Test
    fun verifiedCloudRoutePublishesOnlyRestoredTextBeforeUpstreamCompletion() = runBlocking {
        val gate = CountDownLatch(1)
        val fixture = Fixture()
        fixture.serve({ exchange, token ->
            exchange.startStream()
            exchange.responseBody.use { output ->
                output.write(frame("Answer: " + token.dropLast(1)).toByteArray())
                output.flush()
                check(gate.await(5, TimeUnit.SECONDS))
                output.write((frame("]") + "data: [DONE]\n\n").toByteArray())
            }
        }) {
            val events = mutableListOf<ProviderEvent>()
            withTimeout(5_000) {
                fixture.collect { event ->
                    events += event
                    if (event is ProviderEvent.TextDelta) {
                        assertFalse(event.text.contains("[PRIVATE_"))
                        gate.countDown()
                    }
                    if (event == ProviderEvent.Completed) {
                        val evidence = requireNotNull(fixture.proof?.streamSnapshot())
                        assertEquals(JsonPrimitive(true), evidence["completed"])
                        assertEquals(JsonPrimitive("INCREMENTAL"), evidence["delivery_mode"])
                        assertTrue(evidence.containsKey("first_restored_answer_ms"))
                    }
                }
            }
            assertEquals("Answer: $SECRET", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(1, fixture.calls.get())
            assertTrue(events.last() == ProviderEvent.Completed)
            assertEquals(ProviderUsagePhase.FINAL, events.filterIsInstance<ProviderEvent.Usage>().last().phase)
            assertTrue(fixture.configRevision.endsWith(":privacy-7"))
            assertEquals(JsonPrimitive(true), fixture.wire?.get("stream"))
            assertFalse(requireNotNull(fixture.wire).toString().contains(SECRET))
        }
    }

    @Test
    fun permissionRevisionChangedAfterFirstTextStopsTheVerifiedStreamWithoutReplay() = runBlocking {
        val gate = CountDownLatch(1)
        val fixture = Fixture()
        fixture.serve({ exchange, token ->
            exchange.startStream()
            exchange.responseBody.use { output ->
                output.write(frame("safe prefix ").toByteArray())
                output.flush()
                check(gate.await(5, TimeUnit.SECONDS))
                output.write((frame(token) + "data: [DONE]\n\n").toByteArray())
            }
        }) {
            val events = mutableListOf<ProviderEvent>()
            fixture.collect { event ->
                events += event
                if (event is ProviderEvent.TextDelta) {
                    fixture.state = fixture.state.copy(revision = 8)
                    gate.countDown()
                }
            }
            assertEquals("safe prefix ", events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertEquals("DISPATCH_POLICY_CHANGED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertFalse(ProviderEvent.Completed in events)
            assertEquals(1, fixture.calls.get())
        }
    }

    @Test
    fun malformedOwnedMarkerFailsWithoutPublishingItOrRequestingAnUnmaskedRetry() = runBlocking {
        val fixture = Fixture()
        fixture.serve({ exchange, token ->
            exchange.startStream()
            exchange.responseBody.use { it.write((frame(token.replace("_CUSTOM_", "_PERSON_")) + "data: [DONE]\n\n").toByteArray()) }
        }) {
            val events = fixture.events()
            assertTrue(events.none { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
            assertEquals("PRIVACY_OUTPUT_PROTOCOL_INVALID", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
            assertEquals(1, fixture.calls.get())
            assertFalse(requireNotNull(fixture.proof?.streamSnapshot()).toString().contains(SECRET))
        }
    }

    @Test
    fun privateGatewayMustBindTheSelectedModelAndProviderWithoutAmbiguousOrLegacyMetadata() {
        val profile = PlatformV2(uid = "local", name = "Local", compatibleType = ClientType.LLAMA, model = "selected", apiUrl = "http://127.0.0.1:8090/v1")
        val binding = "a".repeat(64)
        val catalog = Json.parseToJsonElement("""{"protocol":"private-local-text-v2","models":["selected"],"bindings":{"selected":"$binding"},"provider_kind":"LLAMA"}""").jsonObject
        val route = requireNotNull(VerifiedPrivateRoute.gatewayRoute(profile, catalog))
        assertEquals(binding, route.gatewayBinding)
        assertEquals("http://127.0.0.1:8090/gateway/privacy/inference", route.url)
        for (replacement in listOf(
            "provider_kind" to JsonPrimitive("OLLAMA"),
            "protocol" to JsonPrimitive("private-local-text-v1"),
            "models" to JsonArray(listOf(JsonPrimitive("selected"), JsonPrimitive("selected"))),
            "bindings" to JsonObject(mapOf("other" to JsonPrimitive(binding))),
            "bindings" to JsonObject(mapOf("selected" to JsonPrimitive("invalid")))
        )) {
            assertEquals(null, VerifiedPrivateRoute.gatewayRoute(profile, JsonObject(catalog + replacement)))
        }
    }

    @Test
    fun ordinaryGatewayPathCannotReceivePrivateInference() = runBlocking {
        val fixture = Fixture(ClientType.LLAMA, routePath = "/v1/chat/completions")
        fixture.serve({ _, _ -> error("The ordinary route cannot receive a private prompt") }) {
            val failure = fixture.events().filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("PRIVACY_PROVIDER_INELIGIBLE", failure.errorCode)
            assertEquals(0, fixture.calls.get())
        }
    }

    @Test
    fun gatewayCompletionContractIsExplicitlyBufferedAndRestoresWithTheSameProof() = runBlocking {
        val fixture = Fixture(ClientType.LLAMA, routePath = VerifiedPrivateRoute.GATEWAY_PATH)
        fixture.serve({ exchange, token ->
            val bytes = JsonObject(mapOf("text" to JsonPrimitive("Answer: $token"))).toString().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }) {
            val events = fixture.events()
            assertEquals("Answer: $SECRET", events.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertEquals(JsonPrimitive("COMPLETION_BUFFERED_ENDPOINT"), requireNotNull(fixture.proof?.streamSnapshot())["delivery_mode"])
            assertEquals(null, fixture.wire?.get("stream"))
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    @Test
    fun retrievalWorkloadHeaderIsScopedToTheVerifiedGatewayEndpoint() = runBlocking {
        for ((role, expected) in listOf("retrieval-extract" to "retrieval", "retrieval-review" to "verification", "primary" to null)) {
            for (kind in listOf(ClientType.LLAMA, ClientType.OLLAMA, ClientType.OPENAI)) {
                val fixture = Fixture(kind, requestRole = role, routePath = VerifiedPrivateRoute.GATEWAY_PATH)
                fixture.serve({ exchange, token ->
                    assertEquals(if (kind == ClientType.OPENAI) null else expected, exchange.requestHeaders.getFirst("X-Melo-Workload"))
                    assertEquals(if (kind == ClientType.OPENAI) null else "a".repeat(64), exchange.requestHeaders.getFirst(VerifiedPrivateRoute.GATEWAY_HEADER))
                    if (kind == ClientType.OPENAI) {
                        exchange.startStream()
                        exchange.responseBody.use { it.write((frame("Answer: $token") + "data: [DONE]\n\n").toByteArray()) }
                    } else {
                        val bytes = JsonObject(mapOf("text" to JsonPrimitive("Answer: $token"))).toString().toByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.use { it.write(bytes) }
                    }
                }) {
                    assertEquals(ProviderEvent.Completed, fixture.events().last())
                    assertFalse(requireNotNull(fixture.wire).containsKey("workload"))
                }
            }
        }
    }

    @Test
    fun changedApprovalAtThePhysicalBoundarySendsNoInferenceBody() = runBlocking {
        val fixture = Fixture()
        fixture.routingAllowed = false
        fixture.serve({ _, _ -> error("No request should have reached this endpoint") }) {
            val events = fixture.events()
            assertEquals(0, fixture.calls.get())
            val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("DISPATCH_POLICY_CHANGED", failure.errorCode)
            assertEquals("BLOCKED", failure.taskOutcome)
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive("provider_admission"), failure.failureDetails?.get("failed_stage"))
            assertTrue(events.none { it is ProviderEvent.TextDelta || it == ProviderEvent.Completed })
        }
    }

    @Test
    fun failedAnthropicStreamNeverPromotesInitialZeroOutputUsageToFinal() = runBlocking {
        val fixture = Fixture(ClientType.ANTHROPIC)
        val seen = CountDownLatch(1)
        fixture.serve({ exchange, _ ->
            exchange.startStream()
            exchange.responseBody.use { output ->
                val initial = "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":11,\"output_tokens\":0}}}\n\n"
                val answer = "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"partial answer\"}}\n\n"
                output.write((initial + answer).toByteArray())
                output.flush()
                check(seen.await(5, TimeUnit.SECONDS))
            }
        }) {
            val events = mutableListOf<ProviderEvent>()
            fixture.collect { event ->
                events += event
                if (event is ProviderEvent.TextDelta) seen.countDown()
            }
            val usage = events.filterIsInstance<ProviderEvent.Usage>()
            assertTrue(usage.isNotEmpty())
            assertTrue(usage.all { it.phase == ProviderUsagePhase.INTERIM && it.cumulative })
            assertTrue(events.any { it is ProviderEvent.TextDelta })
            assertTrue(events.any { it is ProviderEvent.Failed })
            assertFalse(ProviderEvent.Completed in events)
            assertEquals(1, fixture.calls.get())
        }
    }

    @Test
    fun cloudWireRequestsStreamingWhileRetainingOpenRouterRoutingAndCacheGates() {
        val route = VerifiedPrivateRoute("https://example.invalid/chat/completions", ClientType.OPENROUTER, upstream = "approved/only")
        val wire = PrivateInferenceSession.wireBody(route, "model", JsonArray(emptyList()), 123)
        assertEquals(JsonPrimitive(true), wire["stream"])
        assertEquals(JsonPrimitive(true), wire["stream_options"]?.jsonObject?.get("include_usage"))
        assertEquals(JsonPrimitive(false), wire["provider"]?.jsonObject?.get("allow_fallbacks"))
        assertEquals(JsonArray(listOf(JsonPrimitive("approved/only"))), wire["provider"]?.jsonObject?.get("only"))
        assertEquals(JsonPrimitive(true), wire["provider"]?.jsonObject?.get("zdr"))
        assertEquals(JsonPrimitive("deny"), wire["provider"]?.jsonObject?.get("data_collection"))
    }

    private class Fixture(
        private val kind: ClientType = ClientType.OPENAI,
        private val input: String = "value=$SECRET",
        categories: Set<PrivacyCategory> = setOf(PrivacyCategory.CUSTOM),
        private val requestRole: String? = null,
        private val routePath: String = "/",
        private val withHistory: Boolean = false,
        private val eligible: Boolean = true
    ) {
        private val store = mockk<PrivacyModeStore>()
        private val verifier = mockk<PrivacyProviderVerifier>()
        private val preparation = mockk<ModelRequestPreparation>()
        private lateinit var session: PrivateInferenceSession
        val calls = AtomicInteger()

        @Volatile var state = PrivacyModeState(true, categories, 7)
        var proof: PrivateDispatchContext? = null
        var finalWireReceipt: JsonObject? = null
        var wire: JsonObject? = null
        var configRevision = ""
        var routingAllowed = true
        var modifyWire: (String) -> String = { it }

        init {
            every { store.effectiveSnapshot(true) } answers { state }
            coEvery { store.privateTerms() } returns listOf(SECRET)
            every { verifier.preparation } returns preparation
            every { verifier.http } returns OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(5, TimeUnit.SECONDS).build()
            coEvery { verifier.routingUnchanged(any(), any()) } answers { routingAllowed }
            coEvery { verifier.accountUnchanged(any(), any()) } returns true
            coEvery { preparation.prepareQueued(any(), any(), any(), any()) } coAnswers {
                proof = requireNotNull(currentCoroutineContext()[PrivateDispatchContext])
                val config = secondArg<ProviderRequestConfig>()
                assertFalse(config.allowToolRequests)
                configRevision = config.permissionRevision
                requireNotNull(currentCoroutineContext()[RequestAuthorizationGuard]).validate()
                finalWireReceipt = requireNotNull(proof).validate(firstArg(), config.permissionRevision)
                modifyWire(firstArg())
            }
        }

        suspend fun serve(handler: (HttpExchange, String) -> Unit, block: suspend () -> Unit) {
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/") { exchange ->
                calls.incrementAndGet()
                val payload = exchange.requestBody.use { it.readBytes().decodeToString() }
                wire = Json.parseToJsonElement(payload).jsonObject
                val messages = requireNotNull(wire)["messages"] as JsonArray
                val input = messages.last().jsonObject["content"]!!.jsonPrimitive.content
                val token = Regex("\\[PRIVATE_[a-f0-9]{32}_(?:CUSTOM|PERSON)_[0-9]+]").find(input)?.value ?: error("Expected protected fixture token")
                handler(exchange, token)
            }
            server.start()
            val url = "http://127.0.0.1:${server.address.port}$routePath"
            val local = kind == ClientType.LLAMA || kind == ClientType.OLLAMA
            val profile = PlatformV2(
                uid = "verified",
                name = "Private fixture",
                compatibleType = kind,
                model = "fixture",
                apiUrl = if (local) url.removeSuffix(routePath) else url,
                systemPrompt = if (withHistory) "system $SECRET" else null
            )
            val route = if (local) VerifiedPrivateRoute(url, kind, model = profile.model, gatewayBinding = "a".repeat(64)) else VerifiedPrivateRoute(url, kind)
            coEvery { verifier.verify(profile) } returns PrivacyProviderVerifier.Result(PrivacyProfileEligibility.Decision(eligible, "Fixture"), route)
            fun message(text: String) = MessageV2(content = text, platformType = null)
            val turns = buildList {
                if (withHistory) add(ConversationTurn(message("question $SECRET"), message("answer $SECRET"), false))
                add(ConversationTurn(message(input), null, true))
            }
            session = PrivateInferenceSession(verifier, store, profile, turns, RequestConstraints(requestRole = requestRole)) { "" }
            try {
                block()
            } finally {
                server.stop(0)
            }
        }

        suspend fun collect(action: suspend (ProviderEvent) -> Unit) = withContext(ConversationPrivacyContext(71, true) + RequestAuthorizationGuard("fixture-authority") {}) {
            session.streamRound(emptyList(), emptyList()).collect(action)
        }

        suspend fun events() = withContext(ConversationPrivacyContext(71, true) + RequestAuthorizationGuard("fixture-authority") {}) {
            session.streamRound(emptyList(), emptyList()).toList()
        }
    }

    companion object {
        private const val SECRET = "violet-copper-private-fixture"
        private fun frame(text: String) = "data: " + JsonObject(mapOf("choices" to JsonArray(listOf(JsonObject(mapOf("delta" to JsonObject(mapOf("content" to JsonPrimitive(text))))))))).toString() + "\n\n"

        private fun HttpExchange.startStream() {
            responseHeaders.add("Content-Type", "text/event-stream")
            sendResponseHeaders(200, 0)
        }
    }
}
