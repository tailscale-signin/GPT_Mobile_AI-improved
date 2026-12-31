package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchTopicPlan
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStore
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceSearchReplayTest {
    @Test fun recoveryDispatchesFreshQueryInsteadOfReplayingCachedEvidence() = runBlocking {
        val queries = mutableListOf<String>()
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                queries += arguments.getValue("query").toString()
                val host = if (queries.size == 1) "first.example" else "third.example"
                val sources = Json.parseToJsonElement(
                    """{"results":[{"title":"Ceramic turbine manufacturing","url":"https://$host/one","snippet":"Ceramic turbine manufacturing uses controlled sintering and precision finishing processes."},{"title":"Ceramic turbine manufacturing methods","url":"https://second.example/two","snippet":"Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production."}]}"""
                )
                return AgentToolResult(callId, ToolResultContent.Json(sources), false)
            }
        }
        val trace = mockk<ToolTraceSession>()
        coEvery { trace.start(any()) } returns mockk<ToolEvent>(relaxed = true)
        coEvery { trace.finish(any(), any()) } returns null
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString()) { true }
        val tool = ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")
        val messages = listOf(MessageV2(content = "ceramic turbine manufacturing", platformType = null))
        suspend fun search(recovery: Boolean): String? {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            return withContext(policy + AppSearchContext()) {
                AppAssistedSearch.prepare(messages, listOf(tool), trace, "recovery-$recovery", 8_000, {}, policy, access, recovery = recovery)
            }
        }
        assertTrue(requireNotNull(search(false)).contains("first.example"))
        assertTrue(requireNotNull(search(false)).contains("first.example"))
        assertEquals(1, queries.size)
        assertTrue(requireNotNull(search(true)).contains("third.example"))
        assertEquals(2, queries.size)
        assertTrue(queries.last().contains("primary sources evidence"))
    }

    @Test fun durableEvidenceLookupDoesNotConsumePhysicalSearchDeadline() = runBlocking {
        val vault = object : SecretVault {
            private val values = mutableMapOf<String, ByteArray>()
            var readDelay = 0L
            override suspend fun put(secretRef: String, secret: ByteArray) {
                values[secretRef] = secret.copyOf()
            }
            override suspend fun read(secretRef: String): ByteArray? {
                delay(readDelay)
                return values[secretRef]?.copyOf()
            }
            override suspend fun delete(secretRef: String) {
                values.remove(secretRef)
            }
        }
        val scope = java.util.UUID.randomUUID().toString()
        val query = "ceramic turbine manufacturing"
        val sources = Json.parseToJsonElement(
            """{"results":[{"title":"Ceramic turbine manufacturing","url":"https://first.example/one","snippet":"Ceramic turbine manufacturing uses controlled sintering and precision finishing processes."},{"title":"Ceramic turbine manufacturing methods","url":"https://second.example/two","snippet":"Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production."}]}"""
        ) as JsonObject
        val store = ScopedSearchEvidenceStore(vault)
        store.save(
            7,
            ScopedSearchEvidenceStore.Entry(
                researchHash("$scope\n$query"),
                System.currentTimeMillis(),
                (sources.getValue("results") as kotlinx.serialization.json.JsonArray).map { it as JsonObject },
                1
            )
        ) { true }
        vault.readDelay = 100
        var dispatches = 0
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Text("Cooldown"), true, errorCode = "PROVIDER_COOLDOWN", dispatched = false)
            }
        }
        val trace = mockk<ToolTraceSession>()
        coEvery { trace.start(any()) } returns mockk<ToolEvent>(relaxed = true)
        coEvery { trace.finish(any(), any()) } returns null
        val policy = AdaptiveWebSearch(IntelligenceEffort.INSTANT, 2, 1, 5, 30L)
        val packet = withContext(policy + AppSearchContext()) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = query, platformType = null)),
                listOf(ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")),
                trace,
                "slow-vault",
                8_000,
                {},
                policy,
                AppAssistedSearch.CacheAccess(scope, chatId = 7, store = store) { true }
            )
        }
        assertTrue(requireNotNull(packet).contains("first.example"))
        assertEquals(1, policy.cacheHits)
        assertEquals(0, dispatches)

        var authorized = true
        val access = AppAssistedSearch.CacheAccess(scope, chatId = 7, store = store) { authorized }
        suspend fun withoutAggregate(): Pair<String?, AdaptiveWebSearch> {
            val next = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val result = withContext(next + AppSearchContext()) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = query, platformType = null)),
                    emptyList(),
                    trace,
                    "missing-aggregate",
                    8_000,
                    {},
                    next,
                    access
                )
            }
            return result to next
        }
        val (recovered, reused) = withoutAggregate()
        assertTrue(requireNotNull(recovered).contains("first.example"))
        assertEquals(1, reused.cacheHits)
        authorized = false
        val (limited, rejected) = withoutAggregate()
        assertTrue(requireNotNull(limited).contains("no usable source evidence"))
        assertEquals(0, rejected.cacheHits)
    }

    @Test fun retainedEvidenceSurvivesCooldownAcrossEveryLevel() = runBlocking {
        var dispatches = 0
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                if (dispatches > 1) {
                    return AgentToolResult(callId, ToolResultContent.Text("Provider cooling down"), true, errorCode = "PROVIDER_COOLDOWN", dispatched = false)
                }
                val sources = Json.parseToJsonElement(
                    """{"results":[{"title":"Orion Example has died","url":"https://apnews.com/one","snippet":"Orion Example has died at age 71, according to his family."},{"title":"Orion Example dies at 71","url":"https://reuters.com/two","snippet":"The family confirmed today that Orion Example has died."}]}"""
                )
                return AgentToolResult(callId, ToolResultContent.Json(sources), false)
            }
        }
        val trace = mockk<ToolTraceSession>()
        coEvery { trace.start(any()) } returns mockk<ToolEvent>(relaxed = true)
        coEvery { trace.finish(any(), any()) } returns null
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString()) { true }
        val tool = ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")
        val levels = listOf(
            IntelligenceEffort.INSTANT,
            IntelligenceEffort.FAST,
            IntelligenceEffort.BALANCED,
            IntelligenceEffort.DEEP,
            IntelligenceEffort.PRO,
            IntelligenceEffort.ULTRA,
            IntelligenceEffort.INSTANT,
            IntelligenceEffort.DEEP,
            IntelligenceEffort.PRO
        )
        for ((index, level) in levels.withIndex()) {
            val before = dispatches
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val events = mutableListOf<ApiState>()
            val state = AppSearchContext()
            val packet = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(tool),
                    trace,
                    "replay-$index",
                    8_000,
                    { events += it },
                    policy,
                    access
                )
            }
            assertTrue(requireNotNull(packet).contains("https://apnews.com/one"))
            assertTrue(events.none { it is ApiState.Error })
            if (index > 0) assertEquals(1, policy.cacheHits)
            // Instant and Fast answer from the retained previews. Higher levels try once for
            // background, and an engine in cooldown neither loses the previews nor is asked again.
            // The higher levels ask for their first topics together, so all of them can meet the same cooldown.
            val attempts = if (index == 0 || level.rank > IntelligenceEffort.FAST.rank) SearchTopicPlan.width(level) else 0
            assertEquals(level.title, attempts, dispatches - before)
        }
    }

    @Test fun generalEvidenceIsReusedButRevokedAuthorityCannotReuseIt() = runBlocking {
        var dispatches = 0
        var authorized = true
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Fixture", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                if (dispatches > 1) {
                    return AgentToolResult(callId, ToolResultContent.Text("Provider cooling down"), true, errorCode = "PROVIDER_COOLDOWN", dispatched = false)
                }
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement(
                            """{"results":[{"title":"Ceramic turbine manufacturing","url":"https://first.example/one","snippet":"Ceramic turbine manufacturing uses controlled sintering and precision finishing processes."},{"title":"Ceramic turbine manufacturing methods","url":"https://second.example/two","snippet":"Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production."}]}"""
                        )
                    ),
                    false
                )
            }
        }
        val trace = mockk<ToolTraceSession>()
        coEvery { trace.start(any()) } returns mockk<ToolEvent>(relaxed = true)
        coEvery { trace.finish(any(), any()) } returns null
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString()) { authorized }
        val tool = ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")
        suspend fun lookup(level: IntelligenceEffort): Pair<String?, AdaptiveWebSearch> {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val packet = withContext(policy + AppSearchContext()) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "ceramic turbine manufacturing", platformType = null)),
                    listOf(tool),
                    trace,
                    "general-${level.name}",
                    8_000,
                    {},
                    policy,
                    access
                )
            }
            return packet to policy
        }
        assertTrue(requireNotNull(lookup(IntelligenceEffort.INSTANT).first).contains("first.example"))
        val (reused, policy) = lookup(IntelligenceEffort.PRO)
        assertTrue(requireNotNull(reused).contains("first.example"))
        assertEquals(1, policy.cacheHits)
        assertEquals(1, dispatches)
        authorized = false
        val (limited, revoked) = lookup(IntelligenceEffort.FAST)
        assertEquals(0, revoked.cacheHits)
        assertEquals(2, dispatches)
        assertTrue(requireNotNull(limited).contains("no usable source evidence"))
    }
}
