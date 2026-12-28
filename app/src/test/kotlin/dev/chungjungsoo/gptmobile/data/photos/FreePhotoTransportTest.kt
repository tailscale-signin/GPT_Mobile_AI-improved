package dev.chungjungsoo.gptmobile.data.photos

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.utils.io.ByteReadChannel
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
        page = "https://commons.wikimedia.org/wiki/File:Paris.jpg",
        thumbnail = "https://thumb.wikimedia.org/Paris.jpg",
        creator = "Author",
        provider = "Wikimedia Commons",
        license = "CC BY 4.0",
        licenseUrl = "https://creativecommons.org/licenses/by/4.0/"
    )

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
            "http://thumb.wikimedia.org/Paris",
            "https://thumb.wikimedia.org:8000/Paris",
            "https://user@thumb.wikimedia.org/Paris",
            "https://thumb.wikimedia.org.invalid/Paris",
            "https://127.0.0.1/",
            "https://commons.wikimedia.org/w/api.php"
        )
        invalid.forEach { assertNull(transport.preview(hit.copy(thumbnail = it))) }
        assertNull(transport.search(PhotoRequest("https://api.tavily.com/search", body = "{}")))
        assertNull(transport.search(PhotoRequest("https://www.loc.gov/photos/", headers = mapOf("Authorization" to "unexpected"))))
        assertEquals(accepted, checks)
    }

    @Test
    fun liveCooldownsStayWithTheirOwnerAndPreventRequestsAcrossTurns() = runBlocking {
        var now = 10_000L
        val limits = PhotoHostCooldowns { now }
        val isolated = PhotoHostCooldowns { now }
        limits.defer("api.tavily.com", "120", true)
        limits.defer("www.loc.gov", "4", true)
        for (source in listOf(FreePhotoSource.TAVILY, FreePhotoSource.LIBRARY_OF_CONGRESS)) {
            val request = FreePhotoSources.request(source, "Paris")
            repeat(2) {
                val blocked = FreePhotoTransport(NetworkClient(CIO), limits) { error("A blocked host cannot dispatch") }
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
        now += 120_000L
        assertFalse(limits.limited("api.tavily.com"))
        assertTrue(limits.limited("tile.loc.gov"))
        now += 3_480_000L
        assertFalse(limits.limited("www.loc.gov"))
        assertFalse(limits.limited("tile.loc.gov"))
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
        assertTrue(saved.thumbnail.isEmpty())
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
 * paid fallback, saved chat or user-supplied input. Only status, counts and dimensions are printed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FreePhotoLiveTest {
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
                            response.headers["MediaWiki-API-Error"] != null -> " mediawiki-error"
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
            try {
                for (source in FreePhotoSource.entries) {
                    events.clear()
                    // One bounded turn per source, sharing the production client and host cooldowns.
                    val transport = FreePhotoTransport(network) { true }
                    val result = try {
                        withTimeoutOrNull(23_000L) { probe(source, transport, events) } ?: "FAIL timeout"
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
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        }
    }

    /** Only report counts of known fields. No API payloads, URLs or response messages. */
    private fun shape(source: FreePhotoSource, text: String): String {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return "no object"
        if ("error" in root || "errors" in root) return "API error"
        if (source == FreePhotoSource.COMMONS) {
            val pages = when (val value = (root["query"] as? JsonObject)?.get("pages")) {
                is JsonArray -> value.toList()
                is JsonObject -> value.values.toList()
                else -> emptyList()
            }
            val info = pages.mapNotNull { ((it as? JsonObject)?.get("imageinfo") as? JsonArray)?.firstOrNull() as? JsonObject }
            val meta = info.mapNotNull { it["extmetadata"] as? JsonObject }
            return "pages=${pages.size} info=${info.size} thumbs=${info.count { "thumburl" in it }} licenses=${meta.count { "LicenseShortName" in it }} artists=${meta.count { "Artist" in it }}"
        }
        val rows = (root["results"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return "rows=${rows.size} maturity=${rows.count { "mature" in it }} images=${rows.count { "images" in it }}"
    }

    private suspend fun probe(source: FreePhotoSource, transport: FreePhotoTransport, events: ConcurrentLinkedQueue<String>): String {
        val subject = when (source) {
            FreePhotoSource.OPENVERSE -> "Paris"
            FreePhotoSource.WORDPRESS -> "flower"
            FreePhotoSource.COMMONS -> "Eiffel Tower"
            FreePhotoSource.NASA -> "Moon"
            FreePhotoSource.ART_INSTITUTE -> "Monet"
            FreePhotoSource.LIBRARY_OF_CONGRESS -> "Paris"
            FreePhotoSource.TAVILY -> "Eiffel Tower Paris photos"
        }
        val text = transport.search(FreePhotoSources.request(source, subject))
            ?: return if (events.isEmpty()) "FAIL search skipped before dispatch (check host cooldown or budget)" else "FAIL search"
        val candidates = FreePhotoSources.parse(source, text)
        if (candidates.isEmpty()) return "FAIL no eligible results (${shape(source, text)})"
        for (hit in candidates.take(2)) {
            val saved = transport.preview(hit) ?: continue
            val bitmap = loadPhotoPreview(saved) ?: continue
            val size = "${bitmap.width}x${bitmap.height}"
            bitmap.recycle()
            return "PASS ${candidates.size} candidates, preview $size"
        }
        return "FAIL ${candidates.size} candidates, no valid preview"
    }
}
