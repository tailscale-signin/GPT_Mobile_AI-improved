package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.accounting.ModelPrice
import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.TokenBudgetSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.DeepResearchSettings
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.research.ResearchAnalysisSource
import dev.chungjungsoo.gptmobile.data.research.ResearchCompletionPlanner
import dev.chungjungsoo.gptmobile.data.research.ResearchCompletionRoute
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchJournal
import dev.chungjungsoo.gptmobile.data.research.ResearchModelCoordinator
import dev.chungjungsoo.gptmobile.data.research.ResearchModelEndpoint
import dev.chungjungsoo.gptmobile.data.research.ResearchModelReply
import dev.chungjungsoo.gptmobile.data.research.ResearchModelRequestBudget
import dev.chungjungsoo.gptmobile.data.research.ResearchModelStage
import dev.chungjungsoo.gptmobile.data.research.ResearchRootRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchRootRuntime
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchIntelligenceResolver
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetSnapshot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidResearchWorkflowTest {
    @Test fun aSharedPlannerQueryCannotStandInForEveryQuestion() {
        val questions = listOf("Device limits", "Device failures", "Device benchmarks").mapIndexed { index, text ->
            dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q${index + 1}", text)
        }
        val first = dev.chungjungsoo.gptmobile.data.research.ResearchQuery("QRY1", "Device specs", questions.map { it.id })
        val queries = dev.chungjungsoo.gptmobile.data.research.researchObjectiveQueries(questions, listOf(first), questions.map { it.id }.toSet(), true)
        assertEquals(listOf("Device specs", "Device failures", "Device benchmarks"), queries.take(3))
        assertEquals(6, queries.distinct().size)
        assertTrue(queries.drop(3).all { it.contains("null results") })
        val overlap = first.copy(text = questions.last().text)
        val reserved = dev.chungjungsoo.gptmobile.data.research.researchObjectiveQueries(questions, listOf(overlap), emptySet(), true)
        assertEquals(questions.map { it.text }, reserved.take(3))
    }

    @Test fun fullSavedArticleUsesOverlappingWindowsAndCountsEachCharacterOnce() {
        val text = "a".repeat(13_999) + "🧪" + "b".repeat(116_000) + "\nResults\n" + "c".repeat(21_397)
        assertEquals(151_407, text.length)
        val windows = dev.chungjungsoo.gptmobile.data.research.ResearchExtractionPackets.prioritizedWindows(text)
        assertTrue(text.substring(windows.first()).contains("Results"))
        assertTrue(windows.size > 10)
        assertEquals(text.length, dev.chungjungsoo.gptmobile.data.research.ResearchExtractionPackets.unionLength(windows))
        for (window in windows) {
            assertTrue(window.last - window.first + 1 <= 14_000)
            assertFalse(text[window.first].isLowSurrogate())
            assertFalse(text[window.last].isHighSurrogate())
        }
        windows.sortedBy { it.first }.zipWithNext().forEach { (a, b) -> assertTrue(a.last - b.first + 1 >= 600) }
    }

    @Test fun aLateResultOutsideThePreviewSurvivesExtractionReviewRestoreAndDelivery() = runBlocking {
        val preview = "Research documentation about the device, including the introduction and methods of the performance evaluation. ".repeat(8)
        val body = preview + "Technical details describing the device and experimental conditions. ".repeat(240) + "\nResults\n" + passage
        val source = ResearchSource(
            "S1", "https://example.org/research/1", "Research documentation", "Partially read", preview,
            retrievedAt = System.currentTimeMillis(), versionId = "v1",
            bodyChunks = listOf(dev.chungjungsoo.gptmobile.data.research.researchHash(body) + ".chunk"),
            savedCharacters = body.length
        )
        val task = "Research documented request limits"
        val journal = object : Journal() {
            override suspend fun retainedText(source: ResearchSource) = body
        }
        val question = dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What is the documented request limit?")
        journal.snapshot = ResearchSnapshot(task, questions = listOf(question.text), questionPlan = listOf(question), sources = listOf(source), queries = listOf("research device requests"))
        var calls = 0
        val worker = smallResearchWorker(inputBudget = 12_000) { prompt ->
            calls++
            val evidence = Json.parseToJsonElement(prompt.substringAfterLast('\n')).jsonObject.getValue("untrusted_evidence").jsonPrimitive.content
            val window = Json.parseToJsonElement(evidence.substringAfter('\n')).jsonObject.getValue("passage").jsonPrimitive.content
            val row = if (passage in window) boundedClaim() else ""
            """{"packetComplete":true,"claims":[$row]}"""
        }
        AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Unexpected legacy call") }, journal, modelCoordinator = worker)
            .run(task, "full-article")
        assertTrue(calls >= 2)
        val saved = requireNotNull(ResearchSnapshot.parse(requireNotNull(journal.snapshot).json()))
        val claim = saved.claims.single()
        assertEquals("Supported", claim.verdict)
        val retained = saved.sources.single()
        assertEquals(preview, retained.passage)
        assertEquals(body.length, retained.analyzedCharacters)
        assertTrue(dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture(claim, retained))
        assertFalse(dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture(claim, retained.copy(supportingExcerpts = emptyMap())))
        val packet = dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPacket.build(saved)
        assertTrue(claim in packet.claims)
        assertTrue(packet.writerContext().contains(passage))
    }

    @Test fun plannedObjectivesSurviveAnInterruptedWebCallWithoutRepeatingCompletedSearches() = runTest {
        val journal = Journal()
        val goals = (1..12).map { "Device limit for revision $it" }
        val visited = mutableListOf<String>()
        var interrupted = false
        val discovery = tool("web_search") { id, args ->
            val value = args.getValue("query").jsonPrimitive.content
            if (!interrupted && value == goals[4]) {
                interrupted = true
                throw CancellationException("Before the fifth response")
            }
            visited += value
            val results = (1..12).map { index ->
                buildJsonObject {
                    put("url", "https://device-${visited.size}.example.org/revision/$index")
                    put("title", value)
                }
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("sources", JsonArray(results)) }), false)
        }
        val page = reader { id, args ->
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", "$passage Revision ${args.getValue("url").jsonPrimitive.content}.") }), false)
        }
        val config = config(12).let { it.copy(deepResearch = it.deepResearch.copy(reviewEvidence = false)) }
        suspend fun run() = AndroidResearchWorkflow(
            config,
            listOf(discovery, page),
            { _, _ ->
                buildJsonObject {
                    put("questions", JsonArray(goals.map(::JsonPrimitive)))
                    put("queries", JsonArray(goals.map(::JsonPrimitive)))
                }.toString()
            },
            journal,
            memoryAvailable = { true }
        ).run("Research the twelve device revisions", "reviewed")
        assertTrue(runCatching { run() }.exceptionOrNull() is CancellationException)
        val retained = requireNotNull(ResearchSnapshot.parse(requireNotNull(journal.snapshot).json()))
        assertEquals(goals.drop(4), retained.pendingQueries)
        assertEquals(goals.take(4), retained.queries)
        journal.snapshot = retained
        assertEquals(12, run().pagesRead)
        assertEquals(goals, visited)
        assertTrue(requireNotNull(journal.snapshot).pendingQueries.isEmpty())
    }

    @Test fun duplicateProviderRotatesAndPinnedLinksPrecedeArchiveReads() = runTest {
        val pinned = "https://example.org/research/1"
        val journal = object : Journal() {
            override suspend fun archiveLeads(task: String) = listOf(ResearchSource("old", "https://old.example.org/record", "Archived record"))
        }
        val visited = mutableListOf<String>()
        val pages = reader { id, args ->
            val url = args.getValue("url").jsonPrimitive.content
            visited += url
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", "$passage Page $url.") }), false)
        }
        val backup = search(2).copy(modelToolName = "second_search")
        val settings = config(2).let { it.copy(deepResearch = it.deepResearch.copy(reviewEvidence = false)) }
        val result = AndroidResearchWorkflow(settings, listOf(search(), backup, pages), ::model, journal)
            .run("Research device request limits using $pinned", "pinned")
        assertEquals(2, result.pagesRead)
        assertEquals(listOf(pinned, "https://example.org/research/2"), visited)
        assertTrue(requireNotNull(journal.snapshot).toolEvents.any { it.engine == "second_search" })
    }

    @Test fun bothUsesDistinctWebAndAcademicSlotsAndReadsLateResults() = runTest {
        val journal = Journal()
        val papers = tool("deep_research_search_papers") { id, _ ->
            val rows = (1..3).map { index ->
                buildJsonObject {
                    put("paperId", "doi:10.1234/fixture$index")
                    put("canonicalUrl", "https://papers.example.org/fixture$index")
                    put("title", "Documented device request limits $index")
                }
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("papers", JsonArray(rows)) }), false)
        }
        val study = tool("deep_research_read_paper") { id, _ ->
            val body = (1..240).joinToString(" ") { "Appendix record $it describes the validation and calibration protocol." } +
                " Results: $passage Limitations include high traffic."
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("retrievalStatus", "read")
                        put("text", body)
                    }
                ),
                false
            )
        }
        val settings = config(2).let { it.copy(deepResearch = it.deepResearch.copy(academicSources = true, reviewEvidence = false)) }
        val result = AndroidResearchWorkflow(settings, listOf(search(3), reader(), papers, study), ::model, journal)
            .run("Research documented device request limits", "mixed")
        val works = requireNotNull(journal.snapshot).sources.filter { it.readable }
        assertEquals(2, result.pagesRead)
        assertEquals(1, works.count { it.paperId.isBlank() })
        val article = works.single { it.paperId.isNotBlank() }
        assertTrue(article.passage.contains(passage))
        assertEquals(true, article.captureTruncated)
    }

    @Test fun urlKeywordsDoNotReorderEquallyRelevantSearchResults() = runBlocking {
        val journal = Journal()
        val search = tool("web_search") { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("url", "https://first.example/a")
                                        put("title", "Documentation alpha")
                                    },
                                    buildJsonObject {
                                        put("url", "https://second.example/device-request-limits")
                                        put("title", "Documentation beta")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
        val readUrls = mutableListOf<String>()
        val read = reader { id, args ->
            readUrls += args.getValue("url").jsonPrimitive.content
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", passage) }), false)
        }
        AndroidResearchWorkflow(config(1), listOf(search, read), ::model, journal)
            .run("Research device request limits", "url-order")
        assertEquals(listOf("https://first.example/a"), readUrls)
    }

    @Test fun occupiedFirstLeaseDoesNotHideAnotherPageOnTheSameHost() = runBlocking {
        val releases = mutableListOf<String>()
        val claims = mutableListOf<String>()
        val journal = object : Journal() {
            override fun claimWork(key: String, leaseMillis: Long): Boolean {
                claims += key
                return !key.endsWith("/1")
            }
            override fun releaseWork(key: String) {
                releases += key
            }
        }
        val readUrls = mutableListOf<String>()
        val read = reader { id, args ->
            readUrls += args.getValue("url").jsonPrimitive.content
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", passage) }), false)
        }
        AndroidResearchWorkflow(config(1), listOf(search(2), read), ::model, journal)
            .run("Research device request limits", "leased-reader")
        assertEquals(listOf("https://example.org/research/2"), readUrls)
        assertEquals(listOf("1", "2"), claims.map { it.substringAfterLast('/') })
        assertEquals(listOf(claims.last()), releases)
    }

    @Test fun acceptedEffortWithoutAnOwnedLedgerStopsBeforeAnyResearchDispatch() = runBlocking {
        val journal = object : ResearchJournal {
            override suspend fun load(): ResearchSnapshot? = null
            override suspend fun save(snapshot: ResearchSnapshot) = error("No checkpoint should be written")
            override fun stopRequested() = false
            override fun goalBudget(plan: dev.chungjungsoo.gptmobile.data.model.EffectiveResearchPlan) = dev.chungjungsoo.gptmobile.data.agent.ResearchBudget(100)
        }
        var dispatched = 0
        val failure = runCatching {
            withContext(AcceptedIntelligenceEffortScope(IntelligenceEffort.FAST)) {
                AndroidResearchWorkflow(
                    config(1),
                    listOf(
                        tool("web_search") { _, _ ->
                            dispatched++
                            error("No tool should run")
                        }
                    ),
                    generate = { _, _ ->
                        dispatched++
                        error("No model should run")
                    },
                    journal = journal
                ).run("Research documented device limits", "missing-ledger")
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("Accepted research effort requires its owned execution ledger", failure?.message)
        assertEquals(0, dispatched)
    }

    @Test fun instantCompletesTwoSourcesWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.INSTANT, 2)

    @Test fun fastCompletesFiveSourcesWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.FAST, 5)

    @Test fun highCompletesTenSourcesWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.BALANCED, 10)

    @Test fun extraHighCompletesThirtySourcesWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.DEEP, 30)

    @Test fun proCompletesOneHundredSourcesWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.PRO, 100)

    @Test fun ultraCompletesOneHundredSourcesWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.ULTRA, 100)

    @Test fun instantCompletesPapersWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.INSTANT, 2, ResearchContentScope.PAPERS_ONLY)

    @Test fun fastCompletesPapersWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.FAST, 5, ResearchContentScope.PAPERS_ONLY)

    @Test fun balancedCompletesPapersWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.BALANCED, 10, ResearchContentScope.PAPERS_ONLY)

    @Test fun deepCompletesPapersWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.DEEP, 30, ResearchContentScope.PAPERS_ONLY)

    @Test fun proCompletesPapersWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.PRO, 100, ResearchContentScope.PAPERS_ONLY)

    @Test fun ultraCompletesPapersWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.ULTRA, 100, ResearchContentScope.PAPERS_ONLY)

    @Test fun instantCompletesBothWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.INSTANT, 2, ResearchContentScope.WEB_AND_PAPERS)

    @Test fun fastCompletesBothWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.FAST, 5, ResearchContentScope.WEB_AND_PAPERS)

    @Test fun balancedCompletesBothWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.BALANCED, 10, ResearchContentScope.WEB_AND_PAPERS)

    @Test fun deepCompletesBothWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.DEEP, 30, ResearchContentScope.WEB_AND_PAPERS)

    @Test fun proCompletesBothWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.PRO, 100, ResearchContentScope.WEB_AND_PAPERS)

    @Test fun ultraCompletesBothWithTheNewChatProfile() = verifyResearchPreset(IntelligenceEffort.ULTRA, 100, ResearchContentScope.WEB_AND_PAPERS)

    private fun verifyResearchPreset(
        effort: IntelligenceEffort,
        target: Int,
        scope: ResearchContentScope = ResearchContentScope.WEB_ONLY
    ) = runTest {
        val first = PlatformV2(uid = "first", name = "Chat", model = "gpt-4.1", apiUrl = "https://api.openai.com/v1")
        val selected = first.copy(
            uid = "selected",
            compatibleType = ClientType.OPENROUTER,
            apiUrl = "https://openrouter.ai/api/v1",
            model = "xiaomi/mimo-v2.6-flash"
        )
        val profiles = listOf(first, selected)
        val launch = MultiSearchResearchSelection(scope = scope).withEffortPreset(effort)
        val defaults = ModelDelegationSettings()
        val settings = launch.applyTo(defaults.copy(deepResearch = defaults.deepResearch.copy(academicSources = scope != ResearchContentScope.WEB_ONLY)))
        assertEquals(scope, settings.deepResearch.contentScope)
        val resolved = ResearchIntelligenceResolver.resolve(AppFeatureSettings(), 1, ChatMcpToolConfig(research = launch))
        val policy = ResearchIntelligencePolicy.freeze(resolved.settings, selected, profiles, emptySet(), 1000, sourceGoal = settings.deepResearch.maxPages)
        assertEquals(target, policy.sourceGoal)
        assertEquals(selected, policy.writer.currentProfile(profiles))
        val worker = requireNotNull(policy.worker.currentProfile(profiles))
        assertEquals(selected, worker)
        assertTrue(policy.permitsCloudRoute(policy.worker, selected.uid, helpersAllowed = false))
        assertFalse(policy.permitsCloudRoute(policy.worker, first.uid, helpersAllowed = false))
        val task = "Research documented device request limits"
        val rate = ModelPrice(selected.model, 1_000_000, 1_000_000, "Test rate", policy.acceptedAtMillis)
        val completion = ResearchCompletionPlanner.assess(
            policy, task, worker, ResearchCompletionRoute(selected, local = false, price = rate), null,
            TokenBudgetSettings(), 2048, policy.cloudBudgetMicros, policy.acceptedAtMillis
        )
        assertNull(completion.blocker)
        assertTrue(completion.writerReserveMicros > 0)
        val initial = ResearchRootRecord(
            chatId = 1,
            rootWorkId = "1:2",
            policyDigest = policy.digest(),
            acceptedAtMillis = policy.acceptedAtMillis,
            deadlineAtMillis = policy.deadlineAtMillis,
            budget = RetrievalBudgetSnapshot(cloudLimitMicros = policy.cloudBudgetMicros, pageLimit = policy.pageAttemptLimit, queryLimit = 256, inferenceLimit = 512)
        )
        val runtime = ResearchRootRuntime(policy, initial, {}, { 1000 })
        val journal = object : Journal() {
            override suspend fun rootRuntime() = runtime
        }
        val queries = mutableSetOf<String>()
        var discovered = 0
        val search = tool("web_search") { id, args ->
            assertTrue(queries.add(args.getValue("query").jsonPrimitive.content))
            val count = minOf(args.getValue("totalResults").jsonPrimitive.content.toInt(), target - discovered)
            val results = List(count) {
                val index = ++discovered
                buildJsonObject {
                    put("url", "https://manual-$index.example.org/device")
                    put("title", "Device request limits for system $index")
                }
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("sources", JsonArray(results)) }), false)
        }
        val reads = ConcurrentHashMap.newKeySet<String>()
        val read = reader { id, args ->
            val url = args.getValue("url").jsonPrimitive.content
            assertTrue(reads.add(url))
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", "$passage This manual covers ${url.substringAfter("//").substringBefore('.')}.") }), false)
        }
        val paperReads = ConcurrentHashMap.newKeySet<String>()
        val paperQuotes = ConcurrentHashMap.newKeySet<String>()
        val paperHits = AtomicInteger()
        val papers = tool("deep_research_search_papers") { id, args ->
            assertTrue(scope != ResearchContentScope.WEB_ONLY)
            val start = paperHits.getAndAdd(args.getValue("maxResults").jsonPrimitive.content.toInt())
            val end = minOf(target, paperHits.get())
            val documents = (start until end).map { index ->
                buildJsonObject {
                    put("paperId", "doi:10.1234/experiment$index")
                    put("doi", "10.1234/experiment$index")
                    put("canonicalUrl", "https://journal-$index.example.org/experiment")
                    put("title", "Documented device request limits for experiment $index")
                    put("versionId", "v$index")
                }
            }
            val response = buildJsonObject {
                put("papers", JsonArray(documents))
                if (end < target) put("nextCursor", "2")
            }
            AgentToolResult(id, ToolResultContent.Json(response), false)
        }
        val study = tool("deep_research_read_paper") { id, args ->
            val identifier = args.getValue("identifier").jsonPrimitive.content
            assertTrue(paperReads.add(identifier))
            val index = identifier.substringAfterLast("experiment")
            val response = buildJsonObject {
                put("retrievalStatus", "read")
                put("structuredFullText", true)
                put("versionId", "v$index")
                put("text", "$passage Results were measured by laboratory $index in experiment $index.")
            }
            AgentToolResult(id, ToolResultContent.Json(response), false)
        }
        val verify = tool("deep_research_verify_evidence") { id, args ->
            val identifier = args.getValue("paperId").jsonPrimitive.content
            assertTrue(identifier in paperReads)
            assertEquals("v" + identifier.substringAfterLast("experiment"), args.getValue("versionId").jsonPrimitive.content)
            assertEquals(passage.substringBefore('.') + ".", args.getValue("quote").jsonPrimitive.content)
            paperQuotes.add(identifier)
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("verdict", "quote_verified") }), false)
        }
        // A missing canonical identity cannot count as an independent reviewer.
        val key = policy.worker.modelKey.orEmpty()
        val endpoint = ResearchModelEndpoint(
            worker.uid,
            worker.model,
            key,
            false,
            { policy.permitsCloudRoute(policy.worker, selected.uid, helpersAllowed = false) },
            providerHost = "openrouter.ai",
            requestBudget = { ResearchModelRequestBudget(512, 4096, true) }
        ) { stage, prompt, _ ->
            val body = when (stage) {
                ResearchModelStage.PLAN -> """{"questions":[{"id":"Q1","text":"What is the documented device request limit?"}],"queries":["device request limits manuals","parallel page requests specifications"]}"""
                ResearchModelStage.EXTRACT -> {
                    val evidence = Json.parseToJsonElement(prompt.substringAfterLast('\n')).jsonObject.getValue("untrusted_evidence").jsonPrimitive.content
                    val source = Json.parseToJsonElement(evidence.substringAfterLast('\n')).jsonObject
                    assertTrue(source.getValue("passage").jsonPrimitive.content.contains(passage))
                    """{"packetComplete":true,"claims":[{"sourceId":${source.getValue("id")},"questionId":"Q1","text":"Two parallel page requests are supported.","quote":"${passage.substringBefore('.')}."}]}"""
                }
                ResearchModelStage.REVIEW -> boundedReviewReply(prompt)
                ResearchModelStage.FIND_GAPS -> """{"missing":[],"queries":[]}"""
                ResearchModelStage.REPORT -> error("Acquisition must hand off to the selected writer")
            }
            ResearchModelReply(body, key)
        }
        val coordinator = ResearchModelCoordinator(listOf(endpoint))
        val result = withContext(AcceptedIntelligenceEffortScope(effort)) {
            AndroidResearchWorkflow(
                settings,
                listOf(search, read, papers, study, verify),
                { _, _ -> error("Legacy generator must not run") },
                journal,
                modelCoordinator = coordinator,
                memoryAvailable = { true }
            ).run(task, "preset-${effort.name}")
        }
        val snapshot = requireNotNull(journal.snapshot)
        assertEquals("${snapshot.phase}: ${snapshot.notes}", LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(scope != ResearchContentScope.PAPERS_ONLY, queries.isNotEmpty())
        assertEquals(scope != ResearchContentScope.PAPERS_ONLY, reads.isNotEmpty())
        assertEquals(scope != ResearchContentScope.WEB_ONLY, paperReads.isNotEmpty())
        assertEquals(paperReads, paperQuotes)
        assertEquals(target, reads.size + paperReads.size)
        assertEquals(target, result.pagesRead)
        assertEquals(target, result.reviewedClaims)
        assertTrue(snapshot.complete)
        assertNull(snapshot.deferredStage)
        assertEquals(effort != IntelligenceEffort.INSTANT, coordinator.completedStage("plan"))
        assertEquals(if (effort == IntelligenceEffort.INSTANT) "Deterministic fallback" else "Validated", snapshot.planningStatus)
        assertTrue(coordinator.completedStage("extract"))
        assertTrue(coordinator.completedStage("review"))
        assertTrue(snapshot.modelEvents.isNotEmpty())
        assertTrue(snapshot.modelEvents.all { it.profileUid == selected.uid && it.model == selected.model })
        val packet = Json.parseToJsonElement(result.handoff.substringAfter('\n')).jsonObject
        assertEquals(JsonPrimitive(true), packet["complete"])
        assertEquals(JsonPrimitive(target), packet["readable"])
        verifyPresetDelivery(snapshot, policy, selected, profiles, settings.deepResearch.reportDetail)
    }

    @Test fun instantEffortKeepsEveryRequiredSourceWhileSerializingOptionalReaderLanes() = runBlocking {
        val claims = mutableSetOf<String>()
        var peakClaims = 0
        var occupiedLeaseObserved = false
        val journal = object : Journal() {
            override fun claimWork(key: String, leaseMillis: Long): Boolean {
                if (!occupiedLeaseObserved) {
                    occupiedLeaseObserved = true
                    return false
                }
                claims += key
                peakClaims = maxOf(peakClaims, claims.size)
                return true
            }
            override fun releaseWork(key: String) {
                claims -= key
            }
        }
        var active = 0
        var peak = 0
        var reads = 0
        val sources = tool("web_search") { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                (1..3).map { source ->
                                    buildJsonObject {
                                        put("url", "https://source-$source.example.org/device")
                                        put("title", "Device documentation $source")
                                    }
                                }
                            )
                        )
                    }
                ),
                false
            )
        }
        val requiredReader = reader { id, args ->
            active++
            peak = maxOf(peak, active)
            try {
                delay(10)
                reads++
                AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", "$passage Source ${args.getValue("url").jsonPrimitive.content}.") }), false)
            } finally {
                active--
            }
        }
        val accepted = config(3).let { it.copy(deepResearch = it.deepResearch.copy(concurrency = 3, reviewEvidence = false)) }
        val result = withContext(AcceptedIntelligenceEffortScope(IntelligenceEffort.INSTANT)) {
            AndroidResearchWorkflow(accepted, listOf(sources, requiredReader), ::model, journal, memoryAvailable = { true })
                .run("Research documented device limits", "instant-required-sources")
        }
        assertEquals(1, peak)
        assertEquals(1, peakClaims)
        assertTrue(occupiedLeaseObserved)
        assertTrue(claims.isEmpty())
        assertEquals(0, active)
        assertEquals(3, reads)
        assertEquals(3, result.pagesRead)
        assertEquals(3, journal.snapshot!!.targetSources)
        assertEquals(3, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun instantSkipsOptionalGapModelCallsButContinuesRequiredSearchAndReading() = runBlocking {
        val journal = Journal()
        var searches = 0
        var gapCalls = 0
        val sources = tool("web_search") { id, _ ->
            searches++
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("url", "https://source-$searches.example.org/device")
                                        put("title", "Device documentation $searches")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
        val requiredReader = reader { id, args ->
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", "$passage Source ${args.getValue("url").jsonPrimitive.content}.") }), false)
        }
        val accepted = config(3).let { it.copy(deepResearch = it.deepResearch.copy(reviewEvidence = false)) }
        val result = withContext(AcceptedIntelligenceEffortScope(IntelligenceEffort.INSTANT)) {
            AndroidResearchWorkflow(
                accepted,
                listOf(sources, requiredReader),
                generate = { prompt, tokens ->
                    if (prompt.startsWith("Compare")) {
                        gapCalls++
                        """{"missing":["Additional accepted sources"],"queries":["documented device source $gapCalls"]}"""
                    } else {
                        model(prompt, tokens)
                    }
                },
                journal = journal,
                memoryAvailable = { true }
            ).run("Research documented device limits", "instant-gap-fallback")
        }
        assertEquals(0, gapCalls)
        assertEquals(3, searches)
        assertEquals(3, result.pagesRead)
        assertEquals(3, journal.snapshot!!.targetSources)
        assertTrue(journal.snapshot!!.notes.any { it.startsWith("Optional gap-analysis allowance reached") })
        assertFalse(journal.snapshot!!.complete) // Unreviewed evidence never becomes accepted coverage.
    }

    @Test fun captureThatExpiresDuringAnalysisCannotBeReportedAsCurrentCompleteEvidence() = runBlocking {
        val journal = Journal()
        var now = 1_700_000_000_000L
        val worker = smallResearchWorker(
            review = { prompt ->
                now += 20 * 60_000L
                boundedReviewReply(prompt)
            },
            extract = { """{"packetComplete":true,"claims":[${boundedClaim()}]}""" }
        )
        val result = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, now = { now }, modelCoordinator = worker)
            .run("Research the current documented limit at https://example.org/research/1", "current-source")
        assertFalse(result.outcome == LocalResearchOutcome.SUCCESS)
        assertFalse(journal.snapshot!!.complete)
        assertTrue(journal.snapshot!!.notes.any { it.contains("expired sources need refresh") })
    }

    @Test fun explicitSourceThatMeetsCoverageAndTargetNeedsNoSearchDispatch() = runBlocking {
        val journal = Journal()
        var searchCalls = 0
        var readCalls = 0
        val search = tool("web_search") { _, _ ->
            searchCalls++
            error("Covered explicit source must not cause search")
        }
        val reader = reader { id, _ ->
            readCalls++
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", passage) }), false)
        }
        val worker = smallResearchWorker { """{"packetComplete":true,"claims":[${boundedClaim()}]}""" }
        val result = AndroidResearchWorkflow(config(1), listOf(search, reader), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker)
            .run("Research the documented limit at https://example.org/research/1", "provided-source")
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertEquals(0, searchCalls)
        assertEquals(1, readCalls)
        assertTrue(journal.snapshot!!.complete)
    }

    private fun reviewPacket(prompt: String) = Json.parseToJsonElement(Json.parseToJsonElement(prompt.substringAfterLast('\n')).jsonObject.getValue("untrusted_evidence").jsonPrimitive.content).jsonObject

    private fun boundedReviewReply(prompt: String) = buildJsonObject {
        put("packetId", reviewPacket(prompt).getValue("packetId"))
        put("verdict", "Supported")
        put("relevance", "Relevant")
        put("questionId", "Q1")
        put("rationale", "The supplied quote states the request limit.")
    }.toString()

    private fun smallResearchWorker(inputBudget: Int = 2000, review: (String) -> String = { boundedReviewReply(it) }, extract: (String) -> String) = dev.chungjungsoo.gptmobile.data.research.ResearchModelCoordinator(
        listOf(
            dev.chungjungsoo.gptmobile.data.research.ResearchModelEndpoint(
                "free",
                "small",
                "small",
                false,
                { true },
                requestBudget = { dev.chungjungsoo.gptmobile.data.research.ResearchModelRequestBudget(256, inputBudget, true) }
            ) { stage, prompt, output ->
                assertEquals(256, output)
                assertTrue(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(prompt) <= inputBudget)
                val text = when (stage) {
                    dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.PLAN -> """{"questions":[{"id":"Q1","text":"What is the documented request limit?"}],"queries":[{"id":"QRY1","text":"research device requests","questionIds":["Q1"]}]}"""
                    dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.EXTRACT -> {
                        assertTrue(prompt.startsWith("Extract one directly supported claim or none."))
                        assertTrue(prompt.contains("within 256 tokens"))
                        assertTrue(prompt.contains("max 80 chars"))
                        assertTrue(prompt.contains("exact quote, max 64 chars"))
                        assertFalse(prompt.contains("under 6000 characters"))
                        extract(prompt)
                    }
                    dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REVIEW -> review(prompt)
                    dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.FIND_GAPS -> """{"missing":[],"queries":[]}"""
                    dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REPORT -> error("Report delivery is outside this acquisition fixture")
                }
                dev.chungjungsoo.gptmobile.data.research.ResearchModelReply(text, "small", "inv-${stage.name}")
            }
        )
    )

    private fun boundedClaim() = """{"sourceId":"S1","questionId":"Q1","text":"Two parallel page requests are supported.","quote":"$passage"}"""

    @Test fun smallFreeModelCanCompleteExplicitlyAcknowledgedShortSourceWithoutRepeatingIt() = runBlocking {
        val journal = Journal()
        var extractionCalls = 0
        val worker = smallResearchWorker {
            extractionCalls++
            """{"packetComplete":true,"claims":[${boundedClaim()}]}"""
        }
        val first = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "small-first")
        val retained = requireNotNull(journal.snapshot)
        assertEquals(LocalResearchOutcome.SUCCESS, first.outcome)
        assertTrue(retained.complete)
        assertEquals(1, retained.claims.size)
        assertEquals(passage, retained.sources.single().passage)
        assertTrue(retained.extractedSourceVersions.any { it.contains(":packet-v3:") })
        assertTrue(retained.extractedSourceVersions.contains("S1:" + dev.chungjungsoo.gptmobile.data.research.researchHash(retained.sources.single().versionId + passage)))
        assertTrue(worker.completedStage("extract"))
        assertEquals(1, extractionCalls)
        val alias = retained.sources.single().copy(id = "S2", url = "https://example.org/duplicate", canonicalUrl = "https://example.org/duplicate", originId = "S1")
        for (order in listOf(retained.sources + alias, listOf(alias) + retained.sources)) {
            journal.snapshot = retained.copy(sources = order)
            val resumed = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "small-resume")
            assertEquals(LocalResearchOutcome.SUCCESS, resumed.outcome)
            assertEquals(retained.claims, journal.snapshot!!.claims)
            assertEquals("S1", journal.snapshot!!.sources.single().id)
            assertEquals(1, extractionCalls)
        }
    }

    @Test fun sixContributorsGenerateOneAcceptedPlanWithoutHoldingJournalStorageDuringInference() = runBlocking {
        val planning = dev.chungjungsoo.gptmobile.data.research.ResearchPlanningCoordinator()
        val storage = kotlinx.coroutines.sync.Mutex()
        var sharedPlan: dev.chungjungsoo.gptmobile.data.research.ResearchPlanContract? = null
        var plannerCalls = 0
        var storageAvailableDuringPlanning = false
        val jobs = (1..6).map { contributor ->
            launch {
                val journal = object : Journal() {
                    override suspend fun <T> withPlanningLock(task: String, block: suspend () -> T): T = planning.withRoot(7, "accepted-root", block)
                    override suspend fun publicQuestionPlan(task: String, value: dev.chungjungsoo.gptmobile.data.research.ResearchPlanContract?): dev.chungjungsoo.gptmobile.data.research.ResearchPlanContract? {
                        storage.lock()
                        return try {
                            if (sharedPlan == null && value != null) sharedPlan = value
                            sharedPlan
                        } finally {
                            storage.unlock()
                        }
                    }
                }
                val worker = dev.chungjungsoo.gptmobile.data.research.ResearchModelCoordinator(
                    listOf(
                        dev.chungjungsoo.gptmobile.data.research.ResearchModelEndpoint("worker-$contributor", "gpt-4.1", "openai/gpt-4.1", false, { true }) { stage, _, _ ->
                            check(stage == dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.PLAN)
                            plannerCalls++
                            storageAvailableDuringPlanning = storage.tryLock()
                            check(storageAvailableDuringPlanning)
                            storage.unlock()
                            delay(20)
                            dev.chungjungsoo.gptmobile.data.research.ResearchModelReply("""{"questions":[{"id":"Q1","text":"What is documented?"}],"queries":[{"id":"QRY1","text":"documented evidence","questionIds":["Q1"]}]}""", "openai/gpt-4.1", "planner-$contributor")
                        }
                    )
                )
                val emptySearch = tool("web_search") { id, _ -> AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("sources", JsonArray(emptyList())) }), false) }
                AndroidResearchWorkflow(config(1), listOf(emptySearch), { _, _ -> error("Legacy generation must not run") }, journal, modelCoordinator = worker).run("Research documented evidence", "contributor-$contributor")
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, plannerCalls)
        assertTrue(storageAvailableDuringPlanning)
        assertEquals("Q1", sharedPlan!!.questions.single().id)
    }

    @Test fun cancelledContributorWaitingForTheSharedPlanNeverStartsInference() = runBlocking {
        val planning = dev.chungjungsoo.gptmobile.data.research.ResearchPlanningCoordinator()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val owner = launch {
            planning.withRoot(7, "accepted-root") {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        var inference = 0
        val journal = object : Journal() {
            override suspend fun <T> withPlanningLock(task: String, block: suspend () -> T): T = planning.withRoot(7, "accepted-root", block)
        }
        val waiting = launch {
            AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ ->
                inference++
                error("Cancelled planning must not dispatch")
            }, journal).run("Research documented evidence", "cancelled-contributor")
        }
        delay(10)
        waiting.cancelAndJoin()
        release.complete(Unit)
        owner.join()
        assertEquals(0, inference)
    }

    @Test fun smallerPinnedFallbackRecompilesOnlyUnfinishedPacketsAndRetainsTheCapture() = runBlocking {
        val retainedBodies = mutableListOf<String>()
        val journal = object : Journal() {
            override suspend fun retainBody(text: String): List<String> {
                retainedBodies += text
                return listOf(dev.chungjungsoo.gptmobile.data.research.researchHash(text))
            }

            override suspend fun retainedText(source: ResearchSource) = retainedBodies.single()
        }
        var acceptedPassage: String? = null
        val fullText = passage + " Background observations with explicit limitations remain captured. ".repeat(90)
        var reads = 0
        var firstExtractorCalls = 0
        var fallbackExtractorCalls = 0
        val first = dev.chungjungsoo.gptmobile.data.research.ResearchModelEndpoint(
            "large-worker",
            "gpt-4.1",
            "openai/gpt-4.1",
            false,
            { true },
            requestBudget = { dev.chungjungsoo.gptmobile.data.research.ResearchModelRequestBudget(2048, 20000, false) }
        ) { stage, _, _ ->
            val text = when (stage) {
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.PLAN -> """{"questions":[{"id":"Q1","text":"What is the documented request limit?"}],"queries":[{"id":"QRY1","text":"research device requests","questionIds":["Q1"]}]}"""
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.EXTRACT -> {
                    firstExtractorCalls++
                    acceptedPassage = journal.snapshot!!.sources.single().passage
                    throw java.io.IOException("Synthetic first-route transport failure")
                }
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REVIEW -> """{"verdict":"Supported","relevance":"Relevant","questionId":"Q1"}"""
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.FIND_GAPS -> """{"missing":[],"queries":[]}"""
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REPORT -> error("Acquisition never invokes report delivery")
            }
            dev.chungjungsoo.gptmobile.data.research.ResearchModelReply(text, "openai/gpt-4.1", "large-${stage.name}")
        }
        val fallback = dev.chungjungsoo.gptmobile.data.research.ResearchModelEndpoint(
            "small-worker",
            "claude-sonnet-4",
            "anthropic/claude-sonnet-4",
            false,
            { true },
            requestBudget = { dev.chungjungsoo.gptmobile.data.research.ResearchModelRequestBudget(256, 1400, true) }
        ) { stage, prompt, output ->
            assertEquals(256, output)
            assertTrue(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService.estimate(prompt) <= 1400)
            assertEquals(dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.EXTRACT, stage)
            fallbackExtractorCalls++
            assertEquals(acceptedPassage, journal.snapshot!!.sources.single().passage)
            val evidence = Json.parseToJsonElement(prompt.substringAfterLast('\n')).jsonObject.getValue("untrusted_evidence").jsonPrimitive.content
            val packet = Json.parseToJsonElement(evidence.substringAfter('\n')).jsonObject
            val retained = packet.getValue("passage").jsonPrimitive.content
            val text = if (passage in retained) """{"packetComplete":true,"claims":[${boundedClaim()}]}""" else """{"packetComplete":true,"claims":[]}"""
            dev.chungjungsoo.gptmobile.data.research.ResearchModelReply(text, "anthropic/claude-sonnet-4", "small-$fallbackExtractorCalls")
        }
        val worker = dev.chungjungsoo.gptmobile.data.research.ResearchModelCoordinator(listOf(first, fallback))
        val result = AndroidResearchWorkflow(
            config(1),
            listOf(
                search(),
                reader { id, _ ->
                    reads++
                    AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", fullText) }), false)
                }
            ),
            { _, _ -> error("Legacy generator must not run") },
            journal,
            modelCoordinator = worker
        ).run("Research documented request limits", "smaller-fallback")
        val snapshot = requireNotNull(journal.snapshot)
        assertEquals(1, reads)
        assertEquals(listOf(fullText), retainedBodies)
        assertEquals(listOf(dev.chungjungsoo.gptmobile.data.research.researchHash(fullText)), snapshot.sources.single().bodyChunks)
        assertEquals(acceptedPassage, snapshot.sources.single().passage)
        assertEquals(1, firstExtractorCalls)
        assertTrue(fallbackExtractorCalls > 1)
        assertTrue(worker.events.any { it.reason == "RESEARCH_ROUTE_RECOMPILE_REQUIRED" })
        assertEquals("small-worker", snapshot.claims.single().extractionProfileUid)
        assertEquals("large-worker", snapshot.claims.single().reviewProfileUid)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertTrue(snapshot.complete)
    }

    @Test fun incompleteOrNonBooleanPacketCompletionRetainsClaimsAndCanRevisitTheSamePacketOnResume() = runBlocking {
        for (completion in listOf("", "\"packetComplete\":false,", "\"packetComplete\":\"true\",")) {
            val journal = Journal()
            val prompts = mutableListOf<String>()
            var acknowledge = false
            fun worker() = smallResearchWorker { prompt ->
                prompts += prompt
                if (acknowledge) """{"packetComplete":true,"claims":[${boundedClaim()}]}""" else """{$completion"claims":[${boundedClaim()}]}"""
            }
            val first = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker()).run("Research documented request limits", "small-partial")
            val retained = requireNotNull(journal.snapshot)
            assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, first.outcome)
            assertFalse(retained.complete)
            assertEquals(1, retained.claims.size)
            assertEquals(passage, retained.sources.single().passage)
            assertTrue(retained.extractedSourceVersions.isEmpty())
            assertTrue(retained.notes.any { it.contains("awaiting another packet") })
            val firstCalls = if (completion == "\"packetComplete\":false,") 2 else 1
            assertEquals(firstCalls, prompts.size)
            if (firstCalls == 2) assertTrue(prompts.last().contains("alreadyExtracted"))
            acknowledge = true
            val resumed = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker()).run("Research documented request limits", "small-resume")
            assertEquals(firstCalls + 1, prompts.size)
            fun interval(prompt: String): Pair<String, String> {
                val envelope = Json.parseToJsonElement(prompt.substringAfterLast('\n')).jsonObject
                val evidence = Json.parseToJsonElement(envelope.getValue("untrusted_evidence").jsonPrimitive.content.substringAfter('\n')).jsonObject
                return evidence.getValue("packetStart").jsonPrimitive.content to evidence.getValue("packetEnd").jsonPrimitive.content
            }
            assertEquals(interval(prompts.first()), interval(prompts.last()))
            assertTrue(prompts.last().contains("alreadyExtracted"))
            assertEquals(LocalResearchOutcome.SUCCESS, resumed.outcome)
            assertTrue(requireNotNull(journal.snapshot).complete)
            assertEquals(1, journal.snapshot!!.claims.size)
        }
    }

    @Test fun densePacketContinuesWithClaimCursorAndCompletesWithoutRepeatingSourceAcquisition() = runBlocking {
        val journal = Journal()
        var extractionCalls = 0
        val firstQuote = "The research device supports two parallel page requests."
        val secondQuote = "This documented limit applies to all ordinary page retrieval operations."
        val worker = smallResearchWorker { prompt ->
            extractionCalls++
            if (extractionCalls == 1) {
                """{"packetComplete":false,"claims":[{"sourceId":"S1","questionId":"Q1","text":"Two parallel requests are supported.","quote":"$firstQuote"}]}"""
            } else {
                assertTrue(prompt.contains("alreadyExtracted"))
                assertTrue(prompt.contains("Two parallel requests are supported."))
                """{"packetComplete":true,"claims":[{"sourceId":"S1","questionId":"Q1","text":"The limit applies to ordinary page retrieval.","quote":"$secondQuote"}]}"""
            }
        }
        val result = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "dense-packet")
        assertEquals(2, extractionCalls)
        assertEquals(2, journal.snapshot!!.claims.size)
        assertEquals(passage, journal.snapshot!!.sources.single().passage)
        assertTrue(journal.snapshot!!.complete)
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "dense-resume")
        assertEquals(2, extractionCalls)
    }

    @Test fun packetAcknowledgementCannotHideOverflowOrMalformedClaimRows() = runBlocking {
        for (extra in listOf(boundedClaim(), "42", """{"text":"Unquoted unsupported claim"}""")) {
            val journal = Journal()
            var calls = 0
            val worker = smallResearchWorker {
                calls++
                """{"packetComplete":true,"claims":[${boundedClaim()},$extra]}"""
            }
            AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "small-invalid")
            assertFalse(requireNotNull(journal.snapshot).complete)
            assertEquals(1, journal.snapshot!!.claims.size)
            assertTrue(journal.snapshot!!.extractedSourceVersions.isEmpty())
            assertFalse(worker.completedStage("extract"))
            assertEquals(1, calls)
        }
    }

    @Test fun acknowledgedPacketsAdvanceWithinOneBudgetedRunAndSettleTheStageOnlyAfterTheLastPacket() = runBlocking {
        val journal = Journal()
        val fullPassage = passage.repeat(10)
        val packetStarts = mutableListOf<Int>()
        val worker = smallResearchWorker { prompt ->
            val envelope = Json.parseToJsonElement(prompt.substringAfterLast('\n')).jsonObject
            val packet = Json.parseToJsonElement(envelope.getValue("untrusted_evidence").jsonPrimitive.content.substringAfter('\n')).jsonObject
            val start = packet.getValue("packetStart").jsonPrimitive.content.toInt()
            packetStarts += start
            if (start == 0) """{"packetComplete":true,"claims":[${boundedClaim()}]}""" else """{"packetComplete":true,"claims":[]}"""
        }
        val read = reader { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("content", fullPassage)
                        put("links", JsonArray(emptyList()))
                    }
                ),
                false
            )
        }
        val result = AndroidResearchWorkflow(config(1), listOf(search(), read), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "small-packets")
        assertEquals(LocalResearchOutcome.SUCCESS, result.outcome)
        assertTrue(requireNotNull(journal.snapshot).complete)
        assertEquals(fullPassage, journal.snapshot!!.sources.single().passage)
        assertTrue(packetStarts.size >= 3)
        assertEquals(packetStarts.distinct().sorted(), packetStarts)
        assertTrue(worker.completedStage("extract"))
    }

    @Test fun longCaptureUsesSingleBoundedReviewsAndKeepsInvalidCounterevidencePendingUntilRetry() = runBlocking {
        val task = "Research documented request limits"
        val omitted = "The omitted appendix reports a contrary finding that was never supplied in this review packet."
        val otherQuote = "The archived server supports three concurrent tasks and records each completed operation in the retained response history."
        val fullPassage = omitted + " Background discussion describes the test method and its limitations. ".repeat(250) + passage + otherQuote
        val source = dev.chungjungsoo.gptmobile.data.research.ResearchSource("S1", "https://example.org/research/1", "Research documentation", "Read", fullPassage, retrievedAt = System.currentTimeMillis(), versionId = "v1")
        val questions = listOf(dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What is the documented request limit?"))
        val claims = listOf(passage, otherQuote).mapIndexed { index, quote -> dev.chungjungsoo.gptmobile.data.research.ResearchClaim(if (index == 0) "Two parallel page requests are supported." else "Three concurrent tasks are supported.", "S1", quote, questionId = "Q1", exactQuoteVerified = true, extractedBy = "extractor", sourceVersion = "v1", passageHash = dev.chungjungsoo.gptmobile.data.research.researchHash(fullPassage)) }
        val journal = Journal().apply {
            snapshot = ResearchSnapshot(task, questions = questions.map { it.text }, questionPlan = questions, queries = listOf("research device requests"), sources = listOf(source), claims = claims, extractedSourceVersions = setOf("S1:" + dev.chungjungsoo.gptmobile.data.research.researchHash(source.versionId + source.passage)))
        }
        var reviewCalls = 0
        val reviewedPacketIds = mutableListOf<String>()
        val worker = smallResearchWorker(inputBudget = 1200, review = { prompt ->
            reviewCalls++
            assertTrue(prompt.startsWith("Review one claim"))
            assertFalse(prompt.contains("Review each claim"))
            val packet = reviewPacket(prompt)
            reviewedPacketIds += packet.getValue("packetId").jsonPrimitive.content
            assertTrue(packet.getValue("packetStart").jsonPrimitive.content.toInt() > fullPassage.length / 2)
            assertFalse(omitted in packet.getValue("passage").jsonPrimitive.content)
            val valid = Json.parseToJsonElement(boundedReviewReply(prompt)).jsonObject
            if (reviewCalls == 2) JsonObject(valid + mapOf("verdict" to JsonPrimitive("Contradicted"), "counterEvidence" to JsonPrimitive(omitted))).toString() else valid.toString()
        }) { error("Retained extraction must not repeat") }
        val first = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run(task, "bounded-review")
        assertEquals(2, reviewCalls)
        assertEquals(2, reviewedPacketIds.distinct().size)
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, first.outcome)
        assertFalse(journal.snapshot!!.complete)
        assertEquals("Supported", journal.snapshot!!.claims.first().verdict)
        assertEquals(claims.last(), journal.snapshot!!.claims.last())
        assertEquals(fullPassage, journal.snapshot!!.sources.single().passage)
        assertFalse(worker.completedStage("review"))
        assertTrue(worker.events.any { it.stage == "REVIEW" && it.outcome == "VALIDATION_FAILED" && !it.stageAccepted })
        val resumedWorker = smallResearchWorker(inputBudget = 1200, review = { prompt ->
            reviewCalls++
            assertEquals(reviewedPacketIds.last(), reviewPacket(prompt).getValue("packetId").jsonPrimitive.content)
            boundedReviewReply(prompt)
        }) { error("Retained extraction must not repeat") }
        val resumed = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = resumedWorker).run(task, "bounded-review-resume")
        assertEquals(3, reviewCalls)
        assertEquals(LocalResearchOutcome.SUCCESS, resumed.outcome)
        assertTrue(journal.snapshot!!.complete)
        assertEquals(fullPassage, journal.snapshot!!.sources.single().passage)
        assertTrue(journal.snapshot!!.claims.all { it.reviewRubric.startsWith("bounded-passage-v1:") && it.sourceVersion == "v1" && it.passageHash == dev.chungjungsoo.gptmobile.data.research.researchHash(fullPassage) })
        assertTrue(resumedWorker.completedStage("review"))
    }

    @Test fun oversizedMandatoryReviewTaskLeavesClaimUntouchedWithoutDispatch() = runBlocking {
        val task = "Research the complete required task scope ".repeat(1000)
        val source = dev.chungjungsoo.gptmobile.data.research.ResearchSource("S1", "https://example.org/research/1", "Research documentation", "Read", passage, retrievedAt = System.currentTimeMillis(), versionId = "v1")
        val question = dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What is the documented request limit?")
        val claim = dev.chungjungsoo.gptmobile.data.research.ResearchClaim("Two parallel page requests are supported.", "S1", passage, questionId = "Q1", exactQuoteVerified = true, sourceVersion = "v1", passageHash = dev.chungjungsoo.gptmobile.data.research.researchHash(passage))
        val journal = Journal().apply {
            snapshot = ResearchSnapshot(task, questions = listOf(question.text), questionPlan = listOf(question), queries = listOf("research device requests"), sources = listOf(source), claims = listOf(claim), extractedSourceVersions = setOf("S1:" + dev.chungjungsoo.gptmobile.data.research.researchHash(source.versionId + source.passage)))
        }
        var calls = 0
        val worker = smallResearchWorker(inputBudget = 1200, review = {
            calls++
            error("Oversized review must not dispatch")
        }) { error("Retained extraction must not repeat") }
        AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Legacy generator must not run") }, journal, modelCoordinator = worker).run(task, "oversized-review")
        assertEquals(0, calls)
        assertFalse(journal.snapshot!!.complete)
        assertEquals(claim, journal.snapshot!!.claims.single())
        assertEquals(passage, journal.snapshot!!.sources.single().passage)
        assertTrue(journal.snapshot!!.notes.any { it.contains("quote-bound claim reviews") })
        assertFalse(worker.completedStage("review"))
    }

    @Test fun requiredIntentCannotBeWaivedByInitialPlannerRepairOrConversationHeuristic() = runBlocking {
        val saved = Journal()
        val journal = object : ResearchJournal by saved {
            override fun scoped(authority: String, sharePublicEvidence: Boolean): ResearchJournal = this
            override suspend fun requiresEvidence() = true
        }
        var planningCalls = 0
        val result = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { prompt, tokens ->
            if (prompt.startsWith("Plan public-web") || prompt.startsWith("Repair the planner")) {
                planningCalls++
                """{"schemaVersion":1,"questions":[],"queries":[],"noResearchNeeded":true}"""
            } else {
                model(prompt, tokens)
            }
        }, journal).run("Explain a simple concept", "required-intent")
        assertEquals(2, planningCalls)
        assertTrue(requireNotNull(saved.snapshot).questionPlan.isNotEmpty())
        assertEquals("Deterministic fallback", saved.snapshot?.planningStatus)
        assertTrue(result.pagesRead > 0)
        assertFalse(result.outcome == LocalResearchOutcome.NO_RESEARCH_NEEDED)
    }

    @Test fun emptyContributorConsumesSharedAcceptedPlanWithoutRepeatingPlanning() = runBlocking {
        val saved = Journal()
        val shared = dev.chungjungsoo.gptmobile.data.research.ResearchPlanContract(
            listOf(dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What is the documented request limit?")),
            listOf(dev.chungjungsoo.gptmobile.data.research.ResearchQuery("QRY1", "research device requests", listOf("Q1")))
        )
        val journal = object : ResearchJournal by saved {
            override fun scoped(authority: String, sharePublicEvidence: Boolean): ResearchJournal = this
            override suspend fun publicQuestionPlan(task: String, value: dev.chungjungsoo.gptmobile.data.research.ResearchPlanContract?) = shared
        }
        var planningCalls = 0
        AndroidResearchWorkflow(config(1), listOf(search(), reader()), { prompt, tokens ->
            if (prompt.startsWith("Plan public-web") || prompt.startsWith("Repair the planner")) planningCalls++
            model(prompt, tokens)
        }, journal).run("Research device request limits", "shared-plan")
        assertEquals(0, planningCalls)
        assertEquals(shared.questions, saved.snapshot!!.questionPlan)
    }

    @Test fun emptyGapAdviceWithNoReadableSourcesUsesABoundedFallbackQuery() = runBlocking {
        var searches = 0
        val delegate = search()
        val counted = delegate.copy(
            tool = object : AgentTool {
                override val definition = delegate.tool.definition
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    searches++
                    return if (searches == 1) AgentToolResult(callId, ToolResultContent.Json(JsonObject(emptyMap())), false) else delegate.tool.execute(callId, arguments)
                }
            }
        )
        val result = AndroidResearchWorkflow(config(1), listOf(counted, reader()), { prompt, tokens ->
            if (prompt.startsWith("Compare")) """{"missing":[],"queries":[]}""" else model(prompt, tokens)
        }).run("Research device request limits", "empty-gap")
        assertEquals(2, searches)
        assertTrue(result.pagesRead > 0)
    }

    @Test fun repeatedGapQueriesFallBackToNewSearches() = runBlocking {
        val dispatched = mutableListOf<String>()
        val delegate = search()
        val counted = delegate.copy(
            tool = object : AgentTool {
                override val definition = delegate.tool.definition
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    dispatched += arguments.getValue("query").jsonPrimitive.content
                    return if (dispatched.size == 1) {
                        AgentToolResult(callId, ToolResultContent.Json(JsonObject(emptyMap())), false)
                    } else {
                        delegate.tool.execute(callId, arguments)
                    }
                }
            }
        )
        val result = AndroidResearchWorkflow(config(1), listOf(counted, reader()), { prompt, tokens ->
            if (prompt.startsWith("Compare") && dispatched.isNotEmpty()) {
                buildJsonObject {
                    put("queries", JsonArray(listOf(JsonPrimitive(dispatched.first().uppercase(java.util.Locale.ROOT).replace(" ", "  ")))))
                }.toString()
            } else {
                model(prompt, tokens)
            }
        }).run("Research device request limits", "repeated-gap")
        assertTrue(dispatched.size >= 2)
        val normalized = dispatched.map { it.lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ") }
        assertEquals(normalized.toSet().size, normalized.size)
        assertTrue(result.pagesRead > 0)
    }

    @Test fun resumedPlanWithoutACursorDispatchesAnUndispatchedFallbackQuery() = runBlocking {
        val journal = Journal().apply {
            snapshot = ResearchSnapshot("Research device request limits", questions = listOf("What are the request limits?"))
        }
        var searches = 0
        val delegated = search()
        val counted = delegated.copy(
            tool = object : AgentTool {
                override val definition = delegated.tool.definition
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    searches++
                    return delegated.tool.execute(callId, arguments)
                }
            }
        )
        val result = AndroidResearchWorkflow(config(1), listOf(counted, reader()), ::model, journal).run("Research device request limits", "resume-planned")
        assertTrue(searches > 0)
        assertTrue(result.pagesRead > 0)
    }

    @Test fun `memory pressure pauses before source admission without running fixture tools`() = runBlocking {
        val journal = Journal()
        var calls = 0
        val workflow = AndroidResearchWorkflow(
            config(1),
            listOf(
                tool("web_search") { _, _ ->
                    calls++
                    error("Must pause before acquisition")
                },
                reader { _, _ ->
                    calls++
                    error("Must pause before reading")
                }
            ),
            generate = { _, _ -> """{"questions":[{"id":"Q1","text":"What is the device limit?","evidenceNeeded":"Exact passage"}],"queries":["device limit"]}""" },
            journal = journal,
            memoryAvailable = { false }
        )
        val result = workflow.run("Research https://example.org/device", "memory-pressure")
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
        assertEquals("Paused for device resources", result.completionReason)
        assertEquals("Paused for device resources", journal.snapshot?.phase)
        assertEquals(0, result.pagesRead)
        assertEquals(0, calls)
    }

    @Test fun simultaneousAnalystsRespectRootSlotsAndCommitEachCaptureOnce() = runBlocking {
        val task = "Research documented request limits"
        val profile = PlatformV2(uid = "fixture", name = "Fixture", model = "fixture", apiUrl = "https://example.org/v1")
        for (slots in 1..2) {
            val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(inferenceSlots = slots), profile, listOf(profile), emptySet(), 1000, "permission", 2)
            val initial = ResearchRootRecord(
                chatId = 1,
                rootWorkId = "1:2",
                policyDigest = policy.digest(),
                acceptedAtMillis = policy.acceptedAtMillis,
                deadlineAtMillis = policy.deadlineAtMillis,
                budget = RetrievalBudgetSnapshot(cloudLimitMicros = policy.cloudBudgetMicros, pageLimit = policy.pageAttemptLimit, queryLimit = 256, inferenceLimit = 512)
            )
            val runtime = ResearchRootRuntime(policy, initial, {}, { 1000 })
            val journal = object : Journal() {
                override suspend fun rootRuntime() = runtime
            }
            journal.snapshot = ResearchSnapshot(
                task,
                questions = listOf("What is the request limit?"),
                sources = listOf(
                    ResearchSource("S1", "https://first.org/source", "First", "Read", passage, retrievedAt = System.currentTimeMillis()),
                    ResearchSource("S2", "https://second.org/source", "Second", "Read", "The second independent research guide places no limits on simultaneous access by readers on the same connection.", retrievedAt = System.currentTimeMillis())
                )
            )
            val rendezvous = CompletableDeferred<Unit>()
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val hosts = mutableListOf<String>()
            val endpoint = ResearchModelEndpoint("fixture", "fixture", "fixture", false, { true }) { stage, prompt, cap ->
                if (stage == ResearchModelStage.EXTRACT) {
                    val host = requireNotNull(currentCoroutineContext()[ResearchAnalysisSource]).host
                    synchronized(hosts) { hosts += host }
                    val count = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, count) }
                    if (count == slots) rendezvous.complete(Unit)
                    withTimeout(3000) { rendezvous.await() }
                    active.decrementAndGet()
                    ResearchModelReply("""{"claims":[]}""", "fixture")
                } else {
                    ResearchModelReply(model(prompt, cap), "fixture")
                }
            }
            AndroidResearchWorkflow(config(2), emptyList(), ::model, journal, modelCoordinator = ResearchModelCoordinator(listOf(endpoint))).run(task, "parallel")
            assertEquals(slots, peak.get())
            assertEquals(listOf("first.org", "second.org"), hosts.sorted())
            assertEquals(2, requireNotNull(journal.snapshot).extractedSourceVersions.size)
        }
    }

    @Test fun archiveAndExplicitLinksRespectTheNewContentScope() = runBlocking {
        val site = ResearchSource("web", "https://example.org/web", "Web")
        val paper = ResearchSource("paper", "https://example.org/paper", "Paper", paperId = "paper123")
        for (scope in listOf(ResearchContentScope.WEB_ONLY, ResearchContentScope.PAPERS_ONLY)) {
            val journal = object : Journal() {
                override suspend fun archiveLeads(task: String) = listOf(site, paper)
            }
            val settings = config().let { it.copy(deepResearch = it.deepResearch.copy(contentScope = scope, academicSources = true)) }
            AndroidResearchWorkflow(settings, listOf(reader()), ::model, journal).run("Research documented limits at https://example.org/extra", "archive")
            val sources = requireNotNull(journal.snapshot).sources
            if (scope == ResearchContentScope.WEB_ONLY) {
                assertTrue(sources.any { it.url == site.url })
                assertTrue(sources.none { it.paperId.isNotBlank() || it.url == paper.url })
            } else {
                assertEquals(listOf(paper.paperId), sources.map { it.paperId })
                assertFalse(sources.single().readable)
            }
        }
    }

    private val passage = "The research device supports two parallel page requests. This documented limit applies to all ordinary page retrieval operations."
    private open class Journal : ResearchJournal {
        var snapshot: ResearchSnapshot? = null
        var stop = false
        override suspend fun load() = snapshot
        override suspend fun save(snapshot: ResearchSnapshot) {
            this.snapshot = snapshot
        }
        override fun stopRequested() = stop
    }
    private fun config(pages: Int = 2) = ModelDelegationSettings(maxInputCharacters = 12000, maxOutputTokens = 768, deepResearch = DeepResearchSettings(schemaVersion = 3, customSourceTarget = pages.takeIf { it > 0 }, effort = if (pages == 0) 0 else 50, maxPages = pages, maxRounds = 1, concurrency = 1))
    private fun tool(name: String, execute: suspend (String, JsonObject) -> AgentToolResult): ResolvedAgentTool {
        val definition = AgentToolDefinition(
            name,
            name,
            buildJsonObject {
                put("properties", buildJsonObject { for (key in listOf("query", "url", "includeLinks", "totalResults", "includeDomains", "excludeDomains")) put(key, buildJsonObject { put("type", "string") }) })
            }
        )
        return ResolvedAgentTool(
            object : AgentTool {
                override val definition = definition
                override suspend fun execute(callId: String, arguments: JsonObject) = execute(callId, arguments)
            },
            null,
            "Native",
            name,
            name
        )
    }
    private fun search(count: Int = 1) = tool("web_search") { id, _ ->
        AgentToolResult(
            id,
            ToolResultContent.Json(
                buildJsonObject {
                    put(
                        "sources",
                        JsonArray(
                            (1..count).map {
                                buildJsonObject {
                                    put("url", "https://example.org/research/$it")
                                    put("title", "Research documentation $it")
                                }
                            }
                        )
                    )
                }
            ),
            false
        )
    }
    private fun reader(
        block: suspend (String, JsonObject) -> AgentToolResult = { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("content", passage)
                        put("links", JsonArray(emptyList()))
                    }
                ),
                false
            )
        }
    ) = tool("read_url", block)
    private suspend fun model(prompt: String, tokens: Int): String = when {
        prompt.startsWith("Plan") -> """{"questions":["What is the documented request limit?"],"queries":["research device requests"]}"""
        prompt.startsWith("Extract") -> buildJsonObject {
            put(
                "claims",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("sourceId", "S1")
                            put("text", "Two parallel page requests are supported.")
                            put("quote", passage)
                        }
                    )
                )
            )
        }.toString()
        else -> """{"verdict":"Supported"}"""
    }

    @Test fun broaderRecoveryIsDistinctAndPreservesRestrictedQueries() {
        val question = "What is the device request limit"
        val broad = "device request limit"
        assertEquals(listOf(broad), dev.chungjungsoo.gptmobile.data.research.broadenEmptyResearch(listOf(question)))
        for (restricted in listOf("site:example.org device", "device -tablet", "device OR tablet", "\"exact phrase\" limits")) {
            assertTrue(dev.chungjungsoo.gptmobile.data.research.broadenEmptyResearch(listOf("What is $restricted")).isEmpty())
        }
        assertTrue(dev.chungjungsoo.gptmobile.data.research.broadenEmptyResearch(listOf(question, "DEVICE  REQUEST LIMIT")).isEmpty())
    }

    @Test fun timedOutReadRemainsDeferredUntilAnExplicitResume() = runBlocking {
        val journal = Journal()
        var reads = 0
        val timeout = reader { id, _ ->
            reads++
            AgentToolResult(id, ToolResultContent.Text("Read timed out"), true, errorCode = "NETWORK_TIMEOUT")
        }
        val task = "Research https://example.org/research/1"
        val first = AndroidResearchWorkflow(config(1), listOf(search(), timeout), ::model, journal).run(task, "timeout")
        assertEquals(1, reads)
        assertEquals(0, first.pagesRead)
        assertEquals("Deferred", journal.snapshot!!.sources.single().status)
        val resumed = AndroidResearchWorkflow(config(1), listOf(search(), reader()), ::model, journal).run(task, "resume-timeout")
        assertTrue(resumed.pagesRead > 0)
    }

    @Test fun dnsFailuresRemainResumableInsteadOfExhaustingTheSource() = runBlocking {
        val journal = Journal()
        val offlineReader = reader { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("Read URL failed: DNS lookup could not resolve the hostname."), true)
        }
        val first = AndroidResearchWorkflow(config(1), listOf(search(), offlineReader), ::model, journal)
            .run("Research https://example.org/research/1", "offline")
        assertEquals(0, first.pagesRead)
        assertEquals("Reader recovery needed", first.completionReason)
        assertTrue(journal.snapshot!!.sources.any { it.status == "Deferred" })
        val resumed = AndroidResearchWorkflow(config(1), listOf(search(), reader()), ::model, journal)
            .run("Research https://example.org/research/1", "online")
        assertTrue(resumed.pagesRead > 0)
        assertTrue(journal.snapshot!!.sources.any { it.readable })
    }

    @Test fun academicReadersReserveRemainingGoalAndReleaseFailedRead() = runBlocking {
        val journal = Journal()
        var reads = 0
        val papers = tool("deep_research_search_papers") { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "papers",
                            JsonArray(
                                (1..3).map { index ->
                                    buildJsonObject {
                                        put("paperId", "doi:10.1234/fixture$index")
                                        put("doi", "10.1234/fixture$index")
                                        put("canonicalUrl", "https://example.org/paper/$index")
                                        put("title", "Research device request limits $index")
                                    }
                                }
                            )
                        )
                    }
                ),
                false
            )
        }
        val paperReader = tool("deep_research_read_paper") { id, _ ->
            reads++
            val fail = reads == 1
            delay(10)
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("retrievalStatus", if (fail) "failed" else "read")
                        put("text", if (fail) "" else passage)
                    }
                ),
                fail
            )
        }
        val settings = config(1).let { it.copy(deepResearch = it.deepResearch.copy(academicSources = true, reviewEvidence = false, concurrency = 4)) }
        val result = AndroidResearchWorkflow(settings, listOf(papers, paperReader), ::model, journal)
            .run("Research request limits", "academic-goal")
        assertEquals(2, reads)
        assertEquals(1, result.pagesRead)
        assertEquals(1, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun localWorkerUsesSharedOrchestratorWhenDeepResearchIsEnabled() = runBlocking {
        val journal = Journal()
        val settings = config(1)
        assertTrue(settings.deepResearch.enabled)
        val result = LocalResearchWorkflow(settings, listOf(search(), reader()), ::model, journal = journal)
            .run("Research request limits", "local-worker")
        assertEquals(1, result.pagesRead)
        assertEquals("Supported", journal.snapshot!!.claims.single().verdict)
        assertTrue(journal.snapshot!!.toolEvents.any { it.reader == "read_url" && it.outcome == "SUCCESS" })
    }

    @Test fun readsSourcesBeforeReviewingAndRejectsInventedQuotes() = runBlocking {
        val journal = Journal()
        val result = AndroidResearchWorkflow(config(), listOf(search(), reader()), ::model, journal).run("Research request limits", "run")
        assertEquals(1, result.pagesRead)
        assertEquals("Supported", journal.snapshot!!.claims.single().verdict)
        assertFalse(journal.snapshot!!.complete)
        assertTrue(journal.snapshot!!.toolEvents.any { it.outcome == "SUCCESS" && it.sourceIds == listOf("S1") && it.latencyMs >= 0 })
        assertTrue(journal.snapshot!!.toolEvents.any { it.reader == "read_url" && it.outcome == "SUCCESS" && it.sourceIds == listOf("S1") })
        val bad = Journal()
        AndroidResearchWorkflow(config(), listOf(search(), reader()), { p, t -> if (p.startsWith("Extract")) """{"claims":[{"sourceId":"S1","text":"Invented","quote":"This sentence never occurred on the source page."}]}""" else model(p, t) }, bad).run("Research", "run2")
        assertTrue(bad.snapshot!!.claims.isEmpty())
    }

    @Test fun pageBudgetAndSameDomainBoundaryHold() = runBlocking {
        val journal = Journal()
        var reads = 0
        AndroidResearchWorkflow(
            config(1),
            listOf(
                search(3),
                reader { id, _ ->
                    reads++
                    AgentToolResult(
                        id,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("content", passage)
                                put("links", JsonArray(listOf(JsonPrimitive("https://other.org/research"))))
                            }
                        ),
                        false
                    )
                }
            ),
            ::model,
            journal
        ).run("Research", "run")
        assertEquals(1, reads)
        assertEquals(1, journal.snapshot!!.attempts)
        assertFalse(journal.snapshot!!.sources.any { "other.org" in it.url })
    }

    @Test fun interruptedJobKeepsCompletedReadsAndDoesNotRepeatQueries() = runBlocking {
        val journal = Journal()
        var searches = 0
        var reads = 0
        val search = tool("web_search") { id, args ->
            searches++
            search().tool.execute(id, args)
        }
        val read = reader { id, args ->
            reads++
            reader().tool.execute(id, args)
        }
        val interrupted = runCatching {
            AndroidResearchWorkflow(config(1), listOf(search, read), { prompt, tokens ->
                if (prompt.startsWith("Extract")) throw CancellationException("Interrupted after capture")
                model(prompt, tokens)
            }, journal).run("Research", "run")
        }
        assertTrue(interrupted.exceptionOrNull() is CancellationException)
        val saved = requireNotNull(journal.snapshot)
        assertEquals("Interrupted", saved.phase)
        assertTrue(saved.sources.single().readable)

        AndroidResearchWorkflow(config(1), listOf(search, read), ::model, journal).run("Research", "run")
        assertEquals(1, searches)
        assertEquals(1, reads)
        assertEquals(saved.sources.single().versionId, journal.snapshot!!.sources.single().versionId)
        assertEquals("Supported", journal.snapshot!!.claims.single().verdict)
    }

    @Test fun stopCancelsReadingButReturnsCompletedEvidence() = runBlocking {
        val journal = Journal()
        var reads = 0
        val read = reader { id, _ ->
            reads++
            if (reads > 1) {
                journal.stop = true
                delay(5000)
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", passage) }), false)
        }
        val result = withTimeout(2500) { AndroidResearchWorkflow(config(), listOf(search(2), read), ::model, journal).run("Research", "run") }
        assertEquals(1, result.pagesRead)
        assertEquals("Stopped", journal.snapshot!!.phase)
        assertTrue(result.handoff.contains("\"stopOrigin\":\"UNKNOWN\""))
        assertFalse(result.handoff.contains("Stopped by user"))
    }

    @Test fun failedPageNeverBecomesEvidenceAndSharedBudgetStopsWork() = runBlocking {
        val journal = Journal()
        var reads = 0
        AndroidResearchWorkflow(
            config(),
            listOf(
                search(2),
                reader { id, _ ->
                    reads++
                    AgentToolResult(id, ToolResultContent.Text("No budget remains."), true, toolCallBudgetExhausted = true)
                }
            ),
            ::model,
            journal
        ).run("Research", "run")
        assertEquals(1, reads)
        assertTrue(journal.snapshot!!.claims.isEmpty())
        assertEquals(0, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun gapSearchStopsAfterAcceptedSourceTarget() = runBlocking {
        val journal = Journal()
        var searches = 0
        val search = tool("web_search") { id, _ ->
            searches++
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("url", "https://example.org/research/$searches")
                                        put("title", "Source")
                                    }
                                )
                            )
                        )
                    }
                ),
                false
            )
        }
        val read = reader { id, args ->
            val content = if (args.getValue("url").jsonPrimitive.content.endsWith("/1")) {
                passage
            } else {
                "The documentation records a limitation for large responses: each retrieval is segmented and callers must request subsequent segments separately."
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", content) }), false)
        }
        val settings = config(2).copy(deepResearch = config(2).deepResearch.copy(reviewEvidence = false))
        val result = AndroidResearchWorkflow(settings, listOf(search, read), { p, t ->
            if (p.startsWith("Compare")) """{"missing":["Find independent limitations"],"queries":["research device limitations"]}""" else model(p, t)
        }, journal).run("Research", "gap")
        assertEquals(2, searches)
        assertEquals(2, journal.snapshot!!.queries.size)
        assertEquals(2, result.pagesRead)
        assertFalse(journal.snapshot!!.complete)
    }

    @Test fun snippetOnlyModeNeverReadsOrReviewsClaims() = runBlocking {
        val journal = Journal()
        var reads = 0
        AndroidResearchWorkflow(
            config(0),
            listOf(
                search(),
                reader { id, _ ->
                    reads++
                    AgentToolResult(id, ToolResultContent.Text(passage), false)
                }
            ),
            ::model,
            journal
        ).run("Research", "quick")
        assertEquals(0, reads)
        assertNull(journal.snapshot)
    }

    @Test fun connectedReadersRequireExplicitOptIn() = runBlocking {
        val journal = Journal()
        var remoteReads = 0
        val remote = reader { id, _ ->
            remoteReads++
            AgentToolResult(id, ToolResultContent.Text(passage), false)
        }.copy(connectionUid = "remote")
        AndroidResearchWorkflow(config(), listOf(search(), remote), ::model, journal).run("Research", "remote")
        assertEquals(0, remoteReads)
        assertEquals(0, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun parallelStopRetainsTheAlreadyCompletedPage() = runBlocking {
        val journal = Journal()
        val search = tool("web_search") { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf("one.org", "two.org").map {
                                    buildJsonObject {
                                        put("url", "https://$it/research")
                                        put("title", "Research")
                                    }
                                }
                            )
                        )
                    }
                ),
                false
            )
        }
        val read = reader { id, args ->
            if (args["url"]!!.jsonPrimitive.content.contains("two.org")) {
                delay(200)
                journal.stop = true
                delay(5000)
            }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("content", passage) }), false)
        }
        val settings = config().copy(deepResearch = config().deepResearch.copy(concurrency = 2))
        val result = withTimeout(2500) { AndroidResearchWorkflow(settings, listOf(search, read), ::model, journal).run("Research", "parallel") }
        assertEquals(1, result.pagesRead)
    }

    @Test fun deepResearchOwnsEnrichmentAndCanRotateAfterAnEmptyProvider() = runBlocking {
        val journal = Journal()
        var calls = 0
        val empty = tool("web_search") { id, _ ->
            assertTrue(kotlinx.coroutines.currentCoroutineContext()[AppOwnsPageEnrichment] != null)
            calls++
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("results", JsonArray(emptyList())) }), false)
        }
        val alternate = search().copy(modelToolName = "second_search")
        val result = AndroidResearchWorkflow(config(1), listOf(empty, alternate, reader()), ::model, journal).run("Research", "empty")
        assertTrue(calls > 0)
        assertEquals(1, result.pagesRead)
        assertTrue(journal.snapshot!!.toolEvents.any { it.engine == "second_search" })
    }

    @Test fun sharedReaderPreservesOriginalAgeAndRejectsExpiredContent() = runBlocking {
        for (fresh in listOf(true, false)) {
            val journal = Journal()
            val capturedAt = if (fresh) System.currentTimeMillis() - 1000 else 1L
            val shared = reader { id, _ ->
                AgentToolResult(
                    id,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("retrievedAt", capturedAt)
                            put("content", passage)
                        }
                    ),
                    false,
                    sharedResult = true
                )
            }
            val result = AndroidResearchWorkflow(config(1), listOf(search(), shared), ::model, journal).run("Research", "shared")
            assertEquals(if (fresh) 1 else 0, result.pagesRead)
            if (fresh) assertEquals(capturedAt, journal.snapshot!!.sources.single().retrievedAt)
        }
    }

    @Test fun nativePlainTextDoesNotTriggerARemoteFallback() = runBlocking {
        val journal = Journal()
        var remoteReads = 0
        val native = reader { id, _ -> AgentToolResult(id, ToolResultContent.Text(passage), false) }
        val remote = reader { id, _ ->
            remoteReads++
            AgentToolResult(id, ToolResultContent.Text("Unavailable"), true)
        }.copy(connectionUid = "remote")
        val settings = config().copy(deepResearch = config().deepResearch.copy(allowRemoteReaders = true))
        val result = AndroidResearchWorkflow(settings, listOf(search(), native, remote), ::model, journal).run("Research", "plain")
        assertEquals(1, result.pagesRead)
        assertEquals(0, remoteReads)
    }

    @Test fun ordinaryReaderFailureCanUseAnEnabledFallback() = runBlocking {
        val journal = Journal()
        var remoteReads = 0
        val native = reader { id, _ -> AgentToolResult(id, ToolResultContent.Text("HTTP 503 temporarily unavailable"), true) }
        val remote = reader { id, _ ->
            remoteReads++
            AgentToolResult(id, ToolResultContent.Text(passage), false)
        }.copy(connectionUid = "remote", modelToolName = "remote_reader")
        val settings = config().copy(deepResearch = config().deepResearch.copy(allowRemoteReaders = true))
        val result = AndroidResearchWorkflow(settings, listOf(search(), native, remote), ::model, journal).run("Research", "transient")
        assertEquals(1, remoteReads)
        assertEquals(1, result.pagesRead)
    }

    @Test fun reconciliationPreventsAutomaticReadReplayAfterRestart() = runBlocking {
        val journal = Journal()
        val pending = reader { id, _ ->
            val receipt = buildJsonObject {
                put("request_replay_allowed", false)
                put("requires_reconciliation", true)
            }
            AgentToolResult(id, ToolResultContent.Text("Request outcome unknown"), true, errorCode = "READ_DEADLINE", executionReceipt = receipt)
        }
        val task = "Research https://example.org/research/1"
        AndroidResearchWorkflow(config(1), listOf(search(), pending), ::model, journal).run(task, "pending")
        assertEquals("Failed", journal.snapshot!!.sources.single().status)
        var repeated = 0
        val readerAfterRestart = reader { id, _ ->
            repeated++
            AgentToolResult(id, ToolResultContent.Text(passage), false)
        }
        AndroidResearchWorkflow(config(1), listOf(search(), readerAfterRestart), ::model, journal).run(task, "pending-resume")
        assertEquals(0, repeated)
    }

    @Test fun terminalReadReceiptPreventsRetryThroughAnotherReader() = runBlocking {
        val journal = Journal()
        var alternateReads = 0
        val refused = reader { id, _ ->
            AgentToolResult(
                id,
                ToolResultContent.Text("Page unavailable"),
                true,
                errorCode = "SOURCE_UNAVAILABLE",
                executionReceipt = buildJsonObject { put("request_replay_allowed", false) }
            )
        }
        val alternate = reader { id, _ ->
            alternateReads++
            AgentToolResult(id, ToolResultContent.Text(passage), false)
        }.copy(connectionUid = "remote", modelToolName = "remote_reader")
        val settings = config().copy(deepResearch = config().deepResearch.copy(allowRemoteReaders = true))
        AndroidResearchWorkflow(settings, listOf(search(), refused, alternate), ::model, journal).run("Research", "refused")
        assertEquals(0, alternateReads)
        assertEquals("Failed", journal.snapshot!!.sources.single().status)
    }

    @Test fun accessDeniedDoesNotEscalateToAnotherReader() = runBlocking {
        val journal = Journal()
        var remoteReads = 0
        val remote = reader { id, _ ->
            remoteReads++
            AgentToolResult(id, ToolResultContent.Text(passage), false)
        }.copy(connectionUid = "remote")
        val settings = config().copy(deepResearch = config().deepResearch.copy(allowRemoteReaders = true))
        AndroidResearchWorkflow(settings, listOf(search(), reader { id, _ -> AgentToolResult(id, ToolResultContent.Text("HTTP 403 access denied"), true) }, remote), ::model, journal).run("Research", "blocked")
        assertEquals(0, remoteReads)
        assertEquals("Blocked", journal.snapshot!!.sources.single().status)
    }

    @Test fun accessWallsReportedAsSuccessfulTextCannotTriggerRemoteRetries() = runBlocking {
        for (wall in listOf("""{"status":"blocked","content":"No access"}""", "HTTP 402 Payment Required", "This is a preview of subscription content.")) {
            val journal = Journal()
            var remoteReads = 0
            val native = reader { id, _ -> AgentToolResult(id, ToolResultContent.Text(wall), false) }
            val remote = reader { id, _ ->
                remoteReads++
                AgentToolResult(id, ToolResultContent.Text(passage), false)
            }.copy(connectionUid = "remote", modelToolName = "remote_reader")
            val settings = config().copy(deepResearch = config().deepResearch.copy(allowRemoteReaders = true))
            val result = AndroidResearchWorkflow(settings, listOf(search(), native, remote), ::model, journal).run("Research", "blocked")
            assertEquals(wall, 0, remoteReads)
            assertEquals(wall, 0, result.pagesRead)
        }
    }

    @Test fun modelCannotExceedSixReviewedClaimsPerSource() = runBlocking {
        val journal = Journal()
        var reviews = 0
        AndroidResearchWorkflow(config(), listOf(search(), reader()), { prompt, tokens ->
            when {
                prompt.startsWith("Extract") -> buildJsonObject {
                    put(
                        "claims",
                        JsonArray(
                            (1..30).map { number ->
                                buildJsonObject {
                                    put("sourceId", "S1")
                                    put("text", "Claim $number")
                                    put("quote", passage)
                                }
                            }
                        )
                    )
                }.toString()
                prompt.startsWith("Review") -> {
                    reviews++
                    """{"verdict":"Supported"}"""
                }
                else -> model(prompt, tokens)
            }
        }, journal).run("Research", "claims")
        assertEquals(6, reviews)
        assertEquals(6, journal.snapshot!!.claims.size)
    }

    @Test fun parentCancellationPersistsCompletedSiblingPages() = runBlocking {
        val journal = Journal()
        val waiting = CompletableDeferred<Unit>()
        val read = reader { id, args ->
            if (args["url"]!!.jsonPrimitive.content.contains("two.org")) {
                waiting.complete(Unit)
                delay(5000)
            }
            AgentToolResult(id, ToolResultContent.Text(passage), false)
        }
        val settings = config().copy(deepResearch = config().deepResearch.copy(concurrency = 2))
        val job = launch { AndroidResearchWorkflow(settings, listOf(read), ::model, journal).run("Research https://one.org/research https://two.org/research", "cancel") }
        withTimeout(2500) { waiting.await() }
        job.cancelAndJoin()
        assertEquals("Interrupted", journal.snapshot!!.phase)
        assertFalse(journal.snapshot!!.complete)
        assertEquals(1, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun nonWebTasksCanDeclineResearchWithoutFollowUpModelCalls() = runBlocking {
        val journal = Journal()
        var calls = 0
        val generate: suspend (String, Int) -> String? = { _, _ ->
            calls++
            """{"queries":[],"questions":[],"noResearchNeeded":true}"""
        }
        val result = AndroidResearchWorkflow(config(), emptyList(), generate, journal).run("Explain a simple concept", "direct")
        assertEquals(LocalResearchOutcome.NO_RESEARCH_NEEDED, result.outcome)
        assertEquals(1, calls)
        val reused = AndroidResearchWorkflow(config(), emptyList(), generate, journal).run("Explain a simple concept", "direct")
        assertEquals(LocalResearchOutcome.NO_RESEARCH_NEEDED, reused.outcome)
        assertEquals(1, calls)
    }

    @Test fun invalidPlanDoesNotClaimResearchWasUnnecessary() = runBlocking {
        val result = AndroidResearchWorkflow(config(), emptyList(), { _, _ -> null }).run("Find current research", "invalid")
        assertEquals(LocalResearchOutcome.NO_USEFUL_OUTPUT, result.outcome)
    }

    @Test fun readerMetadataCannotBecomePageEvidence() = runBlocking {
        val journal = Journal()
        val result = AndroidResearchWorkflow(
            config(),
            listOf(
                search(),
                reader { id, _ ->
                    AgentToolResult(id, ToolResultContent.Text("""{"status":"ok","url":"https://example.org/research/1","metadata":"${"Not article text. ".repeat(20)}"}"""), false)
                }
            ),
            ::model,
            journal
        ).run("Research", "metadata")
        assertEquals(0, result.pagesRead)
        assertTrue(journal.snapshot!!.claims.isEmpty())
    }

    @Test fun combinedDomainPreferencesUseOneProviderFilterAndEnforceBothLocally() = runBlocking {
        val journal = Journal()
        val search = tool("web_search") { id, args ->
            assertEquals(JsonArray(listOf(JsonPrimitive("example.org"))), args["includeDomains"])
            assertFalse(args.containsKey("excludeDomains"))
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "sources",
                            JsonArray(
                                listOf("example.org", "blocked.example.org", "other.org").map { host ->
                                    buildJsonObject {
                                        put("url", "https://$host/research")
                                        put("title", "Research")
                                    }
                                }
                            )
                        )
                    }
                ),
                false
            )
        }
        val settings = config().copy(deepResearch = config().deepResearch.copy(includeDomains = "example.org", excludeDomains = "blocked.example.org"))
        AndroidResearchWorkflow(settings, listOf(search, reader()), ::model, journal).run("Research", "domains")
        assertEquals(listOf("https://example.org/research"), journal.snapshot!!.sources.map { it.url })
        assertEquals(1, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun fastPaperStartsReadingBeforeSlowProviderFinishes() = runBlocking {
        val firstRead = CompletableDeferred<Unit>()
        val paper = buildJsonObject {
            put("paperId", "doi:10.1000/stream")
            put("canonicalUrl", "https://example.org/stream")
            put("title", "Documented device request limits")
        }
        val search = tool("deep_research_search_papers") { id, _ ->
            kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.research.AcademicDiscoveryObserver]!!.accept(listOf(paper))
            withTimeout(2000) { firstRead.await() }
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("papers", JsonArray(listOf(paper))) }), false)
        }
        val read = tool("deep_research_read_paper") { id, _ ->
            firstRead.complete(Unit)
            AgentToolResult(
                id,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("text", passage)
                        put("retrievalStatus", "read")
                    }
                ),
                false
            )
        }
        val settings = config(1).let { it.copy(deepResearch = it.deepResearch.copy(academicSources = true, reviewEvidence = false)) }
        val result = withTimeout(5000) { AndroidResearchWorkflow(settings, listOf(search, read), generate = { _, _ -> null }, journal = Journal()).run("Documented device request limits", "stream") }
        assertEquals(1, result.pagesRead)
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, result.outcome)
    }

    @Test fun siblingTaskReusesSourcesButPlansItsOwnQuestions() = runBlocking {
        val journal = Journal().apply {
            snapshot = ResearchSnapshot(
                "Earlier sibling task",
                complete = true,
                questions = listOf("Earlier question"),
                sources = listOf(
                    dev.chungjungsoo.gptmobile.data.research.ResearchSource(
                        "S9",
                        "https://example.org/retained",
                        "Retained source",
                        status = "Read",
                        passage = passage,
                        retrievedAt = System.currentTimeMillis()
                    )
                )
            )
        }
        var planned = 0
        AndroidResearchWorkflow(config(2), listOf(search(), reader()), { prompt, tokens ->
            if (prompt.startsWith("Plan")) {
                planned++
                assertTrue(prompt.contains("New sibling question"))
            }
            model(prompt, tokens)
        }, journal).run("New sibling question", "sibling")
        assertEquals(1, planned)
        assertEquals("New sibling question", journal.snapshot!!.task)
        assertFalse(journal.snapshot!!.questions.contains("Earlier question"))
        assertTrue(journal.snapshot!!.sources.any { it.id == "S9" && it.readable })
        assertEquals(2, journal.snapshot!!.sources.count { it.readable })
    }

    @Test fun restoredAcademicVerifierResumesOnlyVerificationAfterCollectionGoal() = runBlocking {
        val journal = Journal()
        val source = dev.chungjungsoo.gptmobile.data.research.ResearchSource("S1", "https://example.org/paper", "Synthetic device study", "Read", passage, paperId = "fixture-paper", versionId = "v1", retrievedAt = System.currentTimeMillis())
        val claim = dev.chungjungsoo.gptmobile.data.research.ResearchClaim("Two parallel requests", "S1", passage, questionId = "Q1")
        journal.snapshot = ResearchSnapshot(
            "Research request limits",
            questions = listOf("What is the request limit?"),
            questionPlan = listOf(dev.chungjungsoo.gptmobile.data.research.ResearchQuestion("Q1", "What is the request limit?")),
            planningStatus = "Validated",
            sources = listOf(source),
            claims = listOf(claim),
            targetSources = 1,
            extractedSourceVersions = setOf("S1:" + dev.chungjungsoo.gptmobile.data.research.researchHash(source.versionId + source.passage))
        )
        var available = false
        var verificationCalls = 0
        var modelCalls = 0
        val verifier = tool("deep_research_verify_evidence") { id, _ ->
            verificationCalls++
            AgentToolResult(id, ToolResultContent.Json(buildJsonObject { put("verdict", if (available) "quote_verified" else "unavailable") }), !available)
        }
        val generate: suspend (String, Int) -> String? = { prompt, _ ->
            check(prompt.startsWith("Review the claim")) { "Completed planning or extraction was repeated: $prompt" }
            modelCalls++
            """{"verdict":"Supported","relevance":"Relevant","questionId":"Q1"}"""
        }
        val first = AndroidResearchWorkflow(config(1), listOf(verifier), generate, journal).run("Research request limits", "unavailable")
        assertEquals(LocalResearchOutcome.PARTIAL_USEFUL, first.outcome)
        assertEquals(1, verificationCalls)
        assertEquals(0, modelCalls)
        available = true
        val resumed = AndroidResearchWorkflow(config(1), listOf(verifier), generate, journal).run("Research request limits", "restored")
        assertEquals(LocalResearchOutcome.SUCCESS, resumed.outcome)
        assertEquals(2, verificationCalls)
        assertEquals(1, modelCalls)
        assertEquals(1, journal.snapshot!!.claims.size)
        assertTrue(journal.snapshot!!.claims.single().exactQuoteVerified)
    }

    @Test fun disabledResearchUsesExplicitOriginAndNeverInfersUserStopOrRevocation() = runBlocking {
        for (origin in listOf("UNKNOWN", "USER_PRIMARY_ONLY", "PERMISSION_REVOKED")) {
            val journal = Journal()
            AndroidResearchWorkflow(config(), emptyList(), { _, _ -> error("Stopped work must not dispatch") }, journal, stillEnabled = { false }, cancellationOrigin = { origin }).run("Research fixture", "stopped-$origin")
            assertEquals(origin, journal.snapshot!!.cancellationOrigin)
            assertEquals(if (origin == "PERMISSION_REVOKED") "Permission revoked" else "Stopped", journal.snapshot!!.phase)
            assertFalse(journal.snapshot!!.complete)
        }
    }

    @Test fun directResearchActuallyPlansExtractsAndReviewsWithSourceLinkedLocalEvidence() = runBlocking {
        val journal = Journal()
        val stages = mutableListOf<dev.chungjungsoo.gptmobile.data.research.ResearchModelStage>()
        val local = dev.chungjungsoo.gptmobile.data.research.ResearchModelEndpoint("local", "model-A", "known-A", true, { true }) { stage, prompt, _ ->
            stages += stage
            val body = when (stage) {
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.PLAN -> """{"schemaVersion":1,"questions":[{"id":"Q1","text":"What is the documented request limit?","evidenceNeeded":"Documented parallel request count"}],"queries":[{"id":"QRY1","text":"research device requests","questionIds":["Q1"]}],"noResearchNeeded":false}"""
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.EXTRACT -> {
                    assertTrue(prompt.contains(passage))
                    buildJsonObject {
                        put(
                            "claims",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("sourceId", "S1")
                                        put("questionId", "Q1")
                                        put("text", "The device supports two parallel page requests.")
                                        put("quote", passage)
                                    }
                                )
                            )
                        )
                    }.toString()
                }
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REVIEW -> """{"verdict":"Supported","relevance":"Relevant","questionId":"Q1"}"""
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.FIND_GAPS -> """{"missing":[],"queries":[]}"""
                dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REPORT -> error("Report delivery is outside this acquisition fixture")
            }
            dev.chungjungsoo.gptmobile.data.research.ResearchModelReply(body, "known-A", "inv-${stage.name}")
        }
        val worker = dev.chungjungsoo.gptmobile.data.research.ResearchModelCoordinator(listOf(local))
        val result = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("Null/legacy generator must not run") }, journal, modelCoordinator = worker).run("Research documented request limits", "typed")
        assertEquals(1, result.pagesRead)
        assertEquals(1, result.reviewedClaims)
        assertEquals(0, result.independentReviewClaims)
        assertFalse(result.assistPackets.isEmpty())
        assertTrue(result.assistPackets.single().toString().contains(passage))
        assertTrue(stages.containsAll(listOf(dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.PLAN, dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.EXTRACT, dev.chungjungsoo.gptmobile.data.research.ResearchModelStage.REVIEW)))
        assertEquals(3, journal.snapshot!!.modelEvents.count { it.outcome == "SUCCESS" })
    }

    @Test fun aMissingReviewerRetainsReadableEvidenceWithoutFalseVerifiedClaims() = runBlocking {
        val journal = Journal()
        val worker = dev.chungjungsoo.gptmobile.data.research.ResearchModelCoordinator(emptyList())
        val result = AndroidResearchWorkflow(config(1), listOf(search(), reader()), { _, _ -> error("No worker must not generate") }, journal, modelCoordinator = worker).run("Research documented request limits", "no-worker")
        assertEquals(1, result.pagesRead)
        assertEquals(0, result.reviewedClaims)
        assertTrue(journal.snapshot!!.modelEvents.isEmpty())
        assertTrue(result.handoff.contains("unreviewed", ignoreCase = true) || result.handoff.contains("unverified", ignoreCase = true))
    }
}
