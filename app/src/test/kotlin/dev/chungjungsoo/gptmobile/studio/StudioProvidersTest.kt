package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import dev.chungjungsoo.gptmobile.studio.mesh.MeshUploadDisabled
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioProvidersTest {
    private val model = StudioModel(StudioRoute.OPENROUTER, "vendor/image", "Example", "abc")
    private val openRouter = PlatformV2(
        uid = "abc",
        name = "Cloud",
        apiUrl = "https://openrouter.ai/api/v1",
        compatibleType = ClientType.OPENROUTER,
        token = "example-credential"
    )
    private val gateway = PlatformV2(
        uid = "pc",
        name = "Local",
        apiUrl = "http://192.168.1.8:8090/v1",
        compatibleType = ClientType.LLAMA,
        token = "pc-token"
    )
    private val checkpoint = gatewayImageModels(
        studioDocument(
            """{"schemaVersion":1,"models":[{"id":"checkpoint/p.safetensors","family":"checkpoint","maxReferences":1,"maxCount":4,"maxSize":1536,"mask":true,"negative":true}]}"""
        ),
        "pc"
    ).single()
    private val policy = StudioRouterPolicy(OpenRouterProviderRouting(), null)

    @Test fun directStudioDoesNotForwardStoredCredentialsToTheGateway() = runTest {
        val engine = MockEngine { request ->
            assertNull(request.headers[HttpHeaders.Authorization])
            respond("{}")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY, directStudio = true)
            client.json("/gateway/3d/models")
            client.json("/gateway/3d/jobs", JsonObject(emptyMap()))
            client.json("/gateway/images/models")
        }
        assertEquals(3, engine.requestHistory.size)
    }

    @Test fun gatewayOffersInstalledMingForTextReferences() {
        val catalog = studioDocument(
            """{"schemaVersion":1,"models":[{"id":"ming-02-design/weights.safetensors","family":"ming","maxReferences":0,"maxCount":1}]}"""
        )
        val model = gatewayImageModels(catalog, "pc").single()
        assertTrue(StudioOperation.CREATE in model.operations)
        assertEquals("ming-02-design/weights.safetensors", model.id)
        assertEquals(1, model.maxCount)
    }

    @Test fun gatewayRechecksRuntimeCompatibilityBeforePostingASavedSelection() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/v1/gateway/images/models", request.url.encodedPath)
            respond("""{"schemaVersion":1,"models":[{"id":"checkpoint/p.safetensors","family":"checkpoint","compatibility":"unsupported","compatibilityMessage":"Required loader missing"}]}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY)
            val result = runCatching { client.renderGateway(StudioRequest(checkpoint, "Test"), "12345678", null, StudioInputs()) {} }
            assertTrue(result.isFailure)
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun gatewayRechecksMaskSizeAndSamplingCapabilitiesBeforePostingASavedSelection() = runTest {
        val saved = checkpoint.copy(maxSteps = 50)
        val cases = listOf(
            StudioRequest(saved, "Test", resolution = "1K") to StudioInputs(),
            StudioRequest(saved, "Test", steps = 20) to StudioInputs(),
            StudioRequest(saved, "Test", StudioOperation.INPAINT, listOf("reference"), mask = "selection") to StudioInputs(listOf("photo"), "mask"),
            StudioRequest(saved, "Test", StudioOperation.EXPAND, listOf("reference")) to StudioInputs(listOf("photo"), "mask")
        )
        for ((request, inputs) in cases) {
            val engine = MockEngine { call ->
                assertEquals(HttpMethod.Get, call.method)
                assertEquals("/v1/gateway/images/models", call.url.encodedPath)
                respond("""{"schemaVersion":1,"models":[{"id":"checkpoint/p.safetensors","family":"checkpoint","maxReferences":1,"maxSize":512,"maxSteps":10,"mask":false}]}""")
            }
            HttpClient(engine) { install(HttpTimeout) }.use { http ->
                val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY)
                assertTrue(runCatching { client.renderGateway(request, "12345678", null, inputs) {} }.isFailure)
            }
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test fun gatewayAcceptsTheGeneratedBorderMaskForPreparedExpansion() = runTest {
        var submitted = 0
        val engine = MockEngine { call ->
            when (call.url.encodedPath) {
                "/v1/gateway/images/models" -> respond(
                    """{"schemaVersion":1,"models":[{"id":"checkpoint/p.safetensors","family":"checkpoint","maxReferences":1,"mask":true}]}"""
                )
                "/v1/gateway/images/jobs" -> {
                    assertEquals(HttpMethod.Post, call.method)
                    submitted++
                    respond("""{"id":"12345678"}""")
                }
                "/v1/gateway/images/jobs/12345678" -> respond("""{"id":"12345678","status":"completed","model":"checkpoint/p.safetensors","count":1}""")
                "/v1/gateway/images/jobs/12345678/results/0" -> respond("pixels")
                else -> error("Unexpected image request")
            }
        }
        val prepared = StudioRequest(checkpoint, "Extend the landscape", StudioOperation.EXPAND, listOf("canvas"), mask = "border")
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY)
            val output = client.renderGateway(prepared, "12345678", null, StudioInputs(listOf("canvas"), "border")) {}.single()
            assertEquals("pixels", output.bytes.decodeToString())
        }
        assertEquals(1, submitted)
        assertEquals(4, engine.requestHistory.size)
    }

    @Test fun routesRejectCrossProviderCredentials() {
        assertTrue(studioProfileMatches(openRouter, StudioRoute.OPENROUTER))
        assertFalse(studioProfileMatches(openRouter.copy(enabled = false), StudioRoute.OPENROUTER))
        assertFalse(studioProfileMatches(openRouter.copy(apiUrl = "https://openrouter.ai.example.org/api/v1"), StudioRoute.OPENROUTER))
        assertFalse(studioProfileMatches(openRouter, StudioRoute.GEMINI))
        assertFalse(studioProfileMatches(openRouter, StudioRoute.HORDE))
        assertTrue(studioProfileMatches(gateway, StudioRoute.GATEWAY))
        assertFalse(studioProfileMatches(gateway.copy(apiUrl = "https://example.org/v1"), StudioRoute.GATEWAY))
        assertFalse(studioProfileMatches(gateway.copy(apiUrl = "http://pc@192.168.1.8/v1"), StudioRoute.GATEWAY))
    }

    @Test fun signedMediaIsNeverAnApiEndpoint() {
        assertTrue(StudioDownloads.allowed("https://storage.googleapis.com/photos/test.png?signature=example"))
        listOf("http://example.com/x", "https://admin@example.org/image", "https://127.0.0.1/image", "https://[::1]/image", "https://pc.local/image", "file:///photo.png").forEach {
            assertFalse(it, StudioDownloads.allowed(it))
        }
        assertFalse(studioJobId.matches("../jobs/12345678"))
        assertFalse(routerModelId.matches("../images"))
    }

    @Test fun controlsAndTermsComeFromExactEndpoint() {
        val summary = studioDocument("""{"id":"a/photo","name":"Photo","supported_parameters":{"n":{"max":3}}}""")
        val data = studioDocument(
            """{"provider_slug":"host","provider_tag":"host/public","pricing":[{"billable":"output_image","unit":"image","cost_usd":0.046}],"supported_parameters":{"input_references":{"min":1,"max":2},"resolution":{"values":["1K","2K","16K"]},"quality":{"values":["low","medium","high"]},"aspect_ratio":{"values":["4:3","16:9"]},"seed":{"type":"boolean"}}}"""
        )
        val actual = checkNotNull(routerImageModel(summary, "abc", data))
        assertFalse(StudioOperation.CREATE in actual.operations)
        assertFalse(StudioOperation.INPAINT in actual.operations)
        assertFalse(StudioOperation.UPSCALE in actual.operations)
        assertEquals(1, actual.minReferences)
        assertEquals(2, actual.maxReferences)
        assertEquals(1, actual.maxCount)
        assertEquals(listOf("1K", "2K"), actual.resolutions)
        assertEquals("From US$0.046/image", actual.price)
        val automatic = checkNotNull(routerImageModel(summary, "abc", studioDocument("""{"provider_slug":"a","provider_tag":null}""")))
        assertEquals("", automatic.provider)
        assertEquals("latency", policy.parameters(automatic, StudioQuality.INSTANT, null).textAt("sort"))
        val request = StudioRequest(
            actual,
            "Night",
            StudioOperation.EDIT,
            references = listOf("input"),
            seed = 8L,
            quality = StudioQuality.PRO,
            ratio = "16:9",
            resolution = "2K"
        )
        request.validateStudioOptions()
        val body = routerPayload(request, policy, StudioInputs(listOf("aGVsbG8=")))
        assertEquals("high", body.textAt("quality"))
        assertEquals("data:image/png;base64,aGVsbG8=", body.listAt("input_references").single().objectAt("image_url").textAt("url"))
        assertEquals(listOf("host/public"), body.objectAt("provider").stringsAt("only"))
        assertFalse(body.objectAt("provider").flagAt("allow_fallbacks"))
        assertEquals("8", body.textAt("seed"))
        assertTrue(runCatching { request.copy(references = emptyList()).validateStudioOptions() }.isFailure)
        assertTrue(runCatching { request.copy(count = 2).validateStudioOptions() }.isFailure)
        assertTrue(runCatching { request.copy(ratio = "3:4").validateStudioOptions() }.isFailure)
    }

    @Test fun providerPrivacyAndExclusionsSurviveTheImageRequest() {
        val restricted = StudioRouterPolicy(
            OpenRouterProviderRouting(only = listOf("a"), ignore = listOf("a/test")),
            OpenRouterSettings(apiKey = "", noRemoteResponseStorage = true)
        )
        assertTrue(restricted.noStorage)
        assertTrue(restricted.eligible(studioDocument("""{"provider_slug":"a","provider_tag":"a/normal"}""")))
        assertFalse(restricted.eligible(studioDocument("""{"provider_slug":"a","provider_tag":"a/test"}""")))
        assertFalse(restricted.eligible(studioDocument("""{"provider_slug":"b"}""")))
        val provider = restricted.parameters(model, StudioQuality.INSTANT, null)
        assertTrue(provider.flagAt("zdr"))
        assertEquals("latency", provider.textAt("sort"))
        assertNull(policy.parameters(model, StudioQuality.PRO, null).textAt("sort"))
        assertNull(routerImageModel(studioDocument("""{"id":"../../job"}"""), "x"))
    }

    @Test fun gatewayHonoursNativeMaskAndSeed() {
        val request = StudioRequest(
            checkpoint, "Add a tree", StudioOperation.INPAINT, listOf("source"), "selection",
            ratio = "16:9", resolution = "1K", count = 2, steps = 23, guidance = 7f, seed = 7L, negative = "fog"
        )
        val payload = gatewayImagePayload(request, "orig-1234", StudioInputs(listOf("first"), "second"))
        assertEquals(1024, payload.intAt("width"))
        assertEquals(576, payload.intAt("height"))
        assertEquals(816 to 1024, request.copy(ratio = "4:5").dimensions())
        assertEquals("second", payload.textAt("mask"))
        assertEquals(7L, payload.longAt("seed"))
        assertEquals(listOf("first"), payload.stringsAt("references"))
        assertTrue(runCatching { request.copy(model = checkpoint.copy(family = "flux2"), resolution = "520x520").dimensions() }.isFailure)
        assertTrue(runCatching { request.copy(resolution = "2048x256").dimensions() }.isFailure)
    }

    @Test fun geminiConvertsOnlyCompletedVisibleImages() {
        val current = checkNotNull(geminiImageModel("models/gemini-nano-banana-3", "key"))
        assertNull(geminiImageModel("gemini-flash-latest", "key"))
        val payload = geminiImagePayload(StudioRequest(current, "Edit", ratio = "4:3", resolution = "2K"), StudioInputs(listOf("pixels")))
        assertFalse(payload.flagAt("store"))
        assertEquals("2K", payload.objectAt("response_format").textAt("image_size"))
        assertEquals("pixels", payload.listAt("input").first().textAt("data"))
        val response = studioDocument(
            """{"status":"completed","error":null,"steps":[{"type":"thought","content":[{"type":"image","mime_type":"image/png","data":"c2VjcmV0"}]},{"type":"model_output","content":[{"type":"image","mime_type":"image/png","data":"b2s="}]}]}"""
        )
        assertEquals("ok", geminiImageOutput(response, current.id).bytes.decodeToString())
        assertTrue(runCatching { geminiImageOutput(JsonObject(response - "status"), current.id) }.isFailure)
        assertTrue(runCatching { geminiImageOutput(studioDocument("""{"status":"completed","steps":[]}"""), current.id) }.isFailure)
    }

    @Test fun hordeNeverSendsAttachmentsOrAnAccountKey() {
        val request = StudioRequest(StudioModel(StudioRoute.HORDE, "horde-image", "Free"), "Beach")
        val payload = hordeImagePayload(request)
        assertTrue(payload.flagAt("censor_nsfw"))
        assertFalse(payload.flagAt("nsfw"))
        assertFalse("apikey" in payload)
        assertTrue(runCatching { hordeImagePayload(request.copy(references = listOf("photo"))) }.isFailure)
    }

    @Test fun gatewayRestoresJobAndDownloadsOnlyItsOwnResult() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("Bearer pc-token", request.headers[HttpHeaders.Authorization])
            when (request.url.encodedPath) {
                "/v1/gateway/images/jobs/12345678" -> respond(
                    """{"id":"12345678","status":"completed","model":"checkpoint/p.safetensors","count":1,"device":"CUDA","vramUsedMiB":5336,"durationMs":5200}"""
                )
                "/v1/gateway/images/jobs/12345678/results/0" -> respond("pixels")
                else -> error("Unexpected image request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY, beforePost = { error("Cannot submit while disabled") })
            val output = client.renderGateway(StudioRequest(checkpoint, "Test"), "12345678", "12345678", StudioInputs()) {}.single()
            assertEquals("pixels", output.bytes.decodeToString())
            assertEquals(5336L, output.receipt.memoryMiB)
            assertEquals("CUDA", output.receipt.hardware)
        }
        assertEquals(2, calls)
    }

    @Test fun oversizedGatewayPreviewDoesNotInterruptTheRender() = runTest {
        var polls = 0
        var previews = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/v1/gateway/images/jobs/12345678" -> {
                    polls++
                    if (polls <= 3) {
                        val version = if (polls <= 2) 1 else 2
                        respond("""{"id":"12345678","status":"running","model":"checkpoint/p.safetensors","previewVersion":$version}""")
                    } else {
                        respond("""{"id":"12345678","status":"completed","model":"checkpoint/p.safetensors","count":1}""")
                    }
                }
                "/v1/gateway/images/jobs/12345678/preview" -> {
                    previews++
                    if (previews == 1) respond(ByteArray(2 * 1024 * 1024 + 1)) else respond("preview")
                }
                "/v1/gateway/images/jobs/12345678/results/0" -> respond("final image")
                else -> error("Unexpected image request")
            }
        }
        val frames = mutableListOf<String>()
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY)
            val output = client.renderGateway(StudioRequest(checkpoint, "Test"), "12345678", "12345678", StudioInputs()) {
                it.preview?.let { frame -> frames.add(frame.decodeToString()) }
            }.single()
            assertEquals("final image", output.bytes.decodeToString())
        }
        assertEquals(2, previews)
        assertEquals(listOf("preview"), frames)
    }

    @Test fun wrongGatewayModelCannotFinishAJob() = runTest {
        val engine = MockEngine {
            respond("""{"id":"12345678","status":"completed","model":"unselected","count":1}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY)
            val result = runCatching { client.renderGateway(StudioRequest(checkpoint, "Test"), "12345678", "12345678", StudioInputs()) {} }
            assertTrue(result.isFailure)
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun openRouterStreamsPreviewsButStoresOnlyTheFinalImage() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models/vendor/image/endpoints" -> respond("""{"endpoints":[{"provider_slug":"vendor","supports_streaming":true}]}""")
                "/api/v1/images" -> respond(
                    """data: {"type":"image_generation.partial_image","b64_json":"ZGF0YQ=="}

data: {"type":"image_generation.completed","b64_json":"ZG9uZQ==","usage":{"cost":0.12}}

""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "text/event-stream")
                )
                else -> error("Unexpected route")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val events = mutableListOf<StudioProgress>()
            val output = client.renderRouter(StudioRequest(model, "Film set", quality = StudioQuality.INSTANT), policy, null, StudioInputs()) { events += it }.single()
            assertEquals("data", events.last().preview!!.decodeToString())
            assertEquals("done", output.bytes.decodeToString())
            assertEquals(0.12, output.receipt.costUsd)
        }
        assertEquals(2, engine.requestHistory.size)
    }

    @Test fun resumableTextRenderSavesTaskIdBeforePollingEvenWhenTheEndpointCanStream() = runTest {
        val events = mutableListOf<StudioProgress>()
        var submitted = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models/vendor/image/endpoints" -> respond("""{"endpoints":[{"provider_slug":"vendor","supports_streaming":true}]}""")
                "/api/v1/images/jobs" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    submitted++
                    respond("""{"id":"paid-task-123"}""")
                }
                "/api/v1/images/jobs/paid-task-123" -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals("paid-task-123", events.last().remoteId)
                    respond("""{"id":"paid-task-123","status":"failed"}""")
                }
                else -> error("Unexpected request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            assertTrue(runCatching { client.renderRouter(StudioRequest(model, "Film set"), policy, null, StudioInputs()) { events += it } }.isFailure)
        }
        assertEquals(1, submitted)
        assertEquals(3, engine.requestHistory.size)
    }

    @Test fun disablingAfterGatewayReservesItsIdBlocksTheUpload() = runTest {
        var enabled = true
        var checks = 0
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/v1/gateway/images/models", request.url.encodedPath)
            respond("""{"schemaVersion":1,"models":[{"id":"checkpoint/p.safetensors","family":"checkpoint"}]}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY, beforePost = {
                checks++
                check(enabled) { "Studio disabled" }
            })
            val result = runCatching {
                client.renderGateway(StudioRequest(checkpoint, "Test"), "12345678", null, StudioInputs()) { event ->
                    assertEquals("12345678", event.remoteId)
                    enabled = false
                }
            }
            assertEquals("Studio disabled", result.exceptionOrNull()?.message)
        }
        assertEquals(1, checks)
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun pausedCreationAllowsPreviouslyAccepted3dJobsToFinish() = runTest {
        var checked = 0
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            respond("""{"status":"completed"}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(
                http,
                null,
                openRouter,
                StudioRoute.OPENROUTER,
                authorize = { checked++ },
                beforePost = { throw MeshUploadDisabled() }
            )
            val blocked = runCatching { client.json("/alpha/3d", JsonObject(emptyMap())) }
            assertTrue(blocked.exceptionOrNull() is MeshUploadDisabled)
            assertEquals("completed", client.json("/alpha/3d/3d-existing").textAt("status"))
        }
        assertEquals(2, checked)
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun routerFallbackChecksTheSwitchAgainAfterRejectedJob() = runTest {
        var enabled = true
        var checks = 0
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models/vendor/image/endpoints" -> respond("""{"endpoints":[{"provider_slug":"vendor"}]}""")
                "/api/v1/images/jobs" -> {
                    enabled = false
                    respond("Rejected", HttpStatusCode.BadRequest)
                }
                else -> error("Unexpected image request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER, beforePost = {
                checks++
                check(enabled) { "Studio disabled" }
            })
            val result = runCatching { client.renderRouter(StudioRequest(model, "Film set"), policy, null, StudioInputs()) {} }
            assertEquals("Studio disabled", result.exceptionOrNull()?.message)
        }
        assertEquals(2, checks)
        assertEquals(2, engine.requestHistory.size)
    }

    @Test fun unavailableGatewayDoesNotMarkSubmissionOrSendImages() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/v1/gateway/images/models", request.url.encodedPath)
            throw IOException("offline")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY)
            val events = mutableListOf<StudioProgress>()
            val result = runCatching {
                client.renderGateway(StudioRequest(checkpoint, "Test"), "12345678", null, StudioInputs()) { events += it }
            }
            assertTrue(result.exceptionOrNull() is IOException)
            assertTrue(events.isEmpty())
        }
    }

    @Test fun asyncSubmissionIsNeverRetriedAfterUncertainDelivery() = runTest {
        var submitted = 0
        val engine = MockEngine { request ->
            if (request.url.encodedPath.endsWith("/endpoints")) {
                respond("""{"endpoints":[{"provider_slug":"vendor"}]}""")
            } else {
                submitted++
                throw IOException("uncertain")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val result = runCatching {
                StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER).renderRouter(
                    StudioRequest(model, "image"),
                    policy,
                    null,
                    StudioInputs()
                ) {}
            }
            assertTrue(result.isFailure)
        }
        assertEquals(1, submitted)
    }

    @Test fun changedPrivacyStopsPollingAndDownloadBeforeNetwork() = runTest {
        val engine = MockEngine { error("No network call should be allowed") }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, gateway, StudioRoute.GATEWAY, authorize = { throw SecurityException("revoked") })
            assertTrue(runCatching { client.json("/gateway/images/models") }.exceptionOrNull() is SecurityException)
            assertTrue(runCatching { client.download("https://example.org/output.png") }.exceptionOrNull() is SecurityException)
            assertTrue(engine.requestHistory.isEmpty())
        }
    }

    @Test fun restoredRouterJobDoesNotResubmitAndNeverFollowsReturnedPollingUrl() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("openrouter.ai", request.url.host)
            assertEquals("/api/v1/images/jobs/gen-img-abc", request.url.encodedPath)
            respond("""{"id":"gen-img-abc","status":"failed","polling_url":"https://unrelated.test"}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val events = mutableListOf<StudioProgress>()
            val attempt = runCatching {
                client.renderRouter(StudioRequest(model, "Film set"), policy, "gen-img-abc", StudioInputs()) { events += it }
            }
            assertTrue(attempt.isFailure)
            assertEquals("gen-img-abc", events.first().remoteId)
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun zeroRetentionAvoidsRemoteJobsAndDoesNotInventProviderOrSeed() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models/vendor/image/endpoints" -> respond("""{"endpoints":[{"provider_slug":"vendor","supported_parameters":{"seed":{"type":"boolean"}}}]}""")
                "/api/v1/images" -> respond("""{"data":[{"b64_json":"b2s="}]}""")
                else -> error("Disallowed route")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val noStorage = StudioRouterPolicy(OpenRouterProviderRouting(zdr = true), null)
            val output = client.renderRouter(StudioRequest(model, "Film set", seed = 42L), noStorage, null, StudioInputs()) {}.single()
            assertEquals("ok", output.bytes.decodeToString())
            assertNull(output.receipt.seed)
            assertNull(output.receipt.costUsd)
            assertEquals("OpenRouter", output.receipt.provider)
            assertEquals("vendor/image (requested)", output.receipt.model)
            assertEquals("", output.receipt.hardware)
        }
    }

    @Test fun hordeCancelledOrCensoredResultCannotBecomeAnImage() = runTest {
        val engine = MockEngine { request ->
            assertEquals("aihorde.net", request.url.host)
            assertNull(request.headers[HttpHeaders.Authorization])
            when (request.url.encodedPath) {
                "/api/v2/generate/async" -> {
                    assertEquals("0000000000", request.headers["apikey"])
                    respond("""{"id":"job-1234"}""")
                }
                "/api/v2/generate/check/job-1234" -> respond("""{"done":true}""")
                "/api/v2/generate/status/job-1234" -> respond("""{"generations":[{"censored":true,"img":"https://example.org/censored.png"}]}""")
                else -> error("Unexpected route")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, null, StudioRoute.HORDE)
            val request = StudioRequest(StudioModel(StudioRoute.HORDE, "horde-image", "Free"), "Snow")
            assertTrue(runCatching { client.renderHorde(request, null) {} }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals(3, engine.requestHistory.size)
    }

    @Test fun secondaryImageCatalogSurvivesDedicatedCatalogFailure() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models" -> respond("Unavailable", HttpStatusCode.ServiceUnavailable)
                "/api/v1/models" -> {
                    assertEquals("image", request.url.parameters["output_modalities"])
                    respond(
                        """{"data":[{"id":"vendor/chat","architecture":{"input_modalities":["text"],"output_modalities":["text","image"]}}]}"""
                    )
                }
                else -> error("Unexpected discovery request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            var partial: Pair<Boolean, Boolean>? = null
            val result = client.routerModels("abc", "", policy) { dedicated, general -> partial = dedicated to general }
            assertEquals(true to false, partial)
            assertEquals(listOf("vendor/chat"), result.map { it.id })
            assertTrue(result.single().chatImage)
            assertTrue(engine.requestHistory.all { it.method == HttpMethod.Get })
        }
    }

    @Test fun customImageLookupVerifiesExactIdWithoutPosting() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/api/v1/images/models/vendor/custom/endpoints", request.url.encodedPath)
            respond("""{"endpoints":[{"provider_tag":"vendor","supported_parameters":{"resolution":{"values":["1K","2K"]}}}]}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val model = client.lookupRouterImageModel("vendor/custom", "abc", policy).single()
            assertEquals("vendor/custom", model.id)
            assertEquals(listOf("1K", "2K"), model.resolutions)
            assertEquals("vendor", model.provider)
            assertTrue(runCatching { client.lookupRouterImageModel("../invalid", "abc", policy) }.isFailure)
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test fun unsuccessfulPartialCatalogCannotReplaceACompleteSnapshot() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models" -> respond("Unavailable", HttpStatusCode.ServiceUnavailable)
                "/api/v1/models" -> respond("""{"data":[]}""")
                else -> error("Unexpected discovery request")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            assertTrue(runCatching { client.routerModels("abc", "", policy) }.isFailure)
            assertTrue(engine.requestHistory.all { it.method == HttpMethod.Get })
        }
    }

    @Test fun emptyDedicatedEndpointCannotFallThroughToAnotherTransport() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/api/v1/images/models/vendor/custom/endpoints", request.url.encodedPath)
            respond("""{"endpoints":[]}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            assertTrue(client.lookupRouterImageModel("vendor/custom", "abc", policy).isEmpty())
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun rasterFormatsAndMaskTransportComeFromEndpointCapabilities() {
        val summary = studioDocument("""{"id":"black-forest-labs/example"}""")
        val endpoint = studioDocument(
            """{"provider_slug":"flux","provider_tag":"flux","supported_parameters":{"input_references":{"max":1},"markup":{"type":"boolean"},"output_format":{"values":["svg","webp"]}}}"""
        )
        val renderer = checkNotNull(routerImageModel(summary, "abc", endpoint))
        assertEquals(listOf("webp"), renderer.outputFormats)
        assertEquals("markup", renderer.maskTransport)
        val body = routerPayload(
            StudioRequest(renderer, "Edit", StudioOperation.INPAINT, references = listOf("photo")),
            policy,
            StudioInputs(listOf("cGhvdG8="), "bWFzaw==")
        )
        assertEquals("webp", body.textAt("output_format"))
        assertEquals("data:image/png;base64,bWFzaw==", body.objectAt("markup").objectAt("image_url").textAt("url"))
        assertTrue(body.objectAt("provider").objectAt("options").isEmpty())
        val vectorOnly = studioDocument("""{"supported_parameters":{"output_format":{"values":["svg"]}}}""")
        assertNull(routerImageModel(summary, "abc", vectorOnly))
    }

    @Test fun multiImageRequestCostIsNotDuplicatedInCandidateReceipts() = runTest {
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/api/v1/images/models/vendor/image/endpoints" -> respond(
                    """{"endpoints":[{"provider_tag":"vendor","supported_parameters":{"n":{"max":2}}}]}"""
                )
                "/api/v1/images" -> respond(
                    """{"data":[{"b64_json":"b2s="},{"b64_json":"b2s="}],"usage":{"cost":0.24}}"""
                )
                else -> error("Unexpected route")
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val noStorage = StudioRouterPolicy(OpenRouterProviderRouting(zdr = true), null)
            val outputs = client.renderRouter(
                StudioRequest(model.copy(maxCount = 2), "Film set", count = 2),
                noStorage,
                null,
                StudioInputs()
            ) {}
            assertEquals(2, outputs.size)
            assertTrue(outputs.all { it.receipt.costUsd == null })
            assertEquals(0.24, outputs.mapNotNull { it.requestCostUsd }.distinct().single(), 0.000001)
        }
    }

    @Test fun retiredChatImageModelCannotTriggerPaidGeneration() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/api/v1/models", request.url.encodedPath)
            respond("""{"data":[{"id":"vendor/image","architecture":{"input_modalities":["text"],"output_modalities":["text"]}}]}""")
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val request = StudioRequest(model.copy(chatImage = true), "Draw a tree")
            assertTrue(runCatching { client.renderRouter(request, policy, null, StudioInputs()) {} }.isFailure)
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun largerCatalogRetainsUnverifiedModelsForOnDemandDiscovery() = runTest {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            when (request.url.encodedPath) {
                "/api/v1/images/models" -> respond(
                    """{"data":[{"id":"vendor/one"},{"id":"vendor/two"},{"id":"vendor/three"},{"id":"vendor/four"},{"id":"vendor/five"}]}"""
                )
                "/api/v1/models" -> respond("""{"data":[]}""")
                else -> respond(
                    """{"endpoints":[{"provider_tag":"vendor","supported_parameters":{"resolution":{"values":["1K"]}}}]}"""
                )
            }
        }
        HttpClient(engine) { install(HttpTimeout) }.use { http ->
            val client = StudioTransport(http, null, openRouter, StudioRoute.OPENROUTER)
            val catalog = client.routerModels("abc", "", policy)
            assertEquals(5, catalog.size)
            val pending = catalog.single { it.id == "vendor/five" }
            assertTrue(pending.needsEndpointVerification)
            assertTrue(runCatching { StudioPolicy.validate(StudioRequest(pending, "Draw a tree"), false) }.isFailure)
            val verified = client.lookupRouterImageModel(pending.id, "abc", policy).single()
            assertFalse(verified.needsEndpointVerification)
            assertEquals("vendor", verified.provider)
            assertEquals(listOf("1K"), verified.resolutions)
            StudioPolicy.validate(StudioRequest(verified, "Draw a tree"), false)
        }
        assertEquals(7, engine.requestHistory.size)
    }
}
