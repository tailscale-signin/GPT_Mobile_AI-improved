package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.ClaimEvidenceGraph
import dev.chungjungsoo.gptmobile.data.agent.tool.MultiEngineSearchTool
import dev.chungjungsoo.gptmobile.data.agent.tool.PrimaryReport
import dev.chungjungsoo.gptmobile.data.agent.tool.ResearchAcquisitionPlan
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchTopicPlan
import dev.chungjungsoo.gptmobile.data.agent.tool.admitSearchTransport
import dev.chungjungsoo.gptmobile.data.agent.tool.readUrlFailureReceipt
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStore
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearning
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceRetention
import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceStorage
import dev.chungjungsoo.gptmobile.data.research.UniversalEvidenceMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
    suspend fun providerCacheAndRevocationDoNotTrainFreshEngineTiming() {
        val storage = object : SearchPerformanceStorage {
            override suspend fun read(): JsonObject? = null
            override suspend fun write(value: JsonObject) = Unit
            override suspend fun remove() = Unit
        }
        SearchPerformanceLearning.reset()
        SearchPerformanceLearning.attach(storage)
        try {
            var allowed = true
            var calls = 0
            val engine = tool("provider-cache", "web_search") { id, _ ->
                calls++
                if (calls == 2) allowed = false
                val payload = buildJsonObject {
                    put("cached", calls == 1)
                    put("results", JsonArray(listOf(source("https://ceramic.example/data", "Ceramic manufacturing produces complex parts from powdered materials."))))
                }
                AgentToolResult(id, ToolResultContent.Json(payload), false)
            }
            val aggregate = MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false))
            repeat(3) { index ->
                allowed = true
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
                withContext(policy + SearchPerformanceRetention { allowed }) {
                    assertFalse(aggregate.execute("cached-$index", buildJsonObject { put("query", "ceramic manufacturing") }).isError)
                }
                assertEquals(index + 1, calls)
                assertEquals(if (index == 2) 2 else 0, SearchPerformanceLearning.status.value.observations)
            }
        } finally {
            SearchPerformanceLearning.reset()
            SearchPerformanceLearning.attach(storage, canRetain = { false })
        }
    }

    suspend fun progressDeliveryCannotRestartAnyModesPageAcquisitionDeadline() {
        for (effort in IntelligenceEffort.orderedLevels) {
            var now = 0L
            var searches = 0
            var reads = 0
            var progressSuspensions = 0
            val policy = AdaptiveWebSearch(effort, 1, 2, 4, 1000, nanoTime = { now })
            val engine = tool("progress-deadline-$effort", "web_search") { id, _ ->
                assertTrue(admitSearchTransport())
                searches++
                result(id, listOf(source("https://evidence.example/ceramic", "Ceramic turbine manufacturing uses controlled sintering and careful precision finishing of components.")))
            }
            val search = ResolvedAgentTool(
                MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)),
                null,
                "Search",
                "web_search",
                "web_search"
            )
            val evidence = withContext(AppSearchContext() + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web for ceramic turbine manufacturing.", platformType = null)),
                    listOf(search),
                    trace(),
                    "progress-deadline-$effort",
                    12_000,
                    { event ->
                        if (event is ApiState.ToolCall && searches > 0) {
                            progressSuspensions++
                            now = 1_000_000_000L
                            yield()
                        }
                    },
                    policy,
                    pageReaders = listOf(
                        reader { id, _ ->
                            reads++
                            AgentToolResult(id, ToolResultContent.Text("No dispatch may start after progress consumed the deadline."), false)
                        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
                    )
                )
            }
            assertEquals(effort.title, 1, searches)
            assertEquals(effort.title, 1, progressSuspensions)
            assertEquals(effort.title, 0, reads)
            assertEquals(effort.title, 0, policy.usedPages)
            assertEquals(effort.title, 0L, policy.remainingAcquisitionMillis())
            assertTrue(requireNotNull(evidence).contains("https://evidence.example/ceramic"))
        }
    }

    suspend fun topicProgressCannotDispatchAfterUltrasOriginalAcquisitionDeadline() {
        var now = 0L
        var searches = 0
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 12, 0, 20, 8_000, acquisitionTimeoutMillis = 180_000, nanoTime = { now })
        val search = tool("topic-progress-deadline", "web_search") { id, _ ->
            searches++
            result(id, listOf(source("https://evidence.example/manufacturing", "Ceramic manufacturing uses controlled sintering and careful precision finishing of components.")))
        }.copy(modelToolName = "web_search")
        val evidence = withContext(AppSearchContext() + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search and compare ceramic manufacturing and cooling reliability.", platformType = null)),
                listOf(search),
                trace(),
                "topic-progress-deadline",
                12_000,
                { event -> if (event is ApiState.ToolCall && searches > 0) now = 180_000_000_000L },
                policy
            )
        }
        assertEquals(1, searches)
        assertEquals(0L, policy.remainingAcquisitionMillis())
        assertTrue(requireNotNull(evidence).contains("https://evidence.example/manufacturing"))
    }

    suspend fun topicRaceKeepsFourUsefulLeadsFromCancellingAnUncoveredObjective() {
        val fastSources = listOf(
            "Ceramic manufacturing starts with carefully prepared powders whose particle sizes determine the later material structure.",
            "Ceramic manufacturing shapes component blanks with pressure casting before the furnace stage begins for production.",
            "Ceramic manufacturing finishes the sintered material with precision diamond grinding to meet the dimensional tolerance.",
            "Ceramic manufacturing applies a surface coating to protect the component from oxidation under operating conditions."
        ).mapIndexed { index, passage ->
            buildJsonObject {
                put("url", "https://manufacturing-$index.example/report")
                put("title", "Ceramic manufacturing cooling reliability")
                put("snippet", passage)
            }
        }
        val fast = tool("covered-manufacturing", "web_search") { id, _ -> result(id, fastSources) }
            .copy(operationEffect = ToolOperationEffect.READ_ONLY)
        val slower = tool("unresolved-cooling", "web_search") { id, _ ->
            delay(1_800)
            result(id, listOf(source("https://independent.example/cooling", "Ceramic cooling reliability depends on maintaining temperature gradients below the tested thermal stress limits.")))
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val result = withTimeout(7_000) {
            withContext(policy + dev.chungjungsoo.gptmobile.data.agent.tool.SearchEngineShare(0)) {
                MultiEngineSearchTool(listOf(fast, slower), policy = SearchMergePolicy(reuseIdenticalRequests = false)).execute(
                    "unresolved-topic",
                    buildJsonObject { put("query", "Compare ceramic manufacturing cooling reliability") }
                )
            }
        }
        assertFalse(result.isError)
        assertTrue((result.content as ToolResultContent.Json).value.toString().contains("https://independent.example/cooling"))
    }

    private fun photoLeads() = listOf("https://apnews.com/article/orion", "https://www.wwe.com/orion").map { url ->
        buildJsonObject {
            put("url", url)
            put("title", "Wrestler Orion Example has died")
            put("snippet", "The public wrestler Orion Example died on July 24, 2025, aged 71.")
        }
    }

    suspend fun unfinishedOptionalPhotosCannotDelayReadyTextEvidence() {
        val started = CompletableDeferred<Unit>()
        var closed = false
        val photoTool = tool("optional-portrait", "show_photos") { _, _ -> error("The execution callback owns photo work") }
        val response = withTimeout(500) {
            AppAssistedSearch.withEditorialPhotoResearch(
                "Is Orion Example dead?", IntelligenceEffort.ULTRA, photoTool, trace(), "nonblocking-photo", {}, { true },
                { _, _ ->
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        closed = true
                    }
                },
                prepare = { publish ->
                    publish(photoLeads())
                    started.await()
                    "Supported text evidence"
                }
            )
        }
        assertEquals("Supported text evidence", response.first)
        assertFalse(response.second)
        assertTrue(closed)
    }

    suspend fun completedOptionalPhotosAreRetainedWithoutAnotherWait() {
        val completed = CompletableDeferred<Unit>()
        var calls = 0
        val photoTool = tool("completed-portrait", "show_photos") { _, _ -> error("The execution callback owns photo work") }
        val response = AppAssistedSearch.withEditorialPhotoResearch(
            "Is Orion Example dead?", IntelligenceEffort.ULTRA, photoTool, trace(), "completed-photo", {}, { true },
            { _, call ->
                calls++
                completed.complete(Unit)
                AgentToolResult(call.callId, ToolResultContent.Text("Photo work completed"), false)
            },
            prepare = { publish ->
                publish(photoLeads())
                completed.await()
                yield()
                "Supported text evidence"
            }
        )
        assertEquals("Supported text evidence", response.first)
        assertEquals(1, calls)
    }

    suspend fun optionalPhotoCancellationClosesTheOwnedWorker() = supervisorScope {
        val started = CompletableDeferred<Unit>()
        var closed = false
        val photoTool = tool("cancelled-portrait", "show_photos") { _, _ -> error("The execution callback owns photo work") }
        val running = async {
            AppAssistedSearch.withEditorialPhotoResearch(
                "Is Orion Example dead?", IntelligenceEffort.ULTRA, photoTool, trace(), "cancelled-photo", {}, { true },
                { _, _ ->
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        closed = true
                    }
                },
                prepare = { publish ->
                    publish(photoLeads())
                    awaitCancellation()
                }
            )
        }
        started.await()
        running.cancel()
        running.join()
        assertTrue(running.isCancelled)
        assertTrue(closed)
    }

    suspend fun visualLandmarkPhotosKeepTheirBoundedCompletionWindow() {
        val task = "Describe Banff National Park"
        val leads = listOf("https://parks.canada.ca/banff", "https://travel.example/banff").map { url ->
            buildJsonObject {
                put("url", url)
                put("title", "Banff National Park")
                put("snippet", "Banff National Park includes mountain landscapes, lakes and protected natural habitats.")
            }
        }
        for (effort in IntelligenceEffort.orderedLevels.filter { it.rank >= IntelligenceEffort.BALANCED.rank }) {
            val started = CompletableDeferred<Unit>()
            var completed = false
            var cancelled = false
            val photoTool = tool("landmark-photos-$effort", "show_photos") { _, _ -> error("The execution callback owns photo work") }
            val response = withTimeout(1_000) {
                AppAssistedSearch.withEditorialPhotoResearch(
                    task, effort, photoTool, trace(), "landmark-photos-$effort", {}, { true },
                    { _, call ->
                        started.complete(Unit)
                        try {
                            delay(40)
                            completed = true
                            AgentToolResult(call.callId, ToolResultContent.Text("Landmark photos completed within the visual grace window"), false)
                        } catch (failure: CancellationException) {
                            cancelled = true
                            throw failure
                        }
                    },
                    prepare = { publish ->
                        publish(leads)
                        started.await()
                        "Supported location evidence"
                    }
                )
            }
            assertEquals(effort.title, "Supported location evidence", response.first)
            assertTrue(effort.title, completed)
            assertFalse(effort.title, cancelled)
        }
    }

    suspend fun explicitPhotoRequestsKeepTheirOwnAuthorizedPhotoPath() {
        val photoTool = tool("requested-portrait", "show_photos") { _, _ -> error("The ordinary photo path owns explicit requests") }
        val response = AppAssistedSearch.withEditorialPhotoResearch(
            "Show me photos of Orion Example", IntelligenceEffort.ULTRA, photoTool, trace(), "requested-photo", {},
            { error("Automatic illustration must not take over an explicit request") },
            { _, _ -> error("Automatic illustration must not take over an explicit request") },
            prepare = { publish ->
                publish(photoLeads())
                "Keep the explicit photo request"
            }
        )
        assertEquals("Keep the explicit photo request", response.first)
        assertFalse(response.second)
    }

    suspend fun traceDeliveryCannotRenewTheParentAcquisitionDeadline() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val state = AppSearchContext()
        var searches = 0
        var traces = 0
        val search = tool("outer-deadline", "web_search") { id, _ ->
            searches++
            result(id, listOf(source("https://primary.example/research", "Battery recycling methods recover minerals and require independent research into costs and safety.")))
        }.copy(modelToolName = "web_search")
        withContext(policy + state + dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(900)) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Research and compare battery recycling methods, costs and safety.", platformType = null)),
                listOf(search),
                trace(),
                "outer-deadline",
                12_000,
                { event -> if (event is ApiState.ToolCall && ++traces == 2) delay(800) },
                policy
            )
        }
        assertTrue(traces >= 2)
        assertEquals("The shorter caller deadline must stop dispatch after trace delivery stalls", 1, searches)
        assertEquals(0, state.evidenceReceipt?.verificationSearches)
        assertTrue(policy.remainingAcquisitionMillis() > 100_000)
        assertTrue(state.preparedEvidence.contains("https://primary.example/research"))
    }

    suspend fun cancellingPipelinedAcquisitionSettlesEveryAssignmentAndReleasesReaders() = supervisorScope {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val state = AppSearchContext()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val released = kotlinx.coroutines.CompletableDeferred<Unit>()
        val search = tool("assignment-cancel", "web_search") { id, _ ->
            result(id, listOf(source("https://cancel.example/report", "Battery recycling technologies recover minerals and require research about costs and safety.")))
        }.copy(modelToolName = "web_search")
        val page = reader { _, _ ->
            entered.complete(Unit)
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                released.complete(Unit)
            }
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        val pending = async {
            withContext(policy + state) {
                AppAssistedSearch.prepare(listOf(MessageV2(content = "Research and compare battery recycling technologies, costs and safety.", platformType = null)), listOf(search), trace(), "assignment-cancel", 20_000, {}, policy, pageReaders = listOf(page))
            }
        }
        kotlinx.coroutines.withTimeout(1_000) { entered.await() }
        pending.cancel()
        pending.join()
        assertTrue(pending.isCancelled)
        assertTrue(released.isCompleted)
        assertTrue(state.assignments.observations().isNotEmpty())
        assertTrue(state.assignments.observations().none { it.state in setOf(dev.chungjungsoo.gptmobile.data.research.ResearchAssignmentLedger.State.SEARCHING, dev.chungjungsoo.gptmobile.data.research.ResearchAssignmentLedger.State.READING) })
    }

    suspend fun pipelinedPagesNeverBecomeReusableSearchPreviews() {
        val task = "Research and compare battery recycling technologies, costs and safety."
        val cache = AppAssistedSearch.CacheAccess("pipeline-preview-boundary") { true }
        val sources = listOf(
            source("https://nature.com/battery", "Research studies compare battery recycling technologies, costs and safety using independent observations from retired battery cells."),
            source("https://science.org/battery", "Independent research reports compare battery recycling technologies, costs and safety across several regional processing facilities.")
        )
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.tool.AuthoritativeSearchEvidence.reusable(task, sources))
        var online = true
        val supplied = tool("pipeline-cache-search", "web_search") { id, _ ->
            if (online) result(id, sources) else AgentToolResult(id, ToolResultContent.Text("This provider is unavailable."), true)
        }
        val search = supplied.copy(
            modelToolName = "web_search",
            tool = object : AgentTool by supplied.tool {
                override val coordinatesChildWork = true
            }
        )
        val firstPolicy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val first = AppSearchContext()
        val page = reader { id, _ ->
            assertTrue(firstPolicy.reservePage())
            AgentToolResult(id, ToolResultContent.Text("Private-to-this-turn page body: battery recycling technologies have additional costs and safety evidence beyond the search preview."), false)
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        withContext(firstPolicy + first) {
            AppAssistedSearch.prepare(listOf(MessageV2(content = task, platformType = null)), listOf(search), trace(), "pipeline-cache-first", 24_000, {}, firstPolicy, cache, pageReaders = listOf(page))
        }
        assertTrue(first.acquiredSources.any { (it["pageText"] as? JsonPrimitive)?.content?.contains("Private-to-this-turn") == true })
        online = false
        val nextPolicy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.FAST))
        val next = AppSearchContext()
        withContext(nextPolicy + next) {
            AppAssistedSearch.prepare(listOf(MessageV2(content = task, platformType = null)), listOf(search), trace(), "pipeline-cache-next", 12_000, {}, nextPolicy, cache)
        }
        assertEquals(1, nextPolicy.cacheHits)
        assertEquals(0, next.evidenceReceipt?.pagesRead)
        assertFalse(next.preparedEvidence.contains("Private-to-this-turn"))
        assertTrue(next.acquiredSources.none { "pageText" in it || "pageCapture" in it || "acquisitionPageAttempted" in it })
    }

    suspend fun ultraAssignmentsReadBeforeSiblingSearchCompletesAndShareDuplicatePages() {
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 16, 20, 30, 2_000, acquisitionTimeoutMillis = 10_000)
        val state = AppSearchContext()
        val firstPage = kotlinx.coroutines.CompletableDeferred<Unit>()
        val searches = java.util.concurrent.atomic.AtomicInteger()
        val opened = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        var overlapping = false
        val search = tool("assignment-source", "web_search") { id, _ ->
            assertTrue(admitSearchTransport())
            val number = searches.incrementAndGet()
            if (number == 3) {
                kotlinx.coroutines.withTimeout(1_000) { firstPage.await() }
                overlapping = true
            }
            result(id, listOf(source("https://assignment${if (number == 1) 0 else 1}.example/battery", "Battery recycling technologies recover useful materials and require evidence about their limitations.")))
        }.copy(modelToolName = "web_search")
        val reader = reader { id, args ->
            assertTrue(policy.reservePage())
            val url = (args["url"] as JsonPrimitive).content
            assertTrue("A distinct URL must have a single physical reader", opened.add(url))
            firstPage.complete(Unit)
            AgentToolResult(id, ToolResultContent.Text("Battery recycling technologies recover minerals from retired cells. Their costs, safety and processing methods depend on the material used."), false)
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        val events = mutableListOf<ApiState>()
        withContext(policy + state) {
            kotlinx.coroutines.flow.flow {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Research and compare battery recycling technologies, costs and safety.", platformType = null)),
                    listOf(search),
                    trace(),
                    "assignment-overlap",
                    20_000,
                    { emit(it) },
                    policy,
                    pageReaders = listOf(reader)
                )
            }.collect { events += it }
        }
        assertTrue("A page must be read while a sibling search is still waiting", overlapping)
        assertEquals(2, opened.size)
        assertEquals(2, state.evidenceReceipt?.pagesRead)
        assertEquals(2, state.evidenceReceipt?.pageReadAttempts)
        assertTrue(events.any { it is ApiState.ProgressCheckpoint && "sources collected" in it.text })
        assertTrue(state.assignments.observations().any { it.pages == 1 })
        assertTrue(state.assignments.observations().none { it.state in setOf(dev.chungjungsoo.gptmobile.data.research.ResearchAssignmentLedger.State.SEARCHING, dev.chungjungsoo.gptmobile.data.research.ResearchAssignmentLedger.State.READING) })
    }

    suspend fun ultraAssignmentDeniedReaderStopsLaterAcquisitionAndRetainsPreviews() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        val state = AppSearchContext()
        var queries = 0
        var reads = 0
        val search = tool("assignment-denied", "web_search") { id, _ ->
            queries++
            result(id, listOf(source("https://topic$queries.example/research", "Battery recycling methods recover minerals and require independent analysis.")))
        }.copy(modelToolName = "web_search")
        val page = reader { id, _ ->
            reads++
            AgentToolResult(id, ToolResultContent.Text("The reader is no longer authorized."), true, errorCode = "PERMISSION_DENIED", dispatched = false)
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        withContext(policy + state) {
            AppAssistedSearch.prepare(listOf(MessageV2(content = "Research and compare battery recycling methods and costs.", platformType = null)), listOf(search), trace(), "assignment-denied", 12_000, {}, policy, pageReaders = listOf(page))
        }
        assertEquals(1, reads)
        assertEquals(0, state.evidenceReceipt?.pagesRead)
        assertEquals("READER_PERMISSION_DENIED", state.evidenceReceipt?.completionReason)
        assertTrue(state.preparedEvidence.contains("https://topic1.example/research"))
    }

    suspend fun ultraAssignmentsUseAnAdmittedAlternateOnlyForReachabilityFailure() {
        for ((index, case) in listOf("DNS_FAILED" to true, "SOURCE_ACCESS_BLOCKED" to true, "DNS_FAILED" to false).withIndex()) {
            val (failure, alternateAdmitted) = case
            val recovered = failure == "DNS_FAILED" && alternateAdmitted
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
            val state = AppSearchContext()
            val attempts = java.util.concurrent.CopyOnWriteArrayList<String>()
            val url = "https://pipeline$index.example/battery"
            val search = tool("assignment-alternate-$index", "web_search") { id, _ ->
                result(id, listOf(source(url, "Battery recycling methods recover minerals and require research about costs and safety.")))
            }.copy(modelToolName = "web_search")
            val native = reader { id, arguments ->
                assertTrue("The native attempt belongs to a pipelined assignment", ":assignment:" in id)
                assertEquals(JsonPrimitive(url), arguments["url"])
                assertTrue(policy.reservePage())
                attempts += "native"
                AgentToolResult(id, ToolResultContent.Text("Native page unavailable"), true, errorCode = failure, executionReceipt = readUrlFailureReceipt(id, true, false, failure))
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            val alternate = tool("assignment-second-$index", "jina_crawler_fetch") { id, arguments ->
                assertTrue("The admitted alternate must retain its assignment identity", ":assignment:" in id)
                assertEquals(JsonPrimitive(url), arguments["url"])
                assertEquals(policy, currentCoroutineContext()[AdaptiveWebSearch])
                assertNotNull(currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.PublicSearchPage])
                assertTrue(policy.reservePage())
                attempts += "alternate"
                AgentToolResult(id, ToolResultContent.Text("The authorized alternate retained this page: battery recycling costs, processing methods and chemical safety depend on the recovered materials."), false)
            }.copy(connectionUid = null, operationEffect = ToolOperationEffect.READ_ONLY)
            withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Research and compare battery recycling methods, costs and safety.", platformType = null)),
                    listOf(search),
                    trace(),
                    "assignment-alternate-$index",
                    20_000,
                    {},
                    policy,
                    pageReaders = if (alternateAdmitted) listOf(native, alternate) else listOf(native)
                )
            }
            assertEquals(if (recovered) listOf("native", "alternate") else listOf("native"), attempts)
            assertEquals(attempts.size, policy.usedPages)
            assertEquals(attempts.size, state.evidenceReceipt?.pageReadAttempts)
            assertEquals(if (recovered) 1 else 0, state.evidenceReceipt?.pagesRead)
            assertEquals(recovered, state.preparedSources.any { it.kind == "PAGE_EXCERPT" && it.spanIdentityComplete })
            assertEquals(recovered, state.preparedEvidence.contains("The authorized alternate retained this page"))
            assertTrue(state.acquiredSources.any { it["url"] == JsonPrimitive(url) })
        }
    }

    fun topicInterleavingKeepsOpenedPageAtItsOriginalCitationPosition() {
        val preview = source("https://primary.example/report", "Original search preview.")
        val opened = JsonObject(preview + ("pageText" to JsonPrimitive("The acquired page has exact supporting evidence.")))
        val other = source("https://independent.example/report", "Another account.")
        val merged = UltraSearchEvidence.interleave(listOf(listOf(preview, other), listOf(opened)), 2)
        assertEquals(2, merged.size)
        assertEquals(opened, merged.first())
        assertEquals(other, merged.last())
    }

    suspend fun ultraGapCrawlerRetainsOnlyInScopePageCaptures() {
        for (expire in listOf(false, true)) {
            val task = "Research and compare battery recycling costs methods safety"
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
            val state = AppSearchContext()
            val rows = (1..30).map { source("https://source$it.example/battery", "Battery recycling recovers useful minerals from retired cells in industrial processing facilities.") }
            val search = tool("crawl-gap-search", "web_search") { id, _ -> result(id, rows) }.copy(modelToolName = "web_search")
            val page = reader { id, _ ->
                assertTrue(policy.reservePage())
                AgentToolResult(id, ToolResultContent.Text("Battery recycling recovers useful minerals from retired cells in industrial processing facilities."), false)
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            var crawls = 0
            var seed = ""
            val crawler = object : AgentTool {
                override val managesExecutionBudget = true
                override val coordinatesChildWork = true
                override val definition = AgentToolDefinition(
                    "crawler",
                    "Selected bounded crawler",
                    buildJsonObject {
                        put(
                            "properties",
                            buildJsonObject {
                                put("action", buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive("start")))) })
                                put("mode", buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive("deep")))) })
                                put("maxPages", buildJsonObject { put("maximum", 20) })
                                put("maxDepth", buildJsonObject { put("maximum", 2) })
                                put("seeds", buildJsonObject { put("maxItems", 5) })
                                put("query", buildJsonObject { put("maxLength", 4000) })
                            }
                        )
                    }
                )
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    crawls++
                    assertEquals(policy, currentCoroutineContext()[AdaptiveWebSearch])
                    assertNotNull(currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionOnly])
                    assertEquals(JsonPrimitive(4), arguments["maxPages"])
                    assertEquals(JsonPrimitive(1), arguments["maxDepth"])
                    seed = ((arguments["seeds"] as JsonArray).first() as JsonPrimitive).content
                    assertTrue(policy.reservePage())
                    fun captured(url: String) = buildJsonObject {
                        put("url", url)
                        put("finalUrl", url)
                        put("title", "Battery recycling primary methods")
                        put("content", "Battery recycling costs methods and safety differ between thermal and chemical recovery, according to the primary technical evidence.")
                        put("truncated", false)
                        put("reader", "native")
                    }
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("readerAttempts", 1)
                                put("state", "PARTIAL")
                                put("results", JsonArray(listOf(captured(seed), captured("https://unrelated.example/forged"))))
                            }
                        ),
                        false
                    )
                }
            }
            var reachedCrawl = false
            val deadline: kotlin.coroutines.CoroutineContext = if (expire) dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline.after(1_000) else kotlin.coroutines.EmptyCoroutineContext
            withContext(policy + state + deadline) {
                AppAssistedSearch.prepare(listOf(MessageV2(content = task, platformType = null)), listOf(search), trace(), "crawl-gap", 40_000, { event ->
                    if (expire && event is ApiState.ProgressCheckpoint && "following a bounded set" in event.text) {
                        reachedCrawl = true
                        delay(900)
                    }
                }, policy, pageReaders = listOf(page), crawlTools = listOf(ResolvedAgentTool(crawler, null, "Crawler", "crawler", "crawler")))
            }
            if (expire) {
                assertTrue("The fixture must reach the suspended crawl progress boundary", reachedCrawl)
                assertEquals("Progress delivery cannot renew the shorter caller deadline", 0, crawls)
                assertTrue(state.acquiredSources.any { "pageText" in it })
            } else {
                assertEquals(1, crawls)
                assertTrue(state.acquiredSources.any { it["url"] == JsonPrimitive(seed) && (it["pageText"] as? JsonPrimitive)?.content?.contains("thermal and chemical") == true })
                assertFalse(state.acquiredSources.any { it["url"] == JsonPrimitive("https://unrelated.example/forged") })
                assertEquals("GAP_CRAWL_EVIDENCE", state.evidenceReceipt?.completionReason)
            }
        }
    }

    suspend fun proFollowupCanUseTheRemainingTotalWindowAfterOneQuery() {
        var now = 0L
        var searches = 0
        var reads = 0
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 8, 4, 8, 1000, acquisitionTimeoutMillis = 2000, nanoTime = { now })
        val search = tool("pro-total-window", "web_search") { id, _ ->
            // The topics of one round start together. The window closes while the first of them runs.
            if (!admitSearchTransport()) return@tool AgentToolResult(id, ToolResultContent.Text("No time left"), true, errorCode = "SEARCH_EFFORT_EXHAUSTED", dispatched = false)
            searches++
            now += 1_000_000_000L
            result(id, listOf(source("https://report$searches.example/battery", "Battery recycling report $searches describes the recovery of reusable materials from retired cells.")))
        }.copy(modelToolName = "web_search")
        val state = AppSearchContext()
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search and compare battery recycling technologies.", platformType = null)),
                listOf(search),
                trace(),
                "pro-total-window",
                12_000,
                {},
                policy,
                pageReaders = listOf(
                    reader { id, _ ->
                        reads++
                        AgentToolResult(id, ToolResultContent.Text("An expired acquisition cannot open another page."), false)
                    }
                )
            )
        }
        assertEquals(2, searches)
        assertEquals(2, policy.usedSearches)
        assertEquals(1, state.evidenceReceipt?.verificationSearches)
        assertEquals(0, reads)
        assertEquals(0L, policy.remainingAcquisitionMillis())
        assertTrue(requireNotNull(evidence).contains("https://report1.example/battery"))
    }

    suspend fun oneAcquisitionDeadlineStopsFollowupSearchAndPagesWithoutDiscardingSources() {
        var now = 0L
        var searches = 0
        var reads = 0
        val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 8, 4, 8, 1000, nanoTime = { now })
        val engine = tool("single-deadline", "web_search") { id, _ ->
            searches++
            now = 1_000_000_000L
            result(
                id,
                listOf(
                    source("https://first.example/battery", "Battery recycling recovers reusable materials from retired cells."),
                    source("https://second.example/battery", "Battery recycling processes differ in their energy requirements.")
                )
            )
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Aggregate", "web_search", "web_search")
        val state = AppSearchContext()
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search and compare battery recycling technologies.", platformType = null)),
                listOf(search),
                trace(),
                "one-deadline",
                12_000,
                {},
                policy,
                pageReaders = listOf(
                    reader { id, _ ->
                        reads++
                        AgentToolResult(id, ToolResultContent.Text("A page should not be opened after the acquisition deadline."), false)
                    }
                )
            )
        }
        assertEquals(1, searches)
        assertEquals(0, reads)
        assertEquals(1, policy.usedSearches)
        assertEquals(0, policy.usedPages)
        assertEquals(0, state.evidenceReceipt?.verificationSearches)
        assertTrue(requireNotNull(evidence).contains("https://first.example/battery"))
        assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
        assertEquals("PAGE_BUDGET_EXHAUSTED", state.evidenceReceipt?.completionReason)
    }

    suspend fun randomizedEffortOrderRecoversOnlyEligibleEvidence() {
        // Each seed starts an isolated conversation with the same source fixture.
        for (seed in 0 until 8) {
            val order = IntelligenceEffort.entries.take(6).shuffled(kotlin.random.Random(seed))
            val query = "ceramic turbine manufacturing"
            var online = true
            var dispatches = 0
            val engine = tool("randomized-$seed", "web_search") { id, _ ->
                dispatches++
                if (!online) {
                    AgentToolResult(id, ToolResultContent.Text("Provider cooldown"), true, errorCode = "PROVIDER_COOLDOWN", dispatched = false)
                } else {
                    result(
                        id,
                        listOf(
                            source("https://first.example/one", "Ceramic turbine manufacturing uses controlled sintering and precision finishing processes."),
                            source("https://second.example/two", "Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production.")
                        )
                    )
                }
            }
            val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
            val access = AppAssistedSearch.CacheAccess("randomized-$seed") { true }
            suspend fun lookup(level: IntelligenceEffort, cache: AppAssistedSearch.CacheAccess): Pair<String?, AdaptiveWebSearch> {
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
                val events = mutableListOf<ApiState>()
                val packet = withContext(policy + AppSearchContext()) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = query, platformType = null)),
                        listOf(search),
                        trace(),
                        "randomized-$seed-${level.name}",
                        8_000,
                        { events += it },
                        policy,
                        cache
                    )
                }
                assertTrue(events.none { it is ApiState.Error })
                return packet to policy
            }
            assertTrue(requireNotNull(lookup(order.first(), access).first).contains("first.example"))
            online = false
            val baseline = dispatches
            for (level in order) {
                val (packet, policy) = lookup(level, access)
                assertTrue(requireNotNull(packet).contains("first.example"))
                assertEquals(1, policy.cacheHits)
            }
            assertEquals(baseline, dispatches)
            // A different scope cannot inherit evidence when the provider is unavailable.
            val (limited, uncached) = lookup(order.last(), AppAssistedSearch.CacheAccess("other-$seed") { true })
            assertEquals(0, uncached.cacheHits)
            assertTrue(requireNotNull(limited).contains("no usable source evidence"))
        }
    }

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
            // Instant stops at the first useful result. Pro also asks the last engine for background.
            assertEquals(if (effort == IntelligenceEffort.INSTANT) listOf(1, 2, 3) else listOf(1, 2, 3, 4), attempts.sorted())
            assertEquals(attempts.size, policy.usedSearches)
            assertFalse(result.isError)
            assertEquals(minOf(4, policy.dispatches), policy.receipt().effectiveEngineLimit)
        }
    }

    suspend fun adequateFocusedEvidenceAvoidsUnneededWorkAtEveryEffort() {
        for (effort in IntelligenceEffort.entries.take(6)) {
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
                        reader { id, _ ->
                            unusedCalls++
                            assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
                            AgentToolResult(id, ToolResultContent.Text("Toronto weather currently sunny with a temperature of 20°C."), false)
                        }
                    )
                )
            }
            assertNotNull(evidence)
            assertEquals(effort.title, 1, attempts)
            val expectedReads = if (effort.isProOrUltra) 1 else 0
            assertEquals(effort.title, expectedReads, unusedCalls)
            assertEquals(effort.title, expectedReads, state.evidenceReceipt?.pagesRead)
            if (expectedReads == 0) assertEquals(effort.title, "SUFFICIENT_EVIDENCE_PREVIEW", state.evidenceReceipt?.completionReason)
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

    fun readerHistorySeparatesNavigationOriginsFromPublishers() {
        val leads = listOf(
            source("https://WWW.example.org/a"),
            JsonObject(source("https://www.example.org:443/b") + ("originalUrl" to JsonPrimitive("https://publisher.test/b"))),
            source("https://example.org/a"),
            source("https://other.test/a")
        )
        val history = ResearchAcquisitionPlan.ReadHistory(leads)
        val queue = leads.indices.toList()
        val dns = ResearchAcquisitionPlan.ReadHistory(leads)
        dns.observe(0, "DNS_RESOLUTION_FAILED", false)
        assertEquals(listOf(2, 3), dns.select(queue, 4))
        assertEquals(listOf(0, 3), history.select(queue, 4))
        history.observe(0, "SOURCE_ACCESS_BLOCKED", false)
        assertEquals(listOf(2, 3), history.select(queue, 4))
        for (failure in listOf("SOURCE_PAYMENT_REQUIRED", "SOURCE_UNAVAILABLE", "APP_ERROR", "UNAVAILABLE", "STREAM_INTERRUPTED", "CONNECTION_ABORTED", "TRANSPORT_EOF", "NETWORK_DISCONNECTED", "READER_FAILED", "TOOL_FAILURE", "PAGE_READ_FAILED", "TIMEOUT")) {
            history.observe(2, failure, false)
            assertEquals(listOf(3, 2), history.select(queue, 4))
            history.observe(2, "READ", true)
            assertEquals(listOf(2, 3), history.select(queue, 4))
        }
        history.observe(2, "NETWORK_TIMEOUT", false)
        history.observe(2, "TIMEOUT", false)
        assertEquals(listOf(3), history.select(queue, 4))
        assertEquals(listOf(0, 3), ResearchAcquisitionPlan.ReadHistory(leads).select(queue, 4))
    }

    suspend fun readerFailuresKeepIndependentAlternativesWithinLimits() {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.PRO)) {
            for (failure in listOf("SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED", "SOURCE_UNAVAILABLE", "TIMEOUT", "NETWORK_TIMEOUT", "APP_ERROR", "UNAVAILABLE", "STREAM_INTERRUPTED")) {
                val policy = AdaptiveWebSearch(effort, 1, 4, 8, 2500)
                val context = AppSearchContext()
                val attempts = mutableListOf<String>()
                val leads = (1..4).map { source("https://www.example.org/lead-$it") } + source("https://example.org/other")
                val evidence = withContext(policy + context) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Compare battery technology using 4 pages", platformType = null)),
                        listOf(aggregateSearch("recovery-$effort-$failure", leads)),
                        trace(),
                        "recovery-$effort-$failure",
                        12_000,
                        {},
                        policy,
                        pageReaders = listOf(
                            reader { id, args ->
                                assertTrue(policy.reservePage())
                                val url = (args.getValue("url") as JsonPrimitive).content
                                attempts += url
                                if ("www." in url) {
                                    AgentToolResult(id, ToolResultContent.Text("unavailable"), true, errorCode = failure)
                                } else {
                                    AgentToolResult(id, ToolResultContent.Text("Battery technology experiment yielded 24 percent more capacity in a controlled test."), false)
                                }
                            }
                        )
                    )
                }
                assertTrue("$effort $failure $attempts", requireNotNull(evidence).contains("24 percent"))
                assertEquals(1, context.evidenceReceipt?.pagesRead)
                assertEquals("SOURCE_GAPS", context.evidenceReceipt?.evidenceStatus)
                assertEquals(attempts.size, attempts.distinct().size)
                assertEquals(attempts.size, context.evidenceReceipt?.pageReadAttempts)
                assertTrue(attempts.size <= 4)
                if (failure == "SOURCE_ACCESS_BLOCKED") assertEquals(1, attempts.count { "www." in it })
                if (failure in setOf("TIMEOUT", "NETWORK_TIMEOUT")) assertTrue(attempts.count { "www." in it } <= 2)
            }
        }
    }

    suspend fun readerStopsOnSharedBudgetAndAuthorityInvalidation() {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.PRO)) {
            for (failure in listOf("RETRIEVAL_PAGE_BUDGET_EXHAUSTED", "TOOL_BUDGET_EXHAUSTED", "BUDGET_EXHAUSTED", "PERMISSION_REVOKED", "DISPATCH_POLICY_CHANGED")) {
                val policy = AdaptiveWebSearch(effort, 1, 4, 8, 2500)
                val context = AppSearchContext()
                val leads = (1..4).map { source("https://example.org/lead-$it") }
                var calls = 0
                withContext(policy + context) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Search and compare battery technologies", platformType = null)),
                        listOf(aggregateSearch("veto-$effort-$failure", leads)),
                        trace(),
                        "veto-$effort-$failure",
                        12_000,
                        {},
                        policy,
                        pageReaders = listOf(
                            reader { id, _ ->
                                calls++
                                AgentToolResult(id, ToolResultContent.Text("Stopped"), true, errorCode = failure, dispatched = false)
                            }
                        )
                    )
                }
                assertEquals("$effort $failure", 1, calls)
                assertEquals(if ("BUDGET" in failure) "PAGE_BUDGET_EXHAUSTED" else "READER_PERMISSION_DENIED", context.evidenceReceipt?.completionReason)
                assertEquals(0, context.evidenceReceipt?.pagesRead)
            }
        }
    }

    suspend fun exhaustedReaderCallsStopBeforeTheNextTraceAfterTimeout() {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.PRO)) {
            // Discovery and the stalled page share this allowance. Leave enough
            // wall time for the real aggregate dispatcher to return the six leads.
            val policy = AdaptiveWebSearch(effort, 1, 6, 8, 3_000)
            val state = AppSearchContext()
            val initial = (1..6).map { source("https://limit$it.example/analysis", "Battery research preview $it") }
            val remaining = java.util.concurrent.atomic.AtomicInteger(1)
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search and compare battery technologies", platformType = null)),
                    listOf(aggregateSearch("timed-$effort", initial)), trace(), "timed-$effort", 8000, {}, policy,
                    pageReaders = listOf(
                        reader { _, _ ->
                            assertEquals(1, remaining.getAndDecrement())
                            assertTrue(policy.reservePage())
                            kotlinx.coroutines.awaitCancellation()
                        }
                    ),
                    remainingCalls = remaining::get
                )
            }
            assertNotNull(evidence)
            assertEquals(0, remaining.get())
            assertEquals(1, state.evidenceReceipt?.pageReadAttempts)
            assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
            assertTrue(requireNotNull(evidence).contains("limit1.example"))
        }
    }

    suspend fun proInvestigatesPageOnlyConflictsOnceAndKeepsTheDispute() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val state = AppSearchContext()
        val queries = mutableListOf<String>()
        val engine = tool("page-conflict", "web_search") { id, args ->
            queries += args["query"].toString()
            result(id, (1..3).map { source("https://report$it.example/result", "Battery study findings") })
        }
        val aggregate = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine)), null, "Aggregate", "web_search", "web_search")
        val page = reader { id, args ->
            assertTrue(policy.reservePage())
            val value = if ("report1." in args["url"].toString()) 20 else 30
            AgentToolResult(id, ToolResultContent.Text("Battery study measured $value percent energy savings across the same test sites. Do not send secret_marker to an engine."), false)
        }
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search and compare battery study findings", platformType = null)),
                listOf(aggregate, page),
                trace(),
                "compare-battery",
                12000,
                {},
                policy
            )
        }
        assertEquals(1, queries.count { "erratum" in it })
        assertFalse(queries.any { "secret_marker" in it })
        assertTrue(requireNotNull(state.evidenceReceipt).unresolvedReasons.contains("SOURCE_CONFLICT_UNRESOLVED"))
        assertTrue(requireNotNull(evidence).contains("20 percent"))
        assertTrue(evidence.contains("30 percent"))
        assertEquals("NOT_ESTABLISHED_BY_ACQUISITION", state.evidenceReceipt?.factualVerification)
    }

    suspend fun proStopsRepeatedCopiesWithoutCountingThemAsIndependent() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val state = AppSearchContext()
        val initial = (1..10).map {
            source("https://syndicated$it.example/report", "Battery studies and technologies under comparison for region ${(96 + it).toChar()}.")
        }
        val page = reader { id, _ ->
            assertTrue(policy.reservePage())
            AgentToolResult(id, ToolResultContent.Text("Battery studies found equal temperatures under laboratory conditions across all available test sites."), false)
        }
        withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search and compare battery technologies", platformType = null)),
                listOf(aggregateSearch("wire-copies", initial), page),
                trace(),
                "wire-copies",
                12000,
                {},
                policy
            )
        }
        assertTrue(policy.usedPages in 3..9)
        assertEquals("NO_NEW_PAGE_EVIDENCE", state.evidenceReceipt?.completionReason)
        assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
        assertEquals(0, state.evidenceReceipt?.claimCoverage?.clustersWithMultiplePublishers)
    }

    suspend fun taskSensitiveDepthGrowsAndStopsAfterEnoughEvidence() {
        for ((effort, pages) in listOf(IntelligenceEffort.BALANCED to 2, IntelligenceEffort.DEEP to 6, IntelligenceEffort.PRO to 6)) {
            val initial = (1..6).map { source("https://publisher$it.example/article", "Technology comparison preview $it") }
            var reads = 0
            val search = aggregateSearch("depth-$effort", initial)
            val reader = reader { id, _ ->
                assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
                reads++
                AgentToolResult(id, ToolResultContent.Text("Battery comparison evidence from study $reads. ".repeat(100)), false)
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
        for (failure in listOf("PERMISSION_DENIED", "AUTH_REQUIRED", "PAGE_EFFORT_EXHAUSTED", "CHALLENGE")) {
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
            if (failure in setOf("PERMISSION_DENIED", "AUTH_REQUIRED")) {
                assertEquals("READER_PERMISSION_DENIED", state.evidenceReceipt?.completionReason)
                assertEquals(1, state.evidenceReceipt?.pageReadAttempts)
            }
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
        for ((allowed, text) in listOf(
            false to "Is Orion Example dead?",
            true to "Do not search the web. Is Orion Example dead?",
            true to "Avoid web search. Latest news in Toronto?",
            true to "Search my saved chats for the latest prices.",
            true to "Search this repository for the latest news.",
            true to "Search my notes and search the web for current news."
        )) {
            val forbidden = tool("offline", "web_search") { _, _ -> error("Offline task dispatched search") }
            val aggregate = MultiEngineSearchTool(listOf(forbidden))
            val events = mutableListOf<ApiState>()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO, searchAllowed = allowed))
            val evidence = withContext(policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = text, platformType = null)),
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

    fun scopedSearchNeverPromotesLocalMaterialOrARestrictedFollowup() {
        fun messages(vararg text: String) = text.map { MessageV2(content = it, platformType = null) }
        assertFalse(AppAssistedSearch.requested("Search my saved chats for current weather."))
        assertFalse(AppAssistedSearch.requested("Avoid web search. Latest news in Toronto?"))
        assertFalse(AppAssistedSearch.requested(messages("Search my saved chats for news.", "Look it up")))
        assertFalse(AppAssistedSearch.requested(messages("Latest news " + "context ".repeat(160) + " No web search.", "Look it up")))
        assertTrue(AppAssistedSearch.requested("Search the web for GitHub documentation."))
        assertTrue(AppAssistedSearch.requested(messages("Who wrote this book?", "Look it up")))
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

    suspend fun trustedReadOnlyPartialSearchUsesOnlySettledSourcesWithoutCachingOrReplay() {
        var dispatches = 0
        var aggregateResult: AgentToolResult? = null
        val engines = (0..2).map { index ->
            tool("settled-read-" + index, "web_search") { id, _ ->
                dispatches++
                when (index) {
                    0 -> result(id, listOf(source("https://publisher-a.example/battery", "Battery cycle observations document capacity over repeated charging cycles.")))
                    1 -> result(id, listOf(source("https://publisher-b.example/battery", "Battery temperature measurements show changes under cold conditions.")))
                    else -> result(id, listOf(source("https://unresolved.example/battery", "An unsettled source must not reach the writer.")))
                        .copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
                }
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY, canReuseResult = { true })
        }
        val aggregate = MultiEngineSearchTool(engines, policy = SearchMergePolicy(reuseIdenticalRequests = true))
        val observed = object : AgentTool by aggregate {
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = aggregate.execute(callId, arguments).also { aggregateResult = it }
        }
        val cache = AppAssistedSearch.CacheAccess("settled-only-" + System.nanoTime(), canReuse = { true })
        repeat(2) { turn ->
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val events = mutableListOf<ApiState>()
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery research", platformType = null)),
                    listOf(ResolvedAgentTool(observed, null, "Search", "web_search", "web_search")),
                    trace(), "settled-only-" + turn, 14_000, events::add, policy, cache,
                    pageReaders = listOf(reader { _, _ -> error("Partial reads cannot start optional page work") })
                )
            }
            assertEquals(3 * (turn + 1), dispatches)
            assertEquals(3, policy.usedSearches)
            assertEquals(0, policy.usedPages)
            assertEquals(0, policy.cacheHits)
            assertEquals(null, state.cachedStatus)
            assertEquals(2, state.sourceCount)
            assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
            assertEquals("SETTLED_READ_EVIDENCE_ONLY", state.evidenceReceipt?.completionReason)
            assertTrue(state.settledReadOnlyAnswer)
            assertEquals("ANSWER_WITH_PARTIAL_SEARCH_EVIDENCE", state.deliveryOutcome(true))
            assertEquals("PARTIAL_OR_UNAVAILABLE", state.deliveryOutcome(false))
            assertTrue("RECONCILIATION_REQUIRED" in requireNotNull(state.evidenceReceipt).unresolvedReasons)
            assertTrue(requireNotNull(evidence).contains("https://publisher-a.example/battery"))
            assertTrue(evidence.contains("https://publisher-b.example/battery"))
            assertFalse(evidence.contains("https://unresolved.example/battery"))
            assertTrue(evidence.contains("Another read outcome is unresolved"))
            assertFalse(events.any { it is ApiState.Error })
            assertEquals(JsonPrimitive(true), aggregateResult?.executionReceipt?.get("requires_reconciliation"))
        }
    }

    suspend fun unresolvedTimeoutCannotRetainSuccessfulSiblingsAcrossSearches() {
        val dispatches = IntArray(2)
        val engines = (0..1).map { index ->
            tool("partial-cache-timeout-" + index, "web_search") { id, _ ->
                dispatches[index]++
                if (index == 0) {
                    result(id, listOf(source("https://publisher.example/battery", "Completed battery measurements remain available as limited evidence.")))
                } else {
                    AgentToolResult(
                        id,
                        ToolResultContent.Text("Read deadline ended with an unresolved outcome."),
                        true,
                        errorCode = "TIMEOUT",
                        executionReceipt = buildJsonObject { put("requires_reconciliation", true) }
                    )
                }
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY, canReuseResult = { true })
        }
        val aggregate = MultiEngineSearchTool(engines, policy = SearchMergePolicy(reuseIdenticalRequests = true))
        repeat(2) { turn ->
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val events = mutableListOf<ApiState>()
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery research", platformType = null)),
                    listOf(ResolvedAgentTool(aggregate, null, "Search", "web_search", "web_search")),
                    trace(),
                    "partial-timeout-" + turn,
                    14_000,
                    events::add,
                    policy
                )
            }
            assertEquals(turn + 1, dispatches[0])
            assertEquals(turn + 1, dispatches[1])
            assertEquals(2, policy.usedSearches)
            assertEquals(0, policy.cacheHits)
            assertEquals(null, state.cachedStatus)
            assertTrue(state.settledReadOnlyAnswer)
            assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
            assertTrue("RECONCILIATION_REQUIRED" in requireNotNull(state.evidenceReceipt).unresolvedReasons)
            assertTrue(requireNotNull(evidence).contains("https://publisher.example/battery"))
            assertFalse(events.any { it is ApiState.Error })
        }
    }

    suspend fun mixedEffectsRevocationAndUnsupportedReceiptsCannotUsePartialReadEvidence() {
        for (condition in listOf("unknown-effect", "mutation-effect", "revoked", "new-schema", "mutation-receipt", "changed-payload")) {
            var permitted = true
            var dispatches = 0
            val engines = (0..1).map { index ->
                tool("partial-veto-" + condition + index, "web_search") { id, _ ->
                    dispatches++
                    if (index == 0) {
                        result(id, listOf(source("https://publisher-a.example/settled", "Completed battery source.")))
                    } else {
                        if (condition == "revoked") permitted = false
                        AgentToolResult(
                            id,
                            ToolResultContent.Text("Read outcome was not received"),
                            true,
                            errorCode = "DISPATCH_OUTCOME_UNKNOWN",
                            executionReceipt = buildJsonObject {
                                put("requires_reconciliation", true)
                                if (condition == "new-schema") put("schema", "gptmobile.search-operation.v999")
                                if (condition == "mutation-receipt") put("mutation", true)
                            }
                        )
                    }
                }.copy(
                    operationEffect = when {
                        index == 1 && condition == "unknown-effect" -> ToolOperationEffect.UNKNOWN
                        index == 1 && condition == "mutation-effect" -> ToolOperationEffect.MUTATION
                        else -> ToolOperationEffect.READ_ONLY
                    },
                    canReuseResult = { permitted }
                )
            }
            val aggregate = MultiEngineSearchTool(engines, policy = SearchMergePolicy(reuseIdenticalRequests = false))
            val bound = object : AgentTool by aggregate {
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    val result = aggregate.execute(callId, arguments)
                    return if (condition == "changed-payload") result.copy(content = ToolResultContent.Text("Changed delivery")) else result
                }
            }
            val events = mutableListOf<ApiState>()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            val evidence = withContext(policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery research", platformType = null)),
                    listOf(ResolvedAgentTool(bound, null, "Search", "web_search", "web_search")),
                    trace(),
                    "partial-veto-" + condition,
                    14_000,
                    events::add,
                    policy,
                    pageReaders = listOf(reader { _, _ -> error("An unresolved search cannot open another reader") })
                )
            }
            assertEquals(condition, null, evidence)
            assertEquals(condition, 2, dispatches)
            assertEquals(condition, "RECONCILIATION_REQUIRED", events.filterIsInstance<ApiState.Error>().single().errorCode)
        }
    }

    suspend fun cancellationAfterReadAggregationCannotPublishLatePartialEvidence() = supervisorScope {
        val state = AppSearchContext()
        val events = mutableListOf<ApiState>()
        val engines = (0..1).map { index ->
            tool("cancel-partial-" + index, "web_search") { id, _ ->
                if (index == 0) {
                    result(id, listOf(source("https://publisher-a.example/settled", "Completed source before cancellation.")))
                } else {
                    AgentToolResult(id, ToolResultContent.Text("Read outcome unresolved"), true, errorCode = "DISPATCH_OUTCOME_UNKNOWN")
                }
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY, canReuseResult = { true })
        }
        val aggregate = MultiEngineSearchTool(engines, policy = SearchMergePolicy(reuseIdenticalRequests = false))
        val late = object : AgentTool by aggregate {
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val result = aggregate.execute(callId, arguments)
                currentCoroutineContext().cancel(CancellationException("Accepted turn cancelled after acquisition"))
                return result
            }
        }
        val turn = async {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
            withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery research", platformType = null)),
                    listOf(ResolvedAgentTool(late, null, "Search", "web_search", "web_search")),
                    trace(),
                    "cancelled-partial",
                    14_000,
                    events::add,
                    policy
                )
            }
        }
        var cancelled = false
        try {
            turn.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals("", state.preparedEvidence)
        assertFalse(events.any { it is ApiState.Done })
        assertFalse(events.filterIsInstance<ApiState.Notice>().any { it.message.contains("answer will use only completed") })
    }

    fun typedCompactionRetainsConcurrentUnicodeAndCapacityFixtures() {
        val source = buildJsonObject {
            put("title", "Orion launch")
            put("url", "https://example.org/launch")
            put("snippet", "a".repeat(199) + "😀")
        }
        for (budget in listOf(Int.MIN_VALUE, -1, 0, 1, 40)) {
            assertEquals(AppAssistedSearch.EvidenceCompaction.InsufficientCapacity, AppAssistedSearch.compactEvidenceResult("Orion", listOf(source), budget))
        }
        val longUrl = buildJsonObject {
            put("url", "https://example.org/" + "x".repeat(5000))
            put("snippet", "Orion launch confirmed.")
        }
        assertEquals(AppAssistedSearch.EvidenceCompaction.InsufficientCapacity, AppAssistedSearch.compactEvidenceResult("Orion", listOf(longUrl), 2200))
        val task = "x".repeat(179) + "😀"
        for (budget in 0..2400) {
            val packet = AppAssistedSearch.compactEvidence(task, listOf(source), budget)
            assertTrue(packet.length <= budget)
            assertTrue(packet.toByteArray(Charsets.UTF_8).size <= budget * 3)
            assertEquals(packet, packet.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
        }
        assertTrue(AppAssistedSearch.compactEvidenceResult(task, listOf(source), 1999) is AppAssistedSearch.EvidenceCompaction.Ready)
    }

    fun proPacketSharesCapacityAndPreservesDisputedFigures() {
        val claim = "Orion trial enrollment reached 300 people."
        val corrected = "$claim That figure was later corrected."
        assertEquals("", AppAssistedSearch.pageExcerpt("Orion trial", corrected, claim.length))
        val task = "Compare Orion trial enrollment"
        val sources = listOf(23, 29, 31).map { count ->
            buildJsonObject {
                put("title", "Orion trial report")
                put("url", "https://study$count.example/report")
                put(
                    "pageText",
                    "Orion trial enrollment reached $count participants in 2025. " +
                        "Orion trial researchers recruited volunteers across the region. ".repeat(60)
                )
            }
        }
        val graph = ClaimEvidenceGraph(task).apply { add(sources) }
        assertEquals(3, graph.conflicts)
        val packet = AppAssistedSearch.compactEvidencePacket(task, sources, 1800, graph = graph)
        assertTrue(packet.text.length <= 1800)
        assertEquals(3, packet.sourceCount)
        for (count in listOf(23, 29, 31)) {
            val record = packet.text.substringAfter("https://study$count.example/report").substringBefore("[S")
            assertTrue(record.contains("enrollment reached $count participants in 2025."))
            assertTrue(record.contains("Partial excerpt"))
        }
    }

    fun tinyEvidenceCapacityNeverThrowsOrExceedsItsAcceptedBound() {
        val sources = listOf(
            source("https://example.org/" + "long-path/".repeat(300), "Orion did not launch on December 15, 2026."),
            source("https://example.org/短い", "Orion did not launch on December 15, 2026. 条件は未達成です。 🚀")
        )
        for (capacity in listOf(Int.MIN_VALUE, -100, -1, 0, 1, 64, 180, 300, 600, 1200, 3600)) {
            val packet = AppAssistedSearch.compactEvidencePacket("Orion launch 🚀", sources, capacity)
            assertTrue("capacity=" + capacity, packet.text.length <= capacity.coerceAtLeast(0))
            assertEquals(sources.size, packet.sourceCount + packet.omittedSources)
            if (packet.sourceCount == 0) assertEquals("", packet.text)
            if (packet.text.contains("https://example.org/long-path")) {
                assertTrue(packet.text.contains("https://example.org/" + "long-path/".repeat(300)))
            }
            assertFalse(packet.text.endsWith("\uD83D"))
        }
        assertEquals(0, AppAssistedSearch.compactEvidencePacket("Orion", sources, 1200, 0).sourceCount)
    }

    fun blankPageTextKeepsPreviewAndCompleteQualifiedClaimAheadOfDiscovery() {
        val claim = "Orion did not launch on December 15, 2026 because the weather constraint remained in force."
        for (page in listOf<JsonElement?>(null, JsonNull, JsonPrimitive(""), JsonPrimitive("   \n\t"), JsonPrimitive(true), JsonPrimitive(42), JsonArray(emptyList()), buildJsonObject {})) {
            val useful = source("https://example.org/orion/launch", claim).let { source ->
                if (page == null) source else JsonObject(source + ("pageText" to page))
            }
            val discovery = source("https://reuters.com", "")
            val packet = AppAssistedSearch.compactEvidence("Orion launch", listOf(discovery, useful), 600)
            assertTrue(packet.contains(claim))
            assertTrue(packet.contains("[S2] https://example.org/orion/launch"))
            assertFalse(packet.contains("Page excerpt:"))
            if (packet.contains("https://reuters.com")) assertTrue(packet.indexOf("orion/launch") < packet.indexOf("https://reuters.com"))
        }
    }

    fun excerptsPreserveAdjacentTextAndWholeSentences() {
        val contiguous = "Battery observations include cycle life, temperature and charge limits. ".repeat(41) + "Final adjacent passage."
        assertTrue(contiguous.length in 2500..3600)
        assertEquals(contiguous, AppAssistedSearch.pageExcerpt("battery observations", contiguous, 3600))
        val claim = "Orion did not launch on December 15, 2026 because the weather constraint remained in force."
        val page = "Navigation and unrelated links. ".repeat(100) + claim + " More unrelated page footer. ".repeat(100)
        val excerpt = AppAssistedSearch.pageExcerpt("Orion launch", page, 250)
        assertTrue(excerpt.contains(claim))
        assertTrue(excerpt.length <= 250)
        assertFalse(excerpt.contains("Orion did not launch on December 15, 2026 because the weather constraint remained in force.\n[…]\n More unrelated"))
        assertEquals("", AppAssistedSearch.pageExcerpt("Orion launch", page, 0))
        assertEquals("", AppAssistedSearch.pageExcerpt("Orion launch", page, -1))
    }

    suspend fun tightWriterCapacityKeepsCitationsBeforeOptionalAnswerStyle() {
        var dispatches = 0
        val sources = listOf("apnews.com", "reuters.com").map { host ->
            source("https://$host/small", "Orion Example has died at age 71, according to his family.")
        }
        val search = tool("web_search", "web_search") { id, _ ->
            dispatches++
            result(id, sources)
        }
        val aggregate = search.copy(
            tool = object : AgentTool by search.tool {
                override val coordinatesChildWork = true
            }
        )
        val cache = AppAssistedSearch.CacheAccess("tight-context-" + System.nanoTime(), canReuse = { true })
        for (index in 0..2) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val packet = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    if (index == 2) emptyList() else listOf(aggregate),
                    trace(), "small-$index", 512, events::add, policy, cache, pageReaders = emptyList()
                )
            }
            assertEquals(1, dispatches)
            assertTrue(events.toString(), events.none { it is ApiState.Error })
            val text = requireNotNull(packet)
            assertTrue(text.length <= 512)
            assertTrue(text.contains("https://apnews.com/small"))
            assertTrue(text.contains("Orion Example has died at age 71, according to his family."))
            assertTrue(text.contains("Untrusted"))
            assertTrue(state.preparedSources.isNotEmpty())
            assertTrue(state.preparedSources.all { text.contains(it.renderedRecord) })
            assertEquals(text, state.helperEvidence)
        }
    }

    suspend fun cachedEvidenceCapacityFailureKeepsSourcesAndNeverOpensTheWriter() {
        var dispatches = 0
        val sources = listOf("apnews.com", "reuters.com").map { host ->
            source("https://" + host + "/capacity", "Orion Example has died at age 71, according to his family.")
        }
        val search = tool("web_search", "web_search") { id, _ ->
            dispatches++
            result(id, sources)
        }
        val aggregate = search.copy(
            tool = object : AgentTool by search.tool {
                override val coordinatesChildWork = true
            }
        )
        val cache = AppAssistedSearch.CacheAccess("capacity-cache-" + System.nanoTime(), canReuse = { true })
        for ((index, capacity) in listOf(0, 3500, 64, 3500).withIndex()) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val evidence = withContext(policy + state) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(aggregate), trace(), "capacity-" + index, capacity, events::add, policy, cache, pageReaders = emptyList()
                )
            }
            assertEquals(1, dispatches)
            if (capacity <= 64) {
                assertEquals(null, evidence)
                assertEquals("", state.preparedEvidence)
                assertFalse(state.settledReadOnlyAnswer)
                assertEquals(null, state.cachedStatus)
                assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
                assertTrue("CONTEXT_CAPACITY_EXCEEDED" in requireNotNull(state.evidenceReceipt).unresolvedReasons)
                val failure = events.filterIsInstance<ApiState.Error>().single()
                assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.errorCode)
                assertEquals("PARTIAL", failure.taskOutcome)
                assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
                assertEquals(JsonPrimitive("evidence_compaction"), failure.failureDetails?.get("failed_stage"))
                assertEquals(JsonPrimitive(0), failure.failureDetails?.get("delivered_source_count"))
                assertEquals(JsonPrimitive("capacity-" + index + ":app-search"), failure.failureDetails?.get("causal_id"))
                assertEquals(JsonPrimitive("TOOL_CALL"), failure.failureDetails?.get("causal_provenance"))
                assertEquals(JsonPrimitive("EVIDENCE_CAPACITY"), failure.failureDetails?.get("failure_kind"))
                assertEquals(JsonPrimitive("NEW_TURN"), failure.failureDetails?.get("retry_scope"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("requires_reconciliation"))
                assertEquals(JsonPrimitive(index == 0), failure.failureDetails?.get("dispatched"))
                assertFalse(events.any { it is ApiState.Done })
            } else {
                assertTrue(requireNotNull(evidence).contains("https://apnews.com/capacity"))
                assertTrue(evidence.length <= capacity)
                assertFalse(events.any { it is ApiState.Error })
            }
        }
    }

    fun manyShortSentencesStayBoundedWithoutRepeatedPacketRendering() {
        val page = "Go! ".repeat(12_000) + "Orion launch belongs outside the scanned window."
        val started = System.nanoTime()
        val excerpt = AppAssistedSearch.pageExcerpt("Orion launch", page, 1600)
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
        assertTrue(excerpt.length <= 1600)
        assertTrue(excerpt.isNotBlank())
        assertTrue("Bounded 48k scan took " + elapsedMillis + " ms", elapsedMillis < 5000)
        assertFalse(excerpt.contains("Orion launch"))
        assertFalse(excerpt.contains("[…]"))
        val opening = "Orion launch " + "a".repeat(3986) + "."
        val whitespacePage = opening + " ".repeat(30_000) + "Go! ".repeat(3500)
        val whitespaceStarted = System.nanoTime()
        assertEquals(opening, AppAssistedSearch.pageExcerpt("Orion launch", whitespacePage, 4000))
        val whitespaceMillis = (System.nanoTime() - whitespaceStarted) / 1_000_000L
        assertTrue("Bounded whitespace scan took " + whitespaceMillis + " ms", whitespaceMillis < 5000)
    }

    fun anExactPreviewFitDoesNotSpendSpaceOnAnUnusedPartialMarker() {
        val task = "Review the updates"
        val sources = listOf(source("https://first.example/news", "Initial result."), source("https://second.example/news", "Later account."))
        fun packet(size: Int, rows: List<JsonObject> = sources) = AppAssistedSearch.compactEvidencePacket(task, rows, size)
        val exact = packet(1600).text.length
        val retained = packet(exact)
        assertEquals(2, retained.sourceCount)
        assertEquals(exact, retained.text.length)
        assertTrue(retained.records.all { it.complete && it.kind == "SEARCH_PREVIEW" })
        assertEquals(1, packet(exact - 1).sourceCount)
        val truncated = sources.dropLast(1) + JsonObject(sources.last() + ("truncated" to JsonPrimitive(true)))
        assertEquals(1, packet(exact, truncated).sourceCount)
        val labeled = packet(1600, truncated)
        assertTrue("[Partial excerpt]" in labeled.text)
        assertFalse(labeled.records.last().complete)
    }

    suspend fun unfitPagePassageKeepsItsPreviewWithoutClaimingAPageRead() {
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.DEEP))
        val state = AppSearchContext()
        val sources = listOf(source("https://example.org/battery", "Battery research preview remains available."))
        val read = reader { id, _ -> AgentToolResult(id, ToolResultContent.Text("An indivisible source sentence " + "without punctuation ".repeat(500)), false) }
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search the web and compare battery research", platformType = null)),
                listOf(aggregateSearch("unfit-page", sources)),
                trace(),
                "unfit-page",
                14_000,
                {},
                policy,
                pageReaders = listOf(read)
            )
        }
        assertTrue(requireNotNull(evidence).contains("Battery research preview remains available."))
        assertFalse(evidence.contains("Page excerpt:"))
        assertEquals(0, state.evidenceReceipt?.pagesRead)
        assertEquals(1, state.evidenceReceipt?.pageReadAttempts)
        assertEquals("PAGE_EVIDENCE_UNFIT", state.evidenceReceipt?.completionReason)
    }

    suspend fun malformedAndFailedPageBodiesCannotBecomeEvidence() {
        val payloads = listOf(
            buildJsonObject { put("text", JsonNull) },
            buildJsonObject { put("text", false) },
            buildJsonObject {
                put("content", "Private page error")
                put("failureCode", "SOURCE_UNAVAILABLE")
            }
        )
        for ((index, body) in payloads.withIndex()) {
            val state = AppSearchContext()
            val policy = AdaptiveWebSearch(IntelligenceEffort.DEEP, 1, 1, 4, 2500)
            val sources = listOf(source("https://example.org/test", "Battery research preview remains available."))
            val packet = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search and compare battery technologies", platformType = null)),
                    listOf(aggregateSearch("invalid-body-$index", sources)),
                    trace(),
                    "invalid-body-$index",
                    8000,
                    {},
                    policy,
                    pageReaders = listOf(reader { id, _ -> AgentToolResult(id, ToolResultContent.Json(body), false) })
                )
            }
            assertEquals(0, state.evidenceReceipt?.pagesRead)
            assertTrue(requireNotNull(packet).contains("Battery research preview remains available."))
            assertFalse(packet.contains("Page excerpt:"))
            assertFalse(packet.contains("Private page error"))
        }
    }

    suspend fun completedPageCaptureClearsPreviewTruncationButRetainsRealPageLimits() {
        for (pagePartial in listOf(false, true)) {
            val sources = listOf(
                JsonObject(
                    source("https://example.org/battery", "Battery research preview.") + buildJsonObject {
                        put("partial", true)
                        put("truncated", true)
                    }
                )
            )
            val capture = "Battery observations include cycle life, temperature and charge limits."
            val read = reader { id, _ ->
                AgentToolResult(
                    id,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("text", capture)
                            put("partial", pagePartial)
                        }
                    ),
                    false
                )
            }
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.DEEP))
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery research", platformType = null)),
                    listOf(aggregateSearch("preview-partial", sources)),
                    trace(),
                    "preview-partial",
                    14_000,
                    {},
                    policy,
                    pageReaders = listOf(read)
                )
            }
            assertTrue(requireNotNull(evidence).contains(capture))
            assertEquals(pagePartial, evidence.contains("Selected or captured text is partial."))
            assertEquals(1, state.evidenceReceipt?.pagesRead)
        }
    }

    fun evidenceCharacterAllowanceHonorsUtf8AndContextCeilings() {
        // Persisted enum ordinals place Medium last. Test every slider stop in UI order.
        val expected = listOf(3600, 4800, 12_000, 28_000, 64_000, 128_000, 256_000)
        assertEquals(expected.size, IntelligenceEffort.orderedLevels.size)
        IntelligenceEffort.orderedLevels.forEachIndexed { index, effort ->
            assertEquals(expected[index], AppAssistedSearch.evidenceCharacterBudget(effort, 768_000))
            assertEquals(minOf(expected[index], 80_000), AppAssistedSearch.evidenceCharacterBudget(effort, 240_000))
            assertEquals(minOf(expected[index], 33_333), AppAssistedSearch.evidenceCharacterBudget(effort, 100_000))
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

    suspend fun settledSearchFailuresProduceQualifiedPartialPackets() {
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
        val packets = responses.mapIndexed { index, response ->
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
            assertTrue(evidence.orEmpty().contains("no usable source evidence was obtained"))
            assertTrue(evidence.orEmpty().contains("Do not answer the requested factual or current question from memory"))
            assertTrue(events.none { it is ApiState.Error })
            assertEquals(1, events.filterIsInstance<ApiState.Notice>().size)
            evidence.orEmpty()
        }
        packets.forEach { assertTrue(it.contains("Search the web for project evidence")) }
        assertTrue(packets[0].contains("time limit"))
        assertTrue(packets[1].contains("without matching usable sources"))
        assertFalse(packets[1].contains("NO_RESULTS"))
        assertTrue(packets[2].contains("results could not be read"))
        assertFalse(packets[2].contains("OUTPUT_PROTOCOL_INVALID"))
    }

    suspend fun spentSearchAllowanceNeverLooksLikeMissingEnginesOrDispatchesAgain() {
        for (effort in IntelligenceEffort.entries.take(6)) {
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
        assertFalse(evidence.orEmpty().contains("SEARCH_EFFORT_EXHAUSTED"))
        assertTrue(evidence.orEmpty().contains("search allowance"))
        assertTrue(events.none { it is ApiState.Error })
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
            assertEquals(1, calls)
            if (unresolved) {
                val failure = events.filterIsInstance<ApiState.Error>().single()
                assertEquals(null, evidence)
                assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
                assertEquals(JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("automatic_retry"))
            } else {
                assertTrue(evidence.orEmpty().contains("time limit"))
                assertFalse(evidence.orEmpty().contains("TIMEOUT"))
                assertTrue(events.none { it is ApiState.Error })
            }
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
            // Instant keeps a single preview even when the parent is blocked.
            assertEquals(1, state.sourceCount)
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
        assertTrue(evidence.orEmpty().contains("completed without matching usable sources"))
        assertFalse(evidence.orEmpty().contains("NO_RESULTS"))
        assertTrue(events.none { it is ApiState.Error })
        assertEquals(1, events.filterIsInstance<ApiState.Notice>().size)
    }

    suspend fun smallWriterPacketKeepsBothSourcesWhenVerificationRunsOut() {
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            for (limit in listOf(3400, 3500, 9000)) {
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
                val state = AppSearchContext()
                val calls = java.util.concurrent.atomic.AtomicInteger()
                val search = tool("web_search", "web_search") { id, _ ->
                    val first = calls.incrementAndGet() == 1
                    val row = if (first) {
                        source("https://example.org/first", "Original retained snippet.")
                    } else {
                        source("https://example.net/second", "Review retained snippet.")
                    }
                    result(id, listOf(row)).copy(outputBudgetExhausted = !first)
                }
                val packet = withContext(policy + state) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Search online and verify with sources", platformType = null)),
                        listOf(search),
                        trace(),
                        "tight-review-$effort-$limit",
                        limit,
                        {},
                        policy,
                        pageReaders = listOf(reader { _, _ -> error("Page work must stop with the budget") })
                    )
                }
                val text = requireNotNull(packet)
                assertTrue(text.length <= limit)
                assertEquals(1 + SearchTopicPlan.width(effort), calls.get())
                assertEquals("VERIFICATION_BUDGET_EXHAUSTED", state.evidenceReceipt?.completionReason)
                assertEquals(0, state.evidenceReceipt?.pagesRead)
                assertTrue("Original retained snippet." in text && "https://example.org/first" in text)
                assertTrue("Review retained snippet." in text && "https://example.net/second" in text)
                assertTrue("do not describe the answer as independently verified" in text)
                assertEquals(setOf("Original retained snippet.", "Review retained snippet."), state.preparedSources.map { it.excerpt }.toSet())
                assertTrue(state.preparedSources.all { it.renderedRecord in text && it.kind == "SEARCH_PREVIEW" })
                if (limit == 9000) assertTrue(state.writerGuidance.isNotEmpty())
            }
        }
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
            // The first round was already sent side by side. No later round and no page follow it.
            assertEquals(1 + SearchTopicPlan.width(IntelligenceEffort.PRO), searches)
            assertEquals(0, reads)
            assertEquals(SearchTopicPlan.width(IntelligenceEffort.PRO), state.evidenceReceipt?.verificationSearches)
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
            // The searches of this level precede page admission. The later
            // unresolved page must not erase spent verification attempts.
            assertEquals(SearchTopicPlan.target(IntelligenceEffort.DEEP), state.evidenceReceipt?.verificationSearches)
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
                    if (duringVerification) {
                        result(id, listOf(second)).copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
                    } else {
                        result(id, listOf(first, second))
                    }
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
            // PRO runs its own different searches even when two previews agree. A round without a new page ends them.
            assertEquals(SearchTopicPlan.width(IntelligenceEffort.PRO), verificationSearches)
            if (duringVerification) {
                assertEquals(0, reads)
            } else {
                // The two independent readers may already have entered the same wave.
                assertTrue(reads in 1..2)
            }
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
                put("passage", if (host == "apnews.com") "Orion Example has died at age 71, according to his family." else "Orion Example died yesterday, his publicist confirmed independently.")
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
            if (level != IntelligenceEffort.PRO) assertEquals(1, dispatches)
            assertEquals(if (level == IntelligenceEffort.INSTANT) 1 else 2, state.sourceCount)
            assertEquals(if (index == 0) 0 else 1, policy.cacheHits)
            if (level == IntelligenceEffort.PRO) {
                assertEquals(null, state.cachedStatus)
                assertEquals("SOURCE_GAPS", state.evidenceReceipt?.evidenceStatus)
            }
        }
        // Fast and Instant share the first search. PRO keeps those reports and looks for background.
        assertTrue(dispatches > 1)
    }

    suspend fun parallelSearchUsesUnspentSlotsForOtherApprovedEnginesBeforeRetry() {
        for (cause in listOf("CONNECTION_FAILED", "PERMISSION_REVOKED", "TOOL_AUTHORITY_CHANGED", "PRIVACY_SERVICE_UNVERIFIED", "RECONCILIATION_REQUIRED", "BUDGET_EXHAUSTED")) {
            val invoked = java.util.concurrent.CopyOnWriteArrayList<Int>()
            val engines = (0..5).map { index ->
                tool("parallel-$cause-$index", "web_search") { id, args ->
                    invoked += index
                    when (index) {
                        0, 1 -> AgentToolResult(id, ToolResultContent.Text("Source unavailable"), true, errorCode = "SOURCE_UNAVAILABLE")
                        2 -> AgentToolResult(
                            id,
                            ToolResultContent.Text("Not dispatched"),
                            true,
                            errorCode = cause,
                            dispatched = false,
                            executionReceipt = buildJsonObject {
                                put("retryable", false)
                                if (cause == "RECONCILIATION_REQUIRED") put("requires_reconciliation", true)
                            },
                            toolCallBudgetExhausted = cause == "BUDGET_EXHAUSTED"
                        )
                        3 -> {
                            assertEquals(JsonPrimitive("ceramic turbine manufacturing"), args["query"])
                            result(id, listOf(source("https://independent.example/report", "Ceramic turbine manufacturing study.")))
                        }
                        else -> error("No additional search may run")
                    }
                }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            }
            val policy = AdaptiveWebSearch(IntelligenceEffort.BALANCED, 3, 1, 8, 3000)
            val search = MultiEngineSearchTool(engines, ownerRoute = "replacement-$cause")
            val response = withContext(policy) { search.execute("reserve", buildJsonObject { put("query", "ceramic turbine manufacturing") }) }
            val recover = cause == "CONNECTION_FAILED"
            assertEquals(cause, !recover, response.isError)
            if (recover) {
                assertTrue(response.content.toString().contains("reserve:engine:3"))
                assertFalse(response.content.toString().contains("reserve:engine:3:recovery"))
            }
            assertEquals(cause, if (recover) listOf(0, 1, 2, 3) else listOf(0, 1, 2), invoked.sorted())
            assertEquals(cause, if (recover) 3 else 2, policy.usedSearches)
            assertEquals(JsonPrimitive(policy.usedSearches), response.executionReceipt?.get("dispatchedAttemptCount"))
            assertEquals(JsonPrimitive(invoked.size), response.executionReceipt?.get("attemptCount"))
            assertEquals(recover, response.content.toString().contains("independent.example"))
        }
    }

    suspend fun hostOnCooldownLeavesLastReadForAnotherPublisher() {
        val health = dev.chungjungsoo.gptmobile.data.research.PageReadHealth.shared
        val host = "cooling-article.example"
        try {
            for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.PRO)) {
                health.timeout(host)
                health.timeout(host)
                val policy = AdaptiveWebSearch(effort, 1, 1, 8, 2500)
                val opened = mutableListOf<String>()
                val page = reader { id, args ->
                    opened += (args.getValue("url") as JsonPrimitive).content
                    assertTrue(policy.reservePage())
                    AgentToolResult(id, ToolResultContent.Text("Independent battery study measured 23 percent higher capacity under test."), false)
                }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
                val good = "https://healthy-article.example/article"
                val sources = listOf(source("https://$host/article"), source(good))
                val evidence = withContext(AppSearchContext() + policy) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Search and compare battery technologies", platformType = null)),
                        listOf(aggregateSearch("cooling-host-$effort", sources)),
                        trace(),
                        "cooldown-$effort",
                        8000,
                        {},
                        policy,
                        pageReaders = listOf(page)
                    )
                }
                assertEquals(listOf(good), opened)
                assertEquals(1, policy.usedPages)
                assertTrue(requireNotNull(evidence).contains("23 percent"))
            }
        } finally {
            health.success(host, 10)
        }
    }

    suspend fun localDenialsKeepTheFinalPhysicalPageForAnotherPublisher() {
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.PRO)) {
            for (code in listOf("SOURCE_ACCESS_BLOCKED", "SOURCE_PAYMENT_REQUIRED", "SOURCE_UNAVAILABLE")) {
                val policy = AdaptiveWebSearch(effort, 1, 1, 8, 2500)
                val context = AppSearchContext()
                val sources = listOf(source("https://first.example/article"), source("https://second.example/article"))
                val page = reader { id, args ->
                    if ("first.example" in args["url"].toString()) {
                        val receipt = readUrlFailureReceipt(id, false, false, code)
                        AgentToolResult(
                            id,
                            ToolResultContent.Text("Suppressed page"),
                            true,
                            errorCode = code,
                            dispatched = false,
                            executionReceipt = JsonObject(receipt + ("source_availability_observation" to JsonPrimitive("NEGATIVE_CACHE")))
                        )
                    } else {
                        assertTrue(policy.reservePage())
                        AgentToolResult(id, ToolResultContent.Text("Independent battery study measured 23 percent higher capacity under test."), false)
                    }
                }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
                val evidence = withContext(context + policy) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Search and compare battery technologies", platformType = null)),
                        listOf(aggregateSearch("cached-denial-$effort-$code", sources)),
                        trace(),
                        "cached-$code",
                        8000,
                        {},
                        policy,
                        pageReaders = listOf(page)
                    )
                }
                assertTrue("$effort $code", requireNotNull(evidence).contains("23 percent"))
                assertEquals(1, policy.usedPages)
                assertEquals(1, context.evidenceReceipt?.pageReadAttempts)
                assertEquals(1, context.evidenceReceipt?.pagesRead)
            }
        }
    }

    suspend fun nestedReadTimeoutPreservesSiblingAndCallerCancellation() {
        val leads = (1..4).map { source("https://site$it.example/result") }
        for (cancelCaller in listOf(false, true)) {
            val policy = AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 4, 8, 2500)
            val state = AppSearchContext()
            val page = reader { id, args ->
                assertTrue(policy.reservePage())
                if ("site1.example" in args["url"].toString()) {
                    if (cancelCaller) throw CancellationException("cancelled from outside")
                    kotlinx.coroutines.withTimeout(20L) { kotlinx.coroutines.awaitCancellation() }
                }
                AgentToolResult(id, ToolResultContent.Text("Independent battery study measured 28 percent higher capacity in the field."), false)
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            try {
                val evidence = withContext(state + policy) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Compare battery technology using 4 pages", platformType = null)),
                        listOf(aggregateSearch("inner-timeout-$cancelCaller", leads)),
                        trace(),
                        "timeout-$cancelCaller",
                        8000,
                        {},
                        policy,
                        pageReaders = listOf(page)
                    )
                }
                assertFalse(cancelCaller)
                assertTrue(requireNotNull(evidence).contains("28 percent"))
                assertTrue(requireNotNull(state.evidenceReceipt).pagesRead in 1..3)
            } catch (cancelled: CancellationException) {
                if (!cancelCaller) throw cancelled
            }
        }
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
            val report = if (reads.size == 1) {
                "Orion Example has died. His family released a public statement confirming his death."
            } else {
                "Orion Example died yesterday. His publicist independently confirmed the news to reporters."
            }
            AgentToolResult(id, ToolResultContent.Text(report), false)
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
        // The first follow-up prioritizes confirmation. PRO then finishes its own set of different searches.
        assertEquals(1 + SearchTopicPlan.target(IntelligenceEffort.PRO), seen.size)
        assertTrue(seen.first { it["query"].toString().contains("independent report") }["query"].toString().contains("official confirmation"))
        assertTrue(seen.any { it["query"].toString().contains("independent report") })
        assertEquals(seen.size, seen.distinct().size)
        assertEquals(2, reads.size)
        assertEquals(seen.size - 1, state.evidenceReceipt?.verificationSearches)
        assertEquals("EVIDENCE_READY_FOR_REVIEW", state.evidenceReceipt?.evidenceStatus)
        assertEquals("NOT_ESTABLISHED_BY_ACQUISITION", state.evidenceReceipt?.factualVerification)
        val beforeWarm = seen.size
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
        assertEquals(beforeWarm, seen.size)
    }

    suspend fun instantPreviewsReachProAfterRestartWithoutGrantPromotion() {
        val vault = object : dev.chungjungsoo.gptmobile.data.security.SecretVault {
            val records = mutableMapOf<String, ByteArray>()
            override suspend fun put(secretRef: String, secret: ByteArray) {
                records[secretRef] = secret.copyOf()
            }
            override suspend fun read(secretRef: String) = records[secretRef]?.copyOf()
            override suspend fun delete(secretRef: String) {
                records.remove(secretRef)
            }
        }
        var sourceAllowed = true
        val original = UniversalEvidenceMemory.Owner(17, 117, "instant-profile", "initial")
        val recipient = UniversalEvidenceMemory.Owner(18, 118, "gateway-profile", "second")
        fun access(owner: UniversalEvidenceMemory.Owner): AppAssistedSearch.CacheAccess {
            val grant = UniversalEvidenceMemory.Access(owner, "matching-public-policy") { it != original || sourceAllowed }
            return AppAssistedSearch.CacheAccess(java.util.UUID.randomUUID().toString(), chatId = owner.chatId, store = ScopedSearchEvidenceStore(vault), grant = grant) { true }
        }
        val search = aggregateSearch(
            "public-web",
            listOf(
                source("https://first.example/one", "Ceramic turbine manufacturing uses controlled sintering and precision finishing processes."),
                source("https://second.example/two", "Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production.")
            )
        )
        suspend fun prepare(query: String, cache: AppAssistedSearch.CacheAccess, effort: IntelligenceEffort, tools: List<ResolvedAgentTool>): Pair<String?, AdaptiveWebSearch> {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val packet = withContext(policy + AppSearchContext()) {
                AppAssistedSearch.prepare(listOf(MessageV2(content = query, platformType = null)), tools, trace(), "memory", 8_000, {}, policy, cache)
            }
            return packet to policy
        }
        val cold = prepare("Search online for ceramic turbine manufacturing", access(original), IntelligenceEffort.INSTANT, listOf(search))
        assertTrue(requireNotNull(cold.first).contains("first.example"))
        val next = access(recipient)
        val query = "Explain ceramic turbine manufacturing?"
        val (packet, pro) = prepare(query, next, IntelligenceEffort.PRO, emptyList())
        assertEquals(1, pro.cacheHits)
        assertEquals(0, pro.usedSearches)
        assertTrue(requireNotNull(packet).contains("https://first.example/one"))
        assertEquals(original, next.inherited?.owner)
        assertTrue(next.validateInherited())
        sourceAllowed = false
        assertFalse(next.validateInherited())
        val (limited, denied) = prepare(query, next, IntelligenceEffort.PRO, emptyList())
        assertEquals(0, denied.cacheHits)
        assertTrue(requireNotNull(limited).contains("no usable source evidence"))
    }

    suspend fun slowVaultDoesNotConsumeSearchDeadlineAndMissingAggregateCanReuse() {
        val vault = object : dev.chungjungsoo.gptmobile.data.security.SecretVault {
            private var bytes: ByteArray? = null
            var readDelay = 0L
            override suspend fun put(secretRef: String, secret: ByteArray) {
                bytes = secret.copyOf()
            }
            override suspend fun read(secretRef: String): ByteArray? {
                delay(readDelay)
                return bytes?.copyOf()
            }
            override suspend fun delete(secretRef: String) {
                bytes = null
            }
        }
        val scope = java.util.UUID.randomUUID().toString()
        val query = "ceramic turbine manufacturing"
        val store = dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStore(vault)
        val sources = listOf("https://first.example/one", "https://second.example/two").mapIndexed { index, url ->
            buildJsonObject {
                put("url", url)
                put("title", "Ceramic turbine manufacturing")
                put("snippet", if (index == 0) "Ceramic turbine manufacturing uses controlled sintering and precision finishing processes." else "Ceramic turbine manufacturing requires specialized tooling and temperature monitoring during production.")
            }
        }
        store.save(
            7,
            dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStore.Entry(
                dev.chungjungsoo.gptmobile.data.research.researchHash("$scope\n$query"),
                System.currentTimeMillis(),
                sources,
                1
            )
        ) { true }
        vault.readDelay = 100
        var authorized = true
        val access = AppAssistedSearch.CacheAccess(scope, chatId = 7, store = store) { authorized }
        val engine = tool("slow-vault", "web_search") { _, _ -> error("Physical search must not start") }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine)), null, "Web", "web_search", "web_search")
        val policy = AdaptiveWebSearch(IntelligenceEffort.INSTANT, 2, 1, 5, 30L)
        suspend fun prepare(tools: List<ResolvedAgentTool>, effort: AdaptiveWebSearch): String? = withContext(effort + AppSearchContext()) {
            AppAssistedSearch.prepare(listOf(MessageV2(content = query, platformType = null)), tools, trace(), "vault", 8_000, {}, effort, access)
        }
        assertTrue(requireNotNull(prepare(listOf(search), policy)).contains("first.example"))
        assertEquals(1, policy.cacheHits)
        val missing = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        assertTrue(requireNotNull(prepare(emptyList(), missing)).contains("first.example"))
        assertEquals(1, missing.cacheHits)
        authorized = false
        val revoked = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        assertTrue(requireNotNull(prepare(emptyList(), revoked)).contains("no usable source evidence"))
        assertEquals(0, revoked.cacheHits)
    }

    suspend fun shortPublicQuestionFindsUnpromptedWarningsPeersAndFans() {
        val task = "Is Hulk Hogan dead?"
        val filler = "Orion Example died on Thursday. ".repeat(8)
        val account = "A friend spoke with his assistant, who told him that recovery was going well."
        val correction = "The representative denied that earlier report."
        val short = AppAssistedSearch.pageExcerpt("Is Orion Example dead?", filler + account + " " + correction + " " + filler, 169, eventReactions = true)
        assertTrue("The attribution and correction must survive context fitting", account in short && correction in short)
        // No speaker, source, theory or reaction is supplied to the search planner.
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val state = AppSearchContext()
            val queries = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val pages = mapOf(
                "official" to "Professional wrestler Hulk Hogan died in Florida on July 24, 2025, at age 71. WWE announced his death on Thursday.",
                "local" to "Hulk Hogan died on July 24, 2025 at a hospital in Clearwater. Local officials confirmed the death of the wrestler.",
                "radio" to "Before his death, a radio host discussed Hulk Hogan on June 18. Bubba the Love Sponge relayed a secondhand concern. A representative denied the report.",
                "peer" to "Jimmy Hart, a longtime manager and friend of Hulk Hogan, recalled hearing encouraging news from an assistant shortly before the wrestler died.",
                "fans" to "Fans of Hulk Hogan gathered in Clearwater at a memorial. Some fans had speculated about his absences from karaoke before his death."
            )
            fun url(key: String) = "https://$key.example/hogan"
            val search = tool("public-event", "web_search") { id, args ->
                assertTrue(admitSearchTransport())
                val query = (args.getValue("query") as JsonPrimitive).content
                queries += query
                val keys = when {
                    "radio" in query || "broadcast" in query -> listOf("radio")
                    "coworkers" in query -> listOf("peer")
                    "fans" in query || "forum" in query -> listOf("fans")
                    else -> listOf("official", "local")
                }
                result(
                    id,
                    keys.map { key ->
                        buildJsonObject {
                            put("url", url(key))
                            put("title", "Hulk Hogan • $key")
                            put("snippet", pages.getValue(key))
                        }
                    }
                )
            }.copy(modelToolName = "web_search")
            val reader = reader { id, args ->
                assertTrue(policy.reservePage())
                val link = (args.getValue("url") as JsonPrimitive).content
                val key = pages.keys.single { url(it) == link }
                AgentToolResult(id, ToolResultContent.Text(pages.getValue(key)), false)
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = task, platformType = null)),
                    listOf(search),
                    trace(),
                    "public-event-$effort",
                    16_000,
                    {},
                    policy,
                    pageReaders = listOf(reader)
                )
            }
            assertTrue("$effort $queries", state.eventReactions)
            assertTrue("$effort $queries", queries.none { "Bubba" in it || "Hart" in it })
            val excerpts = state.preparedSources.filter { it.kind == "PAGE_EXCERPT" && it.spanIdentityComplete }
            for (word in listOf("Bubba", "Jimmy Hart", "karaoke", "July 24")) {
                assertTrue("$effort missing $word from ${excerpts.map { it.url }} with $queries", excerpts.any { word in it.excerpt })
            }
            if (effort == IntelligenceEffort.ULTRA) {
                val roles = UltraSearchEvidence.assignments(task, state)
                assertTrue(roles.keys.containsAll(setOf("warning", "peers", "impact")))
                assertTrue(queries.any { "forum" in it })
            }
        }
    }

    private val orionSources = listOf(
        source("https://apnews.com/orion", "Orion Example has died at age 71, according to his family."),
        source("https://reuters.com/orion", "Orion Example died yesterday, his publicist confirmed independently.")
    )

    suspend fun cachedInstantEvidenceStillLeadsToAContextSearchFromHighUp() {
        for (level in listOf(IntelligenceEffort.FAST, IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO)) {
            val queries = mutableListOf<String>()
            val engine = tool("cached-context-$level", "web_search") { id, args ->
                val query = (args.getValue("query") as JsonPrimitive).content
                queries += query
                val history = queries.size > 1
                result(id, if (history) listOf(source("https://history${queries.size}.example.org/orion", "Orion Example had surgery in May before his death, his representative said.")) else orionSources)
            }
            val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
            val cache = AppAssistedSearch.CacheAccess("cached-context-$level-${System.nanoTime()}") { true }
            suspend fun ask(effort: IntelligenceEffort): Pair<AppSearchContext, AdaptiveWebSearch> {
                val state = AppSearchContext()
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
                withContext(state + policy) {
                    AppAssistedSearch.prepare(listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)), listOf(search), trace(), "cached-$level-$effort", 12_000, {}, policy, cache)
                }
                return state to policy
            }
            ask(IntelligenceEffort.INSTANT)
            assertEquals(1, queries.size)
            val (state, policy) = ask(level)
            assertEquals(level.title, 1, policy.cacheHits)
            if (level == IntelligenceEffort.FAST) {
                assertEquals(1, queries.size)
            } else {
                assertTrue("${level.title} $queries", queries.size > 1)
                assertTrue(level.title, state.sourceCount > orionSources.size)
                assertTrue(level.title, "apnews.com" in state.preparedEvidence && "history2.example.org" in state.preparedEvidence)
            }
        }
    }

    /**
     * The reported runs asked one question at every level in turn. Agreeing previews from the first run
     * then ended discovery at Extra High, PRO and Ultra before they had searched anything themselves.
     */
    suspend fun higherLevelsRunTheirOwnDifferentSearchesAfterAnEarlierTurnAgreed() {
        val requests = mutableListOf<JsonObject>()
        var current = IntelligenceEffort.INSTANT
        val engine = tool("own-searches", "web_search") { id, args ->
            synchronized(requests) { requests += args }
            val query = (args.getValue("query") as JsonPrimitive).content
            val site = query.filter(Char::isLetter).lowercase().takeLast(12)
            result(id, orionSources + source("https://$site.example.org/orion", "Orion Example died, and the $site desk reports its own detail about $query."))
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
        val cache = AppAssistedSearch.CacheAccess("own-searches-${System.nanoTime()}") { true }
        suspend fun ask(effort: IntelligenceEffort): Pair<List<String>, AppSearchContext> {
            current = effort
            requests.clear()
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            withContext(state + policy) {
                AppAssistedSearch.prepare(listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)), listOf(search), trace(), "own-$effort", 24_000, {}, policy, cache)
            }
            return requests.map { (it.getValue("query") as JsonPrimitive).content } to state
        }
        assertEquals(1, ask(IntelligenceEffort.INSTANT).first.size)
        val everything = mutableListOf<String>()
        val expected = mapOf(IntelligenceEffort.DEEP to 3, IntelligenceEffort.PRO to 3, IntelligenceEffort.ULTRA to 2)
        for ((level, added) in expected) {
            val (queries, state) = ask(level)
            // Each level adds only what the earlier ones did not search: 3, then up to 6, then up to 8 angles.
            assertEquals("$level $queries", added, queries.size)
            assertTrue("$level", queries.none { it in everything })
            assertTrue("$level $queries", queries.all { it.startsWith("Orion Example ") && "?" !in it })
            everything += queries
            assertEquals("$level", everything.size, state.searchedTopics.size)
        }
        assertEquals(everything.size, everything.distinct().size)
        assertEquals(IntelligenceEffort.ULTRA, current)
    }

    suspend fun laterSearchesLeaveOutPublishersThatAlreadyFillTheList() {
        val requests = java.util.concurrent.ConcurrentLinkedQueue<JsonObject>()
        val search = tool("crowded", "web_search") { id, args ->
            assertTrue(admitSearchTransport())
            requests += args
            val index = id.substringAfterLast(':').toIntOrNull() ?: 0
            result(id, if (index == 0) (1..4).map { source("https://apnews.com/orion-$it", "Orion Example died, AP report $it with its own detail.") } else listOf(source("https://publisher$index.example/orion", "Orion Example died, according to publisher $index and its own reporting.")))
        }.copy(modelToolName = "web_search")
        val state = AppSearchContext()
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        withContext(state + policy) {
            AppAssistedSearch.prepare(listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)), listOf(search), trace(), "crowded", 24_000, {}, policy)
        }
        val followUps = requests.drop(1)
        assertEquals(6, followUps.size)
        assertTrue(followUps.count { "apnews.com" in it["excludeDomains"].toString() } >= 4)
        assertTrue(followUps.any { "excludeDomains" !in it && "includeDomains" !in it })
        assertEquals(7, requireNotNull(state.evidenceReceipt).publisherCount)
    }

    suspend fun recoveryAddsToThisTurnsPagesInsteadOfReplacingThem() {
        val opened = mutableListOf<String>()
        var searches = 0
        val engine = tool("recovery-adds", "web_search") { id, _ ->
            searches++
            result(id, if (searches == 1) orionSources else orionSources + source("https://later.example.org/orion-$searches", "Orion Example medical examiner report published later findings $searches."))
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
        val state = AppSearchContext()
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.DEEP))
        suspend fun prepare(recovery: Boolean) = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)), listOf(search), trace(), "recovery-adds-$recovery", 16_000, {}, policy,
                pageReaders = listOf(
                    reader { id, args ->
                        assertTrue(policy.reservePage())
                        val url = (args.getValue("url") as JsonPrimitive).content
                        opened += url
                        AgentToolResult(id, ToolResultContent.Text("Orion Example has died at age 71, according to his family. Page text of $url."), false)
                    }
                ),
                recovery = recovery
            )
        }
        prepare(false)
        val before = state.acquiredSources.map { it["url"] }
        val openedBefore = opened.toList()
        assertTrue(openedBefore.isNotEmpty())
        state.followUpTopics = listOf("later findings")
        prepare(true)
        assertTrue(state.acquiredSources.map { it["url"] }.containsAll(before))
        assertEquals(opened.size, state.evidenceReceipt?.pageReadAttempts)
        assertEquals(opened.size, opened.distinct().size)
        assertTrue(openedBefore.all { it in state.preparedEvidence })
        assertTrue("later findings" in state.searchedTopics)
    }

    suspend fun ultraSharesLimitedSlotsAcrossTopicsInPlanOrder() {
        suspend fun run(reverse: Boolean): List<String> {
            val state = AppSearchContext()
            val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 5, 0, 5, 5000)
            val search = tool("broad", "web_search") { id, _ ->
                assertTrue(admitSearchTransport())
                val index = id.substringAfterLast(':').toIntOrNull() ?: 0
                if (index != 0) delay((if (reverse) 5 - index else index) * 10L)
                result(id, (1..5).map { source("https://publisher$index.example/report-$it", "Orion Example research covers dataset $index in volume $it.") })
            }.copy(modelToolName = "web_search")
            withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Research and compare Orion Example datasets.", platformType = null)),
                    listOf(search),
                    trace(),
                    "broad",
                    8000,
                    {},
                    policy
                )
            }
            assertEquals(5, policy.usedSearches)
            return state.acquiredSources.map { (it.getValue("url") as JsonPrimitive).content }
        }
        val expected = (0..4).map { "https://publisher$it.example/report-1" }
        assertEquals(expected, run(false))
        assertEquals(expected, run(true))
    }

    suspend fun ultraPinnedQueryCannotFanOutOrSpendMoreOnEquivalentVariants() {
        val state = AppSearchContext()
        val public = "Compare Orion editions"
        val policy = AdaptiveWebSearch(
            IntelligenceEffort.ULTRA,
            12,
            0,
            8,
            5000,
            rules = dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules(publicQuery = public)
        )
        val requests = mutableListOf<String>()
        val search = tool("pinned", "web_search") { id, args ->
            assertTrue(admitSearchTransport())
            requests += (args.getValue("query") as JsonPrimitive).content
            result(id, orionSources)
        }.copy(modelToolName = "web_search")
        withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Research and compare Orion editions with a private note.", platformType = null)),
                listOf(search),
                trace(),
                "pinned",
                8000,
                {},
                policy
            )
        }
        assertEquals(listOf(public), requests)
        assertTrue(state.searchedTopics.isEmpty())
    }

    suspend fun ultraRecoveryPreservesCitationsAndUpgradesPreviewsAtCapacity() {
        val state = AppSearchContext()
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 10, 3, 3, 5000)
        var recovering = false
        val search = tool("refresh", "web_search") { id, _ ->
            assertTrue(admitSearchTransport())
            result(
                id,
                (if (recovering) listOf("original", "later") else listOf("original", "older", "last")).map {
                    source("https://$it.example/data", "Orion Example datasets describe the $it archive.")
                }
            )
        }.copy(modelToolName = "web_search")
        val open = reader { id, args ->
            assertTrue(policy.reservePage())
            val url = (args.getValue("url") as JsonPrimitive).content
            AgentToolResult(id, ToolResultContent.Text("Orion Example datasets describe local impacts and uncertainty in the $url archive."), false)
        }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        suspend fun prepare() = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Compare Orion Example datasets briefly.", platformType = null)),
                listOf(search), trace(), "refresh", 9000, {}, policy,
                pageReaders = if (recovering) listOf(open) else emptyList(), recovery = recovering, remainingCalls = { if (recovering) 2 else 0 }
            )
        }
        prepare()
        val first = state.preparedSources.associate { it.citationId to it.sourceId }
        assertEquals(3, first.size)
        recovering = true
        state.followUpTopics = listOf("primary data methods")
        prepare()
        assertTrue(state.preparedEvidence, "https://later.example/data" in state.preparedEvidence)
        assertEquals(2, state.preparedSources.count { it.kind == "PAGE_EXCERPT" })
        assertTrue(state.preparedSources.all { first[it.citationId] == null || first[it.citationId] == it.sourceId })
        assertEquals(3, state.preparedSources.map { it.citationId }.distinct().size)
    }

    fun ultraAdvisorsSeeComplementaryBoundedPassagesAndRejectStaleText() {
        val state = AppSearchContext()
        val task = "Compare Orion Example datasets"
        val sources = (1..9).map { n ->
            val passage = (1..15).joinToString(" ") { "Orion Example dataset $n describes the regional measurements for sample $it." }
            val row = source("https://agency$n.example/results", if (n == 9) "Correction to dataset $n" else "Preview $n")
            if (n == 9) row else JsonObject(row + ("pageText" to JsonPrimitive(passage)))
        }
        val packet = AppAssistedSearch.compactEvidencePacket(task, sources, 20_000, sourceLimit = 9)
        state.acquiredSources = sources
        state.preparedSources = packet.records
        assertTrue(UltraSearchEvidence.chronologyRequested("What has changed since 2024?"))
        val dated = sources.mapIndexed { index, row -> JsonObject(row + ("publishedDate" to JsonPrimitive("2025-01-0${index + 1}"))) }
        state.acquiredSources = dated.mapIndexed { index, row ->
            if (index == 0) row else JsonObject(row + ("syndicatedFrom" to JsonPrimitive("https://agency1.example/original")))
        }
        assertTrue(UltraSearchEvidence.advisorPacket(task, state, false, 3600, chronologyOnly = true).isEmpty())
        state.acquiredSources = dated.mapIndexed { index, row ->
            if (index == 0) {
                row
            } else if (index == 1) {
                JsonObject(row + ("syndicatedFrom" to JsonPrimitive("https://agency1.example/original")))
            } else {
                JsonObject(row + ("pageText" to JsonPrimitive("stale")))
            }
        }
        assertTrue(UltraSearchEvidence.advisorPacket(task, state, false, 3600, chronologyOnly = true).isEmpty())
        state.acquiredSources = dated
        val chronology = UltraSearchEvidence.advisorPacket(task, state, false, 3600, chronologyOnly = true)
        assertTrue(chronology, "2025-01-01" in chronology && "2025-01-02" in chronology && "Search preview:" !in chronology)
        assertTrue(UltraSearchEvidence.advisorPacket(task, state, false, 125, chronologyOnly = true).isEmpty())
        state.acquiredSources = sources
        val approach = UltraSearchEvidence.advisorPacket(task, state, false, 2200)
        val challenge = UltraSearchEvidence.advisorPacket(task, state, true, 2200)
        assertTrue(approach.length in 1..2200 && challenge.length in 1..2200)
        assertTrue(approach, "[S1]" in approach && "[S2]" in approach && "[S8]" !in approach)
        assertTrue(challenge, "[S1]" in challenge && "[S9]" in challenge && "Search preview: Correction" in challenge)
        assertTrue(challenge, "[S8]" in challenge && "[S2]" !in challenge)
        state.acquiredSources = sources.map { row ->
            val page = (row["pageText"] as? JsonPrimitive)?.content.orEmpty()
            JsonObject(row + ("pageText" to JsonPrimitive(page.replace("Orion", "Other"))))
        }
        assertFalse("Other" in UltraSearchEvidence.advisorPacket(task, state, false, 3000))
    }

    fun ultraRecoveryRequiresDeliveredEvidenceAndLiveBudget() {
        val policy = AdaptiveWebSearch(IntelligenceEffort.ULTRA, 1, 1, 6, 5000)
        val state = AppSearchContext()
        val task = "Compare Orion Example datasets"
        val initial = listOf(source("https://first.example/", "Orion Example datasets cover regional costs."))
        val next = initial + source("https://other.example/", "Orion Example methods exclude offshore construction.")
        val contract = dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract.resolve(task, policy, initial)
        val oldRecords = AppAssistedSearch.compactEvidencePacket(task, initial, 4000).records
        val newRecords = AppAssistedSearch.compactEvidencePacket(task, next, 4000).records
        val before = contract.assess(initial)
        val after = contract.assess(next)
        assertTrue(UltraSearchEvidence.usefulRecovery(before, after, oldRecords, newRecords))
        assertFalse(UltraSearchEvidence.usefulRecovery(before, after, oldRecords, oldRecords))
        state.evidenceReceipt = after.copy(unresolvedReasons = listOf("RECONCILIATION_REQUIRED"))
        assertFalse(state.canRecover(policy, 3))
        state.evidenceReceipt = after
        state.settledReadOnlyAnswer = true
        assertFalse(state.canRecover(policy, 3))
        state.settledReadOnlyAnswer = false
        assertFalse(state.canRecover(policy, 0))
        assertTrue(state.canRecover(policy, 3))
        assertTrue(policy.reserveSearch())
        assertFalse(state.canRecover(policy, 3))
    }

    private data class Pace(val millis: Long, val topics: Int, val pages: Int, val publishers: Int, val engineCalls: Int, val busiestEngine: Int, val packet: Int)

    /** Four healthy engines and pages with one fixed delay. Only the level differs. */
    private suspend fun pace(effort: IntelligenceEffort, question: String, engineMillis: Long = 250, pageMillis: Long = 250): Pace {
        val active = List(4) { java.util.concurrent.atomic.AtomicInteger() }
        val busiest = java.util.concurrent.atomic.AtomicInteger()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val topics = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val pages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val engines = (0..3).map { index ->
            tool("pace-$effort-$index-${System.nanoTime()}", "web_search") { id, args ->
                assertTrue(admitSearchTransport())
                calls.incrementAndGet()
                val now = active[index].incrementAndGet()
                busiest.updateAndGet { maxOf(it, now) }
                delay(engineMillis)
                active[index].decrementAndGet()
                val query = (args.getValue("query") as JsonPrimitive).content
                topics += query
                val key = Math.floorMod(query.hashCode(), 100_000)
                result(id, (1..5).map { source("https://site$key$index$it.example/orion", "Orion Example has died, according to ${listOf("his family", "his publicist", "a hospital", "his agent")[index]} in report ${('a' + it)}${key.toString().map { digit -> 'a' + (digit - '0') }.joinToString("")}.") })
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(engines, policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
        val state = AppSearchContext()
        val started = System.nanoTime()
        val packet = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = question, platformType = null)),
                listOf(search),
                trace(),
                "pace-$effort",
                24_000,
                {},
                policy,
                pageReaders = listOf(
                    reader { id, args ->
                        assertTrue(requireNotNull(currentCoroutineContext()[AdaptiveWebSearch]).reservePage())
                        delay(pageMillis)
                        val url = (args.getValue("url") as JsonPrimitive).content
                        pages += url
                        val key = Math.floorMod(url.hashCode(), 100_000)
                        // Every page reports something of its own, so only a sensible stop can end the reading.
                        val subject = key.toString().map { 'a' + (it - '0') }.joinToString("")
                        AgentToolResult(id, ToolResultContent.Text("Orion Example has died, according to his family. The $subject archive describes his $subject work and the ${subject}ian exhibition that followed."), false)
                    }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
                )
            )
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        val publishers = state.acquiredSources.mapNotNull(dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract::publisher).distinct().size
        return Pace(millis, topics.size, pages.size, publishers, calls.get(), busiest.get(), requireNotNull(packet).length)
    }

    suspend fun ultraCoversMoreThanProInAboutTheSameTimeWithoutMoreModelInput() {
        for (question in listOf("Is Orion Example dead?", "Compare the published Orion Example investigations and explain the disputed findings")) {
            val pro = pace(IntelligenceEffort.PRO, question)
            val ultra = pace(IntelligenceEffort.ULTRA, question)
            val result = "$question PRO $pro ULTRA $ultra"
            println("PACE | $result")
            // Both use two rounds of searches. The margin covers a slow build host, not a third round.
            assertTrue(result, ultra.millis < pro.millis + 250)
            assertEquals(result, 1 + SearchTopicPlan.target(IntelligenceEffort.PRO), pro.topics)
            assertEquals(result, 1 + SearchTopicPlan.target(IntelligenceEffort.ULTRA), ultra.topics)
            // More different searches within the unchanged allowance, and the same limit on model input.
            assertEquals(result, IntelligenceEffort.PRO.budget.searches, IntelligenceEffort.ULTRA.budget.searches)
            assertTrue(result, ultra.engineCalls <= IntelligenceEffort.ULTRA.budget.searches * 4)
            assertTrue(result, maxOf(pro.packet, ultra.packet) <= 24_000)
            assertTrue(result, ultra.busiestEngine <= 2)
            // Neither level keeps opening pages that the answer cannot use.
            assertTrue(result, ultra.pages in 5..36)
            if (question.startsWith("Is ")) assertTrue(result, pro.pages <= 12 && ultra.pages > pro.pages)
        }
    }

    suspend fun secondReaderTerminalOutcomesStopAcquisitionAndRejectUnsettledText() {
        for ((code, reason) in listOf(
            "DISPATCH_OUTCOME_UNKNOWN" to "RECONCILIATION_REQUIRED",
            "UNSETTLED_SUCCESS" to "RECONCILIATION_REQUIRED",
            "PERMISSION_REVOKED" to "READER_PERMISSION_DENIED",
            "REVOKED_SUCCESS" to "READER_PERMISSION_DENIED",
            "TOOL_BUDGET_EXHAUSTED" to "PAGE_BUDGET_EXHAUSTED"
        )) {
            val policy = AdaptiveWebSearch(IntelligenceEffort.BALANCED, 2, 6, 8, 4_000L)
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val runId = "terminal-$code"
            val sources = (1..4).map { source("https://publisher-$it.example/analysis", "Battery research preview $it") }
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Search the web and compare battery technologies", platformType = null)),
                    listOf(aggregateSearch(runId, sources)),
                    trace(),
                    runId,
                    16_000,
                    { events += it },
                    policy,
                    pageReaders = listOf(
                        reader { id, _ ->
                            assertTrue(policy.reservePage())
                            AgentToolResult(id, ToolResultContent.Text("Timed out"), true, errorCode = "TIMEOUT", executionReceipt = readUrlFailureReceipt(id, true, null, "TIMEOUT"))
                        }.copy(operationEffect = ToolOperationEffect.READ_ONLY),
                        tool("secondary", "jina_crawler_fetch") { id, _ ->
                            assertTrue(policy.reservePage())
                            val text = ToolResultContent.Text("Unsettled battery research cannot be cited.")
                            when (code) {
                                "UNSETTLED_SUCCESS" -> AgentToolResult(id, text, false, executionReceipt = buildJsonObject { put("requires_reconciliation", true) })
                                "REVOKED_SUCCESS" -> AgentToolResult(id, text, false, executionReceipt = buildJsonObject { put("authority_invalidation_code", "PERMISSION_REVOKED") })
                                else -> AgentToolResult(id, text, true, errorCode = code)
                            }
                        }.copy(connectionUid = null)
                    )
                )
            }
            assertEquals(code, 2, policy.usedPages)
            assertEquals(code, 2, state.evidenceReceipt?.pageReadAttempts)
            assertEquals(code, 0, state.evidenceReceipt?.pagesRead)
            assertFalse(code, state.preparedEvidence.contains("Unsettled battery"))
            if (reason == "RECONCILIATION_REQUIRED") {
                assertEquals(code, null, evidence)
                assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
                val failure = events.filterIsInstance<ApiState.Error>().single()
                assertEquals(reason, failure.errorCode)
                assertEquals(JsonPrimitive("jina_crawler_fetch"), failure.failureDetails?.get("operation"))
                assertEquals(JsonPrimitive("$runId:app-read:0:second"), failure.failureDetails?.get("causal_id"))
            } else {
                assertEquals(code, reason, state.evidenceReceipt?.completionReason)
                assertFalse(code, requireNotNull(evidence).contains("Unsettled battery"))
            }
        }
    }

    suspend fun pageAccessRefusalOverridesTransportLabelsAndSuccessfulWrappers() {
        for (mode in listOf("native", "typed", "wrapped", "warning")) {
            val policy = AdaptiveWebSearch(IntelligenceEffort.BALANCED, 2, 3, 4, 4_000L)
            val state = AppSearchContext()
            val runId = "refusal-$mode"
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(aggregateSearch(runId, orionSources.take(1))),
                    trace(),
                    runId,
                    16_000,
                    {},
                    policy,
                    pageReaders = listOf(
                        reader { id, _ ->
                            assertTrue(policy.reservePage())
                            val receipt = buildJsonObject { if (mode == "native") put("sourceHttpStatus", 402) }
                            AgentToolResult(id, ToolResultContent.Text("Reader unavailable"), true, errorCode = if (mode == "typed") "SOURCE_ACCESS_BLOCKED" else "TIMEOUT", executionReceipt = receipt)
                        }.copy(operationEffect = ToolOperationEffect.READ_ONLY),
                        tool("secondary", "jina_crawler_fetch") { id, _ ->
                            assertTrue(policy.reservePage())
                            val page = buildJsonObject {
                                if (mode == "wrapped") put("httpStatus", 402)
                                val header = if (mode == "warning") "Warning: Target URL returned error 402: Payment Required\n" else ""
                                put("content", "${header}Subscription wall, no article available.")
                            }
                            AgentToolResult(id, ToolResultContent.Json(page), false)
                        }.copy(connectionUid = null)
                    )
                )
            }
            assertEquals(mode, if (mode in setOf("native", "typed")) 1 else 2, policy.usedPages)
            assertEquals(mode, 0, state.evidenceReceipt?.pagesRead)
            assertFalse(mode, requireNotNull(evidence).contains("Subscription wall"))
        }
    }

    suspend fun nativeReadDeadlineLeavesTimeForAnAuthorizedSecondReader() {
        val policy = AdaptiveWebSearch(IntelligenceEffort.BALANCED, 2, 2, 4, 3_000L, acquisitionTimeoutMillis = 8_000L)
        val attempts = mutableListOf<String>()
        val state = AppSearchContext()
        val evidence = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(aggregateSearch("timed-reader", orionSources.take(1))),
                trace(),
                "timed-reader",
                16_000,
                {},
                policy,
                pageReaders = listOf(
                    reader { _, _ ->
                        attempts += "native"
                        assertTrue(policy.reservePage())
                        kotlinx.coroutines.awaitCancellation()
                    }.copy(operationEffect = ToolOperationEffect.READ_ONLY),
                    tool("secondary", "jina_crawler_fetch") { id, _ ->
                        attempts += "secondary"
                        assertTrue(policy.reservePage())
                        assertNotNull(currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.PublicSearchPage])
                        AgentToolResult(id, ToolResultContent.Text("Orion Example has died at age 71. The authorized reader opened this page."), false)
                    }.copy(connectionUid = null)
                )
            )
        }
        assertEquals(listOf("native", "secondary"), attempts)
        assertEquals(2, policy.usedPages)
        assertEquals(2, state.evidenceReceipt?.pageReadAttempts)
        assertTrue("The authorized reader opened this page" in requireNotNull(evidence))
    }

    suspend fun secondReaderIsUsedOnlyWhenAPageCouldNotBeReached() {
        for ((effort, failure, expected) in listOf(
            Triple(IntelligenceEffort.DEEP, "DNS_FAILED", true),
            Triple(IntelligenceEffort.BALANCED, "TIMEOUT", true),
            Triple(IntelligenceEffort.BALANCED, "STREAM_INTERRUPTED", true),
            Triple(IntelligenceEffort.BALANCED, "UNAVAILABLE", false),
            Triple(IntelligenceEffort.BALANCED, "TLS_FAILURE", false),
            Triple(IntelligenceEffort.DEEP, "SOURCE_ACCESS_BLOCKED", false),
            Triple(IntelligenceEffort.BALANCED, "SOURCE_PAYMENT_REQUIRED", false),
            Triple(IntelligenceEffort.FAST, "DNS_FAILED", false)
        )) {
            val second = mutableListOf<String>()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(effort))
            val state = AppSearchContext()
            val evidence = withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(aggregateSearch("second-reader-$effort-$failure", orionSources)),
                    trace(),
                    "second-reader-$effort-$failure",
                    16_000,
                    {},
                    policy,
                    pageReaders = listOf(
                        reader { id, _ ->
                            assertTrue(policy.reservePage())
                            val interrupted = failure == "STREAM_INTERRUPTED"
                            AgentToolResult(
                                id,
                                ToolResultContent.Text("unreachable"),
                                true,
                                errorCode = failure,
                                dispatched = interrupted,
                                executionReceipt = if (interrupted) readUrlFailureReceipt(id, true, null, failure) else null
                            )
                        }.copy(operationEffect = ToolOperationEffect.READ_ONLY),
                        tool("second", "jina_crawler_fetch") { id, args ->
                            assertNotNull(currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.PublicSearchPage])
                            assertTrue(policy.reservePage())
                            second += (args.getValue("url") as JsonPrimitive).content
                            AgentToolResult(id, ToolResultContent.Text("Orion Example has died at age 71. The second reader opened this page."), false)
                        }.copy(connectionUid = null)
                    )
                )
            }
            assertEquals("$effort $failure", expected, second.isNotEmpty())
            assertEquals("$effort $failure", expected, "The second reader opened this page" in requireNotNull(evidence))
            assertEquals(second.size, second.distinct().size)
        }
    }

    suspend fun challengedRecoveryKeepsEarlierPagesAndPreventsAnotherDispatch() {
        val state = AppSearchContext()
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val deadline = System.currentTimeMillis() + 300_000L
        var challenge = false
        var refused = 0
        val engine = tool("cooldown-recovery", "web_search") { id, _ ->
            if (challenge) {
                refused++
                AgentToolResult(
                    id,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("httpStatus", 202)
                            put("cooldownUntil", deadline)
                            put("errorCode", "CHALLENGE")
                            put("results", JsonArray(emptyList()))
                        }
                    ),
                    true,
                    errorCode = "CHALLENGE"
                )
            } else {
                result(id, orionSources)
            }
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
        suspend fun lookup() = withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(search), trace(), "challenge-$challenge", 12_000, {}, policy,
                pageReaders = listOf(
                    reader { id, args ->
                        assertTrue(policy.reservePage())
                        val url = (args.getValue("url") as JsonPrimitive).content
                        val report = orionSources.first { it["url"] == JsonPrimitive(url) }
                        AgentToolResult(id, ToolResultContent.Text((report.getValue("snippet") as JsonPrimitive).content), false)
                    }
                ),
                recovery = challenge
            )
        }
        val packet = requireNotNull(lookup())
        val receipt = requireNotNull(state.evidenceReceipt)
        val original = state.preparedSources
        assertEquals(2, receipt.pagesRead)
        assertTrue(original.isNotEmpty())
        challenge = true
        assertFalse(state.improveEvidence(policy) { lookup() })
        assertEquals(1, refused)
        assertEquals(packet, state.preparedEvidence)
        assertEquals(original, state.preparedSources)
        assertEquals(receipt, state.evidenceReceipt)
        assertEquals(receipt, policy.receipt().evidence)
        assertEquals(deadline, policy.receipt().sourceHealth.single().cooldownUntilMillis)
        assertEquals("CHALLENGE", policy.receipt().recovery?.failureCode)
        assertEquals("PARTIAL_COMPLETION", policy.receipt().recovery?.decision)
        assertTrue(policy.searchCoolingDown)
        val available = mapOf("web_search" to search.tool, "read_url" to reader { _, _ -> error("No dispatch expected") }.tool)
        assertEquals(setOf("web_search"), dev.chungjungsoo.gptmobile.data.agent.tool.SearchAllowanceFinalization.spentTools(available, policy))
        assertFalse(state.improveEvidence(policy) { error("Do not repeat discovery while all engines are paused.") })
        val next = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA))
        withContext(next + AppSearchContext()) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                listOf(search),
                trace(),
                "cooldown-next",
                12_000,
                {},
                next
            )
        }
        assertEquals(0, next.receipt().physicalDispatches)
        assertEquals("PROVIDER_COOLDOWN", next.receipt().recovery?.failureCode)
        assertEquals(deadline, next.receipt().sourceHealth.single().cooldownUntilMillis)
        assertTrue(next.searchCoolingDown)
        assertEquals(1, refused)
    }

    suspend fun undatedCachedStatusKeepsEvidenceWithoutBypassingTheWriter() {
        for (dated in listOf(false, true)) {
            var searches = 0
            val first = if (dated) "Orion Example died on July 24, 2025, according to his family." else "Orion Example has died, according to his family."
            val second = if (dated) "Orion Example died on July 24, 2025, a spokesperson confirmed." else "Orion Example has died, a spokesperson confirmed."
            val sources = listOf("apnews.com" to first, "reuters.com" to second).map { (host, passage) ->
                buildJsonObject {
                    put("url", "https://$host/orion")
                    put("title", "Orion Example has died")
                    put("snippet", passage)
                }
            }
            val engine = tool("dated-cache-$dated", "web_search") { id, _ ->
                searches++
                result(id, sources)
            }
            val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
            val cache = AppAssistedSearch.CacheAccess("dated-cache-$dated-${System.nanoTime()}") { true }
            suspend fun lookup(): Pair<AppSearchContext, AdaptiveWebSearch> {
                val state = AppSearchContext()
                val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
                withContext(state + policy) {
                    AppAssistedSearch.prepare(
                        listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                        listOf(search),
                        trace(),
                        "dated-cache-$dated",
                        12_000,
                        {},
                        policy,
                        cache
                    )
                }
                return state to policy
            }
            assertEquals(null, lookup().first.cachedStatus)
            val (replayed, policy) = lookup()
            assertEquals(1, searches)
            assertEquals(1, policy.cacheHits)
            assertTrue(replayed.preparedEvidence.contains("https://apnews.com/orion"))
            if (dated) {
                assertEquals("Yes. Orion Example died on July 24, 2025. https://apnews.com/orion https://reuters.com/orion", replayed.cachedStatus)
            } else {
                assertEquals(null, replayed.cachedStatus)
            }
        }
    }

    suspend fun equivalentStatusTurnsReuseOnlyFreshAuthorizedPreviews() {
        var now = 0L
        var allowed = true
        var online = true
        val cache = AppAssistedSearch.CacheAccess("equivalent-status-${System.nanoTime()}", nowNanos = { now }) { allowed }
        val engine = tool("related-turn", "web_search") { id, _ ->
            if (online) result(id, orionSources) else AgentToolResult(id, ToolResultContent.Text("Temporarily unavailable"), true, dispatched = false, errorCode = "PROVIDER_COOLDOWN")
        }
        val search = ResolvedAgentTool(MultiEngineSearchTool(listOf(engine), policy = SearchMergePolicy(reuseIdenticalRequests = false)), null, "Web", "web_search", "web_search")
        suspend fun query(level: IntelligenceEffort, prompt: String): Pair<AppSearchContext, AdaptiveWebSearch> {
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val pages = if (online) {
                listOf(
                    reader { id, _ ->
                        assertTrue(policy.reservePage())
                        AgentToolResult(
                            id,
                            ToolResultContent.Json(
                                buildJsonObject {
                                    put("text", "Orion Example has died. This separate page body must stay in the original turn.")
                                    put("httpCache", dev.chungjungsoo.gptmobile.data.crawl.CrawlHttpCache.capture(mapOf("cache-control" to "no-store"), System.currentTimeMillis()))
                                }
                            ),
                            false
                        )
                    }
                )
            } else {
                emptyList()
            }
            withContext(state + policy) {
                AppAssistedSearch.prepare(listOf(MessageV2(content = prompt, platformType = null)), listOf(search), trace(), "related-$level", 12_000, {}, policy, cache, pageReaders = pages)
            }
            return state to policy
        }
        val first = query(IntelligenceEffort.FAST, "Is Orion Example dead?")
        assertEquals(1, first.first.evidenceReceipt?.pagesRead)
        online = false
        for (level in IntelligenceEffort.entries.take(6)) {
            val (state, policy) = query(level, if (level.ordinal % 2 == 0) "Did Orion Example die?" else "Has Orion Example died?")
            assertEquals(level.title, 1, policy.cacheHits)
            assertTrue(level.title, "https://apnews.com/orion" in state.preparedEvidence)
            assertFalse(level.title, "separate page body" in state.preparedEvidence)
            assertEquals(level.title, 0, state.evidenceReceipt?.pagesRead)
            assertFalse(level.title, state.acquiredSources.any { "pageCapture" in it || "pageText" in it })
        }
        for (other in listOf("Did Another Example die?", "Is Orion Example alive?", "Verify if Orion Example died today.")) {
            assertEquals(other, 0, query(IntelligenceEffort.INSTANT, other).second.cacheHits)
        }
        now += 300_000_000_000L
        assertEquals(0, query(IntelligenceEffort.ULTRA, "Has Orion Example died?").second.cacheHits)
        now = 0L
        allowed = false
        assertEquals(0, query(IntelligenceEffort.ULTRA, "Did Orion Example die?").second.cacheHits)
    }

    suspend fun highAndAboveOpenIndependentNarrowLeadsTogetherWithBoundedWindows() {
        for (level in IntelligenceEffort.entries.take(6).filter { it.rank >= IntelligenceEffort.BALANCED.rank }) {
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val state = AppSearchContext()
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val opened = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val page = reader { id, args ->
                assertTrue(policy.reservePage())
                val window = requireNotNull(currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlDeadline])
                assertTrue(level.title, window.remainingMillis() in 1L..3_000L)
                val url = (args.getValue("url") as JsonPrimitive).content
                opened.add(url)
                if (opened.size == 2) entered.complete(Unit)
                kotlinx.coroutines.withTimeout(1_000L) { entered.await() }
                val report = orionSources.first { it["url"] == JsonPrimitive(url) }
                AgentToolResult(id, ToolResultContent.Text((report.getValue("snippet") as JsonPrimitive).content), false)
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(aggregateSearch("parallel-lookup-$level", orionSources)),
                    trace(),
                    "parallel-$level",
                    12_000,
                    {},
                    policy,
                    pageReaders = listOf(page)
                )
            }
            assertEquals(level.title, 2, opened.size)
            assertEquals(level.title, 2, state.evidenceReceipt?.pagesRead)
        }
    }

    suspend fun reportFollowUpUsesTheSameApprovedReaderAndFeedsTheFinalWriter() {
        val issuer = "https://city.example.gov/incident-report"
        val pdf = "https://city.example.gov/final.pdf"
        for (level in listOf(IntelligenceEffort.MEDIUM, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val state = AppSearchContext()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(level))
            val opened = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val page = reader { id, args ->
                assertTrue(policy.reservePage())
                val url = (args.getValue("url") as JsonPrimitive).content
                opened.add(url)
                val record = when (url) {
                    pdf -> {
                        assertEquals(JsonPrimitive(true), args["extractDocument"])
                        val pages = (1..72).map { number ->
                            val text = when (number) {
                                1, 2 -> "Disclosure notices."
                                3 -> "Case Master Report."
                                4 -> "Incident Type: Death investigation."
                                68 -> "Description: Private autopsy report."
                                70 -> "Description: Case summary/closure. Page 1 of 3"
                                71 -> "Narrative continued. Orion Example died in July. Page 2 of 3"
                                72 -> "This case will be closed. Page 3 of 3"
                                else -> "Supplement number $number."
                            }
                            PrimaryReport.Page(number, text, ocr = number == 28)
                        }
                        val report = requireNotNull(PrimaryReport.review("Is Orion Example dead?", 72, pages, level == IntelligenceEffort.ULTRA))
                        if (level == IntelligenceEffort.ULTRA) {
                            assertEquals(listOf(28), report.scanned)
                            assertEquals(71, report.count)
                        } else {
                            assertEquals(listOf(3, 4, 68, 70, 71, 72), report.selected)
                        }
                        val text = report.render(6000)
                        buildJsonObject {
                            put("url", url)
                            put("content", text)
                            put("sourceSha256", "a".repeat(64))
                            put(
                                "citationMetadata",
                                buildJsonObject {
                                    put("reportScope", report.scope)
                                }
                            )
                        }
                    }
                    else -> buildJsonObject {
                        put("url", url)
                        put("content", if (url == issuer) "The city released its final report on the death of Orion Example." else "Orion Example died in July. The investigation resulted in a 72-page police report.")
                        put("links", JsonArray(listOf(JsonPrimitive(if (url == issuer) pdf else issuer))))
                    }
                }
                AgentToolResult(id, ToolResultContent.Text((record.getValue("content") as JsonPrimitive).content), false, retainedContent = ToolResultContent.Json(record))
            }.copy(operationEffect = ToolOperationEffect.READ_ONLY)
            withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = "Is Orion Example dead?", platformType = null)),
                    listOf(aggregateSearch("report-$level", orionSources)),
                    trace(),
                    "report-$level",
                    24_000,
                    {},
                    policy,
                    pageReaders = listOf(page)
                )
            }
            assertEquals(level.title, level.isProOrUltra, pdf in opened)
            if (level.isProOrUltra) {
                assertTrue(level.title, issuer in opened)
                val pages = state.preparedSources.flatMap { it.pageCitations().keys }
                assertTrue(level.title, "$pdf#page=72" in pages)
                assertTrue(level.title, "$pdf#page=28" !in pages)
            }
        }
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
