package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

class CrawlCacheIsolationTest {
    private val scope = CrawlScope("profile", 73, "73:1:100", "permission", true)

    @Test fun defaultCodecAlwaysPersistsTheOriginalCaptureIdentity() {
        val page = CrawlPage("https://codec.example/source", content = "Original capture", engine = "native")
        val encoded = Json.encodeToString(page)
        val fields = Json.parseToJsonElement(encoded) as JsonObject
        assertEquals(JsonPrimitive(page.retrievedAt), fields["retrievedAt"])
        assertEquals(JsonPrimitive(page.sourceId), fields["sourceId"])
        assertEquals(JsonPrimitive(page.contentHash), fields["contentHash"])
        assertEquals(JsonPrimitive(page.captureId), fields["captureId"])
        assertEquals(page, Json.decodeFromString<CrawlPage>(encoded))
    }

    @Test fun historicalCapturesWithMissingIdentityRemainReadableButCannotBeReused() = runBlocking {
        val directory = Files.createTempDirectory("crawler-legacy-identity").toFile()
        try {
            val store = CrawlStore(directory)
            val page = CrawlPage("https://legacy.example/source", content = "Historical source", engine = "native")
            val jobId = crawlHash("legacy-identity-job")
            store.update(jobId) { CrawlJob(jobId, scope, listOf("native"), "quick", 1, 0, setOf("legacy.example"), emptyList()) }
            store.commitPage(jobId, page) { it.copy(pageIds = listOf(page.sourceId)) }
            val path = File(directory, "pages/${crawlHash("${scope.evidenceScope}:${page.sourceId}")}.json")
            val complete = Json.parseToJsonElement(path.readText()) as JsonObject
            for (missing in listOf("retrievedAt", "sourceId", "contentHash")) {
                path.writeText(JsonObject(complete - missing).toString())
                val restored = CrawlStore(directory)
                val historical = requireNotNull(restored.page(scope, page.sourceId))
                assertEquals(page.content, historical.content)
                assertEquals(page.sourceId, historical.sourceId)
                if (missing == "retrievedAt") assertEquals(0L, historical.retrievedAt)
                assertNull("Missing $missing must not acquire a new freshness lifetime", restored.cached(scope, page.url, System.currentTimeMillis() + 5))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun explicitlyMismatchedStoredHashIsRejectedRatherThanRewritten() = runBlocking {
        val directory = Files.createTempDirectory("crawler-corrupt-hash").toFile()
        try {
            val store = CrawlStore(directory)
            val page = CrawlPage("https://hash-corruption.example/source", content = "Original capture", engine = "native")
            val jobId = crawlHash("hash-corruption-job")
            store.update(jobId) { CrawlJob(jobId, scope, listOf("native"), "quick", 1, 0, setOf("hash-corruption.example"), emptyList()) }
            store.commitPage(jobId, page) { it.copy(pageIds = listOf(page.sourceId)) }
            val path = File(directory, "pages/${crawlHash("${scope.evidenceScope}:${page.sourceId}")}.json")
            val original = Json.parseToJsonElement(path.readText()) as JsonObject
            path.writeText(JsonObject(original + ("content" to JsonPrimitive("Altered source text"))).toString())
            val restored = CrawlStore(directory)
            assertNull(restored.page(scope, page.sourceId))
            assertNull(restored.cached(scope, page.url))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun cachedJobsKeepEarlierFindingsAndOriginalCaptureTimes() = runBlocking {
        val directory = Files.createTempDirectory("crawler-job-findings").toFile()
        try {
            val store = CrawlStore(directory)
            val capturedAt = System.currentTimeMillis() - 1000
            var reads = 0
            val reader = reader { callId, arguments ->
                reads++
                AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("url", arguments.getValue("url"))
                            put("content", "The source reports a battery duration of twelve hours.")
                            put("retrievedAt", capturedAt)
                        }
                    ),
                    false
                )
            }
            val robots = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text(""), false) }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", reader)), robots, 1, 0, { true }, budgetBound = true)
            suspend fun fetch(query: String): CrawlJob {
                val result = tool.execute(
                    query,
                    buildJsonObject {
                        put("action", "fetch")
                        put("url", "https://job-findings.example/source")
                        put("query", query)
                    }
                )
                assertFalse(result.content.toString(), result.isError)
                return store.list(scope).single { it.query == query }
            }
            val first = fetch("battery duration")
            val firstCapture = requireNotNull(store.page(scope, first.pageIds.single()))
            val findings = CrawlerEvidenceVerifier.deterministic(firstCapture, first.query, true)
            store.commitPage(first.id, firstCapture.copy(analysis = findings)) { it }
            val second = fetch("charging time")
            val secondCapture = requireNotNull(store.page(scope, second.pageIds.single()))
            assertEquals(1, reads)
            assertEquals(1, second.cacheHits)
            assertEquals(findings, store.page(scope, first.pageIds.single())!!.analysis)
            assertNull(secondCapture.analysis)
            assertNotEquals(firstCapture.sourceId, secondCapture.sourceId)
            assertEquals(firstCapture.captureId, secondCapture.captureId)
            assertEquals(crawlHash("crawler-job-evidence:v1:${second.id}:${firstCapture.captureId}"), secondCapture.sourceId)
            assertEquals(capturedAt, firstCapture.retrievedAt)
            assertEquals(capturedAt, secondCapture.retrievedAt)
            assertEquals(firstCapture.contentHash, secondCapture.contentHash)
            store.commitPage(second.id, secondCapture.copy(analysis = CrawlerEvidenceVerifier.deterministic(secondCapture, second.query, true))) { it }
            val restored = CrawlStore(directory)
            assertEquals(findings, restored.page(scope, first.pageIds.single())!!.analysis)
            assertEquals(crawlHash(second.query), restored.page(scope, second.pageIds.single())!!.analysis!!.queryHash)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun committedCaptureFieldsCannotChangeUnderAnExistingCitation() = runBlocking {
        val directory = Files.createTempDirectory("crawler-immutable-capture").toFile()
        try {
            val store = CrawlStore(directory)
            val page = CrawlPage("https://immutable.example/source", content = "Original evidence", engine = "native")
            val id = crawlHash("immutable-capture-job")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "quick", 1, 0, setOf("immutable.example"), emptyList()) }
            store.commitPage(id, page) { it.copy(pageIds = listOf(page.sourceId)) }
            for (changed in listOf(page.copy(retrievedAt = page.retrievedAt + 1), page.copy(content = "Changed evidence", contentHash = crawlHash("Changed evidence")))) {
                assertTrue(runCatching { store.commitPage(id, changed) { it } }.isFailure)
                assertEquals(page, store.page(scope, page.sourceId))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun newFetchRequestsRefreshStaleNoStoreAndDisabledCacheJobsWithoutChangingHistory() = runBlocking {
        for (mode in listOf("stale", "no-store", "disabled")) {
            val directory = Files.createTempDirectory("crawler-request-$mode").toFile()
            try {
                val store = CrawlStore(directory)
                var reads = 0
                val reader = reader { callId, arguments ->
                    reads++
                    val capturedAt = System.currentTimeMillis() - if (mode == "stale" && reads == 1) 600_000 else 1000
                    AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("url", arguments.getValue("url"))
                                put("content", "Retained capture number $reads")
                                put("retrievedAt", capturedAt)
                                put("httpCache", CrawlHttpCache.capture(mapOf("cache-control" to if (mode == "no-store") "no-store" else "max-age=300"), capturedAt))
                            }
                        ),
                        false
                    )
                }
                val robots = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text(""), false) }
                val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", reader)), robots, 1, 0, { true }, budgetBound = true, caching = mode != "disabled")
                val args = buildJsonObject {
                    put("action", "fetch")
                    put("url", "https://request-$mode.example/source")
                }
                val first = tool.execute("original-request", args)
                assertFalse(first.content.toString(), first.isError)
                val original = store.list(scope).single()
                val capture = requireNotNull(store.page(scope, original.pageIds.single()))
                val retry = tool.execute("original-request", args)
                assertFalse(retry.isError)
                assertTrue(retry.sharedResult)
                assertFalse(retry.dispatched)
                assertEquals(1, reads)
                val refreshed = tool.execute("new-request", args)
                assertFalse(refreshed.content.toString(), refreshed.isError)
                assertEquals(mode, 2, reads)
                val newer = store.list(scope).single { it.id != original.id }
                assertNotEquals(original.pageIds.single(), newer.pageIds.single())
                assertEquals(capture, store.page(scope, original.pageIds.single()))
                val history = tool.execute(
                    "explicit-history",
                    buildJsonObject {
                        put("action", "resume")
                        put("jobId", original.id)
                    }
                )
                assertFalse(history.content.toString(), history.isError)
                assertTrue(history.sharedResult)
                assertFalse(history.dispatched)
                assertEquals(2, reads)
                assertEquals(capture, store.page(scope, original.pageIds.single()))
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test fun concurrentLogicalRequestsShareTheirInFlightAcquisition() = runBlocking {
        val directory = Files.createTempDirectory("crawler-inflight-request").toFile()
        try {
            val store = CrawlStore(directory)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var reads = 0
            val reader = reader { callId, arguments ->
                reads++
                entered.complete(Unit)
                release.await()
                AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("url", arguments.getValue("url"))
                            put("content", "Shared in-flight source")
                        }
                    ),
                    false
                )
            }
            val robots = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text(""), false) }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", reader)), robots, 1, 0, { true }, budgetBound = true)
            val args = buildJsonObject {
                put("action", "fetch")
                put("url", "https://inflight-request.example/source")
            }
            val original = async { tool.execute("first-request", args) }
            withTimeout(10_000) { entered.await() }
            val concurrent = tool.execute("second-request", args)
            release.complete(Unit)
            val finished = original.await()
            assertFalse(concurrent.content.toString(), concurrent.isError)
            assertFalse(finished.content.toString(), finished.isError)
            assertEquals(1, reads)
            assertEquals(1, store.list(scope).size)
            assertTrue(concurrent.sharedResult)
            assertFalse(concurrent.dispatched)
            assertEquals(JsonPrimitive("IN_FLIGHT"), ((concurrent.content as ToolResultContent.Json).value as JsonObject)["jobReuse"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun aNewCallRetriesAnExhaustedPartialJobWithoutRewritingItsFailure() = runBlocking {
        val directory = Files.createTempDirectory("crawler-partial-request").toFile()
        try {
            val store = CrawlStore(directory)
            var reads = 0
            val reader = reader { callId, arguments ->
                reads++
                if (reads == 1) {
                    AgentToolResult(callId, ToolResultContent.Text("Temporary acquisition failure"), true, errorCode = "READ_FAILED")
                } else {
                    AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("url", arguments.getValue("url"))
                                put("content", "The source is available now")
                            }
                        ),
                        false
                    )
                }
            }
            val robots = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text(""), false) }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", reader)), robots, 1, 0, { true }, budgetBound = true)
            val args = buildJsonObject {
                put("action", "fetch")
                put("url", "https://partial-request.example/source")
            }
            assertFalse(tool.execute("failed-request", args).isError)
            val failed = store.list(scope).single()
            assertEquals("PARTIAL", failed.state)
            assertTrue(failed.frontier.none { it.url !in failed.visited })
            assertTrue(failed.pendingAnalysis.isEmpty())
            val retried = tool.execute("new-request", args)
            assertFalse(retried.content.toString(), retried.isError)
            assertEquals(2, reads)
            assertEquals("COMPLETED", store.list(scope).single { it.id != failed.id }.state)
            assertEquals(failed, store.read(failed.id))
            val history = tool.execute(
                "historical-resume",
                buildJsonObject {
                    put("action", "resume")
                    put("jobId", failed.id)
                }
            )
            assertFalse(history.isError)
            assertEquals(2, reads)
            assertEquals("PARTIAL", store.read(failed.id)!!.state)
            assertEquals(failed.failures, store.read(failed.id)!!.failures)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun recreatedControllersReuseOnlyTheSameRemoteAuthority() = runBlocking {
        val directory = Files.createTempDirectory("crawler-stable-authority").toFile()
        try {
            val revision = "a".repeat(64)
            val engineId = requireNotNull(crawlerEngineIdentity("connection:read_url", "connection", revision))
            var reads = 0
            val remote = reader { callId, arguments ->
                reads++
                AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("url", arguments.getValue("url"))
                            put("content", "Source captured under the same remote authority")
                        }
                    ),
                    false
                )
            }
            val robots = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text(""), false) }
            val args = buildJsonObject {
                put("action", "fetch")
                put("url", "https://stable-authority.example/page")
            }
            fun controller(store: CrawlStore, currentScope: CrawlScope) = MultiCrawlerTool(
                store,
                currentScope,
                listOf(CrawlEngine(requireNotNull(crawlerEngineIdentity("connection:read_url", "connection", revision)), "Remote", remote)),
                robots,
                1,
                0,
                { true },
                budgetBound = true
            )
            assertFalse(controller(CrawlStore(directory), scope).execute("original", args).isError)
            val restored = CrawlStore(directory)
            val original = restored.list(scope).single()
            assertEquals(listOf(engineId), original.engineIds)
            val replay = controller(restored, scope).execute("recreated", args)
            assertFalse(replay.content.toString(), replay.isError)
            assertTrue(replay.sharedResult)
            assertFalse(replay.dispatched)
            val nextTurn = scope.copy(turnId = "73:2:101")
            val next = controller(restored, nextTurn).execute("new-turn", args)
            assertFalse(next.content.toString(), next.isError)
            assertEquals(1, reads)
            val nextJob = restored.list(nextTurn).single { it.scope.turnId == nextTurn.turnId }
            assertEquals(1, nextJob.cacheHits)
            assertEquals(restored.page(scope, original.pageIds.single())!!.captureId, restored.page(nextTurn, nextJob.pageIds.single())!!.captureId)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun rotatedRemoteAuthorityRequiresFreshAcquisitionAndKeepsEarlierEvidence() = runBlocking {
        val directory = Files.createTempDirectory("crawler-rotated-authority").toFile()
        try {
            val store = CrawlStore(directory)
            var revision = "a".repeat(64)
            var reads = 0
            val robots = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text(""), false) }
            fun controller(acceptedRevision: String, content: String): MultiCrawlerTool {
                val remote = reader { callId, arguments ->
                    reads++
                    AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("url", arguments.getValue("url"))
                                put("content", content)
                            }
                        ),
                        false
                    )
                }
                return MultiCrawlerTool(
                    store,
                    scope,
                    listOf(CrawlEngine(requireNotNull(crawlerEngineIdentity("connection:read_url", "connection", acceptedRevision)), "Remote", remote, allowed = { revision == acceptedRevision })),
                    robots,
                    1,
                    0,
                    { true },
                    budgetBound = true
                )
            }
            val args = buildJsonObject {
                put("action", "fetch")
                put("url", "https://rotated-authority.example/page")
            }
            val first = controller(revision, "Earlier account evidence")
            assertFalse(first.execute("first-account", args).isError)
            val original = store.list(scope).single()
            val captured = requireNotNull(store.page(scope, original.pageIds.single()))
            revision = "b".repeat(64)
            val rejected = first.execute("first-account", args)
            assertTrue(rejected.isError)
            assertFalse(rejected.dispatched)
            val next = controller(revision, "Current account evidence").execute("new-account", args)
            assertFalse(next.content.toString(), next.isError)
            assertEquals(2, reads)
            val refreshed = store.list(scope).single { it.id != original.id }
            assertEquals(0, refreshed.cacheHits)
            assertNotEquals(original.engineIds, refreshed.engineIds)
            assertEquals("Current account evidence", store.page(scope, refreshed.pageIds.single())!!.content)
            assertEquals(captured, store.page(scope, original.pageIds.single()))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun remoteAuthorityRotationRefusesLegacyAndBoundUnfinishedJobs() = runBlocking {
        val directory = Files.createTempDirectory("crawler-unfinished-authority").toFile()
        try {
            val store = CrawlStore(directory)
            val newId = requireNotNull(crawlerEngineIdentity("connection:read_url", "connection", "b".repeat(64)))
            val remote = reader { _, _ -> error("Changed authority must not resume an earlier job") }
            val robots = reader { _, _ -> error("Changed authority must not dispatch robots") }
            val current = MultiCrawlerTool(store, scope, listOf(CrawlEngine(newId, "Remote", remote)), robots, 1, 0, { true }, budgetBound = true)
            for (oldEngineId in listOf("connection:read_url", requireNotNull(crawlerEngineIdentity("connection:read_url", "connection", "a".repeat(64))))) {
                val id = crawlHash("old-authority-job:$oldEngineId")
                val previous = store.update(id) {
                    CrawlJob(id, scope, listOf(oldEngineId), "quick", 1, 0, setOf("unfinished-authority.example"), listOf(CrawlTarget("https://unfinished-authority.example/page")), state = "PAUSED")
                }
                val result = current.execute(
                    "resume-$id",
                    buildJsonObject {
                        put("action", "resume")
                        put("jobId", id)
                    }
                )
                assertTrue(result.isError)
                assertFalse(result.dispatched)
                assertEquals(previous, store.read(id))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun unknownRemoteAuthorityIsExcludedWhileLocalReadersKeepTheirIdentity() = runBlocking {
        for (revision in listOf(null, "", "unknown", "a".repeat(63), "A".repeat(64))) {
            assertNull(crawlerEngineIdentity("connection:read_url", "connection", revision))
            assertEquals(":read_url", crawlerEngineIdentity(":read_url", null, revision))
        }
        assertEquals("native", crawlerEngineIdentity("native", null, null))
        assertEquals("jina", crawlerEngineIdentity("jina", null, null))
        val directory = Files.createTempDirectory("crawler-unknown-authority").toFile()
        try {
            val store = CrawlStore(directory)
            val remote = reader { _, _ -> error("Unknown authority must not dispatch a managed reader") }
            val engines = listOfNotNull(crawlerEngineIdentity("connection:read_url", "connection", null)?.let { CrawlEngine(it, "Remote", remote) })
            val tool = MultiCrawlerTool(store, scope, engines, remote, 1, 0, { true }, budgetBound = true)
            val result = tool.execute(
                "unknown-authority",
                buildJsonObject {
                    put("action", "fetch")
                    put("url", "https://unknown-authority.example/page")
                }
            )
            assertTrue(result.isError)
            assertFalse(result.dispatched)
            assertTrue(store.list(scope).isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun reader(read: suspend (String, JsonObject) -> AgentToolResult) = object : AgentTool {
        override val definition = AgentToolDefinition(
            "read_url",
            "Retained source reader",
            buildJsonObject {
                put("properties", buildJsonObject { put("url", crawlerPolicyUrlFixture()) })
            }
        )
        override suspend fun execute(callId: String, arguments: JsonObject) = crawlerFixtureResult((arguments.getValue("url") as JsonPrimitive).content, read(callId, arguments))
    }
}
