package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaServingTokenCounterTest {
    private val endpoint = "http://127.0.0.1:29990/proxy/v1"
    private val template = "observed template with tools"
    private val templates = buildJsonObject { put("chat_template", template) }
    private val runtime = RuntimeFingerprint("connection", "sha256:${researchHash(endpoint)}", "credential", "selected", "selected", "build", researchHash(template), "n_ctx=4096")
    private val capacity = CapacitySnapshot(runtime, 4096, provenance = CapacityProvenance.VERIFIED_ROUTE)
    private fun capability(capacity: CapacitySnapshot = this.capacity) = requireNotNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity, "selected", templates, true, false))
    private fun payload(text: String = "current source") = buildJsonObject {
        put("model", "selected")
        put(
            "messages",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("role", "user")
                        put("content", text)
                    }
                )
            )
        )
        put(
            "tools",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject { put("name", "read_source") })
                    }
                )
            )
        )
        put("chat_template_kwargs", buildJsonObject { put("enable_thinking", false) })
        put("max_tokens", 512)
    }.toString()

    @Test fun onlyTheObservedPrivateOriginModelAndTemplateCanSupplyTheCountingRoute() {
        assertEquals("http://127.0.0.1:29990/proxy/v1/chat/completions/input_tokens", capability().endpoint)
        for (route in listOf("https://provider.example/v1", "https://8.8.8.8/v1", "$endpoint?next=elsewhere", "$endpoint#fragment", "http://user@127.0.0.1/v1")) {
            assertNull(LlamaServingTokenCapability.verified(route, "selected", capacity.copy(fingerprint = runtime.copy(route = "sha256:${researchHash(route)}")), "selected", templates, true, false))
        }
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity, "other", templates, true, false))
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity, "selected", buildJsonObject { put("chat_template", "changed template") }, true, false))
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity, "selected", templates, false, false))
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity, "selected", templates, true, true))
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity.copy(provenance = CapacityProvenance.DECLARED), "selected", templates, true, false))
    }

    @Test fun countsTheExactWholeBodyAndBindsTheResultToFinalAdmission() = runBlocking {
        var authorizations = 0
        var requests = 0
        val payload = payload()
        val count = requireNotNull(
            LlamaServingTokenCounter { 0 }.measure(capability(), payload, { authorizations++ }, { url, body ->
                requests++
                assertEquals(capability().endpoint, url)
                assertEquals(payload, body)
                assertTrue((Json.parseToJsonElement(body) as JsonObject)["tools"] is JsonArray)
                """{"object":"response.input_tokens","input_tokens":3000}"""
            }, { runtime })
        )
        assertEquals(1, requests)
        assertEquals(3, authorizations)
        assertEquals(3000L, count.promptTokens)
        assertEquals(TokenMeasurementKind.SERVING_TOKENIZER, count.measurement.kind)
        assertEquals(750L, count.measurement.uncertaintyTokens)
        val request = RequestAdmission.prepare(payload, "primary", capacity, count.measurement, 346, "permission", servingTokenMeasurement = count)
        assertEquals(payload, request.dispatchPayload(runtime, "permission"))
        assertEquals(count, request.receipt.servingTokenMeasurement)
        assertThrows(IllegalArgumentException::class.java) { count.forRequest(payload("different"), runtime) }
        assertThrows(IllegalArgumentException::class.java) { count.forRequest(payload, runtime.copy(templateRevision = "changed")) }
        Unit
    }

    @Test fun unsupportedCountsAreNegativelyCachedAcrossDifferentBodies() = runBlocking {
        var now = 0L
        var calls = 0
        val counter = LlamaServingTokenCounter { now }
        val post: suspend (String, String) -> String? = { _, _ ->
            calls++
            null
        }
        assertNull(counter.measure(capability(), payload("one"), {}, post, { runtime }))
        assertNull(counter.measure(capability(), payload("two"), {}, post, { runtime }))
        assertEquals(1, calls)
        now = 15_001
        assertNull(counter.measure(capability(), payload("two"), {}, post, { runtime }))
        assertEquals(2, calls)
    }

    @Test fun unavailableFreshMetadataStillRechecksAuthorityBeforeAnyFallback() {
        var revoked = false
        assertThrows(SecurityException::class.java) {
            runBlocking {
                LlamaServingTokenCounter { 0 }.measure(
                    capability(),
                    payload(),
                    authorize = { if (revoked) throw SecurityException("revoked during metadata refresh") },
                    post = { _, _ -> """{"object":"response.input_tokens","input_tokens":100}""" },
                    currentRuntime = {
                        revoked = true
                        null
                    }
                )
            }
        }
    }

    @Test fun changedAuthorizationOrNetworkEpochCannotReuseAnEarlierCount() = runBlocking {
        var calls = 0
        val counter = LlamaServingTokenCounter { 0 }
        val post: suspend (String, String) -> String? = { _, _ ->
            calls++
            """{"object":"response.input_tokens","input_tokens":100}"""
        }
        for (scope in listOf("account-header-A|network-1", "account-header-A|network-1", "account-header-B|network-1", "account-header-B|network-2")) {
            assertNotNull(counter.measure(capability(), payload(), {}, post, { runtime }, scopeRevision = scope))
        }
        assertEquals(3, calls)
    }

    @Test fun aRepeatedExactBodyReusesOnlyItsCurrentRuntimeCountAndStillChecksAuthority() = runBlocking {
        var calls = 0
        var authorized = 0
        val counter = LlamaServingTokenCounter { 0 }
        val post: suspend (String, String) -> String? = { _, _ ->
            calls++
            """{"object":"response.input_tokens","input_tokens":100}"""
        }
        assertNotNull(counter.measure(capability(), payload(), { authorized++ }, post, { runtime }))
        assertNotNull(counter.measure(capability(), payload(), { authorized++ }, post, { runtime }))
        assertEquals(1, calls)
        assertEquals(5, authorized)
        val changed = runtime.copy(runtimeRevision = "new-build")
        assertNotNull(counter.measure(capability(capacity.copy(fingerprint = changed)), payload(), {}, post, { changed }))
        assertEquals(2, calls)
    }

    @Test fun aCachedCountCannotHideANewServingTemplate() = runBlocking {
        val counter = LlamaServingTokenCounter { 0 }
        var current = runtime
        var calls = 0
        val post: suspend (String, String) -> String? = { _, _ ->
            calls++
            """{"object":"response.input_tokens","input_tokens":100}"""
        }
        assertNotNull(counter.measure(capability(), payload(), {}, post, { current }))
        current = runtime.copy(templateRevision = "changed")
        assertThrows(IllegalStateException::class.java) { runBlocking { counter.measure(capability(), payload(), {}, post, { current }) } }
        assertEquals(1, calls)
    }

    @Test fun toolUseTemplatesAndSpecialTokensParticipateInRuntimeIdentity() {
        val withTools = JsonObject(templates + ("chat_template_tool_use" to JsonPrimitive("tool template")) + ("bos_token" to JsonPrimitive("<bos>")))
        val observed = capacity.copy(fingerprint = runtime.copy(templateRevision = LlamaServingTokenCapability.templateRevision(withTools)))
        assertNotNull(LlamaServingTokenCapability.verified(endpoint, "selected", observed, "selected", withTools, true, false))
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", capacity, "selected", withTools, true, false))
        val changed = JsonObject(withTools + ("chat_template_tool_use" to JsonPrimitive("different tool template")))
        assertNull(LlamaServingTokenCapability.verified(endpoint, "selected", observed, "selected", changed, true, false))
        assertEquals(LlamaServingTokenCapability.templateRevision(withTools), LlamaServingTokenCapability.templateRevision(JsonObject(withTools + ("observation_time" to JsonPrimitive(200)))))
    }

    @Test fun changedRuntimeOrRevokedAuthorityCannotProduceAReusableCount() {
        val response: suspend (String, String) -> String? = { _, _ -> """{"object":"response.input_tokens","input_tokens":100}""" }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { LlamaServingTokenCounter { 0 }.measure(capability(), payload(), {}, response, { runtime.copy(templateRevision = "changed") }) }
        }
        var posts = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                LlamaServingTokenCounter { 0 }.measure(capability(), payload(), { error("revoked") }, { _, _ ->
                    posts++
                    null
                }, { runtime })
            }
        }
        assertEquals(0, posts)
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking { LlamaServingTokenCounter { 0 }.measure(capability(), payload(), { if (++checks == 3) error("revoked after count") }, response, { runtime }) }
        }
    }

    @Test fun foreignModelsOversizedInputsAndMalformedCountsNeverQualify() = runBlocking {
        var posts = 0
        val counter = LlamaServingTokenCounter { 0 }
        val post: suspend (String, String) -> String? = { _, _ ->
            posts++
            null
        }
        assertNull(counter.measure(capability(), payload().replace("selected", "foreign"), {}, post, { runtime }))
        assertNull(counter.measure(capability(), payload("x".repeat(256 * 1024)), {}, post, { runtime }))
        assertEquals(0, posts)
        for (body in listOf("{}", """{"object":"response.input_tokens","input_tokens":"10"}""", """{"object":"response.input_tokens","input_tokens":-1}""", """{"object":"response.input_tokens","input_tokens":1048577}""", """{"input_tokens":10}""", "x".repeat(16 * 1024 + 1))) {
            assertNull(LlamaServingTokenCounter { 0 }.measure(capability(), payload(), {}, { _, _ -> body }, { runtime }))
        }
    }

    @Test fun optionalCountingHasABoundedDeadlineAndCallerCancellationPropagates() = runTest {
        assertNull(
            LlamaServingTokenCounter { 0 }.measure(capability(), payload(), {}, { _, _ ->
                delay(5000)
                null
            }, { runtime })
        )
        assertEquals(2500L, testScheduler.currentTime)
        assertThrows(CancellationException::class.java) {
            runBlocking { LlamaServingTokenCounter { 0 }.measure(capability(), payload(), {}, { _, _ -> throw CancellationException("cancelled") }, { runtime }) }
        }
        Unit
    }
}
