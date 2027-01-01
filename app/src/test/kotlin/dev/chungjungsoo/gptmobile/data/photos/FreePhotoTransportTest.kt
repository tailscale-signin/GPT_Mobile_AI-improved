package dev.chungjungsoo.gptmobile.data.photos

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.EditorialPhotoReview
import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPhotoEngineUnavailable
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebSession
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayWebFailure
import dev.chungjungsoo.gptmobile.data.repository.collectFreePhotoResults
import dev.chungjungsoo.gptmobile.data.repository.gatewayPreviewLimit
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.utils.io.ByteReadChannel
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34, 36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FreePhotoTransportTest {
    private val hit = PhotoHit(
        title = "Paris",
        page = "https://example.org/Paris",
        thumbnail = "https://imgs.search.brave.com/Paris.jpg",
        creator = "Author",
        provider = "Brave Images",
        license = "CC BY 4.0",
        licenseUrl = "https://creativecommons.org/licenses/by/4.0/"
    )

    @Test
    fun gatewayPreviewsUseOnlyTheBoundSessionAtEveryEffort() = runBlocking {
        val fixture = FreePhotoSearchTest()
        val image = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLUE)
        val preview = ByteArrayOutputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
            Base64.getEncoder().encodeToString(it.toByteArray())
        }
        image.recycle()
        for (source in FreePhotoSource.entries) {
            val item = FreePhotoSources.parse(source, fixture.fixture(source)).single()
            val caps = buildJsonObject {
                put("photoSearchV1", true)
                put("photoSearchEngines", JsonArray(listOf(JsonPrimitive(source.engine))))
            }
            var calls = 0
            var expectedLimit = 0
            var partial = false
            val session = GatewayWebSession("verified", filterCapabilities = caps) { payload ->
                calls++
                assertEquals(setOf("schemaVersion", "engine", "operation", "operationId", "query", "maxPreviews"), payload.keys)
                assertEquals(JsonPrimitive(expectedLimit), payload["maxPreviews"])
                assertEquals(JsonPrimitive("photo_search"), payload["operation"])
                assertEquals(JsonPrimitive(source.engine), payload["engine"])
                assertEquals(JsonPrimitive("Mars"), payload["query"])
                val row = buildJsonObject {
                    put("title", item.title)
                    put("url", item.page)
                    put("thumbnail_src", item.thumbnail)
                    put("preview", preview)
                }
                buildJsonObject {
                    put("engine", source.engine)
                    put("results", JsonArray(listOf(row)))
                    if (partial) put("engineUnavailable", true)
                }
            }
            assertTrue(GatewayPhotoTransport.supported(session, null))
            for (effort in IntelligenceEffort.entries.take(6) + IntelligenceEffort.FAST) {
                partial = calls == IntelligenceEffort.entries.take(6).size
                val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort))
                val topics = listOf(PhotoTopic("Mars", "Mars", source = source))
                val config = PluginExecutionSettings()
                expectedLimit = minOf(4, budget.sources, config.searchResults, config.searchTotalResults)
                val transport = GatewayPhotoTransport(session, maxPreviews = gatewayPreviewLimit(topics, config, budget)) { true }
                val results = flow<ApiState> {
                    val delivered = collectFreePhotoResults(
                        topics,
                        config,
                        budget.rules,
                        budget,
                        budget.dispatches,
                        permitted = { true },
                        search = transport::search,
                        preview = transport::preview,
                        gateway = transport
                    )
                    assertTrue(delivered)
                }.toList().filterIsInstance<ApiState.Success>()
                assertEquals(partial, transport.engineUnavailable)
                assertEquals(!partial, transport.available(source))
                val saved = results.mapNotNull { it.photoGroup }.single().photos.single()
                assertEquals(item.page, saved.page)
                assertEquals(source.label, saved.provider)
                assertTrue(saved.thumbnail.isEmpty())
                requireNotNull(loadPhotoPreview(saved)).recycle()
            }
            val revoked = GatewayPhotoTransport(session) { false }
            assertNull(revoked.search(FreePhotoSources.request(source, "Mars")))
            val other = FreePhotoSource.entries.first { it != source }
            assertNull(GatewayPhotoTransport(session) { true }.search(FreePhotoSources.request(other, "Mars")))
            assertEquals(IntelligenceEffort.entries.take(6).size + 1, calls)
        }
    }

    @Test
    fun gatewayOutagesAreRecognizedOnlyForTheExpectedPhotoError() = runBlocking {
        val photo = buildJsonObject { put("operation", "photo_search") }
        val other = buildJsonObject { put("operation", "web_search") }
        val outage = """{"schemaVersion":1,"error":{"code":"PHOTO_ENGINE_UNAVAILABLE","message":"private"}}"""
        val failure = gatewayWebFailure(400, photo) { outage }
        assertTrue(failure is GatewayPhotoEngineUnavailable)
        assertFalse(failure.message.orEmpty().contains("private"))
        for (body in listOf("private", "[]", outage.replace(":1,", ":2,"), outage.replace("PHOTO_ENGINE_UNAVAILABLE", "PERMISSION_DENIED"))) {
            val unknown = gatewayWebFailure(400, photo) { body }
            assertFalse(unknown is GatewayPhotoEngineUnavailable)
            assertFalse(unknown.message.orEmpty().contains("private"))
        }
        var reads = 0
        for ((status, request) in listOf(403 to photo, 409 to photo, 400 to other, 400 to null)) {
            val ignored = gatewayWebFailure(status, request) {
                reads++
                outage
            }
            assertFalse(ignored is GatewayPhotoEngineUnavailable)
        }
        assertEquals(0, reads)
    }

    @Test
    fun queuedTopicsRespectGatewayRefusalWithoutBlockingOtherEngines() = runBlocking {
        val source = FreePhotoSource.BING
        val other = FreePhotoSource.BRAVE
        val caps = buildJsonObject {
            put("photoSearchEngines", JsonArray(listOf(JsonPrimitive(source.engine), JsonPrimitive(other.engine))))
        }
        val finish = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val session = GatewayWebSession("verified", filterCapabilities = caps) { request ->
            val engine = (request.getValue("engine") as JsonPrimitive).content
            calls.add(engine)
            if (engine == source.engine) {
                finish.await()
                throw GatewayPhotoEngineUnavailable()
            }
            buildJsonObject {
                put("engine", engine)
                put("results", JsonArray(emptyList()))
            }
        }
        val transport = GatewayPhotoTransport(session) { true }
        val first = async(start = CoroutineStart.UNDISPATCHED) { transport.search(FreePhotoSources.request(source, "Paris")) }
        val queued = async(start = CoroutineStart.UNDISPATCHED) { transport.search(FreePhotoSources.request(source, "Rome")) }
        assertFalse(transport.engineUnavailable)
        finish.complete(Unit)
        assertNull(first.await())
        assertNull(queued.await())
        assertTrue(transport.engineUnavailable)
        assertFalse(transport.available(source))
        assertTrue(transport.available(other))
        val empty = requireNotNull(transport.search(FreePhotoSources.request(other, "Mars")))
        assertTrue(transport.parse(other, empty).isEmpty())
        assertTrue(transport.available(other))
        assertEquals(listOf(source.engine, other.engine), calls)
        assertTrue(GatewayPhotoTransport(session) { true }.available(source))
    }

    @Test
    fun gatewayLimitsUncertainReadsAndPassesPublisherFilters() = runBlocking {
        val source = FreePhotoSource.BRAVE
        val rules = WebTurnRules(include = listOf("example.org"), exclude = listOf("private.example.org"))
        val caps = buildJsonObject {
            put("photoSearchV1", true)
            put("photoSearchEngines", JsonArray(listOf(JsonPrimitive(source.engine))))
        }
        var calls = 0
        val session = GatewayWebSession("verified", filterCapabilities = caps) { request ->
            calls++
            assertEquals(JsonArray(listOf(JsonPrimitive("example.org"))), request["includeDomains"])
            assertEquals(JsonArray(listOf(JsonPrimitive("private.example.org"))), request["excludeDomains"])
            buildJsonObject { put("engine", "wrong engine") }
        }
        val transport = GatewayPhotoTransport(session, rules) { true }
        repeat(12) { assertNull(transport.search(FreePhotoSources.request(source, "Paris"))) }
        assertEquals(7, calls)
        assertFalse(transport.available(source))
    }

    @Test
    fun allProvidersRejectRevokedAccessAndUnsafeHostsBeforeIo() = runBlocking {
        var checks = 0
        val transport = FreePhotoTransport(NetworkClient(CIO), PhotoHostCooldowns()) {
            checks++
            false
        }
        for (source in FreePhotoSource.entries) {
            assertNull(transport.search(FreePhotoSources.request(source, "France")))
        }
        assertNull(transport.preview(hit))
        val accepted = FreePhotoSource.entries.size + 1
        assertEquals(accepted, checks)
        val invalid = listOf(
            "http://imgs.search.brave.com/Paris",
            "https://imgs.search.brave.com:8000/Paris",
            "https://user@imgs.search.brave.com/Paris",
            "https://imgs.search.brave.com.invalid/Paris",
            "https://127.0.0.1/",
            "https://commons.wikimedia.org/w/api.php"
        )
        invalid.forEach { assertNull(transport.preview(hit.copy(thumbnail = it))) }
        // A saved address can be edited in a restored backup, so it passes the same checks.
        invalid.forEach { assertNull(transport.reload(hit.copy(thumbnail = it))) }
        assertNull(transport.search(PhotoRequest("https://search.brave.com/unknown", FreePhotoSource.BRAVE, "France")))
        assertNull(transport.search(PhotoRequest("https://127.0.0.1/", FreePhotoSource.GOOGLE, "France")))
        assertEquals(accepted, checks)
    }

    @Test
    fun liveCooldownsStayWithTheirOwnerAndPreventRequestsAcrossTurns() = runBlocking {
        var now = 10_000L
        val limits = PhotoHostCooldowns { now }
        val isolated = PhotoHostCooldowns { now }
        limits.defer("search.brave.com", "120", true)
        limits.defer("www.bing.com", "4", true)
        for (source in listOf(FreePhotoSource.BRAVE, FreePhotoSource.BING)) {
            val request = FreePhotoSources.request(source, "Paris")
            repeat(2) {
                val blocked = FreePhotoTransport(NetworkClient(CIO), limits) { error("A blocked host cannot dispatch") }
                assertFalse(blocked.canSearch(source))
                assertTrue(blocked.canSearch(FreePhotoSource.DUCKDUCKGO))
                assertNull(blocked.search(request))
                assertTrue(blocked.rateLimitEncountered)
            }
            var checks = 0
            val denied = FreePhotoTransport(NetworkClient(CIO), isolated) {
                checks++
                false
            }
            assertNull(denied.search(request))
            assertEquals(1, checks)
            assertFalse(denied.rateLimitEncountered)
        }
        now += 5_000L
        assertTrue(limits.limited("search.brave.com"))
        assertFalse(limits.limited("www.bing.com"))
        now += 115_000L
        assertFalse(limits.limited("search.brave.com"))
    }

    @Test
    fun pacedRequestsCountFailedAttemptsAndRespectElapsedTime() = runBlocking {
        var now = 5L
        val starts = mutableListOf<Long>()
        val gate = PhotoRequestGate(3_100L, { now }, { now += it })
        repeat(3) {
            val delivered = gate.run({ true }, { true }) {
                starts.add(now)
                now += if (it == 0) 1_000L else 4_000L
                false
            }
            assertEquals(false, delivered)
        }
        assertEquals(listOf(5L, 3_105L, 7_105L), starts)
    }

    @Test
    fun refusedRequestsSkipTheQueueAndRecheckWhenThePreviousExchangeFinishes() = runBlocking {
        var refused = false
        val finish = CompletableDeferred<Unit>()
        val gate = PhotoRequestGate(250L, { 0L }, { error("A refused thumbnail must not wait") })
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            gate.run({ true }, { true }) {
                finish.await()
                refused = true
            }
        }
        val skipped = async(start = CoroutineStart.UNDISPATCHED) {
            gate.run({ false }, { error("Unavailable") }) { "unexpected" }
        }
        assertTrue(skipped.isCompleted)
        assertNull(skipped.await())
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            gate.run({ !refused }, { error("Refused while queued") }) { "unexpected" }
        }
        assertFalse(queued.isCompleted)
        finish.complete(Unit)
        first.await()
        assertNull(queued.await())
        repeat(4) { assertNull(gate.run({ !refused }, { true }) { "unexpected" }) }
    }

    @Test
    fun cooldownBudgetAndRevocationSkipWithoutReservingTheNextStart() = runBlocking {
        var now = 0L
        val gate = PhotoRequestGate(3_100L, { now }, { now += it })
        val first = gate.run({ true }, {
            now += 200L
            true
        }) { now }
        assertEquals(200L, first)
        assertNull(gate.run({ false }, { true }) { now })
        assertNull(gate.run({ true }, { false }) { now })
        assertEquals(200L, now)
        // Access is revoked during the wait. The next allowed request can still use this slot.
        assertNull(gate.run({ true }, { now < 3_300L }) { now })
        assertEquals(3_300L, gate.run({ true }, { true }) { now })
        // A different host can consume the final bytes while this authorization is suspended.
        var available = true
        val exhausted = gate.run({ available }, {
            if (now == 6_400L) available = false
            true
        }) { now }
        assertNull(exhausted)
        assertEquals(6_400L, gate.run({ true }, { true }) { now })
    }

    @Test
    fun cancellationPropagates() {
        val transport = FreePhotoTransport(NetworkClient(CIO), PhotoHostCooldowns()) { throw CancellationException("cancel") }
        assertThrows(CancellationException::class.java) { runBlocking { transport.preview(hit) } }
    }

    @Test
    fun partiallyRejectedStreamsStillConsumeTheSharedBudget() = runBlocking {
        val quota = PhotoByteBudget(12)
        assertNull(quota.read(ByteReadChannel(ByteArray(15)), 7))
        assertEquals(4, quota.read(ByteReadChannel(ByteArray(4)), 4)?.size)
        assertFalse(quota.available())
        assertNull(quota.read(ByteReadChannel(ByteArray(3)), 4))
    }

    @Test
    fun fullHdPreviewRetainsItsFrameAndUsesTheAcceptedDecodeTier() = runBlocking {
        val original = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use {
            original.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        original.recycle()
        val saved = requireNotNull(PhotoPreviewSession().admit(hit, bytes))
        assertEquals(1920, saved.previewWidth)
        assertEquals(1080, saved.previewHeight)
        val expected = mapOf(
            PhotoDetail.THUMBNAIL to PreviewSize(240, 135),
            PhotoDetail.STANDARD to PreviewSize(480, 270),
            PhotoDetail.PRO to PreviewSize(1536, 864),
            PhotoDetail.ULTRA to PreviewSize(1920, 1080)
        )
        for ((tier, size) in expected) {
            val bitmap = requireNotNull(loadPhotoPreview(saved, detail = tier))
            assertEquals(tier.name, size, PreviewSize(bitmap.width, bitmap.height))
            bitmap.recycle()
        }
    }

    @Test
    fun oddDimensionsAreRoundedUpWhenChoosingTheSample() = runBlocking {
        val source = Bitmap.createBitmap(1601, 1279, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use {
            source.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        source.recycle()
        val saved = requireNotNull(PhotoPreviewSession().admit(hit, bytes))
        val decoded = requireNotNull(loadPhotoPreview(saved))
        assertTrue(decoded.width <= 401 && decoded.height <= 320)
        decoded.recycle()
    }

    @Test
    fun onlyValidImagesCanBeCachedAndTheSameBytesAreDeduplicatedPerTurn() = runBlocking {
        val source = Bitmap.createBitmap(2100, 1050, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.BLUE)
        val bytes = ByteArrayOutputStream().use {
            source.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        source.recycle()
        val first = PhotoPreviewSession()
        assertNull(first.admit(hit, "<html>blocked</html>".encodeToByteArray()))
        assertNull(first.admit(hit, ByteArray(1024 * 1024 + 1)))
        val saved = requireNotNull(first.admit(hit, bytes))
        assertEquals(hit.thumbnail, saved.thumbnail)
        assertTrue(saved.previewId.isNotEmpty())
        assertEquals(saved.previewId, first.admit(hit.copy(title = "Second title"), bytes)?.previewId)
        assertNotEquals(saved.previewId, PhotoPreviewSession().admit(hit, bytes)?.previewId)
        assertNull(loadPhotoPreview(hit))
        assertNull(loadPhotoPreview(saved.copy(previewId = "missing")))
        val decoded = requireNotNull(loadPhotoPreview(saved))
        assertTrue(decoded.width <= 1024)
        assertTrue(decoded.width * decoded.height <= 512_000)
        decoded.recycle()
    }
}

/**
 * GPTMOBILE_LIVE_PHOTOS=1 ./gradlew :app:testDebugUnitTest --tests 'dev.chungjungsoo.gptmobile.data.photos.FreePhotoLiveTest' --rerun-tasks --info
 *
 * One fixed public query and at most two thumbnail attempts per source. No profile, credentials,
 * paid fallback, saved chat or user-supplied input. Emit only status, counts, dimensions and quality measurements.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FreePhotoLiveTest {
    private val subject = "Eiffel Tower Paris"
    private val modes = listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)

    @Test
    fun everySourceReturnsADecodablePreview() {
        assumeTrue("Set GPTMOBILE_LIVE_PHOTOS=1 to contact public photo providers", System.getenv("GPTMOBILE_LIVE_PHOTOS") == "1")
        runBlocking {
            val network = NetworkClient(OkHttp)
            val client = network.searchClient()
            val events = ConcurrentLinkedQueue<String>()
            // Observe this client's real exchanges without recording URLs, headers, payloads or messages.
            client.plugin(HttpSend).intercept { request ->
                try {
                    execute(request).also {
                        val response = it.response
                        val category = when {
                            response.headers["cf-mitigated"] == "challenge" -> " challenge"
                            response.headers["Retry-After"] != null -> " retry-after"
                            response.status.value in 300..399 -> " redirect"
                            else -> ""
                        }
                        // Classify public headers only. Never print arbitrary header values or URLs.
                        val image = when (response.headers["Content-Type"]?.substringBefore(';')?.trim()?.lowercase()) {
                            "image/jpeg", "image/png", "image/webp" -> " raster"
                            "image/jpg", "image/pjpeg" -> " jpeg-alias"
                            "image/gif" -> " gif"
                            "text/html" -> " html"
                            "application/octet-stream" -> " binary"
                            else -> ""
                        }
                        val size = if ((response.headers["Content-Length"]?.toLongOrNull() ?: 0L) > 1_048_576L) " oversized" else ""
                        val wait = response.headers["Retry-After"]?.toLongOrNull()?.takeIf { it in 0..86_400 }?.let { " ${it}s" }.orEmpty()
                        events.add("HTTP ${response.status.value}$category$image$size$wait")
                    }
                } catch (failure: Exception) {
                    events.add(failure.javaClass.simpleName)
                    throw failure
                }
            }
            val failures = mutableListOf<String>()
            val delivered = modes.associateWith { mutableListOf<PhotoHit>() }
            try {
                for (source in FreePhotoSource.entries) {
                    events.clear()
                    // One bounded turn per source, sharing the production client and host cooldowns.
                    val transport = FreePhotoTransport(network) { true }
                    val result = try {
                        withTimeoutOrNull(23_000L) {
                            probe(source, transport, events) { mode, photo -> delivered.getValue(mode).add(photo) }
                        } ?: "FAIL timeout"
                    } catch (failure: Exception) {
                        currentCoroutineContext().ensureActive()
                        "FAIL ${failure.javaClass.simpleName}"
                    }
                    val summary = "${source.name} $result [${events.joinToString()}]"
                    System.err.println(summary)
                    if (!result.startsWith("PASS ")) failures.add(summary)
                }
            } finally {
                client.close()
            }
            // Exercise the AI answer's one-photo ranking with the same real files. No extra requests,
            // substitutions for failed providers, or source URLs in the report.
            for ((mode, photos) in delivered) {
                if (photos.isEmpty()) continue
                val detail = PhotoDetail.forEffort(mode)
                val group = PhotoGroup(subject, photos.take(detail.candidates(1)))
                val selected = EditorialPhotoReview.select(listOf(group), 1, detail, ::cachedPhotoQuality).single().photos.single()
                val engine = FreePhotoSource.entries.single { it.label == selected.provider }
                val bitmap = requireNotNull(loadPhotoPreview(selected, detail = detail))
                try {
                    val score = decodedPhotoQuality(bitmap, portrait = false)
                    val size = "${bitmap.width}x${bitmap.height}"
                    val pixels = detail.displayPixels(selected)
                    System.err.println("Editorial ${mode.name} selected=${engine.name} candidates=${group.photos.size} displayed=$size score=$score pixels=$pixels marked=${PhotoRelevance.likelyMarked(selected)}")
                    assertEquals(pixels, bitmap.width * bitmap.height)
                    assertTrue(score > 0 && selected in group.photos)
                } finally {
                    bitmap.recycle()
                }
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        }
    }

    private suspend fun probe(
        source: FreePhotoSource,
        transport: FreePhotoTransport,
        events: ConcurrentLinkedQueue<String>,
        record: (IntelligenceEffort, PhotoHit) -> Unit
    ): String {
        val text = transport.search(FreePhotoSources.request(source, subject))
            ?: return if (events.isEmpty()) "FAIL search skipped before dispatch (check host cooldown or budget)" else "FAIL search"
        val candidates = FreePhotoSources.parse(source, text)
        if (candidates.isEmpty() && source == FreePhotoSource.BING) {
            // Counts only. Do not log search data, publisher addresses or returned markup.
            val cards = Jsoup.parse(text).select("a.iusc[m]").take(36)
            val alternate = cards.count { it.hasAttr("mad") || it.selectFirst("img[src], img[data-src]") != null }
            return "FAIL no eligible results (cards=${cards.size}, alternate previews=$alternate)"
        }
        if (candidates.isEmpty()) return "FAIL no eligible results"
        // Reuse this live response and matching preview bytes so both modes see the same result set.
        // Each one-photo turn is sequential and may use the remaining slot for a different resolution.
        val fetched = mutableMapOf<String, PhotoHit?>()
        val measurements = mutableListOf<String>()
        var firstSize = ""
        for (effort in modes) {
            val budget = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val tier = PhotoDetail.forEffort(effort, budget.rules.conserve)
            val results = flow<ApiState> {
                collectFreePhotoResults(
                    topics = listOf(PhotoTopic(subject, subject, single = true, source = source)),
                    config = PluginExecutionSettings(searchResults = 1, searchTotalResults = 1),
                    rules = budget.rules,
                    budget = budget,
                    callLimit = budget.dispatches,
                    permitted = { true },
                    search = { request -> text.takeIf { request == FreePhotoSources.request(source, subject) } },
                    preview = { hit ->
                        val url = hit.thumbnail
                        if (url !in fetched && fetched.size < 2) fetched[url] = transport.preview(hit)
                        fetched[url]
                    }
                )
            }.toList().filterIsInstance<ApiState.Success>()
            val saved = results.mapNotNull { it.photoGroup }.singleOrNull()?.photos?.singleOrNull()
                ?: return "FAIL ${effort.name} no selected preview"
            val bitmap = loadPhotoPreview(saved, detail = tier) ?: return "FAIL ${effort.name} decode"
            try {
                val w = bitmap.width
                val h = bitmap.height
                val score = decodedPhotoQuality(bitmap, portrait = false)
                val size = "${w}x$h"
                val native = "${saved.previewWidth}x${saved.previewHeight}"
                val marked = PhotoRelevance.likelyMarked(saved)
                val sample = "${effort.name} native=$native displayed=$size score=$score marked=$marked"
                if (score == 0 || !tier.enhanced || maxOf(w, h) > tier.edge || w.toLong() * h > tier.pixels) {
                    return "FAIL $sample"
                }
                if (firstSize.isEmpty()) firstSize = size
                record(effort, saved)
                measurements += sample
            } finally {
                bitmap.recycle()
            }
        }
        return "PASS ${candidates.size} candidates, preview $firstSize ${measurements.joinToString(" ")}"
    }
}
