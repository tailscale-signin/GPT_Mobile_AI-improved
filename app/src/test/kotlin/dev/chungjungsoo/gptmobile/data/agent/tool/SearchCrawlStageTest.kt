package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchCrawlStageTest {
    @Test fun completeUrlOnlyCapturesAreSharedAcrossConcurrentQueryVariantsAtEveryLevel() = runTest {
        IntelligenceEffort.entries.take(6).forEach { level ->
            val calls = mutableListOf<String>()
            val stage = SearchCrawlStage(listOf(crawler(calls)), 2)
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            kotlinx.coroutines.withContext(policy) {
                val tasks = listOf("topic one", "topic two").map { query ->
                    async { stage.execute(query, listOf(source("https://example.org/a")), query) }
                }
                tasks.forEach { assertEquals(JsonPrimitive(1), it.await()["completedPages"]) }
            }
            assertEquals(level.name, 1, calls.size)
        }
    }

    @Test fun passageSelectionCannotReuseEvidenceFromADifferentQuestion() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 2)
        listOf("first", "second").forEach { question ->
            kotlinx.coroutines.withContext(PassageSelection(question)) {
                stage.execute(question, listOf(source("https://example.org/a")))
            }
        }
        assertEquals(2, calls.size)
    }

    @Test fun expiredRetrievalDeadlineCannotSpendTheOnlyPageSlot() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 1)
        kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(0)) {
            val expired = stage.execute("expired", listOf(source("https://example.org/expired")))
            assertEquals(JsonPrimitive(0), expired["attemptedPages"])
        }
        stage.execute("allowed", listOf(source("https://example.org/allowed")))
        assertEquals(listOf("https://example.org/allowed"), calls)
    }

    @Test fun directExternalReaderHonoursDurablePageAdmission() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls).copy(connectionUid = "external")), 2)
        var approvals = 0
        kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission { ++approvals == 1 }) {
            stage.execute("direct", listOf(source("https://example.org/a"), source("https://example.org/b")))
        }
        assertEquals(2, approvals)
        assertEquals(1, calls.size)
    }

    @Test fun searchWithoutPagePermissionSkipsTheCrawler() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 5)
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, pagesAllowed = false))
        kotlinx.coroutines.withContext(policy) { stage.execute("search", listOf(source("https://example.org/a"))) }
        assertTrue(calls.isEmpty())
        assertEquals(0, policy.usedPages)
    }

    private fun crawler(calls: MutableList<String>): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(
                "read_url",
                "Read a page",
                buildJsonObject {
                    put("properties", buildJsonObject { put("url", buildJsonObject { put("type", "string") }) })
                    put("required", JsonArray(listOf(JsonPrimitive("url"))))
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls += (arguments.getValue("url") as JsonPrimitive).content
                return AgentToolResult(callId, ToolResultContent.Text("Page contents"), false)
            }
        }
        return ResolvedAgentTool(tool, null, "Reader", "read_url", "read_url")
    }
    private fun source(url: String) = buildJsonObject { put("url", url) }

    @Test fun `page ranking favors matching titles and excerpts while retaining ties`() {
        fun lead(title: String, snippet: String) = buildJsonObject {
            put("title", title)
            put("snippet", snippet)
        }
        val unrelated = lead("Sports news", "A football match")
        val relevant = lead("Hulk Hogan death", "Medical examiner findings")
        val excerpt = lead("News", "Hulk Hogan was a wrestler")
        assertEquals(listOf(relevant, excerpt, unrelated), rankPageCandidates("Is Hulk Hogan dead?", listOf(unrelated, excerpt, relevant)))
        assertEquals(listOf(unrelated, relevant), rankPageCandidates("the is", listOf(unrelated, relevant)))
    }

    @Test fun `crawling is app owned and never assigns research to a reviewer`() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 2)
        val result = stage.execute("search", listOf(source("https://example.org/a")))
        assertEquals(listOf("https://example.org/a"), calls)
        assertEquals(JsonPrimitive("search"), result["owner"])
        assertFalse(result.containsKey("review"))
    }

    @Test fun `disabled crawl stage prevents queued page calls`() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 5, stillEnabled = { false })
        stage.execute("search", listOf(source("https://example.org/a")))
        assertTrue(calls.isEmpty())
    }

    @Test fun `direct crawling deduplicates and bounds found pages`() = runTest {
        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        val stage = SearchCrawlStage(listOf(crawler(calls)), 1)
        stage.execute("search", listOf(source("https://example.org/a"), source("https://example.org/a"), source("https://example.org/b")))
        assertEquals(listOf("https://example.org/a"), calls)
    }

    @Test fun `web search descriptions are discovered and crawler names are excluded`() {
        assertTrue(isNamedWebSearch("explore", "Use this tool for web search"))
        assertTrue(isNamedWebSearch("provider_web_search", "Query"))
        assertFalse(isNamedWebSearch("provider_crawler", "Crawl web search results"))
        assertFalse(isNamedWebSearch("read_url", "Read web search pages"))
    }

    @Test fun `repeated searches reuse page evidence and enforce a turn wide page cap`() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 1)
        stage.execute("first", listOf(source("https://example.org/a")))
        val repeated = stage.execute("second", listOf(source("https://example.org/a")))
        stage.execute("third", listOf(source("https://example.org/b")))
        assertEquals(listOf("https://example.org/a"), calls)
        assertEquals(JsonPrimitive(1), repeated["completedPages"])
        assertEquals(JsonPrimitive(true), ((repeated["results"] as JsonArray).single() as JsonObject)["reusedResult"])
    }

    @Test fun `a usable first reader prevents redundant alternative page reads`() = runTest {
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(first), crawler(second)), 2)
        stage.execute("search", listOf(source("https://example.org/a")))
        assertEquals(1, first.size)
        assertTrue(second.isEmpty())
    }

    @Test fun `rate limited reader is skipped for later pages on the same host`() = runTest {
        val original = crawler(mutableListOf())
        var attempts = 0
        val limited = original.copy(
            modelToolName = "limited",
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    attempts++
                    return AgentToolResult(callId, ToolResultContent.Text("HTTP 429 rate limit"), true, errorCode = "RATE_LIMITED")
                }
            }
        )
        val calls = mutableListOf<String>()
        val fallback = crawler(calls).copy(modelToolName = "fallback")
        val stage = SearchCrawlStage(listOf(limited, fallback), 3, acquisitionWorkers = 1)
        val result = stage.execute("search", listOf(source("https://example.org/a"), source("https://example.org/b"), source("https://other.org/c")))
        assertEquals(2, attempts)
        assertEquals(3, calls.size)
        assertEquals(JsonPrimitive(3), result["completedPages"])
    }

    @Test fun `explicit site denial never switches to another reader`() = runTest {
        val original = crawler(mutableListOf())
        val denied = original.copy(
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                    AgentToolResult(callId, ToolResultContent.Text("HTTP 403 Forbidden"), true)
            }
        )
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(denied, crawler(calls).copy(modelToolName = "fallback")), 2)
        val result = stage.execute("search", listOf(source("https://example.org/private")))
        val repeated = stage.execute("repeat", listOf(source("https://example.org/private")))
        assertTrue(calls.isEmpty())
        assertEquals(JsonPrimitive(0), result["completedPages"])
        assertEquals(JsonPrimitive(0), repeated["completedPages"])
    }

    @Test fun `a stalled reader leaves time for a healthy alternative`() = runTest {
        val slow = object : AgentTool {
            override val definition = AgentToolDefinition(
                "read_url",
                "Read a page",
                buildJsonObject { put("properties", buildJsonObject { put("url", buildJsonObject { put("type", "string") }) }) }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                kotlinx.coroutines.delay(10_000)
                return AgentToolResult(callId, ToolResultContent.Text("Too late"), false)
            }
        }
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(ResolvedAgentTool(slow, null, "Slow", "read_url", "read_url"), crawler(calls)), 2)
        val effort = AdaptiveWebSearch(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT, 2, 2, 2, 100)
        val result = kotlinx.coroutines.withContext(effort) { stage.execute("search", listOf(source("https://example.org/a"))) }
        assertEquals(listOf("https://example.org/a"), calls)
        assertEquals(JsonPrimitive(1), result["completedPages"])
    }

    @Test fun `managed crawler receives query and preserves compact source evidence`() = runTest {
        var received: JsonObject? = null
        var authorized = true
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(
                "crawler",
                "Managed crawler",
                buildJsonObject {
                    put(
                        "properties",
                        buildJsonObject {
                            put("url", buildJsonObject { put("type", "string") })
                            put("query", buildJsonObject { put("type", "string") })
                        }
                    )
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                received = arguments
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put(
                                "results",
                                JsonArray(
                                    listOf(
                                        buildJsonObject {
                                            put("content", "[source-1] Exact retained source finding")
                                            put("sourceId", "source-1")
                                        }
                                    )
                                )
                            )
                        }
                    ),
                    false,
                    retainedContent = ToolResultContent.Text("Large raw document that should remain in the source store")
                )
            }
        }
        val resolved = ResolvedAgentTool(tool, null, "Crawler", "crawler", "crawler", canReuseResult = { authorized })
        val stage = SearchCrawlStage(listOf(resolved), 100)
        val result = stage.execute("search", listOf(source("https://example.org/page")), "battery duration")
        assertEquals(JsonPrimitive("battery duration"), received!!["query"])
        assertTrue(result.toString().contains("source-1"))
        assertFalse(result.toString().contains("Large raw document"))
        val raw = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionOnly()) {
            stage.execute("retrieval", listOf(source("https://example.org/page")), "battery duration")
        }
        assertTrue(raw.toString().contains("Large raw document"))
        assertFalse(raw.toString().contains("Exact retained source finding"))
        assertFalse(raw.toString().contains("crawlerEvidence"))
        authorized = false
        assertEquals(JsonPrimitive(0), stage.execute("revoked", listOf(source("https://example.org/page")), "battery duration")["completedPages"])
    }

    @Test fun `search enrichment never forwards private sources to remote readers`() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 100)
        stage.execute("search", listOf(source("http://127.0.0.1/private"), source("https://example.org/page")))
        assertEquals(listOf("https://example.org/page"), calls)
    }

    @Test fun overlappingTopicsShareTheSelectedLevelAndWorkerCeiling() = runTest {
        for ((index, level) in IntelligenceEffort.orderedLevels.withIndex()) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            var active = 0
            var peak = 0
            val original = crawler(mutableListOf())
            val reader = original.copy(
                connectionUid = "external",
                tool = object : AgentTool by original.tool {
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        active++
                        peak = maxOf(active, peak)
                        try {
                            kotlinx.coroutines.delay(10)
                            return original.tool.execute(callId, arguments)
                        } finally {
                            active--
                        }
                    }
                }
            )
            val stages = List(2) { SearchCrawlStage(listOf(reader), 100, acquisitionWorkers = 16, pageLimitCeiling = 100) }
            kotlinx.coroutines.withContext(policy) {
                stages.mapIndexed { id, stage ->
                    async { stage.execute("topic-$id", (1..20).map { source("https://example.org/topic-$id/$it") }) }
                }.forEach { it.await() }
            }
            assertEquals(level.name, listOf(2, 2, 2, 3, 4, 6, 12)[index], peak)
            assertEquals(0, active)
            assertTrue(policy.usedPages <= level.budget.pages)
        }
    }

    @Test fun `explicit policy admits one hundred pages through eight bounded acquisition workers`() = runTest {
        val calls = mutableListOf<String>()
        val original = crawler(calls)
        val active = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val reader = original.copy(
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    val running = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, running) }
                    return try {
                        kotlinx.coroutines.delay(10)
                        original.tool.execute(callId, arguments)
                    } finally {
                        active.decrementAndGet()
                    }
                }
            }
        )
        val stage = SearchCrawlStage(listOf(reader), 100, acquisitionWorkers = 8, pageLimitCeiling = 100)
        val result = stage.execute("expanded", (0 until 100).map { source("https://example.org/page-$it") })
        assertEquals(100, calls.size)
        assertEquals(8, peak.get())
        assertEquals(JsonPrimitive(100), result["completedPages"])
        assertEquals(JsonPrimitive(8), result["acquisitionWorkers"])
        val legacy = SearchCrawlStage(listOf(crawler(mutableListOf())), 100)
        assertEquals(JsonPrimitive(20), legacy.execute("legacy", (0 until 100).map { source("https://example.org/$it") })["completedPages"])
    }

    @Test fun `live reader revocation prevents cached evidence and further dispatch`() = runTest {
        val calls = mutableListOf<String>()
        var allowed = true
        val stage = SearchCrawlStage(listOf(crawler(calls).copy(connectionUid = "connected", canReuseResult = { allowed })), 2)
        val input = listOf(source("https://example.org/page"))
        assertEquals(JsonPrimitive(1), stage.execute("first", input)["completedPages"])
        allowed = false
        val denied = stage.execute("revoked", input)
        assertEquals(JsonPrimitive(0), denied["completedPages"])
        assertEquals(JsonPrimitive(0), denied["cacheHits"])
        assertEquals(1, calls.size)
    }

    @Test fun `disabled caching reads again while retaining the shared page allowance`() = runTest {
        val calls = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(crawler(calls)), 2, caching = false)
        val input = listOf(source("https://example.org/page"))
        repeat(3) { stage.execute("attempt-$it", input) }
        assertEquals(2, calls.size)
    }

    @Test fun `HTTP cache restrictions and expired captures require another reader attempt`() = runTest {
        val now = System.currentTimeMillis()
        for ((headers, capturedAt) in listOf(
            mapOf("cache-control" to "no-store") to now,
            mapOf("cache-control" to "no-cache") to now,
            mapOf("cache-control" to "max-age=1") to now - 2000
        )) {
            val calls = mutableListOf<String>()
            val original = crawler(calls)
            val reader = original.copy(
                tool = object : AgentTool by original.tool {
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        original.tool.execute(callId, arguments)
                        return AgentToolResult(
                            callId,
                            ToolResultContent.Json(
                                buildJsonObject {
                                    put("url", arguments.getValue("url"))
                                    put("content", "Retained source with explicit HTTP policy")
                                    put("retrievedAt", capturedAt)
                                    put("httpCache", dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(headers, capturedAt))
                                }
                            ),
                            false
                        )
                    }
                }
            )
            val stage = SearchCrawlStage(listOf(reader), 2)
            val sources = listOf(source("https://example.org/policy"))
            stage.execute("first", sources)
            val second = stage.execute("second", sources)
            assertEquals(headers.toString(), 2, calls.size)
            assertEquals(JsonPrimitive(0), second["cacheHits"])
        }
    }

    @Test fun `managed source freshness survives compact search result wrapping`() = runTest {
        val capturedAt = System.currentTimeMillis() - 1000
        val policy = dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(mapOf("cache-control" to "no-store"), capturedAt)
        val calls = mutableListOf<String>()
        val original = crawler(calls)
        val managed = original.copy(
            realToolName = "crawler",
            modelToolName = "crawler",
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    original.tool.execute(callId, arguments)
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put(
                                    "results",
                                    JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put("url", arguments.getValue("url"))
                                                put("content", "Compact cited source finding")
                                                put("retrievedAt", capturedAt)
                                                put("httpCache", policy)
                                            }
                                        )
                                    )
                                )
                            }
                        ),
                        false
                    )
                }
            }
        )
        val stage = SearchCrawlStage(listOf(managed), 2)
        val sources = listOf(source("https://example.org/managed-policy"))
        val first = stage.execute("first", sources)
        val page = (first["results"] as JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive(capturedAt), page["retrievedAt"])
        assertEquals(policy, page["httpCache"])
        stage.execute("second", sources)
        assertEquals(2, calls.size)
    }

    @Test fun `cached HTTP evidence keeps its capture age and expires within five minutes`() = runTest {
        var now = 1_000_000L
        val calls = mutableListOf<String>()
        val original = crawler(calls)
        val reader = original.copy(
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    original.tool.execute(callId, arguments)
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("url", arguments.getValue("url"))
                                put("content", "Source with origin validation time")
                                // Native HTTP responses carry the original fetch time inside this policy.
                                put("httpCache", dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(mapOf("cache-control" to "max-age=600"), now))
                            }
                        ),
                        false
                    )
                }
            }
        )
        val stage = SearchCrawlStage(listOf(reader), 2, nowMillis = { now })
        val sources = listOf(source("https://example.org/freshness"))
        stage.execute("first", sources)
        now += 299_999
        val reused = stage.execute("fresh", sources)
        assertEquals(1, calls.size)
        assertEquals(JsonPrimitive(1_000_000L), ((reused["results"] as JsonArray).single() as JsonObject)["retrievedAt"])
        now++
        val refreshed = stage.execute("expired", sources)
        assertEquals(2, calls.size)
        assertEquals(JsonPrimitive(now), ((refreshed["results"] as JsonArray).single() as JsonObject)["retrievedAt"])
        assertEquals(JsonPrimitive(2), refreshed["attemptedPages"])
    }

    @Test fun `retained byte ceiling withholds excess page content`() = runTest {
        val stage = SearchCrawlStage(listOf(crawler(mutableListOf())), 1, maxRetainedBytes = 8)
        val result = stage.execute("bounded", listOf(source("https://example.org/page")))
        assertEquals(JsonPrimitive(0), result["completedPages"])
        assertEquals(JsonPrimitive(0), result["retainedBytes"])
        assertFalse(result.toString().contains("Page contents"))
        assertTrue(result.toString().contains("byte allowance"))
    }

    @Test fun `effort page counters persist across repeated expanded acquisition batches`() = runTest {
        val ceilings = listOf(2, 4, 5, 12, 100, 100)
        val widths = listOf(1, 2, 3, 4, 6, 8)
        assertEquals(ceilings.size, IntelligenceEffort.entries.take(6).size)
        for ((index, effort) in IntelligenceEffort.entries.take(6).withIndex()) {
            val expected = ceilings[index]
            val calls = mutableListOf<String>()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val stage = SearchCrawlStage(listOf(crawler(calls).copy(connectionUid = "external", canReuseResult = { true })), 200, acquisitionWorkers = 8, pageLimitCeiling = 200)
            kotlinx.coroutines.withContext(policy) {
                val first = stage.execute("first", (0 until 100).map { source("https://example.org/first-$it") })
                assertEquals(JsonPrimitive(widths[index]), first["acquisitionWorkers"])
                assertEquals(JsonPrimitive(expected), first["effectivePageLimit"])
                stage.execute("second", (0 until 100).map { source("https://example.org/second-$it") })
            }
            assertEquals(expected, calls.size)
            assertEquals(expected, policy.usedPages)
        }
    }

    @Test fun aDenialStopsAllReadersForThatUrlAndReleasesTheNextLead() = runTest {
        for (status in listOf(401, 402, 403)) {
            val original = crawler(mutableListOf())
            val attempts = mutableListOf<String>()
            val first = original.copy(
                tool = object : AgentTool by original.tool {
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        val url = (arguments.getValue("url") as JsonPrimitive).content
                        attempts += url
                        if (url.endsWith("/next")) return AgentToolResult(callId, ToolResultContent.Text("Measured latency is 42 ms."), false)
                        return AgentToolResult(callId, ToolResultContent.Text("Request refused"), true, executionReceipt = buildJsonObject { put("sourceHttpStatus", status) })
                    }
                }
            )
            val fallback = mutableListOf<String>()
            val stage = SearchCrawlStage(listOf(first, crawler(fallback)), 2, acquisitionWorkers = 1)
            val blocked = source("https://example.org/locked")
            assertEquals(JsonPrimitive(0), stage.execute("first", listOf(blocked))["completedPages"])
            val result = stage.execute("next", listOf(blocked, source("https://example.org/next")))
            assertEquals(JsonPrimitive(1), result["completedPages"])
            assertEquals(JsonPrimitive(2), result["attemptedPages"])
            assertEquals(listOf("https://example.org/locked", "https://example.org/next"), attempts)
            assertTrue(fallback.isEmpty())
        }
    }

    @Test fun previewAndLoginWallsCannotBecomeCachedOrTriggerAnotherProvider() = runTest {
        for (body in listOf("Please sign in to continue.", "This is a preview of subscription content.", "Verify you are human.", """[ {"status":"blocked","content":"Log in"} ]""")) {
            val original = crawler(mutableListOf())
            val wall = original.copy(
                tool = object : AgentTool by original.tool {
                    override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text(body), false)
                }
            )
            val calls = mutableListOf<String>()
            val stage = SearchCrawlStage(listOf(wall, crawler(calls)), 3)
            repeat(2) {
                val result = stage.execute("wall", listOf(source("https://example.org/article")))
                assertEquals(JsonPrimitive(0), result["cacheHits"])
                assertEquals(JsonPrimitive(0), result["completedPages"])
                assertEquals(JsonPrimitive(0), result["retainedBytes"])
            }
            assertTrue(calls.isEmpty())
        }
    }

    @Test fun finalAdmittedCaptureSurvivesCallExhaustion() = runTest {
        val original = crawler(mutableListOf())
        var calls = 0
        val finalReader = original.copy(
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    calls++
                    return AgentToolResult(callId, ToolResultContent.Text("Admitted final capture"), false, toolCallBudgetExhausted = true)
                }
            }
        )
        val stage = SearchCrawlStage(listOf(finalReader), 2, acquisitionWorkers = 1)
        val result = stage.execute("batch", listOf(source("https://example.org/one"), source("https://example.org/two")))
        assertEquals(JsonPrimitive(1), result["completedPages"])
        assertEquals(1, calls)
    }

    @Test fun exhaustedTurnDoesNotStartAnotherLeadOrAnotherReader() = runTest {
        val original = crawler(mutableListOf())
        var calls = 0
        val exhausted = original.copy(
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    calls++
                    return AgentToolResult(callId, ToolResultContent.Text("Stopped"), true, toolCallBudgetExhausted = true)
                }
            }
        )
        val fallback = mutableListOf<String>()
        val stage = SearchCrawlStage(listOf(exhausted, crawler(fallback)), 4, acquisitionWorkers = 1)
        repeat(2) {
            stage.execute("batch", listOf(source("https://example.org/one"), source("https://example.org/two")))
        }
        assertEquals(1, calls)
        assertTrue(fallback.isEmpty())
    }

    @Test fun managedMetadataWithoutCapturedResultsNeverBecomesCompletedPageEvidence() = runTest {
        for (state in listOf("RUNNING", "PARTIAL")) {
            val payload = buildJsonObject {
                put("jobId", "pending-job")
                put("state", state)
                put("jobReuse", "IN_FLIGHT")
                put("evidenceOutcome", "PARTIAL")
                put("results", JsonArray(emptyList()))
            }
            for (content in listOf(ToolResultContent.Json(payload), ToolResultContent.Text(payload.toString()))) {
                val original = crawler(mutableListOf())
                val reader = original.copy(
                    realToolName = "crawler",
                    modelToolName = "crawler",
                    tool = object : AgentTool by original.tool {
                        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = AgentToolResult(callId, content, false, sharedResult = true)
                    }
                )
                val result = SearchCrawlStage(listOf(reader), 1).execute("pending", listOf(source("https://example.org/pending")))
                assertEquals(state + " " + content.javaClass.simpleName, JsonPrimitive(0), result["completedPages"])
                assertEquals(JsonPrimitive(0), result["retainedBytes"])
                val page = (result["results"] as JsonArray).single() as JsonObject
                assertEquals(JsonPrimitive("failed"), page["status"])
                assertFalse(page.toString().contains("pending-job"))
            }
        }
    }

    @Test fun structuredReaderFailuresFallThroughToUsablePlaintextAlternative() = runTest {
        for (status in listOf("unavailable", "failed", "error")) {
            val payload = buildJsonObject {
                put("status", status)
                put("content", "Reader diagnostic without captured source")
            }
            for (content in listOf(ToolResultContent.Json(payload), ToolResultContent.Text(payload.toString()))) {
                val original = crawler(mutableListOf())
                val rejected = original.copy(
                    tool = object : AgentTool by original.tool {
                        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = AgentToolResult(callId, content, false)
                    }
                )
                val alternativeCalls = mutableListOf<String>()
                val result = SearchCrawlStage(listOf(rejected, crawler(alternativeCalls)), 1).execute("fallback", listOf(source("https://example.org/source")))
                assertEquals(status + " " + content.javaClass.simpleName, 1, alternativeCalls.size)
                assertEquals(JsonPrimitive(1), result["completedPages"])
                val page = (result["results"] as JsonArray).single() as JsonObject
                assertEquals(JsonPrimitive("Page contents"), page["content"])
                assertFalse(page.toString().contains("Reader diagnostic"))
            }
        }
    }

    @Test fun jsonLineMetadataIsNotRetainedAsSourceEvidence() = runTest {
        val metadata = """
            {"status":"unavailable","content":"No document was captured"}

            {"state":"RUNNING","results":[]}
        """.trimIndent()
        val original = crawler(mutableListOf())
        val reader = original.copy(
            tool = object : AgentTool by original.tool {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = AgentToolResult(callId, ToolResultContent.Text(metadata), false)
            }
        )
        val result = SearchCrawlStage(listOf(reader), 1).execute("json-lines", listOf(source("https://example.org/metadata")))
        assertEquals(JsonPrimitive(0), result["completedPages"])
        assertEquals(JsonPrimitive(0), result["retainedBytes"])
        assertFalse(result.toString().contains("No document was captured"))
    }

    @Test fun plainTextAndMarkdownArticlesRetainTheirOriginalSourceBody() = runTest {
        val markdown = """
            # Field observations
            [Supporting source](https://example.org/reference)
            Detailed measurements collected during the field survey.
        """.trimIndent()
        for (body in listOf("A plain source paragraph with measured observations.", markdown)) {
            val original = crawler(mutableListOf())
            val reader = original.copy(
                tool = object : AgentTool by original.tool {
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = AgentToolResult(callId, ToolResultContent.Text(body), false)
                }
            )
            val result = SearchCrawlStage(listOf(reader), 1).execute("plaintext", listOf(source("https://example.org/article")))
            assertEquals(JsonPrimitive(1), result["completedPages"])
            val page = (result["results"] as JsonArray).single() as JsonObject
            assertEquals(JsonPrimitive(body), page["content"])
            assertEquals(JsonPrimitive("SUCCESS"), page["evidenceOutcome"])
        }
    }
}
