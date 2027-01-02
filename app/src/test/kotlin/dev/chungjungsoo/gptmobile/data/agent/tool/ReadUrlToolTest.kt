package dev.chungjungsoo.gptmobile.data.agent.tool

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedHardLimits
import dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver
import dev.chungjungsoo.gptmobile.data.agent.CombinedReservationStatus
import dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore
import dev.chungjungsoo.gptmobile.data.agent.ResearchAcquisitionContext
import dev.chungjungsoo.gptmobile.data.agent.ResearchBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata
import dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadUrlToolTest {
    @Test fun transientReadUrlCapacityAndConnectivityPrechecksAreRetryable() {
        assertTrue(readUrlPrecheckRetryable("JAVA_HEAP_PRESSURE"))
        assertTrue(readUrlPrecheckRetryable("DNS_RECOVERY"))
        assertFalse(readUrlPrecheckRetryable("INVALID_ARGUMENTS"))
        assertFalse(readUrlPrecheckRetryable("SOURCE_UNAVAILABLE"))
    }

    @Test fun sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl() = runBlocking {
        for ((status, code) in listOf(402 to "SOURCE_PAYMENT_REQUIRED", 404 to "SOURCE_UNAVAILABLE", 503 to "SOURCE_SERVER_ERROR")) {
            val page = server { exchange -> exchange.respond(status, "text/plain", "private upstream response body") }
            val result = tool(allowTestLoopback = true).execute("http-$status", args(page.url("fixture.test", "/private-resource")))
            assertTrue(result.isError)
            assertTrue(result.dispatched)
            assertEquals(code, result.errorCode)
            val receipt = requireNotNull(result.executionReceipt)
            assertEquals(JsonPrimitive(status), receipt["httpStatus"])
            assertEquals(JsonPrimitive("RETRIEVAL"), receipt["phase"])
            assertEquals(JsonPrimitive(true), receipt["requestSent"])
            assertEquals(JsonPrimitive("FAILED"), receipt["state"])
            assertEquals(JsonPrimitive(status == 503), receipt["retryable"])
            assertFalse(result.text().contains("private upstream"))
            assertFalse(receipt.toString().contains("private-resource"))
            assertFalse(result.retainedContent.toString().contains("private upstream"))
            assertFalse(result.retainedContent.toString().contains("private-resource"))
            if (status == 402) assertTrue(result.retainedContent.toString().contains("payment_required"))
        }
    }

    @Test fun cachedAccessAndPaymentRefusalsKeepTheOriginalCauseWithoutSpendingAnotherPage() = runBlocking {
        for (status in listOf(401, 402, 403)) {
            val requests = AtomicInteger()
            val page = server { exchange ->
                requests.incrementAndGet()
                exchange.respond(status, "text/plain", "private access challenge")
            }
            val reader = tool(allowTestLoopback = true)
            val policy = AdaptiveWebSearch(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP, 1, 2, 1, 10000L)
            withContext(policy) {
                val arguments = args(page.url("fixture.test", "/private"))
                val first = reader.execute("refusal", arguments)
                val repeated = reader.withOutputLimit(2048).execute("repeated", arguments)
                assertEquals(if (status == 402) "SOURCE_PAYMENT_REQUIRED" else "SOURCE_ACCESS_BLOCKED", first.errorCode)
                assertTrue(first.dispatched)
                assertEquals(first.errorCode, repeated.errorCode)
                assertFalse(repeated.dispatched)
                assertEquals(JsonPrimitive(false), repeated.executionReceipt?.get("requestSent"))
                assertEquals(JsonPrimitive(false), repeated.executionReceipt?.get("retryable"))
                assertEquals(JsonPrimitive(status), repeated.executionReceipt?.get("sourceHttpStatus"))
                assertFalse(repeated.text().contains("private access challenge"))
                // A 403 denies the origin. A sign-in page can sit beside public pages.
                if (status != 402) {
                    val other = reader.execute("same-origin", args(page.url("fixture.test", "/other")))
                    assertEquals(status == 401, other.dispatched)
                    assertEquals("SOURCE_ACCESS_BLOCKED", other.errorCode)
                }
            }
            val pages = if (status == 401) 2 else 1
            assertEquals(pages, policy.usedPages)
            assertEquals(pages, requests.get())
        }
    }

    @Test fun paymentCooldownIsSharedAcrossReadersWithoutBlockingOtherPages() = runBlocking {
        val requests = AtomicInteger()
        val page = server { exchange ->
            requests.incrementAndGet()
            if (exchange.requestURI.path == "/paid") {
                exchange.respond(402, "text/plain", "private payment challenge")
            } else {
                exchange.respond(200, "text/plain", "Independent public evidence.")
            }
        }
        val arguments = args(page.url("fixture.test", "/paid"))
        val first = tool(allowTestLoopback = true).execute("paid-first", arguments)
        assertEquals("SOURCE_PAYMENT_REQUIRED", first.errorCode)
        assertTrue(first.dispatched)

        val nextReader = tool(allowTestLoopback = true)
        assertTrue(nextReader.coolingDown(page.url("fixture.test", "/paid")))
        assertFalse(nextReader.coolingDown(page.url("fixture.test", "/public")))
        val cached = nextReader.execute("paid-cached", arguments)
        assertEquals("SOURCE_PAYMENT_REQUIRED", cached.errorCode)
        assertFalse(cached.dispatched)
        val receipt = requireNotNull(cached.executionReceipt)
        assertEquals(JsonPrimitive(false), receipt["requestSent"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertEquals(JsonPrimitive(402), receipt["sourceHttpStatus"])
        assertEquals(JsonPrimitive("NEGATIVE_CACHE"), receipt["source_availability_observation"])
        assertFalse(receipt.containsKey("httpStatus"))
        assertFalse(cached.text().contains("private payment challenge"))
        assertEquals(1, requests.get())

        val publicPage = nextReader.execute("public-page", args(page.url("fixture.test", "/public")))
        assertFalse(publicPage.isError)
        assertEquals(2, requests.get())
    }

    @Test fun missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest() = runBlocking {
        for (status in listOf(404, 405, 410)) {
            val requests = AtomicInteger()
            val missingPath = "/missing-$status-private-resource"
            val page = server { exchange ->
                requests.incrementAndGet()
                if (exchange.requestURI.path == missingPath) {
                    exchange.respond(status, "text/plain", "private upstream response body")
                } else {
                    exchange.respond(200, "text/plain", "Distinct readable source.")
                }
            }
            val missingArguments = args(page.url("fixture.test", missingPath))
            val first = tool(allowTestLoopback = true).execute("first-$status", missingArguments)
            assertTrue(first.isError)
            assertTrue(first.dispatched)
            assertEquals("SOURCE_UNAVAILABLE", first.errorCode)
            assertEquals(JsonPrimitive(status), first.executionReceipt?.get("httpStatus"))
            assertEquals(JsonPrimitive(true), first.executionReceipt?.get("requestSent"))
            assertEquals(JsonPrimitive(false), first.executionReceipt?.get("retryable"))
            assertEquals(1, requests.get())

            val nextReader = tool(allowTestLoopback = true)
            val cached = nextReader.execute("cached-$status", missingArguments)
            assertTrue(cached.isError)
            assertFalse(cached.dispatched)
            assertEquals("SOURCE_UNAVAILABLE", cached.errorCode)
            val receipt = requireNotNull(cached.executionReceipt)
            assertEquals(JsonPrimitive("cached-$status"), receipt["callId"])
            assertTrue(cached.text().contains("No new request was sent"))
            assertTrue(first.text().contains("different authorized URL"))
            assertEquals(JsonPrimitive(false), first.executionReceipt?.get("request_replay_allowed"))
            assertEquals(first.executionReceipt?.get("recovery_action"), receipt["recovery_action"])
            assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), receipt["errorCode"])
            assertEquals(JsonPrimitive("PRECHECK"), receipt["phase"])
            assertEquals(JsonPrimitive(false), receipt["requestSent"])
            assertEquals(JsonPrimitive("PRECHECK_REJECTED"), receipt["state"])
            assertEquals(JsonPrimitive(false), receipt["retryable"])
            assertEquals(JsonPrimitive("NEGATIVE_CACHE"), receipt["source_availability_observation"])
            assertFalse(receipt.containsKey("httpStatus"))
            val retained = (cached.retainedContent as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), retained["failureCode"])
            assertEquals(JsonPrimitive("unavailable"), retained["status"])
            assertEquals(JsonPrimitive(""), retained["url"])
            assertFalse(receipt.toString().contains(missingPath))
            assertFalse(retained.toString().contains(missingPath))
            assertFalse(retained.toString().contains("private upstream"))
            assertEquals(1, requests.get())

            val other = nextReader.execute("other-$status", args(page.url("fixture.test", "/available-$status")))
            assertFalse(other.isError)
            assertTrue(other.dispatched)
            assertEquals("Distinct readable source.", other.text())
            assertEquals(2, requests.get())
        }
    }

    @Test fun domainScopeRefusalDoesNotSuppressLaterAuthorizedRead() = runBlocking {
        val requests = AtomicInteger()
        val page = server { exchange ->
            requests.incrementAndGet()
            exchange.respond(200, "text/plain", "Distinct readable source.")
        }
        val reader = tool(
            dns = dns("blocked.test" to listOf("127.0.0.1"), "fixture.test" to listOf("127.0.0.1")),
            allowTestLoopback = true
        )
        val privatePath = "/scope-refused-private-resource"
        val arguments = buildJsonObject {
            put("url", page.url("blocked.test", privatePath))
            put("includeDomains", JsonArray(listOf(JsonPrimitive("fixture.test"))))
        }
        val first = reader.execute("scope-first", arguments)
        assertTrue(first.isError)
        assertFalse(first.dispatched)
        assertEquals("REDIRECT_FAILED", first.errorCode)
        assertContains(first.text(), "domain scope")
        val firstReceipt = requireNotNull(first.executionReceipt)
        assertEquals(JsonPrimitive("REDIRECT_FAILED"), firstReceipt["errorCode"])
        assertEquals(JsonPrimitive("PRECHECK"), firstReceipt["phase"])
        assertEquals(JsonPrimitive(false), firstReceipt["requestSent"])
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), firstReceipt["state"])
        assertFalse(firstReceipt.containsKey("httpStatus"))
        assertFalse(firstReceipt.containsKey("source_availability_observation"))
        assertEquals(0, requests.get())

        val repeated = reader.execute("scope-repeated", arguments)
        assertTrue(repeated.isError)
        assertFalse(repeated.dispatched)
        assertEquals("REDIRECT_FAILED", repeated.errorCode)
        assertEquals(JsonPrimitive("DOMAIN_SCOPE"), repeated.executionReceipt?.get("reader_refusal"))
        assertFalse(requireNotNull(repeated.executionReceipt).containsKey("httpStatus"))
        assertEquals(0, requests.get())

        val other = reader.execute(
            "scope-other",
            buildJsonObject {
                put("url", page.url("blocked.test", privatePath))
                put("includeDomains", JsonArray(listOf(JsonPrimitive("blocked.test"))))
            }
        )
        assertFalse(other.isError)
        assertTrue(other.dispatched)
        assertEquals("Distinct readable source.", other.text())
        assertEquals(1, requests.get())
    }

    @Test fun turnSuppressionAfterUnsupportedBinaryDoesNotInventMissingSourceEvidence() = runBlocking {
        val requests = AtomicInteger()
        val privatePath = "/binary-private-resource"
        val page = server { exchange ->
            requests.incrementAndGet()
            if (exchange.requestURI.path == privatePath) {
                exchange.respond(200, "application/octet-stream", "private upstream response body")
            } else {
                exchange.respond(200, "text/plain", "Distinct readable source.")
            }
        }
        val reader = tool(allowTestLoopback = true)
        val arguments = args(page.url("fixture.test", privatePath))
        val first = reader.execute("binary-first", arguments)
        assertTrue(first.isError)
        assertTrue(first.dispatched)
        assertEquals("READER_FAILED", first.errorCode)
        assertContains(first.text(), "binary content")
        val firstReceipt = requireNotNull(first.executionReceipt)
        assertEquals(JsonPrimitive("READER_FAILED"), firstReceipt["errorCode"])
        assertEquals(JsonPrimitive("RETRIEVAL"), firstReceipt["phase"])
        assertEquals(JsonPrimitive(true), firstReceipt["requestSent"])
        assertEquals(JsonPrimitive("FAILED"), firstReceipt["state"])
        assertFalse(firstReceipt.containsKey("source_availability_observation"))
        assertFalse(first.text().contains("private upstream"))
        assertEquals(1, requests.get())

        val suppressed = reader.execute("binary-suppressed", arguments)
        assertLocalTurnSuppression(suppressed, "binary-suppressed", privatePath)
        assertEquals(1, requests.get())

        val other = reader.execute("binary-other", args(page.url("fixture.test", "/available")))
        assertFalse(other.isError)
        assertTrue(other.dispatched)
        assertEquals("Distinct readable source.", other.text())
        assertEquals(2, requests.get())
    }

    @Test fun `research limits retain budget classification and actual dispatch evidence`() = runBlocking {
        var requests = 0
        val page = server { exchange ->
            requests++
            exchange.respond(200, "text/plain", "source evidence")
        }
        val exhausted = ResearchBudget(1).also { assertTrue(it.tryChargeRequests(1)) }
        val precheck = withContext(ResearchAcquisitionContext(exhausted) { emptyList() }) {
            tool(allowTestLoopback = true).execute("request-limit", args(page.url("fixture.test", "/evidence")))
        }
        assertEquals("BUDGET_EXHAUSTED", precheck.errorCode)
        assertFalse(precheck.dispatched)
        assertEquals(0, requests)
        val download = withContext(ResearchAcquisitionContext(ResearchBudget(2, downloadLimitBytes = 3)) { emptyList() }) {
            tool(allowTestLoopback = true).execute("download-limit", args(page.url("fixture.test", "/evidence")))
        }
        assertEquals("BUDGET_EXHAUSTED", download.errorCode)
        assertTrue(download.dispatched)
        assertEquals(1, requests)
    }

    @Test fun invalidDocumentIsAConfirmedReaderFailureWithoutTransportRetries() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory().toFile()
        try {
            val context = io.mockk.mockk<android.content.Context>()
            io.mockk.every { context.cacheDir } returns directory
            val requests = AtomicInteger()
            val page = server { exchange ->
                requests.incrementAndGet()
                exchange.respond(200, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "private invalid document")
            }
            val reader = ReadUrlTool(
                dns = dns("fixture.test", "127.0.0.1"),
                allowAddress = { it.isLoopbackAddress },
                documentContext = context
            )
            val result = reader.execute(
                "document",
                buildJsonObject {
                    put("url", page.url("fixture.test", "/private"))
                    put("documentPageStart", 1)
                    put("documentPageLimit", 100)
                    put("extractDocument", true)
                }
            )
            assertTrue(result.dispatched)
            assertEquals("READER_FAILED", result.errorCode)
            assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
            assertEquals(JsonPrimitive(false), result.executionReceipt?.get("retryable"))
            assertFalse(result.text().contains("private"))
            assertEquals(JsonPrimitive(true), result.executionReceipt?.get("bodyReceived"))
            assertEquals(JsonPrimitive("DOCUMENT_EXTRACTION_FAILED"), result.executionReceipt?.get("reader_refusal"))
            assertFalse(result.executionReceipt.toString().contains("private invalid document"))
            val repeated = reader.withOutputLimit(2048).execute(
                "retry",
                buildJsonObject {
                    put("url", page.url("fixture.test", "/private"))
                    put("extractDocument", true)
                }
            )
            assertFalse(repeated.dispatched)
            assertEquals(JsonPrimitive(false), repeated.executionReceipt?.get("requestSent"))
            assertEquals(JsonPrimitive("DOCUMENT_EXTRACTION_COOLDOWN"), repeated.executionReceipt?.get("reader_refusal"))
            assertEquals(1, requests.get())
            val pinned = reader.execute(
                "new-pin",
                buildJsonObject {
                    put("url", page.url("fixture.test", "/private"))
                    put("extractDocument", true)
                    put("expectedDocumentSha256", "a".repeat(64))
                }
            )
            assertTrue(pinned.dispatched)
            assertEquals("SOURCE_CHANGED", pinned.errorCode)
            assertEquals(2, requests.get())
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun `document download requires EOF within the byte limit`() = runBlocking {
        val input = java.io.ByteArrayInputStream(ByteArray(8193))
        val output = java.io.ByteArrayOutputStream()
        assertTrue(
            runCatching {
                copyCompleteDocument({ input.read(it) }, { bytes, size -> output.write(bytes, 0, size) }, maxBytes = 8192)
            }.isFailure
        )
        assertEquals(8192, output.size())
        val exact = java.io.ByteArrayInputStream(ByteArray(8192))
        copyCompleteDocument({ exact.read(it) }, { _, _ -> }, maxBytes = 8192)
    }

    @Test fun `document download cancellation propagates before parsing`() = runBlocking {
        assertTrue(
            runCatching {
                copyCompleteDocument({ throw kotlinx.coroutines.CancellationException("fixture") }, { _, _ -> })
            }.exceptionOrNull() is kotlinx.coroutines.CancellationException
        )
    }

    @Test
    fun `rate limit cooldown is shared across reader instances`() = runBlocking {
        var requests = 0
        val page = server { exchange ->
            requests++
            exchange.responseHeaders.add("Retry-After", "120")
            exchange.respond(429, "text/plain", "wait")
        }
        val arguments = args(page.url("fixture.test", "/limited"))
        val first = tool(allowTestLoopback = true).execute("first", arguments)
        assertTrue(first.isError)
        assertEquals("RATE_LIMITED", first.errorCode)
        assertEquals(JsonPrimitive(true), first.executionReceipt?.get("retryable"))
        val second = tool(allowTestLoopback = true).execute("second", arguments)
        assertTrue(second.isError)
        assertTrue(second.text().contains("rate-limited"))
        assertEquals("RATE_LIMITED", second.errorCode)
        assertEquals(JsonPrimitive(429), second.executionReceipt?.get("sourceHttpStatus"))
        assertEquals(JsonPrimitive("NEGATIVE_CACHE"), second.executionReceipt?.get("source_availability_observation"))
        assertEquals(JsonPrimitive(false), second.executionReceipt?.get("retryable"))
        assertEquals(JsonPrimitive(false), second.executionReceipt?.get("request_replay_allowed"))
        assertEquals(null, second.executionReceipt?.get("httpStatus"))
        assertFalse(second.dispatched)
        assertEquals(JsonPrimitive(false), second.executionReceipt?.get("requestSent"))
        assertEquals(1, requests)
    }

    @Test
    fun `relative redirects encode spaces and strip browser fragments`() = runBlocking {
        val page = server { exchange ->
            if (exchange.requestURI.path == "/start") {
                exchange.responseHeaders.add("Location", "/French history#ancient")
                exchange.respond(302, "text/plain", "")
            } else {
                assertEquals("/French%20history", exchange.requestURI.rawPath)
                exchange.respond(200, "text/plain", "A readable source.")
            }
        }
        val result = tool(allowTestLoopback = true).execute("relative", args(page.url("fixture.test", "/start")))
        assertFalse(result.isError)
        assertEquals("A readable source.", result.text())
    }

    @Test
    fun aSlowNameLookupCannotHoldAPagePastItsTimeLimit() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val reader = tool(
            dns = Dns {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                throw java.net.UnknownHostException("fixture")
            }
        )
        val started = System.nanoTime()
        val result = kotlinx.coroutines.withTimeoutOrNull(300) { reader.execute("slow-dns", args("https://slow.test/")) }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        release.countDown()
        assertNull(result)
        assertTrue("Waited $elapsed ms", elapsed < 10_000)
    }

    @Test
    fun `DNS errors remain DNS errors and do not start a request`() = runBlocking {
        val reader = tool(dns = Dns { throw java.net.UnknownHostException("fixture") })
        val result = reader.execute("dns", args("https://missing.test/"))
        assertTrue(result.isError)
        assertTrue(result.text().contains("DNS", ignoreCase = true))
        assertFalse(result.dispatched)
        assertEquals("DNS_FAILED", result.errorCode)
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), result.executionReceipt?.get("state"))
    }

    private val servers = mutableListOf<HttpServer>()

    @org.junit.Before
    fun resetNetworkFixture() {
        dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.reset()
    }

    @After
    fun stopServers() {
        resetNetworkFixture()
        servers.forEach { it.stop(0) }
    }

    @Test
    fun `definition exposes required url and optional structured links`() {
        val tool = tool(dns = dns("fixture.test", "93.184.216.34"))

        val schema = tool.definition.inputSchema
        val properties = schema["properties"]!!.jsonObject

        assertEquals("read_url", tool.definition.name)
        assertEquals(setOf("url"), schema["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals("string", properties["url"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(false, schema["additionalProperties"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(setOf("url", "includeLinks", "includeDomains", "excludeDomains", "extractDocument", "documentPageStart", "documentPageLimit", "documentTextOffset", "expectedDocumentSha256"), properties.keys)
        assertEquals("boolean", properties["includeLinks"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `special use helper rejects unsafe address ranges`() {
        val rejected = listOf(
            "127.0.0.1",
            "10.1.2.3",
            "172.16.0.1",
            "192.168.1.1",
            "169.254.169.254",
            "100.64.0.1",
            "198.18.0.1",
            "192.0.2.1",
            "198.51.100.1",
            "203.0.113.1",
            "224.0.0.1",
            "240.0.0.1",
            "::1",
            "fc00::1",
            "fd00::1",
            "2001:db8::1",
            "::ffff:10.1.2.3",
            "64:ff9b::7f00:1",
            "64:ff9b:1::1",
            "2002:7f00:1::",
            "2001:0:4136:e378:8000:63bf:3fff:fdd2",
            "::127.0.0.1"
        )

        rejected.forEach { address ->
            assertTrue(address, SpecialUseAddress.isSpecialUse(InetAddress.getByName(address)))
        }
        assertFalse(SpecialUseAddress.isSpecialUse(InetAddress.getByName("93.184.216.34")))
        assertFalse(SpecialUseAddress.isSpecialUse(InetAddress.getByName("2606:2800:220:1:248:1893:25c8:1946")))
    }

    @Test
    fun `loopback private and mixed DNS answers are rejected`() = runBlocking {
        val cases = listOf(
            dns("fixture.test", "127.0.0.1"),
            dns("fixture.test", "10.0.0.5"),
            dns("fixture.test", "93.184.216.34", "192.168.1.10")
        )

        cases.forEachIndexed { index, dns ->
            val result = tool(dns = dns).execute("call-$index", args("http://fixture.test/"))

            assertTrue(result.isError)
            assertContains(result.text(), "unsafe DNS")
        }
    }

    @Test
    fun `DNS answer is pinned despite fake rebind`() = runBlocking {
        val server = server { exchange ->
            exchange.respond(200, "text/plain; charset=utf-8", "first")
        }
        val dns = FlippingDns("fixture.test", "127.0.0.1", "203.0.113.1")

        val result = tool(dns = dns, allowTestLoopback = true).execute("call-1", args(server.url("fixture.test", "/")))

        assertEquals(false, result.isError)
        assertEquals("first", result.text())
        assertEquals(1, dns.lookupCount)
    }

    @Test
    fun `HTTP text success returns normalized text`() = runBlocking {
        val server = server { exchange ->
            exchange.respond(200, "text/plain; charset=utf-8", "  Hello,\n\n\tworld.  ")
        }

        val result = tool(allowTestLoopback = true).execute("call-1", args(server.url("fixture.test", "/text")))

        assertEquals(false, result.isError)
        assertEquals("Hello, world.", result.text())
    }

    @Test
    fun `structured page resolves crawl links against final redirect URL`() = runBlocking {
        val server = server { exchange ->
            if (exchange.requestURI.path == "/start") {
                exchange.respond(302, "text/plain", "", "Location" to "/docs/page")
            } else {
                exchange.respond(200, "text/html", """<a href="next?q=a%20b&amp;x=2">Next</a><a href="javascript:bad()">Bad</a><script src="/script.js"></script>Evidence""")
            }
        }
        val reader = ReadUrlTool(dns = dns("fixture.test", "127.0.0.1"), allowAddress = { it.isLoopbackAddress }, htmlToText = { "Evidence" })
        val result = reader.execute(
            "rich",
            buildJsonObject {
                put("url", server.url("fixture.test", "/start"))
                put("includeLinks", true)
            }
        )
        assertFalse(result.isError)
        val payload = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(server.url("fixture.test", "/docs/page"), payload.getValue("url").jsonPrimitive.content)
        assertEquals(listOf(server.url("fixture.test", "/docs/next?q=a%20b&x=2")), payload.getValue("links").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("Evidence", payload.getValue("content").jsonPrimitive.content)
        assertEquals("false", payload.getValue("truncated").jsonPrimitive.content)
        assertTrue(
            reader.execute(
                "invalid",
                buildJsonObject {
                    put("url", server.url("fixture.test", "/"))
                    put("includeLinks", "true")
                }
            ).isError
        )
    }

    @Test
    fun `HTML reader strips scripts but preserves JSON-LD article body`() = runBlocking {
        val server = server { exchange ->
            exchange.respond(
                200,
                "text/html; charset=utf-8",
                """<html><head>
                    <script>window.OneTrust = { huge: "consent-manager-noise" };</script>
                    <script type="application/ld+json">{"@type":"NewsArticle","articleBody":"The verified article body says the result is 42 ms."}</script>
                    </head><body><div>Cookie preferences and privacy choices.</div></body></html>"""
            )
        }

        val result = tool(allowTestLoopback = true).execute("json-ld", args(server.url("fixture.test", "/article")))

        assertFalse(result.isError)
        assertTrue(result.text().contains("verified article body"))
        assertFalse(result.text().contains("consent-manager-noise"))
    }

    @Test
    fun `declared charset decodes text with UTF-8 fallback`() = runBlocking {
        val latin1 = server { exchange ->
            exchange.respond(200, "text/plain; charset=iso-8859-1", byteArrayOf(0xE9.toByte()))
        }
        val fallback = server { exchange ->
            exchange.respond(200, "text/plain", "한글".toByteArray(Charsets.UTF_8))
        }

        val latin1Result = tool(allowTestLoopback = true).execute("call-1", args(latin1.url("fixture.test", "/latin1")))
        val fallbackResult = tool(allowTestLoopback = true).execute("call-2", args(fallback.url("fixture.test", "/utf8")))

        assertEquals(false, latin1Result.isError)
        assertEquals("é", latin1Result.text())
        assertEquals(false, fallbackResult.isError)
        assertEquals("한글", fallbackResult.text())
    }

    @Test
    fun `redirect validates second host`() = runBlocking {
        var requests = 0
        val server = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://private.test/secret")
        }
        val result = tool(
            dns = dns(
                "fixture.test" to listOf("127.0.0.1"),
                "private.test" to listOf("10.0.0.8")
            ),
            allowTestLoopback = true
        ).execute("call-1", args(server.url("fixture.test", "/redirect")))

        assertTrue(result.isError)
        assertContains(result.text(), "unsafe DNS")
        assertTrue(result.dispatched)
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("state"))
        assertEquals(JsonPrimitive("REDIRECT_PRECHECK"), result.executionReceipt?.get("phase"))
        assertEquals(1, requests)
    }

    @Test
    fun `domain restriction blocks redirects before DNS lookup`() = runBlocking {
        var requests = 0
        val server = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://outside.test/secret")
        }
        var outsideLookups = 0
        val reader = tool(
            dns = Dns { host ->
                if (host == "outside.test") outsideLookups++
                listOf(InetAddress.getByName("127.0.0.1"))
            },
            allowTestLoopback = true
        )
        val result = reader.execute(
            "scope",
            buildJsonObject {
                put("url", server.url("fixture.test", "/redirect"))
                put("includeDomains", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("fixture.test"))))
            }
        )
        assertTrue(result.isError)
        assertContains(result.text(), "domain scope")
        assertEquals(JsonPrimitive("DOMAIN_SCOPE"), result.executionReceipt?.get("reader_refusal"))
        assertTrue(result.dispatched)
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("state"))
        assertEquals(JsonPrimitive("REDIRECT_PRECHECK"), result.executionReceipt?.get("phase"))
        assertEquals(1, requests)
        assertEquals(0, outsideLookups)
    }

    @Test
    fun `redirect DNS failure retains the first response dispatch evidence`() = runBlocking {
        var requests = 0
        var missingLookups = 0
        val page = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://missing.test/next")
        }
        val reader = tool(
            dns = Dns { host ->
                if (host == "missing.test") {
                    missingLookups++
                    throw java.net.UnknownHostException("fixture")
                }
                listOf(InetAddress.getByName("127.0.0.1"))
            },
            allowTestLoopback = true
        )
        val result = reader.execute("redirect-dns", args(page.url("fixture.test", "/redirect")))
        assertTrue(result.isError)
        assertEquals("DNS_FAILED", result.errorCode)
        assertTrue(result.dispatched)
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("state"))
        assertEquals(1, requests)
        assertEquals(1, missingLookups)
    }

    @Test
    fun `redirected read timeout keeps transport uncertainty without mutation debt`() = runBlocking {
        var requests = 0
        val page = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://slow.test/next")
        }
        val reader = tool(
            dns = Dns { host ->
                if (host == "slow.test") throw java.net.SocketTimeoutException("fixture")
                listOf(InetAddress.getByName("127.0.0.1"))
            },
            allowTestLoopback = true
        )
        val result = reader.execute("redirect-timeout", args(page.url("fixture.test", "/redirect")))
        assertTrue(result.isError)
        assertTrue(result.dispatched)
        assertEquals(JsonNull, result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("priorResponseReceived"))
        assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), result.executionReceipt?.get("transport_state"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("state"))
        assertEquals("FAILED", ToolResultEnvelope.executionState(result))
        val normalized = ToolFailureMetadata.receipt(result, "read_url")
        assertTrue(normalized.dispatched)
        assertEquals(JsonPrimitive("FAILED"), normalized.executionReceipt?.get("execution_state"))
        assertEquals("FAILED", ToolResultEnvelope.executionState(normalized))
        assertFalse(SearchFailureRecovery.requiresReconciliation(normalized))
        val policy = AdaptiveWebSearch(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.DEEP, 1, 2, 1, 10000L)
        val repeated = withContext(policy) {
            reader.withOutputLimit(2048).execute("repeat", args(page.url("fixture.test", "/redirect")))
        }
        assertFalse(repeated.dispatched)
        assertEquals(JsonPrimitive(false), repeated.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive("TIMEOUT_COOLDOWN"), repeated.executionReceipt?.get("source_availability_observation"))
        assertEquals(JsonPrimitive("TIMEOUT"), repeated.executionReceipt?.get("original_error_code"))
        assertEquals(JsonPrimitive(false), repeated.executionReceipt?.get("request_replay_allowed"))
        assertTrue(SearchFailureRecovery.blocked(repeated))
        assertEquals(0, policy.usedPages)
        assertEquals(1, requests)
    }

    @Test
    fun `redirect cancellation propagates after confirmed first response`() = runBlocking {
        var requests = 0
        val page = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://cancelled.test/next")
        }
        val reader = tool(
            dns = Dns { host ->
                if (host == "cancelled.test") throw kotlinx.coroutines.CancellationException("fixture")
                listOf(InetAddress.getByName("127.0.0.1"))
            },
            allowTestLoopback = true
        )
        val failure = runCatching { reader.execute("redirect-cancelled", args(page.url("fixture.test", "/redirect"))) }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        assertEquals(1, requests)
    }

    @Test
    fun `redirect request budget stops follow-up without refunding initial dispatch`() = runBlocking {
        var requests = 0
        var nextLookups = 0
        val page = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://next.test/next")
        }
        val reader = tool(
            dns = Dns { host ->
                if (host == "next.test") nextLookups++
                listOf(InetAddress.getByName("127.0.0.1"))
            },
            allowTestLoopback = true
        )
        val result = withContext(ResearchAcquisitionContext(ResearchBudget(1)) { emptyList() }) {
            reader.execute("redirect-budget", args(page.url("fixture.test", "/redirect")))
        }
        assertTrue(result.isError)
        assertEquals("BUDGET_EXHAUSTED", result.errorCode)
        assertTrue(result.dispatched)
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("state"))
        assertEquals(1, requests)
        assertEquals(0, nextLookups)
    }

    @Test
    fun `redirect precheck consumes operation allowance after initial request`() = runBlocking {
        var requests = 0
        val page = server { exchange ->
            requests++
            exchange.respond(302, "text/plain", "", "Location" to "http://outside.test/secret")
        }
        val requested = CombinedPolicyResolver.accept(ConversationCombinedSettings(effort = 100), listOf("a"), mapOf("a" to "model"), "Read a source", acceptedAtMillis = 1)
        val context = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested, hardLimits = CombinedHardLimits(toolOperations = 1)), java.util.UUID.randomUUID().toString(), profileUid = "a", persistBudget = false)
        val store = CombinedTurnBudgetStore.inMemory()
        val reader = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 20, combined = context), combined = context, combinedBudgets = store).bind(tool(allowTestLoopback = true))
        val arguments = buildJsonObject {
            put("url", page.url("fixture.test", "/redirect"))
            put("includeDomains", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("fixture.test"))))
        }
        val result = reader.execute("redirect-operation", arguments)
        assertTrue(result.isError)
        assertTrue(result.dispatched)
        val snapshot = store.open(context).snapshot()
        assertEquals(1L, snapshot.charged.toolOperations)
        assertEquals(CombinedReservationStatus.SETTLED, snapshot.reservations.values.single().status)
        val exhausted = reader.execute("after-redirect", arguments)
        assertTrue(exhausted.isError)
        assertFalse(exhausted.dispatched)
        assertEquals(1L, store.open(context).snapshot().charged.toolOperations)
        assertEquals(1, requests)
    }

    @Test
    fun `redirect stops after five hops`() = runBlocking {
        val server = server { exchange ->
            val next = exchange.requestURI.path.removePrefix("/").toInt() + 1
            exchange.respond(302, "text/plain", "", "Location" to "/$next")
        }

        val result = tool(allowTestLoopback = true).execute("call-1", args(server.url("fixture.test", "/0")))

        assertTrue(result.isError)
        assertContains(result.text(), "too many redirects")
        assertEquals(JsonPrimitive("HOP_LIMIT"), result.executionReceipt?.get("reader_refusal"))
    }

    @Test
    fun `non-2xx missing location and binary responses are errors`() = runBlocking {
        val notFound = server { it.respond(404, "text/plain", "no") }
        val missingLocation = server { it.respond(302, "text/plain", "") }
        val binary = server { it.respond(200, "application/octet-stream", "abc") }

        val cases = listOf(
            notFound.url("fixture.test", "/") to "HTTP 404",
            missingLocation.url("fixture.test", "/") to "missing Location",
            binary.url("fixture.test", "/") to "binary content"
        )

        cases.forEachIndexed { index, (url, message) ->
            val result = tool(allowTestLoopback = true).execute("call-$index", args(url))

            assertTrue(result.isError)
            assertContains(result.text(), message)
            if (message == "missing Location") {
                assertEquals(JsonPrimitive(302), result.executionReceipt?.get("httpStatus"))
                assertEquals("REDIRECT_FAILED", result.errorCode)
                assertEquals(JsonPrimitive("LOCATION_MISSING"), result.executionReceipt?.get("reader_refusal"))
            }
        }
    }

    @Test
    fun `page result honors the remaining run allowance through wrappers`() = runBlocking {
        val page = server { it.respond(200, "text/plain", "Useful evidence. ".repeat(10000)) }
        val reader = MeasuredAgentTool(tool(allowTestLoopback = true))
        val result = withContext(ToolOutputAllowance(1024)) {
            reader.execute("bounded", buildJsonObject { put("url", page.url("fixture.test", "/")) })
        }
        assertFalse(result.isError)
        assertTrue(result.text().isNotBlank())
        assertTrue(result.text().toByteArray().size <= 1024)
    }

    @Test
    fun `oversized text response returns bounded partial evidence instead of failing`() = runBlocking {
        val oversize = server { it.respond(200, "text/plain", "a".repeat(1024 * 1024 + 1)) }
        val reader = tool(allowTestLoopback = true)
        val result = reader.execute(
            "oversize",
            buildJsonObject {
                put("url", oversize.url("fixture.test", "/"))
                put("includeLinks", true)
            }
        )

        assertFalse(result.isError)
        val payload = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals("true", payload.getValue("truncated").jsonPrimitive.content)
        assertTrue(payload.getValue("content").jsonPrimitive.content.isNotBlank())
        assertTrue(payload.getValue("content").jsonPrimitive.content.toByteArray().size <= 64 * 1024)
        assertEquals("1048577", payload.getValue("sourceBytesRead").jsonPrimitive.content)
        assertEquals("false", payload.getValue("sourceComplete").jsonPrimitive.content)
        assertTrue(payload.getValue("truncationReasons").jsonArray.any { it.jsonPrimitive.content.startsWith("SOURCE_BYTE_LIMIT") })
    }

    @Test fun `reader returns a bounded prefix before an oversized chunked response completes`() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val response = server { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(200, 0)
            try {
                exchange.responseBody.write(ByteArray(1024 * 1024 + 1) { 'a'.code.toByte() })
                exchange.responseBody.flush()
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                exchange.close()
            }
        }
        try {
            val result = kotlinx.coroutines.withTimeout(5_000) {
                tool(allowTestLoopback = true).execute(
                    "streaming-limit",
                    buildJsonObject {
                        put("url", response.url("fixture.test", "/large-stream"))
                        put("includeLinks", true)
                    }
                )
            }
            assertFalse(result.isError)
            val payload = (result.content as ToolResultContent.Json).value.jsonObject
            assertEquals("1048577", payload.getValue("sourceBytesRead").jsonPrimitive.content)
            assertEquals("false", payload.getValue("sourceComplete").jsonPrimitive.content)
        } finally {
            release.countDown()
        }
    }

    @Test fun `an exact size source is complete even when display output is shortened`() = runBlocking {
        val page = server { it.respond(200, "text/plain", "a".repeat(1024 * 1024)) }
        val result = tool(allowTestLoopback = true).execute(
            "exact",
            buildJsonObject {
                put("url", page.url("fixture.test", "/exact"))
                put("includeLinks", true)
            }
        )
        val payload = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals("true", payload.getValue("sourceComplete").jsonPrimitive.content)
        assertEquals("true", payload.getValue("truncated").jsonPrimitive.content)
        assertFalse(payload.getValue("truncationReasons").jsonArray.any { it.jsonPrimitive.content.startsWith("SOURCE_BYTE_LIMIT") })
    }

    @Test fun localPageConversionFailureIsNotRetriedAsANetworkOutage() = runBlocking {
        val page = server { exchange -> exchange.respond(200, "text/html", "<article>private article</article>") }
        val reader = ReadUrlTool(
            dns = dns("fixture.test", "127.0.0.1"),
            allowAddress = { it.isLoopbackAddress },
            htmlToText = { error("private parser detail") }
        )
        val result = reader.execute("conversion", args(page.url("fixture.test", "/convert")))
        assertTrue(result.dispatched)
        assertEquals("READER_FAILED", result.errorCode)
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("requestSent"))
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("retryable"))
        assertFalse(result.text().contains("private"))
        assertFalse(result.executionReceipt.toString().contains("private"))
    }

    @Test fun ordinaryPageIgnoresInertLimitButRefusesMismatchedDocumentContinuation() = runBlocking {
        val requests = AtomicInteger()
        val page = server { exchange ->
            requests.incrementAndGet()
            exchange.respond(200, "text/plain", "Web evidence.")
        }
        val reader = tool(allowTestLoopback = true)
        fun arguments(pin: Boolean) = buildJsonObject {
            put("url", page.url("fixture.test", "/article"))
            put("includeDomains", JsonArray(listOf(JsonPrimitive("fixture.test"))))
            put("excludeDomains", JsonArray(emptyList()))
            put("includeLinks", false)
            put("extractDocument", false)
            put("documentPageLimit", 8)
            put("documentPageStart", 1)
            put("documentTextOffset", 0)
            if (pin) put("expectedDocumentSha256", "a".repeat(64))
        }
        val pinned = reader.execute("pinned", arguments(true))
        assertEquals("SOURCE_CHANGED", pinned.errorCode)
        assertTrue(pinned.dispatched)
        assertEquals(JsonPrimitive("DOCUMENT_REPLACED"), pinned.executionReceipt?.get("reader_refusal"))
        assertFalse(pinned.text().contains("Web evidence"))
        assertEquals(1, requests.get())
        val fresh = reader.execute("fresh", arguments(false))
        assertFalse(fresh.isError)
        assertEquals("Web evidence.", fresh.text())
        assertEquals(2, requests.get())
    }

    @Test fun unpinnedDocumentOffsetExplainsHowToResumeWithoutTreatingTheUrlAsInvalid() = runBlocking {
        val reader = tool()
        val argument = buildJsonObject {
            put("url", "https://example.org/private-path.pdf")
            put("documentTextOffset", 512)
        }
        val result = reader.execute("unpinned", argument)
        assertFalse(result.dispatched)
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requestSent"))
        assertTrue(result.text().contains("nextReadArguments"))
        assertTrue(result.text().contains("expectedDocumentSha256"))
        assertFalse(result.text().contains("private-path"))
        assertFalse(result.text().contains("url must be"))
        assertTrue(reader.definition.inputSchema["properties"]!!.jsonObject["documentTextOffset"]!!.jsonObject["description"].toString().contains("expectedDocumentSha256"))
    }

    @Test fun `invalid PDF continuation arguments are rejected without dispatch`() = runBlocking {
        for ((name, value) in listOf("documentPageStart" to 0, "documentPageLimit" to 101, "documentTextOffset" to -1, "documentTextOffset" to 80001, "documentTextOffset" to 1)) {
            val result = tool().execute(
                "invalid-range",
                buildJsonObject {
                    put("url", "https://example.org/file.pdf")
                    put(name, value)
                }
            )
            assertTrue(result.isError)
            assertFalse(result.dispatched)
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
        }
        val invalidHash = tool().execute(
            "invalid-hash",
            buildJsonObject {
                put("url", "https://example.org/file.pdf")
                put("expectedDocumentSha256", "not-a-source-digest")
            }
        )
        assertEquals("INVALID_ARGUMENTS", invalidHash.errorCode)
        assertFalse(invalidHash.dispatched)
    }

    @Test
    fun `UTF-8 output cap does not split code points`() = runBlocking {
        val server = server { exchange ->
            exchange.respond(200, "text/plain; charset=utf-8", "a".repeat(65524) + "😀".repeat(4))
        }

        val result = tool(allowTestLoopback = true).execute("call-1", args(server.url("fixture.test", "/emoji")))

        val text = result.text()
        assertEquals(false, result.isError)
        assertTrue(text.toByteArray(Charsets.UTF_8).size <= 65536)
        assertFalse(text.contains('�'))
        assertTrue(text.contains("Source excerpt truncated"))
    }

    @Test
    fun `malformed URL arguments are rejected`() = runBlocking {
        val cases = listOf(
            "",
            "ftp://fixture.test/",
            "http:///",
            "http://user@fixture.test/",
            "http://fixture.test/path#fragment",
            "http://fixture test/"
        )

        cases.forEachIndexed { index, url ->
            val result = tool().execute("call-$index", args(url))

            assertTrue(result.isError)
        }
    }

    @Test
    fun `denied hosts are not fetched again through bounded readers`() = runBlocking {
        var requests = 0
        val server = server { exchange ->
            requests++
            exchange.respond(403, "text/plain", "Denied")
        }
        val reader = tool(allowTestLoopback = true)
        val first = reader.execute("one", args(server.url("fixture.test", "/one")))
        val second = reader.withOutputLimit(1000).execute("two", args(server.url("fixture.test", "/two")))
        assertTrue(first.isError && first.dispatched)
        assertEquals(JsonPrimitive(403), first.executionReceipt?.get("httpStatus"))
        assertEquals("SOURCE_ACCESS_BLOCKED", second.errorCode)
        assertFalse(second.dispatched)
        assertEquals(JsonPrimitive("TURN_DENIAL_CACHE"), second.executionReceipt?.get("reader_refusal"))
        assertEquals(1, requests)
    }

    @Test
    fun `denial on www leaves the independent bare hostname available`() = runBlocking {
        var requests = 0
        val server = server { exchange ->
            requests++
            if (exchange.requestHeaders.getFirst("Host").startsWith("www.")) {
                exchange.respond(403, "text/plain", "Denied")
            } else {
                exchange.respond(200, "text/plain", "Public source remains available.")
            }
        }
        val reader = ReadUrlTool(
            dns = Dns { listOf(InetAddress.getByName("127.0.0.1")) },
            allowAddress = { it.isLoopbackAddress }
        )

        val denied = reader.execute("denied", args(server.url("www.fixture.test", "/private")))
        val available = reader.withOutputLimit(1000).execute("available", args(server.url("fixture.test", "/public")))
        val repeated = reader.execute("same-origin", args(server.url("www.fixture.test", "/other")))

        assertTrue(denied.isError && denied.dispatched)
        assertFalse(available.isError)
        assertTrue(available.dispatched)
        assertTrue(available.text().contains("Public source remains available."))
        assertEquals("SOURCE_ACCESS_BLOCKED", repeated.errorCode)
        assertFalse(repeated.dispatched)
        assertEquals(2, requests)
    }

    @Test
    fun `small output allowance still finds article after large script header`() = runBlocking {
        val server = server { exchange ->
            exchange.respond(200, "text/html", "<script>" + "noise".repeat(40000) + "</script><article>Verified article result: 42 milliseconds.</article>")
        }
        val reader = tool(allowTestLoopback = true).withOutputLimit(200)
        val result = reader.execute("article", args(server.url("fixture.test", "/article")))
        assertFalse(result.isError)
        assertTrue(result.text().contains("42 milliseconds"))
        assertTrue(result.text().toByteArray().size <= 200)
    }

    private fun tool(
        dns: Dns = dns("fixture.test", "127.0.0.1"),
        allowTestLoopback: Boolean = false
    ): ReadUrlTool = ReadUrlTool(
        dns = dns,
        allowAddress = { allowTestLoopback && it.isLoopbackAddress }
    )

    private fun args(url: String) = buildJsonObject {
        put("url", url)
    }

    private fun server(handler: (HttpExchange) -> Unit): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handler(exchange) }
        server.start()
        servers += server
        return server
    }

    private fun HttpServer.url(host: String, path: String): String = "http://$host:$port$path"

    private val HttpServer.port: Int
        get() = address.port

    private fun HttpExchange.respond(
        status: Int,
        contentType: String,
        body: String,
        vararg headers: Pair<String, String>
    ) = respond(status, contentType, body.toByteArray(Charsets.UTF_8), *headers)

    private fun HttpExchange.respond(
        status: Int,
        contentType: String,
        body: ByteArray,
        vararg headers: Pair<String, String>
    ) {
        responseHeaders.add("Content-Type", contentType)
        headers.forEach { (name, value) -> responseHeaders.add(name, value) }
        sendResponseHeaders(status, body.size.toLong())
        responseBody.use { it.write(body) }
    }

    private fun dns(host: String, vararg addresses: String): Dns = dns(host to addresses.toList())

    private fun dns(vararg entries: Pair<String, List<String>>): Dns {
        val map = entries.toMap()
        return Dns { host ->
            map.getValue(host).map { InetAddress.getByName(it) }
        }
    }

    private fun dev.chungjungsoo.gptmobile.data.agent.AgentToolResult.text(): String = (content as ToolResultContent.Text).text

    private fun assertLocalTurnSuppression(result: AgentToolResult, callId: String, privatePath: String) {
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals("SOURCE_UNAVAILABLE", result.errorCode)
        val receipt = requireNotNull(result.executionReceipt)
        assertEquals(JsonPrimitive(callId), receipt["callId"])
        assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), receipt["errorCode"])
        assertEquals(JsonPrimitive("PRECHECK"), receipt["phase"])
        assertEquals(JsonPrimitive(false), receipt["requestSent"])
        assertEquals(JsonPrimitive("PRECHECK_REJECTED"), receipt["state"])
        assertEquals(JsonPrimitive(false), receipt["retryable"])
        assertEquals(JsonPrimitive("TURN_SUPPRESSION"), receipt["source_availability_observation"])
        assertFalse(receipt.containsKey("httpStatus"))
        val retained = (result.retainedContent as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), retained["failureCode"])
        assertEquals(JsonPrimitive("unavailable"), retained["status"])
        assertEquals(JsonPrimitive(""), retained["url"])
        val evidence = listOf(result.text(), receipt.toString(), retained.toString()).joinToString("\n")
        assertFalse(evidence.contains(privatePath))
        assertFalse(evidence.contains("private upstream"))
        for (status in listOf("404", "405", "410")) assertFalse(evidence.contains(status))
    }

    private fun assertContains(value: String, expected: String) {
        assertTrue("Expected <$value> to contain <$expected>", value.contains(expected))
    }

    private class FlippingDns(
        private val host: String,
        private val firstAddress: String,
        private val reboundAddress: String
    ) : Dns {
        var lookupCount = 0

        override fun lookup(hostname: String): List<InetAddress> {
            check(hostname == host)
            lookupCount += 1
            return listOf(InetAddress.getByName(if (lookupCount == 1) firstAddress else reboundAddress))
        }
    }
}
