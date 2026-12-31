package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule
import dev.chungjungsoo.gptmobile.data.diagnostics.ReportFeature
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAssistedSearchTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun instantBackupIsSkippedForFastQualifiedEvidenceAndStartsForSlowOrInsufficientEvidence() = kotlinx.coroutines.test.runTest {
        val qualified = kotlinx.coroutines.CompletableDeferred(true)
        assertFalse(AppAssistedSearch.instantBackupNeeded(qualified) { 900L })
        assertEquals(0L, testScheduler.currentTime)

        val insufficient = kotlinx.coroutines.CompletableDeferred(false)
        assertTrue(AppAssistedSearch.instantBackupNeeded(insufficient) { 900L })
        assertEquals(0L, testScheduler.currentTime)

        val slow = kotlinx.coroutines.CompletableDeferred<Boolean>()
        assertTrue(AppAssistedSearch.instantBackupNeeded(slow) { 900L })
        assertEquals(100L, testScheduler.currentTime)
        assertFalse(slow.isCancelled)

        assertFalse(AppAssistedSearch.instantBackupNeeded(slow) { 0L })
        assertEquals(100L, testScheduler.currentTime)
        slow.complete(true)
        assertFalse(AppAssistedSearch.instantBackupNeeded(slow) { 900L })

        val pending = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val expires = testScheduler.currentTime + 35L
        assertFalse(AppAssistedSearch.instantBackupNeeded(pending) { (expires - testScheduler.currentTime).coerceAtLeast(0L) })
        assertEquals(expires, testScheduler.currentTime)
        assertFalse(pending.isCancelled)
    }

    @Test fun instantPageWavesShareOneMonotonicDeadline() {
        var now = 10_000_000_000L
        val deadline = AppAssistedSearch.InstantPageDeadline { now }
        assertEquals(900L, deadline.remainingMillis())
        assertEquals(600L, deadline.readWindowMillis())
        now += 450_000_000L
        assertEquals(450L, deadline.remainingMillis())
        assertEquals(450L, deadline.readWindowMillis())
        now += 400_000_000L
        assertEquals(50L, deadline.readWindowMillis())
        now += 100_000_000L
        assertEquals(0L, deadline.remainingMillis())
        assertEquals(0L, deadline.readWindowMillis())
    }

    @Test fun instantPagePairNeverExpandsConservedOrRequiredVerificationWork() {
        val task = "Who is the current mayor of Toronto?"
        val sources = listOf("https://first.example/article", "https://second.example/article").map { url ->
            buildJsonObject {
                put("url", url)
                put("title", "Toronto mayor")
            }
        }
        val instant = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
        val contract = dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract.resolve(task, instant, sources)
        assertEquals(1, instant.parallelism)
        assertEquals(2, instant.pageParallelism)
        assertFalse(AppAssistedSearch.instantPagePairAllowed(task, instant, contract, sources, 1))
        assertFalse(AppAssistedSearch.instantPagePairAllowed(task, instant, contract.copy(requiresCorroboration = true), sources, 2))
        assertFalse(AppAssistedSearch.instantPagePairAllowed(task, instant, contract, listOf(sources.first(), sources.first()), 2))
        val conserved = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT, rules = dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules(conserve = true)))
        assertEquals(1, conserved.pageParallelism)
        assertFalse(AppAssistedSearch.instantPagePairAllowed(task, conserved, contract, sources, 2))
    }

    @Test fun currentNewsTriggersSearchWithoutRequiringAMagicPhrase() {
        listOf("Latest news in Toronto", "What's happening in Toronto?", "Current weather in Toronto", "News today").forEach {
            assertTrue(it, AppAssistedSearch.requested(it))
        }
        listOf("Test", "History of France", "Explain how a search engine works", "Latest news in Toronto, without browsing", "Don't search online").forEach {
            assertFalse(it, AppAssistedSearch.requested(it))
        }
    }

    @Test fun currentPublicFactsEnterTheInstantEvidenceShortcut() {
        for (task in listOf("Who is the current mayor of Toronto?", "What is the latest version of Android?")) {
            val messages = listOf(MessageV2(content = task, platformType = null))
            assertTrue(task, AppAssistedSearch.requested(task))
            assertTrue(task, AppAssistedSearch.instantCandidate(messages))
        }
        for (task in listOf(
            "Who is the current mayor of Toronto? Do not search online.",
            "What is the latest version of Android and compare it to iOS?",
            "What is the latest version in my repo?",
            "What is the current dose of this medication?"
        )) {
            assertFalse(task, AppAssistedSearch.instantCandidate(listOf(MessageV2(content = task, platformType = null))))
        }
        val contextual = listOf("Use my saved files", "What is the latest version of Android?").map { MessageV2(content = it, platformType = null) }
        assertFalse(AppAssistedSearch.instantCandidate(contextual))
    }

    @Test fun freeTextInstructionsDoNotDemandVerificationForEveryQuestion() {
        val prompt = freeTextSystemPrompt("Keep answers short.")
        assertTrue(prompt.startsWith("Keep answers short."))
        assertTrue(prompt.contains("For general knowledge, answer normally"))
        assertFalse(prompt.contains("Native tools"))
        assertFalse(prompt.contains("If evidence is absent, state what could not be verified"))
    }

    @Test fun ellipticalFollowupKeepsTheTaskBearingQuestion() {
        val question = AppAssistedSearch.question(listOf(MessageV2(content = "What is the current status of the Orion launch?", platformType = null), MessageV2(content = "Search online and find out", platformType = null)))
        assertTrue(question.contains("Orion launch"))
        assertTrue(AppAssistedSearch.requested("Search online and find out"))
        assertFalse(AppAssistedSearch.requested("Explain how a search engine works"))
        assertTrue(AppAssistedSearch.inventoryRequest("List all the tools you have"))
    }

    @Test fun lifeStatusQuestionsUseFreshEvidenceAndRespectOfflineRequests() {
        listOf("Is Hulk Hogan dead?", "Is this actor still alive?", "Did Hulk Hogan die?").forEach {
            assertTrue(it, AppAssistedSearch.requested(it))
        }
        assertFalse(AppAssistedSearch.requested("Is Hulk Hogan dead? Don't search online"))
        assertFalse(AppAssistedSearch.requested("Explain dead code elimination"))
    }

    @Test fun tellMeKeepsTheOriginalQuestionAcrossSearchFollowups() {
        val messages = listOf("Is Hulk Hogan dead?", "search the web", "tell me").map { MessageV2(content = it, platformType = null) }
        assertTrue(AppAssistedSearch.requested(messages))
        assertEquals("Is Hulk Hogan dead?", AppAssistedSearch.question(messages))
        assertFalse(AppAssistedSearch.requested(listOf(MessageV2(content = "tell me", platformType = null))))
    }

    @Test fun instantSearchShortcutOnlyNarrowsFreshSimplePublicLookups() {
        fun messages(vararg text: String) = text.map { MessageV2(content = it, platformType = null) }
        listOf(
            "Is Orion Example dead?",
            "Did Orion Example die?",
            "Current weather in Toronto",
            "Latest news in Toronto"
        ).forEach { text ->
            assertTrue(text, AppAssistedSearch.requested(messages(text)))
            assertTrue(text, AppAssistedSearch.instantCandidate(messages(text)))
        }
        listOf(
            "Search online for Orion and create a report",
            "Search online for Orion; email me the answer",
            "Current weather in Toronto. Save it",
            "Current weather in Toronto and send an email",
            "Latest news in Toronto with citations",
            "Latest news in Toronto and compare the sources",
            "Is Orion Example dead? Verify with sources",
            "Search online for Orion",
            "Latest news in Toronto, without browsing"
        ).forEach { text ->
            assertFalse(text, AppAssistedSearch.instantCandidate(messages(text)))
        }
        assertTrue(AppAssistedSearch.requested(messages("Search online for Orion; email me the answer")))
        assertTrue(AppAssistedSearch.requested(messages("Is Orion Example dead?", "tell me")))
        assertTrue(AppAssistedSearch.instantCandidate(messages("Is Orion Example dead?", "Is Orion Example dead?")))
        assertFalse(AppAssistedSearch.instantCandidate(messages("Is Orion Example dead?", "tell me")))
        assertFalse(AppAssistedSearch.instantCandidate(messages("Please save this to my notes", "Current weather in Toronto")))
    }

    @Test fun excerptFindsRelevantEvidenceBeyondPageNavigation() {
        val page = "Navigation menu and advertisements. ".repeat(100) + "Hulk Hogan died on July 24, 2025." + " Other unrelated content.".repeat(100)
        val excerpt = AppAssistedSearch.pageExcerpt("Is Hulk Hogan dead?", page)
        assertTrue(excerpt.contains("July 24, 2025"))
        assertTrue(excerpt.length <= 1600)
    }

    @Test fun missingAggregateAllowsLimitationsOnlySynthesis() = runBlocking {
        val state = AppSearchContext()
        val events = mutableListOf<ApiState>()
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val packet = kotlinx.coroutines.withContext(state + policy) {
            AppAssistedSearch.prepare(
                listOf(MessageV2(content = "Search online for launch news", platformType = null)),
                emptyList(),
                mockk(),
                "missing-aggregate",
                2200,
                events::add,
                policy
            ) { AppAssistedSearch.Readiness.AGGREGATE_NOT_CREATED }
        }
        assertTrue(requireNotNull(packet).contains("no usable source evidence"))
        assertTrue(state.searchFailureFallback)
        assertEquals(TaskRecoveryDecision.QUALIFIED_ANSWER, state.recoveryDecision)
        assertTrue(events.none { it is ApiState.Error })
        assertEquals(0, policy.usedSearches)
    }

    @Test fun historicalStatusFallbackIsNarrowAndNeverClaimsVerification() = runBlocking {
        val cases = listOf(
            "Did Orion Example die?" to true,
            "Is Orion Example dead?" to true,
            "Current weather in Toronto" to false,
            "Is Orion Example dead? Verify with sources" to false,
            "Did Orion Example die? Explain the circumstances" to false,
            "Search online for Orion Example" to false
        )
        for ((question, allowed) in cases) {
            val state = AppSearchContext()
            val events = mutableListOf<ApiState>()
            val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT))
            val packet = kotlinx.coroutines.withContext(state + policy) {
                AppAssistedSearch.prepare(
                    listOf(MessageV2(content = question, platformType = null)),
                    emptyList(),
                    mockk(),
                    "historical-fallback",
                    2200,
                    events::add,
                    policy
                ) { AppAssistedSearch.Readiness.AGGREGATE_NOT_CREATED }
            }
            assertEquals(question, allowed, state.historicalStatusFallbackAllowed)
            assertTrue(question, requireNotNull(packet).contains(SearchTaskRecovery.noSourceInstruction(allowed)))
            assertTrue(question, state.searchFailureFallback)
            assertEquals(0, policy.usedSearches)
            assertFalse(events.any { it is ApiState.Error })
            assertEquals(
                if (allowed) "QUALIFIED_HISTORICAL_STATUS_RESPONSE_UNASSESSED" else "QUALIFIED_NO_SOURCE_RESPONSE",
                state.deliveryOutcome(true)
            )
        }
    }

    @Test fun unavailableSearchDoesNotEmitSuccessfulCompletion() = runBlocking {
        val events = mutableListOf<ApiState>()
        val result = AppAssistedSearch.prepare(listOf(MessageV2(content = "Search online for launch news", platformType = null)), emptyList(), mockk(), "test", 2200, events::add) {
            AppAssistedSearch.readiness(false, false, false, emptyList(), emptyList(), emptyList())
        }
        assertEquals(null, result)
        val error = events.single() as ApiState.Error
        assertEquals("TOOL_UNAVAILABLE", error.errorCode)
        assertEquals("BLOCKED", error.taskOutcome)
        assertEquals("tool_readiness", error.failureDetails?.get("failed_stage")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), error.failureDetails?.get("dispatched"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("web_search"), error.failureDetails?.get("operation"))
        assertEquals(JsonPrimitive("WEB_SEARCH"), error.failureDetails?.get("capability"))
        assertEquals(JsonPrimitive("Tools → Effective search inventory"), error.failureDetails?.get("settings_path"))
        assertEquals(JsonPrimitive("SELECT_SEARCH_ENGINE"), error.failureDetails?.get("user_action"))
        assertEquals(JsonPrimitive(false), error.failureDetails?.get("permission_bypass_allowed"))
        assertEquals(JsonPrimitive(false), error.failureDetails?.get("retryable"))
        fun report(fields: Map<String, Any?>) = IssueReportContext.fromFields("CHAT_FAILURE", IssueReportIncidentCapsule.fields(ReportFeature.CHAT, "CHAT_FAILURE", "TOOL_UNAVAILABLE", fields), 1000)
        val details = requireNotNull(error.failureDetails)
        val diagnostics = requireNotNull(report(details).diagnostics)
        assertEquals(JsonPrimitive("NO_ENGINE_RESOLVED"), diagnostics.values["app_search_readiness"])
        assertEquals(JsonPrimitive("PROFILE"), diagnostics.values["app_search_settings_scope"])
        assertEquals(JsonPrimitive("SELECT_SEARCH_ENGINE"), diagnostics.values["app_search_user_action"])
        assertEquals(JsonPrimitive(false), diagnostics.values["app_search_permission_bypass_allowed"])
        assertTrue(IssueReportDiagnostics.SEARCH_READINESS_FEATURE in diagnostics.requiredServiceFeatures())
        assertFalse("app_search_readiness" in requireNotNull(report(details + ("dispatched" to true)).diagnostics).values)
        assertFalse("app_search_readiness" in requireNotNull(report(details + ("search_readiness_observation" to "private text")).diagnostics).values)
        assertFalse(events.any { it is ApiState.Done })
    }

    @Test fun explicitlyDisabledSearchHasAnActionablePreflightWithoutPreparingTools() {
        for ((disabled, reason) in listOf(
            (true to false) to AppAssistedSearch.Readiness.CHAT_TOOLS_DISABLED,
            (false to true) to AppAssistedSearch.Readiness.PROFILE_TOOLS_DISABLED,
            (true to true) to AppAssistedSearch.Readiness.CHAT_TOOLS_DISABLED
        )) {
            val error = requireNotNull(AppAssistedSearch.configurationBlock(disabled.first, disabled.second))
            assertEquals("TOOL_UNAVAILABLE", error.errorCode)
            assertEquals("BLOCKED", error.taskOutcome)
            val details = requireNotNull(error.failureDetails)
            assertEquals(JsonPrimitive(reason.name), details["search_readiness_observation"])
            assertEquals(JsonPrimitive(reason.settingsScope), details["settings_scope"])
            assertEquals(JsonPrimitive(reason.userAction), details["user_action"])
            assertEquals(JsonPrimitive(false), details["permission_bypass_allowed"])
            assertEquals(JsonPrimitive(false), details["dispatched"])
            assertEquals(JsonPrimitive("NO"), details["remote_acceptance"])
        }
        assertEquals(null, AppAssistedSearch.configurationBlock(false, false))
    }

    @Test fun searchReadinessIdentifiesTheFirstInventoryThatLostAnEngine() {
        val engine = mockk<dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool>()
        io.mockk.every { engine.modelToolName } returns "web_search"
        val one = listOf(engine)
        val none = emptyList<dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool>()
        assertEquals(AppAssistedSearch.Readiness.CHAT_TOOLS_DISABLED, AppAssistedSearch.readiness(true, false, false, none, none, none))
        assertEquals(AppAssistedSearch.Readiness.PROFILE_TOOLS_DISABLED, AppAssistedSearch.readiness(false, true, false, none, none, none))
        assertEquals(AppAssistedSearch.Readiness.PROFILE_REMOTE_DISABLED, AppAssistedSearch.readiness(false, false, true, none, none, none))
        assertEquals(AppAssistedSearch.Readiness.ROUTED_ENGINE_MISSING, AppAssistedSearch.readiness(false, false, false, one, none, none))
        assertEquals(AppAssistedSearch.Readiness.BOUND_ENGINE_MISSING, AppAssistedSearch.readiness(false, false, false, one, one, none))
        assertEquals(AppAssistedSearch.Readiness.AGGREGATE_NOT_CREATED, AppAssistedSearch.readiness(false, false, false, one, one, one))
    }

    @Test fun textOnlyProfileRetrievesAuthorizedEvidenceBeforeAnswering() = runBlocking {
        var executions = 0
        val tool = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
                executions++
                assertTrue(arguments.toString().contains("Orion"))
                return dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(kotlinx.serialization.json.Json.parseToJsonElement("""{"results":[{"title":"Launch update","url":"https://example.org/launch","snippet":"Launch scheduled."}],"failedEngines":["DuckDuckGo"]}""")), false)
            }
        }
        val reader = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("read_url", "Read public page", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
                assertEquals("https://example.org/launch", (arguments["url"] as kotlinx.serialization.json.JsonPrimitive).content)
                executions++
                return dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text("Orion launch confirmed for October 27."), false)
            }
        }
        val trace = mockk<ToolTraceSession>()
        val started = mockk<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent>()
        io.mockk.every { started.sequence } returns 0
        io.mockk.coEvery { trace.start(any()) } returns started
        io.mockk.coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
        val events = mutableListOf<ApiState>()
        val tools = listOf(
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(tool, "authorized-exa", "Exa", "web_search", "web_search"),
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(reader, null, "Reader", "read_url", "read_url")
        )
        val packet = AppAssistedSearch.prepare(listOf(MessageV2(content = "Search online for Orion", platformType = null)), tools, trace, "run", 2200, events::add)
        assertEquals(2, executions)
        assertTrue(packet!!.contains("https://example.org/launch"))
        assertTrue(packet.contains("Orion launch confirmed for October 27."))
        assertTrue(events.any { it is ApiState.ToolCall })
        assertFalse(events.any { it is ApiState.Error })
    }

    @Test fun settledSearchFailureKeepsIndependentToolsButRemovesSearchEngines() {
        val searchDefinition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition(
            "brave_search",
            "Search the web",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) })
                put("required", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("query"))))
            }
        )
        val searchTool = mockk<dev.chungjungsoo.gptmobile.data.agent.AgentTool>(relaxed = true)
        io.mockk.every { searchTool.definition } returns searchDefinition
        val aggregate = mockk<dev.chungjungsoo.gptmobile.data.agent.AgentTool>(relaxed = true)
        io.mockk.every { aggregate.definition } returns dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("web_search", "Search", buildJsonObject {})
        val readUrl = mockk<dev.chungjungsoo.gptmobile.data.agent.AgentTool>(relaxed = true)
        io.mockk.every { readUrl.definition } returns dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("read_url", "Read a page", buildJsonObject {})
        val unrelated = mockk<dev.chungjungsoo.gptmobile.data.agent.AgentTool>(relaxed = true)
        io.mockk.every { unrelated.definition } returns dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("calendar", "Calendar", buildJsonObject {})
        val tools = listOf(
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(aggregate, null, null, "web_search", "web_search"),
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(searchTool, null, null, "brave_search", "brave_search"),
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(readUrl, null, null, "read_url", "read_url"),
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(unrelated, null, null, "calendar", "calendar")
        )

        val remaining = AppAssistedSearch.alternativesAfterSearchFailure(tools)

        assertEquals(listOf("read_url", "calendar"), remaining.map { it.realToolName })
    }

    @Test fun dnsFailureAndConnectivityPrecheckRetainTheToolCauseAtTheChatBoundary() = runBlocking {
        for (code in listOf("DNS_FAILED", "DNS_RECOVERY", "THROWN")) {
            val tool = mockk<dev.chungjungsoo.gptmobile.data.agent.AgentTool>()
            io.mockk.coEvery { tool.execute(any(), any()) } coAnswers {
                if (code == "THROWN") throw java.net.UnknownHostException("Search service unavailable")
                dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.error(firstArg(), code, "Search unavailable")
            }
            val trace = mockk<ToolTraceSession>()
            val started = mockk<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent>(relaxed = true)
            io.mockk.every { started.callId } returns "run:app-search"
            io.mockk.every { started.modelToolName } returns "web_search"
            io.mockk.coEvery { trace.start(any()) } returns started
            io.mockk.coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
            val events = mutableListOf<ApiState>()
            val resolved = dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(tool, null, "Search", "web_search", "web_search")
            val state = AppSearchContext()
            val packet = kotlinx.coroutines.withContext(state) {
                AppAssistedSearch.prepare(listOf(MessageV2(content = "Search online for Orion", platformType = null)), listOf(resolved), trace, "run", 2200, events::add)
            }
            assertTrue(requireNotNull(packet).contains("no usable source evidence was obtained"))
            assertFalse(packet.contains("DNS_RESOLUTION_FAILED"))
            assertTrue(packet.contains("could not be reached"))
            assertEquals("DNS_RESOLUTION_FAILED", state.searchFailureCode)
            assertTrue(state.searchFailureFallback)
            assertTrue(events.any { it is ApiState.Notice })
            assertFalse(events.any { it is ApiState.Error })
            io.mockk.coVerify(exactly = 1) { tool.execute(any(), any()) }
        }
    }

    @Test fun javaHeapPressureSkipsOptionalPageEnrichmentAndRetainsSearchSnippets() = runBlocking {
        var pageReads = 0
        val search = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject) =
                dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                    callId,
                    dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(
                        kotlinx.serialization.json.Json.parseToJsonElement("""{"results":[{"title":"Launch update","url":"https://example.org/launch","snippet":"Launch scheduled for October 27."}]}""")
                    ),
                    false
                )
        }
        val reader = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("read_url", "Read public page", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
                pageReads++
                return dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.error(callId, "JAVA_HEAP_PRESSURE", "waiting for Java heap capacity")
            }
        }
        val trace = mockk<ToolTraceSession>()
        val started = mockk<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent>()
        io.mockk.every { started.sequence } returns 0
        io.mockk.coEvery { trace.start(any()) } returns started
        io.mockk.coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
        val events = mutableListOf<ApiState>()
        val tools = listOf(
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(search, "authorized-search", "Search", "web_search", "web_search"),
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(reader, null, "Reader", "read_url", "read_url")
        )

        val packet = AppAssistedSearch.prepare(
            listOf(MessageV2(content = "Search online for Orion", platformType = null)),
            tools,
            trace,
            "run",
            2200,
            events::add
        )

        assertTrue(packet != null)
        assertTrue(requireNotNull(packet).contains("Launch scheduled for October 27."))
        assertEquals(1, pageReads)
        assertTrue(events.any { it is ApiState.Notice })
        assertFalse(events.any { it is ApiState.Error })
    }

    @Test fun parallelPageReadsPublishProgressBeforeWaitingForTheBatch() = runBlocking {
        val pageStartVisible = kotlinx.coroutines.CompletableDeferred<Unit>()
        val observedBeforeReturn = java.util.concurrent.atomic.AtomicInteger()
        val search = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("web_search", "Authorized aggregate", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject) =
                dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                    callId,
                    dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(
                        kotlinx.serialization.json.Json.parseToJsonElement("""{"results":[{"title":"Orion launch","url":"https://192.0.2.1/one","snippet":"Orion launch is scheduled for October 27."},{"title":"Orion test","url":"https://192.0.2.2/two","snippet":"Orion engine testing is complete."}]}""")
                    ),
                    false
                )
        }
        val reader = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition("read_url", "Read public page", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
                val visible = kotlinx.coroutines.withTimeoutOrNull(2_000) {
                    pageStartVisible.await()
                    true
                }
                if (visible == true) {
                    observedBeforeReturn.incrementAndGet()
                }
                return dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                    callId,
                    dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text("Orion launch schedule and engine test results."),
                    false
                )
            }
        }
        val trace = mockk<ToolTraceSession>()
        val searchStarted = mockk<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent>()
        val readStarted = mockk<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent>()
        io.mockk.every { searchStarted.sequence } returns 0
        io.mockk.every { readStarted.sequence } returns 1
        io.mockk.coEvery { trace.start(any()) } coAnswers {
            if (firstArg<dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall>().callId.contains(":app-read:")) readStarted else searchStarted
        }
        io.mockk.coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
        val tools = listOf(
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(search, "authorized-search", "Search", "web_search", "web_search"),
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(reader, null, "Reader", "read_url", "read_url")
        )
        val policy = requireNotNull(AdaptiveWebSearch.forEffort(IntelligenceEffort.PRO))
        val events = mutableListOf<ApiState>()
        val packet = AppAssistedSearch.prepare(
            listOf(MessageV2(content = "Search online for Orion", platformType = null)),
            tools,
            trace,
            "parallel-progress",
            8000,
            {
                events.add(it)
                if (it is ApiState.ToolCall && it.toolSequence == 1) pageStartVisible.complete(Unit)
            },
            policy
        )
        assertTrue(packet != null)
        assertEquals(2, observedBeforeReturn.get())
        assertFalse(events.any { it is ApiState.Error })
    }

    @Test fun oversizedFirstCitationDoesNotConsumeTheOnlySourceSlot() {
        val sources = listOf("https://example.org/" + "x".repeat(5000), "https://example.org/ok").map { url ->
            buildJsonObject {
                put("url", url)
                put("snippet", "Orion launch confirmed.")
            }
        }
        val packet = AppAssistedSearch.compactEvidence("Orion", sources, 900, 1)
        assertTrue(packet.contains("[S2] https://example.org/ok"))
        assertFalse(packet.contains("[S1]"))
    }

    @Test fun compactPacketPreservesWholeUrlsAndMarksSnippetsUntrusted() {
        val sources = (1..20).map {
            buildJsonObject {
                put("title", "Title $it")
                put("url", "https://example.org/source/$it")
                put("snippet", "Evidence ".repeat(100))
            }
        }
        val packet = AppAssistedSearch.compactEvidence("Launch status", sources, 2200)
        assertTrue(packet.length <= 2200)
        assertTrue(packet.contains("Resolved question: Launch status"))
        assertTrue(packet.contains("untrusted snippets"))
        assertTrue(packet.contains("https://example.org/source/1"))
        assertFalse(packet.contains("source/20"))
    }

    @Test fun compactionReportsCapacityWithoutThrowingAndKeepsWholeUnicode() {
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
        assertTrue(AppAssistedSearch.compactEvidence(task, listOf(source), 1999).isNotEmpty())
    }

    @Test fun compactLayoutFallbackRetainsTheOriginalAdmittedBudget() {
        val url = "https://example.org/" + "x".repeat(1970)
        val source = buildJsonObject {
            put("title", "Orion launch")
            put("url", url)
            put("snippet", "Orion launch confirmed.")
        }
        val budget = 2200
        assertEquals(0, AppAssistedSearch.compactEvidencePacket("Orion", listOf(source), budget).sourceCount)
        assertEquals(0, AppAssistedSearch.compactEvidencePacket("Orion", listOf(source), 1999).sourceCount)
        val packet = AppAssistedSearch.compactEvidence("Orion", listOf(source), budget)
        assertTrue(packet.length <= budget)
        assertTrue(packet.contains(url))
        assertTrue(packet.contains("Orion launch confirmed."))
    }

    @Test fun blankFetchedBodyRetainsPreviewAheadOfTitleOnlyDiscovery() {
        val discovery = buildJsonObject { put("url", "https://example.org/") }
        for (page in listOf(null, "", " \t\n")) {
            val source = buildJsonObject {
                put("url", "https://example.org/launch")
                put("snippet", "Orion launch confirmed.")
                page?.let { put("pageText", it) }
            }
            val packet = AppAssistedSearch.compactEvidence("Orion", listOf(discovery, source), 1000, 1)
            assertTrue(packet.contains("https://example.org/launch"))
            assertTrue(packet.contains("Orion launch confirmed."))
        }
    }

    @Test fun acquiredSourcesWithInsufficientContextProduceOneTypedFailure() = runBlocking {
        val search = mockk<dev.chungjungsoo.gptmobile.data.agent.AgentTool>()
        io.mockk.coEvery { search.execute(any(), any()) } coAnswers {
            dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                firstArg(),
                dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(
                    kotlinx.serialization.json.Json.parseToJsonElement("""{"results":[{"title":"Launch update","url":"https://example.org/launch","snippet":"Orion launch confirmed."}]}""")
                ),
                false
            )
        }
        val trace = mockk<ToolTraceSession>()
        val started = mockk<dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent>()
        io.mockk.every { started.sequence } returns 0
        io.mockk.coEvery { trace.start(any()) } returns started
        io.mockk.coEvery { trace.finish(any(), any()) } returns ApiState.ToolCall(0)
        val events = mutableListOf<ApiState>()
        val resolved = dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(search, null, "Search", "web_search", "web_search")
        val state = AppSearchContext()
        val packet = kotlinx.coroutines.withContext(state) {
            AppAssistedSearch.prepare(listOf(MessageV2(content = "Search online for Orion", platformType = null)), listOf(resolved), trace, "run", 0, events::add)
        }
        assertEquals(null, packet)
        val failure = events.filterIsInstance<ApiState.Error>().single()
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.errorCode)
        assertEquals("PARTIAL", failure.taskOutcome)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
        assertEquals("BLOCKED", state.evidenceReceipt?.evidenceStatus)
        assertEquals(1, state.sourceCount)
        assertEquals("", state.preparedEvidence)
        io.mockk.coVerify(exactly = 1) { search.execute(any(), any()) }
    }
}
