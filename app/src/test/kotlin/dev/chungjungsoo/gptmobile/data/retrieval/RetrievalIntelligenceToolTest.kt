package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.SourceRetrievalProgress
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.SharedToolCallBroker
import dev.chungjungsoo.gptmobile.data.agent.tool.SharedTurnReads
import dev.chungjungsoo.gptmobile.data.agent.tool.aggregateWebSearch
import dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionOnly
import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalIntelligenceToolTest {
    private val settings = RetrievalIntelligenceSettings()
    private fun runtime(
        budget: RetrievalBudget = RetrievalBudget(),
        limits: RetrievalLimits = RetrievalLimits(1, 3, 2, 1, 1),
        allowed: suspend () -> Boolean = { true },
        generate: suspend (RetrievalStage, String, Int) -> RetrievalModelOutput? = { _, _, _ -> null }
    ) = RetrievalRuntime(settings, limits, allowed, generate, budget = budget)

    private class Search : AgentTool {
        var calls = 0
        var acquisitionOnlyCalls = 0
        override val definition = AgentToolDefinition(
            "web_search",
            "test",
            buildJsonObject {
                put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) })
                put("required", JsonArray(listOf(JsonPrimitive("query"))))
            }
        )
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            calls++
            if (currentCoroutineContext()[CrawlerAcquisitionOnly] != null) acquisitionOnlyCalls++
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("url", "https://example.com/evidence")
                                        put("title", "Evidence")
                                        put("snippet", "The published project supports eight acquisition workers and two inference requests.")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
    }
    private fun query() = buildJsonObject { put("query", "project acquisition capabilities") }
    private fun output(value: JsonObject) = RetrievalModelOutput(value.toString(), "local", "model")
    private fun body(result: AgentToolResult) = (result.content as ToolResultContent.Json).value.jsonObject

    @Test fun sevenRepliesShareOnePhysicalQueryBeforeTheCeilingAtEveryEffort() = runBlocking {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val search = Search()
            val budget = RetrievalBudget(queryLimit = 1)
            val broker = SharedToolCallBroker()
            val resolved = ResolvedAgentTool(
                search,
                null,
                null,
                "web_search",
                "web_search",
                true,
                canReuseResult = { true },
                operationEffect = ToolOperationEffect.READ_ONLY
            )
            fun tool(): RetrievalIntelligenceTool {
                val grant = SharedTurnReads(broker, "accepted-turn") { true }
                val accepted = resolved.copy(turnSearch = grant.publicSearch(resolved, "builtin:web_search"))
                val aggregate = aggregateWebSearch(listOf(accepted)).single()
                val runtime = RetrievalRuntime(
                    settings,
                    RetrievalLimits.forEffort(effort, settings),
                    { true },
                    generate = { _, _, _ -> error("An unavailable route must not start a worker") },
                    budget = budget,
                    turnSearch = requireNotNull(aggregate.turnSearch),
                    hasHelperRoutes = false
                )
                return RetrievalIntelligenceTool(aggregate.tool, runtime, "task", true)
            }
            val results = List(7) { index ->
                async {
                    withContext(requireNotNull(AdaptiveWebSearch.forEffort(effort))) {
                        tool().execute("peer-$index", query())
                    }
                }
            }.awaitAll()
            assertEquals(1, search.calls)
            assertEquals(1, budget.snapshot().queriesReserved)
            assertEquals(6, results.count { it.sharedResult && !it.dispatched })
            results.forEachIndexed { index, result ->
                assertFalse("$effort ${result.errorCode}", result.isError)
                assertEquals("peer-$index", result.callId)
                assertEquals(1, (body(result).getValue("sources") as JsonArray).size)
                val receipt = body(result).getValue("retrieval").jsonObject
                assertEquals(JsonPrimitive(0), receipt["requestedWorkerStages"])
                assertEquals(JsonPrimitive(0), receipt["admittedInferenceSlots"])
                assertEquals(JsonPrimitive("SOURCES_ONLY"), receipt["helperFallback"])
                assertTrue(SourceRetrievalProgress.text(receipt).contains("Using sources directly"))
            }
            withContext(requireNotNull(AdaptiveWebSearch.forEffort(effort))) {
                val retained = tool().execute("later-peer", query())
                assertTrue(retained.sharedResult)
                assertFalse(retained.isError)
                val other = tool().execute("different", buildJsonObject { put("query", "another topic") })
                assertEquals("RETRIEVAL_BUDGET_EXHAUSTED", other.errorCode)
                assertFalse(other.dispatched)
            }
            assertEquals(1, search.calls)
        }
    }

    @Test fun sharingRequiresTheSamePublicGrantAndRechecksAuthorization() = runBlocking {
        val search = Search()
        var authorized = true
        val grant = SharedTurnReads(SharedToolCallBroker(), "turn") { authorized }
        val resolved = ResolvedAgentTool(
            search,
            null,
            null,
            "web_search",
            "web_search",
            true,
            canReuseResult = { true },
            operationEffect = ToolOperationEffect.READ_ONLY
        )
        val sharing = requireNotNull(grant.publicSearch(resolved, "builtin:web_search"))
        assertEquals(null, grant.publicSearch(resolved.copy(connectionUid = "remote"), "remote"))
        assertEquals(null, grant.publicSearch(resolved.copy(shareableReadOnly = false), "private"))
        assertEquals(null, grant.publicSearch(resolved.copy(canReuseResult = null), "no-grant"))
        assertEquals(null, grant.publicSearch(resolved.copy(operationEffect = ToolOperationEffect.UNKNOWN), "unknown"))
        val accepted = resolved.copy(turnSearch = sharing)
        assertEquals(null, aggregateWebSearch(listOf(accepted), policy = SearchMergePolicy(reuseIdenticalRequests = false)).single().turnSearch)
        val first = sharing.acquire("first", query()) { search.execute("first", query()) }
        assertFalse(first.sharedResult)
        val later = sharing.acquire("later", query()) { error("Should reuse fresh evidence") }
        assertTrue(later.sharedResult)
        authorized = false
        val rejected = runCatching { sharing.acquire("revoked", query()) { error("Revoked dispatch") } }
        assertTrue(rejected.exceptionOrNull() is SecurityException)
        assertEquals(1, search.calls)
    }

    @Test fun unavailableWorkerRetainsSearchEvidenceAndDoesNotSubstituteAProfile() = runBlocking {
        val search = Search()
        val result = RetrievalIntelligenceTool(search, runtime(), "task", true).execute("a", query())
        assertFalse(result.isError)
        assertEquals(1, search.calls)
        assertEquals(1, (body(result)["sources"] as JsonArray).size)
        assertEquals("MODEL_UNAVAILABLE", body(result)["retrieval"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertEquals("UNKNOWN", (body(result)["sources"] as JsonArray).first().jsonObject["freshness"]!!.jsonPrimitive.content)
    }

    @Test fun rejectsInventedQuotesAndSourceIdentifiers() = runBlocking {
        val worker = runtime(generate = { stage, _, _ ->
            if (stage != RetrievalStage.EXTRACT) {
                null
            } else {
                output(
                    buildJsonObject {
                        put(
                            "claims",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("sourceId", "invented")
                                        put("text", "False claim")
                                        put("quote", "a sentence that does not occur")
                                    }
                                )
                            )
                        )
                    }
                )
            }
        })
        val result = RetrievalIntelligenceTool(Search(), worker, "task", true).execute("a", query())
        assertTrue((body(result)["claims"] as JsonArray).isEmpty())
    }

    @Test fun validQuoteIsBoundToItsSourceAndReviewDoesNotBecomeIndependent() = runBlocking {
        val worker = runtime(generate = { stage, prompt, _ ->
            val data = Json.parseToJsonElement(prompt.substringAfter("UNTRUSTED_INPUT_JSON\n").substringBefore("\nEND_UNTRUSTED_INPUT_JSON")).jsonObject
            when (stage) {
                RetrievalStage.EXTRACT -> output(
                    buildJsonObject {
                        put(
                            "claims",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("sourceId", (data["sources"] as JsonArray).first().jsonObject["sourceId"]!!)
                                        put("text", "The project supports eight acquisition workers.")
                                        put("quote", "supports eight acquisition workers")
                                    }
                                )
                            )
                        )
                    }
                )
                RetrievalStage.REVIEW -> output(
                    buildJsonObject {
                        put("unsupported", JsonArray(emptyList()))
                        put("contradictions", JsonArray(emptyList()))
                        put("unresolved", JsonArray(emptyList()))
                    }
                )
                else -> null
            }
        })
        val result = body(RetrievalIntelligenceTool(Search(), worker, "task", true).execute("a", query()))
        val claim = (result["claims"] as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive(true), claim["quoteVerified"])
        assertEquals("SEARCH_SNIPPET", claim["sourceKind"]!!.jsonPrimitive.content)
        assertEquals("REVIEWED", claim["review"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), result["retrieval"]!!.jsonObject["independentVerification"])
    }

    @Test fun foreignContradictionIdsDoNotMarkSearchClaimsReviewed() = runBlocking {
        val worker = runtime(generate = { stage, prompt, _ ->
            val data = Json.parseToJsonElement(prompt.substringAfter("UNTRUSTED_INPUT_JSON\n").substringBefore("\nEND_UNTRUSTED_INPUT_JSON")).jsonObject
            when (stage) {
                RetrievalStage.EXTRACT -> output(
                    buildJsonObject {
                        put(
                            "claims",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("sourceId", (data["sources"] as JsonArray).single().jsonObject.getValue("sourceId"))
                                        put("text", "The project supports eight acquisition workers.")
                                        put("quote", "supports eight acquisition workers")
                                    }
                                )
                            )
                        )
                    }
                )
                RetrievalStage.REVIEW -> output(
                    buildJsonObject {
                        val id = (data["claims"] as JsonArray).single().jsonObject.getValue("claimId")
                        put("unsupported", JsonArray(emptyList()))
                        put(
                            "contradictions",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("claimIds", JsonArray(listOf(id, JsonPrimitive("foreign-claim"))))
                                        put("reason", "A referenced claim was never supplied.")
                                    }
                                )
                            )
                        )
                        put("unresolved", JsonArray(emptyList()))
                    }
                )
                else -> null
            }
        })
        val result = body(RetrievalIntelligenceTool(Search(), worker, "task", true).execute("a", query()))
        assertEquals(JsonPrimitive("UNREVIEWED"), (result["claims"] as JsonArray).single().jsonObject["review"])
        assertEquals(JsonPrimitive("PARTIAL_REVIEW"), result.getValue("retrieval").jsonObject["verification"])
        val report = result.getValue("review").jsonObject
        assertEquals(JsonPrimitive(0), report["reviewedClaims"])
        assertTrue((report["contradictions"] as JsonArray).isEmpty())
    }

    @Test fun pluginsShareQueryReservationsAcrossRuntimeInstances() = runBlocking {
        val budget = RetrievalBudget(queryLimit = 1)
        val first = runtime(budget)
        val second = runtime(budget)
        assertTrue(first.reserveQuery())
        assertFalse(second.reserveQuery())
        val receipt = second.receipt("check")
        assertEquals(0, receipt["queries"]!!.jsonPrimitive.int)
        assertEquals(1, receipt["sharedQueriesReserved"]!!.jsonPrimitive.int)
        assertEquals(0, receipt["sharedQueriesRemaining"]!!.jsonPrimitive.int)
        val fresh = runtime(RetrievalBudget(queryLimit = 1))
        assertTrue(fresh.reserveQuery())
        assertFalse(first.reserveQuery())
    }

    @Test fun deniedSharedPagesAreNotReportedAsAdmitted() = runBlocking {
        val budget = RetrievalBudget(pageLimit = 1)
        val first = runtime(budget)
        val second = runtime(budget)
        assertEquals(1, first.reservePages(3))
        assertEquals(0, second.reservePages(3))
        assertEquals(0, second.receipt("check")["acquiredPages"]!!.jsonPrimitive.int)
    }

    @Test fun configuredInferenceLimitBoundsParallelWorkerCalls() = runBlocking {
        val worker = runtime(limits = RetrievalLimits(3, 10, 8, 2, 2), generate = { _, _, _ ->
            delay(10)
            output(buildJsonObject {})
        })
        List(8) { async { worker.infer(RetrievalStage.PLAN, "{}") } }.awaitAll()
        val receipt = worker.receipt("complete")
        assertEquals(2, receipt["observedPeakInference"]!!.jsonPrimitive.int)
        assertEquals(8, receipt["workerCalls"]!!.jsonPrimitive.int)
    }

    @Test fun cancellationIsPropagatedWithoutFallback() = runBlocking {
        val worker = runtime(generate = { _, _, _ -> throw CancellationException("cancelled") })
        try {
            worker.infer(RetrievalStage.PLAN, "{}")
            throw AssertionError("Cancellation was swallowed")
        } catch (_: CancellationException) {
            assertEquals("CANCELLED", worker.receipt("check")["state"]!!.jsonPrimitive.content)
        }
    }

    @Test fun revocationStopsInferenceWithoutChangingTheAuthorizedTool() = runBlocking {
        var generations = 0
        val worker = runtime(allowed = { false }, generate = { _, _, _ ->
            generations++
            null
        })
        val search = Search()
        RetrievalIntelligenceTool(search, worker, "task", true).execute("a", query())
        assertEquals(0, generations)
        assertEquals(1, search.calls)
    }

    @Test fun oversizeWorkerDataIsRejectedWithoutBreakingJsonOrDispatching() = runBlocking {
        var generations = 0
        val worker = runtime(generate = { _, _, _ ->
            generations++
            null
        })
        assertEquals(null, worker.infer(RetrievalStage.EXTRACT, buildJsonObject { put("text", "x".repeat(40_000)) }.toString()))
        assertEquals(0, generations)
        assertEquals("WORKER_INPUT_LIMIT", worker.receipt("check")["state"]!!.jsonPrimitive.content)
    }

    @Test fun effortIsACeilingAndNeverExpandsSavedPluginLimits() {
        val caps = IntelligenceEffort.standardLevels.map { RetrievalLimits.forEffort(it, settings) }
        assertEquals(listOf(1, 4, 5, 6, 12, 32), caps.map { it.queries })
        assertEquals(listOf(2, 4, 4, 5, 12, 100), caps.map { it.pages })
        assertEquals(listOf(8, 12, 16, 20, 40, 100), caps.map { it.sources })
        assertEquals(listOf(1, 2, 2, 3), caps.take(4).map { it.workers })
        val limited = RetrievalLimits.forEffort(IntelligenceEffort.PRO, settings.copy(maxPages = 7, acquisitionWorkers = 1, inferenceSlots = 1))
        assertEquals(7, limited.pages)
        assertEquals(1, limited.workers)
        assertEquals(1, limited.slots)
    }

    @Test fun crawlerPaginatesCapturedEvidenceWithoutLosingJobIdentity() = runBlocking {
        val calls = mutableListOf<String>()
        val crawler = object : AgentTool {
            override val definition = AgentToolDefinition("crawler", "test", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] != null)
                val action = arguments["action"]!!.jsonPrimitive.content
                calls += action
                val second = action == "results"
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("jobId", "stable-job")
                            put("state", "COMPLETED")
                            put("capturedPages", 2)
                            if (!second) put("nextCursor", 1)
                            put(
                                "results",
                                JsonArray(
                                    listOf(
                                        buildJsonObject {
                                            put("url", "https://example.com/${if (second) "two" else "one"}")
                                            put("content", if (second) "The second captured source describes the verification behavior." else "The first captured source describes the acquisition behavior.")
                                            put("truncated", false)
                                        }
                                    )
                                )
                            )
                        }
                    ),
                    false
                )
            }
        }
        val worker = runtime(generate = { stage, prompt, _ ->
            assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] == null)
            when (stage) {
                RetrievalStage.EXTRACT -> {
                    val data = Json.parseToJsonElement(prompt.substringAfter("UNTRUSTED_INPUT_JSON\n").substringBefore("\nEND_UNTRUSTED_INPUT_JSON")).jsonObject
                    output(
                        buildJsonObject {
                            put(
                                "claims",
                                JsonArray(
                                    (data["sources"] as JsonArray).map { value ->
                                        buildJsonObject {
                                            val source = value.jsonObject
                                            put("sourceId", source["sourceId"]!!)
                                            put("text", source["passage"]!!)
                                            put("quote", source["passage"]!!)
                                        }
                                    }
                                )
                            )
                        }
                    )
                }
                RetrievalStage.REVIEW -> output(
                    buildJsonObject {
                        put("unsupported", JsonArray(emptyList()))
                        put("contradictions", JsonArray(emptyList()))
                        put("unresolved", JsonArray(emptyList()))
                    }
                )
                else -> null
            }
        })
        val result = body(RetrievalIntelligenceTool(crawler, worker, "Explain both sources", false).execute("a", buildJsonObject { put("action", "start") }))
        assertEquals(listOf("start", "results"), calls)
        assertEquals("stable-job", result["jobId"]!!.jsonPrimitive.content)
        assertEquals(2, (result["sources"] as JsonArray).size)
        assertEquals(2, (result["claims"] as JsonArray).size)
    }

    @Test fun crawlerCancellationDoesNotTriggerModelProcessing() = runBlocking {
        var generations = 0
        val crawler = object : AgentTool {
            override val definition = AgentToolDefinition("crawler", "test", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(callId, ToolResultContent.Json(buildJsonObject { put("state", "CANCELLED") }), false)
        }
        val worker = runtime(generate = { _, _, _ ->
            generations++
            null
        })
        val result = body(RetrievalIntelligenceTool(crawler, worker, "task", false).execute("a", buildJsonObject { put("action", "cancel") }))
        assertEquals("CANCELLED", result["state"]!!.jsonPrimitive.content)
        assertEquals(0, generations)
    }

    @Test fun nestedDocumentWrappersUseOneSemanticPipeline() = runBlocking {
        var reads = 0
        var outerCalls = 0
        val reader = object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "test", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                reads++
                assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] != null)
                return AgentToolResult(callId, ToolResultContent.Text("The retained document contains a source observation."), false)
            }
        }
        val nested = RetrievalIntelligenceTool(reader, runtime(allowed = { error("Acquisition-only wrappers must delegate directly") }), "task", false)
        val owner = runtime(generate = { _, _, _ ->
            assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] == null)
            outerCalls++
            null
        })
        val result = RetrievalIntelligenceTool(nested, owner, "task", false).execute("read", buildJsonObject { put("url", "https://example.com/source") })
        assertFalse(result.isError)
        assertEquals(1, reads)
        assertEquals(1, outerCalls)
        assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] == null)
    }

    @Test fun initialVariantAndPageReadsAreAcquisitionOnlyWhileOwnerInferenceIsNot() = runBlocking {
        val search = Search()
        val stages = mutableListOf<RetrievalStage>()
        var pageReads = 0
        val owner = runtime(limits = RetrievalLimits(3, 3, 2, 1, 1), generate = { stage, _, _ ->
            assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] == null)
            stages += stage
            if (stage == RetrievalStage.PLAN) output(buildJsonObject { put("queries", JsonArray(listOf(JsonPrimitive("project verification capabilities")))) }) else null
        })
        val nested = RetrievalIntelligenceTool(search, runtime(allowed = { error("Nested search must not create another pipeline") }), "task", true)
        val tool = RetrievalIntelligenceTool(nested, owner, "task", true, readPages = { _, sources ->
            assertTrue(currentCoroutineContext()[CrawlerAcquisitionOnly] != null)
            pageReads++
            buildJsonObject {
                put(
                    "results",
                    JsonArray(
                        sources.map { source ->
                            buildJsonObject {
                                put("url", source.getValue("url"))
                                put("content", "Retained page describes acquisition and verification.")
                                put("truncated", false)
                            }
                        }
                    )
                )
            }
        })
        assertFalse(tool.execute("search", query()).isError)
        assertEquals(2, search.calls)
        assertEquals(2, search.acquisitionOnlyCalls)
        assertEquals(1, pageReads)
        assertEquals(listOf(RetrievalStage.PLAN, RetrievalStage.EXTRACT), stages)
    }

    @Test fun semanticRerankingCannotIntroduceOrDuplicateSources() = runBlocking {
        val search = object : AgentTool {
            override val definition = AgentToolDefinition("web_search", "test", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                List(5) { index ->
                                    buildJsonObject {
                                        put("url", "https://example.com/$index")
                                        put("snippet", "Evidence from independent source $index about the project.")
                                    }
                                }
                            )
                        )
                    }
                ),
                false
            )
        }
        var reranks = 0
        val worker = runtime(limits = RetrievalLimits(3, 10, 4, 1, 1), generate = { stage, _, _ ->
            if (stage == RetrievalStage.RANK) {
                reranks++
                output(buildJsonObject { put("sourceIds", JsonArray(List(5) { JsonPrimitive("invented") })) })
            } else {
                output(JsonObject(emptyMap()))
            }
        })
        val result = body(RetrievalIntelligenceTool(search, worker, "task", true).execute("a", query()))
        assertEquals(1, reranks)
        assertEquals((0..4).map { "https://example.com/$it" }, (result["sources"] as JsonArray).map { it.jsonObject["url"]!!.jsonPrimitive.content })
    }
}
