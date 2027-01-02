package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.model.ResearchUserLimits
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebSession
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayCrawlTest {
    private val url = "https://example.org/"
    private val id = "a".repeat(64)
    private val source = "b".repeat(64)
    private val text = "Before 🚲 after"
    private val page = buildJsonObject {
        put("sourceId", source)
        put("evidenceId", source)
        put("contentHash", crawlHash(text))
        put("url", url)
        put("finalUrl", url)
        put("text", text)
        put("complete", true)
        put("backend", "html")
        put("retrievedAt", 123456789L)
        put("sourceType", "live")
    }

    private fun status(state: String) = buildJsonObject {
        put("state", state)
        put("jobId", id)
        put("physicalRequests", 2)
        put("attemptedPages", 1)
        put("downloadedBytes", 350)
        put("uniqueSources", 1)
        put("evidenceIds", JsonArray(listOf(JsonPrimitive(source))))
        put("results", JsonArray(listOf(page)))
    }

    @Test
    fun observedResultsPreserveGatewayAttributionCostsAndFinalBenchmark() {
        val ranks = buildJsonObject { put("approved", 3) }
        val receipt = buildJsonObject {
            put("evidenceId", source)
            put("providerRanks", ranks)
            put("foundBy", JsonArray(listOf(JsonPrimitive("approved"))))
            put("publishedDate", "2025-10-09")
        }
        val measured = buildJsonObject {
            status("completed").forEach { (key, value) -> put(key, value) }
            put("receipts", JsonArray(listOf(receipt)))
            put("searchRequests", 1)
            put("providerReservedMicrousd", 100)
            put("reservedCostMicrousd", 250)
            put("retryCount", 1)
            put(
                "benchmark",
                buildJsonObject {
                    put("firstUsefulMs", 110)
                    put("elapsedMs", 125)
                    put("capturedPages", 1)
                    put("distinctHosts", 1)
                    put("duplicateCount", 0)
                    put("errors", 0)
                }
            )
        }
        val progress = GatewayCrawlProgress("owner", "ultra", 5).observe(measured, 10)
        assertEquals(ranks, progress.receipts[source]?.get("providerRanks"))
        assertEquals(100L, progress.providerReservedMicrousd)
        assertEquals(250L, progress.readerReservedMicrousd)
        assertEquals(1, progress.retryCount)
        assertFalse(progress.providerCostUnknown)
        assertEquals(110L, progress.benchmark?.firstUsefulMs)
        assertEquals(125L, progress.benchmark?.elapsedMs)
        assertNull(GatewayCrawlProgress("owner", "pro", 5).observe(status("completed"), 10).benchmark)
    }

    @Test
    fun automaticResearchIsBoundedAndSeededReadsDoNotTransmitTheQuestion() {
        val plans = listOf("instant", "medium", "high", "extra_high", "pro", "ultra").map { GatewayCrawlPlan.forLevel(it) }
        assertEquals(listOf(2, 5, 10, 20, 40, 60), plans.map { it.sources })
        assertEquals(listOf(0, 1, 1, 2, 3, 4), plans.map { it.depth })
        val plan = plans.last().bounded(3, 1)
        val request = plan.request(id, listOf(url), "private context", false)
        assertEquals(3, plan.sources)
        assertEquals(1, plan.depth)
        assertEquals(JsonPrimitive(true), (request["options"] as JsonObject)["automatic"])
        assertEquals(request["operationId"], request["rootRunId"])
        assertFalse("private context" in request.toString())
        assertTrue(runCatching { plan.request(id, emptyList(), "query", false) }.isFailure)
        assertEquals("query", plan.request(id, emptyList(), "query", true).crawlString("query"))
    }

    @Test
    fun negotiatedCrawlKeepsAllSixLevelsAndNarrowsOlderHostsBeforeDispatch() {
        val levels = listOf("instant", "medium", "high", "extra_high", "pro", "ultra")
        val plans = levels.map { GatewayCrawlPlan.forLevel(it).bounded(100, 5, 8) }
        assertEquals(levels, plans.map { it.negotiated(true).level })
        assertEquals(levels.dropLast(1) + "pro", plans.map { it.negotiated(false).level })
        assertEquals(listOf(4, 10, 20, 50, 100, 100), plans.map { it.pages })
        assertEquals(listOf(12, 35, 85, 220, 500, 500), plans.map { it.requests })
        assertEquals(listOf(15, 40, 90, 300, 900, 180), plans.map { it.seconds })
        assertEquals(listOf(4, 4, 4, 4, 4, 8), plans.map { it.workers })
        assertEquals(plans.take(5), plans.take(5).map { it.negotiated(false) })
        assertEquals(plans[4].copy(seconds = 180), plans.last().negotiated(false))
        val tight = plans.last().bounded(7, 1, 2).copy(bytes = 4096, requests = 8, seconds = 30)
        val current = tight.negotiated(true)
        val legacy = tight.negotiated(false)
        assertEquals(7, current.pages)
        assertEquals(2, legacy.pages)
        assertEquals(2, legacy.sources)
        assertEquals(1, legacy.depth)
        assertEquals(4096, legacy.bytes)
        assertEquals(8, legacy.requests)
        assertEquals(30, legacy.seconds)
        val oldOptions = legacy.request(id, listOf(url), "private", false)["options"] as JsonObject
        val newOptions = current.request(id, listOf(url), "private", false)["options"] as JsonObject
        assertFalse("maxWorkers" in oldOptions)
        assertEquals(JsonPrimitive("pro"), oldOptions["level"])
        assertEquals(JsonPrimitive("ultra"), newOptions["level"])
        assertEquals(JsonPrimitive(2), newOptions["maxWorkers"])
    }

    @Test
    fun invalidEvidenceAndSwappedReceiptsAreRejected() {
        assertEquals(text, gatewayCapture(page).content)
        assertEquals(gatewayCapture(page), gatewayCapture(JsonObject(page + ("cacheHit" to JsonPrimitive(true)))))
        for ((key, value) in mapOf("sourceId" to id, "text" to "changed", "finalUrl" to "http://localhost/", "sourceType" to "unknown")) {
            assertTrue(runCatching { gatewayCapture(JsonObject(page + (key to JsonPrimitive(value)))) }.isFailure)
        }
        val accepted = GatewayCrawlProgress("owner", "instant", 1).observe(status("running"), 1)
        assertTrue(runCatching { accepted.copy(jobId = source).observe(status("completed"), 1) }.isFailure)
        assertTrue(runCatching { accepted.copy(physicalRequests = 3).observe(status("completed"), 1) }.isFailure)
    }

    @Test
    fun remoteReservationsRefundOnlyVerifiedUnusedWork() {
        val ledger = ResearchRunLedger("test", ResearchUserLimits(maxRequests = 6, maxDownloadedBytes = 4096))
        val settle = requireNotNull(ledger.reserveGatewayRead("first", 4, 3000))
        assertNull(ledger.reserveGatewayRead("over", 3, 1))
        assertNull(ledger.reserveGatewayRead("over", 1, 1500))
        assertNull(ledger.reserveGatewayRead("first", 1, 1))
        assertTrue(runCatching { settle(5, 200) }.isFailure)
        settle(2, 300)
        assertEquals(2L, ledger.snapshot().physical)
        assertEquals(300L, ledger.snapshot().downloaded)
        requireNotNull(ledger.reserveGatewayRead("unconfirmed", 4, 3000))
        assertEquals(6L, ledger.snapshot().physical)
        assertEquals(3300L, ledger.snapshot().downloaded)
    }

    @Test
    fun lostAckReconcilesFromRootWithoutRepeatingTheWriteAndRetainsExactText() = runBlocking {
        val dir = Files.createTempDirectory("verified-crawl").toFile()
        try {
            val store = CrawlStore(dir)
            val scope = CrawlScope("profile", 7, "7:1:123456789", "revision", true)
            val actions = mutableListOf<String>()
            val limits = GatewayCrawlPlan.forLevel("instant")
            val session = GatewayWebSession("owner") { request ->
                when (request.crawlString("operation")) {
                    "web_research" -> {
                        actions.add("start")
                        error("lost response")
                    }
                    else -> {
                        actions.add(request.crawlString("action"))
                        if (actions.size == 2) assertTrue(request.crawlString("rootRunId").isNotBlank())
                        status("completed")
                    }
                }
            }
            val transitions = mutableListOf<String>()
            val control = GatewayCrawlController(store, scope, limits, false, { true }, { transitions.add(it.state) }) { session }
            val args = buildJsonObject { put("url", url) }
            val lost = requireNotNull(control.start(args, "one", true) {})
            assertEquals("INTERRUPTED", lost.state)
            val done = requireNotNull(control.start(args, "one", true) {})
            assertEquals("COMPLETED", done.state)
            assertEquals(listOf("start", "status", "results"), actions)
            assertEquals(text, CrawlStore(dir).page(scope, source)?.content)
            val native = dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlTool()
            val crawler = MultiCrawlerTool(
                store,
                scope,
                listOf(CrawlEngine("native", "Reader", native)),
                native,
                4,
                0,
                { true },
                gateway = control
            )
            val evidence = WebIntelligenceTool("web_evidence", crawler)
            val range = buildJsonObject {
                put("jobId", done.id)
                put("sourceId", source)
                put("start", 7)
                put("end", 9)
            }
            val receipt = evidence.execute("range", range)
            assertFalse(receipt.isError)
            val result = (receipt.content as ToolResultContent.Json).value as JsonObject
            assertEquals("🚲", result.crawlString("passage"))
            assertEquals(8, result.crawlInt("endCodePoint"))
            assertTrue(evidence.execute("split", JsonObject(range + ("end" to JsonPrimitive(8)))).isError)
            assertEquals(3, actions.size)
            assertEquals(listOf("RUNNING", "COMPLETED"), transitions)
        } finally {
            dir.deleteRecursively()
        }
    }
}
