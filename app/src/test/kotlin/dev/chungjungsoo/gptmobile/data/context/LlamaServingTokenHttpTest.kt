package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.prepareMeasuredModelOutput
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaServingTokenHttpTest {
    @Test fun servingTokenizerUsesTheExactPrivateRouteAndRechecksItsRuntimeOnCacheHits() = runBlocking {
        val payload = """{"model":"selected","messages":[{"role":"user","content":"retained task"}],"tools":[{"type":"function","function":{"name":"read_source"}}],"chat_template_kwargs":{"enable_thinking":false},"max_tokens":512}"""
        val requests = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                requests += request.method.value + " " + request.url.encodedPath
                assertEquals("selected", request.url.parameters["model"])
                assertEquals("false", request.url.parameters["autoload"])
                when (request.url.encodedPath) {
                    "/prefix/props" -> respond("""{"model_alias":"selected","build_info":"fixture-build","chat_template":"template","chat_template_tool_use":"tools-template","default_generation_settings":{"n_ctx":4096}}""")
                    "/prefix/v1/chat/completions/input_tokens" -> {
                        assertEquals(HttpMethod.Post, request.method)
                        assertEquals(payload, (request.body as TextContent).text)
                        respond("""{"object":"response.input_tokens","input_tokens":100}""")
                    }
                    else -> error("An unrelated endpoint was requested")
                }
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http })
            val config = ProviderRequestConfig("http://127.0.0.1:29879/prefix/v1", null, providerType = "LLAMA")
            val capacity = requireNotNull(repository.discover(config, "selected"))
            val first = requireNotNull(repository.measureRequest(payload, config, "selected", capacity) {})
            assertEquals(TokenMeasurementKind.SERVING_TOKENIZER, first.measurement.kind)
            assertEquals(first, repository.measureRequest(payload, config, "selected", capacity) {})
            assertEquals(listOf("GET /prefix/props", "POST /prefix/v1/chat/completions/input_tokens", "GET /prefix/props", "GET /prefix/props"), requests)
        }
    }

    @Test fun aToolTemplateChangeDuringCountingRejectsThePreparedRequest() {
        var reads = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath == "/props") {
                    reads++
                    val tools = if (reads == 1) "first-tools" else "different-tools"
                    respond("""{"model_alias":"selected","build_info":"fixture-build","chat_template":"template","chat_template_tool_use":"$tools","default_generation_settings":{"n_ctx":4096}}""")
                } else {
                    assertEquals("/v1/chat/completions/input_tokens", request.url.encodedPath)
                    respond("""{"object":"response.input_tokens","input_tokens":100}""")
                }
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http })
            val config = ProviderRequestConfig("http://127.0.0.1:29878/v1", null, providerType = "LLAMA")
            val capacity = runBlocking { requireNotNull(repository.discover(config, "selected")) }
            assertThrows(IllegalStateException::class.java) {
                runBlocking { repository.measureRequest("""{"model":"selected","messages":[]}""", config, "selected", capacity) {} }
            }
            assertEquals(2, reads)
        }
    }

    @Test fun revokedAuthorityCannotPostThePromptToTheTokenizer() {
        val requests = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                requests += request.url.encodedPath
                assertEquals("/props", request.url.encodedPath)
                respond("""{"model_alias":"selected","build_info":"fixture-build","chat_template":"template","default_generation_settings":{"n_ctx":4096}}""")
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http })
            val config = ProviderRequestConfig("http://127.0.0.1:29877/v1", null, providerType = "LLAMA")
            val capacity = runBlocking { requireNotNull(repository.discover(config, "selected")) }
            assertThrows(SecurityException::class.java) {
                runBlocking { repository.measureRequest("""{"model":"selected","messages":[]}""", config, "selected", capacity) { throw SecurityException("authority revoked") } }
            }
            assertEquals(listOf("/props"), requests)
        }
    }

    @Test fun explicitModelReplacementCannotFallBackToStaleEstimatedAdmission() {
        for (field in listOf("model_alias", "model")) {
            rejectsFreshMetadata("""{"$field":"different-model","build_info":"fixture-build","chat_template":"template","default_generation_settings":{"n_ctx":4096}}""")
        }
    }

    @Test fun sleepingOrUnconfirmedLoadedAllocationCannotFallBackToStaleAdmission() {
        for (metadata in listOf(
            """{"model_alias":"selected","is_sleeping":true,"build_info":"fixture-build","chat_template":"template","default_generation_settings":{"n_ctx":4096}}""",
            """{"model_alias":"selected","build_info":"fixture-build","chat_template":"template"}""",
            """{"model_alias":"selected","build_info":"fixture-build","chat_template":"template","default_generation_settings":{"n_ctx":0}}""",
            """{"build_info":"fixture-build","chat_template":"template","default_generation_settings":{"n_ctx":4096}}"""
        )) {
            rejectsFreshMetadata(metadata)
        }
    }

    private fun rejectsFreshMetadata(changed: String) {
        var reads = 0
        var posts = 0
        HttpClient(
            MockEngine { request ->
                when (request.url.encodedPath) {
                    "/props" -> {
                        reads++
                        respond(if (reads == 1) observedMetadata else changed)
                    }
                    "/v1/chat/completions/input_tokens" -> {
                        posts++
                        respond("""{"object":"response.input_tokens","input_tokens":100}""")
                    }
                    else -> error("No inference or unrelated endpoint may be requested")
                }
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http })
            val config = ProviderRequestConfig("http://127.0.0.1:29876/v1", null, providerType = "LLAMA")
            val capacity = runBlocking { requireNotNull(repository.discover(config, "selected")) }
            val rejected = assertThrows(IllegalStateException::class.java) { runBlocking { prepareAdmission(repository, config, capacity) } }
            assertTrue(rejected.message.orEmpty().startsWith("REQUEST_IDENTITY_CHANGED:"))
            assertEquals(2, reads)
            assertEquals(1, posts)
            // The old positive observation must not survive this contradiction.
            runBlocking { repository.discover(config, "selected") }
            assertEquals(3, reads)
        }
    }

    @Test fun aPositivelyRefreshedDifferentRuntimeRejectsTheEarlierCapacityBeforeCounting() {
        var now = 0L
        var reads = 0
        HttpClient(
            MockEngine { request ->
                assertEquals("/props", request.url.encodedPath)
                reads++
                respond(if (reads == 1) observedMetadata else observedMetadata.replace("fixture-build", "new-build"))
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http }, now = { now })
            // Gateway runtime observations are shared by authenticated route, not profile UID.
            // Keep this direct-runtime fixture separate from GatewayModelAdmissionTest.
            val config = ProviderRequestConfig("http://127.0.0.1:29873/v1", null, providerType = "LLAMA")
            val old = runBlocking { requireNotNull(repository.discover(config, "selected")) }
            now = 300_001
            val refreshed = runBlocking { requireNotNull(repository.discover(config, "selected")) }
            assertTrue(refreshed.fingerprint != old.fingerprint)
            val rejected = assertThrows(IllegalStateException::class.java) { runBlocking { prepareAdmission(repository, config, old) } }
            assertTrue(rejected.message.orEmpty().startsWith("REQUEST_IDENTITY_CHANGED:"))
            assertEquals(2, reads)
        }
    }

    @Test fun transientMetadataUnavailabilityRetainsOnlyTheConservativeEstimate() = runBlocking {
        var reads = 0
        HttpClient(
            MockEngine { request ->
                when (request.url.encodedPath) {
                    "/props" -> {
                        reads++
                        if (reads == 1) respond(observedMetadata) else respond("unavailable", io.ktor.http.HttpStatusCode.ServiceUnavailable)
                    }
                    "/v1/chat/completions/input_tokens" -> respond("""{"object":"response.input_tokens","input_tokens":100}""")
                    else -> error("No inference or unrelated endpoint may be requested")
                }
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http })
            val config = ProviderRequestConfig("http://127.0.0.1:29874/v1", null, providerType = "LLAMA")
            val capacity = requireNotNull(repository.discover(config, "selected"))
            val admitted = prepareAdmission(repository, config, capacity)
            assertEquals(TokenMeasurementKind.UTF8_ESTIMATE, admitted.receipt.measurement)
            assertEquals(null, admitted.receipt.servingTokenMeasurement)
            assertTrue(admitted.receipt.safetyTokens >= 256L)
            assertEquals(2, reads)
        }
    }

    private suspend fun prepareAdmission(repository: LlamaCapacityRepository, config: ProviderRequestConfig, capacity: CapacitySnapshot): PreparedModelRequest {
        val root = Json.parseToJsonElement("""{"model":"selected","messages":[{"role":"user","content":"retained task"}],"max_tokens":512}""").jsonObject
        val (output, counted) = prepareMeasuredModelOutput(root, "LLAMA", 512, capacity, CapacityAdmissionObservation(capacity), 1) { payload ->
            repository.measureRequest(payload, config, "selected", capacity) {}
        }
        val payload = output.root.toString()
        return RequestAdmission.prepare(payload, "primary", capacity, counted?.forRequest(payload, capacity.fingerprint) ?: RequestAdmission.estimate(payload), output.allowance.tokens, "permission", servingTokenMeasurement = counted)
    }

    private val observedMetadata = """{"model_alias":"selected","build_info":"fixture-build","chat_template":"template","default_generation_settings":{"n_ctx":4096}}"""
}
