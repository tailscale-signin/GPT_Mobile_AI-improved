package dev.chungjungsoo.gptmobile.studio

import dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioForm
import dev.chungjungsoo.gptmobile.presentation.ui.studio.retryForm
import java.io.IOException
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeImageProvidersTest {
    @Test
    fun onlyOneExplicitlyDeclinedAnonymousPreviewCanWaitForTheSharedNetwork() {
        val source = freeSource("pollinations")
        val refusal = """{"status":402,"success":false,"error":{"code":"FREE_LIMIT"}}""".encodeToByteArray()
        assertEquals(3L, source.previewWait(402, 0, 2, refusal))
        assertNull(source.previewWait(402, 1, 2, refusal))
        assertNull(source.previewWait(429, 0, 2, refusal))
        assertNull(source.previewWait(402, 0, null, refusal))
        listOf(-1L, 0L, 46L, Long.MAX_VALUE).forEach { assertNull(source.previewWait(402, 0, it, refusal)) }
        assertNull(source.previewWait(402, 0, 2, ByteArray(8193)))
        listOf("oops", "[]", "{}", """{"success":true,"error":{"code":"FREE_LIMIT"}}""", """{"success":false,"error":{"code":"PAYMENT_REQUIRED"}}""").forEach {
            assertNull(source.previewWait(402, 0, 2, it.encodeToByteArray()))
        }
        freeSources.filter { it.id != source.id }.forEach { assertNull(it.previewWait(402, 0, 2, refusal)) }
    }

    private val png = byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13)
    private val encoded = Base64.getEncoder().encodeToString(png)
    private val day = Instant.parse("2026-01-30T23:59:50Z").toEpochMilli()
    private val cloud = freeSource("cloudflare")
    private val klein = freeModels(cloud).first()

    private inner class Capture(val result: String = "") : FreeHttp {
        override val key = "test-token"
        override val account = "account"
        val urls = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        var auth = emptyMap<String, String>()
        var downloaded = ""

        override suspend fun call(url: String, body: RequestBody?, headers: Map<String, String>): ByteArray {
            urls += url
            auth = headers
            body?.let { bodies += Buffer().apply { it.writeTo(this) }.readUtf8() }
            return if (result.isBlank()) png else result.toByteArray()
        }

        override suspend fun download(url: String): ByteArray {
            downloaded = url
            return png
        }

        override suspend fun delete(url: String, headers: Map<String, String>): ByteArray = error("Unexpected deletion")
    }

    @Test fun distinctKeysAndOriginsForEveryModel() {
        val ids = freeSources.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val keys = mutableSetOf<String>()
        for (source in freeSources) {
            assertTrue(source.allowance > 0)
            assertFalse(source.permits(source.host + ".evil.test"))
            if (source.analysis || source.id == "horde") continue
            assertTrue(source.title, freeModels(source).isNotEmpty())
            for (model in freeModels(source)) {
                assertTrue(keys.add(model.key))
                assertEquals(source.id, model.provider)
                assertEquals(StudioRoute.FREE, model.route)
                assertTrue(model.cloud)
                val op = model.operations.first()
                val refs = List(maxOf(if (op == StudioOperation.CREATE) 0 else 1, model.minReferences)) { "photo" }
                val form = StudioForm(StudioRoute.FREE, model.key, op, if (model.hostedCutout) "gate.png" else "A gate", references = refs)
                assertNull(model.label, form.problem(model))
                val request = form.request(model)
                StudioPolicy.validate(request, false)
                assertTrue(freeUnits(request) in 1..source.allowance)
                assertThrows(IllegalArgumentException::class.java) { StudioPolicy.validate(request, true) }
            }
        }
        assertTrue(keys.size >= 34)
        val azure = freeSource("azurevision")
        assertTrue(azure.permits("west.cognitiveservices.azure.com", "west"))
        assertFalse(azure.permits("east.cognitiveservices.azure.com", "west"))
    }

    @Test fun rejectOversizeProviderPromptsBeforeSubmission() {
        for (id in listOf("placeholdr", "cloudflare", "lightcanvas", "nvidia", "sikasio", "imageapi")) {
            val source = freeSource(id)
            val model = freeModels(source).first()
            val exact = StudioForm(route = StudioRoute.FREE, key = model.key, prompt = "x".repeat(source.promptLimit))
            assertNull(exact.problem(model))
            assertTrue(exact.copy(style = "Ink").problem(model) != null)
        }
        assertEquals(1, freeModels(freeSource("toshiv")).single().maxCount)
    }

    @Test fun pairedCloudNeedsExplicitRemoteDiscoveryAndCannotEnterTheLocalPool() {
        val toshiv = freeSource("toshiv")
        val model = freeModels(toshiv).single().copy(authority = "revision")
        val options = listOf(model, klein)
        val none = studioDocument("""{"schemaVersion":1,"models":[]}""")
        val remote = studioDocument("""{"schemaVersion":1,"models":[],"cloudProfiles":["toshiv","cloudflare","other"]}""")
        assertTrue(bridgeModels(options, none, "abc", "uid", "PC").isEmpty())
        val bound = bridgeModels(options, remote, "abc", "uid", "PC").single()
        assertTrue(bound.cloud)
        assertTrue(StudioForm().available(listOf(bound), false).isEmpty())
        assertEquals("revision:abc", bound.authority)
        assertFalse(toshiv.permits(toshiv.host))
        val payload = bridgePayload(StudioRequest(bound, "A boat", seed = 42), StudioInputs(), "example-job")
        assertTrue(payload.flagAt("consent"))
        assertFalse(payload.flagAt("private"))
        assertEquals(42, payload.intAt("seed"))
        assertFalse(payload.containsKey("image"))
        assertFalse(payload.toString().contains("revision"))
        assertThrows(IllegalArgumentException::class.java) { bridgePayload(StudioRequest(klein, "Gate"), StudioInputs(), "example-job") }
        val cutout = freeModels(freeSource("removalai")).single()
        val edit = StudioRequest(cutout, "secret instruction", StudioOperation.REMOVE_BACKGROUND, listOf("photo"))
        val body = bridgePayload(edit, StudioInputs(listOf(encoded)), "example-job")
        assertFalse(body.containsKey("prompt"))
        assertEquals(encoded, body.textAt("image"))
        assertEquals(3, FreeUsage(3, 3, 3, day).refreshed(toshiv, day + 86_410_000).spent)
    }

    @Test fun strictModeBlocksVariableBillingAndDisabledProfiles() {
        val strict = StudioDefaults(freeProviders = true, freeOnly = true)
        strict.permitImage(klein)
        strict.permitImage(klein.copy(route = StudioRoute.DEVICE))
        strict.permitImage(klein.copy(route = StudioRoute.GATEWAY))
        for (route in listOf(StudioRoute.OPENROUTER, StudioRoute.GEMINI)) {
            assertThrows(IllegalStateException::class.java) { strict.permitImage(klein.copy(route = route)) }
        }
        freeSources.filter { it.metered }.forEach { source ->
            assertThrows(IllegalStateException::class.java) { strict.permitImage(klein.copy(provider = source.id)) }
        }
        assertThrows(IllegalStateException::class.java) { strict.copy(freeProviders = false).permitImage(klein) }
        assertThrows(IllegalStateException::class.java) { strict.copy(imageEnabled = false).permitImage(klein) }
    }

    @Test fun budgetsAreSharedAcrossModelsAndWholeBatches() {
        val edit = StudioRequest(klein, "Edit", StudioOperation.EDIT, references = listOf("a", "b"), count = 4)
        assertEquals((10420 + 2 * 2148) * 4, freeUnits(edit))
        val usage = FreeUsage().reserve(cloud, freeUnits(edit), day)
        val next = usage.reserve(cloud, freeUnits(StudioRequest(freeModels(cloud)[1], "Gate")), day)
        assertEquals(usage.spent + 5760, next.spent)
        assertThrows(IllegalStateException::class.java) { next.reserve(cloud, cloud.allowance, day) }
        assertEquals(cloud.allowance, next.refreshed(cloud, day + 10_000).remaining(cloud))
        assertThrows(IllegalStateException::class.java) { next.refreshed(cloud, day - 1) }
        val kit = freeSource("imagekit")
        for ((id, amount) in mapOf("generate" to 65, "edit" to 50, "variation" to 25, "fill" to 90, "cutout" to 10, "upscale" to 5)) {
            val model = freeModels(kit).single { it.id == id }
            assertEquals(amount, freeUnits(StudioRequest(model, "Photo", model.operations.first())))
        }
    }

    @Test fun resetSeparatesMonthlyDailyHourlyAndRollingCooldown() {
        val source = freeSource("sikasio")
        val used = FreeUsage(spent = 20, today = 5, hour = 3, last = day)
        assertEquals(0, used.remaining(source))
        val tomorrow = used.refreshed(source, day + 10_000)
        assertEquals(20, tomorrow.spent)
        assertEquals(3, tomorrow.remaining(source))
        assertThrows(IllegalStateException::class.java) { tomorrow.reserve(source, 1, day + 59_999) }
        assertEquals(21, tomorrow.reserve(source, 1, day + 60_000).spent)
        assertEquals(0, tomorrow.refreshed(source, day + 86_410_000).spent)
        val pollinations = freeSource("pollinations")
        val last = FreeUsage().reserve(pollinations, 1, day)
        assertThrows(IllegalStateException::class.java) { last.reserve(pollinations, 1, day + 44_999) }
        assertEquals(1, last.reserve(pollinations, 1, day + 45_000).spent)
    }

    @Test fun cloudflareMultipartIsOrderedAndSchnellStaysJson() = runTest {
        val http = Capture("""{"success":true,"result":{"image":"$encoded"}}""")
        val request = StudioRequest(klein, "Scene", StudioOperation.EDIT, listOf("first", "second"), resolution = "1K", ratio = "16:9", seed = 7)
        assertArrayEquals(png, generateOne(http, request, StudioInputs(listOf(encoded, encoded))).bytes)
        val multipart = http.bodies.single()
        assertTrue(multipart.contains("input_image_0") && multipart.indexOf("input_image_0") < multipart.indexOf("input_image_1"))
        assertTrue("1024" in multipart && "576" in multipart && http.key !in multipart)
        assertEquals("Bearer test-token", http.auth["Authorization"])
        generateOne(http, StudioRequest(freeModels(cloud)[1], "Gate"), StudioInputs())
        assertTrue(http.urls.last().endsWith("/flux-1-schnell"))
        assertEquals(4, studioDocument(http.bodies.last()).intAt("steps"))
    }

    @Test fun publicSpaceEventsBindToTheChosenHostAndNeverReplayThePost() = runTest {
        val source = freeSource("space")
        val model = freeModels(source).single()
        val request = StudioRequest(model, "boat")
        assertFalse(source.permits("owner-demo.hf.space.evil.org", "owner-demo/predict"))
        assertFalse(source.permits("other.hf.space", "owner-demo/predict"))
        assertFalse(source.permits("owner-demo.hf.space", "owner-demo/../unsafe"))
        var submissions = 0
        var target = "https://owner-demo.hf.space/gradio_api/file=/tmp/gradio/boat.png"
        val client = object : FreeHttp by Capture() {
            override val account = "owner-demo/predict"
            override suspend fun call(url: String, body: RequestBody?, headers: Map<String, String>): ByteArray {
                assertTrue(url.startsWith("https://owner-demo.hf.space/gradio_api/call/predict"))
                assertTrue(headers.isEmpty())
                if (body != null) {
                    submissions++
                    return """{"event_id":"job_00001"}""".toByteArray()
                }
                return """event: heartbeat
                    |
                    |event: complete
                    |data: [{"url":"$target"}]
                    |
                """.trimMargin().toByteArray()
            }
        }
        assertArrayEquals(png, spaceImage(client, request, null) {}.bytes)
        assertArrayEquals(png, spaceImage(client, request, "job_00001") {}.bytes)
        target = "https://other.hf.space/gradio_api/file=/tmp/gradio/boat.png"
        assertTrue(runCatching { spaceImage(client, request, "job_00001") {} }.isFailure)
        assertEquals(1, submissions)
    }

    @Test fun hostedCutoutHasNoUploadAndRejectsArbitraryDomainsAndPaths() = runTest {
        val source = freeSource("erasebg")
        val model = freeModels(source).single()
        val client = object : FreeHttp by Capture() {
            override val account = "sample-cloud/test-zone"
            override suspend fun call(url: String, body: RequestBody?, headers: Map<String, String>): ByteArray {
                assertEquals("https://cdn.pixelbin.io/v2/sample-cloud/test-zone/erase.bg()/props/boat.jpg", url)
                assertTrue(body == null && headers.isEmpty())
                return png
            }
        }
        assertNull(StudioForm(route = StudioRoute.FREE).select(listOf(model)))
        assertArrayEquals(png, generateOne(client, StudioRequest(model, "props/boat.jpg"), StudioInputs()).bytes)
        for (path in listOf("https://bad.test/p.png", "x/../p.png", "p.png?q=1", "p.png#x", "p%2F.png", "a prompt")) {
            assertFalse(pixelbinAsset.matches(path))
        }
    }

    @Test fun sandboxCutoutAlwaysUsesSandboxKeyAndOnePhoto() = runTest {
        val model = freeModels(freeSource("photoroom")).single()
        val http = Capture()
        val request = StudioRequest(model, "cutout", StudioOperation.REMOVE_BACKGROUND, listOf("photo"))
        vendorRender(http, request, StudioInputs(listOf(encoded)), null) {}
        assertEquals("sandbox_test-token", http.auth["x-api-key"])
        assertTrue(http.bodies.single().contains("imageFile"))
        assertEquals("https://image-api.photoroom.com/v2/edit", http.urls.single())
    }

    @Test fun publicPreviewsEncodePromptAsOneSegmentWithoutKeys() = runTest {
        for (id in listOf("pollinations", "placeholdr")) {
            val http = Capture()
            val text = "cafè /?path=1&x=2#snow"
            generateOne(http, StudioRequest(freeModels(freeSource(id)).first(), text), StudioInputs())
            val url = http.urls.single().toHttpUrl()
            assertEquals(text, url.pathSegments.last())
            assertNull(url.fragment)
            assertTrue(http.auth.isEmpty() && http.bodies.isEmpty())
            assertNull(url.queryParameter("x"))
        }
    }

    @Test fun jsonAdaptersOnlySendKeysToProviderAndFetchResultsUnsigned() = runTest {
        for (id in listOf("vercel", "clipcloud", "anoman", "clod", "imagerouter", "imageapi", "grex")) {
            val source = freeSource(id)
            val http = Capture("""{"data":[{"url":"https://cdn.example.org/photo.png"}]}""")
            val model = freeModels(source).first()
            generateOne(http, StudioRequest(model, "A boat"), StudioInputs())
            assertEquals(source.host, http.urls.single().toHttpUrl().host)
            assertEquals(source.keyless, http.auth.isEmpty())
            assertFalse(http.bodies.single().contains(http.key))
            val body = studioDocument(http.bodies.single())
            assertEquals("A boat", body.textAt("prompt"))
            if (id == "imagerouter") assertEquals("b64_ephemeral", body.textAt("response_format"))
            assertEquals("https://cdn.example.org/photo.png", http.downloaded)
        }
    }

    @Test fun resumeDoesNotPostAgainAndUncertainJobsStayStopped() = runTest {
        val req = StudioRequest(freeModels(freeSource("sikasio")).first(), "A boat")
        val http = Capture("""{"status":"done","images":[{"url":"https://cdn.example.org/s.jpg"}]}""")
        assertArrayEquals(png, sikasio(http, req, "job_12345678") {}.bytes)
        assertTrue(http.urls.single().endsWith("/jobs/job_12345678"))
        assertTrue(http.bodies.isEmpty())
        val live = StudioJob(roomId = 1, roomCreated = 1, afterTurn = 2, request = req, stage = StudioStage.RUNNING)
        assertFalse(live.resumable)
        assertFalse(live.waitForNetwork(IOException(), 0))
        assertTrue(live.copy(remoteId = "job_12345678").waitForNetwork(IOException(), 0))
        val other = req.retryForm().changeModel(StudioRoute.FREE)
        assertNull(other.key)
        assertEquals(req.prompt, other.prompt)
    }

    @Test fun unsafeTargetsAreRejectedBeforeCredentialAccessOrNetwork() = runTest {
        val transport = FreeTransport(cloud, FreeCredential("account", "key")) { error("Network reached") }
        for (url in listOf("https://bad.example.org/", "https://api.cloudflare.com:8443/", "http://api.cloudflare.com/", "https://user@api.cloudflare.com/")) {
            assertTrue(runCatching { transport.call(url, headers = mapOf("Authorization" to "test")) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertFalse("<html>not an image</html>".toByteArray().isStudioBitmap())
        assertTrue(runCatching { generateOne(Capture("<html>Error</html>"), StudioRequest(klein, "Gate"), StudioInputs()) }.isFailure)
    }

    @Test fun hordeFiltersCatalogAndPinsSafeModelWithoutExposingKey() {
        val names = activeHordeNames("""[{"name":"One","count":2},{"name":"Top","count":6},{"name":"Adult","count":8,"nsfw":true},{"name":"Off","count":0},{"name":"Chat","type":"text","count":4}]""")
        assertEquals(listOf("Top", "One"), names)
        val registered = StudioModel(StudioRoute.HORDE, "Top", "Top", provider = "horde", maxCount = 4)
        val payload = hordeImagePayload(StudioRequest(registered, "Gate", count = 3, quality = StudioQuality.ULTRA))
        assertEquals(listOf("Top"), payload.stringsAt("models"))
        assertEquals(3, payload.objectAt("params").intAt("n"))
        assertTrue(payload.flagAt("censor_nsfw"))
        assertFalse(payload.containsKey("apikey"))
        assertThrows(IllegalArgumentException::class.java) { hordeImagePayload(StudioRequest(registered.copy(provider = ""), "Gate", count = 2)) }
    }

    @Test fun newWindowsImageFamiliesExposeOnlySupportedControls() {
        val models = gatewayImageModels(studioDocument("""{"schemaVersion":1,"models":[{"id":"a","family":"localai"},{"id":"b","family":"automatic1111","maxReferences":1},{"id":"c","family":"rembg"},{"id":"d","family":"withoutbg"},{"id":"e","family":"realesrgan"},{"id":"f","family":"diffusers"}]}"""), "pc")
        assertEquals(6, models.size)
        assertFalse(models.last().supportsSteps)
        assertFalse(models[0].supportsSteps)
        assertTrue(models[1].supportsSteps)
        for (model in models.drop(2).take(3)) {
            assertEquals(1, model.minReferences)
            assertEquals(1, model.maxReferences)
            assertEquals(if (model.id == "e") StudioOperation.UPSCALE else StudioOperation.REMOVE_BACKGROUND, model.operations.single())
        }
    }
}
