package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveWebSearchTest {
    @Test fun cachedStatusReplaysOnlyTwoIndependentFullyDatedAccounts() {
        fun report(host: String, passage: String) = buildJsonObject {
            put("url", "https://$host/orion")
            put("title", "Orion Example has died")
            put("snippet", passage)
            put("publishedDate", "2026-02-20")
        }
        val sources = listOf(
            report("apnews.com", "Orion Example died on July 24, 2025, according to his family."),
            report("reuters.com", "Orion Example died on July 24, 2025, a spokesperson confirmed.")
        )
        val today = java.time.LocalDate.of(2026, 1, 1)
        val answer = AuthoritativeSearchEvidence.datedCachedStatus("Is Orion Example dead?", sources, today)
        assertEquals("Yes. Orion Example died on July 24, 2025. https://apnews.com/orion https://reuters.com/orion", answer)
        assertEquals(answer, AuthoritativeSearchEvidence.datedCachedStatus("Did Orion Example die?", sources, today))
        assertTrue(requireNotNull(AuthoritativeSearchEvidence.datedCachedStatus("Is Orion Example alive?", sources, today)).startsWith("No. Orion Example died on July 24, 2025."))
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus("Is someone else dead?", sources, today))
    }

    @Test fun cachedStatusFallsThroughForMissingInvalidFutureOrConflictingEventDates() {
        fun report(host: String, passage: String) = buildJsonObject {
            put("url", "https://$host/orion")
            put("title", "Orion Example has died")
            put("snippet", passage)
            put("publishedDate", "2025-07-24")
        }
        val first = report("apnews.com", "Orion Example died on July 24, 2025, according to his family.")
        val second = report("reuters.com", "Orion Example died on July 24, 2025, a spokesperson confirmed.")
        val today = java.time.LocalDate.of(2026, 1, 1)
        for (passage in listOf(
            "Orion Example has died, according to a statement from his family.",
            "Orion Example died on July 24, according to a statement from his family.",
            "Orion Example died on February 30, 2025, according to a statement from his family.",
            "Orion Example died on July 24, 2099, according to a statement from his family.",
            "Orion Example died on July 25, 2025, according to a statement from his family.",
            "Orion Example has died. Another Example died on July 24, 2025, according to his family."
        )) {
            assertNull(passage, AuthoritativeSearchEvidence.datedCachedStatus("Is Orion Example dead?", listOf(first, report("reuters.com", passage)), today))
        }
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus("Is Orion Example dead?", listOf(first, second, report("independent.example", "Orion Example died on July 25, 2025, the local newsroom reported.")), today))
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus("Is Orion Example dead?", listOf(first, second, report("independent.example", "Orion Example is alive. The earlier report was retracted.")), today))
    }

    @Test fun cachedDateCannotBePromotedFromHeadlinesPublicationDatesOrSyndication() {
        fun report(host: String, passage: String) = buildJsonObject {
            put("url", "https://$host/orion")
            put("title", "Orion Example has died")
            put("snippet", passage)
            put("publishedDate", "2025-07-24")
        }
        val first = report("apnews.com", "Orion Example died on July 24, 2025, according to his family.")
        val undated = report("reuters.com", "Orion Example has died, a spokesperson confirmed to the newsroom.")
        val today = java.time.LocalDate.of(2026, 1, 1)
        val query = "Is Orion Example dead?"
        val titled = JsonObject(undated + ("title" to JsonPrimitive("Orion Example died on July 24, 2025")))
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus(query, listOf(first, undated), today))
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus(query, listOf(first, titled), today))
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus(query, listOf(first, report("reuters.com", (first.getValue("snippet") as JsonPrimitive).content)), today))
        val syndicated = JsonObject(report("reuters.com", "Orion Example died on July 24, 2025, a spokesperson confirmed.") + ("syndicatedFrom" to first.getValue("url")))
        assertNull(AuthoritativeSearchEvidence.datedCachedStatus(query, listOf(first, syndicated), today))
    }

    @Test fun readerAndEngineAdmissionsRespectSeparateRestrictionsAtEveryLevel() {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val offline = requireNotNull(AdaptiveWebSearch.forEffort(effort, searchAllowed = false))
            val links = requireNotNull(AdaptiveWebSearch.forEffort(effort, searchAllowed = false, pagesAllowed = true))
            val titles = requireNotNull(AdaptiveWebSearch.forEffort(effort, pagesAllowed = false))
            assertFalse(offline.reserveSearch())
            assertFalse(offline.reservePage())
            assertFalse(links.reserveSearch())
            assertTrue(links.reservePage())
            assertTrue(titles.reserveSearch())
            assertFalse(titles.reservePage())
            assertEquals(0, titles.usedPages)
            assertEquals(0, links.usedSearches)
        }
    }

    @Test fun freshEffortPresetsSeparateTotalAcquisitionFromEachQuery() {
        val totals = listOf(3_000L, 6_000L, 20_000L, 30_000L, 60_000L, 120_000L, 180_000L)
        val queries = listOf(3_000L, 6_000L, 8_000L, 10_000L, 12_000L, 12_000L, 8_000L)
        IntelligenceEffort.orderedLevels.forEachIndexed { index, effort ->
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            assertEquals(totals[index], effort.budget.acquisitionMillis)
            assertEquals(queries[index], policy.timeoutMillis)
            assertEquals(totals[index], policy.remainingAcquisitionMillis(start = false))
            assertEquals(queries[index], policy.receipt().searchTimeoutMillis)
            assertEquals(totals[index], policy.receipt().acquisitionTimeoutMillis)
            assertEquals(effort.budget.searches, policy.dispatches)
            assertEquals(effort.budget.pages, policy.pages)
        }
    }

    @Test fun proAcquisitionOutlastsOneQueryButRetainsItsOriginalTotalDeadline() {
        var now = 0L
        val budget = IntelligenceEffort.PRO.budget
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, budget.searches, budget.pages, budget.results, budget.searchMillis, acquisitionTimeoutMillis = budget.acquisitionMillis, nanoTime = { now })
        assertEquals(120_000L, policy.remainingAcquisitionMillis())
        now = 13_000_000_000L
        assertEquals(12_000L, policy.timeoutMillis)
        assertEquals(107_000L, policy.remainingAcquisitionMillis())
        now = 120_000_000_000L
        assertEquals(0L, policy.remainingAcquisitionMillis())
        assertFalse(policy.reservePage())
    }

    @Test fun ultraUsesOneThreeMinuteAcquisitionClockWithoutDelayingEarlyEvidence() = runBlocking {
        var now = 0L
        val budget = IntelligenceEffort.ULTRA.budget
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, budget.searches, budget.pages, budget.results, budget.searchMillis, acquisitionTimeoutMillis = budget.acquisitionMillis, nanoTime = { now })
        now = 90_000_000_000L // Model preparation does not consume acquisition.
        assertEquals(180_000L, policy.remainingAcquisitionMillis(start = false))
        withContext(policy) {
            assertTrue(admitSearchTransport())
            now += 1_000_000_000L
            policy.firstUsefulSource()
            assertTrue(requireNotNull(policy.receipt().firstUsefulSourceMillis) < 180_000L)
            now += 60_000_000_000L
            assertEquals(119_000L, policy.remainingAcquisitionMillis())
            assertEquals(8_000L, policy.timeoutMillis)
            assertTrue(admitSearchTransport())
            assertTrue(policy.reservePage())
            now += 119_000_000_000L
            assertEquals(0L, policy.remainingAcquisitionMillis())
            assertFalse(admitSearchTransport())
            assertFalse(policy.reserveSearch())
            assertFalse(policy.reservePage())
        }
        assertEquals(2, policy.usedSearches)
        assertEquals(1, policy.usedPages)
        assertEquals(180_000L, policy.receipt().acquisitionTimeoutMillis)
    }

    @Test fun anExpiredAcquisitionWithdrawsNetworkToolsButKeepsTheAnswerAndEvidenceTools() {
        var now = 0L
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 32, 100, 100, 8_000, acquisitionTimeoutMillis = 180_000, nanoTime = { now })
        fun tool(name: String, vararg capabilities: AgentToolCapability) = object : AgentTool {
            override val definition = AgentToolDefinition(name, "fixture", buildJsonObject {}, capabilities = capabilities.toSet())
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Planning must not execute tools")
        }
        val tools = listOf(tool("search", AgentToolCapability.WEB_SEARCH), tool("read", AgentToolCapability.PAGE_READER), tool("saved_evidence"))
            .associateBy { it.definition.name }
        assertTrue(SearchAllowanceFinalization.spentTools(tools, policy).isEmpty())
        assertEquals(180_000L, policy.remainingAcquisitionMillis())
        now = 180_000_000_000L
        assertEquals(setOf("search", "read"), SearchAllowanceFinalization.spentTools(tools, policy))
        assertEquals(0, policy.usedSearches)
    }

    @Test fun anExpiredOwnerDeadlineCannotBeWidenedByTheProPreset() = runBlocking {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        withContext(policy + dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(0)) {
            assertFalse(admitSearchTransport())
        }
        assertEquals(0, policy.usedSearches)
        assertEquals(0, policy.receipt().physicalDispatches)
    }

    @Test fun acquisitionDeadlineStartsAfterPreparationAndNeverRenews() {
        var now = 0L
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 8, 4, 10, 1000, nanoTime = { now })
        now = 60_000_000_000L
        assertEquals(1000L, policy.remainingAcquisitionMillis(start = false))
        assertEquals(1000L, policy.remainingAcquisitionMillis())
        now += 700_000_000L
        assertEquals(300L, policy.remainingAcquisitionMillis())
        assertTrue(policy.reserveSearch())
        assertEquals(300L, policy.remainingAcquisitionMillis())
        now += 300_000_000L
        assertEquals(0L, policy.remainingAcquisitionMillis())
        assertFalse(policy.reservePage())
        now += 60_000_000_000L
        assertEquals(0L, policy.remainingAcquisitionMillis(start = false))
        assertEquals(1, policy.usedSearches)
        assertEquals(0, policy.usedPages)
    }

    @Test fun expiredAcquisitionCannotAdmitAnotherPhysicalSearch() = runBlocking {
        var now = 0L
        val policy = AdaptiveWebSearch(IntelligenceEffort.INSTANT, 2, 1, 3, 1000, nanoTime = { now })
        withContext(policy) {
            assertTrue(admitSearchTransport())
            now = 1_000_000_000L
            assertFalse(admitSearchTransport())
        }
        assertEquals(1, policy.usedSearches)
        assertEquals(1, policy.receipt().physicalDispatches)
    }

    @Test fun ultraReservationsShareTheOriginalThreeMinuteDeadline() {
        var now = 0L
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 30, 30, 40, 8_000L, acquisitionTimeoutMillis = 180_000L, nanoTime = { now })
        assertTrue(policy.reserveSearch())
        now = 179_999_000_000L
        assertTrue(policy.reservePage())
        assertTrue(policy.reserveSearch())
        now = 180_000_000_000L
        assertFalse(policy.reserveSearch())
        assertFalse(policy.reservePage())
        assertNull(ReservedSearchAttempt.reserve(policy))
        now += 30_000_000_000L
        assertEquals(0L, policy.remainingAcquisitionMillis())
        assertEquals(2, policy.usedSearches)
        assertEquals(1, policy.usedPages)
    }

    @Test fun exhaustedBindingsAreRemovedWithoutBorrowingCallsFromAnotherLane() {
        fun tool(name: String, vararg capabilities: AgentToolCapability, spent: Boolean = false) = object : AgentTool {
            override val definition = AgentToolDefinition(name, "fixture", buildJsonObject {}, capabilities = capabilities.toSet())
            override val ordinaryResultAllowanceSpent = spent
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Checking availability must not execute a tool")
        }
        val tools = listOf(
            tool("mcp", spent = true),
            tool("unrelated"),
            tool("engine", AgentToolCapability.WEB_SEARCH),
            tool("reader", AgentToolCapability.PAGE_READER),
            tool("both", AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)
        ).associateBy { it.definition.name }
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 1, 10, 1000)
        assertEquals(setOf("mcp"), SearchAllowanceFinalization.spentTools(tools, null))
        assertEquals(setOf("mcp"), SearchAllowanceFinalization.spentTools(tools, policy))
        assertTrue(policy.reserveSearch())
        assertEquals(setOf("mcp", "engine"), SearchAllowanceFinalization.spentTools(tools, policy))
        assertTrue(policy.reservePage())
        assertEquals(setOf("mcp", "engine", "reader", "both"), SearchAllowanceFinalization.spentTools(tools, policy))
        assertEquals(1, policy.usedSearches)
        assertEquals(1, policy.usedPages)
    }

    @Test fun exhaustedSearchFinalizesWithoutSpendingUnusedPageAllowance() {
        fun blocked(code: String) = dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.error("call", code, "Allowance reached")
        val search = blocked("SEARCH_EFFORT_EXHAUSTED")
        val page = blocked("PAGE_EFFORT_EXHAUSTED")
        assertTrue(SearchAllowanceFinalization.shouldFinalize(emptyList(), listOf(search)))
        assertFalse(SearchAllowanceFinalization.shouldFinalize(emptyList(), listOf(page)))
        assertFalse(SearchAllowanceFinalization.shouldFinalize(emptyList(), emptyList()))
        assertTrue(SearchAllowanceFinalization.shouldFinalize(listOf(search.errorCode), listOf(page)))
        assertTrue(SearchAllowanceFinalization.shouldFinalize(emptyList(), listOf(search, blocked("RETRIEVAL_PAGE_BUDGET_EXHAUSTED"))))
        assertFalse(SearchAllowanceFinalization.shouldFinalize(listOf(search.errorCode), listOf(page.copy(dispatched = true))))
        assertFalse(SearchAllowanceFinalization.shouldFinalize(listOf(search.errorCode), listOf(page, blocked("DNS_FAILED"))))
    }

    @Test fun onlyCompleteLocalSearchRefusalsPauseTheFacade() = runBlocking {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("engine", "Web search", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("No dispatch expected")
        }
        val engine = ResolvedAgentTool(tool, "fixture", "Fixture", "web_search", "engine", searchPreflight = { "cooldown" })
        val search = MultiEngineSearchTool(listOf(engine, engine.copy(connectionUid = "other")))
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 1, 10, 1000)
        val args = buildJsonObject { put("query", "fixture") }
        withContext(policy) {
            val blocked = search.execute("blocked", args)
            assertEquals("PROVIDER_COOLDOWN", blocked.errorCode)
            assertEquals(0, policy.usedSearches)
            assertTrue(SearchAllowanceFinalization.pauseAggregate(listOf(blocked)))
            val receipt = requireNotNull(blocked.executionReceipt)
            val measured = blocked.copy(executionReceipt = JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(false)) + ("dispatched" to JsonPrimitive(false))))
            assertTrue(SearchAllowanceFinalization.pauseAggregate(listOf(measured)))
            for ((key, value) in listOf(
                "callId" to JsonPrimitive("other"),
                "providerCount" to JsonPrimitive(5),
                "completedProviders" to JsonPrimitive(1),
                "returnedSources" to JsonPrimitive(1),
                "requires_reconciliation" to JsonPrimitive(true),
                "dispatched" to JsonPrimitive(true),
                "dispatchedAttemptCount" to JsonPrimitive(1)
            )) {
                val changed = blocked.copy(executionReceipt = JsonObject(receipt + (key to value)))
                assertFalse(SearchAllowanceFinalization.pauseAggregate(listOf(changed)))
            }
            assertFalse(SearchAllowanceFinalization.pauseAggregate(emptyList()))
            assertFalse(SearchAllowanceFinalization.pauseAggregate(listOf(blocked, blocked.copy(isError = false))))
            assertFalse(SearchAllowanceFinalization.pauseAggregate(listOf(blocked.copy(dispatched = true))))
            assertFalse(SearchAllowanceFinalization.pauseAggregate(listOf(blocked.copy(executionReceipt = null))))
            assertTrue(policy.reserveSearch())
            val spent = search.execute("spent", args)
            assertEquals("SEARCH_EFFORT_EXHAUSTED", spent.errorCode)
            assertTrue(SearchAllowanceFinalization.pauseAggregate(listOf(spent)))
            assertTrue(policy.reservePage())
        }
    }

    @Test fun aChallengePausesOnlyTheFullyBlockedSelection() = runBlocking {
        fun engine(name: String, blocked: Boolean): ResolvedAgentTool {
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition(
                    name,
                    "Web search",
                    buildJsonObject { put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) }) }
                )
                override suspend fun execute(callId: String, arguments: JsonObject) = if (blocked) {
                    AgentToolResult(callId, ToolResultContent.Text("Challenge"), true, errorCode = "CHALLENGE")
                } else {
                    AgentToolResult(callId, ToolResultContent.Text("Title: Captured source\nURL: https://example.org/x\nDescription: Evidence"), false)
                }
            }
            return ResolvedAgentTool(tool, name, name, "web_search", name)
        }
        val args = buildJsonObject { put("query", "fixture") }
        val challenged = engine("challenged", true)
        val blocked = MultiEngineSearchTool(listOf(challenged)).execute("challenge", args)
        assertTrue(blocked.dispatched)
        assertTrue(SearchAllowanceFinalization.pauseAggregate(listOf(blocked)))
        val partial = MultiEngineSearchTool(listOf(challenged, engine("healthy", false))).execute("mixed", args)
        assertFalse(partial.isError)
        assertFalse(SearchAllowanceFinalization.pauseAggregate(listOf(partial)))
    }

    @Test fun routingRespectsCooldownPreflightAndFreshRecovery() {
        val now = 100_000L
        fun observation(outcome: String, at: Long = now, retry: Long = 0L, status: Int? = null) =
            SearchServiceObservation("fixture", "", outcome, status, true, false, at, retry, "fixture")
        val history = SearchRoutingPolicy.Performance(500, now - 2_000, now + 5_000, 30, 0, 2)
        val challenge = observation("CHALLENGE", retry = now + 60_000)
        assertEquals("cooldown", SearchRoutingPolicy.blocked(null, false, challenge, history, now))
        assertEquals("authentication_failed", SearchRoutingPolicy.blocked(null, false, observation("AUTH_REQUIRED", retry = now + 1), null, now))
        assertEquals("denied", SearchRoutingPolicy.blocked("denied", true, observation("SUCCESS"), history, now))
        assertEquals("cooldown", SearchRoutingPolicy.blocked(null, true, challenge, history, now))
        val recovered = observation("SUCCESS")
        assertNull(SearchRoutingPolicy.blocked(null, true, recovered, history, now))
        assertEquals(Long.MAX_VALUE, SearchRoutingPolicy.rank("cooldown", history, challenge, 50, true, now))
        val coldRank = SearchRoutingPolicy.rank(null, null, null, 50, true, now)
        assertTrue(SearchRoutingPolicy.rank(null, null, recovered, 50, true, now) < coldRank)
        assertEquals(coldRank, SearchRoutingPolicy.rank(null, null, observation("SUCCESS", now - 300_001), 50, true, now))
        assertNull(SearchRoutingPolicy.blocked(null, false, challenge, history, now + 60_000))
        assertNull(SearchRoutingPolicy.recent(history, now + 300_001))
    }

    @Test fun simultaneousAttemptsAcrossAllLevelsObeyTheRunCeilings() = runBlocking {
        // Physical ceilings include the bounded fallback after an unreadable source.
        val limits = listOf(4 to 2, 4 to 4, 6 to 5, 12 to 12, 32 to 100, 32 to 100)
        assertEquals(limits.size, IntelligenceEffort.entries.take(6).size)
        for ((effort, expected) in IntelligenceEffort.entries.take(6).zip(limits)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val results = (1..160).map {
                async(Dispatchers.Default + policy) { admitSearchTransport() to policy.reservePage() }
            }.awaitAll()
            assertEquals(expected.first, results.count { it.first })
            assertEquals(expected.second, results.count { it.second })
            assertEquals(expected, policy.usedSearches to policy.usedPages)
        }
    }

    @Test fun aggregateAndNativeTransportShareOneReservationAndChargeEveryRetry() = runBlocking {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val reservation = requireNotNull(ReservedSearchAttempt.reserve(policy))
        withContext(policy + reservation) {
            assertTrue(admitSearchTransport())
            assertEquals(1, policy.usedSearches)
            repeat(policy.dispatches - 1) { assertTrue(admitSearchTransport()) }
            assertFalse(admitSearchTransport())
        }
        assertEquals(policy.dispatches, policy.usedSearches)
        val offline = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, searchAllowed = false))
        withContext(offline) {
            assertFalse(admitSearchTransport())
            assertFalse(offline.reservePage())
        }
        assertEquals(0, offline.usedSearches)
    }

    @Test fun reservationCannotBypassOfflinePolicyOrBorrowAnotherRunsAllowance() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val owner = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val reservation = requireNotNull(ReservedSearchAttempt.reserve(owner))
            val offline = requireNotNull(AdaptiveWebSearch.forEffort(effort, searchAllowed = false))
            assertNull(ReservedSearchAttempt.reserve(offline))
            withContext(offline + reservation) {
                assertFalse(admitSearchTransport())
            }
            assertEquals(0, offline.usedSearches)
            withContext(reservation) {
                assertFalse(admitSearchTransport())
            }
            val other = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            withContext(other + reservation) {
                repeat(other.dispatches) { assertTrue(admitSearchTransport()) }
                assertFalse(admitSearchTransport())
            }
            assertEquals(other.dispatches, other.usedSearches)
            assertNull(ReservedSearchAttempt.reserve(other))
            withContext(owner + reservation) {
                assertTrue(admitSearchTransport())
                assertEquals(1, owner.usedSearches)
                repeat(owner.dispatches - 1) { assertTrue(admitSearchTransport()) }
                assertFalse(admitSearchTransport())
            }
            assertEquals(owner.dispatches, owner.usedSearches)
        }
    }

    @Test fun intermediateEffortBudgetsIncreaseWithoutExceedingPro() {
        val budgets = IntelligenceEffort.entries.take(6).map { it.budget }
        for ((lower, higher) in budgets.zipWithNext()) {
            assertTrue(lower.searches <= higher.searches)
            assertTrue(lower.pages <= higher.pages)
            assertTrue(lower.results <= higher.results)
            assertTrue(lower.output <= higher.output)
            assertTrue(lower.context <= higher.context)
            assertTrue(lower.parallelism <= higher.parallelism)
        }
        val task = "Compare scientific evidence about ceramic turbine manufacturing and explain the history"
        for (effort in IntelligenceEffort.entries.take(6)) {
            fun lookup(question: String) = SearchEvidenceContract.resolve(question, AdaptiveWebSearch.forEffort(effort), emptyList()).discoveryDirections
            // A person or event has background worth finding from High up. A live reading does not.
            assertEquals(effort.title, effort.rank > IntelligenceEffort.FAST.rank, lookup("Is Orion Example dead?").isNotEmpty())
            assertTrue(effort.title, lookup("Current weather in Toronto?").isEmpty())
            for (limit in listOf("In one sentence, is Orion Example dead?", "Is Orion Example dead? Just yes or no.", "Is Orion Example dead? Keep it brief.")) {
                assertFalse("${effort.title} $limit", AuthoritativeSearchEvidence.contextual(effort, limit))
            }
        }
        fun directions(effort: IntelligenceEffort) =
            SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort), emptyList()).discoveryDirections.size
        assertEquals(0, directions(IntelligenceEffort.FAST))
        assertEquals(1, directions(IntelligenceEffort.BALANCED))
        assertEquals(3, directions(IntelligenceEffort.DEEP))
        assertTrue(directions(IntelligenceEffort.PRO) > directions(IntelligenceEffort.DEEP))
    }

    @Test fun workingWindowsAndOutputCeilingsScaleAndRespectHardLimits() {
        val levels = IntelligenceEffort.entries.take(6)
        assertEquals(listOf(8, 12, 20, 40, 100, 100), levels.map { it.budget.results })
        assertEquals(listOf(3, 5, 16, 32, 256, 256), levels.map { it.ordinaryToolCalls })
        assertEquals(listOf(4096, 8192, 16384, 32768, 65536, 65536), levels.map { it.budget.context })
        assertTrue(levels.all { it.budget.generation(1048576, 0, 64).first == 1048576 })
        assertEquals(listOf(1024, 2048, 4096, 8192, 16384, 16384), levels.map { it.budget.generation(1048576, 0, 64).second })
        for (level in levels) {
            val budget = level.budget
            assertEquals(2048 to 500, budget.generation(2048, 500, 100, detailed = true))
            assertEquals(budget.output / 2, budget.generation(1048576, 0, 60, concise = true).second)
            assertTrue(budget.generation(1048576, 0, 80_000).first > 80_000)
        }
    }

    @Test fun budgetAndWireEvidenceStayDistinctUntilTheProviderAcknowledgesEffort() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val start = policy.receipt()
        policy.accepted(32768, 8192, 12)
        policy.configured(4096, null, null)
        assertNull(policy.receipt().providerRequestEffort)
        policy.observedControl(IntelligenceEffort.PRO, true)
        val actual = policy.receipt()
        assertEquals(IntelligenceEffort.PRO, actual.providerRequestEffort)
        assertNull(start.acceptedOutput)
        assertEquals(16384, start.outputTarget)
        assertEquals(8192, actual.acceptedOutput)
        assertEquals(4096, actual.serializedOutput)
        assertEquals(12, actual.generalToolLimit)
        assertEquals(true, actual.reasoningControlSent)
        assertNull(actual.acknowledgedReasoning)
        policy.acknowledged("untrusted text")
        assertNull(policy.receipt().acknowledgedReasoning)
        policy.acknowledged("high")
        assertEquals("high", policy.receipt().acknowledgedReasoning)
        policy.configured(null, null, null)
        assertNull(policy.receipt().acknowledgedReasoning)
    }

    @Test fun unknownAndClaimedAttemptsCannotReturnTheirPermits() = runBlocking {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val first = requireNotNull(ReservedSearchAttempt.reserve(policy))
        first.finish(null)
        first.finish(false)
        val second = requireNotNull(ReservedSearchAttempt.reserve(policy))
        withContext(policy + second) { assertTrue(admitSearchTransport()) }
        second.finish(false)
        repeat(policy.dispatches - 2) { requireNotNull(ReservedSearchAttempt.reserve(policy)) }
        assertNull(ReservedSearchAttempt.reserve(policy))
        assertEquals(1, policy.receipt().dispatchUnknown)
        assertEquals(1, policy.receipt().physicalDispatches)
    }

    private fun source(host: String, title: String = "Hulk Hogan dies at 71", snippet: String = "Hulk Hogan has died at age 71, according to his family."): JsonObject =
        buildJsonObject {
            put("url", "https://$host/story")
            put("title", title)
            put("snippet", snippet)
        }

    @Test fun subjectSpecificOfficialSourceIsRankedAheadOfSyndicatedStories() {
        val task = "Is Hulk Hogan dead?"
        val official = source("www.wwe.com")
        val wire = source("apnews.com")
        val impostor = source("wwe.com.example.org")
        assertEquals(listOf(official, wire, impostor), AuthoritativeSearchEvidence.prioritize(task, listOf(wire, impostor, official)))
        assertEquals(setOf("wwe.com", "apnews.com"), AuthoritativeSearchEvidence.discoveredDomains(task, listOf(official, wire, impostor)))
        assertFalse("wwe.com" in AuthoritativeSearchEvidence.preferredDomains("Is Orion Example dead?"))
        assertTrue("asus.com" in AuthoritativeSearchEvidence.preferredDomains("ROG Phone specifications"))
    }

    @Test fun didDieQuestionsUseTheFocusedLifeStatusPolicy() {
        val query = "Did Ada Example die?"
        val evidence = source("apnews.com", "Ada Example died at 71", "Ada Example died at age 71, according to her family.")

        assertTrue(AuthoritativeSearchEvidence.focusedLookup(query))
        assertTrue("apnews.com" in AuthoritativeSearchEvidence.preferredDomains(query))
        assertEquals(300_000L, AuthoritativeSearchEvidence.freshnessMillis(query))
        assertTrue(AuthoritativeSearchEvidence.sufficient(query, listOf(evidence)))
    }

    @Test fun anOfficialLandingPageMustContainTheRequestedObservation() {
        fun sufficient(query: String, domain: String, snippet: String) = AuthoritativeSearchEvidence.sufficient(query, listOf(source(domain, query, snippet)))
        assertFalse(sufficient("Current weather in Toronto", "weather.gc.ca", "Visit this page for the current weather in Toronto and local alerts."))
        assertTrue(sufficient("Current weather in Toronto", "weather.gc.ca", "The current weather in Toronto is cloudy with a temperature of 4°C."))
        assertFalse(sufficient("Current weather in Toronto", "weather.gc.ca", "Current weather in Toronto. Tomorrow's forecast is 4°C."))
        assertFalse(sufficient("Current weather in Toronto", "weather.gc.ca", "The current weather in Ottawa is 4°C."))
        assertFalse(sufficient("Current weather in Toronto", "example.com", "The current weather in Toronto is 4°C."))
        assertFalse(sufficient("Latest NHL score", "nhl.com", "Explore the latest NHL score and game coverage here."))
        assertTrue(sufficient("Latest NHL score", "nhl.com", "The latest NHL score is 3–2 in the third period of today's game."))
        assertFalse(sufficient("Current iPhone price", "apple.com", "View the current iPhone price and the available storage options."))
        assertTrue(sufficient("Current iPhone price", "apple.com", "The current iPhone price for this model in Canada is CAD 999."))
    }

    @Test fun contradictoryStatusInSnippetsPreventsEarlyEvidenceSufficiency() {
        val task = "Is Hulk Hogan dead?"
        val official = source("wwe.com")
        val contradiction = source("apnews.com", "A statement from the family", "Hulk Hogan is still alive, according to a statement from his family.")
        val internalContradiction = source("wwe.com", snippet = "Hulk Hogan is still alive, according to a statement from his family.")
        val unrelated = source("apnews.com", "Another wrestler", "Another wrestler is still alive, according to a statement from his family.")
        assertTrue(AuthoritativeSearchEvidence.sufficient(task, listOf(official)))
        for (sources in listOf(listOf(official, contradiction), listOf(contradiction, official), listOf(internalContradiction))) {
            assertTrue(AuthoritativeSearchEvidence.conflicts(task, sources))
            assertFalse(AuthoritativeSearchEvidence.sufficient(task, sources))
            assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, sources))
        }
        assertFalse(AuthoritativeSearchEvidence.conflicts(task, listOf(official, unrelated)))
        assertTrue(AuthoritativeSearchEvidence.sufficient(task, listOf(official, unrelated)))
    }

    @Test fun cachedAnswerRejectsSubjectContradictionEvenFromNonPreferredPublisher() {
        val task = "Is Orion Example dead?"
        val wire = source("reuters.com", "Orion Example dies at 71", "Orion Example has died at age 71, according to his family.")
        val second = source("apnews.com", "Orion Example dies at 71", "Orion Example has died at age 71, according to his family.")
        val contrary = source("example.org", "Family statement", "Orion Example is still alive, according to a statement from his family.")
        val unrelated = source("example.org", "Different subject", "Another person is still alive, according to a statement from his family.")
        val verified = listOf(wire, second)
        assertTrue(requireNotNull(AuthoritativeSearchEvidence.corroboratedStatus(task, verified)).startsWith("Yes."))
        for (sources in listOf(verified + contrary, listOf(contrary) + verified)) {
            assertTrue(AuthoritativeSearchEvidence.conflicts(task, sources))
            assertFalse(AuthoritativeSearchEvidence.sufficient(task, sources))
            assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, sources))
            assertNull(AuthoritativeSearchEvidence.corroboratedStatus("Is Orion Example alive?", sources))
        }
        assertTrue(requireNotNull(AuthoritativeSearchEvidence.corroboratedStatus(task, verified + unrelated)).startsWith("Yes."))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(wire, unrelated)))
    }

    @Test fun mixedStatusClaimsInOnePassageCannotEstablishEarlySufficiency() {
        val task = "Is Orion Example dead?"
        val mixed = listOf(
            "Orion Example has died, but another report says Orion Example is still alive.",
            "Orion Example is still alive, despite a report that Orion Example has died."
        )
        val wire = source("reuters.com", "Orion Example dies at 71", "Orion Example has died according to his family.")
        val second = source("apnews.com", "Orion Example dies at 71", "Orion Example has died according to his family.")
        for (snippet in mixed) {
            val single = listOf(source("reuters.com", "Family statement", snippet))
            assertTrue(AuthoritativeSearchEvidence.conflicts(task, single))
            assertFalse(AuthoritativeSearchEvidence.sufficient(task, single))
            val retained = listOf(wire, second, source("example.org", "Family statement", snippet))
            assertTrue(AuthoritativeSearchEvidence.conflicts(task, retained))
            assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, retained))
        }
        val correction = source("reuters.com", "Family statement", "The reported death of Orion Example was a hoax. Orion Example is still alive.")
        assertFalse(AuthoritativeSearchEvidence.conflicts(task, listOf(correction)))
        assertTrue(AuthoritativeSearchEvidence.sufficient(task, listOf(wire)))
    }

    @Test fun cachedAnswerNeedsDistinctReportingAndRejectsConflictingStatus() {
        val task = "Is Hulk Hogan dead?"
        val official = source("wwe.com")
        val wire = source("reuters.com")
        assertTrue(requireNotNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(official, wire))).startsWith("Yes. Hulk Hogan has died."))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(official, official)))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus(task, listOf(official, wire, source("apnews.com", "Hulk Hogan is alive"))))
        assertNull(AuthoritativeSearchEvidence.corroboratedStatus("Is someone else dead?", listOf(official, wire)))
        assertTrue(AuthoritativeSearchEvidence.freshnessMillis("Current prices") < AuthoritativeSearchEvidence.freshnessMillis(task))
    }

    @Test fun historicalOrFragmentedStatusDoesNotJustifyCurrentEarlyCompletion() {
        val query = "Is Orion Example alive?"
        val ambiguous = listOf(
            source("reuters.com", "Family history", "Orion Example was alive in 1980, according to a historical account."),
            source("reuters.com", "Historical account", "Orion Example was dead in the fictional narrative described in this account."),
            source("reuters.com", "Family statement", "The death of Orion Example was mentioned in a discussion of possible scenarios."),
            source("reuters.com", "Orion Example", "Is still alive, according to the statement released by the family."),
            source("reuters.com", "Family statement", "Whether Orion Example has died is a question that the family has not answered.")
        )
        for (item in ambiguous) {
            assertFalse(AuthoritativeSearchEvidence.sufficient(query, listOf(item)))
            assertFalse(AuthoritativeSearchEvidence.sufficient("Is Orion Example dead?", listOf(item)))
        }
        val current = source("reuters.com", "Family statement", "Orion Example is still alive, according to a statement from the family.")
        val death = source("reuters.com", "Orion Example dies at 71", "Orion Example has died according to his family.")
        assertTrue(AuthoritativeSearchEvidence.sufficient(query, listOf(current)))
        assertTrue(AuthoritativeSearchEvidence.sufficient(query, listOf(death)))
        assertTrue(AuthoritativeSearchEvidence.sufficient("Was Orion Example alive?", listOf(ambiguous.first())))
    }

    @Test fun retainedDenialsAndRetractionsPreventEarlyStatusCompletion() {
        val query = "Is Orion Example dead?"
        val wire = source("reuters.com", "Orion Example dies at 71", "Orion Example has died according to his family.")
        val second = source("apnews.com", "Orion Example dies at 71", "Orion Example has died according to his family.")
        val disputed = listOf(
            "The family denies reports about Orion Example.",
            "An earlier claim about Orion Example was retracted by its publisher.",
            "The report about Orion Example is not yet confirmed.",
            "The reported status of Orion Example is disputed by the family.",
            "The claim that Orion Example has died is not true."
        )
        val verified = listOf(wire, second)
        for (snippet in disputed) {
            val contrary = source("example.org", "Family statement", snippet)
            for (retained in listOf(verified + contrary, listOf(contrary) + verified)) {
                assertTrue(AuthoritativeSearchEvidence.conflicts(query, retained))
                assertFalse(AuthoritativeSearchEvidence.sufficient(query, retained))
                assertNull(AuthoritativeSearchEvidence.corroboratedStatus(query, retained))
                assertNull(AuthoritativeSearchEvidence.corroboratedStatus("Is Orion Example alive?", retained))
            }
        }
        val denial = source("reuters.com", "Family statement", "The claim that Orion Example has died is not true.")
        assertFalse(AuthoritativeSearchEvidence.sufficient(query, listOf(denial)))
        val unrelated = source("example.org", "Different subject", "The family denies reports about another person.")
        assertTrue(AuthoritativeSearchEvidence.sufficient(query, verified + unrelated))
        assertTrue(requireNotNull(AuthoritativeSearchEvidence.corroboratedStatus(query, verified + unrelated)).startsWith("Yes."))
    }

    @Test fun aReaderRefusedForTheSharedPageAllowanceIsWithdrawnButOtherFailuresAreNot() {
        fun tool(name: String, vararg capabilities: AgentToolCapability) = object : AgentTool {
            override val definition = AgentToolDefinition(name, "fixture", buildJsonObject {}, capabilities = capabilities.toSet())
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Checking availability must not execute a tool")
        }
        fun failed(code: String) = dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.error("call", code, "Refused")
        val tools = listOf(
            tool("reader", AgentToolCapability.PAGE_READER),
            tool("both", AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER),
            tool("unrelated")
        ).associateBy { it.definition.name }
        for (code in listOf("RETRIEVAL_PAGE_BUDGET_EXHAUSTED", "PAGE_EFFORT_EXHAUSTED")) {
            assertEquals(setOf("reader"), SearchAllowanceFinalization.refusedReaders(tools.keys.map { it to failed(code) } + ("missing" to failed(code)), tools))
        }
        assertEquals(emptySet<String>(), SearchAllowanceFinalization.refusedReaders(listOf("reader" to failed("DNS_FAILED"), "reader" to failed("RETRIEVAL_PAGE_BUDGET_EXHAUSTED").copy(dispatched = true)), tools))
        assertEquals(emptySet<String>(), SearchAllowanceFinalization.refusedReaders(listOf("reader" to AgentToolResult("call", ToolResultContent.Text("page"), false)), tools))
    }

    @Test fun parallelTopicCooldownDoesNotEraseHealthySiblingObservations() {
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 8, 4, 10, 1000)
        val deadline = System.currentTimeMillis() + 60_000
        val blocked = AgentToolResult(
            "blocked",
            ToolResultContent.Text("Cooling down"),
            true,
            errorCode = "PROVIDER_COOLDOWN",
            dispatched = false,
            executionReceipt = buildJsonObject {
                put("schema", "gptmobile.search-operation.v1")
                put("callId", "blocked")
                put("provider", "selected_search_engines")
                put("phase", "SEARCH_AGGREGATION")
                put("state", "PRECHECK_REJECTED")
                put("errorCode", "PROVIDER_COOLDOWN")
                put("providerCount", 1)
                put("attemptCount", 1)
                put("budgetRejectedAttemptCount", 0)
                put("completedProviders", 0)
                put("dispatchedAttemptCount", 0)
                put("returnedSources", 0)
                put("cooldownUntil", deadline)
            }
        )
        val healthy = AgentToolResult("healthy", ToolResultContent.Text("Evidence"), false, dispatched = true)
        fun payload(outcome: String, dispatched: Boolean) = buildJsonObject {
            put(
                "engines",
                kotlinx.serialization.json.JsonArray(
                    listOf(
                        buildJsonObject {
                            put("outcome", outcome)
                            put("dispatched", dispatched)
                        }
                    )
                )
            )
        }
        val blockedPayload = payload("cooldown", false)
        val healthyPayload = payload("success", true)
        assertTrue(SearchAllowanceFinalization.pauseAggregate(listOf(blocked)))
        policy.observedSearchWave(listOf(healthy to healthyPayload, blocked to blockedPayload))
        assertFalse(policy.searchCoolingDown)
        assertEquals(2, policy.receipt().sourceHealth.size)
        assertEquals(deadline, policy.receipt().sourceHealth.last().cooldownUntilMillis)
        policy.observedSearchWave(listOf(blocked to blockedPayload, healthy to healthyPayload))
        assertFalse(policy.searchCoolingDown)
        assertEquals(2, policy.receipt().sourceHealth.size)
        val withoutExpiry = blocked.copy(
            executionReceipt = kotlinx.serialization.json.JsonObject(requireNotNull(blocked.executionReceipt) - "cooldownUntil")
        )
        policy.observedSearch(withoutExpiry, blockedPayload)
        assertTrue(policy.searchCoolingDown)
        policy.observedSearch(healthy, healthyPayload)
        assertFalse(policy.searchCoolingDown)
        policy.observedSearch(blocked, blockedPayload)
        assertTrue(policy.searchCoolingDown)
        policy.observedSearch(healthy, healthyPayload)
        assertFalse(policy.searchCoolingDown)
    }
}
