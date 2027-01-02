package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ClaimEvidenceGraph
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.context.AppSearchResultReservation
import dev.chungjungsoo.gptmobile.data.context.ContextBudgetService
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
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
    @Test fun narrowPageWindowsReserveAuthorizedRecoveryWithoutExtendingDeadline() {
        assertEquals(1_250L, AppAssistedSearch.nativeReadWindow(2_500L, true))
        assertEquals(1_300L, AppAssistedSearch.nativeReadWindow(2_550L, true))
        assertEquals(1_750L, AppAssistedSearch.nativeReadWindow(3_000L, true))
        assertEquals(7_000L, AppAssistedSearch.nativeReadWindow(10_000L, true))
        assertEquals(2_499L, AppAssistedSearch.nativeReadWindow(2_499L, true))
        assertEquals(2_550L, AppAssistedSearch.nativeReadWindow(2_550L, false))
        assertEquals(600L, AppAssistedSearch.nativeReadWindow(600L, false))
    }

    @Test fun pageWaveWidthUsesProConcurrencyWithoutExpandingFocusedOrConstrainedReads() {
        assertEquals(6, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.PRO, 6, 6, false, false))
        assertEquals(4, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.PRO, 4, 6, false, false))
        assertEquals(2, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.PRO, 6, 6, true, false))
        assertEquals(1, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.PRO, 6, 1, false, false))
        assertEquals(2, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.BALANCED, 3, 3, false, true))
        assertEquals(12, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.ULTRA, 12, 12, false, false))
        assertEquals(2, AppAssistedSearch.pageWaveWidth(IntelligenceEffort.ULTRA, 12, 2, false, false))
    }

    @Test fun passageMatchesNeverPromotePreviewsOrRepeatSyndicatedCopiesAsIndependent() {
        val graph = ClaimEvidenceGraph("ceramic turbine blades")
        val sentence = "Ceramic turbine blades require careful temperature control."
        val sources = listOf("https://first.example/a", "https://second.example/b").map { url ->
            buildJsonObject {
                put("url", JsonPrimitive(url))
                put("pageText", JsonPrimitive(sentence))
            }
        }
        graph.add(sources)
        val delivered = mapOf(
            "https://first.example/a" to ClaimEvidenceGraph.DeliveredPassage("S1", sentence, true),
            "https://second.example/b" to ClaimEvidenceGraph.DeliveredPassage("S2", sentence, true)
        )
        assertTrue(graph.citationNotes(delivered, 900).contains("one page source"))
        assertFalse(graph.citationNotes(delivered, 900).contains("multiple page sources"))
        assertTrue(graph.citationNotes(delivered.mapValues { it.value.copy(page = false) }, 900).isEmpty())
        assertTrue(graph.citationNotes(delivered, 20).isEmpty())
        assertTrue(graph.citationNotes(emptyMap(), 900).isEmpty())
    }

    @Test fun typoLookupKeepsOriginalTaskAndExcludesCompoundOrOfflineRequests() {
        val question = MessageV2(content = "Ia Orion Example dead?", platformType = null)
        val messages = listOf(question, question)
        assertTrue(AppAssistedSearch.requested(messages))
        assertTrue(AppAssistedSearch.instantCandidate(messages))
        assertEquals(question.content, AppAssistedSearch.question(messages))
        assertEquals("Is Orion Example dead?", dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicy.lookupQuery(question.content))
        assertFalse(AppAssistedSearch.instantCandidate(listOf(question.copy(content = "Ia John or Jane alive?"))))
        assertFalse(AppAssistedSearch.requested("Stay offline. Ia Orion Example dead?"))
    }

    @Test fun retainedAcquisitionDoesNotSpendTheNextRequestsProjectionAllowance() = runBlocking {
        for (capability in listOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)) {
            var dispatches = 0
            val limits = AgentRunLimits(maxToolCalls = 6, maxToolOutputBytes = 24_576)
            val budget = ToolExecutionBudget(limits)
            val source = budget.bind(object : AgentTool {
                override val definition = AgentToolDefinition(if (capability == AgentToolCapability.WEB_SEARCH) "web_search" else "read_url", "Read bounded evidence", buildJsonObject {}, capabilities = setOf(capability))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    dispatches++
                    return AgentToolResult(callId, ToolResultContent.Text("Useful retained evidence. ".repeat(3000)), false)
                }
            })
            repeat(6) { index ->
                val result = source.execute("page-$index", buildJsonObject {})
                assertFalse(result.isError)
                assertFalse(result.outputBudgetExhausted)
                assertTrue((result.content as ToolResultContent.Text).text.toByteArray().size <= 16 * 1024)
                assertTrue((result.retainedContent as ToolResultContent.Text).text.toByteArray().size <= 64 * 1024)
                assertEquals(24_576, budget.remainingOutputBytes())
                assertEquals(null, result.toolResultBudgetLimitBytes)
            }
            val exhausted = source.execute("over-call-limit", buildJsonObject {})
            assertTrue(exhausted.toolCallBudgetExhausted)
            assertFalse(exhausted.dispatched)
            assertEquals(6, dispatches)
            assertEquals(6, budget.usedCalls())
            assertFalse(budget.canExecute())
        }
    }

    @Test fun evidenceProjectionModeCannotInventInitialCapacityOrRenewSpentCalls() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2, maxToolOutputBytes = 0), initialCalls = 1)
        var dispatches = 0
        val source = budget.bind(searchTool { dispatches++ })
        assertFalse(budget.canExecute())
        assertTrue(budget.admitPlannedOutputAllowance(1024))
        assertFalse(budget.admitPlannedOutputAllowance(8192))
        assertFalse(source.execute("funded", buildJsonObject {}).isError)
        assertEquals(2, budget.usedCalls())
        assertEquals(1024, budget.remainingOutputBytes())
        assertFalse(source.execute("no-calls-left", buildJsonObject {}).dispatched)
        assertEquals(1, dispatches)

        val unfunded = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 0))
        val blocked = unfunded.bind(searchTool { error("No source capacity was admitted") }).execute("unfunded", buildJsonObject {})
        assertTrue(blocked.outputBudgetExhausted)
        assertFalse(blocked.dispatched)
        assertEquals(0, unfunded.usedCalls())
        assertFalse(unfunded.admitPlannedOutputAllowance(1024))
    }

    @Test fun laterDiscoveredSourceGetsBoundedProjectionsWithoutRecreatingTheBudget() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 8, maxToolOutputBytes = 24_576))
        val directory = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("local_assist_plan", "Bounded local directory", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Text("d".repeat(1024)), false)
        })
        val initial = directory.execute("discover", buildJsonObject {})
        assertEquals(1024, initial.toolResultBudgetUsedBytes)
        assertEquals(24_576 - 1024, budget.remainingOutputBytes())
        var sourceDispatches = 0
        val discovered = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Discovered source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                sourceDispatches++
                return AgentToolResult(callId, ToolResultContent.Text("retained evidence ".repeat(2000)), false)
            }
        })
        repeat(6) { index ->
            val result = discovered.execute("discovered-$index", buildJsonObject {})
            assertFalse(result.isError)
            assertFalse(result.outputBudgetExhausted)
            assertEquals(null, result.toolResultBudgetLimitBytes)
        }
        val last = directory.execute("same-directory", buildJsonObject {})
        assertFalse(last.isError)
        assertEquals(2048, last.toolResultBudgetUsedBytes)
        assertEquals(24_576, last.toolResultBudgetLimitBytes)
        assertEquals(6, sourceDispatches)
        assertEquals(8, budget.usedCalls())
        assertFalse(budget.canExecute())
    }

    @Test fun sourcePresenceDoesNotRemoveOrdinaryToolsCumulativeByteLimit() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 3, maxToolOutputBytes = 512))
        var sourceDispatches = 0
        val source = budget.bind(searchTool { sourceDispatches++ })
        var ordinaryDispatches = 0
        val ordinary = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("local_assist_plan", "Ordinary bounded result", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                ordinaryDispatches++
                return AgentToolResult(callId, ToolResultContent.Text("x".repeat(512)), false)
            }
        })
        val consumed = ordinary.execute("ordinary", buildJsonObject {})
        assertTrue(consumed.outputBudgetExhausted)
        assertEquals(512, consumed.toolResultBudgetUsedBytes)
        assertEquals(512, consumed.toolResultBudgetLimitBytes)
        assertTrue(budget.canExecute()) // A bound source still has its admitted per-request projection.
        val blocked = ordinary.execute("ordinary-again", buildJsonObject {})
        assertFalse(blocked.dispatched)
        assertTrue(blocked.outputBudgetExhausted)
        repeat(2) { index ->
            val result = source.execute("source-$index", buildJsonObject {})
            assertFalse(result.isError)
            assertFalse(result.outputBudgetExhausted)
            assertEquals(null, result.toolResultBudgetLimitBytes)
        }
        assertEquals(1, ordinaryDispatches)
        assertEquals(2, sourceDispatches)
        assertEquals(3, budget.usedCalls())
        assertFalse(budget.canExecute())
    }

    @Test fun deniedSearchPermissionRetainsUnsentContractWithoutSpendingAllowance() = runBlocking {
        var authorizationChecks = 0
        var dispatches = 0
        val engine = object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "Search", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Text("must not dispatch"), false)
            }
        }
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        val bound = budget.bind(engine, authorize = { _, _ ->
            authorizationChecks++
            false
        })
        val result = withContext(dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard("permission-revision-one") {}) {
            bound.execute("denied-search", buildJsonObject {})
        }
        assertEquals("AUTH_REQUIRED", result.errorCode)
        assertFalse(result.dispatched)
        assertEquals(0, budget.usedCalls())
        assertEquals(0, dispatches)
        assertEquals(JsonPrimitive("tool_precheck"), result.executionReceipt?.get("failed_stage"))
        assertEquals(JsonPrimitive("REVIEW_AUTHORIZATION"), result.executionReceipt?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("requires_reconciliation"))
        assertEquals(JsonPrimitive("denied-search"), result.executionReceipt?.get("causal_id"))
        assertEquals(JsonPrimitive("TOOL_CALL"), result.executionReceipt?.get("causal_provenance"))
        val revisionHash = requireNotNull(result.executionReceipt?.get("tool_permission_revision_hash"))
        assertEquals(JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("permission-revision-one")), revisionHash)
        val contract = (result.executionReceipt?.get("tool_contract_chain") as kotlinx.serialization.json.JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive(false), contract["dispatched"])
        assertEquals(JsonPrimitive("FAILED"), contract["outcome"])
        val repeated = bound.execute("another-search", buildJsonObject {})
        assertEquals("AUTH_REQUIRED", repeated.errorCode)
        assertFalse(repeated.dispatched)
        assertEquals(JsonPrimitive("tool_precheck"), repeated.executionReceipt?.get("failed_stage"))
        assertEquals(JsonPrimitive("REVIEW_AUTHORIZATION"), repeated.executionReceipt?.get("recovery_action"))
        assertEquals(result.executionReceipt?.get("causal_id"), repeated.executionReceipt?.get("causal_id"))
        assertEquals(revisionHash, repeated.executionReceipt?.get("tool_permission_revision_hash"))
        val repeatedContract = (repeated.executionReceipt?.get("tool_contract_chain") as kotlinx.serialization.json.JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive(false), repeatedContract["dispatched"])
        assertEquals(JsonPrimitive("FAILED"), repeatedContract["outcome"])
        assertEquals(1, authorizationChecks)
        assertEquals(0, budget.usedCalls())
        val changedQuery = bound.execute("changed-query", buildJsonObject { put("query", JsonPrimitive("A different request cannot grant permission")) })
        assertEquals("AUTH_REQUIRED", changedQuery.errorCode)
        assertFalse(changedQuery.dispatched)
        assertEquals(result.executionReceipt?.get("causal_id"), changedQuery.executionReceipt?.get("causal_id"))
        assertEquals(1, authorizationChecks)
        assertEquals(0, dispatches)
        assertEquals(0, budget.usedCalls())
    }

    @Test fun overlappingAndRepeatedInstantTurnsReuseOnlyFreshAuthorizedEvidence() = runBlocking {
        val question = "Is Orion Example dead?"
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val dispatchPreparations = java.util.concurrent.atomic.AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var now = 0L
        var allowed = true
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString(), { now }) { allowed }
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                assertEquals(dispatchPreparations.get(), calls.incrementAndGet())
                entered.complete(Unit)
                release.await()
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement(
                            """{"results":[{"title":"Orion Example has died","url":"https://apnews.com/one","snippet":"Orion Example died on July 24, 2025, according to his family."},{"title":"Orion Example dies at 71","url":"https://reuters.com/two","snippet":"Orion Example died on July 24, 2025, a spokesperson confirmed."}]}"""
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
                val evidence = AppAssistedSearch.prepare(
                    listOf(MessageV2(content = question, platformType = null)),
                    listOf(ResolvedAgentTool(engine, null, "Web", "web_search", "web_search")),
                    trace,
                    id,
                    3500,
                    {},
                    policy,
                    access,
                    beforeSearchDispatch = { dispatchPreparations.incrementAndGet() }
                )
                assertTrue(requireNotNull(evidence).contains("https://apnews.com/one"))
            }
            return state
        }
        val first = async { lookup("cold") }
        entered.await()
        val concurrent = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { lookup("concurrent") }
        release.complete(Unit)
        assertEquals(null, first.await().cachedStatus)
        assertTrue(requireNotNull(concurrent.await().cachedStatus).startsWith("Yes. Orion Example died on July 24, 2025."))
        assertEquals(1, calls.get())
        assertEquals(1, dispatchPreparations.get())
        now = 299_999_999_999L
        assertTrue(lookup("warm").cachedStatus != null)
        assertEquals(1, dispatchPreparations.get())
        now++
        assertEquals(null, lookup("expired").cachedStatus)
        assertEquals(2, calls.get())
        assertEquals(2, dispatchPreparations.get())
        allowed = false
        assertEquals(null, lookup("revoked").cachedStatus)
        assertEquals(3, calls.get())
        assertEquals(3, dispatchPreparations.get())
    }

    @Test fun initialDispatchReservesResultsBeforeAnAlreadyBoundSearchClosesAdmission() = runBlocking {
        for (effort in listOf(null, IntelligenceEffort.BALANCED)) {
            val settings = TokenBudgetSettings(contextTokens = 8192, outputTokens = 1024)
            val plan = ContextBudgetService.plan(emptyList(), "Preserve the task.", emptyList(), settings)
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = plan.toolResultBytes), initialCalls = 1)
            val order = mutableListOf<String>()
            val search = budget.bind(
                searchTool {
                    order += "engine"
                    assertTrue(budget.remainingOutputBytes() > 0)
                }
            )
            val events = mutableListOf<ApiState>()
            assertEquals(0, budget.remainingOutputBytes())
            val evidence = AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search online for updates", platformType = null)),
                listOf(ResolvedAgentTool(search, null, "Search", "web_search", "web_search")),
                searchTrace("admitted"),
                "admitted",
                2200,
                events::add,
                AdaptiveWebSearch.forEffort(effort),
                beforeSearchDispatch = {
                    order += "admission"
                    assertEquals(1, budget.usedCalls())
                    assertTrue(budget.admitPlannedOutputAllowance(AppSearchResultReservation.bytes(plan, settings)))
                }
            )
            // High seeks corroboration for the lone unqualified snippet. Both
            // calls must spend the same allowance following a single admission.
            val expectedCalls = if (effort == IntelligenceEffort.BALANCED) 2 else 1
            assertEquals(listOf("admission") + List(expectedCalls) { "engine" }, order)
            assertTrue(requireNotNull(evidence).contains("Retained search snippet."))
            assertEquals(1 + expectedCalls, budget.usedCalls())
            assertEquals(AppSearchResultReservation.bytes(plan, settings), budget.remainingOutputBytes())
            assertEquals(null, budget.snapshot().resultBytesLimit)
            assertFalse(budget.admitPlannedOutputAllowance(8192))
            assertFalse(events.any { it is ApiState.Error })
        }
    }

    @Test fun dispatchPreparationCannotOverrideCapacityClosedAdmissionOrSpentBudgets() = runBlocking {
        val settings = TokenBudgetSettings(contextTokens = 8192, outputTokens = 1024)
        val plan = ContextBudgetService.plan(emptyList(), "Preserve the task.", emptyList(), settings)
        val saturated = plan.copy(promptTokens = RequestAdmission.maximumEstimatedPrompt(8192L - 1024).toInt())
        data class Case(val name: String, val initialBytes: Int, val initialCalls: Int = 0, val attempted: Boolean = false, val noCapacity: Boolean = false)
        val cases = listOf(
            Case("no-capacity", 0, noCapacity = true),
            Case("already-attempted", 0, attempted = true),
            Case("existing-small-allowance", 48),
            Case("spent-calls", 0, initialCalls = 2)
        )
        for (case in cases) {
            var physicalDispatches = 0
            var preparations = 0
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2, maxToolOutputBytes = case.initialBytes), initialCalls = case.initialCalls)
            val search = budget.bind(searchTool { physicalDispatches++ })
            if (case.attempted) assertTrue(search.execute("earlier", buildJsonObject {}).outputBudgetExhausted)
            val events = mutableListOf<ApiState>()
            val evidence = AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search online for updates", platformType = null)),
                listOf(ResolvedAgentTool(search, null, "Search", "web_search", "web_search")),
                searchTrace(case.name),
                case.name,
                2200,
                events::add,
                beforeSearchDispatch = {
                    preparations++
                    val proposed = AppSearchResultReservation.bytes(if (case.noCapacity) saturated else plan, settings)
                    val admitted = budget.admitPlannedOutputAllowance(proposed)
                    assertEquals(case.name == "spent-calls", admitted)
                }
            )
            assertEquals(case.name, 1, preparations)
            assertEquals(case.name, 0, physicalDispatches)
            assertEquals(case.name, case.initialCalls, budget.usedCalls())
            // Dispatch stays closed. The writer still needs an explicit limitation
            // packet so it cannot silently answer a current question from memory.
            val packet = requireNotNull(evidence)
            assertTrue(case.name, packet.contains("no usable source evidence was obtained"))
            assertFalse(case.name, packet.contains("TOOL_BUDGET_EXHAUSTED"))
            assertTrue(case.name, packet.contains(SearchTaskRecovery.noSourceInstruction(false)))
            assertFalse(case.name, packet.contains("https://"))
            assertTrue(case.name, events.any { it is ApiState.Notice })
            assertFalse(case.name, events.any { it is ApiState.Error || it is ApiState.Done })
            assertFalse(budget.admitPlannedOutputAllowance(8192))
        }
    }

    @Test fun cacheExpiryDuringLiveAuthorityCheckCannotDeliverStaleEvidence() = runBlocking {
        val question = "Is Orion Example dead?"
        var now = 0L
        var checks = 0
        var expireOnSecondCheck = false
        var calls = 0
        val verificationCalls = mutableListOf<String>()
        val access = AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString(), { now }) {
            checks++
            if (expireOnSecondCheck && checks == 2) now = 300_000_000_000L
            true
        }
        val engine = object : AgentTool {
            override val coordinatesChildWork = true
            override val definition = AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                if (callId == "expiry-test:app-search") {
                    calls++
                } else {
                    check(callId.startsWith("expiry-test:verify:"))
                    verificationCalls += callId
                }
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        Json.parseToJsonElement(
                            """{"results":[{"title":"Orion Example has died","url":"https://apnews.com/one","snippet":"Orion Example died on July 24, 2025, according to his family."},{"title":"Orion Example dies at 71","url":"https://reuters.com/two","snippet":"Orion Example died on July 24, 2025, a spokesperson confirmed."}]}"""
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
        assertTrue(verificationCalls.isEmpty())
        // Deeper modes can seek additional evidence, but must reuse the original lookup.
        for (effort in dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.entries.take(6).filter { it != instant }) {
            val before = verificationCalls.size
            val state = lookup(effort)
            assertEquals(null, state.cachedStatus)
            // Reuse the preview without treating the Instant verdict as a deeper
            // review. Only the new mode’s independently recorded checks may run.
            assertEquals(requireNotNull(state.evidenceReceipt).verificationSearches, verificationCalls.size - before)
            assertEquals(2, calls)
        }
        // The original lookup is never repeated. High and above add background searches to it.
        assertTrue(verificationCalls.isNotEmpty())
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
            Case(true, false, null, "TOOL_BUDGET_EXHAUSTED", "results could not be delivered"),
            Case(true, true, "SOURCE_UNAVAILABLE", "SOURCE_UNAVAILABLE", "could not provide usable sources")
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
            val state = AppSearchContext()
            val evidence = withContext(state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search online for updates", platformType = null)),
                    listOf(ResolvedAgentTool(search, null, "Search", "web_search", "web_search")),
                    trace,
                    "budget-run",
                    2200,
                    events::add
                )
            }
            assertEquals(case.expected, state.searchFailureCode)
            assertFalse(evidence.orEmpty().contains(case.expected))
            assertTrue(evidence.orEmpty().contains(case.message))
            assertTrue(events.none { it is ApiState.Error })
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
                // One round is already under way when the budget ends. No second round and no page follow it.
                val round = dev.chungjungsoo.gptmobile.data.agent.tool.SearchTopicPlan.width(dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
                assertEquals(1 + round, searches)
                io.mockk.coVerify(exactly = 0) { reader.execute(any(), any()) }
                assertTrue(evidence.contains("Original retained snippet."))
                assertEquals(!reviewError, evidence.contains("Review retained snippet."))
                val receipt = requireNotNull(policy.receipt().evidence)
                assertEquals("VERIFICATION_BUDGET_EXHAUSTED", receipt.completionReason)
                assertEquals(0, receipt.pagesRead)
                assertEquals(round, receipt.verificationSearches)
                assertTrue(evidence.contains("do not describe the answer as independently verified"))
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

    private fun searchTool(dispatched: () -> Unit) = object : AgentTool {
        override val definition = AgentToolDefinition("web_search", "Authorized search", buildJsonObject {}, capabilities = setOf(AgentToolCapability.WEB_SEARCH))
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            dispatched()
            return AgentToolResult(
                callId,
                ToolResultContent.Json(Json.parseToJsonElement("""{"results":[{"title":"First","url":"https://example.org/first","snippet":"Retained search snippet."}]}""")),
                false
            )
        }
    }

    private fun searchTrace(runId: String): ToolTraceSession {
        val trace = mockk<ToolTraceSession>()
        val started = mockk<ToolEvent>(relaxed = true)
        every { started.callId } returns "$runId:app-search"
        every { started.modelToolName } returns "web_search"
        coEvery { trace.start(any()) } returns started
        coEvery { trace.finish(any(), any()) } returns null
        return trace
    }
}
