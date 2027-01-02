package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.withRunContext
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiEngineSearchToolTest {
    @Test fun seededResearchNeverReceivesAQueryOnlySearchOrMasksAChallenge() = runBlocking {
        var queries = 0
        val dispatched = mutableListOf<JsonObject>()
        val controller = engine("crawler") { id, args ->
            dispatched += args
            AgentToolResult(id, ToolResultContent.Text("Explicit research job"), false)
        }
        val job = dev.chungjungsoo.gptmobile.data.crawl.WebIntelligenceTool("web_research", controller.tool)
        val research = ResolvedAgentTool(job, null, "Web Intelligence", "web_research", "web_research")
        val source = readEngine("native") { id ->
            queries++
            AgentToolResult(id, ToolResultContent.Text("Challenge"), true, errorCode = "CHALLENGE", dispatched = true)
        }
        val tools = aggregateWebSearch(listOf(source, research))
        val search = tools.single { it.realToolName == "web_search" }
        val args = buildJsonObject {
            put("query", "reported timeline")
            put("excludeDomains", JsonArray(listOf(JsonPrimitive("example.org"))))
        }
        val result = search.tool.execute("search", args)
        assertEquals(1, queries)
        assertTrue(dispatched.isEmpty())
        assertEquals("CHALLENGE", result.errorCode)
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("attemptCount"))
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("dispatchedAttemptCount"))
        assertEquals(listOf("challenge"), outcomes(result))

        // Explicit jobs still reach their normal permission and Gateway checks.
        val retained = tools.single { it.realToolName == "web_research" }
        val seeds = JsonArray(listOf(JsonPrimitive("https://example.com/report")))
        retained.tool.execute("seeded", buildJsonObject { put("seeds", seeds) })
        retained.tool.execute("resume", buildJsonObject { put("jobId", "job") })
        assertEquals(seeds, dispatched.first()["seeds"])
        assertEquals(listOf(JsonPrimitive("start"), JsonPrimitive("resume")), dispatched.map { it["action"] })
        assertTrue(engine("native", "web_research") { _, _ -> error("Classification only") }.isWebSearchEngine())
    }

    @Test fun effortPreflightCountsRefusedEnginesWithoutInventingDispatchOrCallDebt() = runBlocking {
        val search = MultiEngineSearchTool(
            listOf("a", "b").map { name -> engine(name) { _, _ -> error("An exhausted search cannot dispatch") } }
        )
        for (level in listOf(IntelligenceEffort.INSTANT, IntelligenceEffort.PRO)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            repeat(policy.dispatches) { assertTrue(policy.reserveSearch()) }
            val result = withContext(policy) {
                search.execute("spent", buildJsonObject { put("query", "device design alternatives") })
            }
            assertEquals("SEARCH_EFFORT_EXHAUSTED", result.errorCode)
            assertFalse(result.dispatched)
            assertFalse(result.toolCallBudgetExhausted)
            assertFalse(result.outputBudgetExhausted)
            val receipt = requireNotNull(result.executionReceipt)
            assertEquals(JsonPrimitive(2), receipt["attemptCount"])
            assertEquals(JsonPrimitive(2), receipt["budgetRejectedAttemptCount"])
            assertEquals(JsonPrimitive(0), receipt["dispatchedAttemptCount"])
            assertEquals(policy.dispatches, policy.usedSearches)
            assertEquals(0, policy.usedPages)
        }
    }

    private val orionReport = "Title: Orion Example has died\nURL: https://apnews.com/article/orion\nDescription: AP reports that Orion Example has died at age 71."

    private fun readEngine(name: String, action: suspend (String) -> AgentToolResult) =
        engine(name) { id, _ -> action(id) }.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY)

    private fun outcomes(result: AgentToolResult) = (result.content as ToolResultContent.Json).value.jsonObject.getValue("engines").jsonArray
        .map { it.jsonObject.getValue("outcome").jsonPrimitive.content }

    @Test fun instantBackupAnswersWhileASlowProviderIsStoppedAndStillCounted() = runBlocking {
        var released = false
        val startedBeforeRelease = mutableListOf<Boolean>()
        val slow = readEngine("overlap-slow") {
            try {
                awaitCancellation()
            } finally {
                released = true
            }
        }
        val backup = readEngine("overlap-fast") { id ->
            startedBeforeRelease += !released
            AgentToolResult(id, ToolResultContent.Text(orionReport), false)
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val tool = MultiEngineSearchTool(listOf(slow, backup))
        val result = withContext(policy) { tool.execute("overlap", buildJsonObject { put("query", "Is Orion Example dead?") }) }
        assertFalse(result.isError)
        assertTrue(released)
        assertEquals("The backup must not wait for the slow read to stop", listOf(true), startedBeforeRelease)
        assertEquals(listOf("superseded", "success"), outcomes(result))
        // Both searches may be billed, so both spend the allowance and are reported as sent.
        assertEquals(2, policy.usedSearches)
        assertEquals(JsonPrimitive(2), result.executionReceipt?.get("dispatchedAttemptCount"))
        assertEquals(null, result.executionReceipt?.get("requires_reconciliation"))
        assertEquals(1, policy.enginePermits.availablePermits)
        assertEquals(1, policy.backupPermits.availablePermits)

        // The next question starts with the provider that answered.
        val next = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        withContext(next) { tool.execute("overlap-next", buildJsonObject { put("query", "Has Orion Example died?") }) }
        assertEquals(1, next.usedSearches)
    }

    @Test fun promptInstantProviderNeverStartsABackup() = runBlocking {
        var backups = 0
        val prompt = readEngine("overlap-prompt") { id ->
            kotlinx.coroutines.delay(100)
            AgentToolResult(id, ToolResultContent.Text(orionReport), false)
        }
        val backup = readEngine("overlap-idle") { id ->
            backups++
            AgentToolResult(id, ToolResultContent.Text(orionReport), false)
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        withContext(policy) { MultiEngineSearchTool(listOf(prompt, backup)).execute("prompt", buildJsonObject { put("query", "Is Orion Example dead?") }) }
        assertEquals(0, backups)
        assertEquals(1, policy.usedSearches)
    }

    @Test fun failedBackupLetsTheSlowInstantProviderFinish() = runBlocking {
        val slow = readEngine("overlap-late") { id ->
            kotlinx.coroutines.delay(1_100)
            AgentToolResult(id, ToolResultContent.Text(orionReport), false)
        }
        val broken = readEngine("overlap-broken") { id ->
            AgentToolResult(id, ToolResultContent.Text("Service unavailable"), true, errorCode = "UNAVAILABLE", dispatched = true)
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val result = withContext(policy) { MultiEngineSearchTool(listOf(slow, broken)).execute("late", buildJsonObject { put("query", "Is Orion Example dead?") }) }
        assertFalse(result.isError)
        assertEquals(listOf("success", "unavailable"), outcomes(result))
        assertEquals(2, policy.usedSearches)
    }

    @Test fun instantReachesAWorkingFourthEngineAfterThreeFailures() = runBlocking {
        val started = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val broken = (1..3).map { index ->
            readEngine("fourth-broken-$index") { id ->
                started += "broken-$index"
                val code = if (index == 2) "AUTH_REQUIRED" else "UNAVAILABLE"
                AgentToolResult(id, ToolResultContent.Text("Service unavailable"), true, errorCode = code, dispatched = true)
            }
        }
        val working = readEngine("fourth-working") { id ->
            started += "working"
            AgentToolResult(id, ToolResultContent.Text(orionReport), false)
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val result = withContext(policy) { MultiEngineSearchTool(broken + working).execute("fourth", buildJsonObject { put("query", "Is Orion Example dead?") }) }
        assertTrue("working" in started)
        assertFalse(result.isError)
        assertEquals(4, policy.usedSearches)
    }

    @Test fun everyWorkingEngineContributesFromHighUp() = runBlocking {
        for (level in listOf(IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.PRO)) {
            val asked = java.util.concurrent.ConcurrentLinkedQueue<Int>()
            val engines = (1..3).map { index ->
                readEngine("context-$level-$index") { id ->
                    asked += index
                    AgentToolResult(id, ToolResultContent.Text(orionReport.replace("/orion", "/orion-$index")), false)
                }
            }
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                MultiEngineSearchTool(engines).execute("context-$level", buildJsonObject { put("query", "Is Orion Example dead?") })
            }
            assertEquals(level.title, if (level == IntelligenceEffort.FAST) 1 else 3, asked.distinct().size)
        }
    }

    @Test fun onlyInstantReadsOverlapABackup() = runBlocking {
        for (level in listOf(IntelligenceEffort.INSTANT, IntelligenceEffort.FAST)) {
            val running = java.util.concurrent.atomic.AtomicInteger()
            var overlapped = false
            val engines = listOf("serial-one", "serial-two").map { name ->
                val read = readEngine("$name-$level") { id ->
                    if (running.incrementAndGet() > 1) overlapped = true
                    kotlinx.coroutines.delay(1_000)
                    running.decrementAndGet()
                    AgentToolResult(id, ToolResultContent.Text(orionReport), false)
                }
                // An engine without a proven read-only contract never overlaps, even on Instant.
                if (level == IntelligenceEffort.INSTANT) read.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN) else read
            }
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                MultiEngineSearchTool(engines).execute("serial-$level", buildJsonObject { put("query", "Is Orion Example dead?") })
            }
            assertFalse(level.title, overlapped)
        }
    }

    @Test fun onlyBoundTransientServerReadsGetOneRetryWithOriginalFiltersAndBudget() = runBlocking {
        val readOnly = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY
        for (status in listOf(503, 403, 429, 502, 504, 501)) {
            val seen = mutableListOf<JsonObject>()
            val engine = engine("transient-status-$status") { id, arguments ->
                seen += arguments
                val code = if (status == 504) "UNAVAILABLE" else "SOURCE_SERVER_ERROR"
                val receipt = searchOperationReceipt(if (status == 502) "foreign" else id, "test", "PROVIDER_RESPONSE", true, true, code, status, effect = readOnly)
                if (seen.size == 1 || status == 504) {
                    AgentToolResult(id, ToolResultContent.Text("Temporary failure"), true, errorCode = code, dispatched = true, executionReceipt = receipt)
                } else {
                    AgentToolResult(id, ToolResultContent.Text("Title: Research\nURL: https://example.org/report\nDescription: Evidence on battery materials"), false)
                }
            }.copy(operationEffect = readOnly)
            val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 3, 1, 5, 6000)
            val result = withContext(policy) {
                MultiEngineSearchTool(listOf(engine)).execute(
                    "retry-$status",
                    buildJsonObject {
                        put("query", "battery materials research")
                        put("excludeDomains", JsonArray(listOf(JsonPrimitive("excluded.org"))))
                    }
                )
            }
            val expected = if (status == 503 || status == 504) 2 else 1
            assertEquals("HTTP $status", expected, seen.size)
            assertEquals(expected, policy.usedSearches)
            assertEquals(1, seen.distinct().size)
            assertEquals(status != 503, result.isError)
            assertEquals(JsonPrimitive(expected), result.executionReceipt?.get("dispatchedAttemptCount"))
        }
    }

    @Test fun focusedTransientReadCanRecoverWithinTheOriginalAllowance() = runBlocking {
        var calls = 0
        val reader = engine("focused-recovery") { id, _ ->
            if (++calls == 1) {
                AgentToolResult(id, ToolResultContent.Text("Temporary DNS failure"), true, errorCode = "DNS_FAILED", dispatched = false)
            } else {
                AgentToolResult(id, ToolResultContent.Text("Title: Orion Example has died\nURL: https://apnews.com/article/orion\nDescription: AP reports that Orion Example has died at age 71."), false)
            }
        }.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY)
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val result = withContext(policy) {
            MultiEngineSearchTool(listOf(reader)).execute("focused-retry", buildJsonObject { put("query", "Is Orion Example dead?") })
        }
        assertFalse(result.isError)
        assertEquals(2, calls)
        assertEquals(1, policy.usedSearches)
        assertEquals(JsonPrimitive(2), result.executionReceipt?.get("attemptCount"))
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("dispatchedAttemptCount"))
    }

    @Test fun aggregateRetainsReadApprovalOnlyForEveryApprovedChildAndEnrichment() {
        fun reader(name: String, approved: Boolean) = engine(name) { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("unused"), false)
        }.copy(shareableReadOnly = approved, operationEffect = if (approved) dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY else dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN)
        val approved = listOf(reader("approved-a", true), reader("approved-b", true))
        fun replayable(tool: AgentTool): Boolean = dev.chungjungsoo.gptmobile.data.agent.ToolReplaySafety.isReplayableRead(
            tool.definition.name,
            buildJsonObject { put("query", "sample") },
            tool
        )
        val firstAggregation = aggregateWebSearch(approved)
        assertTrue(replayable(firstAggregation.single().tool))
        assertFalse(firstAggregation.single().shareableReadOnly)
        val repeatedAggregation = aggregateWebSearch(firstAggregation)
        assertTrue(replayable(repeatedAggregation.single().tool))
        assertFalse(repeatedAggregation.single().shareableReadOnly)
        assertFalse(replayable(aggregateWebSearch(firstAggregation + reader("unapproved", false)).single().tool))
        assertFalse(replayable(aggregateWebSearch(approved + reader("unapproved", false)).single().tool))
        val enrichment: suspend (String, List<JsonObject>) -> JsonObject = { _, _ -> JsonObject(emptyMap()) }
        assertFalse(replayable(aggregateWebSearch(approved, afterSearch = enrichment).single().tool))
        assertTrue(replayable(aggregateWebSearch(approved, afterSearch = enrichment, afterSearchReadOnly = true).single().tool))
        assertFalse(replayable(aggregateWebSearch(approved, afterSearch = enrichment, afterSearchReadOnly = true, afterSearchEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN).single().tool))
        assertFalse(replayable(aggregateWebSearch(approved.map { it.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN) }).single().tool))
        assertFalse(replayable(aggregateWebSearch(approved.map { it.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.MUTATION) }).single().tool))
        assertFalse(replayable(MultiEngineSearchTool(emptyList())))
    }

    @Test fun instantStopsOnAdequateEvidenceWithoutDispatchingMoreEnginesOrCrawlers() = runBlocking {
        val calls = mutableListOf<String>()
        val engines = listOf("official", "secondary", "third").map { name ->
            engine(name) { id, _ ->
                calls += name
                AgentToolResult(
                    id,
                    ToolResultContent.Text("Title: Orion Example has died\nURL: https://apnews.com/article/orion\nDescription: AP reports that Orion Example has died at age 71."),
                    false
                )
            }
        }
        val aggregate = MultiEngineSearchTool(engines, afterSearch = { _, _ -> error("Instant must not invoke the aggregate crawler") })
        val result = withContext(requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))) {
            aggregate.execute("instant-adequate", buildJsonObject { put("query", "Is Orion Example dead?") })
        }
        assertEquals(listOf("official"), calls)
        assertFalse(result.isError)
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("dispatchedAttemptCount"))
    }

    @Test fun matchedFiveLevelFactualLookupReturnsWithoutWaitingForAnUnneededProvider() = runBlocking {
        for (level in IntelligenceEffort.entries.take(6)) {
            var slowCalls = 0
            val fast = readEngine("matched-fast-$level") { id ->
                kotlinx.coroutines.delay(25)
                AgentToolResult(id, ToolResultContent.Text("Title: Orion Example has died\nURL: https://apnews.com/article/orion\nDescription: The family confirmed that Orion Example has died."), false)
            }
            val slow = readEngine("matched-slow-$level") {
                slowCalls++
                awaitCancellation()
            }
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val tool = MultiEngineSearchTool(listOf(fast, slow), afterSearch = { _, _ -> error("Sufficient evidence must avoid crawling") })
            val result = withTimeout(5_000) {
                withContext(policy) { tool.execute("matched-$level", buildJsonObject { put("query", "Is Orion Example dead?") }) }
            }
            assertFalse(level.title, result.isError)
            // Instant and Fast stop at the first good source. Higher levels also ask the second
            // engine for background, but a hanging engine cannot hold the answer for its full timeout.
            val extra = if (level.rank > IntelligenceEffort.FAST.rank) 1 else 0
            assertEquals(level.title, extra, slowCalls)
            assertEquals(level.title, 1 + extra, policy.usedSearches)
            assertEquals(level.title, 0, policy.usedPages)
        }
    }

    @Test fun concurrentAggregatesShareTheSameInstantDispatchCeiling() = runBlocking {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val aggregate = MultiEngineSearchTool(
            (1..4).map { index ->
                engine("shared-instant-$index") { id, _ ->
                    attempts.incrementAndGet()
                    AgentToolResult(id, ToolResultContent.Text("Title: Sample result\nURL: https://example.org/item\nDescription: Unverified sample."), false)
                }
            }
        )
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        withContext(policy) {
            (1..(policy.dispatches + 1)).map { query ->
                async { aggregate.execute("query-$query", buildJsonObject { put("query", "query-$query") }) }
            }.forEach { it.await() }
        }
        assertEquals(policy.dispatches, attempts.get())
        assertEquals(policy.dispatches, policy.usedSearches)
    }

    @Test fun instantReleasesConfirmedPreflightRefusalsWithoutSpendingDispatches() = runBlocking {
        val calls = mutableListOf<String>()
        val engines = (1..4).map { index ->
            engine("instant-missing-$index") { id, _ ->
                calls += id
                AgentToolResult(id, ToolResultContent.Text("No transport receipt"), true, errorCode = "UNAVAILABLE", dispatched = false)
            }
        }
        val aggregate = MultiEngineSearchTool(engines, afterSearch = { _, _ -> error("Instant must not invoke the aggregate crawler") })
        val result = withContext(requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))) {
            aggregate.execute("instant-missing", buildJsonObject { put("query", "latest weather") })
        }
        assertEquals(4, calls.size)
        assertTrue(result.isError)
        assertEquals(JsonPrimitive(0), result.executionReceipt?.get("dispatchedAttemptCount"))
    }

    @Test fun typedTransportFailuresKeepTheirOutcomeDespiteAmbiguousMessage() = runBlocking {
        val cases = mapOf(
            "DNS_RESOLUTION_FAILED" to "dns_failed",
            "NETWORK_TIMEOUT" to "timeout",
            "NETWORK_DISCONNECTED" to "unavailable",
            "SOURCE_UNAVAILABLE" to "unavailable",
            "SOURCE_ACCESS_BLOCKED" to "access_blocked",
            "PERMISSION_DENIED" to "denied"
        )
        for ((code, expected) in cases) {
            val tool = MultiEngineSearchTool(
                listOf(
                    engine("typed-$code") { id, _ ->
                        AgentToolResult(id, ToolResultContent.Text("Permission check failed"), true, errorCode = code, dispatched = false)
                    }
                )
            )
            val result = tool.execute("typed-$code", buildJsonObject { put("query", "sample") })
            val statuses = (result.content as ToolResultContent.Json).value.jsonObject.getValue("engines").jsonArray
            assertEquals(code, result.errorCode)
            assertEquals(JsonPrimitive(expected), statuses.single().jsonObject["outcome"])
            assertFalse(result.dispatched)
        }
    }

    @Test fun `all failed engines retain explicit codes and child dispatch receipts`() = runBlocking {
        val tool = MultiEngineSearchTool(
            listOf(
                engine("dns") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Hostname unavailable"), true, errorCode = "DNS_FAILED", dispatched = false) },
                engine("auth") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Permission denied"), true, errorCode = "AUTH_REQUIRED", dispatched = false) }
            )
        )
        val result = tool.execute("typed-failure", buildJsonObject { put("query", "evidence") })
        assertTrue(result.isError)
        assertEquals("SEARCH_PROVIDERS_UNAVAILABLE", result.errorCode)
        assertFalse(result.dispatched)
        assertEquals("PRECHECK_REJECTED", result.executionReceipt?.get("state")?.jsonPrimitive?.content)
        val engines = (result.content as ToolResultContent.Json).value.jsonObject["engines"] as JsonArray
        assertEquals(setOf("DNS_FAILED", "AUTH_REQUIRED"), engines.map { it.jsonObject.getValue("errorCode").jsonPrimitive.content }.toSet())
        assertEquals(setOf("typed-failure:engine:0", "typed-failure:engine:1"), engines.map { it.jsonObject.getValue("callId").jsonPrimitive.content }.toSet())
    }

    @Test fun finalAdmittedCallReportsTheActualOutcomeAndNeverRetriesIt() = runBlocking {
        for (timeout in listOf(false, true)) {
            var calls = 0
            val selected = engine("last") { id, _ ->
                calls++
                AgentToolResult(
                    id,
                    ToolResultContent.Text(if (timeout) "Timeout" else "Title: Evidence\nURL: https://example.org/report\nDescription: Verified report"),
                    isError = timeout,
                    errorCode = if (timeout) "TIMEOUT" else null,
                    dispatched = true,
                    toolCallBudgetExhausted = true,
                    toolCallBudgetUsed = 3,
                    toolCallBudgetLimit = 3
                )
            }
            val result = MultiEngineSearchTool(listOf(selected)).execute("last", buildJsonObject { put("query", "evidence") })
            assertEquals(1, calls)
            assertEquals(timeout, result.isError)
            assertTrue(result.toolCallBudgetExhausted)
            val payload = (result.content as ToolResultContent.Json).value.jsonObject
            val status = payload.getValue("engines").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(if (timeout) "timeout" else "success"), status["outcome"])
            assertEquals(if (timeout) 0 else 1, payload.getValue("results").jsonArray.size)
            if (timeout) assertEquals(JsonPrimitive(0), result.executionReceipt?.get("budgetRejectedAttemptCount"))
        }
    }

    @Test fun optionalPageEnrichmentStopsWhenSearchSpendsTheLastSharedAllowance() = runBlocking {
        for (limit in listOf("calls", "bytes", "combined", "none")) {
            var pageReads = 0
            val selected = engine("final") { id, _ ->
                AgentToolResult(
                    id,
                    ToolResultContent.Text("Title: Evidence\nURL: https://example.org/report\nDescription: Verified report"),
                    isError = false,
                    toolCallBudgetExhausted = limit == "calls",
                    outputBudgetExhausted = limit == "bytes",
                    combinedWorkBudgetExhausted = limit == "combined"
                )
            }
            val search = MultiEngineSearchTool(
                listOf(selected),
                afterSearch = { _, _ ->
                    pageReads++
                    buildJsonObject {}
                }
            )
            val result = search.execute("final", buildJsonObject { put("query", "evidence") })
            assertEquals(if (limit == "none") 1 else 0, pageReads)
            assertFalse(result.isError)
            val payload = (result.content as ToolResultContent.Json).value.jsonObject
            assertEquals(1, payload.getValue("results").jsonArray.size)
        }
    }

    @Test fun mixedLocalBudgetAndReadinessRefusalsRetainTheBudgetAndDispatchEvidence() = runBlocking {
        val query = buildJsonObject { put("query", "evidence") }
        val denied = engine("auth") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Disabled"), true, errorCode = "AUTH_REQUIRED", dispatched = false) }
        for (combined in listOf(false, true)) {
            val code = if (combined) "COMBINED_BUDGET_EXHAUSTED" else "BUDGET_EXHAUSTED"
            val bounded = engine("budget") { id, _ ->
                AgentToolResult(id, ToolResultContent.Text("Limit reached"), true, errorCode = code, dispatched = false, toolCallBudgetExhausted = !combined, combinedWorkBudgetExhausted = combined)
            }
            val result = MultiEngineSearchTool(listOf(denied, bounded)).execute("mixed", query)
            assertEquals(code, result.errorCode)
            assertEquals(combined, result.combinedWorkBudgetExhausted)
            assertEquals(!combined, result.toolCallBudgetExhausted)
            assertEquals(JsonPrimitive(0), result.executionReceipt?.get("dispatchedAttemptCount"))
            assertEquals(JsonPrimitive(1), result.executionReceipt?.get("budgetRejectedAttemptCount"))
            val sent = engine("sent") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Timeout"), true, errorCode = "TIMEOUT", dispatched = true) }
            assertEquals("SEARCH_PROVIDERS_UNAVAILABLE", MultiEngineSearchTool(listOf(sent, bounded)).execute("mixed-sent", query).errorCode)
        }
    }

    @Test fun `same failure code survives aggregation and an authorized sibling can still succeed`() = runBlocking {
        val failing = engine("dns") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Hostname unavailable"), true, errorCode = "DNS_FAILED", dispatched = false) }
        val failed = MultiEngineSearchTool(listOf(failing)).execute("single", buildJsonObject { put("query", "evidence") })
        assertEquals("DNS_FAILED", failed.errorCode)
        val healthy = engine("healthy") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/verified\nDescription: Retained source"), false) }
        val partial = MultiEngineSearchTool(listOf(failing, healthy)).execute("fallback", buildJsonObject { put("query", "evidence") })
        assertFalse(partial.isError)
        assertTrue(partial.dispatched)
        val payload = (partial.content as ToolResultContent.Json).value.jsonObject
        assertEquals(1, (payload["results"] as JsonArray).size)
        assertEquals(JsonPrimitive(true), payload["merge"]?.jsonObject?.get("partial"))
    }

    @Test fun `retrying unavailable providers keeps successful sibling evidence without dispatching it again`() = runBlocking {
        var recoveredCalls = 0
        var healthyCalls = 0
        val recovering = engine("recovering") { id, _ ->
            if (++recoveredCalls == 1) {
                AgentToolResult(id, ToolResultContent.Text("Hostname unavailable"), true, errorCode = "DNS_FAILED", dispatched = false)
            } else {
                AgentToolResult(id, ToolResultContent.Text("Title: Recovered\nURL: https://example.org/recovered"), false)
            }
        }
        val healthy = engine("healthy") { id, _ ->
            healthyCalls++
            AgentToolResult(id, ToolResultContent.Text("Title: Retained\nURL: https://example.org/retained"), false)
        }
        val tool = MultiEngineSearchTool(listOf(recovering, healthy))
        val arguments = buildJsonObject { put("query", "same request") }
        tool.execute("initial", arguments)
        val retried = tool.execute("retry", arguments)
        val payload = (retried.content as ToolResultContent.Json).value.jsonObject
        val engines = payload.getValue("engines").jsonArray
        assertEquals(2, recoveredCalls)
        assertEquals(1, healthyCalls)
        assertEquals(2, payload.getValue("results").jsonArray.size)
        assertEquals(JsonPrimitive(true), engines[1].jsonObject["retainedResult"])
        assertEquals(JsonPrimitive(false), engines[1].jsonObject["dispatched"])
    }

    @Test fun `all enabled engines run within phone concurrency and crawler receives unique pages`() = runBlocking {
        val started = java.util.concurrent.atomic.AtomicInteger()
        val active = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        var crawled = 0
        val engines = (1..5).map { index ->
            engine("parallel-$index") { id, _ ->
                started.incrementAndGet()
                val concurrent = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, concurrent) }
                try {
                    kotlinx.coroutines.delay(30)
                    AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(listOf(buildJsonObject { put("url", "https://example.org/shared") }, buildJsonObject { put("url", "https://example.org/unique-$index") }))) }), false)
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        val result = MultiEngineSearchTool(engines, afterSearch = { _, pages ->
            assertEquals(6, pages.size)
            crawled++
            buildJsonObject { put("status", "completed") }
        }).execute("all", buildJsonObject { put("query", "test") })
        assertFalse(result.isError)
        assertEquals(5, started.get())
        assertEquals(3, peak.get())
        assertEquals(0, active.get())
        assertEquals(1, crawled)
    }

    @Test fun `duplicate result slots are filled from a supported second page`() = runBlocking {
        val first = engine("first") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Title: A\nURL: https://example.org/a\nDescription: A"), false) }
        val next = engine(
            "next",
            extraProperties = buildJsonObject {
                put(
                    "page",
                    buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", 2)
                    }
                )
            }
        ) { id, args ->
            AgentToolResult(id, ToolResultContent.Text("Title: Next\nURL: https://example.org/${if (args["page"] == JsonPrimitive(2)) "b" else "a"}\nDescription: Result"), false)
        }
        val result = MultiEngineSearchTool(listOf(first, next), policy = SearchMergePolicy(fetchLimitPerEngine = 1)).execute(
            "refill",
            buildJsonObject {
                put("query", "test")
                put("maxResults", 1)
            }
        )
        assertEquals(2, ((result.content as ToolResultContent.Json).value.jsonObject["results"] as JsonArray).size)
    }

    @Test fun `URL identity preserves distinct query pages and encoded paths`() {
        assertEquals(canonicalSearchUrl("https://example.org:443/a?b=2&utm_source=test&a=1"), canonicalSearchUrl("https://example.org/a?b=2&a=1"))
        assertFalse(canonicalSearchUrl("https://example.org/a#section") == canonicalSearchUrl("https://example.org/a"))
        assertFalse(canonicalSearchUrl("https://example.org/a?page=1") == canonicalSearchUrl("https://example.org/a?page=2"))
        assertFalse(canonicalSearchUrl("https://example.org/a%2Fb") == canonicalSearchUrl("https://example.org/a/b"))
    }

    @Test
    fun `built-in provider provenance survives aggregation and duplicate URLs`() = runBlocking {
        fun provider(name: String, connection: String) = engine(connection) { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("engines", JsonArray(listOf(JsonPrimitive(name))))
                        put(
                            "results",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("url", "https://example.org/same")
                                        put("title", "Same source")
                                        put("engine", name)
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
        val result = MultiEngineSearchTool(listOf(provider("DuckDuckGo", "Built-in search"), provider("Brave Search", "Brave MCP")))
            .execute("provenance", buildJsonObject { put("query", "reference") })
        val value = (result.content as ToolResultContent.Json).value.jsonObject
        val sources = value["results"] as JsonArray

        assertEquals(1, sources.size)
        val providers = sources.single().jsonObject["engines"] as JsonArray
        assertTrue(providers.map { it.jsonPrimitive.content }.containsAll(listOf("DuckDuckGo", "Brave Search")))
        assertEquals("DuckDuckGo", (value["engines"] as JsonArray).first().jsonObject["engines"]?.let { (it as JsonArray).single().jsonPrimitive.content })
    }

    @Test
    fun `one stalled engine preserves other engines and all enabled engines are queried`() = runBlocking {
        val queried = mutableSetOf<String>()
        val engines = (1..4).map { index ->
            engine("engine-$index") { id, _ ->
                queried += id
                if (index == 2) kotlinx.coroutines.awaitCancellation()
                AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/$index\nDescription: Result"), false)
            }
        }
        val result = MultiEngineSearchTool(engines, engineTimeoutMillis = 30L).execute("fanout", buildJsonObject { put("query", "one query") })
        assertEquals(4, queried.size)
        assertFalse(result.isError)
        val value = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(3, (value["results"] as JsonArray).size)
        assertEquals(4, (value["engines"] as JsonArray).size)
    }

    @Test
    fun `an inner MCP timeout does not cancel successful sibling searches`() = runBlocking {
        val tool = MultiEngineSearchTool(
            listOf(
                engine("inner-timeout") { _, _ -> kotlinx.coroutines.withTimeout(10L) { kotlinx.coroutines.awaitCancellation() } },
                engine("working") { id, _ -> AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/ok\nDescription: Result"), false) }
            ),
            engineTimeoutMillis = 1000L
        )
        assertFalse(tool.execute("nested", buildJsonObject { put("query", "same query") }).isError)
    }

    @Test
    fun `parent cancellation is not swallowed as an engine failure`() = runBlocking {
        val tool = MultiEngineSearchTool(listOf(engine("slow") { _, _ -> kotlinx.coroutines.awaitCancellation() }), engineTimeoutMillis = 10_000L)
        val result = kotlinx.coroutines.withTimeoutOrNull(30L) {
            tool.execute("cancel", buildJsonObject { put("query", "cancel me") })
        }
        org.junit.Assert.assertNull(result)
    }

    @Test
    fun `all enabled marketplace engines dispatch through one web search and normalize results`() = runBlocking {
        val queried = mutableSetOf<String>()
        val fixtures = marketplaceSearchFixtures()
        val engines = fixtures.map { fixture ->
            val name = fixture.getValue("name").jsonPrimitive.content
            val tool = object : AgentTool {
                override val definition = AgentToolDefinition("mcp__provider__$name", "Web search", fixture.getValue("schema").jsonObject)
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    queried += name
                    val expected = fixture.getValue("expectedArguments").jsonObject
                    val properties = fixture.getValue("schema").jsonObject["properties"]!!.jsonObject
                    val fetched = expected.mapValues { (key, value) ->
                        if (key in setOf("maxResults", "max_results", "numResults", "num_results", "count", "limit", "num")) {
                            val field = properties[key] as? JsonObject
                            val minimum = (field?.get("minimum") as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
                            val maximum = (field?.get("maximum") as? JsonPrimitive)?.content?.toIntOrNull() ?: 10
                            JsonPrimitive(10.coerceIn(minimum, maximum))
                        } else {
                            value
                        }
                    }
                    assertEquals(name, JsonObject(fetched), arguments)
                    return AgentToolResult(callId, ToolResultContent.Text(fixture.getValue("response").jsonPrimitive.content), false)
                }
            }
            ResolvedAgentTool(tool, name, name, name, tool.definition.name)
        }
        assertEquals(listOf("web_search"), aggregateWebSearch(engines).map { it.modelToolName })
        val responses = listOf(engines).map { batch ->
            MultiEngineSearchTool(batch, Clock.fixed(Instant.parse("2026-08-01T12:00:00Z"), ZoneOffset.UTC)).execute(
                "all",
                buildJsonObject {
                    put("query", "local model speed")
                    put("maxResults", 2)
                    put("includeDomains", JsonArray(listOf(JsonPrimitive("example.org"))))
                    put("recencyDays", 2)
                }
            )
        }
        assertTrue(responses.none { it.isError })
        assertEquals(fixtures.size, queried.size)
        val payloads = responses.map { (it.content as ToolResultContent.Json).value.jsonObject }
        val sources = payloads.flatMap { (it["results"] as JsonArray).map { source -> source.jsonObject } }
        val expectedUrls = fixtures.map { it.getValue("url") }.toSet()
        assertEquals(expectedUrls.size, sources.size)
        assertEquals(expectedUrls, sources.map { it.getValue("url") }.toSet())
        val statuses = payloads.flatMap { (it["engines"] as JsonArray).map { status -> status.jsonObject } }
        assertTrue(statuses.all { it.getValue("status") == JsonPrimitive("completed") })
        assertEquals(4, statuses.count { "unsupportedFilters" in it })
    }

    @Test
    fun `repeated successful research reuses full evidence but changed queries execute`() = runBlocking {
        var calls = 0
        val tool = MultiEngineSearchTool(
            listOf(
                engine("search") { id, _ ->
                    calls++
                    AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/evidence\nDescription: Full exact evidence"), false)
                }
            )
        )
        val arguments = buildJsonObject { put("query", "same query") }
        val first = tool.execute("first", arguments)
        val repeated = tool.execute("second", arguments)
        assertEquals(first.content, repeated.content)
        assertEquals("second", repeated.callId)
        assertTrue(repeated.sharedResult)
        assertEquals(1, calls)
        val padded = tool.execute("padded", buildJsonObject { put("query", "  same query\n") })
        assertTrue(padded.sharedResult)
        assertEquals(1, calls)
        tool.execute("changed", buildJsonObject { put("query", "different query") })
        assertEquals(2, calls)
        tool.execute("phrase", buildJsonObject { put("query", "\"same query\"") })
        assertEquals(3, calls)
    }

    @Test
    fun `failed searches are never cached`() = runBlocking {
        var calls = 0
        val tool = MultiEngineSearchTool(
            listOf(
                engine("search") { id, _ ->
                    calls++
                    AgentToolResult(id, ToolResultContent.Text("Temporarily unavailable"), true)
                }
            )
        )
        val arguments = buildJsonObject { put("query", "same query") }
        tool.execute("first", arguments)
        tool.execute("second", arguments)
        assertEquals(2, calls)
    }

    @Test fun `completion speed never changes source ordering or late provenance`() = runBlocking {
        for (seed in 1..8) {
            val engines = (0..3).map { owner ->
                engine("engine-$owner") { id, _ ->
                    kotlinx.coroutines.delay(((owner * seed + 3) % 7).toLong())
                    AgentToolResult(
                        id,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("results", JsonArray((1..10).map { rank -> buildJsonObject { put("url", "https://example.org/$owner-$rank") } }))
                            }
                        ),
                        false
                    )
                }
            }
            val result = MultiEngineSearchTool(engines).execute(
                "ordered-$seed",
                buildJsonObject {
                    put("query", "test")
                    put("totalResults", 20)
                }
            )
            val sources = ((result.content as ToolResultContent.Json).value.jsonObject["results"] as JsonArray)
            assertEquals((1..5).flatMap { rank -> (0..3).map { owner -> "https://example.org/$owner-$rank" } }, sources.map { it.jsonObject["url"]!!.jsonPrimitive.content })
        }
    }

    @Test fun savedOrderAndLimitApplyAcrossAllSearchLevels() = runBlocking {
        for (level in IntelligenceEffort.entries.take(6)) {
            val provider = engine("rank-$level") { id, _ ->
                val rows = listOf("a", "b", "c").mapIndexed { i, item ->
                    buildJsonObject {
                        put("url", "https://site.example/$item")
                        put("snippet", "Useful source $item with a clear explanation")
                        put("publishedDate", "2026-08-0${i + 1}")
                    }
                }
                AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(rows)) }), false)
            }
            val selected = SearchMergePolicy(totalResultLimit = 2, resultOrder = dev.chungjungsoo.gptmobile.data.model.SearchResultOrder.NEWEST)
            val result = withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                MultiEngineSearchTool(listOf(provider), policy = selected).execute("limit", buildJsonObject { put("query", "Compare kiln glazing techniques") })
            }
            val items = (result.content as ToolResultContent.Json).value.jsonObject.getValue("results") as JsonArray
            assertEquals(level.name, 2, items.size)
            assertEquals(JsonPrimitive(2), result.executionReceipt?.get("returnedSources"))
            if (level !in setOf(IntelligenceEffort.INSTANT, IntelligenceEffort.FAST)) {
                assertEquals("https://site.example/c", items.first().jsonObject.getValue("url").jsonPrimitive.content)
            }
        }
    }

    @Test fun `legacy caps new total quotas and local over-return bounds remain separate`() = runBlocking {
        val engines = (0..2).map { owner ->
            engine("owner-$owner") { id, _ ->
                AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray((1..30).map { rank -> buildJsonObject { put("url", "https://example.org/$owner-$rank") } })) }), false)
            }
        }
        val tool = MultiEngineSearchTool(engines)
        suspend fun count(args: JsonObject) = ((tool.execute("quota", args).content as ToolResultContent.Json).value.jsonObject["results"] as JsonArray).size
        assertEquals(
            3,
            count(
                buildJsonObject {
                    put("query", "test")
                    put("maxResults", 1)
                }
            )
        )
        assertEquals(
            2,
            count(
                buildJsonObject {
                    put("query", "test")
                    put("totalResults", 2)
                }
            )
        )
        assertEquals(
            30,
            count(
                buildJsonObject {
                    put("query", "test")
                    put("totalResults", 50)
                }
            )
        )
        val single = MultiEngineSearchTool(engines.take(1)).execute(
            "single",
            buildJsonObject {
                put("query", "test")
                put("totalResults", 20)
            }
        )
        assertEquals(10, ((single.content as ToolResultContent.Json).value.jsonObject["results"] as JsonArray).size)
    }

    @Test fun `provider count caps and missing count fields are reflected without invented parameters`() = runBlocking {
        val capped = engine(
            "capped",
            extraProperties = buildJsonObject {
                put(
                    "count",
                    buildJsonObject {
                        put("type", "integer")
                        put("maximum", 3)
                    }
                )
            }
        ) { id, args ->
            assertEquals(JsonPrimitive(3), args["count"])
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray((1..10).map { buildJsonObject { put("url", "https://example.org/cap-$it") } })) }), false)
        }
        val unsupported = engine("unsupported") { id, args ->
            assertEquals(setOf("query"), args.keys)
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(emptyList())) }), false)
        }
        val result = MultiEngineSearchTool(listOf(capped, unsupported)).execute(
            "caps",
            buildJsonObject {
                put("query", "test")
                put("totalResults", 20)
            }
        )
        val value = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(3, (value["results"] as JsonArray).size)
        assertEquals(JsonPrimitive(3), (value["engines"] as JsonArray).first().jsonObject["effectiveCount"])
        assertEquals(JsonPrimitive("empty"), (value["engines"] as JsonArray).last().jsonObject["outcome"])
    }

    @Test fun `a full target never triggers pagination`() = runBlocking {
        var calls = 0
        val source = engine("pages", extraProperties = buildJsonObject { put("page", buildJsonObject { put("type", "integer") }) }) { id, args ->
            calls++
            assertFalse(args.containsKey("page"))
            AgentToolResult(id, ToolResultContent.Text("Title: A\nURL: https://example.org/a"), false)
        }
        MultiEngineSearchTool(listOf(source), policy = SearchMergePolicy(fetchLimitPerEngine = 1)).execute(
            "filled",
            buildJsonObject {
                put("query", "test")
                put("totalResults", 1)
            }
        )
        assertEquals(1, calls)
    }

    @Test fun onlyExecutorApprovedTimeoutsCanSettleAlongsideSuccessfulEvidence() = runBlocking {
        for (effect in dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.entries) {
            val failing = engine("brave_web_search") { _, _ -> throw java.net.SocketTimeoutException("fixture") }
                .copy(operationEffect = effect)
            val working = engine("working") { id, _ ->
                AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/ok\nDescription: Result"), false)
            }.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY)
            val aggregate = MultiEngineSearchTool(listOf(failing, working))
            val wrapped = aggregate.withRunContext("fixture")
            assertEquals(aggregate.operationEffect, dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffects.of(wrapped))
            val result = wrapped.execute("mixed-$effect", buildJsonObject { put("query", "same query") })
            assertFalse(result.isError)
            assertEquals(effect != dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY, SearchFailureRecovery.requiresReconciliation(result))
        }
    }

    @Test fun `inner refill timeouts preserve initial evidence and status`() = runBlocking {
        var refillCalls = 0
        fun paged(name: String) = engine(name, extraProperties = buildJsonObject { put("page", buildJsonObject { put("type", "integer") }) }) { id, args ->
            if (args.containsKey("page")) {
                refillCalls++
                withTimeout(5) { awaitCancellation() }
            } else {
                AgentToolResult(id, ToolResultContent.Text("Title: A\nURL: https://example.org/a"), false, toolCallBudgetUsed = 2)
            }
        }
        val result = MultiEngineSearchTool(listOf(paged("one"), paged("two")), policy = SearchMergePolicy(fetchLimitPerEngine = 1)).execute(
            "refill-timeout",
            buildJsonObject {
                put("query", "test")
                put("maxResults", 1)
            }
        )
        assertFalse(result.isError)
        assertEquals(2, refillCalls)
        assertEquals(2, result.toolCallBudgetUsed)
        val value = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(1, (value["results"] as JsonArray).size)
        assertTrue((value["engines"] as JsonArray).all { it.jsonObject["refill"]!!.jsonObject["outcome"] == JsonPrimitive("timeout") })
        val children = result.executionReceipt?.get("childCallIds") as JsonArray
        assertEquals(4, children.size)
        for (engine in value["engines"] as JsonArray) {
            val refill = engine.jsonObject.getValue("refill").jsonObject
            assertTrue(refill.getValue("callId") in children)
            assertEquals(JsonPrimitive("TIMEOUT"), refill["errorCode"])
            assertEquals(JsonPrimitive(true), refill["dispatched"])
            assertEquals(JsonPrimitive("UNKNOWN_OUTCOME"), refill.getValue("receipt").jsonObject["state"])
        }
    }

    @Test fun `refill preserves original and additional shared budget snapshots`() = runBlocking {
        val paged = engine("pages", extraProperties = buildJsonObject { put("page", buildJsonObject { put("type", "integer") }) }) { id, args ->
            if (args.containsKey("page")) {
                AgentToolResult(id, ToolResultContent.Text("Budget exhausted"), true, outputBudgetExhausted = true, toolCallBudgetExhausted = true, toolCallBudgetUsed = 4, toolResultBudgetUsedBytes = 1000)
            } else {
                AgentToolResult(id, ToolResultContent.Text("Title: A\nURL: https://example.org/a"), false, toolCallBudgetUsed = 3, toolResultBudgetUsedBytes = 500)
            }
        }
        val result = MultiEngineSearchTool(listOf(paged), policy = SearchMergePolicy(fetchLimitPerEngine = 1)).execute(
            "budget-refill",
            buildJsonObject {
                put("query", "test")
                put("totalResults", 2)
            }
        )
        assertFalse(result.isError)
        assertTrue(result.outputBudgetExhausted)
        assertTrue(result.toolCallBudgetExhausted)
        assertEquals(4, result.toolCallBudgetUsed)
        assertEquals(1000, result.toolResultBudgetUsedBytes)
    }

    @Test fun `permission waiting is serial and outside provider deadlines`() = kotlinx.coroutines.test.runTest {
        val authorized = mutableListOf<Int>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        var dispatched = 0
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 10, maxConcurrentTools = 3))
        val engines = (1..2).map { owner ->
            val resolved = engine("consent-$owner") { id, _ ->
                assertEquals(listOf(1, 2), authorized)
                if (++dispatched == 2) started.complete(Unit)
                started.await()
                AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/$owner"), false)
            }
            resolved.copy(
                tool = budget.bind(resolved.tool, authorize = { _, _ ->
                    kotlinx.coroutines.delay(9000)
                    authorized += owner
                    true
                })
            )
        }
        val result = MultiEngineSearchTool(engines, nanoTime = { testScheduler.currentTime * 1_000_000 }).execute("consent", buildJsonObject { put("query", "test") })
        assertFalse(result.isError)
        assertEquals(2, dispatched)
        assertEquals(2, result.toolCallBudgetUsed)
    }

    @Test fun `permission and configuration changes invalidate request reuse independently of URL grouping`() = runBlocking {
        var calls = 0
        var permitted = true
        var revision = "one"
        val source = engine("search") { id, _ ->
            calls++
            AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/a"), false)
        }.copy(canReuseResult = { permitted })
        val tool = MultiEngineSearchTool(listOf(source), policy = SearchMergePolicy(dedupeUrls = false), configurationRevision = { revision })
        val args = buildJsonObject { put("query", "test") }
        tool.execute("first", args)
        assertTrue(tool.execute("shared", args).sharedResult)
        assertEquals(1, calls)
        revision = "two"
        assertFalse(tool.execute("changed", args).sharedResult)
        assertEquals(2, calls)
        permitted = false
        assertFalse(tool.execute("revoked", args).sharedResult)
        assertEquals(3, calls)
    }

    @Test fun `no engines and invalid total counts produce outcomes without network work`() = runBlocking {
        val result = MultiEngineSearchTool(emptyList()).execute("none", buildJsonObject { put("query", "test") })
        assertTrue(result.isError)
        assertEquals("NO_SEARCH_ENGINES", result.errorCode)
        assertFalse(result.dispatched)
        assertEquals(JsonPrimitive("no_engines"), (result.content as ToolResultContent.Json).value.jsonObject["outcome"])
        for (count in listOf(JsonPrimitive(0), JsonPrimitive(101), JsonPrimitive("20"))) {
            assertTrue(
                MultiEngineSearchTool(emptyList()).execute(
                    "invalid",
                    buildJsonObject {
                        put("query", "test")
                        put("totalResults", count)
                    }
                ).isError
            )
        }
    }

    @Test fun `parent cancellation during refill closes children and writes no cached search`() = runBlocking {
        var hanging = true
        var calls = 0
        var closed = 0
        var refillStarted = 0
        val bothRefills = kotlinx.coroutines.CompletableDeferred<Unit>()
        fun paged(name: String) = engine(name, extraProperties = buildJsonObject { put("page", buildJsonObject { put("type", "integer") }) }) { id, args ->
            calls++
            if (args.containsKey("page") && hanging) {
                if (++refillStarted == 2) bothRefills.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    closed++
                }
            } else {
                AgentToolResult(id, ToolResultContent.Text("Title: Source\nURL: https://example.org/${if (args.containsKey("page")) name else "shared"}"), false)
            }
        }
        val tool = MultiEngineSearchTool(listOf(paged("one"), paged("two")), policy = SearchMergePolicy(fetchLimitPerEngine = 1))
        val args = buildJsonObject {
            put("query", "test")
            put("maxResults", 1)
        }
        val pending = async { tool.execute("cancel-refill", args) }
        withTimeout(1000) { bothRefills.await() }
        pending.cancel()
        pending.join()
        assertTrue(pending.isCancelled)
        assertEquals(2, closed)
        hanging = false
        val recovered = tool.execute("fresh", args)
        assertFalse(recovered.sharedResult)
        assertFalse(recovered.isError)
        assertEquals(8, calls)
    }

    @Test fun `refill receives only remaining search time and preserves successful siblings`() = kotlinx.coroutines.test.runTest {
        var refillStarted = 0
        fun paged(name: String) = engine(name, extraProperties = buildJsonObject { put("page", buildJsonObject { put("type", "integer") }) }) { id, args ->
            if (args.containsKey("page")) {
                refillStarted++
                kotlinx.coroutines.delay(6000)
            } else {
                kotlinx.coroutines.delay(7000)
            }
            AgentToolResult(id, ToolResultContent.Text("Title: Source\nURL: https://example.org/${if (args.containsKey("page")) name else "shared"}"), false)
        }
        val tool = MultiEngineSearchTool(listOf(paged("one"), paged("two")), policy = SearchMergePolicy(fetchLimitPerEngine = 1), nanoTime = { testScheduler.currentTime * 1_000_000 })
        val result = tool.execute(
            "deadline",
            buildJsonObject {
                put("query", "test")
                put("maxResults", 1)
            }
        )
        assertFalse(result.isError)
        assertEquals(2, refillStarted)
        assertEquals(12_000L, testScheduler.currentTime)
        val value = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(1, (value["results"] as JsonArray).size)
        assertTrue((value["engines"] as JsonArray).all { it.jsonObject["refill"]!!.jsonObject["outcome"] == JsonPrimitive("timeout") })
    }

    @Test fun `gateway engines retain ownership through wrappers and never join a client batch`() {
        val gateway = object : dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool {
            override val definition = engine("gateway") { _, _ -> error("unused") }.tool.definition
            override val executionOwner = dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner.GATEWAY
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Gateway tools must stay on their owner route")
        }
        val configured = ConfiguredPluginTool(gateway, dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings())
        val shared = SharedToolCallBroker().wrap("turn", "gateway", true, configured)
        val owned = ToolExecutionBudget(AgentRunLimits()).bind(shared.withRunContext("run"))
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner.GATEWAY, (owned as dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool).executionOwner)
        val remote = ResolvedAgentTool(owned, "gateway", "Gateway", "web_search", "gateway")
        val client = engine("client") { _, _ -> error("Not executed") }
        val exposed = aggregateWebSearch(listOf(client, remote))
        assertEquals(2, exposed.size)
        assertTrue(remote in exposed)
    }

    @Test fun `valid empty searches malformed JSON and useful prose have distinct outcomes`() = runBlocking {
        val empty = engine("empty") { id, _ -> AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(emptyList())) }), false) }
        val malformed = engine("malformed") { id, _ -> AgentToolResult(id, ToolResultContent.Text("{invalid JSON"), false) }
        val prose = engine("prose") { id, _ -> AgentToolResult(id, ToolResultContent.Text("The provider supplied useful context without clickable references."), false) }
        val result = MultiEngineSearchTool(listOf(empty, malformed, prose)).execute("outcomes", buildJsonObject { put("query", "test") })
        assertFalse(result.isError)
        val states = ((result.content as ToolResultContent.Json).value.jsonObject["engines"] as JsonArray).map { it.jsonObject }
        assertEquals(listOf("empty", "malformed_response", "unstructured"), states.map { it["outcome"]!!.jsonPrimitive.content })
        assertEquals(listOf("completed", "unavailable", "completed"), states.map { it["status"]!!.jsonPrimitive.content })
        assertTrue(MultiEngineSearchTool(listOf(malformed)).execute("bad", buildJsonObject { put("query", "test") }).isError)
    }

    @Test fun `invalid clickable sources are malformed and partial failures are not cached`() = runBlocking {
        var calls = 0
        val bad = engine("bad") { id, _ -> AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(listOf(buildJsonObject { put("url", "https://user:password@example.org/a") }))) }), false) }
        val good = engine("good") { id, _ ->
            calls++
            AgentToolResult(id, ToolResultContent.Text("Title: Source\nURL: https://example.org/a"), false)
        }
        val tool = MultiEngineSearchTool(listOf(bad, good))
        val args = buildJsonObject { put("query", "test") }
        assertFalse(tool.execute("first", args).isError)
        assertFalse(tool.execute("again", args).sharedResult)
        assertEquals(2, calls)
    }

    @Test fun `valid empty searches reuse only identical queries and stop empty cascades`() = runBlocking {
        var calls = 0
        val empty = engine("empty") { id, _ ->
            calls++
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(emptyList())) }), false)
        }
        val tool = MultiEngineSearchTool(listOf(empty))
        val original = buildJsonObject { put("query", "Hydrogen   inhalation") }
        tool.execute("one", original)
        assertTrue(tool.execute("same", original).sharedResult)
        assertFalse(tool.execute("different", buildJsonObject { put("query", " hydrogen inhalation ") }).sharedResult)
        assertEquals(2, calls)
        for (index in 1..27) tool.execute("different$index", buildJsonObject { put("query", "distinct study $index") })
        assertEquals(3, calls)
    }

    @Test fun anEmptyDirectReadResumesOnceInsideItsOriginalAllowance() = runBlocking {
        val calls = mutableListOf<String>()
        val reader = engine("empty-exchange") { id, args ->
            calls += args.getValue("query").jsonPrimitive.content
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(emptyList())) }), false)
        }.copy(operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY)
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.FAST))
        withContext(policy) {
            MultiEngineSearchTool(listOf(reader)).execute("empty-exchange", buildJsonObject { put("query", "100 CAD to USD") })
        }
        assertEquals(listOf("100 CAD to USD", "100 CAD to USD current exchange rate"), calls)
        assertEquals(2, policy.usedSearches)
    }

    @Test fun unusedParallelSlotCanRecoverAnEmptyRead() = runBlocking {
        val readOnly = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY
        val first = engine("unsubmitted-empty") { id, _ ->
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(emptyList())) }), false, dispatched = false)
        }.copy(operationEffect = readOnly)
        var calls = 0
        val second = engine("remaining-authorized-read") { id, _ ->
            calls++
            AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/source\nDescription: Original research report"), false)
        }.copy(operationEffect = readOnly)
        val policy = AdaptiveWebSearch(IntelligenceEffort.DEEP, 1, 1, 5, 6000)
        val result = withContext(policy) {
            MultiEngineSearchTool(listOf(first, second)).execute("empty-recovery", buildJsonObject { put("query", "research report history") })
        }
        assertFalse(result.isError)
        assertEquals(1, calls)
        assertEquals(1, policy.usedSearches)
    }

    @Test fun instantTitleOnlySearchLeavesAnAuthorizedBackupEligible() = runBlocking {
        var backups = 0
        val first = readEngine("instant-title-only") { id ->
            AgentToolResult(id, ToolResultContent.Text("Title: Orion Example\nURL: https://apnews.com/article/title-only"), false)
        }
        val backup = readEngine("instant-preview") { id ->
            backups++
            AgentToolResult(id, ToolResultContent.Text(orionReport), false)
        }
        val result = withContext(requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))) {
            MultiEngineSearchTool(listOf(first, backup)).execute("lookup", buildJsonObject { put("query", "Is Orion Example dead?") })
        }
        assertEquals(1, backups)
        assertFalse(result.isError)
        assertTrue((result.content as ToolResultContent.Json).value.toString().contains("AP reports"))
    }

    @Test fun challengeAndPreflightCooldownKeepAnIndependentRouteAvailableAtEveryEffort() = runBlocking {
        for (level in IntelligenceEffort.entries.take(6)) {
            var challenges = 0
            var backups = 0
            val primary = readEngine("refused-$level") { id ->
                challenges++
                AgentToolResult(id, ToolResultContent.Text("HTTP 202 challenge"), true, errorCode = "CHALLENGE")
            }
            val backup = readEngine("independent-$level") { id ->
                backups++
                AgentToolResult(id, ToolResultContent.Text(orionReport), false)
            }
            val tool = MultiEngineSearchTool(listOf(primary, backup))
            for (query in listOf("Is Orion Example dead?", "Did Orion Example die?")) {
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
                val result = withContext(policy) { tool.execute(query, buildJsonObject { put("query", query) }) }
                assertFalse("$level ${result.errorCode}", result.isError)
                assertTrue((result.content as ToolResultContent.Json).value.toString().contains("AP reports"))
                assertTrue(policy.usedSearches <= policy.dispatches)
            }
            assertEquals(1, challenges)
            assertEquals(2, backups)
        }
    }

    @Test fun singleCoolingProviderReportsTheRealRetryTimeWithoutDispatch() = runBlocking {
        val now = Instant.parse("2026-08-01T12:00:00Z")
        val until = now.plusSeconds(120)
        val engine = readEngine("only-cooling-provider") { error("A blocked route cannot dispatch") }
        SearchServiceHealth.record(
            requireNotNull(engine.connectionUid),
            SearchServiceObservation("Example", "https://example.org", "CHALLENGE", 202, true, true, now.toEpochMilli(), until.toEpochMilli(), "")
        )
        val search = MultiEngineSearchTool(listOf(engine), clock = Clock.fixed(now, ZoneOffset.UTC))
        for (level in IntelligenceEffort.entries.take(6)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val result = withContext(policy) { search.execute("cooling-$level", buildJsonObject { put("query", "Is Orion Example dead?") }) }
            assertEquals("PROVIDER_COOLDOWN", result.errorCode)
            assertEquals(JsonPrimitive(until.toEpochMilli()), result.executionReceipt?.get("cooldownUntil"))
            assertFalse(result.dispatched)
            assertEquals(0, policy.usedSearches)
            assertTrue((result.content as ToolResultContent.Json).value.toString().contains(until.toString()))
        }
    }

    @Test fun challengeCircuitSkipsBlockedEngineAndContinuesOtherAuthorizedEngines() = runBlocking {
        var challenged = 0
        var fallback = 0
        val blocked = engine("challenge") { id, _ ->
            challenged++
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("error", "DuckDuckGo HTTP 202 challenge; cooldown")
                        put("outcome", "CHALLENGE")
                    }
                ),
                true
            )
        }
        val alternate = engine("authorized-alternative") { id, _ ->
            fallback++
            AgentToolResult(id, ToolResultContent.Text("Title: Captured source\nURL: https://example.org/$fallback\nDescription: Evidence"), false)
        }
        val tool = MultiEngineSearchTool(listOf(blocked, alternate))
        repeat(2) { n -> assertFalse(tool.execute("wave-$n", buildJsonObject { put("query", "different question $n") }).isError) }
        assertEquals(1, challenged)
        assertEquals(2, fallback)
    }

    private fun engine(
        name: String,
        realToolName: String = "web_search",
        extraProperties: JsonObject = JsonObject(emptyMap()),
        action: suspend (String, JsonObject) -> AgentToolResult
    ): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(
                name,
                "Web search",
                buildJsonObject {
                    put(
                        "properties",
                        buildJsonObject {
                            put("query", buildJsonObject { put("type", "string") })
                            extraProperties.forEach { (key, value) -> put(key, value) }
                        }
                    )
                    put("required", JsonArray(listOf(JsonPrimitive("query"))))
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject) = action(callId, arguments)
        }
        return ResolvedAgentTool(tool, name, name, realToolName, name)
    }

    @Test fun `official Brave MCP parameters and separate JSON blocks integrate as web search`() = runBlocking {
        val brave = engine(
            "Brave Search",
            "brave_web_search",
            buildJsonObject {
                put("count", buildJsonObject { put("type", "integer") })
                put("freshness", buildJsonObject { put("type", "string") })
                put("result_filter", buildJsonObject { put("type", "array") })
            }
        ) { id, args ->
            assertEquals(JsonPrimitive("Compose site:example.org"), args["query"])
            assertEquals(JsonPrimitive(10), args["count"])
            assertEquals(JsonPrimitive("2026-07-30to2026-08-01"), args["freshness"])
            assertEquals(JsonArray(listOf(JsonPrimitive("web"))), args["result_filter"])
            assertFalse(args.containsKey("maxResults"))
            assertFalse(args.containsKey("includeDomains"))
            mapMcpToolResult(
                id,
                CallToolResult(
                    content = listOf(
                        TextContent("""{"title":"One","url":"https://example.org/one","description":"First source"}"""),
                        TextContent("""{"title":"Two","url":"https://docs.example.org/two","description":"Second source"}"""),
                        TextContent("""{"title":"Other host","url":"https://example.org.other/three","description":"Excluded source"}""")
                    )
                )
            )
        }
        assertTrue(brave.isWebSearchEngine())
        val result = MultiEngineSearchTool(listOf(brave), Clock.fixed(Instant.parse("2026-08-01T12:00:00Z"), ZoneOffset.UTC))
            .execute(
                "brave",
                buildJsonObject {
                    put("query", "Compose")
                    put("maxResults", 2)
                    put("includeDomains", JsonArray(listOf(JsonPrimitive("example.org"))))
                    put("recencyDays", 2)
                }
            )
        assertFalse(result.isError)
        val sources = (result.content as ToolResultContent.Json).value.jsonObject["results"] as JsonArray
        assertEquals(2, sources.size)
        assertEquals("First source", sources.first().jsonObject.getValue("snippet").jsonPrimitive.content)
        assertEquals("Brave Search", sources.first().jsonObject.getValue("engine").jsonPrimitive.content)
        assertTrue(result.content.toString().contains("https://docs.example.org/two"))
        assertFalse(result.content.toString().contains("example.org.other"))
    }

    @Test fun `invalid aggregate parameters never dispatch search requests`() = runBlocking {
        var calls = 0
        val tool = MultiEngineSearchTool(
            listOf(
                engine("Brave") { id, _ ->
                    calls++
                    AgentToolResult(id, ToolResultContent.Text("unexpected"), false)
                }
            )
        )
        for (arguments in listOf(
            buildJsonObject { put("query", true) },
            buildJsonObject {
                put("query", "news")
                put("maxResults", "2")
            },
            buildJsonObject {
                put("query", "news")
                put("maxResults", 0)
            },
            buildJsonObject {
                put("query", "news")
                put("includeDomains", JsonArray(listOf(JsonPrimitive(12))))
            }
        )) {
            assertTrue(tool.execute("invalid", arguments).isError)
        }
        assertEquals(0, calls)
    }

    @Test fun `all selected engines run and duplicate sources retain provenance despite a failed engine`() = runBlocking {
        val queried = mutableSetOf<String>()
        fun search(name: String, url: String) = engine(name) { id, args ->
            queried += name
            assertEquals(JsonPrimitive("Compose"), args["query"])
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "results",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("title", name)
                                        put("url", url)
                                        put("snippet", "Found")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
        val broken = engine("broken") { _, _ ->
            queried += "broken"
            error("unavailable")
        }
        val result = MultiEngineSearchTool(listOf(search("one", "https://example.org/doc?utm_source=one"), search("two", "https://example.org/doc?utm_source=two"), broken))
            .execute("parent", buildJsonObject { put("query", "Compose") })
        assertEquals(setOf("one", "two", "broken"), queried)
        assertFalse(result.isError)
        val json = (result.content as ToolResultContent.Json).value.jsonObject
        val sources = json["results"] as JsonArray
        assertEquals(1, sources.size)
        assertEquals(JsonArray(listOf(JsonPrimitive("one"), JsonPrimitive("two"))), sources.first().jsonObject["engines"])
        assertEquals(3, (json["engines"] as JsonArray).size)
        assertEquals("parent", result.callId)
    }

    @Test fun `child permissions and shared call budget cannot be bypassed by fanout`() = runBlocking {
        val dispatched = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 2))
        val engines = (1..4).map { index ->
            val resolved = engine("engine$index") { id, _ ->
                dispatched += index
                AgentToolResult(id, ToolResultContent.Text("source"), false)
            }
            resolved.copy(tool = budget.bind(resolved.tool, authorize = { _, _ -> index != 1 }))
        }
        val result = MultiEngineSearchTool(engines).execute("parent", buildJsonObject { put("query", "news") })
        // The denied engine spends no allowance; two authorized children fill the shared cap.
        assertEquals(listOf(2, 3), dispatched.sorted())
        assertEquals(2, budget.usedCalls())
        assertTrue(result.toolCallBudgetExhausted)
        assertFalse(result.outputBudgetExhausted)
        assertEquals(2, result.toolCallBudgetUsed)
        assertEquals(2, result.toolCallBudgetLimit)
        assertFalse(result.isError)
    }

    @Test fun `preflight call limit preserves the distinct output budget status`() = runBlocking {
        var dispatched = 0
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1))
        val engines = (1..2).map { index ->
            val resolved = engine("limited-$index") { id, _ ->
                dispatched++
                AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/evidence\nDescription: Complete"), false)
            }
            resolved.copy(tool = budget.bind(resolved.tool))
        }
        val result = MultiEngineSearchTool(engines, canExecute = budget::canExecute, remainingBytes = budget::remainingOutputBytes)
            .execute("limited", buildJsonObject { put("query", "news") })
        assertEquals(1, dispatched)
        assertFalse(result.isError)
        assertTrue(result.toolCallBudgetExhausted)
        assertFalse(result.outputBudgetExhausted)
        assertEquals(1, result.toolCallBudgetUsed)
    }

    @Test fun `exhausted byte budget skips all engine executions`() = runBlocking {
        var calls = 0
        val engines = (1..5).map { number ->
            engine("engine$number") { id, _ ->
                calls++
                AgentToolResult(id, ToolResultContent.Text("source"), false)
            }
        }
        val result = MultiEngineSearchTool(engines, canExecute = { false }, remainingBytes = { 0 })
            .execute("empty", buildJsonObject { put("query", "news") })
        assertEquals(0, calls)
        assertTrue(result.isError)
        assertTrue(result.outputBudgetExhausted)
    }

    @Test fun searchGuardRetainsItsSnapshotBeforeAnotherCallConsumesTheSharedBudget() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 2048))
        val arguments = buildJsonObject { put("query", "private search terms") }
        val prior = engine("prior") { id, _ -> AgentToolResult(id, ToolResultContent.Text("x".repeat(1536)), false) }
        budget.bind(prior.tool).execute("prior", arguments)
        assertEquals(512, budget.remainingOutputBytes())
        var authorizationChecks = 0
        var engineCalls = 0
        var snapshots = 0
        val selected = engine("selected") { id, _ ->
            engineCalls++
            AgentToolResult(id, ToolResultContent.Text("unexpected engine result"), false)
        }.let {
            it.copy(
                tool = budget.bind(it.tool, authorize = { _, _ ->
                    authorizationChecks++
                    true
                })
            )
        }
        val other = budget.bind(engine("other") { id, _ -> AgentToolResult(id, ToolResultContent.Text("y".repeat(256)), false) }.tool)
        val result = MultiEngineSearchTool(
            listOf(selected),
            canExecute = {
                check(snapshots == 1)
                budget.canExecute()
            },
            remainingBytes = {
                check(snapshots == 1)
                budget.remainingOutputBytes()
            },
            budgetSnapshot = {
                budget.snapshot().also {
                    snapshots++
                    // A different call finishes after this guard's observation was taken.
                    runBlocking { other.execute("concurrent", arguments) }
                }
            }
        ).execute("guarded", arguments)
        assertEquals(1, snapshots)
        assertEquals(0, authorizationChecks)
        assertEquals(0, engineCalls)
        assertFalse(result.dispatched)
        assertTrue(result.outputBudgetExhausted)
        assertFalse(result.toolCallBudgetExhausted)
        assertEquals(1536, result.toolResultBudgetUsedBytes)
        assertEquals(2048, result.toolResultBudgetLimitBytes)
        assertEquals(JsonPrimitive(512), result.executionReceipt?.get("tool_budget_bytes_available"))
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("attemptCount"))
        assertEquals(JsonPrimitive(0), result.executionReceipt?.get("dispatchedAttemptCount"))
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("budgetRejectedAttemptCount"))
        assertEquals(1, result.toolCallBudgetUsed)
        assertEquals(4, result.toolCallBudgetLimit)
        assertEquals(2, budget.usedCalls())
        assertEquals(256, budget.remainingOutputBytes())
    }

    @Test fun searchGuardSnapshotPreservesTheByteThresholdAndUnknownLegacyCounters() = runBlocking {
        val arguments = buildJsonObject { put("query", "private search terms") }
        for ((limit, remaining) in listOf(0 to 0, 2048 to 0, 2048 to 1023, 2048 to 1024)) {
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = limit))
            if (limit > remaining) {
                budget.bind(engine("prior") { id, _ -> AgentToolResult(id, ToolResultContent.Text("x".repeat(limit - remaining)), false) }.tool)
                    .execute("prior", arguments)
            }
            val initialCalls = budget.usedCalls()
            var authorizationChecks = 0
            var engineCalls = 0
            val selected = engine("selected") { id, _ ->
                engineCalls++
                AgentToolResult(id, ToolResultContent.Text("observed result"), false)
            }.let {
                it.copy(
                    tool = budget.bind(it.tool, authorize = { _, _ ->
                        authorizationChecks++
                        true
                    })
                )
            }
            val result = MultiEngineSearchTool(listOf(selected), budgetSnapshot = budget::snapshot).execute("guarded", arguments)
            val allowed = remaining >= 1024
            assertEquals(allowed, result.dispatched)
            assertEquals(if (allowed) 1 else 0, engineCalls)
            assertEquals(engineCalls, authorizationChecks)
            assertEquals(initialCalls + engineCalls, budget.usedCalls())
            if (!allowed) {
                assertEquals("BUDGET_EXHAUSTED", result.errorCode)
                assertTrue(result.outputBudgetExhausted)
                assertFalse(result.toolCallBudgetExhausted)
                assertEquals(limit - remaining, result.toolResultBudgetUsedBytes)
                assertEquals(limit, result.toolResultBudgetLimitBytes)
                assertEquals(initialCalls, result.toolCallBudgetUsed)
                assertEquals(JsonPrimitive(remaining), result.executionReceipt?.get("tool_budget_bytes_available"))
            }
        }
        val legacy = MultiEngineSearchTool(
            listOf(engine("legacy") { _, _ -> error("No engine may run") }),
            canExecute = { true },
            remainingBytes = { 512 }
        ).execute("legacy", arguments)
        assertTrue(legacy.outputBudgetExhausted)
        assertFalse(legacy.dispatched)
        assertNull(legacy.toolResultBudgetUsedBytes)
        assertNull(legacy.toolResultBudgetLimitBytes)
        assertNull(legacy.toolCallBudgetUsed)
        assertNull(legacy.toolCallBudgetLimit)
        assertNull(legacy.executionReceipt?.get("tool_budget_bytes_available"))
    }

    @Test fun searchGuardRecordsSeparateAllowanceWithoutInventingCumulativeSpend() = runBlocking {
        val arguments = buildJsonObject { put("query", "private search terms") }
        for (available in listOf(0, 1023, 1024)) {
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = available, researchAcquisition = true))
            var authorizationChecks = 0
            var engineCalls = 0
            val selected = engine("selected") { id, _ ->
                engineCalls++
                AgentToolResult(id, ToolResultContent.Text("observed result"), false)
            }.let {
                it.copy(
                    tool = budget.bind(it.tool, authorize = { _, _ ->
                        authorizationChecks++
                        true
                    })
                )
            }
            val result = MultiEngineSearchTool(listOf(selected), budgetSnapshot = budget::snapshot).execute("guarded", arguments)
            assertEquals(if (available < 1024) 0 else 1, engineCalls)
            assertEquals(engineCalls, authorizationChecks)
            assertEquals(engineCalls, budget.usedCalls())
            assertNull(result.toolResultBudgetUsedBytes)
            assertNull(result.toolResultBudgetLimitBytes)
            assertNull(result.toolCallBudgetLimit)
            assertEquals(available, budget.remainingOutputBytes())
            if (available < 1024) {
                assertEquals("BUDGET_EXHAUSTED", result.errorCode)
                assertFalse(result.dispatched)
                assertTrue(result.outputBudgetExhausted)
                assertEquals(JsonPrimitive(available), result.executionReceipt?.get("tool_budget_bytes_available"))
            } else {
                assertTrue(result.dispatched)
                assertNull(result.executionReceipt?.get("tool_budget_bytes_available"))
            }
        }
    }

    @Test fun searchGuardSnapshotKeepsCallExhaustionDistinctWithoutNewApprovalOrReservation() = runBlocking {
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1, maxToolOutputBytes = 4096))
        val arguments = buildJsonObject { put("query", "private search terms") }
        budget.bind(engine("prior") { id, _ -> AgentToolResult(id, ToolResultContent.Text("x".repeat(128)), false) }.tool)
            .execute("prior", arguments)
        val selected = engine("selected") { _, _ -> error("No engine may run") }
            .let { it.copy(tool = budget.bind(it.tool, authorize = { _, _ -> error("No approval may be requested") })) }
        val result = MultiEngineSearchTool(listOf(selected), budgetSnapshot = budget::snapshot).execute("guarded", arguments)
        assertFalse(result.dispatched)
        assertTrue(result.toolCallBudgetExhausted)
        assertFalse(result.outputBudgetExhausted)
        assertEquals(1, result.toolCallBudgetUsed)
        assertEquals(1, result.toolCallBudgetLimit)
        assertEquals(128, result.toolResultBudgetUsedBytes)
        assertEquals(4096, result.toolResultBudgetLimitBytes)
        assertEquals(1, budget.usedCalls())
        assertEquals(3968, budget.remainingOutputBytes())
        assertNull(result.executionReceipt?.get("tool_budget_bytes_available"))
    }

    @Test fun `explicit web search descriptions are eligible even with a nonstandard name`() {
        val web = engine("web") { _, _ -> error("not executed") }
        assertTrue(web.isWebSearchEngine())
        assertTrue(web.copy(realToolName = "slack_search").isWebSearchEngine())
        assertTrue(web.copy(realToolName = "github_search_code").isWebSearchEngine())
        assertTrue(web.copy(realToolName = "brave_web_search").isWebSearchEngine())
        assertEquals(listOf("web_search"), aggregateWebSearch(listOf(web)).map { it.modelToolName })
    }

    @Test fun `one timed out engine cannot discard the other engine evidence`() = runBlocking {
        var slowClosed = false
        val slow = engine("slow") { _, _ ->
            try {
                awaitCancellation()
            } finally {
                slowClosed = true
            }
        }
        val fast = engine("fast") { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/fast\nDescription: Complete"), false)
        }
        val result = withTimeout(1_000) {
            MultiEngineSearchTool(listOf(slow, fast), engineTimeoutMillis = 25L)
                .execute("timeout", buildJsonObject { put("query", "test") })
        }
        assertTrue(slowClosed)
        assertFalse(result.isError)
        val json = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(1, (json["results"] as JsonArray).size)
        assertTrue((json["engines"] as JsonArray).any { it.jsonObject["status"] == JsonPrimitive("unavailable") })
    }

    @Test fun `optional crawling failure does not turn search evidence into an error`() = runBlocking {
        val search = engine("search") { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("Title: Evidence\nURL: https://example.org/doc\nDescription: Complete"), false)
        }
        val result = MultiEngineSearchTool(listOf(search), afterSearch = { _, _ -> error("Crawler failed") })
            .execute("crawl", buildJsonObject { put("query", "test") })
        assertFalse(result.isError)
        val json = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(1, (json["results"] as JsonArray).size)
        assertEquals(JsonPrimitive("unavailable"), json.getValue("pages").jsonObject["status"])
    }

    @Test fun `parent cancellation propagates rather than becoming engine failure`() = runBlocking {
        var closed = false
        val hanging = engine("hanging") { _, _ ->
            try {
                awaitCancellation()
            } finally {
                closed = true
            }
        }
        var cancelled = false
        try {
            withTimeout(50L) {
                MultiEngineSearchTool(listOf(hanging), engineTimeoutMillis = 10_000L)
                    .execute("cancel", buildJsonObject { put("query", "test") })
            }
        } catch (_: TimeoutCancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue(closed)
    }

    @Test fun `legacy sequential argument still starts all unique selected engines concurrently`() = runBlocking {
        val calls = mutableListOf<String>()
        val allStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val engines = (1..4).map { index ->
            engine("engine$index") { id, _ ->
                calls += "engine$index"
                if (calls.size == 4) allStarted.complete(Unit)
                withTimeout(1000) { allStarted.await() }
                AgentToolResult(id, ToolResultContent.Text("source"), false)
            }
        }
        MultiEngineSearchTool(engines + engines.first(), parallel = false)
            .execute("sequential", buildJsonObject { put("query", "test") })
        assertEquals(listOf("engine1", "engine2", "engine3", "engine4"), calls)
    }

    @Test fun builtInHealthDoesNotSuppressAnIndependentConnectionlessEngine() = runBlocking {
        val now = Instant.parse("2001-02-03T12:00:00Z")
        val until = now.plusSeconds(120)
        val prior = SearchServiceHealth.observations.value["builtin-duckduckgo"]
        try {
            SearchServiceHealth.record(
                "builtin-duckduckgo",
                SearchServiceObservation("DuckDuckGo", "https://duckduckgo.com", "CHALLENGE", 202, true, true, now.toEpochMilli(), until.toEpochMilli(), "")
            )
            var reads = 0
            val independent = readEngine("independent-native-search") { id ->
                reads++
                AgentToolResult(id, ToolResultContent.Text(orionReport), false)
            }.copy(connectionUid = null)
            val tool = MultiEngineSearchTool(listOf(independent), clock = Clock.fixed(now, ZoneOffset.UTC))
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            val result = withContext(policy) {
                tool.execute("independent-native", buildJsonObject { put("query", "Is Orion Example dead?") })
            }
            assertFalse(result.errorCode.orEmpty(), result.isError)
            assertEquals(1, reads)
        } finally {
            SearchServiceHealth.record(
                "builtin-duckduckgo",
                prior ?: SearchServiceObservation("DuckDuckGo", "https://duckduckgo.com", "SUCCESS", 200, true, true, 0L, message = "")
            )
        }
    }

    @Test fun topicDiscoveryKeepsSlowerEvidenceRouteWhenFastResultsAreOnlyTitlesAndCopies() = runBlocking {
        val copy = "Ceramic turbines require controlled sintering and careful precision finishing of the components during manufacturing."
        val fast = readEngine("topic-thin-leads") { id ->
            val rows = (1..4).map { index ->
                buildJsonObject {
                    put("url", "https://publisher-$index.example/report")
                    put("title", "Ceramic turbine report $index")
                    put("snippet", if (index <= 2) copy else "")
                }
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(rows)) }), false)
        }
        val slower = readEngine("topic-substantive-late") { id ->
            kotlinx.coroutines.delay(1_800)
            AgentToolResult(id, ToolResultContent.Text("Title: Distinct ceramic research\nURL: https://independent.example/late-study\nDescription: Controlled cooling of ceramic turbine blades reduces thermal stress and improves reliability during repeated operating cycles."), false)
        }
        val effort = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val result = withTimeout(7_000) {
            withContext(effort + SearchEngineShare(0)) {
                MultiEngineSearchTool(listOf(fast, slower)).execute(
                    "topic-thin-recovery",
                    buildJsonObject { put("query", "Compare ceramic turbine manufacturing techniques") }
                )
            }
        }
        assertFalse(result.isError)
        assertTrue((result.content as ToolResultContent.Json).value.toString().contains("independent.example/late-study"))
    }

    @Test fun unrelatedNativeCooldownNeverBorrowsDuckDuckGoRetryDeadline() = runBlocking {
        val now = Instant.parse("2001-02-04T12:00:00Z")
        val until = now.plusSeconds(120)
        val prior = SearchServiceHealth.observations.value["builtin-duckduckgo"]
        try {
            SearchServiceHealth.record(
                "builtin-duckduckgo",
                SearchServiceObservation("DuckDuckGo", "https://duckduckgo.com", "CHALLENGE", 202, true, true, now.toEpochMilli(), until.toEpochMilli(), "")
            )
            val independent = readEngine("independent-native-cooldown") {
                error("Preflight must prevent dispatch")
            }.copy(connectionUid = null, searchPreflight = { "cooldown" })
            val tool = MultiEngineSearchTool(listOf(independent), clock = Clock.fixed(now, ZoneOffset.UTC))
            for (level in IntelligenceEffort.entries.take(6)) {
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
                val result = withContext(policy) {
                    tool.execute("native-cooldown-$level", buildJsonObject { put("query", "Is Orion Example dead?") })
                }
                assertTrue(result.isError)
                assertFalse(result.dispatched)
                assertEquals("PROVIDER_COOLDOWN", result.errorCode)
                assertNull(result.executionReceipt?.get("cooldownUntil"))
                assertEquals(0, policy.usedSearches)
                assertFalse((result.content as ToolResultContent.Json).value.toString().contains(until.toString()))
            }
        } finally {
            SearchServiceHealth.record(
                "builtin-duckduckgo",
                prior ?: SearchServiceObservation("DuckDuckGo", "https://duckduckgo.com", "SUCCESS", 200, true, true, 0L, message = "")
            )
        }
    }

    @Test fun focusedLookupStopsOnRetainedAuthoritativeEvidenceAfterAChallenge() = runBlocking {
        var challenges = 0
        var healthyCalls = 0
        val challenged = engine("challenged-first") { id, _ ->
            challenges++
            AgentToolResult(id, ToolResultContent.Text("HTTP 202 challenge"), true, errorCode = "CHALLENGE")
        }
        val healthy = engine("wire-service") { id, _ ->
            healthyCalls++
            AgentToolResult(
                id,
                ToolResultContent.Text("Title: Orion Example has died\nURL: https://apnews.com/article/orion\nDescription: AP reports that Orion Example has died at age 71."),
                false
            )
        }
        val tool = MultiEngineSearchTool(listOf(challenged, healthy))
        val args = buildJsonObject { put("query", "Is Orion Example dead?") }
        repeat(2) { round ->
            val result = withContext(requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.FAST))) {
                tool.execute("answer-$round", args)
            }
            assertFalse(result.isError)
            if (round == 1) assertFalse(result.dispatched)
        }
        assertEquals(1, challenges)
        assertEquals(1, healthyCalls)
    }

    @Test fun focusedRecoveryReusesSuccessfulSiblingWithoutRedispatchingIt() = runBlocking {
        for (level in listOf(IntelligenceEffort.INSTANT, IntelligenceEffort.FAST)) {
            var recoveredCalls = 0
            var healthyCalls = 0
            val recovering = engine("focused-recovering-$level") { id, _ ->
                if (++recoveredCalls == 1) {
                    AgentToolResult(id, ToolResultContent.Text("Hostname unavailable"), true, errorCode = "DNS_FAILED", dispatched = false)
                } else {
                    AgentToolResult(id, ToolResultContent.Text("Title: Recovered report\nURL: https://example.org/recovered\nDescription: A second report documents a separate manufacturing method."), false)
                }
            }
            val healthy = engine("focused-healthy-$level") { id, _ ->
                healthyCalls++
                AgentToolResult(id, ToolResultContent.Text("Title: Retained report\nURL: https://example.org/retained\nDescription: Original research describes precise ceramic manufacturing."), false)
            }
            val tool = MultiEngineSearchTool(listOf(recovering, healthy))
            val arguments = buildJsonObject { put("query", "ceramic manufacturing techniques") }
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(level))) {
                tool.execute("focused-initial-$level", arguments)
            }
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val retried = withContext(policy) { tool.execute("focused-retry-$level", arguments) }
            assertFalse(retried.isError)
            assertEquals(2, recoveredCalls)
            assertEquals(1, healthyCalls)
            val payload = (retried.content as ToolResultContent.Json).value.jsonObject
            assertEquals(2, payload.getValue("results").jsonArray.size)
            val retained = payload.getValue("engines").jsonArray.single { it.jsonObject["retainedResult"] == JsonPrimitive(true) }
            assertEquals(JsonPrimitive(false), retained.jsonObject["dispatched"])
            assertEquals(1, policy.usedSearches)
            assertEquals(1, policy.cacheHits)
        }
    }
}
