package dev.chungjungsoo.gptmobile.data.agent.tool

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceBook
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceOutcome
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceRetention
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceStorage
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReadUrlPerformanceTest {
    private val servers = mutableListOf<HttpServer>()
    private val responseGates = mutableListOf<CountDownLatch>()
    private val storage = object : SearchPerformanceStorage {
        @Volatile var value: JsonObject? = null
        override suspend fun read() = value
        override suspend fun write(value: JsonObject) {
            this.value = value
        }
        override suspend fun remove() {
            value = null
        }
    }

    @Before fun prepare() = runBlocking {
        SearchPerformanceLearning.reset()
        SearchPerformanceLearning.attach(storage)
    }

    @After fun cleanUp() = runBlocking {
        responseGates.forEach(CountDownLatch::countDown)
        servers.forEach { it.stop(0) }
        SearchPerformanceLearning.reset()
        SearchPerformanceLearning.attach(storage, canRetain = { false })
    }

    @Test fun nativeReadsLearnUsefulLatencyOnlyWithARetainingOwner() = runBlocking {
        val requests = AtomicInteger()
        val server = server {
            requests.incrementAndGet()
            it.respond(200, "Measured sodium battery cycle life depends on temperature and charge rate in this laboratory report.")
        }
        val url = url(server)
        val reader = reader()
        assertFalse(reader.execute("unknown-owner", args(url)).isError)
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
        withContext(SearchPerformanceRetention { true }) {
            repeat(4) { assertFalse(reader.execute("permitted-$it", args(url)).isError) }
        }
        assertEquals(5, requests.get())
        assertEquals(8, SearchPerformanceLearning.status.value.observations)
        assertNotNull(SearchPerformanceLearning.predictedPageMillis(url, true, "DEFAULT"))
        assertNull(SearchPerformanceLearning.predictedPageMillis(url, false))
    }

    @Test fun unrelatedBodyCannotEarnInstantSpeedCreditAndResetClearsBothHistories() = runBlocking {
        val server = server {
            it.respond(200, "A guide to making sourdough bread with a detailed overview of flour varieties and baking techniques.")
        }
        val url = url(server)
        val reader = reader()
        val retention = SearchPerformanceRetention { true }
        repeat(4) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            withContext(retention + policy + PassageSelection("ceramic turbine manufacturing")) {
                assertFalse(reader.execute("off-topic-$it", args(url)).isError)
            }
        }
        assertTrue(SearchPerformanceLearning.pagePriority(url) > 0L)
        assertNull(SearchPerformanceLearning.predictedPageMillis(url))
        val recent = ResearchAcquisitionPlan.pagePerformance
        assertTrue(recent.expectedMillis(url) > 2_000L)
        assertEquals(2_000L, recent.expectedMillis(url, "cellular"))
        SearchPerformanceLearning.reset()
        assertEquals(0L, SearchPerformanceLearning.pagePriority(url))
        assertEquals(2_000L, recent.expectedMillis(url))
    }

    @Test fun liveOwnerRevocationDropsAnInFlightDownloadObservation() = runBlocking {
        val received = CompletableDeferred<Unit>()
        val release = CountDownLatch(1).also(responseGates::add)
        val server = server {
            received.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            it.respond(200, "A complete retained public article arrived after the chat owner revoked history permission.")
        }
        val permitted = AtomicBoolean(true)
        val reading = async {
            withContext(SearchPerformanceRetention { permitted.get() }) { reader().execute("revoked", args(url(server))) }
        }
        withTimeout(3_000) { received.await() }
        permitted.set(false)
        release.countDown()
        assertFalse(withTimeout(3_000) { reading.await() }.isError)
        assertEquals(0, SearchPerformanceLearning.status.value.observations)
    }

    @Test fun documentRequestsDoNotBorrowTheHtmlLatencyPrior() = runBlocking {
        val received = CompletableDeferred<Unit>()
        val release = CountDownLatch(1).also(responseGates::add)
        val server = server {
            received.complete(Unit)
            check(release.await(8, TimeUnit.SECONDS))
            it.respond(200, "A document extraction request can receive readable text after the ordinary HTML latency estimate has expired.")
        }
        val url = url(server)
        repeat(4) {
            val ticket = requireNotNull(SearchPerformanceLearning.beginPage(url, allowed = true, mode = "DEFAULT"))
            SearchPerformanceLearning.record(ticket, SearchPerformanceOutcome.USEFUL, 10, quality = 80, allowed = true)
        }
        assertEquals(10L, requireNotNull(SearchPerformanceLearning.predictedPageMillis(url, mode = "DEFAULT")))
        val reading = async {
            withContext(SearchPerformanceRetention { true }) {
                reader().execute(
                    "document-deadline",
                    buildJsonObject {
                        put("url", url)
                        put("extractDocument", true)
                    }
                )
            }
        }
        withTimeout(3_000) { received.await() }
        // The HTML prior would impose the three-second minimum on a fresh reader.
        delay(3_300)
        assertFalse(reading.isCompleted)
        release.countDown()
        assertFalse(withTimeout(3_000) { reading.await() }.isError)
    }

    @Test fun negativeCacheDoesNotTrainAnotherPhysicalSourceFailure() = runBlocking {
        val requests = AtomicInteger()
        val server = server {
            requests.incrementAndGet()
            it.respond(403, "The source refuses access")
        }
        val reader = reader()
        withContext(SearchPerformanceRetention { true }) {
            assertTrue(reader.execute("denied", args(url(server))).isError)
            assertEquals(2, SearchPerformanceLearning.status.value.observations)
            assertFalse(reader.execute("cached-denial", args(url(server))).dispatched)
            assertEquals(2, SearchPerformanceLearning.status.value.observations)
        }
        assertEquals(1, requests.get())
    }

    @Test fun conversionFailuresAreAttributedToTheReaderInsteadOfThePublisher() = runBlocking {
        val server = server {
            it.respond(200, "<article>A complete article with enough useful readable context to support a research preview.</article>", html = true)
        }
        val url = url(server)
        val pageTicket = requireNotNull(SearchPerformanceLearning.beginPage(url, allowed = true, mode = "DEFAULT"))
        withContext(SearchPerformanceRetention { true }) {
            val healthy = reader()
            repeat(4) { assertFalse(healthy.execute("healthy-$it", args(url)).isError) }
            val broken = ReadUrlTool(
                dns = Dns { listOf(InetAddress.getByName("127.0.0.1")) },
                allowAddress = { it.isLoopbackAddress },
                htmlToText = { throw IllegalStateException("conversion fixture failure") }
            )
            repeat(3) { assertEquals("READER_FAILED", broken.execute("broken-$it", args(url)).errorCode) }
        }
        withTimeout(3_000) { while (!SearchPerformanceLearning.status.value.persisted) delay(10) }
        val restored = SearchPerformanceBook()
        restored.restore(requireNotNull(storage.value))
        val publisher = requireNotNull(restored.estimate(pageTicket.key))
        val reader = requireNotNull(restored.estimate(requireNotNull(pageTicket.readerKey)))
        assertEquals(4, publisher.samples)
        assertEquals(7, reader.samples)
        assertTrue(reader.usefulRate < publisher.usefulRate)
    }

    private fun reader() = ReadUrlTool(
        dns = Dns { listOf(InetAddress.getByName("127.0.0.1")) },
        allowAddress = { it.isLoopbackAddress },
        htmlToText = { org.jsoup.Jsoup.parse(it).text() }
    )
    private fun args(url: String) = buildJsonObject { put("url", url) }
    private fun url(server: HttpServer) = "http://performance-${server.address.port}.test:${server.address.port}/article"
    private fun server(handler: (HttpExchange) -> Unit): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also {
        it.createContext("/") { exchange -> exchange.use { handler(it) } }
        it.start()
        servers += it
    }
    private fun HttpExchange.respond(status: Int, text: String, html: Boolean = false) {
        responseHeaders.add("Content-Type", if (html) "text/html; charset=utf-8" else "text/plain; charset=utf-8")
        val bytes = text.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.write(bytes)
    }
}
