package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.network.error.CircuitBreakerOpenException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AgentRunnerTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun acceptedExclusionsRemoveNativeSchemasAndStillBlockUnadvertisedCalls() = runBlocking {
        val request = "Do not search. Read the supplied page only."
        val objective = TaskObjectiveLineage.accepted("41:23", request, "run-a")
        var executions = 0
        fun capabilityTool(name: String, capability: AgentToolCapability) = object : AgentTool {
            override val definition = AgentToolDefinition(name, "fixture", buildJsonObject { put("type", "object") }, capabilities = setOf(capability))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                return AgentToolResult(callId, ToolResultContent.Text("Unexpected dispatch"), false)
            }
        }
        val search = capabilityTool("search", AgentToolCapability.WEB_SEARCH)
        val reader = capabilityTool("reader", AgentToolCapability.PAGE_READER)
        val provider = session { definitions, exchanges ->
            flow {
                assertEquals(listOf("reader"), definitions.map { it.name })
                if (exchanges.isEmpty()) emit(toolCall("excluded-search", "search")) else emit(ProviderEvent.TextDelta("Retained evidence only"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 3, taskObjective = objective, taskObjectiveRequest = request))
            .run(provider, listOf(search, reader), dynamicTools = { listOf(search) }).toList()
        assertEquals(0, executions)
        val blocked = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
        assertEquals("TASK_EXCLUSION_BLOCKED", blocked.errorCode)
        assertFalse(blocked.dispatched)
    }

    @Test fun ordinaryToolResultsReachEvidenceAndReplayWithTheAcceptedObjective() = runBlocking {
        val objective = TaskObjectiveLineage.accepted("41:23", "Inspect the sources. Do not publish.", "run-a")
        val observed = mutableListOf<AgentToolResult>()
        var requests = 0
        val provider = session { _, exchanges ->
            flow {
                requests++
                if (exchanges.isEmpty()) {
                    emit(toolCall("source-one"))
                } else {
                    assertEquals(objective.receipt(), exchanges.single().results.single().executionReceipt?.get("task_objective"))
                    emit(ProviderEvent.TextDelta("Observed result"))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val runner = AgentRunner(
            AgentRunLimits(maxRounds = 3, taskObjective = objective, taskObjectiveRequest = "Inspect the sources. Do not publish."),
            onToolResult = { _, result -> observed += result }
        )
        val events = runner.run(provider, listOf(tool())).toList()
        assertEquals(2, requests)
        assertTrue(observed.isNotEmpty())
        assertTrue(observed.all { it.executionReceipt?.get("task_objective") == objective.receipt() })
        assertEquals(observed.last().executionReceipt, events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.executionReceipt)
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }

    @Test fun aDisagreeingShadowPolicyCannotExecuteOrReplaceTheSelectedToolDecision() = runBlocking {
        val request = "Do not search. Read the supplied page only."
        val objective = TaskObjectiveLineage.accepted("41:23", request, "run-a")
        var executed = 0
        val reader = object : AgentTool {
            override val definition = AgentToolDefinition("reader", "fixture", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executed++
                return AgentToolResult(callId, ToolResultContent.Text("Captured page"), false)
            }
        }
        val provider = session { _, exchanges ->
            flow {
                if (exchanges.isEmpty()) emit(toolCall("read-one", "reader"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 3, taskObjective = objective, taskObjectiveRequest = request)).run(provider, listOf(reader)).toList()
        val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
        val shadow = result.executionReceipt?.get("policy_shadow") as JsonObject
        assertEquals(1, executed)
        assertFalse(result.isError)
        assertEquals(JsonPrimitive("ALLOW"), shadow["selected_decision"])
        assertEquals(JsonPrimitive("BLOCK"), shadow["candidate_decision"])
        assertEquals(JsonPrimitive(false), shadow["execution_authority"])
    }

    @Test fun contentFreeRequestDetailsSurviveTheOrdinaryRunnerNoticeBoundary() = runBlocking {
        val details = dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails(
            invocationId = "observed-request",
            role = "primary",
            physicalRound = 1,
            admitted = true
        )
        val provider = session { _, _ ->
            flow {
                emit(ProviderEvent.Notice("", executionRequest = details))
                emit(ProviderEvent.TextDelta("Observed response"))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 1)).run(provider, emptyList()).toList()
        assertEquals(details, events.filterIsInstance<AgentRunEvent.Notice>().single { it.executionRequest != null }.executionRequest)
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().single { it.executionRequest != null }.message.isEmpty())
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }

    @Test fun mandatoryReplayAnnotationsFitBeforeTheNextProviderDispatch() = runBlocking {
        val allowance = 2998
        val instruction = buildJsonObject {
            put("schema", "github.runner-instruction.v1")
            put("instruction", "Finish from the retained evidence without asserting unverified results.")
        }
        val call = toolCall("retained-read", "read")
        fun exchange(text: String) = AgentToolExchange(
            listOf(call),
            listOf(AgentToolResult(call.callId, ToolResultContent.Text(text), false, assistMetadata = listOf(instruction)))
        )
        val cache = ToolExchangeCompactor.RenderCache()
        val fixed = ToolExchangeCompactor.estimateTokens(listOf(exchange("")), cache)
        val probe = listOf(exchange("x x x "))
        val overhead = SavedPageReading.projectionTokens(probe, cache) - ToolExchangeCompactor.estimateTokens(probe, cache)
        val length = (allowance - overhead + 10 - fixed) * 3
        val original = exchange("x ".repeat((length + 1) / 2).take(length))
        assertEquals(allowance + 10, SavedPageReading.projectionTokens(listOf(original), cache))
        var rounds = 0
        var executions = 0
        val provider = session { _, exchanges ->
            flow {
                rounds++
                if (exchanges.isEmpty()) {
                    emit(call)
                } else {
                    assertTrue(SavedPageReading.projectionTokens(exchanges, cache) <= allowance)
                    // Live calls acquire their original provider envelope before replay.
                    assertEquals(original.calls.map { it.captureProviderInvocation() }, exchanges.single().calls)
                    assertEquals(listOf(instruction), exchanges.single().results.single().assistMetadata)
                    emit(ProviderEvent.TextDelta("The retained observation remains qualified."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val reader = tool("read") { _, _ ->
            executions++
            original.results.single()
        }
        val events = AgentRunner(AgentRunLimits(maxReplayTokens = allowance, maxReplayResultTokens = allowance, maxRounds = 3))
            .run(provider, listOf(reader)).toList()
        assertEquals(2, rounds)
        assertEquals(1, executions)
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().none { it.event is ProviderEvent.Failed })
        assertEquals(original.results.single().content, events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.content)
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }

    @Test fun advancingIncompletePrFilePagesDoNotOpenFailureCircuitsOrForceFinalization() = runBlocking {
        val fixture = GitHubPartialReadProgressTest.Fixture()
        val pages = (1..6).map { fixture.page(it) }
        var rounds = 0
        var executions = 0
        val provider = session { definitions, _ ->
            flow {
                if (rounds < pages.size && definitions.isNotEmpty()) {
                    emit(pages[rounds++].first)
                } else {
                    emit(ProviderEvent.TextDelta("The observed file pages remain an incomplete inventory."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val reader = tool("github_pr") { id, _ ->
            executions++
            pages.single { it.first.callId == id }.second
        }
        val events = AgentRunner(AgentRunLimits(githubTask = true, githubTaskRequest = "Test all GitHub tools", maxRounds = 10, maxToolCalls = 20)).run(provider, listOf(reader)).toList()
        assertEquals(6, executions)
        val results = events.filterIsInstance<AgentRunEvent.ToolFinished>().map { it.result }
        assertEquals(6, results.size)
        assertTrue(results.all { it.isError && it.errorCode == "GITHUB_PAGINATION_INCOMPLETE" })
        assertFalse(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("three consecutive rounds") })
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Completed)
    }

    @Test fun partialPageProgressCannotExceedTheAcceptedToolCallBudget() = runBlocking {
        val fixture = GitHubPartialReadProgressTest.Fixture()
        val pages = (1..6).map { fixture.page(it) }
        var requested = 0
        var executions = 0
        val provider = session { definitions, _ ->
            flow {
                if (definitions.isNotEmpty() && requested < pages.size) emit(pages[requested++].first) else emit(ProviderEvent.TextDelta("Unfinished file pages remain saved."))
                emit(ProviderEvent.Completed)
            }
        }
        val reader = tool("github_pr") { id, _ ->
            executions++
            pages.single { it.first.callId == id }.second
        }
        AgentRunner(AgentRunLimits(githubTask = true, githubTaskRequest = "Test all GitHub tools", maxRounds = 10, maxToolCalls = 2, finalResponseToolCallReserve = 0)).run(provider, listOf(reader)).toList()
        assertEquals(2, executions)
    }

    @Test fun sourceTranslationKeepsQuotedClaimsAndMarkupWhileOrdinaryAnswersRemainGuarded() = runBlocking {
        for (text in listOf("I searched the web yesterday.", "<think>Words to translate.</think>", "<progress_update>Hello.</progress_update>", "{\"name\":\"web_search\",\"parameters\":{}}")) {
            var rounds = 0
            val provider = session { tools, exchanges ->
                assertTrue(tools.isEmpty())
                assertTrue(exchanges.isEmpty())
                flow {
                    rounds++
                    text.forEach { emit(ProviderEvent.TextDelta(it.toString())) }
                    emit(ProviderEvent.Completed)
                }
            }
            val events = AgentRunner(AgentRunLimits(maxRounds = 1, maxToolCalls = 0)).run(SourceTranslationSession(provider), emptyList()).toList()
                .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(text, events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text })
            assertFalse(events.any { it is ProviderEvent.Failed || it is ProviderEvent.ToolCall || it is ProviderEvent.ToolResult })
            assertTrue(events.contains(ProviderEvent.Completed))
            assertEquals(1, rounds)
        }
        val ordinary = session { _, _ ->
            flow {
                emit(ProviderEvent.TextDelta("I searched the web yesterday."))
                emit(ProviderEvent.Completed)
            }
        }
        val normalEvents = AgentRunner(AgentRunLimits(maxRounds = 1, maxToolCalls = 0)).run(ordinary, emptyList()).toList()
            .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertTrue(normalEvents.filterIsInstance<ProviderEvent.Failed>().any { it.errorCode == "UNSUPPORTED_SEARCH_CLAIM" })
    }

    @Test fun adaptiveReadFeedbackSurvivesRoundsAndResetsForNextCollection() = runBlocking {
        for ((failure, expected) in listOf("GITHUB_TRANSIENT_SERVER" to listOf(5, 2), "REMOTE_UNAVAILABLE" to listOf(5, 5))) {
            val laneWindows = mutableListOf<Int>()
            val unrelatedWindows = mutableListOf<Int>()
            lateinit var reader: AgentTool
            reader = tool("github_read") { id, arguments ->
                val window = requireNotNull(currentCoroutineContext()[AdaptiveBatchScope]).window
                laneWindows += window.capacity(toolExecutionLane(toolCall(id, "github_read", arguments), reader))
                unrelatedWindows += window.capacity("independent-service")
                AgentToolResult(id, ToolResultContent.Text("source receipt"), isError = id == "read-1", errorCode = failure.takeIf { id == "read-1" })
            }
            fun provider(): AgentProviderSession {
                var round = 0
                return session { _, _ ->
                    flow {
                        round++
                        if (round <= 2) {
                            emit(toolCall("read-$round", "github_read", buildJsonObject { put("path", "source-$round.kt") }))
                        } else {
                            emit(ProviderEvent.TextDelta("Finished checking the independent source."))
                        }
                        emit(ProviderEvent.Completed)
                    }
                }
            }
            val runner = AgentRunner(AgentRunLimits(maxRounds = 3, maxToolCalls = 4, maxConcurrentTools = 5))
            repeat(2) {
                laneWindows.clear()
                unrelatedWindows.clear()
                val events = runner.run(provider(), listOf(reader)).toList()
                assertEquals(expected, laneWindows)
                assertEquals(listOf(5, 5), unrelatedWindows)
                assertEquals(listOf("read-1", "read-2"), events.filterIsInstance<AgentRunEvent.ToolFinished>().map { it.call.callId })
            }
        }
    }

    @Test fun sourceCallCorrectedByTheSessionKeepsItsProviderEnvelopeAtTheRunnerBoundary() = runBlocking {
        val original = ProviderEvent.ToolCall(
            "source-read",
            "github_read",
            kotlinx.serialization.json.Json.parseToJsonElement("""{"evidence_id":"ev_aaaaaaaaaaaaaaaaaaaaaaaa","ranges":[{"path":"src/Main.kt","start_line":1,"max_lines":20}]}""") as JsonObject
        )
        val correctedArguments = JsonObject(
            original.arguments - "evidence_id" + buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
                put("commit_sha", "b".repeat(40))
            }
        )
        // GitHubVerifiedSession resolves the protected search receipt before the
        // runner sees this call, retaining the provider's uncorrected envelope.
        val corrected = original.captureProviderInvocation().copy(arguments = correctedArguments)
        var executions = 0
        var replayed: ProviderEvent.ToolCall? = null
        val reader = tool(original.name) { id, arguments ->
            assertEquals(correctedArguments, arguments)
            executions++
            AgentToolResult(id, ToolResultContent.Text("Pinned source was read."), false)
        }
        val provider = session { _, exchanges ->
            flow {
                if (exchanges.isEmpty()) {
                    emit(corrected)
                } else {
                    replayed = exchanges.single().calls.single()
                    emit(ProviderEvent.TextDelta("Finished from the pinned source."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 2, maxToolCalls = 2)).run(provider, listOf(reader)).toList()
        assertEquals(1, executions)
        assertEquals(original.providerInvocation(), requireNotNull(replayed).providerInvocation())
        assertEquals(ToolHandoffReceipt.fingerprint(original), ToolHandoffReceipt.fingerprint(requireNotNull(replayed)))
        assertEquals(correctedArguments, requireNotNull(replayed).arguments)
        assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
    }

    @Test fun repeatedContextCompactionKeepsAuthorizedToolsUntilTaskCompletion() = runBlocking {
        var requests = 0
        var executions = 0
        val reader = tool("read_fixture") { id, _ ->
            executions++
            AgentToolResult(id, ToolResultContent.Text("inspected evidence ".repeat(1800)), false)
        }
        val provider = session { definitions, _ ->
            flow {
                requests++
                assertTrue("Compaction must preserve the authorized tool", definitions.any { it.name == reader.definition.name })
                if (executions < 12) {
                    emit(ProviderEvent.ToolCall("read-$requests", reader.definition.name, buildJsonObject { put("page", requests) }))
                } else {
                    emit(ProviderEvent.TextDelta("All twelve inspections completed."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(
            AgentRunLimits(
                contextTokens = 4096,
                initialContextTokens = 1600,
                finalResponseReserveTokens = 512,
                maxReplayTokens = 24000,
                maxReplayResultTokens = 256,
                maxRounds = 20,
                maxToolCalls = 24
            )
        ).run(provider, listOf(reader)).toList()
        assertEquals(12, executions)
        assertEquals(13, requests)
        assertFalse(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.Failed })
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().any { (it.event as? ProviderEvent.TextDelta)?.text == "All twelve inspections completed." })
    }

    @Test fun oversizedPendingToolIdentityBlocksBeforeAnotherProviderRequest() = runBlocking {
        var requests = 0
        var executions = 0
        val arguments = buildJsonObject { put("source", "x".repeat(12_000)) }
        val reader = tool("github_read") { id, _ ->
            executions++
            AgentToolResult(id, ToolResultContent.Text("Saved result"), false)
        }
        val provider = session { _, _ ->
            requests++
            flow {
                emit(ProviderEvent.ToolCall("original-call", reader.definition.name, arguments))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 4, maxReplayTokens = 128, maxReplayResultTokens = 64))
            .run(provider, listOf(reader)).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().last()
        assertEquals("REPLAY_EVIDENCE_REQUIRED", failure.errorCode)
        val budget = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive(false), budget["dispatched"])
        assertEquals(JsonPrimitive("COMPACTED_IDENTITIES_EXCEED_ALLOWANCE"), budget["replay_budget_state"])
        assertEquals(JsonPrimitive(128), budget["replay_allowance"])
        assertEquals(JsonPrimitive(1), budget["replay_exchange_count"])
        assertTrue(budget.getValue("replay_tokens").jsonPrimitive.content.toInt() > 128)
        assertEquals(1, requests)
        assertEquals(1, executions)
        assertEquals(arguments, events.filterIsInstance<AgentRunEvent.ToolStarted>().single().call.arguments)
    }

    @Test fun typedBindingAdmissionFailureReachesTheRunnerWithoutLosingItsDispatchFacts() = runBlocking {
        var requests = 0
        val provider = session { _, _ ->
            requests++
            throw dev.chungjungsoo.gptmobile.data.github.GatewayExecutionRejected("EXECUTION_MODEL_MISMATCH", 409, "provider_admission", inferenceAttempted = false)
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 1)).run(provider, emptyList()).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("EXECUTION_MODEL_MISMATCH", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive("provider_admission"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive(409), failure.failureDetails?.get("http_status"))
        assertEquals(1, requests)
    }

    @Test fun repeatedFlowCollectionsDoNotShareLoopBudgetsOrFinalizationFlags() = runBlocking {
        var invocations = 0
        var providerRequests = 0
        val write = tool("write_fixture") { id, _ ->
            invocations++
            AgentToolResult(id, ToolResultContent.Text("confirmed receipt"), false)
        }
        val provider = session { definitions, exchanges ->
            flow {
                providerRequests++
                if (exchanges.isEmpty()) {
                    assertEquals(listOf(write.definition), definitions)
                    emit(toolCall("write-once", write.definition.name))
                } else {
                    assertTrue(definitions.isEmpty())
                    assertEquals(1, exchanges.size)
                    emit(ProviderEvent.TextDelta("Completed with the saved receipt."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val run = AgentRunner(AgentRunLimits(maxToolCalls = 1, maxRounds = 1)).run(provider, listOf(write))

        repeat(2) {
            val events = run.toList()
            val receipt = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
            assertTrue(receipt.dispatched)
            assertFalse(receipt.isError)
            val providerEvents = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(1, providerEvents.count { it is ProviderEvent.TextDelta })
            assertEquals(1, providerEvents.count { it is ProviderEvent.Completed })
            assertFalse(providerEvents.any { it is ProviderEvent.Failed })
        }
        assertEquals(2, invocations)
        assertEquals(4, providerRequests)
    }

    @Test fun unapprovedRemoteReaderCannotRepeatAnUnknownOutcomeWithANewCallId() = runBlocking {
        var executions = 0
        var round = 0
        val arguments = JsonObject(emptyMap())
        val reader = object : AgentTool {
            override val definition = AgentToolDefinition("mcp__server__read_url", "Unapproved reader", arguments, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                executions++
                throw java.net.SocketTimeoutException("Response timed out")
            }
        }
        val provider = session { _, _ ->
            flow {
                if (round++ == 0) {
                    emit(ProviderEvent.ToolCall("first", reader.definition.name, arguments))
                    emit(ProviderEvent.ToolCall("new-id", reader.definition.name, arguments))
                } else {
                    emit(ProviderEvent.TextDelta("Reconcile the previous operation before continuing."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val measured = dev.chungjungsoo.gptmobile.data.agent.tool.MeasuredAgentTool(reader)
        val results = AgentRunner().run(provider, listOf(measured)).toList().filterIsInstance<AgentRunEvent.ToolFinished>().map { it.result }
        assertEquals(1, executions)
        assertEquals(listOf("DISPATCH_OUTCOME_UNKNOWN", "RECONCILIATION_REQUIRED"), results.map { it.errorCode })
        assertFalse(results.last().dispatched)
        assertEquals(JsonPrimitive(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("call", "first")), results.last().executionReceipt?.get("reconciliation_original_call_hash"))
        assertEquals(JsonPrimitive(false), results.last().executionReceipt?.get("request_replay_allowed"))
    }

    @Test fun partialReadAggregateCannotRedispatchItsDebtOrFinishTheTaskWhileSettledReadsStillComplete() = runBlocking {
        for (unresolved in listOf(false, true)) {
            var requests = 0
            val goodCalls = AtomicInteger()
            val otherCalls = AtomicInteger()
            fun engine(name: String, calls: AtomicInteger, uncertain: Boolean): dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool {
                val backend = object : AgentTool {
                    override val definition = AgentToolDefinition(
                        name,
                        "Read selected sources",
                        buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) })
                        }
                    )
                    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                        calls.incrementAndGet()
                        return if (uncertain) {
                            AgentToolResult(
                                callId,
                                ToolResultContent.Text("The selected child needs reconciliation."),
                                true,
                                errorCode = "TIMEOUT",
                                executionReceipt = buildJsonObject { put("requires_reconciliation", true) }
                            )
                        } else {
                            AgentToolResult(callId, ToolResultContent.Text("Title: Retained $name source\nURL: https://example.org/$name\nDescription: Useful retained source evidence."), false)
                        }
                    }
                }
                return dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(
                    dev.chungjungsoo.gptmobile.data.agent.tool.MeasuredAgentTool(backend, operationEffect = ToolOperationEffect.READ_ONLY),
                    name,
                    name,
                    "web_search",
                    name,
                    operationEffect = ToolOperationEffect.READ_ONLY
                )
            }
            val aggregate = dev.chungjungsoo.gptmobile.data.agent.tool.aggregateWebSearch(
                listOf(engine("good-$unresolved", goodCalls, false), engine("other-$unresolved", otherCalls, unresolved)),
                policy = dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy(reuseIdenticalRequests = false)
            ).single().tool
            val arguments = buildJsonObject {
                put("query", "distributed storage consistency sources")
                put("maxResults", 1)
            }
            val answer = "The retained source is available; unresolved work remains listed in its receipt."
            val provider = session { _, _ ->
                flow {
                    when (requests++) {
                        0 -> emit(ProviderEvent.ToolCall("first", aggregate.definition.name, arguments))
                        1 -> if (unresolved) emit(ProviderEvent.ToolCall("new-id", aggregate.definition.name, arguments)) else emit(ProviderEvent.TextDelta(answer))
                        2 -> emit(ProviderEvent.TextDelta(answer))
                        else -> error("No extra recovery request is authorized")
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val checkpoint = ToolBatchCheckpoint(null, "partial-read-$unresolved")
            val events = AgentRunner(checkpoint = checkpoint, loopAllowanceOwner = "accepted-run").run(provider, listOf(aggregate)).toList()
            val results = events.filterIsInstance<AgentRunEvent.ToolFinished>().map { it.result }
            val output = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(1, goodCalls.get())
            assertEquals(1, otherCalls.get())
            assertFalse(results.first().isError)
            assertTrue(results.first().content.toString().contains("Retained good-"))
            assertTrue(output.filterIsInstance<ProviderEvent.TextDelta>().any { it.text == answer })
            if (unresolved) {
                assertEquals(3, requests)
                assertEquals(JsonPrimitive(true), results.first().executionReceipt?.get("requires_reconciliation"))
                assertEquals("RECONCILIATION_REQUIRED", results.last().errorCode)
                assertFalse(results.last().dispatched)
                assertFalse(output.any { it is ProviderEvent.Completed })
                val failure = output.filterIsInstance<ProviderEvent.Failed>().single()
                assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
                assertEquals("PARTIAL", failure.taskOutcome)
                assertFalse(checkpoint.hasSettledAnswerEvidence())
            } else {
                assertEquals(2, requests)
                assertEquals(1, output.count { it is ProviderEvent.Completed })
                assertFalse(output.any { it is ProviderEvent.Failed })
            }
        }
    }

    @Test fun failedRoundReportsOneTrackedWriteWithoutRepeatingIt() = runBlocking {
        var executions = 0
        var rounds = 0
        val write = tool("record_change") { id, _ ->
            executions++
            AgentToolResult(id, ToolResultContent.Text("uncertain"), true, errorCode = "DISPATCH_OUTCOME_UNKNOWN")
        }
        val provider = session { _, _ ->
            flow {
                if (rounds++ == 0) {
                    emit(toolCall("first", write.definition.name))
                    emit(ProviderEvent.Completed)
                } else {
                    emit(ProviderEvent.Failed("Interrupted", errorCode = "PROVIDER_INVOCATION_FAILED"))
                }
            }
        }
        val events = AgentRunner().run(provider, listOf(write)).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(1, executions)
        assertEquals(2, rounds)
        assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
        assertEquals(JsonPrimitive("TRACKED_CALL_SIGNATURE"), failure.failureDetails?.get("reconciliation_source"))
        assertEquals(JsonPrimitive("RECONCILIATION_REQUIRED"), failure.failureDetails?.get("recovery_observation"))
        assertEquals(JsonPrimitive("OUTCOMES_UNRESOLVED"), failure.failureDetails?.get("pending_tool_receipt_state"))
        assertEquals(JsonPrimitive(1), failure.failureDetails?.get("reconciliation_tracked_signature_count"))
        assertEquals(JsonPrimitive("IDENTIFIED"), failure.failureDetails?.get("reconciliation_identity_state"))
        assertEquals(JsonPrimitive(dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext.identifierHash("call", "first")), failure.failureDetails?.get("reconciliation_original_call_hash"))
        assertEquals(JsonPrimitive("DISPATCH_OUTCOME_UNKNOWN"), failure.failureDetails?.get("reconciliation_original_code"))
    }

    @Test fun replayAdmissionFailureRecordsPlanningWithoutProviderDispatch() = runBlocking {
        for (name in listOf("lookup", ProgressiveToolCatalog.NAME)) {
            val provider = session { _, _ -> error("No request should reach the provider") }
            val events = AgentRunner(AgentRunLimits(maxReplayTokens = 0)).run(provider, listOf(tool(name) { _, _ -> error("No tool may dispatch") })).toList()
            val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals("REPLAY_EVIDENCE_REQUIRED", failure.errorCode)
            val budget = requireNotNull(failure.failureDetails)
            assertEquals(JsonPrimitive("planning"), budget["failed_stage"])
            assertEquals(JsonPrimitive(false), budget["dispatched"])
            assertEquals(JsonPrimitive("NO_INITIAL_ALLOWANCE"), budget["replay_budget_state"])
            assertEquals(JsonPrimitive(0), budget["replay_allowance"])
            assertFalse("replay_tokens" in budget || "replay_exchange_count" in budget)
        }
    }

    @Test fun zeroReplayAllowsAPlainAnswerWhenAuthorizedToolsAreHiddenOrUnselected() = runBlocking {
        for (hidden in listOf(true, false)) {
            var rounds = 0
            val base = tool("compatibility_read") { _, _ -> error("A plain answer must not dispatch a backend") }
            val backend = object : AgentTool by base {
                override val definition = base.definition.copy(modelVisible = !hidden)
            }
            val provider = session { definitions, exchanges ->
                assertTrue(definitions.isEmpty())
                assertTrue(exchanges.isEmpty())
                flow {
                    rounds++
                    emit(ProviderEvent.TextDelta("The requested plain answer."))
                    emit(ProviderEvent.Completed)
                }
            }
            // 3175 prompt + 793 wire safety + 128 reply exactly fills 4096;
            // the authorized backend must not manufacture a replay requirement.
            val limits = AgentRunLimits(contextTokens = 4096, initialContextTokens = 3175, finalResponseReserveTokens = 128)
            val events = AgentRunner(limits).run(provider, listOf(backend), selectDefinitions = { if (hidden) it else emptyList() }).toList()
            val delivered = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(1, rounds)
            assertEquals(ProviderEvent.Completed, delivered.last())
            assertEquals("The requested plain answer.", delivered.filterIsInstance<ProviderEvent.TextDelta>().single().text)
            assertFalse(delivered.any { it is ProviderEvent.Failed })
            assertFalse(events.any { it is AgentRunEvent.ToolStarted || it is AgentRunEvent.ToolFinished })
        }
    }

    @Test fun zeroReplayCannotDispatchAnUnadvertisedProviderCall() = runBlocking {
        val backend = tool("authorized_read") { _, _ -> error("No receipt allowance exists for this call") }
        val provider = session { definitions, _ ->
            assertTrue(definitions.isEmpty())
            flow {
                emit(toolCall("unexpected", backend.definition.name))
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxReplayTokens = 0)).run(provider, listOf(backend), selectDefinitions = { emptyList() }).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("REPLAY_EVIDENCE_REQUIRED", failure.errorCode)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertFalse(events.any { it is AgentRunEvent.ToolStarted || it is AgentRunEvent.ToolFinished })
    }

    @Test fun zeroReplayKeepsQueuedHiddenBackendCallsUndispatched() = runBlocking {
        val base = tool("compatibility_read") { _, _ -> error("Queued work still needs a receipt allowance") }
        val backend = object : AgentTool by base {
            override val definition = base.definition.copy(modelVisible = false)
        }
        val queued = toolCall("queued", backend.definition.name)
        val checkpoint = ToolBatchCheckpoint(null, "queued-hidden")
        checkpoint.enqueue(listOf(queued))
        val events = AgentRunner(AgentRunLimits(maxReplayTokens = 0), checkpoint = checkpoint).run(session { _, _ -> error("Queued work must block before the provider") }, listOf(backend)).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("REPLAY_EVIDENCE_REQUIRED", failure.errorCode)
        assertEquals(listOf(queued), checkpoint.pending())
        assertEquals(0, checkpoint.dispatchedCount())
        assertFalse(events.any { it is AgentRunEvent.ToolStarted || it is AgentRunEvent.ToolFinished })
    }

    @Test fun upstreamDnsFailureKeepsItsObservedStageAndNormalizedCode() = runBlocking {
        val events = AgentRunner(AgentRunLimits(maxRounds = 1)).run(
            session { _, _ -> flow { throw java.net.UnknownHostException("configured-provider.example") } },
            emptyList()
        ).toList()
        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().last()
        assertEquals("DNS_RESOLUTION_FAILED", failure.errorCode)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("dns"), failure.failureDetails?.get("failed_stage"))
    }

    @Test fun reviewObserverOnlyReceivesTheAuthorizedOuterReceiptOfDelegatedWork() = runBlocking {
        val observed = mutableListOf<Pair<String, String>>()
        val child = ToolExecutionBudget(AgentRunLimits()).bind(tool("child_private_read") { id, _ -> AgentToolResult(id, ToolResultContent.Text("private child intermediate"), false) })
        val outer = ToolExecutionBudget(AgentRunLimits()).bind(
            tool("delegate_task") { id, _ ->
                child.execute("child-call", JsonObject(emptyMap()))
                AgentToolResult(id, ToolResultContent.Text("authorized handoff"), false)
            }
        )
        var round = 0
        AgentRunner(onToolResult = { call, result -> observed += call.callId to result.content.toString() }).run(
            session { _, _ ->
                flow {
                    if (round++ == 0) emit(toolCall("parent-call", "delegate_task")) else emit(ProviderEvent.TextDelta("Done"))
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(outer)
        ).toList()
        assertTrue(observed.isNotEmpty())
        assertTrue(observed.all { it.first == "parent-call" && it.second.contains("authorized handoff") && !it.second.contains("private child intermediate") })
    }

    @Test fun reviewObserverReceivesFullReceiptBeforeCompactedReplayAndFinalAnswer() = runBlocking {
        val complete = "source line\n".repeat(10000)
        var observed: String? = null
        var round = 0
        val events = AgentRunner(AgentRunLimits(maxReplayTokens = 512, maxReplayResultTokens = 128), onToolResult = { _, result -> if (observed == null) observed = (result.retainedContent ?: result.content).let { (it as ToolResultContent.Text).text } }).run(
            session { _, _ ->
                flow {
                    if (round++ == 0) {
                        emit(toolCall("read", "github_read"))
                    } else {
                        assertEquals(complete, observed)
                        emit(ProviderEvent.TextDelta("Reviewed answer"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(ToolExecutionBudget(AgentRunLimits(githubTask = true)).bind(tool("github_read") { id, _ -> AgentToolResult(id, ToolResultContent.Text(complete), false) }))
        ).toList()
        assertTrue(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.TextDelta })
        assertEquals(complete, observed)
    }

    @Test fun completeGithubEvidenceSurvivesRetentionAndFollowingProviderRound() = runBlocking {
        val source = (1..85).joinToString("\n") { "fun sourceLine$it() = \"value-$it\"" }
        val body = ToolResultContent.Json(
            buildJsonObject {
                put("schema", "github.operation.v1")
                put("operation", "github_read")
                put("local_page_complete", true)
                put(
                    "data",
                    buildJsonObject {
                        put("evidence_id", "evidence-handle")
                        put("content", source)
                        put("complete_file", true)
                    }
                )
            }
        )
        var round = 0
        var executed = 0
        val events = AgentRunner().run(
            session { _, exchanges ->
                flow {
                    when (round++) {
                        0 -> emit(toolCall("read", "github_read"))
                        1 -> {
                            assertEquals(body, exchanges.first().results.single().content)
                            emit(toolCall("status", "github_context"))
                        }
                        else -> {
                            assertEquals(body, exchanges.first().results.single().content)
                            emit(ProviderEvent.TextDelta("Verified all 85 source lines."))
                        }
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(
                tool("github_read") { id, _ ->
                    executed++
                    AgentToolResult(id, body, false)
                },
                tool("github_context") { id, _ -> AgentToolResult(id, ToolResultContent.Text("status"), false) }
            )
        ).toList()
        assertEquals(1, executed)
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
    }

    @Test fun successfulClientSearchEvidenceReachesFollowingProviderRound() = runBlocking {
        var calls = 0
        val search = object : AgentTool {
            override val definition = AgentToolDefinition("trusted_lookup", "Search", buildJsonObject {}, setOf(AgentToolCapability.WEB_SEARCH))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                return AgentToolResult(callId, ToolResultContent.Text("Verified search evidence"), false)
            }
        }
        val events = AgentRunner().run(
            session { _, exchanges ->
                flow {
                    if (exchanges.isEmpty()) emit(toolCall("search", "trusted_lookup")) else emit(ProviderEvent.TextDelta("I searched the web and found evidence."))
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(search)
        ).toList()
        assertEquals(1, calls)
        assertTrue(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.TextDelta })
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
    }

    @Test fun `output limit finalizes from completed evidence without replaying tools`() = kotlinx.coroutines.test.runTest {
        var rounds = 0
        var calls = 0
        val events = AgentRunner().run(
            session { tools, exchanges ->
                flow {
                    when (++rounds) {
                        1 -> {
                            emit(toolCall("evidence", "read"))
                            emit(ProviderEvent.Completed)
                        }
                        2 -> emit(ProviderEvent.Failed("Provider reached the model output limit before producing a final answer."))
                        else -> {
                            assertTrue(tools.isEmpty())
                            assertEquals(1, exchanges.size)
                            emit(ProviderEvent.TextDelta("Answer from the evidence already collected."))
                            emit(ProviderEvent.Completed)
                        }
                    }
                }
            },
            listOf(
                tool("read") { id, _ ->
                    calls++
                    AgentToolResult(id, ToolResultContent.Text("Evidence"), false)
                }
            )
        ).toList()
        assertEquals(3, rounds)
        assertEquals(1, calls)
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
    }

    @Test fun `output limit without evidence fails without a redundant retry`() = kotlinx.coroutines.test.runTest {
        var rounds = 0
        val events = AgentRunner().run(
            session { _, _ ->
                flow {
                    rounds++
                    emit(ProviderEvent.Failed("Provider reached the model output limit before producing a final answer."))
                }
            },
            emptyList()
        ).toList()
        assertEquals(1, rounds)
        assertTrue(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
    }

    @Test
    fun `exhausted anonymous quota disables only the failing tool after one round`() = kotlinx.coroutines.test.runTest {
        var attempts = 0
        var siblingCalls = 0
        val events = AgentRunner().run(
            session { tools, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(toolCall("quota", "ask_pipeworx"))
                    } else if (exchanges.size == 1) {
                        assertFalse(tools.any { it.name == "ask_pipeworx" })
                        assertTrue(tools.any { it.name == "news" })
                        emit(toolCall("fallback", "news"))
                    } else {
                        emit(ProviderEvent.TextDelta("Answer from the available news provider"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(
                tool("ask_pipeworx") { id, _ ->
                    attempts++
                    AgentToolResult(id, ToolResultContent.Text("Today's 50 free anonymous calls are used up. Claim a free key for 4x the calls."), true)
                },
                tool("news") { id, _ ->
                    siblingCalls++
                    AgentToolResult(id, ToolResultContent.Text("Available headlines"), false)
                }
            )
        ).toList()
        assertEquals(1, attempts)
        assertEquals(1, siblingCalls)
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
        assertFalse(terminalToolFailure("HTTP 429: retry after 2 seconds"))
    }

    @Test
    fun `legacy MCP search translates nullable filters and larger requested source counts`() = kotlinx.coroutines.test.runTest {
        var attempts = 0
        AgentRunner().run(
            session { _, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(
                            toolCall(
                                "legacy",
                                "mcp__usearch__web_search",
                                buildJsonObject {
                                    put("query", "Canadian news")
                                    put("maxResults", 20)
                                    put("recencyDays", kotlinx.serialization.json.JsonNull)
                                    put("includeDomains", kotlinx.serialization.json.JsonNull)
                                }
                            )
                        )
                    } else {
                        emit(ProviderEvent.TextDelta("Answer"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(
                tool("web_search") { id, arguments ->
                    attempts++
                    assertEquals(
                        buildJsonObject {
                            put("query", "Canadian news")
                            put("maxResults", 10)
                            put("totalResults", 20)
                        },
                        arguments
                    )
                    AgentToolResult(id, ToolResultContent.Text("Search evidence"), false)
                }
            )
        ).toList()
        assertEquals(1, attempts)
    }

    @Test fun `configured allowance preserves calls admitted earlier in the same batch`() = runBlocking {
        var executed = 0
        var rounds = 0
        val events = AgentRunner(AgentRunLimits(maxToolCalls = 50, maxToolCallsPerRound = 16)).run(
            session { _, _ ->
                flow {
                    if (rounds++ < 2) repeat(16) { emit(toolCall("call-$rounds-$it", "search")) } else emit(ProviderEvent.TextDelta("Finished"))
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(
                tool("search") { id, _ ->
                    executed++
                    AgentToolResult(id, ToolResultContent.Text("ok"), false)
                }
            )
        ).toList()
        assertEquals(32, executed)
        assertEquals(32, events.filterIsInstance<AgentRunEvent.ToolFinished>().count { !it.result.isError })
    }

    @Test fun `unassigned MCP search routes through the authorized aggregate only`() = kotlinx.coroutines.test.runTest {
        var searches = 0
        val events = AgentRunner().run(
            session { _, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(toolCall("search", "mcp__usearch__web_search", buildJsonObject { put("query", "France timeline") }))
                    } else {
                        assertEquals("web_search", exchanges.single().calls.single().name)
                        emit(ProviderEvent.TextDelta("Grounded answer"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(
                tool("web_search") { id, arguments ->
                    searches++
                    assertEquals("France timeline", (arguments["query"] as kotlinx.serialization.json.JsonPrimitive).content)
                    AgentToolResult(id, ToolResultContent.Text("Configured engine evidence"), false)
                }
            )
        ).toList()
        assertEquals(1, searches)
        assertFalse(events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.isError)
    }

    @Test fun `unassigned connections stay blocked when no aggregate is assigned`() = kotlinx.coroutines.test.runTest {
        val events = AgentRunner().run(
            session { _, exchanges ->
                flow {
                    if (exchanges.isEmpty()) emit(toolCall("search", "mcp__usearch__web_search", buildJsonObject { put("query", "France timeline") })) else emit(ProviderEvent.TextDelta("No search connection assigned"))
                    emit(ProviderEvent.Completed)
                }
            },
            emptyList()
        ).toList()
        assertTrue(events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.isError)
    }

    @Test fun `malformed tool arguments recover once without executing any incomplete action`() = kotlinx.coroutines.test.runTest {
        var rounds = 0
        var actions = 0
        val events = AgentRunner().run(
            session { tools, _ ->
                flow {
                    rounds++
                    if (rounds == 1) {
                        emit(toolCall("incomplete", "write"))
                        emit(ProviderEvent.Failed("Tool arguments were not valid JSON."))
                        emit(ProviderEvent.Usage(100, 4096, 4196))
                    } else {
                        // Invalid native frames use one protocol repair with the same
                        // authorized capabilities; no incomplete action was dispatched.
                        assertEquals(listOf("write"), tools.map { it.name })
                        assertTrue(tools.single().description.contains("Protocol repair"))
                        emit(ProviderEvent.TextDelta("The incomplete action was not performed."))
                        emit(ProviderEvent.Completed)
                    }
                }
            },
            listOf(
                tool("write") { id, _ ->
                    actions++
                    AgentToolResult(id, ToolResultContent.Text("done"), false)
                }
            )
        ).toList()
        assertEquals(2, rounds)
        assertEquals(0, actions)
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        assertTrue(events.any { it is AgentRunEvent.Provider && (it.event as? ProviderEvent.Usage)?.totalTokens == 4196 })
    }

    @Test fun `connection abort retry preserves completed tools and cannot loop`() = kotlinx.coroutines.test.runTest {
        var rounds = 0
        var actions = 0
        val events = AgentRunner().run(
            session { tools, exchanges ->
                flow {
                    rounds++
                    if (rounds == 1) {
                        emit(toolCall("completed", "read"))
                        emit(ProviderEvent.Completed)
                    } else {
                        assertEquals(1, exchanges.size)
                        if (rounds == 3) assertTrue(tools.isEmpty())
                        emit(ProviderEvent.Failed("Software caused connection abort"))
                    }
                }
            },
            listOf(
                tool("read") { id, _ ->
                    actions++
                    AgentToolResult(id, ToolResultContent.Text("Evidence"), false)
                }
            )
        ).toList()
        assertEquals(3, rounds)
        assertEquals(1, actions)
        assertEquals(1, events.count { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
    }

    @Test fun `three page conversion failures leave a fourth URL readable on the same host`() = runBlocking {
        val executed = mutableListOf<String>()
        val urls = (1..4).map { "https://pages.example/article-$it" }
        val reader = tool("read_url") { id, args ->
            val url = (args.getValue("url") as kotlinx.serialization.json.JsonPrimitive).content
            executed += url
            if (url == urls.last()) {
                AgentToolResult(id, ToolResultContent.Text("Evidence"), isError = false)
            } else {
                AgentToolResult(id, ToolResultContent.Text("Cannot convert this page"), isError = true, errorCode = "READER_FAILED", dispatched = true)
            }
        }
        AgentRunner(AgentRunLimits(maxRounds = 8)).run(
            session { _, exchanges ->
                flow {
                    urls.getOrNull(exchanges.size)?.let { url ->
                        emit(ProviderEvent.ToolCall("page-${exchanges.size}", "read_url", buildJsonObject { put("url", url) }))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(reader)
        ).toList()
        assertEquals(urls, executed)
    }

    @Test fun `read url circuit pauses only the failing host`() = runBlocking {
        val executed = mutableListOf<String>()
        val reader = tool("read_url") { id, args ->
            val url = (args.getValue("url") as kotlinx.serialization.json.JsonPrimitive).content
            executed += url
            AgentToolResult(id, ToolResultContent.Text(if (url.contains("blocked")) "Temporary network timeout" else "Evidence"), url.contains("blocked"))
        }
        val urls = listOf("https://blocked.example/a", "https://blocked.example/b", "https://blocked.example/c", "https://blocked.example/d", "https://healthy.example/a")
        val events = AgentRunner(AgentRunLimits(maxRounds = 8)).run(
            session { tools, exchanges ->
                flow {
                    assertTrue(tools.any { it.name == "read_url" })
                    urls.getOrNull(exchanges.size)?.let { url ->
                        emit(ProviderEvent.ToolCall("read-${exchanges.size}", "read_url", buildJsonObject { put("url", url) }))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(reader)
        ).toList()
        assertEquals(urls.take(3) + urls.last(), executed)
        assertEquals(3, executed.count { "blocked" in it })
        assertTrue(events.filterIsInstance<AgentRunEvent.ToolFinished>().any { it.result.content.toString().contains("other hosts") })
    }

    @Test
    fun `GitHub resource and permission failures do not disable later valid operations`() = runBlocking {
        var executions = 0
        val github = tool("github__github_api") { id, _ ->
            executions++
            AgentToolResult(
                id,
                ToolResultContent.Text(
                    if (executions <= 3) "GITHUB_NOT_FOUND_OR_HIDDEN: invalid path" else "Found valid resource"
                ),
                executions <= 3
            )
        }
        AgentRunner(AgentRunLimits(maxRounds = 8)).run(
            session { tools, exchanges ->
                flow {
                    assertTrue(tools.any { it.name == "github__github_api" })
                    if (exchanges.size < 4) {
                        emit(
                            ProviderEvent.ToolCall(
                                "github-${exchanges.size}",
                                "github__github_api",
                                buildJsonObject {
                                    put("action", "read_code")
                                    put("path", if (exchanges.size < 3) "missing-${exchanges.size}.kt" else "src/Valid.kt")
                                }
                            )
                        )
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(github)
        ).toList()
        assertEquals(4, executions)
    }

    @Test
    fun `partial delegation allows primary GitHub recovery after helper capability failure`() = runBlocking {
        var writes = 0
        val delegate = tool("delegate_to_model") { id, _ ->
            AgentToolResult(id, ToolResultContent.Text("Helper lacks GitHub access. Use primary GitHub tools."), true)
        }
        val github = tool("github__work") { id, _ ->
            writes++
            AgentToolResult(id, ToolResultContent.Text("Draft PR created"), false)
        }
        val resolved = listOf(delegate, github).map {
            dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool(it, null, null, it.definition.name, it.definition.name)
        }
        val tools = dev.chungjungsoo.gptmobile.data.agent.tool.primaryDelegationTools(resolved, true, 25).map { it.tool }
        val events = AgentRunner().run(
            session { schemas, exchanges ->
                flow {
                    assertTrue(schemas.any { it.name == "github__work" })
                    when (exchanges.size) {
                        0 -> emit(toolCall("delegate", "delegate_to_model"))
                        1 -> {
                            assertTrue(exchanges.single().results.single().isError)
                            emit(toolCall("write", "github__work"))
                        }
                        else -> emit(ProviderEvent.TextDelta("Draft PR created"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            tools
        ).toList()
        assertEquals(1, writes)
        assertEquals(2, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `irreducible context is rejected before dispatch`() = runBlocking {
        var dispatched = false
        val session = session { _, _ ->
            dispatched = true
            flow { emit(ProviderEvent.Completed) }
        }
        val tool = tool { id, _ -> AgentToolResult(id, ToolResultContent.Text("source"), false) }
        val events = AgentRunner(AgentRunLimits(contextTokens = 2048, initialContextTokens = 1600, finalResponseReserveTokens = 256)).run(session, listOf(tool)).toList()
        assertFalse(dispatched)
        assertTrue(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
    }

    @Test
    fun `exhausted search output closes tool use and requests the final answer`() = runBlocking {
        val limits = AgentRunLimits(maxToolOutputBytes = 32)
        val bound = ToolExecutionBudget(limits).bind(
            tool("web_search") { callId, _ ->
                AgentToolResult(callId, ToolResultContent.Text("Useful source " + "x".repeat(100)), false)
            }
        )
        val events = AgentRunner(limits).run(
            session { tools, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(toolCall("search", "web_search"))
                    } else {
                        assertTrue(tools.isEmpty())
                        val resultText = (exchanges.single().results.single().content as ToolResultContent.Text).text
                        assertTrue(resultText.contains("Useful source"))
                        assertTrue(resultText.contains("tool-result byte budget is exhausted"))
                        assertFalse(resultText.contains("tool-call allowance is exhausted"))
                        emit(ProviderEvent.TextDelta("Answer from the source"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(bound)
        ).toList()
        assertTrue(events.filterIsInstance<AgentRunEvent.Provider>().any { it.event is ProviderEvent.TextDelta })
        assertTrue(
            events.filterIsInstance<AgentRunEvent.Notice>().any {
                it.message.contains("Tool-result byte budget reached: 32/32 bytes used")
            }
        )
    }

    @Test
    fun spentSearchAndPageBudgetsDisappearBeforeAnotherProposalWithoutLosingOtherTools() = runBlocking {
        for (prepaid in listOf(false, true)) {
            val policy = dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch(IntelligenceEffort.PRO, 1, 1, 5, 1000)
            if (prepaid) assertTrue(policy.reserveSearch())
            val limits = AgentRunLimits(maxRounds = 4, maxToolCalls = 64, maxToolOutputBytes = 24_576)
            val budget = ToolExecutionBudget(limits)
            fun source(name: String, capability: AgentToolCapability, spend: () -> Boolean) = budget.bind(object : AgentTool {
                override val definition = AgentToolDefinition(name, "Read source", buildJsonObject {}, capabilities = setOf(capability))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    assertTrue(spend())
                    return AgentToolResult(callId, ToolResultContent.Text("Retained evidence"), false)
                }
            })
            val search = source("web_search", AgentToolCapability.WEB_SEARCH, policy::reserveSearch)
            val reader = source("read_url", AgentToolCapability.PAGE_READER, policy::reservePage)
            val unrelated = budget.bind(tool("unrelated"))
            val provider = session { offered, exchanges ->
                flow {
                    val names = offered.map { it.name }
                    assertTrue("unrelated" in names)
                    assertEquals(policy.usedSearches == 0, "web_search" in names)
                    assertEquals(policy.usedPages == 0, "read_url" in names)
                    when {
                        policy.usedSearches == 0 -> emit(toolCall("search", "web_search"))
                        policy.usedPages == 0 -> emit(toolCall("page", "read_url"))
                        else -> {
                            assertTrue(exchanges.all { it.results.all { result -> !result.isError } })
                            emit(ProviderEvent.TextDelta("Answer using retained evidence"))
                        }
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val events = kotlinx.coroutines.withContext(policy) {
                AgentRunner(limits).run(provider, listOf(search, reader, unrelated)).toList()
            }
            assertEquals(if (prepaid) 1 else 2, budget.usedCalls())
            assertEquals(1, policy.usedSearches)
            assertEquals(1, policy.usedPages)
            assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
        }
    }

    @Test
    fun exhaustedOrdinaryResultsKeepAnAdmittedSourceAvailableIncludingLateDiscovery() = runBlocking {
        for (lateDiscovery in listOf(false, true)) {
            val limits = AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 512)
            val budget = ToolExecutionBudget(limits)
            var ordinaryCalls = 0
            var sourceCalls = 0
            var source: AgentTool? = null
            fun sourceTool(): AgentTool = source ?: budget.bind(object : AgentTool {
                override val definition = AgentToolDefinition("read_url", "Read bounded source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    sourceCalls++
                    return AgentToolResult(callId, ToolResultContent.Text("Verified source " + "evidence ".repeat(100)), false)
                }
            }).also { source = it }
            val ordinary = budget.bind(
                tool("local_assist_plan") { callId, _ ->
                    ordinaryCalls++
                    AgentToolResult(callId, ToolResultContent.Text("d".repeat(512)), false)
                }
            )
            val initial = if (lateDiscovery) listOf(ordinary) else listOf(ordinary, sourceTool())
            val events = AgentRunner(limits).run(
                session { tools, exchanges ->
                    flow {
                        when (exchanges.size) {
                            0 -> emit(toolCall("directory", "local_assist_plan"))
                            1 -> {
                                assertTrue(exchanges.single().results.single().outputBudgetExhausted)
                                assertEquals(ToolOutputBudgetScope.ORDINARY_RESULTS, exchanges.single().results.single().outputBudgetScope)
                                assertTrue(tools.any { it.name == "read_url" })
                                assertFalse(tools.any { it.name == "local_assist_plan" })
                                emit(toolCall("source", "read_url"))
                            }
                            else -> {
                                assertFalse(exchanges.last().results.single().outputBudgetExhausted)
                                emit(ProviderEvent.TextDelta("Answer from the acquired source"))
                            }
                        }
                        emit(ProviderEvent.Completed)
                    }
                },
                initial,
                dynamicTools = { if (lateDiscovery && ordinaryCalls > 0) listOf(sourceTool()) else emptyList() }
            ).toList()
            assertEquals(1, ordinaryCalls)
            assertEquals(1, sourceCalls)
            assertEquals(2, budget.usedCalls())
            assertFalse(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Tool-result byte budget reached") })
            assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
        }
    }

    @Test
    fun untypedOutputExhaustionStillStopsWhenAnIndependentSourceHasCapacity() = runBlocking {
        val limits = AgentRunLimits(maxToolCalls = 4, maxToolOutputBytes = 512)
        val budget = ToolExecutionBudget(limits)
        val source = budget.bind(object : AgentTool {
            override val definition = AgentToolDefinition("read_url", "Read bounded source", buildJsonObject {}, capabilities = setOf(AgentToolCapability.PAGE_READER))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Unknown output exhaustion cannot authorize source dispatch")
        })
        val events = AgentRunner(limits).run(
            session { tools, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(toolCall("unknown", "legacy_tool"))
                    } else {
                        assertTrue(tools.isEmpty())
                        emit(ProviderEvent.TextDelta("Retained partial answer"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(source, tool("legacy_tool") { callId, _ -> AgentToolResult(callId, ToolResultContent.Text("Unknown budget stop"), true, outputBudgetExhausted = true) })
        ).toList()
        assertEquals(0, budget.usedCalls())
        assertTrue(events.filterIsInstance<AgentRunEvent.Notice>().any { it.message.contains("Tool-result byte budget reached") })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `shared child call budget notice uses shared counters rather than top level call count`() = runBlocking {
        val budgeted = object : AgentTool {
            override val definition = AgentToolDefinition("delegate_to_model", "", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId = callId,
                content = ToolResultContent.Text("completed delegated evidence"),
                isError = false,
                toolCallBudgetExhausted = true,
                toolCallBudgetUsed = 9,
                toolCallBudgetLimit = 9,
                toolCallBudgetConfigured = 10,
                toolCallBudgetReserved = 1
            )
        }
        val events = AgentRunner(AgentRunLimits(maxToolCalls = 50)).run(
            session { tools, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(toolCall("delegate", "delegate_to_model"))
                    } else {
                        assertTrue(tools.isEmpty())
                        emit(ProviderEvent.TextDelta("Answer from completed evidence"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(budgeted)
        ).toList()

        assertTrue(
            events.filterIsInstance<AgentRunEvent.Notice>().any {
                it.message.contains("Shared tool-call limit reached: 9/9") &&
                    it.message.contains("10 configured, 1 reserved")
            }
        )
    }

    @Test
    fun `approval latency is not charged to tool timeout by the runner`() = kotlinx.coroutines.test.runTest {
        val limits = AgentRunLimits(toolTimeoutMillis = 5)
        val bound = ToolExecutionBudget(limits).bind(
            tool("write") { callId, _ ->
                AgentToolResult(callId, ToolResultContent.Text("saved"), isError = false)
            }
        ) { _, _ ->
            delay(40)
            true
        }
        val events = AgentRunner(limits).run(
            session { _, exchanges ->
                if (exchanges.isEmpty()) {
                    flow {
                        emit(toolCall("call", "write"))
                        emit(ProviderEvent.Completed)
                    }
                } else {
                    flow {
                        emit(ProviderEvent.TextDelta("done"))
                        emit(ProviderEvent.Completed)
                    }
                }
            },
            listOf(bound)
        ).toList()
        assertFalse(events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.isError)
    }

    @Test
    fun `no tool run calls provider once and preserves text completion`() = runBlocking {
        val calls = AtomicInteger()
        val session = session { tools, exchanges ->
            assertTrue(tools.isEmpty())
            assertTrue(exchanges.isEmpty())
            calls.incrementAndGet()
            flow {
                emit(ProviderEvent.TextDelta("answer"))
                emit(ProviderEvent.Completed)
            }
        }

        val events = AgentRunner().run(session, emptyList()).toList()

        assertEquals(1, calls.get())
        assertEquals(
            listOf(
                AgentRunEvent.Provider(ProviderEvent.TextDelta("answer")),
                AgentRunEvent.Provider(ProviderEvent.Completed)
            ),
            events
        )
    }

    @Test
    fun `independent tool calls execute with at most four concurrent calls`() = runBlocking {
        val providerCalls = AtomicInteger()
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val session = session { _, exchanges ->
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    repeat(6) { index ->
                        emit(toolCall("call_$index", "lookup_$index", buildJsonObject { put("index", index) }))
                    }
                    emit(ProviderEvent.Completed)
                }

                else -> flow {
                    assertEquals((0 until 6).map { "call_$it" }, exchanges.single().calls.map { it.callId })
                    assertEquals((0 until 6).map { "call_$it" }, exchanges.single().results.map { it.callId })
                    emit(ProviderEvent.TextDelta("done"))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val tools = (0 until 6).map { index ->
            tool("lookup_$index") { callId, _ ->
                val current = active.incrementAndGet()
                maxActive.updateAndGet { maxOf(it, current) }
                delay(30)
                active.decrementAndGet()
                AgentToolResult(callId, ToolResultContent.Text("ok"), isError = false)
            }
        }

        val events = AgentRunner(
            limits = AgentRunLimits(maxConcurrentTools = 4)
        ).run(session, tools).toList()

        assertEquals(4, maxActive.get())
        assertEquals(6, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertTrue(events.contains(AgentRunEvent.Provider(ProviderEvent.TextDelta("done"))))
    }

    @Test
    fun `same tool queue does not consume concurrency slots needed by other tools`() = runBlocking {
        val independentFinished = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val slow = tool("slow") { id, _ ->
            val count = active.incrementAndGet()
            maximum.updateAndGet { maxOf(it, count) }
            independentFinished.await()
            active.decrementAndGet()
            AgentToolResult(id, ToolResultContent.Text("ok"), false)
        }
        val independent = tool("independent") { id, _ ->
            independentFinished.complete(Unit)
            AgentToolResult(id, ToolResultContent.Text("ok"), false)
        }
        val events = AgentRunner(AgentRunLimits(maxConcurrentTools = 2, toolTimeoutMillis = 1000)).run(
            session { _, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        repeat(4) { emit(toolCall("slow-$it", "slow")) }
                        emit(toolCall("independent", "independent"))
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(slow, independent)
        ).toList()
        assertEquals(1, maximum.get())
        assertEquals(5, events.filterIsInstance<AgentRunEvent.ToolFinished>().size)
        assertFalse(events.filterIsInstance<AgentRunEvent.ToolFinished>().any { it.result.isError })
    }

    @Test
    fun `parallel failure burst counts once per round instead of once per invocation`() = runBlocking {
        var executions = 0
        val failing = tool("lookup") { id, _ ->
            executions++
            AgentToolResult(id, ToolResultContent.Text("network unavailable"), true)
        }
        var round = 0
        AgentRunner(AgentRunLimits(maxRounds = 8, maxToolCalls = 20)).run(
            session { tools, _ ->
                flow {
                    if (tools.isNotEmpty()) {
                        repeat(4) { emit(toolCall("$round-$it", "lookup")) }
                        round++
                    }
                    emit(ProviderEvent.Completed)
                }
            },
            listOf(failing)
        ).toList()
        assertEquals(3, round)
        assertEquals(12, executions)
    }

    @Test
    fun `usage snapshots collapse within a round and add across tool rounds`() = runBlocking {
        val providerCalls = AtomicInteger()
        val session = session { _, _ ->
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    emit(ProviderEvent.Usage(inputTokens = 100, outputTokens = 10, totalTokens = 110))
                    emit(ProviderEvent.Usage(inputTokens = 100, outputTokens = 20, totalTokens = 120))
                    emit(toolCall("usage_call"))
                    emit(ProviderEvent.Completed)
                }

                else -> flow {
                    emit(ProviderEvent.Usage(inputTokens = 150, outputTokens = 25, totalTokens = 175))
                    emit(ProviderEvent.Usage(inputTokens = 150, outputTokens = 30, totalTokens = 180))
                    emit(ProviderEvent.TextDelta("done"))
                    emit(ProviderEvent.Completed)
                }
            }
        }

        val events = AgentRunner().run(session, listOf(tool())).toList()
        val usage = events
            .filterIsInstance<AgentRunEvent.Provider>()
            .mapNotNull { it.event as? ProviderEvent.Usage }

        assertEquals(
            listOf(
                ProviderEvent.Usage(inputTokens = 100, outputTokens = 20, totalTokens = 120, cumulative = false),
                ProviderEvent.Usage(inputTokens = 150, outputTokens = 30, totalTokens = 180, cumulative = false)
            ),
            usage
        )
        assertEquals(300, usage.sumOf { it.totalTokens ?: 0 })
    }

    @Test
    fun `provider completion is emitted only after the final tool round`() = runBlocking {
        val providerCalls = AtomicInteger()
        val session = session { _, _ ->
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    emit(toolCall("call_1"))
                    emit(ProviderEvent.Completed)
                }

                else -> flow {
                    emit(ProviderEvent.TextDelta("final"))
                    emit(ProviderEvent.Completed)
                }
            }
        }

        val events = AgentRunner().run(session, listOf(tool())).toList()

        assertEquals(1, events.count { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
        assertTrue(events.indexOf(AgentRunEvent.Provider(ProviderEvent.TextDelta("final"))) < events.indexOf(AgentRunEvent.Provider(ProviderEvent.Completed)))
    }

    @Test
    fun `provider failure terminates the run without completion or another round`() = runBlocking {
        val providerCalls = AtomicInteger()
        val session = session { _, _ ->
            providerCalls.incrementAndGet()
            flow {
                emit(ProviderEvent.Failed("provider failed"))
                emit(ProviderEvent.Completed)
            }
        }

        val events = AgentRunner().run(session, emptyList()).toList()

        assertEquals(1, providerCalls.get())
        val failure = (events.single() as AgentRunEvent.Provider).event as ProviderEvent.Failed
        assertEquals("provider failed", failure.message)
        assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
        assertEquals(JsonPrimitive("model_invocation"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertFalse(requireNotNull(failure.failureDetails).containsKey("dispatched"))
    }

    @Test
    fun `circuit breaker exception in provider stream emits classified error`() = runBlocking {
        val providerCalls = AtomicInteger()
        val session = session { _, _ ->
            providerCalls.incrementAndGet()
            flow {
                throw CircuitBreakerOpenException(3000L, "test-provider")
            }
        }

        val events = AgentRunner().run(session, emptyList()).toList()

        assertEquals(1, providerCalls.get())
        assertEquals(
            listOf(
                AgentRunEvent.Provider(
                    ProviderEvent.Failed(
                        "Service temporarily unavailable due to high error rates. Please wait a moment before trying again.",
                        errorCode = "CIRCUIT_BREAKER_OPEN",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "provider_admission")
                            put("dispatched", false)
                            put("retry_after_ms", 3000L)
                        }
                    )
                )
            ),
            events
        )
    }

    @Test fun unknownToolRecoveryUsesOnlyTheCatalogFromThisRound() = runBlocking {
        for ((discover, field) in listOf(true to "url", true to "evidence_id", false to "url")) {
            val offered = if (discover) ProgressiveToolCatalog.NAME else "lookup"
            var observed = false
            val provider = session { _, exchanges ->
                flow {
                    if (exchanges.isEmpty()) {
                        emit(toolCall("unknown", "unregistered_fixture", buildJsonObject { put(field, "private-value") }))
                    } else {
                        val result = exchanges.last().results.single()
                        assertFalse(result.dispatched)
                        assertEquals("TOOL_NOT_AVAILABLE", result.errorCode)
                        val text = (result.content as ToolResultContent.Text).text
                        observed = true
                        assertTrue(text.contains(offered))
                        assertFalse(text.contains("filtered_fixture"))
                        assertFalse(text.contains("private-value"))
                        val query = if (field == "url") "url" else "evidence"
                        assertEquals(discover, text.contains(buildJsonObject { put("query", query) }.toString()))
                        assertTrue(if (discover) text.contains("look up this capability") else text.contains("explain what is missing"))
                        assertEquals(if (discover) JsonPrimitive(offered) else null, result.executionReceipt?.get("suggested_tool"))
                        emit(ProviderEvent.TextDelta("done"))
                    }
                    emit(ProviderEvent.Completed)
                }
            }
            val calls = AtomicInteger()
            val available = tool(offered) { _, _ ->
                calls.incrementAndGet()
                error("unexpected dispatch")
            }
            AgentRunner().run(provider, listOf(available, tool("filtered_fixture")), selectDefinitions = { definitions -> definitions.filter { it.name == offered } }).toList()
            assertTrue(observed)
            assertEquals(0, calls.get())
        }
    }

    @Test fun `unknown model boundary exception cannot become a tool incident or authorize replay`() = runBlocking {
        for (synchronous in listOf(true, false)) {
            val providerCalls = AtomicInteger()
            val toolExecutions = AtomicInteger()
            val cause = IllegalStateException("private response body", IllegalArgumentException("private input")).apply {
                stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.data.agent.Adapter", "invoke", "private-file", 42))
            }
            val provider = session { _, _ ->
                providerCalls.incrementAndGet()
                if (synchronous) throw cause
                flow { throw cause }
            }
            val availableTool = tool { callId, _ ->
                toolExecutions.incrementAndGet()
                AgentToolResult(callId, ToolResultContent.Text("saved result"), false)
            }

            val failure = AgentRunner().run(provider, listOf(availableTool)).toList()
                .filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()

            assertEquals(1, providerCalls.get())
            assertEquals(0, toolExecutions.get())
            assertEquals("PROVIDER_INVOCATION_FAILED", failure.errorCode)
            assertEquals(JsonPrimitive("model_invocation"), failure.failureDetails?.get("failed_stage"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
            assertFalse(failure.failureDetails.orEmpty().containsKey("dispatched"))
            assertEquals(JsonPrimitive("AGENT_ROUND_CATCH"), failure.failureDetails?.get("incident_capture_site"))
            assertEquals(JsonPrimitive("IllegalStateException"), failure.failureDetails?.get("exception_report_type"))
            assertTrue(failure.failureDetails?.get("exception_application_frames").toString().contains("dev.chungjungsoo.gptmobile.data.agent.Adapter.invoke:42"))
            val fingerprint = failure.failureDetails?.get("exception_fingerprint") as? JsonPrimitive
            assertTrue(fingerprint?.content?.matches(Regex("[a-f0-9]{64}")) == true)
            assertFalse(failure.failureDetails.toString().contains("private"))
            val retained = ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails)
            assertEquals("PROVIDER_INVOCATION_FAILED", retained.category)
            assertEquals(listOf("java.lang.IllegalStateException", "java.lang.IllegalArgumentException"), retained.causeTypes)
            assertFalse(retained.retryAllowed)
            assertEquals(RemoteRequestAcceptance.UNKNOWN, retained.remoteAcceptance)
            // The reporter retains the typed category rather than downgrading it to CHAT_FAILED.
            assertEquals("PROVIDER_INVOCATION_FAILED", dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportCodes.select(failure.errorCode, "CHAT_FAILED"))
            assertEquals("TOOL_FAILURE", ToolFailureMetadata.classify(cause))
        }
    }

    @Test fun `gateway uncertainty cannot become a no dispatch circuit rejection`() = runBlocking {
        for (code in listOf("GATEWAY_OUTCOME_UNKNOWN", "REMOTE_OUTCOME_UNKNOWN")) {
            val providerCalls = AtomicInteger()
            val session = session { _, _ ->
                providerCalls.incrementAndGet()
                flow { throw CircuitBreakerOpenException(3000L, "test-provider", "$code: prior gateway request needs reconciliation") }
            }
            val failure = AgentRunner().run(session, emptyList()).toList()
                .filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(1, providerCalls.get())
            assertEquals("GATEWAY_OUTCOME_UNKNOWN", failure.errorCode)
            assertEquals(JsonPrimitive("gateway_dispatch"), failure.failureDetails?.get("failed_stage"))
            assertFalse(failure.failureDetails.orEmpty().containsKey("dispatched"))
            assertFalse(ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails).retryAllowed)
        }
    }

    @Test fun `circuit exception after provider output retains dispatch evidence and partial text`() = runBlocking {
        val providerCalls = AtomicInteger()
        val session = session { _, _ ->
            providerCalls.incrementAndGet()
            flow {
                emit(ProviderEvent.TextDelta("Saved partial answer"))
                throw CircuitBreakerOpenException(3000L, "test-provider")
            }
        }
        val events = AgentRunner().run(session, emptyList()).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(1, providerCalls.get())
        assertTrue(events.contains(ProviderEvent.TextDelta("Saved partial answer")))
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("CIRCUIT_BREAKER_OPEN", failure.errorCode)
        assertEquals(JsonPrimitive("model_invocation"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
        assertEquals(RemoteRequestAcceptance.UNKNOWN, ProfileFailureRecord.fromProvider(failure.message, failure.errorCode, failure.failureDetails).remoteAcceptance)
    }

    @Test
    fun `tool call ceiling executes available calls and finalizes gracefully`() = runBlocking {
        val executions = AtomicInteger()
        val providerCalls = AtomicInteger()
        val exposedToolCounts = mutableListOf<Int>()
        val session = session { tools, exchanges ->
            exposedToolCounts += tools.size
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    repeat(12) { emit(toolCall("call_$it")) }
                    emit(ProviderEvent.Completed)
                }
                else -> flow {
                    assertEquals(12, exchanges.single().results.size)
                    emit(ProviderEvent.TextDelta("final"))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val tool = tool { callId, _ ->
            executions.incrementAndGet()
            AgentToolResult(callId, ToolResultContent.Text("ok"), isError = false)
        }

        val events = AgentRunner(AgentRunLimits(maxToolCalls = 12, maxToolCallsPerRound = 12)).run(session, listOf(tool)).toList()

        assertEquals(12, executions.get())
        assertEquals(listOf(1, 0), exposedToolCounts)
        assertTrue(events.any { it is AgentRunEvent.Notice })
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `round ceiling requests one final no-tools synthesis round`() = runBlocking {
        val providerCalls = AtomicInteger()
        val executions = AtomicInteger()
        val exposedToolCounts = mutableListOf<Int>()
        val session = session { tools, _ ->
            val round = providerCalls.getAndIncrement()
            exposedToolCounts += tools.size
            flow {
                if (round < 2) {
                    emit(toolCall("call_$round"))
                } else {
                    emit(ProviderEvent.TextDelta("Final answer from available results."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val tool = tool { callId, _ ->
            executions.incrementAndGet()
            AgentToolResult(callId, ToolResultContent.Text("ok"), isError = false)
        }

        val events = AgentRunner(
            limits = AgentRunLimits(maxRounds = 2)
        ).run(session, listOf(tool)).toList()

        assertEquals(3, providerCalls.get())
        assertEquals(2, executions.get())
        assertEquals(listOf(1, 1, 0), exposedToolCounts)
        assertTrue(events.any { it is AgentRunEvent.Notice })
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `ordinary tool stops at the configured call allowance`() = runBlocking {
        val executions = AtomicInteger()
        val providerCalls = AtomicInteger()
        val repeated = tool("ordinary_lookup") { id, _ ->
            executions.incrementAndGet()
            AgentToolResult(id, ToolResultContent.Text("ok"), false)
        }
        val session = session { tools, exchanges ->
            val round = providerCalls.getAndIncrement()
            flow {
                if (tools.isNotEmpty()) {
                    emit(toolCall("call-$round", "ordinary_lookup"))
                } else {
                    val finalResult = exchanges.last().results.last().content.toString()
                    assertTrue(finalResult.contains(AgentRunner.FINAL_RESPONSE_INSTRUCTION))
                    assertFalse(finalResult.contains("These tools are disabled or unavailable"))
                    emit(ProviderEvent.TextDelta("finished"))
                }
                emit(ProviderEvent.Completed)
            }
        }

        val events = AgentRunner(AgentRunLimits(maxRounds = 40, maxToolCalls = 24)).run(session, listOf(repeated)).toList()

        assertEquals(24, executions.get())
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `thirty distinct GitHub reads remain executable within the run allowance`() = runBlocking {
        val paths = mutableListOf<String>()
        var rounds = 0
        val read = tool("github_read") { id, arguments ->
            paths += arguments["path"].toString()
            AgentToolResult(id, ToolResultContent.Text("file content"), false)
        }
        val provider = session { _, _ ->
            val round = rounds++
            flow {
                if (round < 30) {
                    emit(toolCall("read-$round", "github_read", buildJsonObject { put("path", "src/File$round.kt") }))
                } else {
                    emit(ProviderEvent.TextDelta("Read all thirty distinct files."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 40, maxToolCalls = 50)).run(provider, listOf(read)).toList()
        assertEquals(30, paths.size)
        assertEquals(30, paths.distinct().size)
        assertFalse(events.filterIsInstance<AgentRunEvent.ToolFinished>().any { it.result.isError })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `identical GitHub read arguments are bounded without disabling other reads`() = runBlocking {
        var executions = 0
        var rounds = 0
        val exposed = mutableListOf<List<String>>()
        val read = tool("github_read") { id, _ ->
            executions++
            AgentToolResult(id, ToolResultContent.Text("file content"), false)
        }
        val provider = session { tools, _ ->
            exposed += tools.map { it.name }
            val round = rounds++
            flow {
                when {
                    round < 4 -> emit(toolCall("same-$round", "github_read", buildJsonObject { put("path", "src/Same.kt") }))
                    round == 4 -> emit(toolCall("different", "github_read", buildJsonObject { put("path", "src/Different.kt") }))
                    else -> emit(ProviderEvent.TextDelta("Used the retained file results."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner(AgentRunLimits(maxRounds = 10, maxToolCalls = 12)).run(provider, listOf(read)).toList()
        assertEquals(4, executions)
        val reused = events.filterIsInstance<AgentRunEvent.ToolFinished>().single { it.call.callId == "same-3" }
        assertFalse(reused.result.isError)
        assertTrue(reused.result.sharedResult)
        assertFalse(reused.result.dispatched)
        assertTrue(reused.result.content.toString().contains("file content"))
        assertFalse(events.filterIsInstance<AgentRunEvent.ToolFinished>().any { it.result.isError })
        assertTrue("github_read" in exposed[4])
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `persistent identical read suppression finalizes without exhausting observed call budget`() = runBlocking {
        var executions = 0
        var rounds = 0
        val exposed = mutableListOf<List<String>>()
        val read = tool("github_read") { id, _ ->
            executions++
            AgentToolResult(id, ToolResultContent.Text("Retained file evidence"), false)
        }
        val provider = session { tools, _ ->
            exposed += tools.map { it.name }
            val round = rounds++
            flow {
                if (tools.isNotEmpty()) {
                    emit(toolCall("same-$round", "github_read", buildJsonObject { put("path", "src/Same.kt") }))
                } else {
                    emit(ProviderEvent.TextDelta("Answer from retained file evidence."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner().run(provider, listOf(read)).toList()
        assertEquals(3, executions)
        assertEquals(6, rounds)
        assertTrue("github_read" in exposed[4])
        assertTrue(exposed[5].isEmpty())
        val skipped = events.filterIsInstance<AgentRunEvent.ToolFinished>().filter { !it.result.dispatched }
        assertEquals(listOf("same-3", "same-4"), skipped.map { it.call.callId })
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `useful source work resets consecutive suppressed read rounds`() = runBlocking {
        val paths = mutableListOf<String>()
        var rounds = 0
        val read = tool("github_read") { id, arguments ->
            paths += arguments.getValue("path").toString()
            AgentToolResult(id, ToolResultContent.Text("Retained source evidence"), false)
        }
        val provider = session { tools, _ ->
            val round = rounds++
            flow {
                if (tools.isEmpty()) {
                    emit(ProviderEvent.TextDelta("Answer from all retained sources."))
                } else {
                    val path = when (round) {
                        4 -> "src/Second.kt"
                        6 -> "src/Third.kt"
                        else -> "src/Same.kt"
                    }
                    emit(toolCall("read-$round", "github_read", buildJsonObject { put("path", path) }))
                }
                emit(ProviderEvent.Completed)
            }
        }
        val events = AgentRunner().run(provider, listOf(read)).toList()
        assertEquals(10, rounds)
        assertEquals(5, paths.size)
        assertEquals(3, paths.distinct().size)
        val skipped = events.filterIsInstance<AgentRunEvent.ToolFinished>().filter { !it.result.dispatched }
        assertEquals(listOf("read-3", "read-5", "read-7", "read-8"), skipped.map { it.call.callId })
        assertFalse(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.Failed })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `tool is circuit broken after three consecutive errors`() = runBlocking {
        val executions = AtomicInteger()
        val failing = tool("github__github_api") { id, _ ->
            executions.incrementAndGet()
            AgentToolResult(id, ToolResultContent.Text("bad request"), true)
        }
        var round = 0
        val session = session { tools, _ ->
            flow {
                if (tools.isNotEmpty()) {
                    emit(toolCall("failure-${round++}", "github__github_api"))
                } else {
                    emit(ProviderEvent.TextDelta("fallback answer"))
                }
                emit(ProviderEvent.Completed)
            }
        }

        val events = AgentRunner(AgentRunLimits(maxRounds = 10)).run(session, listOf(failing)).toList()

        assertEquals(3, executions.get())
        assertTrue(events.any { it is AgentRunEvent.Provider && it.event is ProviderEvent.TextDelta })
        assertEquals(AgentRunEvent.Provider(ProviderEvent.Completed), events.last())
    }

    @Test
    fun `tool output is bounded before persistence and provider replay`() = runBlocking {
        val providerCalls = AtomicInteger()
        var replayedResult: AgentToolResult? = null
        val session = session { _, exchanges ->
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    emit(toolCall("bounded_call"))
                    emit(ProviderEvent.Completed)
                }

                else -> flow {
                    replayedResult = exchanges.single().results.single()
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val tool = tool { callId, _ ->
            AgentToolResult(callId, ToolResultContent.Text("abcdefghij"), isError = false)
        }

        val events = AgentRunner(
            limits = AgentRunLimits(maxToolOutputBytes = 5)
        ).run(session, listOf(tool)).toList()

        assertEquals(ToolResultContent.Text("abcde"), replayedResult?.content)
        assertEquals(
            ToolResultContent.Text("abcde"),
            events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result.content
        )
    }

    @Test
    fun `tool definition rejection retries once without tools before execution`() = runBlocking {
        val exposedTools = mutableListOf<List<AgentToolDefinition>>()
        val session = session { tools, _ ->
            exposedTools += tools
            if (tools.isNotEmpty()) {
                throw ToolDefinitionsRejectedException("unsupported")
            }
            flow {
                emit(ProviderEvent.TextDelta("chat fallback"))
                emit(ProviderEvent.Completed)
            }
        }

        val events = AgentRunner().run(session, listOf(tool())).toList()

        assertEquals(listOf(1, 0), exposedTools.map { it.size })
        assertTrue(events.contains(AgentRunEvent.Notice("Tools unavailable for this model.", persistent = true)))
        assertTrue(events.contains(AgentRunEvent.Provider(ProviderEvent.TextDelta("chat fallback"))))
    }

    @Test
    fun `tool definition fallback cannot execute an unexposed tool call`() = runBlocking {
        val providerCalls = AtomicInteger()
        val executions = AtomicInteger()
        val session = session { tools, exchanges ->
            when (providerCalls.getAndIncrement()) {
                0 -> throw ToolDefinitionsRejectedException("unsupported")

                1 -> flow {
                    assertTrue(tools.isEmpty())
                    emit(toolCall("unexpected_call"))
                    emit(ProviderEvent.Completed)
                }

                else -> flow {
                    assertTrue(tools.isEmpty())
                    assertTrue(exchanges.single().results.single().isError)
                    emit(ProviderEvent.TextDelta("chat fallback"))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val tool = tool { callId, _ ->
            executions.incrementAndGet()
            AgentToolResult(callId, ToolResultContent.Text("executed"), isError = false)
        }

        val events = AgentRunner().run(session, listOf(tool)).toList()

        assertEquals(0, executions.get())
        assertTrue(events.contains(AgentRunEvent.Notice("Tools unavailable for this model.", persistent = true)))
        assertTrue(events.contains(AgentRunEvent.Provider(ProviderEvent.TextDelta("chat fallback"))))
    }

    @Test
    fun `tool definition rejection never retries after a tool executes`() = runBlocking {
        val providerCalls = AtomicInteger()
        val executions = AtomicInteger()
        val session = session { _, _ ->
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    emit(toolCall("side_effect_call"))
                    emit(ProviderEvent.Completed)
                }

                else -> throw ToolDefinitionsRejectedException("unsupported after call")
            }
        }
        val tool = tool { callId, _ ->
            executions.incrementAndGet()
            AgentToolResult(callId, ToolResultContent.Text("done"), isError = false)
        }

        val events = AgentRunner().run(session, listOf(tool)).toList()

        assertEquals(2, providerCalls.get())
        assertEquals(1, executions.get())
        assertFalse(events.any { it is AgentRunEvent.Notice })
        assertTrue((events.last() as AgentRunEvent.Provider).event is ProviderEvent.Failed)
    }

    @Test
    fun `tool timeout becomes an error result and the model can continue`() = runBlocking {
        val providerCalls = AtomicInteger()
        var replayedResult: AgentToolResult? = null
        val session = session { _, exchanges ->
            when (providerCalls.getAndIncrement()) {
                0 -> flow {
                    emit(toolCall("slow_call"))
                    emit(ProviderEvent.Completed)
                }

                else -> flow {
                    replayedResult = exchanges.single().results.single()
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val tool = tool { _, _ -> awaitCancellation() }

        AgentRunner(
            limits = AgentRunLimits(toolTimeoutMillis = 20)
        ).run(session, listOf(tool)).toList()

        assertEquals(true, replayedResult?.isError)
        assertEquals(
            ToolResultContent.Text("Tool 'lookup' timed out after 20 ms."),
            replayedResult?.content
        )
    }

    @Test
    fun `expired accepted task budget never dispatches another provider request`() = runBlocking {
        val session = session { _, _ ->
            error("An expired accepted task budget must not dispatch another model call")
        }
        val events = AgentRunner(
            limits = AgentRunLimits(runTimeoutMillis = 0L, githubTask = true)
        ).run(session, emptyList()).toList()

        val failure = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("GITHUB_TASK_INCOMPLETE", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED"), failure.failureDetails?.get("stop_reason"))
    }

    @Test
    fun `run timeout message uses configured duration`() = runBlocking {
        val session = session { _, _ ->
            flow { awaitCancellation() }
        }

        val events = AgentRunner(
            limits = AgentRunLimits(runTimeoutMillis = 20)
        ).run(session, emptyList()).toList()

        assertEquals(
            AgentRunEvent.Provider(ProviderEvent.Failed("Agent run timed out after 20 ms.", errorCode = "TIMEOUT")),
            events.single()
        )
    }

    @Test(timeout = 5000)
    fun `external cancellation keeps already emitted partial text and does not complete`() = runBlocking {
        val partialSeen = CompletableDeferred<Unit>()
        val events = mutableListOf<AgentRunEvent>()
        val session = session { _, _ ->
            flow {
                emit(ProviderEvent.TextDelta("partial"))
                awaitCancellation()
            }
        }

        val job = launch {
            AgentRunner().run(session, emptyList()).collect { event ->
                events += event
                partialSeen.complete(Unit)
            }
        }
        partialSeen.await()
        job.cancelAndJoin()

        assertEquals(
            listOf(AgentRunEvent.Provider(ProviderEvent.TextDelta("partial"))),
            events
        )
    }

    @Test fun nativeProviderPartialReceiptPreservesAnswerAndPendingCheckpointWithoutCompleting() = runBlocking {
        for (unresolved in listOf(false, true)) {
            val checkpoint = ToolBatchCheckpoint(null, "native-receipt-$unresolved")
            val call = toolCall("native-read", "native_search")
            val answer = "The successful source remains available in the answer."
            var requests = 0
            var callbacks = 0
            val provider = object : AgentProviderSession {
                override val handlesToolsInternally: Boolean = true
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                    requests++
                    assertTrue(exchanges.isEmpty())
                    emit(call)
                    checkpoint.enqueue(listOf(call))
                    val receipt = checkpoint.execute(call, replayableRead = true) {
                        callbacks++
                        AgentToolResult(
                            call.callId,
                            ToolResultContent.Text("Successful source retained from native callback."),
                            isError = false,
                            executionReceipt = buildJsonObject { if (unresolved) put("requires_reconciliation", true) }
                        )
                    }
                    emit(ProviderEvent.ToolResult(call, receipt))
                    emit(ProviderEvent.TextDelta(answer))
                    emit(ProviderEvent.Completed)
                }
            }
            val observed = mutableListOf<AgentToolResult>()
            val events = AgentRunner(checkpoint = checkpoint, onToolResult = { _, result -> observed += result }, loopAllowanceOwner = "accepted-native-run")
                .run(provider, emptyList()).toList()
            val output = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val result = events.filterIsInstance<AgentRunEvent.ToolFinished>().single().result
            assertEquals(1, requests)
            assertEquals(1, callbacks)
            assertEquals(listOf(result), observed)
            assertFalse(result.isError)
            assertEquals("Successful source retained from native callback.", (result.content as ToolResultContent.Text).text)
            assertEquals(listOf(answer), output.filterIsInstance<ProviderEvent.TextDelta>().map { it.text })
            if (unresolved) {
                assertFalse(output.any { it is ProviderEvent.Completed })
                val failure = output.filterIsInstance<ProviderEvent.Failed>().single()
                assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
                assertEquals("PARTIAL", failure.taskOutcome)
                assertEquals(JsonPrimitive(true), failure.failureDetails?.get("partial_output_preserved"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
                assertEquals(setOf(call.callId), checkpoint.pendingDispatchedIds())
                assertEquals(listOf(call), checkpoint.recoverySnapshot().unsettledCalls)
                assertFalse(checkpoint.tryReserveAnswerSynthesis("accepted-native-run"))
            } else {
                assertEquals(1, output.count { it is ProviderEvent.Completed })
                assertFalse(output.any { it is ProviderEvent.Failed })
                assertTrue(checkpoint.pendingDispatchedIds().isEmpty())
                assertTrue(checkpoint.hasSettledAnswerEvidence())
            }
        }
    }

    @Test
    fun `engine owned session forwards tool timeline events without another round`() = runBlocking {
        val providerCalls = AtomicInteger()
        val session = object : AgentProviderSession {
            override val handlesToolsInternally: Boolean = true

            override fun streamRound(
                tools: List<AgentToolDefinition>,
                exchanges: List<AgentToolExchange>
            ): Flow<ProviderEvent> {
                providerCalls.incrementAndGet()
                assertTrue(exchanges.isEmpty())
                return flow {
                    emit(toolCall("engine_call"))
                    emit(
                        ProviderEvent.ToolResult(
                            toolCall("engine_call"),
                            AgentToolResult("engine_call", ToolResultContent.Text("from-engine"), isError = false)
                        )
                    )
                    emit(ProviderEvent.TextDelta("final"))
                    emit(ProviderEvent.Completed)
                }
            }
        }

        val events = AgentRunner().run(session, listOf(tool())).toList()

        assertEquals(1, providerCalls.get())
        assertEquals(
            listOf(
                AgentRunEvent.Provider(toolCall("engine_call")),
                AgentRunEvent.ToolFinished(
                    toolCall("engine_call"),
                    AgentToolResult("engine_call", ToolResultContent.Text("from-engine"), isError = false)
                ),
                AgentRunEvent.Provider(ProviderEvent.TextDelta("final")),
                AgentRunEvent.Provider(ProviderEvent.Completed)
            ),
            events
        )
    }

    @Test
    fun `external cancellation during a tool is not converted to a tool error`() = runBlocking {
        val toolStarted = CompletableDeferred<Unit>()
        val events = mutableListOf<AgentRunEvent>()
        val session = session { _, _ ->
            flow {
                emit(toolCall("cancel_call"))
                emit(ProviderEvent.Completed)
            }
        }
        val tool = tool { _, _ ->
            toolStarted.complete(Unit)
            awaitCancellation()
        }

        val job = launch {
            AgentRunner().run(session, listOf(tool)).collect { events += it }
        }
        toolStarted.await()
        job.cancelAndJoin()

        assertFalse(events.any { it is AgentRunEvent.ToolFinished })
        assertFalse(events.any { it == AgentRunEvent.Provider(ProviderEvent.Completed) })
    }

    @Test
    fun `backend throughput survives aggregated usage from a buffered response`() = runBlocking {
        val session = session { _, _ ->
            flow {
                emit(ProviderEvent.TextDelta("one buffered answer"))
                emit(ProviderEvent.Usage(inputTokens = 20, outputTokens = 10, decodeTokensPerSecond = 42.5))
                emit(ProviderEvent.Completed)
            }
        }
        val usage = AgentRunner().run(session, emptyList()).toList()
            .filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Usage>().single()
        assertEquals(42.5, usage.decodeTokensPerSecond!!, .01)
        assertEquals(10, usage.outputTokens)
    }

    @Test
    fun `mixed owner tool calls execute as separate batches and preserve result order`() = runBlocking {
        val executionOrder = mutableListOf<String>()
        val session = session { _, exchanges ->
            flow {
                if (exchanges.isEmpty()) {
                    emit(toolCall("client-1", "client"))
                    emit(toolCall("gateway-1", "gateway"))
                    emit(toolCall("client-2", "client"))
                    emit(toolCall("gateway-2", "gateway"))
                    emit(ProviderEvent.Completed)
                } else {
                    assertEquals(listOf("client-1", "gateway-1", "client-2", "gateway-2"), exchanges.single().calls.map { it.callId })
                    assertEquals(listOf("client-1", "gateway-1", "client-2", "gateway-2"), exchanges.single().results.map { it.callId })
                    emit(ProviderEvent.TextDelta("done"))
                    emit(ProviderEvent.Completed)
                }
            }
        }
        val events = AgentRunner(AgentRunLimits(maxConcurrentTools = 4)).run(
            session,
            listOf(
                tool("client", owner = AgentToolExecutionOwner.CLIENT) { id, _ ->
                    executionOrder += id
                    AgentToolResult(id, ToolResultContent.Text(id), false)
                },
                tool("gateway", owner = AgentToolExecutionOwner.GATEWAY) { id, _ ->
                    executionOrder += id
                    AgentToolResult(id, ToolResultContent.Text(id), false)
                }
            )
        ).toList()

        assertEquals(listOf("client-1", "client-2", "gateway-1", "gateway-2"), executionOrder)
        assertEquals(
            listOf("client-1", "gateway-1", "client-2", "gateway-2"),
            events.filterIsInstance<AgentRunEvent.ToolFinished>().map { it.call.callId }
        )
    }

    private fun session(
        stream: (List<AgentToolDefinition>, List<AgentToolExchange>) -> Flow<ProviderEvent>
    ): AgentProviderSession = object : AgentProviderSession {
        override fun streamRound(
            tools: List<AgentToolDefinition>,
            exchanges: List<AgentToolExchange>
        ): Flow<ProviderEvent> = stream(tools, exchanges)
    }

    private fun toolCall(
        callId: String,
        name: String = "lookup",
        arguments: JsonObject = buildJsonObject {}
    ) = ProviderEvent.ToolCall(callId, name, arguments)

    private fun tool(
        name: String = "lookup",
        owner: AgentToolExecutionOwner = AgentToolExecutionOwner.CLIENT,
        execute: suspend (String, JsonObject) -> AgentToolResult = { callId, _ ->
            AgentToolResult(callId, ToolResultContent.Text("ok"), isError = false)
        }
    ): AgentTool = object : OwnedAgentTool {
        override val executionOwner = owner
        override val definition = AgentToolDefinition(
            name = name,
            description = "test tool",
            inputSchema = buildJsonObject { put("type", "object") }
        )

        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = execute(callId, arguments)
    }
}
