package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebSession
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerAcquisitionTest {
    private val scope = CrawlScope("profile", 42, "42:1:100", "permission", true)
    private fun reader(read: suspend (String) -> AgentToolResult) = object : AgentTool {
        override val definition = AgentToolDefinition(
            "read_url",
            "Reader",
            buildJsonObject {
                put("properties", buildJsonObject { put("url", crawlerPolicyUrlFixture()) })
            }
        )
        override suspend fun execute(callId: String, arguments: JsonObject) = crawlerFixtureResult((arguments.getValue("url") as JsonPrimitive).content, read((arguments.getValue("url") as JsonPrimitive).content).copy(callId = callId))
    }
    private fun evidence(url: String) = AgentToolResult(
        "read",
        ToolResultContent.Json(
            buildJsonObject {
                put("url", url)
                put("content", "Evidence from $url")
            }
        ),
        false
    )
    private val robots = reader { AgentToolResult("robots", ToolResultContent.Text("User-agent: *\nDisallow:\n"), false) }

    private fun remoteStatus(remoteId: String, state: String, source: String? = null) = buildJsonObject {
        put("jobId", remoteId)
        put("state", state)
        put("physicalRequests", 2)
        put("attemptedPages", 1)
        put("downloadedBytes", 98)
        put("uniqueSources", if (source == null) 0 else 1)
        put("evidenceIds", JsonArray(listOfNotNull(source?.let(::JsonPrimitive))))
    }

    @Test fun interruptedGatewayPageTransferRetainsRemoteIdentityAndNeverResubmits() = runBlocking {
        val directory = Files.createTempDirectory("gateway-result-recovery").toFile()
        try {
            val owner = "original-owner"
            val remoteId = crawlHash("assigned-job")
            val sourceId = crawlHash("accepted-source")
            val url = "https://source.example.org/story"
            val status = remoteStatus(remoteId, "completed", sourceId)
            val actions = mutableListOf<String>()
            val first = GatewayCrawlController(CrawlStore(directory), scope, GatewayCrawlPlan.forLevel("instant"), false, { true }) {
                GatewayWebSession(owner) { request ->
                    actions += request.crawlString("action").ifEmpty { "start" }
                    if (request.crawlString("action") == "results") error("Disconnected during download")
                    status
                }
            }
            val args = buildJsonObject { put("url", url) }
            val lost = requireNotNull(first.start(args, "download", true) {})
            assertEquals("INTERRUPTED", lost.state)
            val reopened = CrawlStore(directory)
            val checkpoint = requireNotNull(reopened.read(lost.id))
            assertEquals(remoteId, checkpoint.gateway?.jobId)
            assertEquals(2, checkpoint.gateway?.physicalRequests)
            assertTrue(checkpoint.pageIds.isEmpty())
            val page = buildJsonObject {
                put("sourceId", sourceId)
                put("evidenceId", sourceId)
                put("url", url)
                put("finalUrl", url)
                put("contentHash", crawlHash("Retained result"))
                put("text", "Retained result")
                put("complete", true)
                put("backend", "html")
                put("retrievedAt", 100L)
                put("sourceType", "live")
            }
            val recovery = GatewayCrawlController(reopened, scope, GatewayCrawlPlan.forLevel("ultra"), true, { true }) {
                GatewayWebSession(owner, searchConfigured = true, supportsUltra = true) { request ->
                    assertEquals(remoteId, request.crawlString("jobId"))
                    assertFalse("rootRunId" in request || "options" in request)
                    actions += request.crawlString("action")
                    JsonObject(status + ("results" to JsonArray(listOf(page))))
                }
            }
            val done = requireNotNull(recovery.start(args, "download", true) { error("Unexpected resubmission") })
            assertEquals("COMPLETED", done.state)
            assertEquals("instant", done.gateway?.level)
            assertEquals(listOf(sourceId), done.pageIds)
            assertEquals(listOf("start", "results", "status", "results"), actions)
        } finally {
            directory.deleteRecursively()
        }
        Unit
    }

    @Test fun cancelledResumeKeepsRecoveryScheduledAndReconnectOnlyReadsStatus() = runBlocking {
        val directory = Files.createTempDirectory("gateway-resume-cancellation").toFile()
        try {
            val store = CrawlStore(directory)
            val root = crawlHash("root")
            val remote = crawlHash("accepted")
            val owner = "gateway"
            val plan = GatewayCrawlPlan.forLevel("ultra")
            val paused = store.update(root) {
                CrawlJob(root, scope, listOf("gateway"), plan.level, plan.pages, plan.depth, emptySet(), emptyList(), gateway = GatewayCrawlProgress(owner, plan.level, plan.sources, remote))
            }
            val transitions = mutableListOf<String>()
            val actions = mutableListOf<String>()
            val controller = GatewayCrawlController(store, scope, plan, false, { true }, { transitions += it.state }) {
                GatewayWebSession(owner) { request ->
                    val action = request.crawlString("action")
                    actions += action
                    if (action == "resume") throw kotlinx.coroutines.CancellationException("Caller detached")
                    remoteStatus(remote, "cancelled")
                }
            }
            assertTrue(runCatching { controller.action(paused, "resume") }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            val saved = requireNotNull(CrawlStore(directory).read(root))
            assertTrue(saved.state in setOf("RUNNING", "INTERRUPTED"))
            assertEquals(listOf("RUNNING"), transitions)
            assertEquals("CANCELLED", controller.action(saved, "status").state)
            assertEquals("CANCELLED", controller.action(saved, "resume").state)
            assertEquals(listOf("resume", "status"), actions)
            assertEquals(listOf("RUNNING", "CANCELLED"), transitions)
        } finally {
            directory.deleteRecursively()
        }
        Unit
    }

    @Test fun missingEvidenceDowngradesCompletedJobAndDoesNotTrapResultCursor() = runBlocking {
        val directory = Files.createTempDirectory("crawler-missing-page-cursor").toFile()
        try {
            val store = CrawlStore(directory)
            val id = crawlHash("missing-page-cursor")
            val missingIds = (1..5).map { crawlHash("missing-$it") }
            val available = CrawlPage("https://missing-cursor.example/six", content = "Retained sixth page", engine = "native")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 6, 0, setOf("missing-cursor.example"), emptyList()) }
            store.commitPage(id, available) { it.copy(pageIds = missingIds + available.sourceId, state = "COMPLETED") }
            val noNetwork = reader { error("Retained results must never fetch") }
            val crawler = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", noNetwork)), robots, 6, 0, { true }, budgetBound = true)
            suspend fun resultAt(cursor: Int): JsonObject {
                val result = crawler.execute(
                    "cursor-$cursor",
                    buildJsonObject {
                        put("action", "results")
                        put("jobId", id)
                        put("cursor", cursor)
                    }
                )
                assertFalse(result.isError)
                return (result.content as ToolResultContent.Json).value as JsonObject
            }
            val first = resultAt(0)
            assertEquals(JsonPrimitive("PARTIAL"), first["state"])
            assertEquals(JsonPrimitive("PARTIAL"), first["evidenceOutcome"])
            assertEquals(JsonPrimitive(5), first["missingSources"])
            assertEquals(JsonArray(emptyList()), first["results"])
            assertEquals(JsonPrimitive(5), first["nextCursor"])
            val second = resultAt(5)
            assertEquals(1, (second["results"] as JsonArray).size)
            assertNull(second["nextCursor"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun explicitResultsCannotReplayEvidenceAfterReaderPermissionRevocation() = runBlocking {
        val directory = Files.createTempDirectory("crawler-results-revocation").toFile()
        try {
            val store = CrawlStore(directory)
            val id = crawlHash("revoked-results")
            val page = CrawlPage("https://revoked-results.example/source", content = "Protected evidence", engine = "native")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "quick", 1, 0, setOf("revoked-results.example"), emptyList()) }
            store.commitPage(id, page) { it.copy(pageIds = listOf(page.sourceId), state = "COMPLETED") }
            val engine = CrawlEngine("native", "Native", reader { error("Must not fetch") }, allowed = { false })
            val crawler = MultiCrawlerTool(store, scope, listOf(engine), robots, 1, 0, { true }, budgetBound = true)
            val result = crawler.execute(
                "revoked-results",
                buildJsonObject {
                    put("action", "results")
                    put("jobId", id)
                }
            )
            assertTrue(result.isError)
            assertFalse(result.content.toString().contains("Protected evidence"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun refreshedIdenticalContentKeepsBothOriginalCaptureTimesAndSelectsTheNewest() = runBlocking {
        val directory = Files.createTempDirectory("crawler-freshness").toFile()
        try {
            val store = CrawlStore(directory)
            val now = System.currentTimeMillis()
            val old = CrawlPage("https://example.org/page", content = "Same article", engine = "native", retrievedAt = now - 600_000)
            val fresh = CrawlPage(old.url, content = old.content, engine = "native", retrievedAt = now)
            val id = crawlHash("freshness-job")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 2, 0, setOf("example.org"), emptyList()) }
            store.commitPage(id, old) { it.copy(pageIds = listOf(old.sourceId)) }
            assertNull(store.cached(scope, old.url, now))
            store.commitPage(id, fresh) { it.copy(pageIds = it.pageIds + fresh.sourceId) }
            assertNotEquals(old.sourceId, fresh.sourceId)
            assertEquals(old.contentHash, fresh.contentHash)
            val restored = CrawlStore(directory)
            assertEquals(old.retrievedAt, restored.page(scope, old.sourceId)?.retrievedAt)
            assertEquals(fresh, restored.cached(scope, old.url, now))
            assertNull(restored.cached(scope.copy(revision = "revoked"), old.url, now))
            assertNull(restored.cached(scope.copy(persistent = false), old.url, now))
            assertNull(restored.cached(scope, old.url, now, engineIds = setOf("different-reader")))
            assertNull(restored.cached(scope, old.url, now + 300_000))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun futureDatedAndTruncatedCapturesCannotSatisfyReusableEvidence() = runBlocking {
        val directory = Files.createTempDirectory("crawler-ineligible-cache").toFile()
        try {
            val store = CrawlStore(directory)
            val now = System.currentTimeMillis()
            val id = crawlHash("ineligible")
            val future = CrawlPage("https://example.org/future", content = "Future", engine = "native", retrievedAt = now + 1)
            val partial = CrawlPage("https://example.org/partial", content = "Partial", engine = "native", truncated = true, retrievedAt = now)
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 2, 0, setOf("example.org"), emptyList()) }
            for (page in listOf(future, partial)) store.commitPage(id, page) { it.copy(pageIds = it.pageIds + page.sourceId) }
            assertNull(store.cached(scope, future.url, now))
            assertNull(store.cached(scope, partial.url, now))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun invocationCacheHitsExcludePreviouslyCompletedJobReuse() = runBlocking {
        val directory = Files.createTempDirectory("crawler-cache-observations").toFile()
        try {
            val store = CrawlStore(directory)
            val page = CrawlPage("https://cache-observation.example/page", content = "Retained page evidence", engine = "native")
            val id = crawlHash("cache-observation-source")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "quick", 1, 0, setOf("cache-observation.example"), emptyList()) }
            store.commitPage(id, page) { it.copy(pageIds = listOf(page.sourceId)) }
            val engine = CrawlEngine("native", "Native", reader { error("Fresh evidence must be reused") })
            val crawler = MultiCrawlerTool(store, scope, listOf(engine), robots, 1, 0, { true }, budgetBound = true)
            val arguments = buildJsonObject {
                put("action", "fetch")
                put("url", page.url)
            }
            val first = crawler.execute("first", arguments)
            val second = crawler.execute("second", arguments)
            assertFalse(first.isError)
            assertFalse(second.isError)
            val a = (first.content as ToolResultContent.Json).value as JsonObject
            val b = (second.content as ToolResultContent.Json).value as JsonObject
            assertEquals(JsonPrimitive(1), a["cacheHitsDuringInvocation"])
            assertEquals(JsonPrimitive(0), b["cacheHitsDuringInvocation"])
            assertEquals(JsonPrimitive(1), b["cacheHits"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun disabledNativeCachePerformsARealReaderCallAndKeepsCaptureEvidence() = runBlocking {
        val directory = Files.createTempDirectory("crawler-disabled-cache").toFile()
        try {
            val store = CrawlStore(directory)
            var calls = 0
            val delegate = reader {
                calls++
                evidence(it)
            }
            val tool = CachedPageReader(store, scope, delegate, caching = false) { true }
            val input = buildJsonObject { put("url", "https://example.org/page") }
            repeat(2) { assertFalse(tool.execute("$it", input).sharedResult) }
            assertEquals(2, calls)
            assertEquals(2, store.list(scope).single().readerAttempts)
            assertEquals(1, store.list(scope).single().pageIds.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun permissionChangedDuringAReaderCallCannotReturnOrPersistItsEvidence() = runBlocking {
        val directory = Files.createTempDirectory("crawler-revoked-read").toFile()
        try {
            val store = CrawlStore(directory)
            for (restricted in listOf(false, true)) {
                var allowed = true
                val tool = CachedPageReader(
                    store,
                    scope,
                    reader {
                        allowed = false
                        evidence(it)
                    }
                ) { allowed }
                val result = runCatching {
                    tool.execute(
                        "revoked",
                        buildJsonObject {
                            put("url", "https://example.org/page")
                            if (restricted) put("excludeDomains", JsonArray(listOf(JsonPrimitive("unrelated.example"))))
                        }
                    )
                }
                assertTrue(result.exceptionOrNull() is IllegalStateException)
                assertTrue(store.list(scope).isEmpty())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun eightAcquisitionWorkersCanOverlapWhileTheDurableJobRetainsTheirActualCounters() = runBlocking {
        val directory = Files.createTempDirectory("crawler-worker-pool").toFile()
        try {
            val started = AtomicInteger()
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val gate = CompletableDeferred<Unit>()
            val engine = reader { url ->
                val running = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, running) }
                if (started.incrementAndGet() == 8) gate.complete(Unit)
                try {
                    gate.await()
                    evidence(url)
                } finally {
                    active.decrementAndGet()
                }
            }
            val store = CrawlStore(directory)
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", engine)), robots, 100, 2, { true }, acquisitionWorkers = 8).withChildBudget { it }
            val result = withTimeout(15_000) {
                tool.execute(
                    "pool",
                    buildJsonObject {
                        put("action", "start")
                        put("mode", "deep")
                        put("seeds", JsonArray((0 until 8).map { JsonPrimitive("https://worker-$it.example.org/page") }))
                    }
                )
            }
            assertFalse(result.content.toString(), result.isError)
            assertEquals(8, peak.get())
            val job = CrawlStore(directory).list(scope).single()
            assertEquals("COMPLETED", job.state)
            assertEquals(8, job.acquisitionWorkers)
            assertEquals(8, job.readerAttempts)
            assertEquals(8, job.pageIds.size)
            assertTrue(job.retainedBytes > 0)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun resumedJobUsesCurrentDeadlineAndConcurrencyWithoutRewritingSavedLimits() = runBlocking {
        val directory = Files.createTempDirectory("crawler-resume-current-limits").toFile()
        try {
            val store = CrawlStore(directory)
            val id = crawlHash("current-limits")
            val urls = (1..2).map { "https://resume-$it.example.org/page" }
            store.update(id) {
                CrawlJob(id, scope, listOf("native"), "deep", 2, 0, urls.map { java.net.URI(it).host }.toSet(), urls.map(::CrawlTarget), acquisitionWorkers = 2)
            }
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val engine = reader { url ->
                val now = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, now) }
                try {
                    kotlinx.coroutines.delay(30)
                    evidence(url)
                } finally {
                    active.decrementAndGet()
                }
            }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", engine)), robots, 2, 0, { true }, acquisitionWorkers = 2).withChildBudget { it }
            val resume = buildJsonObject {
                put("action", "resume")
                put("jobId", id)
            }
            kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(0)) {
                tool.execute("expired", resume)
            }
            assertEquals(0, peak.get())
            assertEquals("PAUSED", store.read(id)?.state)
            val instant = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch.forEffort(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT))
            kotlinx.coroutines.withContext(instant) { tool.execute("narrow", resume) }
            assertEquals(1, peak.get())
            val job = requireNotNull(store.read(id))
            assertEquals(2, job.acquisitionWorkers)
            assertEquals(2, job.pageIds.size)
            assertEquals("COMPLETED", job.state)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun noSearchRequestsRequireSeedsAndDisableDepthExpansion() = runBlocking {
        val directory = Files.createTempDirectory("crawler-no-search").toFile()
        try {
            val store = CrawlStore(directory)
            val engine = CrawlEngine("native", "Native", reader { evidence(it) })
            val tool = MultiCrawlerTool(store, scope, listOf(engine), robots, 2, 2, { true }).withChildBudget { it }
            val effort = dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch(
                dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST,
                0,
                2,
                3,
                6000,
                searchAllowed = false,
                pagesAllowed = true
            )
            kotlinx.coroutines.withContext(effort) {
                val empty = buildJsonObject {
                    put("action", "start")
                    put("query", "forbidden discovery")
                }
                assertTrue(tool.execute("empty", empty).isError)
                assertTrue(store.list(scope).isEmpty())
                val request = buildJsonObject {
                    put("action", "start")
                    put("mode", "deep")
                    put("maxDepth", 2)
                    put("seeds", JsonArray(listOf(JsonPrimitive("https://example.org/only"))))
                }
                val result = tool.execute("supplied", request)
                assertFalse(result.content.toString(), result.isError)
            }
            val job = store.list(scope).single()
            assertEquals(0, job.maxDepth)
            assertEquals(setOf("https://example.org/only"), job.visited)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun restartResumesOnlyTheUncommittedFrontierAndDoesNotRepeatACapturedRead() = runBlocking {
        val directory = Files.createTempDirectory("crawler-exact-resume").toFile()
        try {
            val store = CrawlStore(directory)
            val first = CrawlPage("https://resume.example.org/first", content = "Original capture", engine = "native")
            val second = "https://resume.example.org/second"
            val id = crawlHash("interrupted-job")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 2, 0, setOf("resume.example.org"), listOf(CrawlTarget(first.url), CrawlTarget(second))) }
            store.commitPage(id, first) { it.copy(state = "RUNNING", visited = setOf(first.url), inFlight = setOf(second), pageIds = listOf(first.sourceId), retainedBytes = first.content.toByteArray().size.toLong()) }
            val reads = mutableListOf<String>()
            val restored = CrawlStore(directory)
            val tool = MultiCrawlerTool(
                restored,
                scope,
                listOf(
                    CrawlEngine(
                        "native",
                        "Native",
                        reader {
                            reads += it
                            evidence(it)
                        }
                    )
                ),
                robots,
                2,
                0,
                { true }
            ).withChildBudget { it }
            val result = tool.execute(
                "resume",
                buildJsonObject {
                    put("action", "resume")
                    put("jobId", id)
                }
            )
            assertFalse(result.isError)
            assertEquals(listOf(second), reads)
            assertEquals(2, restored.read(id)?.pageIds?.size)
            assertEquals(first, restored.page(scope, first.sourceId))
            assertTrue(requireNotNull(restored.read(id)).inFlight.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun externalReaderSharesEffortAndDurableAdmissionBeforeDispatch() = runBlocking {
        var reads = 0
        var durableReservations = 0
        val engine = CrawlEngine(
            "connected:mcp",
            "MCP reader",
            reader {
                reads++
                evidence(it)
            }
        )
        val effort = dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT, 2, 1, 3, 2800)
        val durable = dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission {
            durableReservations++
            true
        }
        kotlinx.coroutines.withContext(effort + durable) {
            engine.read("first", "https://example.org/a")
            val failure = runCatching { engine.read("second", "https://example.org/b") }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("BUDGET_EXHAUSTED:PAGE_EFFORT_EXHAUSTED"))
        }
        assertEquals(1, reads)
        assertEquals(1, durableReservations)
        assertEquals(1, effort.usedPages)
        val denied = dev.chungjungsoo.gptmobile.data.retrieval.RetrievalPageAdmission { false }
        kotlinx.coroutines.withContext(denied) {
            assertTrue(runCatching { engine.read("blocked", "https://example.org/c") }.exceptionOrNull()?.message.orEmpty().contains("RETRIEVAL_PAGE_BUDGET_EXHAUSTED"))
        }
        assertEquals(1, reads)
    }

    @Test fun exhaustedExternalPageEffortPausesWithoutTryingAnotherReaderOrLosingTheFrontier() = runBlocking {
        val directory = Files.createTempDirectory("crawler-page-admission").toFile()
        try {
            var reads = 0
            val engine = reader {
                reads++
                evidence(it)
            }
            val store = CrawlStore(directory)
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("external-a", "First", engine), CrawlEngine("external-b", "Second", engine)), robots, 1, 0, { true }).withChildBudget { it }
            val request = buildJsonObject {
                put("action", "start")
                put("seeds", JsonArray(listOf(JsonPrimitive("https://effort.example.org/page"))))
            }
            // A zero ceiling prevents creating a job. A spent allowance pauses an otherwise valid job.
            val level = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
            val disabled = dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch(level, 2, 0, 3, 2800)
            val denied = kotlinx.coroutines.withContext(disabled) { tool.execute("disabled", request) }
            assertTrue(denied.isError)
            assertTrue(store.list(scope).isEmpty())
            assertEquals(0, reads)

            val effort = dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch(level, 2, 1, 3, 2800)
            assertTrue(effort.reservePage())
            kotlinx.coroutines.withContext(effort) { tool.execute("exhausted", request) }
            val job = store.list(scope).single()
            assertEquals(0, reads)
            assertEquals("PAUSED", job.state)
            assertEquals(1, job.frontier.size)
            assertTrue(job.visited.isEmpty())
            assertTrue(job.notice.contains("budget"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
