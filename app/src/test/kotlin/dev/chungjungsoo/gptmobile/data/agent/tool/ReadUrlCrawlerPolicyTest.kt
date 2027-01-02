package dev.chungjungsoo.gptmobile.data.agent.tool

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext
import dev.chungjungsoo.gptmobile.data.agent.ResearchBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.crawl.CrawlPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRequestPolicy
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerResourcePool
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerRobotsRequest
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadUrlCrawlerPolicyTest {
    private val servers = mutableListOf<HttpServer>()

    @After fun closeServers() {
        servers.forEach { it.stop(0) }
    }

    @Test fun freshRankingReadRetainsTheArticleAndOffersFiguresWithoutFollowingThem() = runBlocking {
        val requests = AtomicInteger()
        val chart = "https://fixture.test/results.jpg"
        val article = server { exchange ->
            requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "text/html")
            val body = """<article>Benchmark rankings<img src="$chart"></article>""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.write(body)
        }
        val reader = ReadUrlTool(
            dns = Dns { listOf(InetAddress.getByName("127.0.0.1")) },
            allowAddress = { it.isLoopbackAddress },
            htmlToText = { org.jsoup.Jsoup.parse(it).text() }
        )
        val location = url(article, "/rankings")
        val arguments = buildJsonObject {
            put("url", location)
            put("includeLinks", true)
            put("extractDocument", false)
            put("documentPageStart", 1)
            put("documentPageLimit", 20)
            put("documentTextOffset", 0)
            put("expectedDocumentSha256", "0".repeat(64))
        }
        val result = reader.execute("article", arguments)
        assertFalse(result.content.toString(), result.isError)
        val record = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(location), record["url"])
        assertEquals(JsonPrimitive("Benchmark rankings"), record["content"])
        assertEquals(JsonPrimitive(chart), record.getValue("citationMetadata").jsonObject["chartImage1"])
        assertFalse(record["figuresInspected"] == JsonPrimitive(true))
        assertEquals(1, requests.get())
        val continuation = buildJsonObject {
            put("url", location)
            put("expectedDocumentSha256", "a".repeat(64))
        }
        assertEquals("SOURCE_CHANGED", reader.execute("continuation", continuation).errorCode)
        assertEquals(2, requests.get())
    }

    @Test fun deadlineWhileWaitingForTheSameUrlDoesNotSendOrChargeAnotherRequest() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val origin = server {
            requests.incrementAndGet()
            entered.complete(Unit)
            release.await(5, TimeUnit.SECONDS)
            it.respond(200, "Verified article text")
        }
        val reader = reader()
        val parameters = args(url(origin, "/locked"))
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 2, 4, 5000)
        withContext(policy) {
            val active = async { reader.execute("first", parameters) }
            try {
                withTimeout(4000) { entered.await() }
                val waiting = withTimeout(1500) { withContext(ReadUrlDeadline(100)) { reader.execute("waiting", parameters) } }
                assertFalse(waiting.dispatched)
                assertEquals("READ_DEADLINE", waiting.errorCode)
                assertEquals(JsonPrimitive(false), waiting.executionReceipt?.get("request_replay_allowed"))
                assertEquals(1, policy.usedPages)
                assertEquals(1, requests.get())
            } finally {
                release.countDown()
            }
            assertFalse(active.await().isError)
            assertFalse(reader.execute("after", parameters).isError)
            assertEquals(2, requests.get())
        }
    }

    @Test fun timedOutReaderRecordsTheCauseAndKeepsTheLastPageForAnIndependentSource() = runBlocking {
        val requests = AtomicInteger()
        val slow = server {
            requests.incrementAndGet()
            Thread.sleep(1500)
            it.respond(200, "Late result")
        }
        val alternative = server { it.respond(200, "Independent report") }
        val reader = reader()
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 2, 4, 5000)
        val args = args(url(slow, "/article"))
        withContext(policy) {
            val expired = withContext(ReadUrlDeadline(0)) { reader.execute("expired", args) }
            assertEquals("READ_DEADLINE", expired.errorCode)
            assertFalse(expired.dispatched)
            assertEquals(0, requests.get())
            assertEquals(0, policy.usedPages)
            val timedOut = withTimeout(3000) { withContext(ReadUrlDeadline(800)) { reader.execute("timeout", args) } }
            assertEquals("TIMEOUT", timedOut.errorCode)
            assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), timedOut.executionReceipt?.get("transport_state"))
            val paused = reader.withOutputLimit(2048).execute("paused", args)
            val receipt = requireNotNull(paused.executionReceipt)
            assertFalse(paused.dispatched)
            assertTrue(receipt.suppressedPage("paused", paused.errorCode))
            assertFalse(receipt.suppressedPage("mismatch", paused.errorCode))
            assertFalse(receipt.suppressedPage("paused", "PERMISSION_REVOKED"))
            assertEquals(1, requests.get())
            assertEquals(1, policy.usedPages)
            assertFalse(reader.execute("alternative", args(url(alternative, "/public"))).isError)
            assertEquals(2, policy.usedPages)
        }
    }

    @Test fun knownDeniedOriginDoesNotSpendTheLastAvailablePage() = runBlocking {
        val blocked = server { it.respond(403, "Denied") }
        val alternative = server { it.respond(200, "Available public report") }
        val reader = reader()
        val policy = AdaptiveWebSearch(IntelligenceEffort.FAST, 1, 2, 4, 5000)
        withContext(policy) {
            assertEquals("SOURCE_ACCESS_BLOCKED", reader.execute("first", args(url(blocked, "/private"))).errorCode)
            val refused = reader.withOutputLimit(2048).execute("second", args(url(blocked, "/second")))
            assertFalse(refused.dispatched)
            assertTrue(requireNotNull(refused.executionReceipt).suppressedPage("second", refused.errorCode))
            assertEquals("SOURCE_ACCESS_BLOCKED", refused.errorCode)
            assertEquals(1, policy.usedPages)
            assertFalse(reader.execute("alternative", args(url(alternative, "/public"))).isError)
            assertEquals(2, policy.usedPages)
        }
    }

    @Test fun retryAfterOnAnotherPathCannotSpendTheLastPageOrInventAStatus() = runBlocking {
        val requests = AtomicInteger()
        val limited = server {
            requests.incrementAndGet()
            it.responseHeaders.add("Retry-After", "60")
            it.respond(503, "Temporarily unavailable")
        }
        val alternative = server { it.respond(200, "Independent report") }
        val policy = AdaptiveWebSearch(IntelligenceEffort.FAST, 1, 2, 4, 5000)
        withContext(policy) {
            val first = reader().execute("first", args(url(limited, "/article")))
            assertEquals("SOURCE_SERVER_ERROR", first.errorCode)
            val deadline = requireNotNull(first.executionReceipt?.get("retryAfterAtMillis"))
            val paused = reader().execute("paused", args(url(limited, "/another-article")))
            assertEquals("RATE_LIMITED", paused.errorCode)
            assertFalse(paused.dispatched)
            assertEquals(deadline, paused.executionReceipt?.get("retryAfterAtMillis"))
            assertNull(paused.executionReceipt?.get("httpStatus"))
            assertNull(paused.executionReceipt?.get("sourceHttpStatus"))
            assertEquals(JsonPrimitive(false), paused.executionReceipt?.get("request_replay_allowed"))
            assertEquals(1, requests.get())
            assertEquals(1, policy.usedPages)
            assertFalse(reader().execute("alternative", args(url(alternative, "/public"))).isError)
            assertEquals(2, policy.usedPages)
        }
    }

    @Test fun authenticationRequiredDoesNotBlockPublicPagesOnTheSameOrigin() = runBlocking {
        val requests = AtomicInteger()
        val page = server { exchange ->
            requests.incrementAndGet()
            if (exchange.requestURI.path == "/private") exchange.respond(401, "Authentication required") else exchange.respond(200, "Public report")
        }
        val reader = reader()
        val privatePage = args(url(page, "/private"))
        val first = reader.execute("private", privatePage)
        assertEquals("SOURCE_ACCESS_BLOCKED", first.errorCode)
        val repeated = reader.withOutputLimit(2048).execute("repeat", privatePage)
        assertFalse(repeated.dispatched)
        assertEquals("SOURCE_ACCESS_BLOCKED", repeated.errorCode)
        assertEquals(JsonPrimitive(401), repeated.executionReceipt?.get("sourceHttpStatus"))
        assertFalse(reader.execute("public", args(url(page, "/public"))).isError)
        assertEquals(2, requests.get())
    }

    @Test fun paymentRequiredIsRememberedOnlyForThisPageInTheCurrentReader() = runBlocking {
        val requests = AtomicInteger()
        val page = server { exchange ->
            requests.incrementAndGet()
            if (exchange.requestURI.path == "/subscriber") exchange.respond(402, "subscriber-only material") else exchange.respond(200, "Public release")
        }
        val reader = reader()
        val paid = args(url(page, "/subscriber"))
        assertEquals("SOURCE_PAYMENT_REQUIRED", reader.execute("paid", paid).errorCode)
        val skipped = reader.execute("repeat", paid)
        assertFalse(skipped.dispatched)
        assertEquals("SOURCE_PAYMENT_REQUIRED", skipped.errorCode)
        assertTrue(requireNotNull(skipped.executionReceipt).suppressedPage("repeat", skipped.errorCode))
        assertFalse(reader.execute("other", args(url(page, "/release"))).isError)
        assertEquals(2, requests.get())
    }

    @Test fun completeRobotsTransportIgnoresDisplayExcerptAndUsesMatchingIdentity() = runBlocking {
        var userAgent: String? = null
        val policyBody = "# ${"x".repeat(520 * 1024)}\nUser-agent: GPTMobileCrawler\nDisallow: /private\n"
        val server = server { exchange ->
            userAgent = exchange.requestHeaders.getFirst("User-Agent")
            exchange.respond(200, policyBody)
        }
        val url = url(server, "/robots.txt")
        val metadata = CrawlerRobotsRequest(url)
        val result = withContext(metadata + ToolOutputAllowance(8)) { reader().withOutputLimit(8).execute("policy", args(url)) }
        assertFalse(result.content.toString(), result.isError)
        assertEquals(CrawlPolicy.USER_AGENT, userAgent)
        assertFalse(requireNotNull(metadata.policy).allows(url(server, "/private")))
        assertTrue(requireNotNull(metadata.policy).allows(url(server, "/public")))
        assertTrue((result.content as ToolResultContent.Text).text.length < 100)
    }

    @Test fun oversizedRobotsNeverAuthorizesItsTruncatedPrefix() = runBlocking {
        val server = server { it.respond(200, "User-agent: *\nAllow: /\n#" + "x".repeat(CrawlPolicy.MAX_ROBOTS_BYTES)) }
        val url = url(server, "/robots.txt")
        val metadata = CrawlerRobotsRequest(url)
        val budget = ResearchBudget(10)
        val result = withContext(metadata + ResearchAcquisitionContext(budget) { emptyList() }) { reader().execute("incomplete", args(url)) }
        assertTrue(result.isError)
        assertNull(metadata.policy)
        assertEquals(CrawlPolicy.MAX_ROBOTS_BYTES + 1, budget.snapshot().downloadedBytes)
        assertEquals(1, budget.snapshot().physicalRequests)
    }

    @Test fun negativeCacheKeepsObserved404AcrossReaderInstancesWithoutANewRequest() = runBlocking {
        val calls = AtomicInteger()
        val server = server {
            calls.incrementAndGet()
            it.respond(404, "Missing")
        }
        val arguments = args(url(server, "/robots.txt"))
        val first = reader().execute("first", arguments)
        val cached = reader().execute("cached", arguments)
        assertEquals(JsonPrimitive(404), first.executionReceipt?.get("httpStatus"))
        assertEquals(JsonPrimitive(404), cached.executionReceipt?.get("sourceHttpStatus"))
        assertEquals(JsonPrimitive("NEGATIVE_CACHE"), cached.executionReceipt?.get("source_availability_observation"))
        assertFalse(cached.dispatched)
        assertEquals(1, calls.get())
    }

    @Test fun redirectToDisallowedPathStopsBeforeDestinationAndReleasesPermits() = runBlocking {
        val paths = CopyOnWriteArrayList<String>()
        val server = server { exchange ->
            paths += exchange.requestURI.path
            when (exchange.requestURI.path) {
                "/robots.txt" -> exchange.respond(200, "User-agent: *\nDisallow: /private\n")
                "/allowed" -> {
                    exchange.responseHeaders.add("Location", "/private")
                    exchange.respond(302, "")
                }
                else -> exchange.respond(200, "This disallowed content must never be fetched.")
            }
        }
        val reader = reader()
        var robots: CrawlPolicy.RobotsPolicy? = null
        val checked = mutableListOf<String>()
        val policy = CrawlerRequestPolicy(setOf("fixture.test"), 1, { true }, allowedPorts = setOf(server.address.port)) { destination ->
            checked += destination
            if (robots == null) {
                val metadata = CrawlerRobotsRequest(url(server, "/robots.txt"))
                val acquired = withContext(metadata) { reader.execute("robots", args(metadata.url)) }
                check(!acquired.isError)
                robots = metadata.policy
            }
            requireNotNull(robots).allows(destination)
        }
        val result = withTimeout(5000) { withContext(policy) { reader.execute("redirect", args(url(server, "/allowed"))) } }
        assertTrue(result.isError)
        assertEquals("ROBOTS_DENIED", result.errorCode)
        assertEquals(listOf("/robots.txt", "/allowed"), paths)
        assertEquals(listOf(url(server, "/allowed"), url(server, "/private")), checked)
        assertEquals(0, CrawlerResourcePool.acquisitionActive)
    }

    @Test fun oneContentPageAllowsRobotsAndRedirectsWhileEveryRequestAndByteIsCharged() = runBlocking {
        val paths = CopyOnWriteArrayList<String>()
        val policyText = "User-agent: *\nAllow: /\n"
        val sourceText = "A complete readable source."
        val server = server { exchange ->
            paths += exchange.requestURI.path
            when (exchange.requestURI.path) {
                "/robots.txt" -> exchange.respond(200, policyText)
                "/start" -> {
                    exchange.responseHeaders.add("Location", "/final")
                    exchange.respond(302, "")
                }
                else -> exchange.respond(200, sourceText)
            }
        }
        val reader = reader()
        var saved: CrawlPolicy.RobotsPolicy? = null
        val policy = CrawlerRequestPolicy(setOf("fixture.test"), 1, { true }, allowedPorts = setOf(server.address.port)) { destination ->
            if (saved == null) {
                val metadata = CrawlerRobotsRequest(url(server, "/robots.txt"))
                check(!withContext(metadata) { reader.execute("robots", args(metadata.url)) }.isError)
                saved = metadata.policy
            }
            requireNotNull(saved).allows(destination)
        }
        val effort = AdaptiveWebSearch(IntelligenceEffort.INSTANT, 2, 1, 3, 2800)
        val physical = ResearchBudget(10)
        var contentReservations = 0
        val pages = RetrievalPageAdmission { ++contentReservations <= 1 }
        val result = withTimeout(6000) { withContext(policy + effort + pages + ResearchAcquisitionContext(physical) { emptyList() }) { reader.execute("page", args(url(server, "/start"))) } }
        assertFalse(result.content.toString(), result.isError)
        assertEquals(1, contentReservations)
        assertEquals(1, effort.usedPages)
        assertEquals(listOf("/robots.txt", "/start", "/final"), paths)
        assertEquals(3, physical.snapshot().physicalRequests)
        assertEquals(policyText.toByteArray().size + sourceText.toByteArray().size, physical.snapshot().downloadedBytes)
    }

    @Test fun observedSeedCanonicalAliasIsCheckedBeforeContentAndOtherHostsStayBlocked() = runBlocking {
        val hosts = CopyOnWriteArrayList<String>()
        val server = server { exchange ->
            hosts += exchange.requestHeaders.getFirst("Host").substringBefore(':')
            if (exchange.requestURI.path == "/start") {
                exchange.responseHeaders.add("Location", "http://www.fixture.test:${exchange.localAddress.port}/final")
                exchange.respond(302, "")
            } else {
                exchange.respond(200, "Canonical public article")
            }
        }
        val checked = mutableListOf<String>()
        val policy = CrawlerRequestPolicy(setOf("fixture.test"), 1, { true }, allowedPorts = setOf(server.address.port), allowSeedCanonicalRedirect = true) {
            checked += it
            true
        }
        val result = withContext(policy) {
            reader().execute(
                "canonical",
                buildJsonObject {
                    put("url", url(server, "/start"))
                    put("includeDomains", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("fixture.test"))))
                }
            )
        }
        assertFalse(result.content.toString(), result.isError)
        assertEquals(listOf("fixture.test", "www.fixture.test"), hosts)
        assertEquals(setOf("fixture.test", "www.fixture.test"), policy.hosts)
        assertTrue(checked.last().contains("www.fixture.test"))
        assertTrue(runCatching { policy.validate("https://unrelated.example/page") }.isFailure)
    }

    @Test fun metadataCannotBypassTheHardPhysicalRequestOrByteLimit() = runBlocking {
        val calls = AtomicInteger()
        val server = server {
            calls.incrementAndGet()
            it.respond(200, "User-agent: *\nAllow: /\n")
        }
        val reader = reader()
        val physical = ResearchBudget(1)
        withContext(ResearchAcquisitionContext(physical) { emptyList() }) {
            val metadata = CrawlerRobotsRequest(url(server, "/robots.txt"))
            assertFalse(withContext(metadata) { reader.execute("robots", args(metadata.url)) }.isError)
            assertTrue(reader.execute("page", args(url(server, "/page"))).isError)
        }
        assertEquals(1, calls.get())
        val tiny = ResearchBudget(10, downloadLimitBytes = 4)
        val metadata = CrawlerRobotsRequest(url(server, "/another-robots.txt"))
        val failure = withContext(metadata + ResearchAcquisitionContext(tiny) { emptyList() }) { reader.execute("bytes", args(metadata.url)) }
        assertTrue(failure.isError)
        assertNull(metadata.policy)
        assertEquals(1, tiny.snapshot().physicalRequests)
    }

    @Test fun crawlerPolicyStillRejectsMixedPublicPrivateDnsBeforeDispatch() = runBlocking {
        val calls = AtomicInteger()
        val server = server {
            calls.incrementAndGet()
            it.respond(200, "Unexpected")
        }
        val dns = Dns { listOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("127.0.0.1")) }
        val policy = CrawlerRequestPolicy(setOf("fixture.test"), 1, { true }, allowedPorts = setOf(server.address.port)) { true }
        val result = withContext(policy) { ReadUrlTool(dns = dns).execute("unsafe", args(url(server, "/page"))) }
        assertTrue(result.isError)
        assertEquals(0, calls.get())
        assertEquals(0, CrawlerResourcePool.acquisitionActive)
    }

    @Test fun redirectCannotExpandAnAcceptedSourcePort() = runBlocking {
        val otherCalls = AtomicInteger()
        val other = server {
            otherCalls.incrementAndGet()
            it.respond(200, "Outside source port scope")
        }
        val server = server { exchange ->
            exchange.responseHeaders.add("Location", url(other, "/outside"))
            exchange.respond(302, "")
        }
        val policy = CrawlerRequestPolicy(setOf("fixture.test"), 1, { true }, allowedPorts = setOf(server.address.port)) { true }
        val result = withContext(policy) { reader().execute("port-redirect", args(url(server, "/start"))) }
        assertTrue(result.isError)
        assertEquals("SOURCE_SCOPE_BLOCKED", result.errorCode)
        assertEquals(0, otherCalls.get())
    }

    @Test fun redirectResponseCookiesAreNeverSentToTheNextSource() = runBlocking {
        val cookies = CopyOnWriteArrayList<String>()
        val server = server { exchange ->
            cookies += exchange.requestHeaders.getFirst("Cookie").orEmpty()
            if (exchange.requestURI.path == "/start") {
                exchange.responseHeaders.add("Set-Cookie", "sensitive=private")
                exchange.responseHeaders.add("Location", "/final")
                exchange.respond(302, "")
            } else {
                exchange.respond(200, "Public content")
            }
        }
        val policy = CrawlerRequestPolicy(setOf("fixture.test"), 1, { true }, allowedPorts = setOf(server.address.port)) { true }
        val result = withContext(policy) { reader().execute("cookies", args(url(server, "/start"))) }
        assertFalse(result.isError)
        assertEquals(listOf("", ""), cookies)
    }

    private fun reader() = ReadUrlTool(dns = Dns { listOf(InetAddress.getByName("127.0.0.1")) }, allowAddress = { it.isLoopbackAddress })
    private fun args(url: String) = buildJsonObject { put("url", url) }
    private fun url(server: HttpServer, path: String) = "http://fixture.test:${server.address.port}$path"
    private fun server(handler: (HttpExchange) -> Unit): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also {
        it.createContext("/") { exchange -> exchange.use { handler(it) } }
        it.start()
        servers += it
    }
    private fun HttpExchange.respond(status: Int, text: String) {
        responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
        val bytes = text.toByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }
}
