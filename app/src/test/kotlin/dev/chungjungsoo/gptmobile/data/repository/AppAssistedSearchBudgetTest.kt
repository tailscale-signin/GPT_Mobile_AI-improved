package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAssistedSearchBudgetTest {
    @Test fun overlappingAndRepeatedInstantTurnsReuseOnlyFreshAuthorizedEvidence() = runBlocking {
        val question = "Is Orion Example dead?"
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var now = 0L
        var allowed = true
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString(), { now }) { allowed }
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls.incrementAndGet()
                entered.complete(Unit)
                release.await()
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement(
                            """{"results":[{"title":"Orion Example has died","url":"https://apnews.com/one","snippet":"Orion Example has died at age 71, according to his family."},{"title":"Orion Example dies at 71","url":"https://reuters.com/two","snippet":"The family confirmed today that Orion Example has died."}]}"""
                        )
                    ),
                    false
                )
            }
        }
        val trace = mockk<ToolTraceSession>()
        val event = mockk<ToolEvent>(relaxed = true)
        coEvery { trace.start(any()) } returns event
        coEvery { trace.finish(any(), any()) } returns null
        suspend fun lookup(id: String): AppSearchContext {
            val state = AppSearchContext()
            val policy = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch.forEffort(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT))
            withContext(state + policy) {
                val evidence = AppAssistedSearch.prepare(listOf(MessageV2(content = question, platformType = null)), listOf(ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")), trace, id, 3500, {}, policy, access)
                assertTrue(requireNotNull(evidence).contains("https://apnews.com/one"))
            }
            return state
        }
        val first = async { lookup("cold") }
        entered.await()
        val concurrent = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { lookup("concurrent") }
        release.complete(Unit)
        assertEquals(null, first.await().cachedStatus)
        assertTrue(requireNotNull(concurrent.await().cachedStatus).startsWith("Yes. Orion Example has died."))
        assertEquals(1, calls.get())
        now = 299_999_999_999L
        assertTrue(lookup("warm").cachedStatus != null)
        now++
        assertEquals(null, lookup("expired").cachedStatus)
        assertEquals(2, calls.get())
        allowed = false
        assertEquals(null, lookup("revoked").cachedStatus)
        assertEquals(3, calls.get())
    }

    @Test fun cacheExpiryDuringLiveAuthorityCheckCannotDeliverStaleEvidence() = runBlocking {
        val question = "Is Orion Example dead?"
        var now = 0L
        var checks = 0
        var expireOnSecondCheck = false
        var calls = 0
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString(), { now }) {
            checks++
            if (expireOnSecondCheck && checks == 2) now = 300_000_000_000L
            true
        }
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement(
                            """{"results":[{"title":"Orion Example has died","url":"https://apnews.com/one","snippet":"Orion Example has died at age 71, according to his family."},{"title":"Orion Example dies at 71","url":"https://reuters.com/two","snippet":"The family confirmed today that Orion Example has died."}]}"""
                        )
                    ),
                    false
                )
            }
        }
        val trace = mockk<ToolTraceSession>()
        val event = mockk<ToolEvent>(relaxed = true)
        coEvery { trace.start(any()) } returns event
        coEvery { trace.finish(any(), any()) } returns null
        suspend fun lookup(effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort): AppSearchContext {
            val state = AppSearchContext()
            val policy = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch.forEffort(effort))
            withContext(state + policy) {
                val evidence = AppAssistedSearch.prepare(
                    listOf(MessageV2(content = question, platformType = null)),
                    listOf(ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")),
                    trace,
                    "expiry-test",
                    3500,
                    {},
                    policy,
                    access
                )
                assertTrue(requireNotNull(evidence).contains("https://apnews.com/one"))
            }
            return state
        }
        val instant = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
        assertEquals(null, lookup(instant).cachedStatus)
        assertEquals(1, calls)
        checks = 0
        expireOnSecondCheck = true
        assertEquals(null, lookup(instant).cachedStatus)
        assertEquals(2, calls)
        expireOnSecondCheck = false
        assertTrue(lookup(instant).cachedStatus != null)
        assertEquals(2, calls)
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.filter { it != instant }) {
            assertEquals(null, lookup(effort).cachedStatus)
        }
        assertEquals(6, calls)
    }

    @Test fun insufficientConcurrentEvidenceDoesNotSatisfyAnotherTurn() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString(), { 0L }) { true }
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                if (calls == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement("""{"results":[{"title":"Orion Example","url":"https://example.org/one","snippet":"Unverified status."}]}""")
                    ),
                    false
                )
            }
        }
        val trace = mockk<ToolTraceSession>()
        val event = mockk<ToolEvent>(relaxed = true)
        coEvery { trace.start(any()) } returns event
        coEvery { trace.finish(any(), any()) } returns null
        suspend fun lookup(id: String) {
            val state = AppSearchContext()
            val policy = requireNotNull(
                dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch.forEffort(
                    dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT
                )
            )
            withContext(state + policy) {
                val evidence = AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")),
                    trace,
                    id,
                    3500,
                    {},
                    policy,
                    access
                )
                assertTrue(requireNotNull(evidence).contains("Unverified status."))
                assertEquals(null, state.cachedStatus)
                assertEquals(0, policy.cacheHits)
            }
        }
        val first = async { lookup("insufficient-first") }
        entered.await()
        val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { lookup("insufficient-second") }
        release.complete(Unit)
        first.await()
        second.await()
        assertEquals(2, calls)
    }

    @Test fun exhaustedSearchBudgetSeparatesUnsentCallsWithheldResultsAndEngineFailures() = runBlocking {
        data class Case(val dispatched: Boolean, val isError: Boolean, val code: String?, val expected: String, val message: String)
        val cases = listOf(
            Case(false, true, "BUDGET_EXHAUSTED", "TOOL_BUDGET_EXHAUSTED", "No search was sent"),
            Case(true, false, null, "TOOL_BUDGET_EXHAUSTED", "prevented delivery"),
            Case(true, true, "SOURCE_UNAVAILABLE", "SOURCE_UNAVAILABLE", "recorded engine error")
        )
        for (case in cases) {
            val search = object : AgentTool {
                override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                    callId,
                    ToolResultContent.Text("No visible sources"),
                    isError = case.isError,
                    errorCode = case.code,
                    dispatched = case.dispatched,
                    outputBudgetExhausted = true,
                    toolResultBudgetUsedBytes = 24576,
                    toolResultBudgetLimitBytes = 24576
                )
            }
            val trace = mockk<ToolTraceSession>()
            val started = mockk<ToolEvent>(relaxed = true)
            every { started.callId } returns "budget-run:app-search"
            every { started.modelToolName } returns "web_search"
            coEvery { trace.start(any()) } returns started
            coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
            val events = mutableListOf<ApiState>()
            val evidence = AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search online for updates", platformType = null)),
                listOf(ResolvedAgentTool(search, null, "Search", "web_search", "web_search")),
                trace,
                "budget-run",
                2200,
                events::add
            )
            assertEquals(null, evidence)
            val failure = events.filterIsInstance<ApiState.Error>().single()
            assertEquals(case.expected, failure.errorCode)
            assertEquals(JsonPrimitive(case.dispatched), failure.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive("RESULT_BYTES"), failure.failureDetails?.get("tool_budget_kind"))
            assertEquals(JsonPrimitive(if (case.dispatched) "AFTER_DISPATCH" else "BEFORE_DISPATCH"), failure.failureDetails?.get("tool_budget_phase"))
            assertEquals(JsonPrimitive(24576), failure.failureDetails?.get("tool_result_bytes_used"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertTrue(failure.toString().contains(case.message))
        }
    }

    @Test fun exhaustedProReviewDoesNotStartOptionalPageReadsOrDiscardRetainedSources() = runBlocking {
        for (budget in listOf("output", "calls", "combined")) {
            for (reviewError in listOf(false, true)) {
                var searches = 0
                val search = object : AgentTool {
                    override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        searches++
                        val initial = searches == 1
                        val source = if (initial) {
                            """{"results":[{"title":"First","url":"https://example.org/first","snippet":"Original retained snippet."}]}"""
                        } else {
                            """{"results":[{"title":"Second","url":"https://example.net/second","snippet":"Review retained snippet."}]}"""
                        }
                        return AgentToolResult(
                            callId,
                            ToolResultContent.Json(Json.parseToJsonElement(source)),
                            isError = !initial && reviewError,
                            outputBudgetExhausted = !initial && budget == "output",
                            toolCallBudgetExhausted = !initial && budget == "calls",
                            combinedWorkBudgetExhausted = !initial && budget == "combined"
                        )
                    }
                }
                val reader = mockk<AgentTool>()
                val trace = mockk<ToolTraceSession>()
                val started = mockk<ToolEvent>(relaxed = true)
                coEvery { trace.start(any()) } returns started
                coEvery { trace.finish(any(), any()) } returns null
                val policy = requireNotNull(
                    dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch.forEffort(
                        dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO
                    )
                )
                val events = mutableListOf<ApiState>()
                val evidence = requireNotNull(
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Search online and verify with sources", platformType = null)),
                        listOf(
                            ResolvedAgentTool(search, null, "Search", "web_search", "web_search"),
                            ResolvedAgentTool(reader, null, "Reader", "read_url", "read_url")
                        ),
                        trace,
                        "pro-review",
                        3500,
                        events::add,
                        policy
                    )
                )
                assertEquals(2, searches)
                io.mockk.coVerify(exactly = 0) { reader.execute(any(), any()) }
                assertTrue(evidence.contains("Original retained snippet."))
                assertEquals(!reviewError, evidence.contains("Review retained snippet."))
                assertTrue(evidence.contains("Report unverified claims and unresolved conflicts"))
                assertTrue(events.any { it is ApiState.Notice && it.toString().contains("Verification reached this turn's tool budget") })
                assertFalse(events.any { it is ApiState.Error || it is ApiState.Done })
            }
        }
    }

    @Test fun exhaustedAggregateKeepsSnippetsWithoutStartingOptionalPageReads() = runBlocking {
        val search = object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId,
                ToolResultContent.Json(Json.parseToJsonElement("""{"results":[{"title":"First","url":"https://example.org/first","snippet":"Retained search snippet."}]}""")),
                false,
                outputBudgetExhausted = true
            )
        }
        val reader = mockk<AgentTool>()
        val trace = mockk<ToolTraceSession>()
        val started = mockk<ToolEvent>()
        every { started.sequence } returns 0
        coEvery { trace.start(any()) } returns started
        coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
        val events = mutableListOf<ApiState>()
        val evidence = AppAssistedSearch.prepare(
            listOf(MessageV2(content = "Search online for updates", platformType = null)),
            listOf(ResolvedAgentTool(search, null, "Search", "web_search", "web_search"), ResolvedAgentTool(reader, null, "Reader", "read_url", "read_url")),
            trace,
            "budget-run",
            2200,
            events::add
        )
        assertTrue(requireNotNull(evidence).contains("Retained search snippet."))
        io.mockk.coVerify(exactly = 0) { reader.execute(any(), any()) }
        assertFalse(events.any { it is ApiState.Error })
    }

    @Test fun sharedBudgetExhaustionStopsFurtherOptionalReadsAndKeepsBothSnippets() = runBlocking {
        for (exhausted in listOf(true, false)) {
            var pageReads = 0
            val search = object : AgentTool {
                override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement(
                            """{"results":[{"title":"First","url":"https://example.org/first","snippet":"First retained snippet."},{"title":"Second","url":"https://example.org/second","snippet":"Second retained snippet."}]}"""
                        )
                    ),
                    false
                )
            }
            val reader = object : AgentTool {
                override val definition = AgentToolDefinition("read_url", "Read authorized page", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    pageReads++
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Text("No page was read"),
                        isError = true,
                        dispatched = false,
                        errorCode = if (exhausted) "COMBINED_BUDGET_EXHAUSTED" else "READ_UNAVAILABLE",
                        combinedWorkBudgetExhausted = exhausted
                    )
                }
            }
            val trace = mockk<ToolTraceSession>()
            val started = mockk<ToolEvent>()
            every { started.sequence } returns 0
            coEvery { trace.start(any()) } returns started
            coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
            val events = mutableListOf<ApiState>()
            val evidence = AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search online for updates", platformType = null)),
                listOf(
                    ResolvedAgentTool(search, "authorized-search", "Search", "web_search", "web_search"),
                    ResolvedAgentTool(reader, null, "Reader", "read_url", "read_url")
                ),
                trace,
                "accepted-run",
                2200,
                events::add
            )
            assertEquals(if (exhausted) 1 else 2, pageReads)
            assertTrue(requireNotNull(evidence).contains("First retained snippet."))
            assertTrue(evidence.contains("Second retained snippet."))
            assertTrue(evidence.contains("https://example.org/first"))
            assertTrue(evidence.contains("https://example.org/second"))
            assertFalse(evidence.contains("Page excerpt:"))
            assertFalse(events.any { it is ApiState.Error || it is ApiState.Done })
        }
    }
}
