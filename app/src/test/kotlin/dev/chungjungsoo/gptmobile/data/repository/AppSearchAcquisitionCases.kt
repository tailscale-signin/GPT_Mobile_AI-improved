package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.MultiEngineSearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/** Shared executable cases: only trace persistence is supplied by the Android/JVM test boundary. */
internal class AppSearchAcquisitionCases(private val trace: () -> ToolTraceSession) {
    suspend fun authorizedReaderSurvivesProviderSchemaDeferralAndOwnsAcquisition() {
        val dispatches = mutableListOf<String>()
        var reads = 0
        var aggregateCrawls = 0
        val engines = (1..3).map { index ->
            tool("owner-engine-$index", "web_search") { id, _ ->
                dispatches += "engine-$index"
                when (index) {
                    1 -> AgentToolResult(id, ToolResultContent.Text("Service unavailable"), true, errorCode = "UNAVAILABLE")
                    2 -> result(id, emptyList())
                    else -> result(id, listOf(source("https://apnews.com/article/orion")))
                }
            }
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val aggregate = MultiEngineSearchTool(engines, policy = SearchMergePolicy(reuseIdenticalRequests = false), afterSearch = { _, _ ->
            aggregateCrawls++
            buildJsonObject {}
        })
        val nativeReader = reader { id, _ ->
            assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
            reads++
            AgentToolResult(id, ToolResultContent.Text("Orion Example has died at age 71, according to his family. This is the reported source passage."), false)
        }
        val state = AppSearchContext()
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(ResolvedAgentTool(aggregate, null, "Aggregate", "web_search", "web_search")),
                trace(),
                "reader-owner",
                22_000,
                {},
                policy,
                pageReaders = listOf(nativeReader)
            )
        }
        assertTrue(dispatches.contains("engine-3"))
        assertEquals(0, aggregateCrawls)
        assertEquals(1, reads)
        assertEquals(1, policy.usedPages)
        assertEquals(1, state.evidenceReceipt?.pagesRead)
        assertTrue(requireNotNull(state.evidenceReceipt).verificationSearches > 0)
        assertTrue(requireNotNull(policy.receipt().effectiveEngineLimit) >= policy.usedSearches)
        assertTrue(requireNotNull(evidence).contains("Page excerpt: Orion Example has died"))
        assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
        assertTrue("CORROBORATING_PUBLISHER_MISSING" in requireNotNull(state.evidenceReceipt).unresolvedReasons)
        assertEquals("NOT_ESTABLISHED_BY_ACQUISITION", state.evidenceReceipt?.factualVerification)
    }

    suspend fun insufficientFocusedLookupsReachHealthyThirdEngineWithinSharedEffort() {
        for (effort in listOf(IntelligenceEffort.INSTANT, IntelligenceEffort.PRO)) {
            val attempts = mutableListOf<Int>()
            val engines = (1..4).map { index ->
                tool("fallback-$effort-$index", "web_search") { id, _ ->
                    attempts += index
                    result(id, if (index < 3) emptyList() else listOf(source("https://apnews.com/third", "Orion Example has died at age 71, according to his family.")))
                }
            }
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val result = withContext(policy) {
                MultiEngineSearchTool(engines).execute("fallback-$effort", buildJsonObject { put("query", "Is Orion Example dead?") })
            }
            assertEquals(if (effort == IntelligenceEffort.PRO) listOf(1, 2, 3) else listOf(1, 2), attempts)
            assertEquals(attempts.size, policy.usedSearches)
            if (effort == IntelligenceEffort.PRO) assertFalse(result.isError)
            assertEquals(minOf(4, policy.dispatches), policy.receipt().effectiveEngineLimit)
        }
    }

    suspend fun adequateFocusedEvidenceAvoidsUnneededWorkAtEveryEffort() {
        for (effort in IntelligenceEffort.entries) {
            var attempts = 0
            var unusedCalls = 0
            val aggregate = MultiEngineSearchTool(
                listOf(
                    tool("adequate-$effort", "web_search") { id, _ ->
                        attempts++
                        result(id, listOf(source("https://weather.gc.ca/adequate", "Toronto weather currently sunny with a temperature of 20°C.")))
                    },
                    tool("unneeded-$effort", "web_search") { _, _ ->
                        unusedCalls++
                        error("Unneeded second engine")
                    }
                ),
                afterSearch = { _, _ ->
                    unusedCalls++
                    buildJsonObject {}
                }
            )
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Current weather in Toronto?", platformType = null)),
                    listOf(ResolvedAgentTool(aggregate, null, "Aggregate", "web_search", "web_search")),
                    trace(),
                    "adequate-$effort",
                    8_000,
                    {},
                    policy,
                    pageReaders = listOf(
                        reader { _, _ ->
                            unusedCalls++
                            error("Unneeded reader")
                        }
                    )
                )
            }
            assertNotNull(evidence)
            assertEquals(effort.title, 1, attempts)
            assertEquals(effort.title, 0, unusedCalls)
            assertEquals(effort.title, 0, state.evidenceReceipt?.pagesRead)
            assertEquals(effort.title, "SUFFICIENT_EVIDENCE_PREVIEW", state.evidenceReceipt?.completionReason)
        }
    }

    suspend fun aggregatePreservesDeclaredSourceOriginForAcquisitionAssessment() {
        val sources = listOf(
            source("https://publisher-a.example/news"),
            JsonObject(source("https://publisher-b.example/reprint") + ("originalUrl" to JsonPrimitive("https://publisher-a.example/news")))
        )
        val state = AppSearchContext()
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.BALANCED))
        withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search the web for battery research", platformType = null)),
                listOf(aggregateSearch("preserved-origin", sources)),
                trace(),
                "preserved-origin",
                8_000,
                {},
                policy,
                pageReaders = emptyList()
            )
        }
        assertEquals(2, state.evidenceReceipt?.sourceCount)
        assertEquals(1, state.evidenceReceipt?.publisherCount)
    }

    suspend fun appOwnsLegacyAcquisitionWithoutAnEffortOverride() {
        var aggregateReads = 0
        var appReads = 0
        val aggregate = MultiEngineSearchTool(
            listOf(tool("legacy-owner", "web_search") { id, _ -> result(id, listOf(source("https://example.org/legacy"))) }),
            afterSearch = { _, _ ->
                aggregateReads++
                buildJsonObject {}
            }
        )
        val evidence = AppAssistedSearch.prepare(
            listOf(MessageV2(content = "Search the web for battery research", platformType = null)),
            listOf(ResolvedAgentTool(aggregate, null, "Aggregate", "web_search", "web_search")),
            trace(),
            "legacy-owner",
            8_000,
            {},
            pageReaders = listOf(
                reader { id, _ ->
                    appReads++
                    AgentToolResult(id, ToolResultContent.Text("A source passage about battery research."), false)
                }
            )
        )
        assertEquals(0, aggregateReads)
        assertEquals(1, appReads)
        assertTrue(requireNotNull(evidence).contains("A source passage about battery research."))
    }

    suspend fun taskSensitiveDepthGrowsAndStopsAfterEnoughEvidence() {
        for ((effort, pages) in listOf(IntelligenceEffort.BALANCED to 2, IntelligenceEffort.DEEP to 2, IntelligenceEffort.PRO to 3)) {
            val initial = (1..6).map { source("https://publisher$it.example/article", "Technology comparison preview $it") }
            var reads = 0
            val search = aggregateSearch("depth-$effort", initial)
            val reader = reader { id, _ ->
                assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
                reads++
                AgentToolResult(id, ToolResultContent.Text("Battery comparison evidence from the full source. ".repeat(100)), false)
            }
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery technologies", platformType = null)),
                    listOf(search),
                    trace(),
                    "depth-$effort",
                    22_000,
                    {},
                    policy,
                    pageReaders = listOf(reader)
                )
            }
            assertNotNull(evidence)
            assertEquals(effort.title, pages, reads)
            assertEquals(effort.title, pages, policy.usedPages)
            assertEquals(effort.title, "EVIDENCE_READY_FOR_REVIEW", state.evidenceReceipt?.evidenceStatus)
        }
    }

    suspend fun constrainedPageBudgetCannotBecomeACompletedBroadInvestigation() {
        val sources = (1..5).map { source("https://budget$it.example/analysis", "A source preview.") }
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 1, 5, 1_000)
        val state = AppSearchContext()
        var reads = 0
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search the web and compare battery technologies", platformType = null)),
                listOf(aggregateSearch("limited-investigation", sources)),
                trace(),
                "limited-investigation",
                8_000,
                {},
                policy,
                pageReaders = listOf(
                    reader { id, _ ->
                        assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
                        reads++
                        AgentToolResult(id, ToolResultContent.Text("A readable source passage about battery technology."), false)
                    }
                )
            )
        }
        assertEquals(1, reads)
        assertEquals(1, policy.usedPages)
        assertEquals(1, policy.receipt().effectivePageLimit)
        assertEquals(3, state.evidenceReceipt?.requiredPageReads)
        assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
        assertEquals(evidence, state.preparedEvidence)
    }

    suspend fun readFailuresAndBudgetStopsRemainExplicitEvidenceGaps() {
        for (failure in listOf("PERMISSION_DENIED", "PAGE_EFFORT_EXHAUSTED", "CHALLENGE")) {
            val sources = (1..3).map { source("https://apnews.com/failure-$it") }
            val search = aggregateSearch("failed-reader-$failure", sources)
            var reads = 0
            val reader = reader { id, _ ->
                reads++
                AgentToolResult(
                    id,
                    ToolResultContent.Text(if (failure == "CHALLENGE") "Please enable cookies and enable javascript to continue." else "Reading not allowed."),
                    failure != "CHALLENGE",
                    errorCode = failure.takeUnless { it == "CHALLENGE" },
                    dispatched = failure == "CHALLENGE"
                )
            }
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(search),
                    trace(),
                    "failed-reader-$failure",
                    22_000,
                    {},
                    policy,
                    pageReaders = listOf(reader)
                )
            }
            assertNotNull(evidence)
            assertEquals(0, state.evidenceReceipt?.pagesRead)
            assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
            assertTrue(requireNotNull(state.evidenceReceipt).unresolvedReasons.contains("PAGE_EVIDENCE_MISSING"))
            assertEquals(if (failure == "CHALLENGE") 3 else 1, reads)
            assertTrue(requireNotNull(evidence).contains("Title only; page not read."))
        }
    }

    suspend fun unavailableReaderDoesNotClaimReadOrIndependentVerification() {
        val sources = (1..10).map { source("https://apnews.com/unread-$it") }
        val state = AppSearchContext()
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(aggregateSearch("absent-reader", sources)),
                trace(),
                "absent-reader",
                22_000,
                {},
                policy,
                pageReaders = emptyList()
            )
        }
        assertEquals(1, state.evidenceReceipt?.publisherCount)
        assertEquals(0, state.evidenceReceipt?.pagesRead)
        assertEquals("READER_UNAVAILABLE", state.evidenceReceipt?.completionReason)
        assertEquals(0, policy.receipt().effectivePageLimit)
        assertTrue(requireNotNull(evidence).contains("do not describe the answer as independently verified"))
    }

    suspend fun offlineRequestCannotReachAggregateOrReader() {
        for (allowed in listOf(false, true)) {
            val forbidden = tool("offline", "web_search") { _, _ -> error("Offline task dispatched search") }
            val aggregate = MultiEngineSearchTool(listOf(forbidden))
            val events = mutableListOf<ApiState>()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, searchAllowed = allowed))
            val evidence = withContext(policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = if (allowed) "Do not search the web. Is Orion Example dead?" else "Is Orion Example dead?", platformType = null)),
                    listOf(ResolvedAgentTool(aggregate, null, "Aggregate", "web_search", "web_search")),
                    trace(),
                    "offline",
                    22_000,
                    events::add,
                    policy,
                    pageReaders = listOf(reader { _, _ -> error("Offline task dispatched reader") })
                )
            }
            assertEquals(null, evidence)
            assertEquals(0, policy.usedSearches)
            assertEquals(0, policy.usedPages)
            assertTrue(events.isEmpty())
        }
    }

    fun contextFittingUsesRequestedSourceLimitAndDeeperPassages() {
        val sourceText = "Battery testing includes temperature, cycle life, energy density and safety. ".repeat(80)
        val short = AppAssistedSearch.pageExcerpt("compare battery testing", sourceText)
        val long = AppAssistedSearch.pageExcerpt("compare battery testing", sourceText, 3600)
        assertTrue(long.length > short.length)
        val sources = (1..12).map { source("https://publisher$it.example/article", "A retained evidence preview.") }
        val evidence = AppAssistedSearch.compactEvidence("Compare batteries", sources, 22_000, 20)
        assertTrue(evidence.contains("https://publisher12.example/article"))
        assertTrue(evidence.length <= 22_000)
        val readSources = sources.mapIndexed { index, source ->
            if (index < 3) JsonObject(source + ("pageText" to JsonPrimitive(long))) else source
        }
        val detailed = AppAssistedSearch.compactEvidence("Compare batteries", readSources, 22_000, 20)
        assertTrue(detailed.length > 10_000)
        assertTrue(detailed.length <= 22_000)
        assertTrue(detailed.contains("https://publisher12.example/article"))
    }

    fun evidenceCharacterAllowanceHonorsUtf8AndContextCeilings() {
        val expected = listOf(3600, 4800, 8000, 14_000, 22_000)
        IntelligenceEffort.entries.forEachIndexed { index, effort ->
            assertEquals(expected[index], AppAssistedSearch.evidenceCharacterBudget(effort, 100_000))
            val budget = AppAssistedSearch.evidenceCharacterBudget(effort, 6000)
            assertEquals(2000, budget)
            assertTrue("漢".repeat(budget).toByteArray(Charsets.UTF_8).size <= 6000)
            assertEquals(0, AppAssistedSearch.evidenceCharacterBudget(effort, 0))
        }
    }

    suspend fun normalizedRetrievalEnvelopeDeliversSourcesAndCapturedPageEvidence() {
        val sources = (1..5).map { index ->
            buildJsonObject {
                put("url", "https://publisher$index.example/observed")
                put("title", "Project observations")
                put("passage", "The acquired project source documents the requested evidence.")
                put("captureId", "capture-$index")
                put("partial", index == 1)
                if (index == 1) put("pageText", "The actual captured page passage supports the requested project evidence.")
            }
        }
        val search = tool("web_search", "web_search") { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("sources", JsonArray(sources))
                        put("claims", JsonArray(emptyList()))
                    }
                ),
                false
            )
        }
        val state = AppSearchContext()
        val events = mutableListOf<ApiState>()
        val evidence = withContext(state) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search the web for project evidence", platformType = null)),
                listOf(search),
                trace(),
                "normalized-envelope",
                8_000,
                { events += it }
            )
        }
        assertEquals(5, state.sourceCount)
        assertEquals(1, state.evidenceReceipt?.pagesRead)
        assertTrue(requireNotNull(evidence).contains("actual captured page passage"))
        assertFalse(events.any { it is ApiState.Error })
    }

    suspend fun timeoutEmptyResultsAndMalformedSourcesHaveDifferentTerminalFailures() {
        val responses = listOf(
            AgentToolResult("call", ToolResultContent.Text("Timed out"), true, errorCode = "TIMEOUT"),
            result("call", emptyList()),
            AgentToolResult(
                "call",
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("url", "file:///invalid")
                                        put("passage", "not a web source")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        )
        val failures = responses.mapIndexed { index, response ->
            val events = mutableListOf<ApiState>()
            val search = tool("web_search", "web_search") { id, _ -> response.copy(callId = id) }
            val evidence = AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search the web for project evidence", platformType = null)),
                listOf(search),
                trace(),
                "failure-$index",
                8_000,
                { events += it }
            )
            assertEquals(null, evidence)
            events.filterIsInstance<ApiState.Error>().single()
        }
        assertTrue(failures[0].message.contains("time limit"))
        assertEquals(JsonPrimitive("tool_execution"), failures[0].failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("NEW_TURN"), failures[0].failureDetails?.get("retry_scope"))
        assertEquals(JsonPrimitive(true), failures[0].failureDetails?.get("retryable"))
        assertEquals(JsonPrimitive(false), failures[0].failureDetails?.get("automatic_retry"))
        assertEquals(JsonPrimitive("NO_RESULTS"), failures[1].failureDetails?.get("failure_kind"))
        assertEquals("OUTPUT_PROTOCOL_INVALID", failures[2].errorCode)
        assertEquals(JsonPrimitive("retrieval"), failures[2].failureDetails?.get("failed_stage"))
    }

    suspend fun spentSearchAllowanceNeverLooksLikeMissingEnginesOrDispatchesAgain() {
        for (effort in IntelligenceEffort.entries) {
            for (query in listOf("Is Orion Example dead?", "Search the web and compare battery technologies")) {
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
                repeat(policy.dispatches) { assertTrue(policy.reserveSearch()) }
                var calls = 0
                val engine = tool("spent-$effort", "web_search") { _, _ ->
                    calls++
                    error("An exhausted allowance must reject before engine dispatch")
                }
                val aggregate = MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false))
                val result = withContext(policy) {
                    aggregate.execute("spent-$effort", buildJsonObject { put("query", query) })
                }
                assertEquals("SEARCH_EFFORT_EXHAUSTED", result.errorCode)
                assertEquals(0, calls)
                assertEquals(policy.dispatches, policy.usedSearches)
                assertFalse(result.dispatched)
                assertEquals(JsonPrimitive("PRECHECK_REJECTED"), result.executionReceipt?.get("state"))
                assertEquals(JsonPrimitive(0), result.executionReceipt?.get("dispatchedAttemptCount"))
                assertEquals(JsonPrimitive(false), result.executionReceipt?.get("retryable"))
                assertFalse(result.toolCallBudgetExhausted)
                assertFalse(result.outputBudgetExhausted)
            }
        }
    }

    suspend fun searchAllowanceFailureNamesTheLimitAndPreservesTheOriginalCause() {
        val events = mutableListOf<ApiState>()
        val search = tool("web_search", "web_search") { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("Allowance reached"), true, errorCode = "SEARCH_EFFORT_EXHAUSTED", dispatched = false)
        }
        val evidence = AppAssistedSearch.prepare(
            listOf(MessageV2(content = "Search online for Orion", platformType = null)),
            listOf(search),
            trace(),
            "spent-search",
            8_000,
            { events += it }
        )
        val failure = events.filterIsInstance<ApiState.Error>().single()
        assertEquals(null, evidence)
        assertEquals("TOOL_BUDGET_EXHAUSTED", failure.errorCode)
        assertTrue(failure.message.contains("search allowance"))
        assertEquals(JsonPrimitive("SEARCH_EFFORT_EXHAUSTED"), failure.failureDetails?.get("causal_failure_code"))
        assertEquals(JsonPrimitive("spent-search:app-search"), failure.failureDetails?.get("causal_id"))
        assertEquals(JsonPrimitive("tool_precheck"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("requires_reconciliation"))
    }

    suspend fun searchRecoveryVetoesAndUnresolvedDebtSurviveTheChatBoundary() {
        val cases = listOf(
            buildJsonObject { put("retryable", false) } to false,
            buildJsonObject { put("request_replay_allowed", false) } to false,
            buildJsonObject { put("replay_safe", false) } to false,
            buildJsonObject { put("requires_reconciliation", true) } to true,
            buildJsonObject { put("state", "UNKNOWN_OUTCOME") } to true,
            buildJsonObject { put("mutation", true) } to true
        )
        for ((index, item) in cases.withIndex()) {
            val (receipt, unresolved) = item
            val events = mutableListOf<ApiState>()
            var calls = 0
            val search = tool("web_search", "web_search") { id, _ ->
                calls++
                AgentToolResult(id, ToolResultContent.Text("Transport timeout"), true, errorCode = "TIMEOUT", executionReceipt = receipt)
            }
            val evidence = AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search online for Orion", platformType = null)),
                listOf(search),
                trace(),
                "recovery-veto-$index",
                8_000,
                { events += it }
            )
            val failure = events.filterIsInstance<ApiState.Error>().single()
            assertEquals(null, evidence)
            assertEquals(1, calls)
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("automatic_retry"))
            assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive(unresolved), failure.failureDetails?.get("requires_reconciliation"))
            assertEquals(JsonPrimitive("TIMEOUT"), failure.failureDetails?.get("causal_failure_code"))
            assertEquals(JsonPrimitive("TOOL_CALL"), failure.failureDetails?.get("causal_provenance"))
            assertEquals(JsonPrimitive("recovery-veto-$index:app-search"), failure.failureDetails?.get("causal_id"))
            assertEquals(JsonPrimitive(if (unresolved) "RECONCILE_OUTCOME" else "REVIEW_RETAINED_RESULT"), failure.failureDetails?.get("retry_scope"))
            assertFalse(failure.message.contains("Retry in a new turn"))
            if (unresolved) assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
        }
    }

    suspend fun unresolvedSearchSourcesNeverBecomeReusableInstantEvidence() {
        val task = "Is Orion Example dead?"
        var calls = 0
        val sources = listOf("apnews.com", "reuters.com").map { host ->
            source("https://$host/unresolved", "Orion Example has died at age 71, according to his family.")
        }
        val search = tool("web_search", "web_search") { id, _ ->
            calls++
            result(id, sources).copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
        }
        val aggregate = search.copy(
            tool = object : AgentTool by search.tool {
                override val coordinatesChildWork = true
            }
        )
        val cache = AppAssistedSearch.CacheAccess("unresolved-search-evidence-${System.nanoTime()}", canReuse = { true })
        repeat(2) { index ->
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            var optionalReads = 0
            val nativeReader = reader { _, _ ->
                optionalReads++
                error("An unresolved search cannot start optional page work")
            }
            val evidence = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = task, platformType = null)), listOf(aggregate), trace(), "unresolved-$index", 8_000,
                    { events += it }, policy, cache, pageReaders = listOf(nativeReader)
                )
            }
            val failure = events.filterIsInstance<ApiState.Error>().single()
            assertEquals(null, evidence)
            assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
            assertEquals("PARTIAL", failure.taskOutcome)
            assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
            assertEquals(JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
            assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
            assertTrue(state.preparedEvidence.contains("https://apnews.com/unresolved"))
            assertEquals(0, optionalReads)
            assertEquals(2, state.sourceCount)
            assertEquals(null, state.cachedStatus)
            assertEquals(0, policy.cacheHits)
        }
        assertEquals(2, calls)
    }

    suspend fun unresolvedPartialSourcesStopProVerificationAndPageReadsBeforeTheWriter() {
        var searches = 0
        var reads = 0
        val search = tool("web_search", "web_search") { id, _ ->
            searches++
            result(id, listOf(source("https://apnews.com/unresolved-pro", "Orion Example has died at age 71, according to his family.")))
                .copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
        }
        val page = reader { _, _ ->
            reads++
            error("Unresolved acquisition must not start optional reads")
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val state = AppSearchContext()
        val events = mutableListOf<ApiState>()
        val evidence = withContext(policy + state) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(search),
                trace(),
                "unresolved-pro",
                8_000,
                { events += it },
                policy,
                pageReaders = listOf(page)
            )
        }
        assertEquals(null, evidence)
        assertEquals(1, searches)
        assertEquals(0, reads)
        assertEquals(0, state.evidenceReceipt?.verificationSearches)
        assertEquals("RECONCILIATION_REQUIRED", events.filterIsInstance<ApiState.Error>().single().errorCode)
        assertTrue(state.preparedEvidence.contains("https://apnews.com/unresolved-pro"))
    }

    suspend fun settledEmptyAggregateKeepsNoResultsGuidance() {
        val events = mutableListOf<ApiState>()
        val evidence = AppAssistedSearch.prepare(
            listOf(MessageV2(content = "Search the web for Orion Example", platformType = null)),
            listOf(aggregateSearch("settled-empty", emptyList())),
            trace(),
            "settled-empty",
            8_000,
            { events += it }
        )
        val failure = events.filterIsInstance<ApiState.Error>().single()
        assertEquals(null, evidence)
        assertTrue(failure.message.contains("completed without matching usable sources"))
        assertEquals(JsonPrimitive("NEW_TURN"), failure.failureDetails?.get("retry_scope"))
        assertEquals(JsonPrimitive("retrieval"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("requires_reconciliation"))
        assertFalse(failure.message.contains("receipt does not allow"))
    }

    suspend fun verificationDebtPreservesChildCauseAndBlocksPageAcquisition() {
        for (failed in listOf(false, true)) {
            var searches = 0
            var reads = 0
            val runId = "verification-debt-$failed"
            val search = tool("web_search", "web_search") { id, _ ->
                searches++
                if (searches == 1) {
                    result(id, listOf(source("https://publisher-a.example/initial")))
                } else {
                    result(id, listOf(source("https://publisher-b.example/verification"))).copy(
                        isError = failed,
                        errorCode = if (failed) "TIMEOUT" else null,
                        executionReceipt = buildJsonObject { put("requires_reconciliation", true) }
                    )
                }
            }
            val nativeReader = reader { _, _ ->
                reads++
                error("Verification debt must stop page acquisition")
            }
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val evidence = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web for Orion Example", platformType = null)),
                    listOf(search),
                    trace(),
                    runId,
                    8_000,
                    { events += it },
                    policy,
                    pageReaders = listOf(nativeReader)
                )
            }
            val failure = events.filterIsInstance<ApiState.Error>().single()
            assertEquals(null, evidence)
            assertEquals(2, searches)
            assertEquals(0, reads)
            assertEquals(1, state.evidenceReceipt?.verificationSearches)
            assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
            assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
            assertEquals("PARTIAL", failure.taskOutcome)
            assertEquals(JsonPrimitive("$runId:verify:1"), failure.failureDetails?.get("causal_id"))
            assertEquals(JsonPrimitive(if (failed) "TIMEOUT" else "RECONCILIATION_REQUIRED"), failure.failureDetails?.get("causal_failure_code"))
            assertEquals(JsonPrimitive("web_search"), failure.failureDetails?.get("operation"))
            assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertTrue(state.preparedEvidence.contains("https://publisher-a.example/initial"))
            if (!failed) assertTrue(state.preparedEvidence.contains("https://publisher-b.example/verification"))
        }
    }

    suspend fun pageDebtStopsFurtherReadsAndPreservesEarlierEvidence() {
        for (failed in listOf(false, true)) {
            var reads = 0
            val runId = "page-debt-$failed"
            val sources = (1..4).map { source("https://publisher-$it.example/analysis", "Battery research preview") }
            val nativeReader = reader { id, _ ->
                assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
                reads++
                if (reads == 1) {
                    AgentToolResult(id, ToolResultContent.Text("Previously acquired battery research passage."), false)
                } else {
                    AgentToolResult(
                        id,
                        ToolResultContent.Text("An unresolved page outcome"),
                        failed,
                        errorCode = if (failed) "TIMEOUT" else null,
                        executionReceipt = buildJsonObject { put("requires_reconciliation", true) }
                    )
                }
            }
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.DEEP))
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val evidence = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery technologies", platformType = null)),
                    listOf(aggregateSearch(runId, sources)),
                    trace(),
                    runId,
                    14_000,
                    { events += it },
                    policy,
                    pageReaders = listOf(nativeReader)
                )
            }
            val failure = events.filterIsInstance<ApiState.Error>().single()
            assertEquals(null, evidence)
            assertEquals(2, reads)
            assertEquals(2, policy.usedPages)
            assertEquals(2, state.evidenceReceipt?.pageReadAttempts)
            assertEquals(1, state.evidenceReceipt?.pagesRead)
            assertEquals(0, state.evidenceReceipt?.verificationSearches)
            assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
            assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
            assertEquals(JsonPrimitive("$runId:app-read:1"), failure.failureDetails?.get("causal_id"))
            assertEquals(JsonPrimitive(if (failed) "TIMEOUT" else "RECONCILIATION_REQUIRED"), failure.failureDetails?.get("causal_failure_code"))
            assertEquals(JsonPrimitive("read_url"), failure.failureDetails?.get("operation"))
            assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertTrue(state.preparedEvidence.contains("Previously acquired battery research passage."))
            assertTrue(state.preparedEvidence.contains("https://publisher-2.example/analysis"))
            assertEquals("PARTIAL", failure.taskOutcome)
        }
    }

    suspend fun laterReconciliationEvictsReusablePreviewsAcrossEffortLevels() {
        val task = "Is Orion Example dead?"
        val first = source("https://apnews.com/retained", "Orion Example has died, according to his family statement.")
        val second = source("https://reuters.com/independent", "Orion Example died yesterday, his publicist confirmed independently.")
        for (duringVerification in listOf(false, true)) {
            var initialSearches = 0
            var verificationSearches = 0
            var reads = 0
            val search = tool("web_search", "web_search") { id, _ ->
                if (":verify:" in id) {
                    verificationSearches++
                    result(id, listOf(second)).copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
                } else {
                    initialSearches++
                    result(id, if (duringVerification && initialSearches == 1) listOf(first) else listOf(first, second))
                }
            }
            val aggregate = search.copy(
                tool = object : AgentTool by search.tool {
                    override val coordinatesChildWork = true
                }
            )
            val nativeReader = reader { id, _ ->
                reads++
                assertFalse(duringVerification)
                AgentToolResult(id, ToolResultContent.Text("Unresolved page result"), true, errorCode = "TIMEOUT", executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
            }
            val cache = AppAssistedSearch.CacheAccess("later-reconciliation-$duringVerification-${System.nanoTime()}") { true }
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val evidence = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = task, platformType = null)), listOf(aggregate), trace(), "later-$duringVerification", 8_000,
                    { events += it }, policy, cache, pageReaders = listOf(nativeReader)
                )
            }
            assertEquals(null, evidence)
            assertEquals("RECONCILIATION_REQUIRED", events.filterIsInstance<ApiState.Error>().single().errorCode)
            assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
            assertEquals(if (duringVerification) 1 else 0, verificationSearches)
            assertEquals(if (duringVerification) 0 else 1, reads)
            assertTrue(state.preparedEvidence.contains("https://apnews.com/retained"))
            val nextPolicy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            val nextState = AppSearchContext()
            val next = withContext(nextPolicy + nextState) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = task, platformType = null)),
                    listOf(aggregate),
                    trace(),
                    "fresh-$duringVerification",
                    8_000,
                    {},
                    nextPolicy,
                    cache
                )
            }
            assertNotNull(next)
            assertEquals(2, initialSearches)
            assertEquals(0, nextPolicy.cacheHits)
            assertEquals(null, nextState.cachedStatus)
        }
    }

    suspend fun normalizedRetrievalSourcesRemainEligibleForAuthorizedInstantReuse() {
        var dispatches = 0
        val sources = listOf("apnews.com", "reuters.com").map { host ->
            buildJsonObject {
                put("url", "https://$host/orion")
                put("title", "Orion Example has died")
                put("passage", "Orion Example has died at age 71, according to his family.")
                put("publishedDate", "2026-12-14T12:00:00Z")
                put("date_source", "publisher_metadata")
            }
        }
        val search = tool("web_search", "web_search") { id, _ ->
            dispatches++
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("sources", JsonArray(sources)) }), false)
        }
        val cache = AppAssistedSearch.CacheAccess("normalized-contract-${System.nanoTime()}") { true }
        listOf(IntelligenceEffort.FAST, IntelligenceEffort.INSTANT, IntelligenceEffort.PRO).forEachIndexed { index, level ->
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            // The synthetic aggregate coordinates its owned acquisition, matching
            // the real retrieval wrapper used by the Instant path.
            val aggregate = search.copy(
                tool = object : AgentTool by search.tool {
                    override val coordinatesChildWork = true
                }
            )
            val state = AppSearchContext()
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(aggregate),
                    trace(),
                    "cache-$index",
                    8_000,
                    {},
                    policy,
                    cache
                )
            }
            assertTrue(requireNotNull(evidence).contains("Orion Example has died"))
            assertEquals(2, state.sourceCount)
            assertEquals(if (index == 0) 0 else 1, policy.cacheHits)
            if (level == IntelligenceEffort.PRO) {
                assertEquals(null, state.cachedStatus)
                assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
            }
        }
        assertEquals(1, dispatches)
    }

    suspend fun preflightHealthAndUnsentRequestsPreserveBothPhysicalSlots() {
        val query = buildJsonObject { put("query", "Is Orion Example dead?") }
        val invoked = mutableListOf<String>()
        val engines = listOf("auth", "cooldown", "refused", "empty", "healthy").map { name ->
            tool("receipt-$name", "web_search") { id, _ ->
                invoked += name
                when (name) {
                    "refused" -> AgentToolResult(id, ToolResultContent.Text("Connection unavailable"), true, errorCode = "UNAVAILABLE", dispatched = false)
                    "empty" -> result(id, emptyList())
                    "healthy" -> result(id, listOf(source("https://apnews.com/one", "Orion Example has died at age 71, according to his family.")))
                    else -> error("Known unhealthy engine was invoked")
                }
            }.copy(searchPreflight = {
                when (name) {
                    "auth" -> "authentication_failed"
                    "cooldown" -> "cooldown"
                    else -> null
                }
            })
        }
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val aggregate = MultiEngineSearchTool(engines, ownerRoute = "receipt-test")
        assertFalse(withContext(policy) { aggregate.execute("preflight", query) }.isError)
        assertEquals(listOf("refused", "empty", "healthy"), invoked)
        assertEquals(2, policy.usedSearches)
        assertEquals(2, policy.receipt().physicalDispatches)
        assertEquals(1, policy.receipt().logicalQueries)
        assertEquals(1, policy.receipt().preflightSkips)
        // A fresh aggregate on the same route should remember which engine supplied evidence.
        invoked.clear()
        val next = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        withContext(next) { MultiEngineSearchTool(engines, ownerRoute = "receipt-test").execute("next", query) }
        assertEquals(listOf("healthy"), invoked)
    }

    suspend fun healthyColdEngineGetsEnoughTimeAndCooldownExpires() {
        val query = buildJsonObject { put("query", "Is Orion Example dead?") }
        var cooling = true
        var attempts = 0
        val primary = tool("recover-primary", "web_search") { id, _ ->
            attempts++
            kotlinx.coroutines.delay(1_800)
            result(id, listOf(source("https://apnews.com/one", "Orion Example has died at age 71, according to his family.")))
        }.copy(searchPreflight = { if (cooling) "cooldown" else null })
        val backup = tool("recover-secondary", "web_search") { id, _ -> result(id, emptyList()) }
        val aggregate = MultiEngineSearchTool(listOf(primary, backup), policy = SearchMergePolicy(reuseIdenticalRequests = false))
        val first = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        withContext(first) { aggregate.execute("during", query) }
        assertEquals(0, attempts)
        assertEquals(1, first.receipt().physicalDispatches)
        cooling = false
        val next = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        assertFalse(withContext(next) { aggregate.execute("after", query) }.isError)
        assertEquals(1, attempts)
        assertEquals(1, next.receipt().physicalDispatches)
    }

    suspend fun proReadsTwoOriginsAndStopsAfterUsefulCorroboration() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val state = AppSearchContext()
        val seen = mutableListOf<JsonObject>()
        val engine = tool("pro-origin", "web_search") { id, args ->
            seen += args
            val independent = args["query"].toString().contains("independent report")
            val report = if (independent) {
                source("https://reuters.com/b", "Orion Example died yesterday, his publicist confirmed independently.")
            } else {
                source("https://apnews.com/a", "Orion Example has died, according to the family statement.")
            }
            result(id, listOf(report))
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine)), null, "Aggregate", "web_search", "web_search")
        val reads = mutableSetOf<String>()
        val page = reader { id, args ->
            assertTrue(policy.reservePage())
            reads += args["url"].toString()
            AgentToolResult(id, ToolResultContent.Text("Orion Example has died. Publisher report ${reads.size} and an additional passage."), false)
        }
        val cache = AppAssistedSearch.CacheAccess("two-origins-${System.nanoTime()}") { true }
        withContext(policy + state) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(search, page),
                trace(),
                "pro-origin",
                8000,
                {},
                policy,
                cache
            )
        }
        assertEquals(2, seen.size)
        assertEquals(2, seen.distinct().size)
        assertEquals(2, reads.size)
        assertEquals(1, state.evidenceReceipt?.verificationSearches)
        assertEquals("EVIDENCE_READY_FOR_REVIEW", state.evidenceReceipt?.evidenceStatus)
        assertEquals("NOT_ESTABLISHED_BY_ACQUISITION", state.evidenceReceipt?.factualVerification)
        val warm = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        withContext(warm + AppSearchContext()) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(search, page),
                trace(),
                "warm-pro",
                8000,
                {},
                warm,
                cache
            )
        }
        assertEquals(1, warm.cacheHits)
        assertEquals(0, warm.usedSearches)
        assertEquals(2, seen.size)
    }

    private fun aggregateSearch(name: String, sources: List<JsonObject>): ResolvedAgentTool {
        val aggregate = MultiEngineSearchTool(listOf(tool(name, "web_search") { id, _ -> result(id, sources) }), policy = SearchMergePolicy(reuseIdenticalRequests = false))
        return ResolvedAgentTool(aggregate, null, "Aggregate", "web_search", "web_search")
    }

    private fun source(url: String, snippet: String = "") = buildJsonObject {
        put("url", url)
        put("title", "Orion Example report")
        put("snippet", snippet)
    }

    private fun result(id: String, sources: List<JsonObject>) = AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(sources)) }), false)

    private fun reader(action: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool = tool("authorized-reader", "read_url", action).copy(connectionUid = null)

    private fun tool(name: String, real: String, action: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool {
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition(
                name,
                "Authorized test tool",
                buildJsonObject {
                    put("properties", buildJsonObject { put(if (real == "read_url") "url" else "query", buildJsonObject { put("type", "string") }) })
                    put("required", JsonArray(listOf(JsonPrimitive(if (real == "read_url") "url" else "query"))))
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject) = action(callId, arguments)
        }
        return ResolvedAgentTool(tool, name, name, real, name)
    }
}
