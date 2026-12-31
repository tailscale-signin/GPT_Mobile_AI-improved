package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.PreferAlternatePage
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SharedToolCallBroker
import dev.chungjungsoo.gptmobile.data.agent.tool.SharedTurnReads
import dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAssistedSearchPageBudgetTest {
    private val search = object : AgentTool {
        override val coordinatesChildWork = true
        override val definition = AgentToolDefinition("web_search", "Authorized search", buildJsonObject {})
        override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
            callId,
            ToolResultContent.Json(
                Json.parseToJsonElement(
                    """{"results":[
                       {"title":"Orion launch schedule","url":"https://192.0.2.1/launch"},
                       {"title":"Orion engine testing","url":"https://192.0.2.1/test"},
                       {"title":"Orion spaceflight","url":"https://192.0.2.3/report"}
                    ]}"""
                )
            ),
            false
        )
    }

    private fun reader(call: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Public page", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = call(callId, arguments)
        }
        return ResolvedAgentTool(tool, null, null, "read_url", "read_url", true, canReuseResult = { true }, operationEffect = ToolOperationEffect.READ_ONLY)
    }

    @Test fun unavailablePeerReadLeavesTheLastPhysicalPageForAnotherLeadAtEveryEffort() = runBlocking {
        val trace = mockk<ToolTraceSession>()
        val started = mockk<ToolEvent>(relaxed = true)
        coEvery { trace.start(any()) } returns started
        coEvery { trace.finish(any(), any()) } returns null
        for (level in IntelligenceEffort.entries.take(6)) {
            val urls = mutableListOf<String>()
            val page = reader { id, arguments ->
                urls += arguments.getValue("url").toString()
                if (urls.size == 1) {
                    AgentToolResult(id, ToolResultContent.Text("Unavailable"), true, errorCode = "SHARED_READ_UNAVAILABLE", dispatched = false, sharedResult = true)
                } else {
                    AgentToolResult(id, ToolResultContent.Text("The Orion launch is scheduled for October 27, after the engine testing is complete."), false)
                }
            }
            val state = AppSearchContext()
            val policy = AdaptiveWebSearch(level, 4, 1, 3, 10_000L)
            withContext(state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search online for Orion", platformType = null)),
                    listOf(ResolvedAgentTool(search, null, null, "web_search", "web_search"), page),
                    trace,
                    "page-$level",
                    8000,
                    {},
                    policy
                )
            }
            assertEquals("$level", 2, urls.distinct().size)
            assertEquals(1, state.evidenceReceipt?.pageReadAttempts)
            assertEquals(1, state.evidenceReceipt?.pagesRead)
        }
    }

    @Test fun concurrentDiscoverySkipsDuplicateNoStoreDownloadsButDirectReadsRemainAvailable() = runBlocking {
        val args = buildJsonObject { put("url", "https://example.org/page") }
        for (level in IntelligenceEffort.entries.take(6)) {
            val broker = SharedToolCallBroker(wallMillis = { 100_000L })
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var calls = 0
            val page = reader { id, _ ->
                calls++
                started.complete(Unit)
                release.await()
                val content = buildJsonObject {
                    put("status", "read")
                    put("url", "https://example.org/page")
                    put("text", "Unshareable page")
                    put("truncated", false)
                    put("httpCache", CrawlHttpCache.capture(mapOf("cache-control" to "no-store"), 100_000L))
                }
                AgentToolResult(id, ToolResultContent.Json(content), false)
            }
            val tool = SharedTurnReads(broker, "turn-$level") { true }.bind(page, "builtin:read_url")
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                val first = async { tool.execute("owner", args) }
                started.await()
                val other = async(PreferAlternatePage(), start = CoroutineStart.UNDISPATCHED) { tool.execute("peer", args) }
                release.complete(Unit)
                assertTrue(!first.await().isError)
                val result = other.await()
                assertTrue(result.isError && !result.dispatched && result.sharedResult)
                assertEquals("SHARED_READ_UNAVAILABLE", result.errorCode)
                assertTrue(!result.content.toString().contains("Unshareable page"))
                assertEquals(1, calls)
                assertEquals(0, broker.retention().entries)
                assertTrue(!tool.execute("direct", args).isError)
                assertEquals(2, calls)
            }
        }
    }

    @Test fun sevenAuthorizedReadersReuseOnlyFreshHttpBodiesWithinTheTurnAtEveryEffort() = runBlocking {
        for (level in IntelligenceEffort.entries.take(6)) {
            val broker = SharedToolCallBroker(wallMillis = { 100_000L })
            val args = buildJsonObject { put("url", "https://example.org/page") }
            var reads = 0
            val page = reader { id, _ ->
                reads++
                val content = buildJsonObject {
                    put("status", "read")
                    put("url", "https://example.org/page")
                    put("text", "Current report")
                    put("truncated", false)
                    put("httpCache", CrawlHttpCache.capture(mapOf("cache-control" to "max-age=60"), 100_000L))
                }
                AgentToolResult(id, ToolResultContent.Json(content), false)
            }
            val results = List(7) { peer ->
                async {
                    val grant = SharedTurnReads(broker, "accepted-turn-$level") { true }
                    withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                        grant.bind(page, "builtin:read_url").execute("peer-$peer", args)
                    }
                }
            }.awaitAll()
            assertEquals(1, reads)
            assertEquals(6, results.count { it.sharedResult && !it.dispatched })
            assertTrue(results.all { !it.isError })
            SharedTurnReads(broker, "different-turn") { true }.bind(page, "builtin:read_url").execute("other", args)
            assertEquals(2, reads)
        }
    }
}
