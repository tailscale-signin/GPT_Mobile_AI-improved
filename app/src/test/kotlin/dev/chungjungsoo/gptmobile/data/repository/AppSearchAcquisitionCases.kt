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
        assertEquals(JsonPrimitive("search_deadline"), failures[0].failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("NEW_TURN"), failures[0].failureDetails?.get("retry_scope"))
        assertEquals(JsonPrimitive(true), failures[0].failureDetails?.get("retryable"))
        assertEquals(JsonPrimitive(false), failures[0].failureDetails?.get("automatic_retry"))
        assertEquals(JsonPrimitive("NO_RESULTS"), failures[1].failureDetails?.get("failure_kind"))
        assertEquals("OUTPUT_PROTOCOL_INVALID", failures[2].errorCode)
        assertEquals(JsonPrimitive("result_normalization"), failures[2].failureDetails?.get("failed_stage"))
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
