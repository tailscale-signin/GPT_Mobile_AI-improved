package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubIntegrationFinalization
import dev.chungjungsoo.gptmobile.data.agent.GitHubTaskRecovery
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.context.TextTokenEstimate
import dev.chungjungsoo.gptmobile.data.diagnostics.AmpleDiagnosticMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GitHubVerifiedSessionTest {
    @get:Rule val diagnosticMemory = AmpleDiagnosticMemory()

    @Test fun bulkRepairReadsReportsInThreeWavesBeforeDraftingAndKeepsIndependentReceiptIds() = runBlocking {
        val task = "Fix all issues on the GitHub repo."
        val tool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_issue", "github_issue__selected")
        val book = GitHubEvidenceBook("issue-queue", "owner/repo", "main", setOf(tool.name), now = { 1000L })
        book.retainTaskContract(task, 1, listOf(tool), 64)
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("All thirteen reads fit within three independent waves.")
        }
        var left = 64
        val session = GitHubVerifiedSession(
            provider, book, task, { 65536 }, { error("No extraction during intake") }, {}, {},
            now = { 1000L }, authorizedTools = listOf(tool), remainingToolCalls = { left },
            issueEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO
        )
        val ledger = mutableListOf<AgentToolExchange>()
        val expected = (1..13).toList()
        val seen = mutableListOf<Int>()
        val callIds = mutableSetOf<String>()
        for (count in listOf(1, 6, 6, 1)) {
            val calls = session.streamRound(listOf(tool), ledger.toList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
            assertEquals(count, calls.size)
            left -= calls.size
            val results = calls.map { call ->
                assertTrue(callIds.add(call.callId))
                assertTrue(dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(call.arguments, tool.inputSchema).isEmpty())
                val number = call.arguments["issue_number"]?.jsonPrimitive?.content?.toInt()
                val result = if (number == null) {
                    assertTrue(ledger.isEmpty())
                    assertEquals(JsonPrimitive("list"), call.arguments["action"])
                    val rows = expected.joinToString { """{"number":$it,"title":"Report $it","state":"open"}""" }
                    Json.parseToJsonElement("""{"resource_type":"issue","items":[$rows],"returned":13,"page":1,"has_more":false,"complete":true,"traversal_state":"COMPLETE"}""")
                } else {
                    assertEquals(JsonPrimitive("context"), call.arguments["action"])
                    assertEquals(JsonPrimitive(true), call.arguments["verify_live"])
                    seen += number
                    Json.parseToJsonElement("""{"issue":{"number":$number,"body":"Report body $number","state":"open"}}""")
                }
                AgentToolResult(call.callId, ToolResultContent.Json(result), false, dispatched = true)
            }
            ledger += AgentToolExchange(calls, results)
        }
        assertEquals(expected, seen)
        assertEquals(14, callIds.size)
    }

    @Test fun issueOnlyRepairChecksTheLiveOpenInventoryAndPublishesItsVerifiedEmptyResult() = runBlocking {
        val task = "Fix all issues on the GitHub repo."
        val tool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_issue", "github_issue__selected")
        val book = GitHubEvidenceBook("open-issues", "owner/repo", "main", setOf(tool.name), now = { 1000L })
        book.retainTaskContract(task, 1, listOf(tool), 24)
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The complete empty intake resolves this request.")
        }
        var published: JsonObject? = null
        val session = GitHubVerifiedSession(provider, book, task, { 8192 }, { error("No extraction needed") }, {}, {}, now = { 1000L }, authorizedTools = listOf(tool), remainingToolCalls = { 24 }, onPublication = { published = it })
        val call = session.streamRound(listOf(tool), emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(tool.name, call.name)
        assertEquals(JsonPrimitive("open"), call.arguments["state"])
        assertEquals(JsonPrimitive(true), call.arguments["verify_live"])
        val data = Json.parseToJsonElement("""{"resource_type":"issue","items":[],"returned":0,"total_count":0,"page":1,"has_more":false,"complete":true,"traversal_state":"COMPLETE"}""").jsonObject
        val result = AgentToolResult(call.callId, ToolResultContent.Json(data), false, dispatched = true)
        val events = session.streamRound(listOf(tool), listOf(AgentToolExchange(listOf(call), listOf(result)))).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("0 open issues"))
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(JsonPrimitive(true), published?.get("completion_verified"))
        assertTrue(published?.get("requirements")?.jsonArray?.all { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") } == true)
        assertEquals(1, book.snapshot().first.size)
        val facts = GitHubSemanticSummary.from(call.name, call.arguments, data)
        assertEquals(JsonPrimitive(true), facts["open_issue_inventory_empty"])
        val progress = GitHubChatProgress(task)
        assertTrue(progress.observeResult(call, result.copy(executionReceipt = buildJsonObject { put("semantic_summary", facts) }))?.contains("0 open issues") == true)
        assertFalse("open_issue_inventory_empty" in GitHubSemanticSummary.from(call.name, call.arguments, JsonObject(data + ("has_more" to JsonPrimitive(true)))))
        assertFalse("open_issue_inventory_empty" in GitHubSemanticSummary.from(call.name, JsonObject(call.arguments + ("labels" to JsonPrimitive("bug"))), data))
    }

    @Test fun recentCommitsPublishDirectlyFromTheBoundedRetainedRowsWithoutAModelRound() = runBlocking {
        val task = "Show recent commits"
        val tool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context", "github_context__selected")
        val book = GitHubEvidenceBook("commits", "owner/repo", "main", setOf(tool.name), now = { 1000L })
        book.retainTaskContract(task, 1, listOf(tool), 24)
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("A bounded commit inventory needs no model generation")
        }
        var published: JsonObject? = null
        val session = GitHubVerifiedSession(provider, book, task, { 8192 }, { error("No claim extraction is necessary") }, {}, {}, now = { 1000L }, authorizedTools = listOf(tool), remainingToolCalls = { 24 }, onPublication = { published = it })
        val call = session.streamRound(listOf(tool), emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(JsonPrimitive(10), call.arguments["per_page"])
        val rows = JsonArray(
            (1..10).map { index ->
                buildJsonObject {
                    put("sha", index.toString(16).padStart(40, 'a'))
                    put("html_url", "https://github.com/owner/repo/commit/${index.toString(16).padStart(40, 'a')}")
                    put(
                        "commit",
                        buildJsonObject {
                            put("message", "Commit $index\n\nA long commit body is not needed for the lookup.")
                            put(
                                "author",
                                buildJsonObject {
                                    put("name", "Author $index")
                                    put("date", "2026-11-26T10:00:00Z")
                                }
                            )
                        }
                    )
                }
            }
        )
        book.observe(
            call,
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("commit_sha", "a".repeat(40))
                        put("items", rows)
                        put("returned", 10)
                        put("page", 1)
                        put("per_page", 10)
                        put("has_more", true)
                    }
                ),
                false
            )
        )
        val events = session.streamRound(listOf(tool), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(text.contains("Commit 10"))
        assertTrue(text.contains("Author 10"))
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Failed })
        assertEquals(JsonPrimitive(true), published?.get("completion_verified"))
    }

    @Test fun completeToolInventoryRequestOnlyInvokesLocalCatalogDiscovery() = runBlocking {
        val task = "List all tools and features"
        val write = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_write", "github_write__selected")
        val catalog = ProgressiveToolCatalog(listOf(write), task, acquireCold = { _, _ -> error("Interface questions cannot call external discovery") }, githubMode = true)
        val tools = listOf(write, catalog.definition)
        val book = GitHubEvidenceBook("capability-discovery", "owner/repo", "main", tools.mapTo(mutableSetOf()) { it.name })
        book.retainTaskContract(task, 1, tools, 16)
        val gate = GitHubVerifiedSession(answer("Unsupported inference"), book, task, { 8192 }, { error("Local discovery") }, {}, {}, authorizedTools = tools, remainingToolCalls = { 16 })
        val events = gate.streamRound(tools, emptyList()).toList()
        val call = events.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(ProgressiveToolCatalog.NAME, call.name)
        assertEquals(buildJsonObject { put("catalog_only", true) }, call.arguments)
        assertFalse(catalog.execute(call.callId, call.arguments).isError)
        assertTrue(events.none { it is ProviderEvent.TextDelta })
    }

    @Test fun capabilityQuestionsDescribeTheLiveSchemaWithoutInvokingTheListedAction() = runBlocking {
        val task = "Can you inspect my PRs?"
        val pr = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_pr_inspect", "github_pr_inspect__selected")
        val book = GitHubEvidenceBook("capability", "owner/repo", "main", setOf(pr.name))
        book.retainTaskContract(task, 1, listOf(pr), 16)
        val gate = GitHubVerifiedSession(answer("Unsupported inference"), book, task, { 8192 }, { error("Local capability report") }, {}, {}, authorizedTools = listOf(pr))
        val events = gate.streamRound(listOf(pr), emptyList()).toList()
        val answer = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(pr.name in answer && "headers" in answer)
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertFalse("Unsupported inference" in answer)
    }

    @Test fun issueOnlyCatalogGroundsTheFirstRoundInTheRequestedIssueWithoutModelDiscovery() = runBlocking {
        val task = "Show issue #42"
        val issue = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_issue", "github_issue__mobile")
        val book = GitHubEvidenceBook("issue-read", "owner/project", "topic", setOf(issue.name))
        book.retainTaskContract(task, 1, listOf(issue), 24)
        val model = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                error("The first observation already has an authorized reader")
        }
        var admissions = 0
        val gate = GitHubVerifiedSession(model, book, task, { 8192 }, { error("No claim yet") }, { admissions++ }, {}, remainingToolCalls = { 24 }, executionCallLimit = 24)
        val events = gate.streamRound(listOf(issue), emptyList()).toList()
        val call = events.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(issue.name, call.name)
        assertEquals(JsonPrimitive(42), call.arguments["issue_number"])
        assertEquals(JsonPrimitive("project"), call.arguments["repo"])
        assertTrue(admissions > 0)
        assertTrue(events.none { it is ProviderEvent.TextDelta })
        assertTrue(book.snapshot().first.isEmpty())
    }

    @Test fun activeEvidenceRouteEmitsOnlyTheSelectedRequirementsAuthorizedLiveRead() = runBlocking {
        val binding = "binding"
        val criterion = "diff-criterion"
        val definition = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context")
        var checkpoint: JsonObject? = null
        val book = GitHubEvidenceBook(
            binding,
            "o/r",
            "main",
            setOf(definition.name),
            latestVerdict = { checkpoint },
            chooseNextAction = { report -> dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.decide(report) { name, _ -> name == definition.name } }
        )
        val args = buildJsonObject {
            put("action", "changes")
            put("base_sha", "a".repeat(40))
        }
        val source = ProviderEvent.ToolCall("previous-read", definition.name, args)
        book.observe(source, AgentToolResult(source.callId, ToolResultContent.Json(buildJsonObject { put("branch", "main") }), false))
        val receipt = book.snapshot().first.keys.single()
        checkpoint = Json.parseToJsonElement(
            """{"binding":"$binding","next_action_decision":{},"acceptance_ledger":{"requirements":[{"id":"$criterion","required":true,"state":"NOT_TESTED","criterion_contract":{"evidence_producer":"DIFF_REVIEW"},"receipt_ids":["$receipt"]}]},"unresolved_claims":[{"receipt_id":"$receipt","status":"STALE"}]}"""
        ).jsonObject
        val decision = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.activeDecision(book.diagnostic())
        assertEquals(JsonPrimitive("ACQUIRE"), decision?.get("action"))
        assertEquals(
            JsonPrimitive(criterion),
            dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.selectedCriterion(GitHubAcceptanceWork.outstanding(checkpoint), decision)?.get("id")
        )
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The application has the exact scoped read")
        }
        val session = GitHubVerifiedSession(delegate, book, "Inspect the changes in the repository", { 8192 }, { error("No draft") }, {}, {}, authorizedTools = listOf(definition), remainingToolCalls = { 20 })
        val calls = session.streamRound(listOf(definition), emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>()
        assertEquals(definition.name, calls.single().name)
        assertEquals(JsonObject(args + ("verify_live" to JsonPrimitive(true))), calls.single().arguments)
    }

    @Test fun blockedOrUnauthorizedEvidenceCriteriaCannotSelectAnApplicationRead() {
        fun report(state: String) = Json.parseToJsonElement(
            """{"acceptance_ledger":{"requirements":[{"id":"diff-criterion","required":true,"state":"$state","criterion_contract":{"evidence_producer":"DIFF_REVIEW"}}]}}"""
        ).jsonObject
        val blocked = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.decide(report("BLOCKED")) { _, _ -> true }
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.Action.WAIT, blocked.action)
        assertEquals(null, blocked.focus)
        val unauthorized = dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.decide(report("NOT_TESTED")) { _, _ -> false }
        assertEquals(dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.Action.DISCOVER, unauthorized.action)
        assertEquals(null, unauthorized.focus)
    }

    @Test fun reservedProofRoundAdmitsOnlyReadCallsAndMarksDeclaredLiveVerification() = runBlocking {
        for (action in listOf("jobs", "rerun")) {
            val definition = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci")
            val checkpoint = Json.parseToJsonElement(
                """{"binding":"proof-reserve","next_action_decision":{},"stage_budget":{"remaining_calls":1,"cleanup_reserve":0,"acquisition_allowed":false,"verification_acquisition_allowed":true},"acceptance_ledger":{"requirements":[{"id":"github_ci:jobs","required":true,"state":"NOT_TESTED"}]}}"""
            ).jsonObject
            val book = GitHubEvidenceBook(
                "proof-reserve",
                "o/r",
                "main",
                setOf(definition.name),
                latestVerdict = { checkpoint },
                chooseNextAction = { report -> dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.decide(report) { name, _ -> name == definition.name } }
            )
            val delegate = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                    ProviderEvent.ToolCall(
                        "proof",
                        definition.name,
                        buildJsonObject {
                            put("action", action)
                            put("run_id", 7)
                        }
                    ),
                    ProviderEvent.Completed
                )
            }
            val session = GitHubVerifiedSession(
                delegate, book, "Implement the requested repair and verify its tests", { 8192 },
                { answer("""{"claims":[{"kind":"not_measured","subject":"Missing proof"}]}""") }, {}, {},
                authorizedTools = listOf(definition), remainingToolCalls = { 1 }, executionCallLimit = 32
            )
            val events = session.streamRound(listOf(definition), emptyList()).toList()
            val calls = events.filterIsInstance<ProviderEvent.ToolCall>()
            if (action == "jobs") {
                assertEquals(1, calls.size)
                assertEquals(JsonPrimitive(true), calls.single().arguments["verify_live"])
                assertEquals(JsonPrimitive(7), calls.single().arguments["run_id"])
            } else {
                assertTrue(calls.isEmpty())
                assertTrue(events.last() is ProviderEvent.Failed)
            }
        }
    }

    @Test fun immutableCheckpointConflictKeepsItsApplicationFailureClassification() = runBlocking {
        val conflict = WorkspaceEvidenceConflict("private-record", "a".repeat(64), "b".repeat(64), "IMMUTABLE_PAYLOAD_CHANGED")
        val book = GitHubEvidenceBook("task", "o/r", "main", emptySet(), save = { _, _ -> throw conflict })
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("No provider dispatch after a failed checkpoint")
        }
        val gate = GitHubVerifiedSession(source, book, "Implement the feature", { 8192 }, { error("No verifier dispatch") }, {}, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("WORKSPACE_EVIDENCE_CONFLICT", failure.errorCode)
        assertEquals("BLOCKED", failure.taskOutcome)
        assertEquals(JsonPrimitive("application_persistence"), failure.failureDetails?.get("failed_stage"))
        assertTrue(events.none { it is ProviderEvent.TextDelta || it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        assertFalse(failure.failureDetails.toString().contains("private-record"))
    }

    @Test fun persistenceFailureCannotReplaceUnknownRemoteOutcomeDuringProgressRetention() = runBlocking {
        var failStorage = false
        val conflict = WorkspaceEvidenceConflict("private-record", "a".repeat(64), "b".repeat(64), "IMMUTABLE_PAYLOAD_CHANGED")
        val book = GitHubEvidenceBook("task", "o/r", "main", emptySet(), save = { _, _ -> if (failStorage) throw conflict })
        val original = ProviderEvent.Failed(
            "The remote write outcome is unknown",
            errorCode = "TOOL_OUTCOME_UNKNOWN",
            failureDetails = buildJsonObject {
                put("requires_reconciliation", true)
                put("request_replay_allowed", false)
            }
        )
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                failStorage = true
                emit(original)
            }
        }
        val gate = GitHubVerifiedSession(source, book, "Implement the feature", { 8192 }, { error("No verifier dispatch") }, {}, {})
        val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals("TOOL_OUTCOME_UNKNOWN", failure.errorCode)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive("WORKSPACE_EVIDENCE_CONFLICT"), (failure.failureDetails?.get("persistence_failure") as JsonObject)["code"])
    }

    @Test fun ordinaryProviderAcquisitionStopsAtVerificationReserveAndRetainsPartialTask() = runTest {
        var verdict: JsonObject? = null
        val book = GitHubEvidenceBook(
            "reserve",
            "owner/repo",
            "main",
            setOf("github_context", "github_write"),
            now = { 1000L },
            save = { id, row -> if (id.startsWith("verification_current_")) verdict = row }
        )
        book.observe(
            ProviderEvent.ToolCall("read", "github_context", buildJsonObject { put("action", "status") }),
            AgentToolResult("read", ToolResultContent.Json(buildJsonObject { put("branch", "main") }), false)
        )
        book.observe(
            ProviderEvent.ToolCall("staged-work", "github_write", buildJsonObject {}),
            AgentToolResult(
                "staged-work",
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", "STAGED")
                        put("stage_id", "proof-obligation")
                        put("committed", false)
                    }
                ),
                false,
                dispatched = false
            )
        )
        val forbidden = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> =
                error("Acquisition must stop at the reserve")
        }
        val task = "Implement a source change and run its tests"
        val tools = listOf(AgentToolDefinition("github_context", "", buildJsonObject {}))
        book.retainTaskContract(task, 1, tools, 20)
        assertTrue(GitHubProofObligations.observed(book.snapshot().first))
        val gate = GitHubVerifiedSession(
            forbidden, book, task, { 8192 },
            { error("No private draft needs extraction") }, {}, {}, now = { 1000L }, remainingToolCalls = { 2 }, executionCallLimit = 20
        )
        val events = gate.streamRound(tools, emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        assertEquals("VERIFICATION_RESERVE_REACHED", (events.last() as ProviderEvent.Failed).errorCode)
        assertEquals(JsonPrimitive(false), verdict?.get("completion_verified"))
        assertEquals(JsonPrimitive(true), verdict?.get("resume_required"))
    }

    @Test fun branchReviewDoesNotSpendTheVerificationReserveResolvingOrPagingTheComparison() = runTest {
        val task = "Review this branch and implement a source change and run its tests"
        val context = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context").copy(
            githubSelectedRepository = "owner/repo",
            githubSelectedRef = "main"
        )
        val tools = listOf(context)
        val book = GitHubEvidenceBook("review-reserve", "owner/repo", "main", setOf(context.name, "github_write"), now = { 1000L })
        book.retainTaskContract(task, 1, tools, 20)
        book.observe(
            ProviderEvent.ToolCall("staged-work", "github_write", buildJsonObject {}),
            AgentToolResult(
                "staged-work",
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", "STAGED")
                        put("stage_id", "review-proof-obligation")
                        put("committed", false)
                    }
                ),
                false,
                dispatched = false
            )
        )
        assertTrue(GitHubReviewComparison.matches(task))
        assertTrue(GitHubProofObligations.observed(book.snapshot().first))
        assertTrue(GitHubChecklistBudget.actionableProofCriteria(book.snapshot().first, book.acceptedPromptContract(), null) > 0)
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> =
                error("Review acquisition must not enter the model at the reserve")
        }
        val gate = GitHubVerifiedSession(
            provider, book, task, { 8192 }, { error("No claim extraction at the reserve") }, {}, {},
            authorizedTools = tools, remainingToolCalls = { 2 }, executionCallLimit = 20
        )
        val events = gate.streamRound(tools, emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertEquals("VERIFICATION_RESERVE_REACHED", events.filterIsInstance<ProviderEvent.Failed>().single().errorCode)
    }

    @Test fun aLargeUnstartedTaskCanAcquireSourceBeforeItsFirstVerificationReportExists() = runTest {
        val task = "Implement the requested changes.\n" + (1..33).joinToString("\n") { "Requirement $it must remain covered" }
        val stored = mutableMapOf<String, JsonObject>()
        val definition = AgentToolDefinition("github_context", "Read status", buildJsonObject {})
        val book = GitHubEvidenceBook("initial-reserve", "owner/repo", "main", setOf(definition.name), load = { stored[it] }, save = { key, row -> stored[key] = row })
        book.retainTaskContract(task, 7, listOf(definition), 32, 32)
        assertEquals(null, book.diagnostic())
        val sourceCall = ProviderEvent.ToolCall("initial-source", definition.name, buildJsonObject { put("action", "status") })
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(sourceCall, ProviderEvent.Completed)
        }
        val criterionUpdates = mutableListOf<Int>()
        val session = GitHubVerifiedSession(
            source, book, task, { 8192 }, { error("No draft requires extraction") }, {}, {},
            authorizedTools = listOf(definition), remainingToolCalls = { 8 }, executionCallLimit = 32,
            verificationBudgetChanged = { criteria, _ -> criterionUpdates += criteria }
        )
        val events = session.streamRound(listOf(definition), emptyList()).toList()
        assertEquals(sourceCall, events.filterIsInstance<ProviderEvent.ToolCall>().single())
        assertTrue(events.none { it is ProviderEvent.Failed })
        assertTrue(criterionUpdates.isNotEmpty() && criterionUpdates.all { it == 0 })
    }

    @Test fun optionalAcquisitionStopStillUsesTwoReservedCallsForExactPublishedCommitProof() = runTest {
        val task = "Implement the feature"
        val sha = "a".repeat(40)
        val ci = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci", "github_ci__selected")
        val commit = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_commit", "github_commit__selected")
        val book = GitHubEvidenceBook("optional-stop-proof", "owner/repo", "main", setOf(ci.name, commit.name), now = { 1000L })
        book.retainTaskContract(task, 1, listOf(ci, commit), 32, intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT)
        repeat(4) { index ->
            val call = ProviderEvent.ToolCall("published-$index", commit.name, buildJsonObject { put("action", "commit") })
            book.observe(
                call,
                AgentToolResult(
                    call.callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("sha", sha)
                            put("committed", true)
                        }
                    ),
                    false
                )
            )
        }
        assertEquals(JsonPrimitive(false), book.executionProgress(null)?.get("optional_work_allowed"))
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("Optional generation is stopped")
        }
        var remaining = 2
        val session = GitHubVerifiedSession(
            provider, book, task, { 8192 }, { error("A draft is not needed before collecting exact proof") }, {}, {},
            now = { 1000L }, computationDispatcher = StandardTestDispatcher(testScheduler),
            authorizedTools = listOf(ci, commit), remainingToolCalls = { remaining }, executionCallLimit = 32
        )
        val first = session.streamRound(listOf(ci, commit), emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(JsonPrimitive("runs"), first.arguments["action"])
        assertEquals(JsonPrimitive(sha), first.arguments["head_sha"])
        val run = buildJsonObject {
            put(
                "workflow_runs",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", 7)
                            put("run_attempt", 1)
                            put("head_sha", sha)
                            put("status", "completed")
                        }
                    )
                )
            )
        }
        remaining--
        val second = session.streamRound(listOf(ci, commit), listOf(AgentToolExchange(listOf(first), listOf(AgentToolResult(first.callId, ToolResultContent.Json(run), false))))).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(JsonPrimitive("jobs"), second.arguments["action"])
        assertEquals(JsonPrimitive(sha), second.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(1), second.arguments["run_attempt"])
        assertEquals(JsonPrimitive(false), book.executionProgress(null)?.get("optional_work_allowed"))
    }

    @Test fun finalizationReserveFailurePublishesSavedSourceInsteadOfRestartingPrimaryGeneration() = runTest {
        val task = "Explain the source behavior and identify the remaining uncertainty"
        val read = AgentToolDefinition("github_read", "Read source", buildJsonObject {})
        val book = GitHubEvidenceBook("reserved-source", "owner/repo", "main", setOf(read.name), now = { 1000L })
        book.retainTaskContract(task, 1, listOf(read), 64, intelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        val call = ProviderEvent.ToolCall(
            "source",
            read.name,
            buildJsonObject {
                put("action", "file")
                put("path", "parser.kt")
            }
        )
        book.observe(
            call,
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("path", "parser.kt")
                        put("content", "fun parse(): String = \"observed\"")
                    }
                ),
                false
            )
        )
        var primaryCalls = 0
        var publication: JsonObject? = null
        val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                primaryCalls++
                emit(
                    ProviderEvent.Failed(
                        "Verification and output capacity is reserved",
                        errorCode = "GITHUB_FINALIZATION_RESERVE_REACHED",
                        taskOutcome = "PARTIAL",
                        failureDetails = buildJsonObject {
                            put("request_replay_allowed", false)
                            put("dispatched", false)
                        }
                    )
                )
            }
        }
        val session = GitHubVerifiedSession(
            primary, book, task, { 8192 }, { answer("""{"claims":[{"kind":"not_measured","subject":"Remaining verification"}]}""") }, {}, {},
            now = { 1000L }, computationDispatcher = StandardTestDispatcher(testScheduler), authorizedTools = listOf(read),
            remainingToolCalls = { 63 }, executionCallLimit = 64, onPublication = { publication = it },
            openExecutionContinuation = { error("A reserve stop must not restart optional work") },
            independentSpecialistReview = { _, _ -> error("PRO keeps one automatic lead") }
        )
        val events = session.streamRound(listOf(read), emptyList()).toList()
        assertEquals(1, primaryCalls)
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertEquals(JsonPrimitive(false), publication?.get("completion_verified"))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.isNotBlank() })
        assertTrue(book.snapshot().first.values.any { it["call_id"] == JsonPrimitive("source") })
    }

    @Test fun verificationReserveCollectsExactCommitJobsThenPublishesThroughTheExistingAcceptanceGate() = runTest {
        val task = "Implement the feature"
        val sha = "a".repeat(40)
        val ci = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_ci", "github_ci__selected")
        val commit = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_commit", "github_commit__selected")
        val tools = listOf(ci, commit)
        val book = GitHubEvidenceBook("reserve-verification", "owner/repo", "main", tools.mapTo(mutableSetOf()) { it.name }, now = { 1000L })
        book.retainTaskContract(task, 1, tools, 4)
        book.observe(
            ProviderEvent.ToolCall("published", commit.name, buildJsonObject { put("action", "commit") }),
            AgentToolResult(
                "published",
                ToolResultContent.Json(
                    buildJsonObject {
                        put("sha", sha)
                        put("committed", true)
                    }
                ),
                false,
                dispatched = true
            )
        )
        val budget = ToolExecutionBudget(AgentRunLimits(githubTask = true, maxToolCalls = 4), initialCalls = 2)
        var dispatched = 0
        val reader = budget.bind(object : AgentTool {
            override val definition = ci
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatched++
                assertEquals(JsonPrimitive(true), arguments["verify_live"])
                val result = if (arguments["action"] == JsonPrimitive("runs")) {
                    assertEquals(JsonPrimitive(sha), arguments["head_sha"])
                    buildJsonObject {
                        put(
                            "workflow_runs",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("id", 7)
                                        put("run_attempt", 1)
                                        put("head_sha", sha)
                                        put("status", "completed")
                                    }
                                )
                            )
                        )
                    }
                } else {
                    assertEquals(JsonPrimitive("jobs"), arguments["action"])
                    assertEquals(JsonPrimitive(sha), arguments["expected_head_sha"])
                    assertEquals(JsonPrimitive(1), arguments["run_attempt"])
                    buildJsonObject {
                        put("run_id", 7)
                        put("run_attempt", 1)
                        put("head_sha", sha)
                        put("page", 1)
                        put("has_more", false)
                        put("total_count", 1)
                        put(
                            "jobs",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("id", 9)
                                        put("name", "Unit tests")
                                        put("status", "completed")
                                        put("conclusion", "success")
                                    }
                                )
                            )
                        )
                    }
                }
                return AgentToolResult(callId, ToolResultContent.Json(result), false, dispatched = true)
            }
        })
        val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> =
                error("The reserve cannot reopen model acquisition")
        }
        var published: JsonObject? = null
        var extractions = 0
        val session = GitHubVerifiedSession(
            primary, book, task, { 8192 },
            {
                extractions++
                val receipts = book.snapshot().first
                val implementation = receipts.entries.single { it.value["call_id"] == JsonPrimitive("published") }.key
                val tests = receipts.entries.single { (it.value["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("jobs") }.key
                val criterion = GitHubRequestCompletion.id(task)
                answer(
                    buildJsonObject {
                        put(
                            "claims",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("kind", "fact")
                                        put("receipt_id", implementation)
                                        put("pointer", "/sha")
                                        put("value", sha)
                                    }
                                )
                            )
                        )
                        put("requirement_claims", buildJsonObject { put(criterion, JsonArray(listOf(JsonPrimitive(0)))) })
                        put(
                            "acceptance",
                            buildJsonObject {
                                put(
                                    criterion,
                                    buildJsonObject {
                                        put("implementation_receipts", JsonArray(listOf(JsonPrimitive(implementation))))
                                        put("test_receipts", JsonArray(listOf(JsonPrimitive(tests))))
                                    }
                                )
                            }
                        )
                    }.toString()
                )
            },
            {}, {}, now = { 1000L }, computationDispatcher = StandardTestDispatcher(testScheduler),
            authorizedTools = tools, remainingToolCalls = budget::remainingCalls,
            executionCallLimit = 4, onPublication = { published = it }
        )
        var exchanges = emptyList<AgentToolExchange>()
        repeat(2) { index ->
            val events = session.streamRound(tools, exchanges).toList()
            val call = events.filterIsInstance<ProviderEvent.ToolCall>().single()
            assertEquals(ci.name, call.name)
            assertEquals(JsonPrimitive(if (index == 0) "runs" else "jobs"), call.arguments["action"])
            assertEquals(ProviderEvent.Completed, events.last())
            val result = reader.execute(call.callId, call.arguments)
            assertFalse(result.isError)
            exchanges = listOf(AgentToolExchange(listOf(call), listOf(result)))
        }
        assertEquals(0, budget.remainingCalls())
        val events = session.streamRound(tools, exchanges).toList()
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(2, dispatched)
        assertEquals(4, budget.usedCalls())
        assertEquals(1, extractions)
        assertEquals(JsonPrimitive(true), published?.get("completion_verified"))
        assertEquals(JsonPrimitive("RETAINED_OBSERVATIONS"), (published?.get("publication_observation") as? JsonObject)?.get("acceptance_publication_entry"))
        assertEquals(JsonPrimitive("PASS"), published?.get("requirements")?.jsonArray?.single()?.jsonObject?.get("acceptance_state"))
    }

    @Test fun unknownOrUnfinishedExtractorInvocationsDoNotTriggerSchemaRepairAttempts() = runBlocking {
        for (phase in listOf("open", "stream", "collect", "empty", "partial")) {
            var attempts = 0
            var published: JsonObject? = null
            val book = GitHubEvidenceBook("binding", "owner/repo", "main", setOf("github_context"), now = { 1000L })
            book.observe(
                ProviderEvent.ToolCall("saved-read", "github_context", JsonObject(mapOf("action" to JsonPrimitive("status")))),
                AgentToolResult("saved-read", ToolResultContent.Json(JsonObject(mapOf("branch" to JsonPrimitive("main")))), false)
            )
            val gate = GitHubVerifiedSession(
                answer("Private candidate"), book, "Explain the observed repository branch", { 8192 },
                {
                    attempts++
                    if (phase == "open") error("Private exception details must stay private")
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> {
                            if (phase == "stream") error("Private exception details must stay private")
                            return flow {
                                if (phase != "empty") emit(ProviderEvent.TextDelta("Incomplete private extraction"))
                                if (phase == "collect") error("Private exception details must stay private")
                            }
                        }
                    }
                },
                {}, {}, now = { 1000L }, onPublication = { published = it },
                openExecutionContinuation = { error("Unknown extraction outcome must not reopen repository execution") }
            )
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            val terminal = events.last() as ProviderEvent.Failed
            // Only premature EOF with observed text proves acceptance for a fresh tool-free extraction.
            val code = if (phase in setOf("empty", "partial")) "INCOMPLETE_PROVIDER_STREAM" else "GITHUB_EXTRACTION_FAILED"
            assertEquals(if (phase == "partial") 2 else 1, attempts)
            assertEquals(code, terminal.errorCode)
            assertEquals(JsonPrimitive(code), terminal.failureDetails?.get("reason_code"))
            assertEquals(JsonPrimitive(0), terminal.failureDetails?.get("claim_extraction_schema_repairs_reserved"))
            assertFalse(terminal.transportComplete)
            assertEquals(1, book.snapshot().first.size)
            assertTrue(events.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
            val diagnostic = requireNotNull(published?.get("verification_failure") as? JsonObject)
            val providerCode = if (phase in setOf("empty", "partial")) "INCOMPLETE_PROVIDER_STREAM" else "PROVIDER_INVOCATION_FAILED"
            assertEquals(JsonPrimitive(providerCode), diagnostic["provider_error_code"])
            assertEquals(JsonPrimitive(false), diagnostic["request_replay_allowed"])
            assertEquals(JsonPrimitive(false), diagnostic["logical_continuation_allowed"])
            assertEquals(JsonPrimitive(if (phase == "partial") "YES" else "UNKNOWN"), diagnostic["remote_acceptance"])
            assertFalse(diagnostic.containsKey("dispatched"))
            assertFalse(diagnostic.containsKey("invocation_id"))
            assertFalse(diagnostic.toString().contains("Private exception details"))
        }
    }

    @Test fun unexpectedExtractionProviderExceptionsNeverBecomeSchemaRepairAttempts() = runBlocking {
        for (synchronous in listOf(false, true)) {
            var attempts = 0
            val error = IllegalStateException("private provider failure with an unknown remote outcome")
            val gate = GitHubVerifiedSession(
                answer("Candidate answer"),
                GitHubEvidenceBook("b", "o/r", "main", emptySet()),
                "Explain the recorded result",
                { 8192 },
                {
                    attempts++
                    if (synchronous) throw error
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                            emit(ProviderEvent.TextDelta("{\"claims\":["))
                            throw error
                        }
                    }
                },
                {},
                {}
            )
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            val failure = events.last() as ProviderEvent.Failed
            assertEquals(1, attempts)
            assertEquals("GITHUB_EXTRACTION_FAILED", failure.errorCode)
            assertFalse(failure.transportComplete)
            assertEquals(JsonPrimitive("claim_extraction"), failure.failureDetails?.get("failed_stage"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
            assertEquals(JsonArray(listOf(JsonPrimitive(IllegalStateException::class.java.name))), failure.failureDetails?.get("cause_types"))
            assertFalse(requireNotNull(failure.failureDetails).containsKey("dispatched"))
            assertEquals(null, failure.invocationId)
            assertFalse(events.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun unfinishedExtractionStreamDoesNotAuthorizeAnotherProviderAttempt() = runBlocking {
        for (mode in listOf("partial", "reported_limit", "oversized", "operation")) {
            var attempts = 0
            val gate = GitHubVerifiedSession(
                answer("Candidate answer"),
                GitHubEvidenceBook("b", "o/r", "main", emptySet()),
                "Explain the recorded result",
                { 8192 },
                {
                    attempts++
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                            emit(ProviderEvent.TextDelta(if (mode == "oversized") "x".repeat(32_769) else "{\"claims\":[]}"))
                            if (mode == "reported_limit") emit(ProviderEvent.Usage(finishReason = "length"))
                            if (mode == "operation") emit(ProviderEvent.ToolCall("unexecuted", "github_write", JsonObject(emptyMap())))
                        }
                    }
                },
                {},
                {}
            )
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            val failure = events.last() as ProviderEvent.Failed
            // An unexpected operation disqualifies even the single tool-free stream recovery.
            assertEquals(if (mode == "operation") 1 else 2, attempts)
            assertTrue(events.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall || it is ProviderEvent.ToolResult })
            assertEquals("INCOMPLETE_PROVIDER_STREAM", failure.errorCode)
            assertEquals(JsonPrimitive("YES"), failure.failureDetails?.get("remote_acceptance"))
            assertEquals(JsonPrimitive(mode == "operation"), failure.failureDetails?.get("claim_extraction_unexpected_operation"))
            assertEquals(JsonPrimitive(0), failure.failureDetails?.get("claim_extraction_schema_repairs_reserved"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
            assertFalse(failure.transportComplete)
            assertEquals(JsonPrimitive("INCOMPLETE_PROVIDER_STREAM"), failure.failureDetails?.get("provider_error_code"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun verifiedBatchProgressCannotStarveTheNextBatchOrRenewTheWorkerDeadline() = runTest {
        for (workerMillis in listOf(120_000L, 75_000L)) {
            val start = testScheduler.currentTime
            val budget = dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget(workerMillis, java.util.concurrent.atomic.AtomicInteger(), clock = { testScheduler.currentTime })
            val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 })
            val attempts = mutableListOf<Int>()
            var published: JsonObject? = null
            val gate = GitHubVerifiedSession(
                answer("Private candidate"), book,
                "Explain the change\n- Document the source\n- Explain the effect\n- List the remaining work\n- Give the result", { 8192 },
                { prompt ->
                    attempts += Json.parseToJsonElement(prompt).jsonObject.getValue("batch").toString().toInt()
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                            kotlinx.coroutines.delay(50_000)
                            emit(ProviderEvent.TextDelta("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}"""))
                            emit(ProviderEvent.Completed)
                        }
                    }
                },
                {}, {}, now = { 1000 }, computationDispatcher = StandardTestDispatcher(testScheduler),
                onPublication = { published = it }
            )
            val events = kotlinx.coroutines.withContext(budget) { gate.streamRound(emptyList(), emptyList()).toList() }
            assertEquals(listOf(1, 2), attempts)
            assertEquals(minOf(workerMillis, 100_000L), testScheduler.currentTime - start)
            assertEquals(JsonPrimitive(if (workerMillis > 100_000L) 2 else 1), published?.get("extraction_batches_completed"))
            assertEquals(workerMillis < 100_000L, events.filterIsInstance<ProviderEvent.Failed>().any { it.errorCode == "GITHUB_EXTRACTION_TIMEOUT" })
            assertFalse(published?.get("completion_verified") == JsonPrimitive(true))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun extractionDeadlineKeepsCompletedBatchesAndMarksOnlyTheUnfinishedAttempt() = runTest {
        val stored = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 }, load = { stored[it] }, save = { key, value -> stored[key] = value })
        val requests = mutableListOf<Int>()
        var published: JsonObject? = null
        val gate = GitHubVerifiedSession(
            answer("Private candidate"), book,
            "Explain the change\n- Document the source\n- Explain the effect\n- List the remaining work\n- Give the result", { 8192 },
            { prompt ->
                val batch = Json.parseToJsonElement(prompt).jsonObject.getValue("batch").toString().toInt()
                requests += batch
                if (batch == 1) {
                    answer("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
                } else {
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                            emit(ProviderEvent.TextDelta("Incomplete private extraction"))
                            awaitCancellation()
                        }
                    }
                }
            },
            {}, {}, now = { 1000 }, computationDispatcher = StandardTestDispatcher(testScheduler),
            onPublication = { published = it },
            openExecutionContinuation = { error("An extraction deadline cannot reopen repository execution") }
        )
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        val failure = events.last() as ProviderEvent.Failed
        assertEquals(90_000L, testScheduler.currentTime)
        assertEquals(listOf(1, 2), requests)
        assertEquals("GITHUB_EXTRACTION_TIMEOUT", failure.errorCode)
        assertFalse(failure.transportComplete)
        assertEquals(JsonPrimitive("INSPECT_THE_RECORDED_PROVIDER_FAILURE"), failure.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive("UNKNOWN"), failure.failureDetails?.get("remote_acceptance"))
        for (key in listOf("retryable", "request_replay_allowed", "logical_continuation_allowed")) assertEquals(JsonPrimitive(false), failure.failureDetails?.get(key))
        for (key in listOf("invocation_id", "dispatched", "http_status")) assertFalse(requireNotNull(failure.failureDetails).containsKey(key))
        assertEquals(null, failure.invocationId)
        assertEquals(JsonPrimitive("INSPECT_THE_RECORDED_PROVIDER_FAILURE"), published?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), published?.get("retryable_without_new_input"))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { "Inspect the interrupted provider request" in it.text })
        assertEquals(JsonPrimitive(1), published?.get("extraction_batches_completed"))
        assertEquals(JsonPrimitive(2), published?.get("extraction_batches_total"))
        val checkpoint = requireNotNull(book.retainedClaimExtraction())
        val batches = checkpoint.getValue("batches").jsonArray
        assertEquals(JsonPrimitive(true), checkpoint["pending"])
        assertTrue(batches[0] is JsonObject)
        assertEquals(JsonNull, batches[1])
        assertTrue(events.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
    }

    @Test fun explicitContinueCanCollectMissingImplementationEvidenceAfterCompletedExtraction() = checkCompletedExtractionContinuation(unlimited = false)

    @Test fun unlimitedProfileContinueResumesExecutionFromItsCompletedClaimExtraction() = checkCompletedExtractionContinuation(unlimited = true)

    private fun checkCompletedExtractionContinuation(unlimited: Boolean) = runBlocking {
        val task = GitHubQuickWorkflow.defaults.single { it.id == "improve" }.prompt
        val tool = AgentToolDefinition("github_read", "Read repository source", JsonObject(emptyMap()))
        val read = ProviderEvent.ToolCall("source", tool.name, buildJsonObject { put("path", "app.kt") })
        val next = ProviderEvent.ToolCall("test", tool.name, buildJsonObject { put("path", "test.kt") })
        val id = GitHubAcceptanceContract.criteria(task, GitHubRequestCompletion.requirements(task))
            .single { it.producer == GitHubAcceptanceContract.Producer.REVISION_AND_TESTS }.id
        for (mapped in listOf(true, false)) {
            val stored = mutableMapOf<String, JsonObject>()
            val book = GitHubEvidenceBook(
                "b",
                "o/r",
                "feature",
                setOf(tool.name),
                now = { 1000L },
                load = { stored[it] },
                save = { key, value -> stored[key] = value },
                latestVerdict = { stored.entries.singleOrNull { it.key.startsWith("verification_current_") }?.value }
            )
            book.observe(read, AgentToolResult(read.callId, ToolResultContent.Json(buildJsonObject { put("path", "app.kt") }), false))
            val receiptId = book.snapshot().first.keys.single()
            val requestedRequirementIds = mutableSetOf<String>()
            fun verifierReply(prompt: String): String {
                val suppliedIds = Json.parseToJsonElement(prompt).jsonObject.getValue("requirements").jsonArray
                    .map { (it.jsonObject.getValue("id") as JsonPrimitive).content }.toSet()
                requestedRequirementIds += suppliedIds
                val claims = if (mapped) {
                    """{"claims":[{"kind":"fact","receipt_id":"$receiptId","pointer":"/path","value":"app.kt"},{"kind":"not_measured","subject":"tests"}]}"""
                } else {
                    """{"claims":[{"kind":"fact","receipt_id":"$receiptId","pointer":"/missing","value":"unverified"}]}"""
                }
                return buildJsonObject {
                    put("claims", Json.parseToJsonElement(claims).jsonObject.getValue("claims"))
                    if (mapped && id in suppliedIds) {
                        put("requirement_claims", buildJsonObject { put(id, JsonArray(listOf(JsonPrimitive(0)))) })
                        put("acceptance", buildJsonObject { put(id, buildJsonObject { put("implementation_receipts", JsonArray(listOf(JsonPrimitive(receiptId)))) }) })
                    }
                }.toString()
            }
            val initial = GitHubVerifiedSession(answer("Candidate $mapped"), book, task, { 8192 }, { prompt -> answer(verifierReply(prompt)) }, {}, {}, now = { 1000L })
            val failure = initial.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
            assertEquals(if (mapped) "GITHUB_TASK_INCOMPLETE" else "GITHUB_EVIDENCE_REQUIRED", failure.errorCode)
            assertEquals(JsonPrimitive(false), book.retainedClaimExtraction()?.get("pending"))
            val requirementIds = GitHubRequestCompletion.requirements(task).map(GitHubRequestCompletion::id).toSet()
            assertEquals(requirementIds, requestedRequirementIds)
            val requirementRows = requireNotNull(book.diagnostic()).getValue("requirements").jsonArray.map { it.jsonObject }
            assertEquals(requirementIds, requirementRows.map { (it.getValue("id") as JsonPrimitive).content }.toSet())
            val branch = if (mapped) "CRITERION_SPECIFIC_ACCEPTANCE" else "SUBORDINATE_PROOF_ACCEPTANCE"
            assertEquals(JsonPrimitive(branch), requirementRows.single { it["id"] == JsonPrimitive(id) }["acceptance_evaluator_branch"])
            var corrections = 0
            val refreshed = mutableSetOf<Int>()
            val targeted = mutableSetOf<Int>()
            fun resume(remaining: () -> Int?) = GitHubVerifiedSession(
                answer("Private original draft"), book, task, { 8192 }, { prompt ->
                    // The missing pointer is not reusable. Re-extract that batch once
                    // against the actual source without granting implementation proof.
                    assertFalse("Verified batches must be reused", mapped)
                    val request = Json.parseToJsonElement(prompt).jsonObject
                    val batch = request.getValue("batch").jsonPrimitive.content.toInt()
                    if (!recordCriterionCorrection(request, batch, refreshed, targeted)) {
                        assertTrue("Only one fresh extraction per invalid batch", refreshed.add(batch))
                    }
                    answer("""{"claims":[{"kind":"fact","receipt_id":"$receiptId","pointer":"/path","value":"app.kt"}]}""")
                }, {}, {}, now = { 1000L },
                currentRequest = "Continue", remainingToolCalls = remaining,
                openExecutionContinuation = { prompt ->
                    corrections++
                    assertTrue(id in prompt)
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(next, ProviderEvent.Completed)
                    }
                }
            )
            // A source read alone creates no proof reserve. Retain the final-call
            // continuation boundary, then allow acquisition with two calls left.
            assertFalse(GitHubProofObligations.observed(book.snapshot().first))
            val atBoundary = resume { 1 }.streamRound(listOf(tool), emptyList()).toList()
            assertTrue(atBoundary.last() is ProviderEvent.Failed)
            assertTrue(atBoundary.none { it is ProviderEvent.ToolCall })
            assertEquals(0, corrections)
            assertEquals(mapped, refreshed.isEmpty())
            assertEquals(refreshed, targeted)
            assertEquals(JsonPrimitive(false), book.diagnostic()?.get("completion_verified"))
            val unknown = resume { null }.streamRound(listOf(tool), emptyList()).toList()
            assertTrue("Unavailable admission must remain blocked", unknown.none { it is ProviderEvent.ToolCall })
            assertEquals(0, corrections)
            val budget = ToolExecutionBudget(
                AgentRunLimits(githubTask = true, githubTaskRequest = task, maxToolCalls = if (unlimited) Int.MAX_VALUE else 2),
                initialCalls = if (unlimited) 40 else 0
            )
            val resumed = resume(budget::remainingCalls)
            val events = resumed.streamRound(listOf(tool), emptyList()).toList()
            assertEquals(listOf(next), events.filterIsInstance<ProviderEvent.ToolCall>())
            assertEquals(JsonPrimitive(false), book.diagnostic()?.get("completion_verified"))
            resumed.streamRound(listOf(tool), emptyList()).toList()
            assertEquals(1, corrections)
        }
    }

    @Test fun extractionDeadlineCannotReplaceAnAlreadyRecordedProviderFailure() = runTest {
        var attempts = 0
        val original = ProviderEvent.Failed(
            "Provider rejected the extractor",
            errorCode = "429",
            transportComplete = true,
            invocationId = "recorded-extraction-attempt",
            failureDetails = buildJsonObject {
                put("http_status", 429)
                put("remote_acceptance", "NO")
            }
        )
        val gate = GitHubVerifiedSession(
            answer("Candidate answer"),
            GitHubEvidenceBook("b", "o/r", "main", emptySet()),
            "Explain the recorded result",
            { 8192 },
            {
                attempts++
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
                        emit(original)
                        emit(ProviderEvent.Completed)
                        awaitCancellation()
                    }
                }
            },
            {},
            {},
            computationDispatcher = StandardTestDispatcher(testScheduler)
        )
        val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(1, attempts)
        assertEquals("429", failure.errorCode)
        assertEquals("recorded-extraction-attempt", failure.invocationId)
        assertEquals(JsonPrimitive(429), failure.failureDetails?.get("http_status"))
        assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("automatic_retry_allowed"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun localExtractionDeadlineDoesNotInventAnUnfinishedProviderAttempt() = runTest {
        for (stage in listOf("before_provider", "completed_stream", "completed_checkpoint")) {
            val started = testScheduler.currentTime
            val stored = mutableMapOf<String, JsonObject>()
            var paused = false
            var attempts = 0
            val book = GitHubEvidenceBook(
                "b-$stage",
                "o/r",
                "main",
                emptySet(),
                now = { 1000 },
                load = { stored[it] },
                save = { key, value ->
                    stored[key] = value
                    val batches = value["batches"] as? JsonArray
                    if (!paused &&
                        key.startsWith("claim_extraction_current_") &&
                        (stage == "before_provider" || stage == "completed_checkpoint" && batches?.all { it is JsonObject } == true)
                    ) {
                        paused = true
                        awaitCancellation()
                    }
                }
            )
            val gate = GitHubVerifiedSession(
                answer("Private candidate"), book, "Explain the recorded result", { 8192 },
                {
                    attempts++
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                            emit(ProviderEvent.TextDelta("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}"""))
                            emit(ProviderEvent.Completed)
                            if (stage == "completed_stream") awaitCancellation()
                        }
                    }
                },
                {}, {}, now = { 1000 }, computationDispatcher = StandardTestDispatcher(testScheduler)
            )
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            val failure = events.last() as ProviderEvent.Failed
            assertTrue(stage, events.filterIsInstance<ProviderEvent.TextDelta>().any { "Continue only unfinished claim extraction batches" in it.text })
            assertEquals(stage, 90_000L, testScheduler.currentTime - started)
            assertEquals(if (stage == "before_provider") 0 else 1, attempts)
            assertEquals("GITHUB_EXTRACTION_TIMEOUT", failure.errorCode)
            assertTrue(failure.transportComplete)
            assertEquals(JsonPrimitive("RESUME_UNFINISHED_EXTRACTION_BATCHES"), failure.failureDetails?.get("recovery_action"))
            assertEquals(null, failure.invocationId)
            for (key in listOf("invocation_id", "dispatched", "provider_error_code", "remote_acceptance")) assertFalse(stage, requireNotNull(failure.failureDetails).containsKey(key))
            if (stage == "completed_checkpoint") {
                val retained = requireNotNull(book.retainedClaimExtraction()).getValue("batches").jsonArray
                assertTrue(retained.all { it is JsonObject })
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun extractionDeadlineBeforeManifestCommitRetriesOnlyTheAuthorizedLocalSave() = runTest {
        for (scenario in listOf("recover", "stalled", "cancelled", "replaced")) {
            val started = testScheduler.currentTime
            val stored = mutableMapOf<String, JsonObject>()
            var saves = 0
            var attempts = 0
            fun book() = GitHubEvidenceBook(
                "binding-$scenario",
                "o/r",
                "main",
                emptySet(),
                now = { 1000 },
                load = { stored[it] },
                save = { key, value ->
                    val batches = value["batches"] as? JsonArray
                    if (key.startsWith("claim_extraction_current_") && batches?.all { it is JsonObject } == true) {
                        saves++
                        if (saves == 1 && scenario == "replaced") {
                            stored[key] = JsonObject(stored.getValue(key) + ("plan" to JsonPrimitive("new-plan")))
                        }
                        if (saves == 1 || scenario == "stalled") awaitCancellation()
                    }
                    stored[key] = value
                }
            )
            val gate = GitHubVerifiedSession(
                answer("Private candidate"), book(), "Explain the recorded result", { 8192 },
                {
                    attempts++
                    answer("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
                },
                {}, {}, now = { 1000 }, computationDispatcher = StandardTestDispatcher(testScheduler),
                openExecutionContinuation = { error("A manifest save cannot replay execution") }
            )
            val run = async { gate.streamRound(emptyList(), emptyList()).toList() }
            testScheduler.runCurrent()
            assertEquals(1, saves)
            if (scenario == "cancelled") {
                run.cancel()
                assertTrue(runCatching { run.await() }.exceptionOrNull() is CancellationException)
                assertEquals(1, saves)
                assertEquals(started, testScheduler.currentTime)
                continue
            }
            val events = run.await()
            val failure = events.last() as ProviderEvent.Failed
            assertTrue(events.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
            assertEquals(1, attempts)
            assertEquals(if (scenario == "stalled") 92_000L else 90_000L, testScheduler.currentTime - started)
            val restored = requireNotNull(book().retainedClaimExtraction())
            val saved = restored.getValue("batches").jsonArray.single()
            if (scenario == "recover") {
                assertEquals(2, saves)
                assertTrue(saved is JsonObject)
                assertEquals(JsonPrimitive(true), restored["pending"])
                assertEquals("GITHUB_EXTRACTION_TIMEOUT", failure.errorCode)
                assertEquals(JsonPrimitive(1), failure.failureDetails?.get("extraction_batches_completed"))
            } else {
                assertEquals(JsonNull, saved)
                assertEquals("GITHUB_CHECKPOINT_IO", failure.errorCode)
                assertEquals(JsonPrimitive(0), failure.failureDetails?.get("extraction_batches_completed"))
                assertEquals(JsonPrimitive(false), failure.failureDetails?.get("checkpoint_confirmed"))
                if (scenario == "replaced") {
                    assertEquals(1, saves)
                    assertEquals(JsonPrimitive("new-plan"), restored["plan"])
                } else {
                    assertEquals(2, saves)
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun callerCancellationIsNotReclassifiedAsAnExtractionDeadline() = runTest {
        var attempts = 0
        var published: JsonObject? = null
        val events = mutableListOf<ProviderEvent>()
        val gate = GitHubVerifiedSession(
            answer("Private candidate"), GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 }), "Explain the recorded result", { 8192 },
            {
                attempts++
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { awaitCancellation() }
                }
            },
            {}, {}, now = { 1000 }, computationDispatcher = StandardTestDispatcher(testScheduler), onPublication = { published = it }
        )
        val collection = async { gate.streamRound(emptyList(), emptyList()).collect { events += it } }
        testScheduler.runCurrent()
        assertEquals(1, attempts)
        collection.cancel(CancellationException("The owner cancelled this request"))
        assertTrue(runCatching { collection.await() }.exceptionOrNull() is CancellationException)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(null, published)
        assertTrue(events.none { it is ProviderEvent.Failed || it is ProviderEvent.Completed })
    }

    @Test fun completedMalformedExtractionKeepsItsBoundedSchemaRepair() = runBlocking {
        var attempts = 0
        val gate = GitHubVerifiedSession(
            answer("Candidate answer"),
            GitHubEvidenceBook("b", "o/r", "main", emptySet()),
            "Explain the recorded result",
            { 8192 },
            {
                attempts++
                answer("not structured JSON")
            },
            {},
            {}
        )
        val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(2, attempts)
        assertEquals("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", failure.errorCode)
        assertEquals(JsonPrimitive("REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT"), failure.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("retryable_without_new_input"))
        assertEquals(JsonPrimitive(1), failure.failureDetails?.get("claim_extraction_schema_repairs_reserved"))
        assertEquals(JsonPrimitive(1), failure.failureDetails?.get("claim_extraction_schema_repair_limit"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("claim_extraction_repair_exhausted"))
        assertTrue(failure.transportComplete)
    }

    @Test fun typedExtractionLimitCannotOverrideAnUncertainOrNonReplayableAttempt() = runBlocking {
        val limits = listOf(
            "transport" to JsonObject(emptyMap()),
            "retry" to buildJsonObject { put("retryable", false) },
            "automatic_retry" to buildJsonObject { put("automatic_retry_allowed", false) },
            "replay" to buildJsonObject { put("request_replay_allowed", false) },
            "continuation" to buildJsonObject { put("logical_continuation_allowed", false) },
            "reconciliation" to buildJsonObject { put("requires_reconciliation", true) },
            "acceptance" to buildJsonObject { put("remote_acceptance", "UNKNOWN") }
        )
        for ((kind, details) in limits) {
            var attempts = 0
            val gate = GitHubVerifiedSession(
                answer("Candidate answer"),
                GitHubEvidenceBook("b", "o/r", "main", emptySet()),
                "Explain the recorded result",
                { 8192 },
                {
                    attempts++
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                            ProviderEvent.Failed("A limit with retained attempt restrictions", errorCode = "GITHUB_EXTRACTION_OUTPUT_LIMIT", transportComplete = kind != "transport", failureDetails = details)
                        )
                    }
                },
                {},
                {}
            )
            val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
            assertEquals(1, attempts)
            assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", failure.errorCode)
            for ((key, value) in details) assertEquals(value, failure.failureDetails?.get(key))
        }
    }

    @Test fun extractionFailureDeliversOnlyItsOwnProviderAttemptFacts() = runBlocking {
        var attempts = 0
        val providerFailure = ProviderEvent.Failed(
            "private provider detail",
            errorCode = "PROVIDER_RATE_LIMITED",
            transportComplete = true,
            failureDetails = buildJsonObject {
                put("failed_stage", "provider_generation")
                put("http_status", 429)
                put("retry_after_ms", 30156)
                put("dispatched", true)
                put("remote_acceptance", "NO")
                put("retryable", true)
                put("requires_reconciliation", false)
            },
            invocationId = "extraction-attempt-only"
        )
        val gate = GitHubVerifiedSession(
            answer("Candidate answer"),
            GitHubEvidenceBook("b", "o/r", "main", emptySet()),
            "Explain the recorded result",
            { 8192 },
            {
                attempts++
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(providerFailure)
                }
            },
            {},
            {}
        )
        val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(1, attempts)
        assertEquals("PROVIDER_RATE_LIMITED", failure.errorCode)
        assertEquals("extraction-attempt-only", failure.invocationId)
        assertEquals(JsonPrimitive("claim_extraction"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(429), failure.failureDetails?.get("http_status"))
        assertEquals(JsonPrimitive(30156), failure.failureDetails?.get("retry_after_ms"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("NO"), failure.failureDetails?.get("remote_acceptance"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("requires_reconciliation"))
    }

    @Test fun failedCompatibilityWithoutRepositoryReceiptsPublishesOneTerminalExplanation() = runTest {
        for (outcome in listOf(null, "BLOCKED", "PARTIAL")) {
            var providerRounds = 0
            val failure = ProviderEvent.Failed(
                "The bounded answer repair exhausted its allowance.",
                errorCode = "COMPLETION_REPAIR_BUDGET_EXHAUSTED",
                invocationId = "preflight-final",
                taskOutcome = outcome,
                failureDetails = buildJsonObject {
                    put("review_stage", "review_compatibility")
                    put("repository_operations_started", false)
                    put("request_replay_allowed", false)
                }
            )
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    providerRounds++
                    emit(failure)
                }
            }
            val gate = GitHubVerifiedSession(provider, GitHubEvidenceBook("b", "o/r", "main", emptySet()), "Explain repository findings", { 8192 }, { error("Failed compatibility must not open extraction") }, {}, {})
            val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
                .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            assertEquals(1, providerRounds)
            val visible = events.filterIsInstance<ProviderEvent.TextDelta>().single()
            assertEquals(OutputOrigin.SYSTEM_ERROR, visible.lineage.origin)
            assertEquals("preflight-final", visible.lineage.invocationId)
            assertTrue(visible.text.contains("The answer review could not finish"))
            assertEquals(failure, events.filterIsInstance<ProviderEvent.Failed>().single())
            assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        }
    }

    @Test fun typedReviewFailuresDeliverReceiptFactsWithoutReopeningExtractionOrPublishingTheCandidate() = runBlocking {
        for (code in listOf("COMPLETION_REPAIR_BUDGET_EXHAUSTED", "CONTEXT_CAPACITY_EXCEEDED")) {
            val stored = linkedMapOf<String, JsonObject>()
            val task = "Inspect repository findings and explain the evidence."
            val candidate = "Private unreviewed candidate must remain available for bounded review recovery."
            val checkpoint = GitHubReviewCheckpoint(task, { stored[it] }, { key, value -> stored[key] = value })
            checkpoint.save(candidate, emptyList(), 8192, "reviewer")
            checkpoint.failed(code)
            val sha = "a".repeat(40)
            val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
            book.observe(
                ProviderEvent.ToolCall("status", "github_context", JsonObject(mapOf("action" to JsonPrimitive("status")))),
                AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"branch":"main","commit_sha":"$sha"}""")), false)
            )
            val failure = ProviderEvent.Failed(
                "Bounded reviewer stopped",
                errorCode = code,
                invocationId = "reviewer",
                transportComplete = true,
                taskOutcome = if (code == "CONTEXT_CAPACITY_EXCEEDED") "BLOCKED" else "PARTIAL",
                failureDetails = buildJsonObject {
                    put("failed_stage", if (code == "CONTEXT_CAPACITY_EXCEEDED") "provider_admission" else "provider_generation")
                    put("review_stage", "answer_review")
                    put("draft_retained", true)
                    put("automatic_retry_allowed", false)
                    put("user_resumable", true)
                }
            )
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(failure)
            }
            var report: JsonObject? = null
            val gate = GitHubVerifiedSession(
                provider, book, task, { 8192 }, { error("Failed review must not dispatch claim extraction") }, {}, {}, now = { 1000L },
                privateReviewCandidate = { candidate }, onPublication = { report = it }, openExecutionContinuation = { error("No tool or generation replay after failed review") }
            )
            val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
                .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().single()
            assertEquals(OutputOrigin.APPLICATION_REPORT, text.lineage.origin)
            assertTrue(text.text.contains(sha))
            assertFalse(text.text.contains(candidate))
            assertTrue(events.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
            assertEquals(code, (events.last() as ProviderEvent.Failed).errorCode)
            assertEquals(JsonPrimitive(false), report?.get("completion_verified"))
            assertEquals(JsonPrimitive(true), report?.get("review_candidate_retained"))
            assertEquals(JsonPrimitive("DETERMINISTIC_RECEIPT_PARTIAL"), report?.get("delivery_mode"))
            assertEquals(JsonPrimitive(false), report?.get("additional_verification_model_dispatched"))
            assertEquals(candidate, checkpoint.load()?.draft)
            assertEquals(code, checkpoint.load()?.blockedReason)
        }
    }

    @Test fun reviewOriginPartialDeliveryPreservesUnknownProviderAcceptanceAndTransport() = runBlocking {
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
        book.observe(
            ProviderEvent.ToolCall("status", "github_context", JsonObject(mapOf("action" to JsonPrimitive("status")))),
            AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"branch":"main","commit_sha":"${"a".repeat(40)}"}""")), false)
        )
        val failure = ProviderEvent.Failed(
            "Review response was lost",
            errorCode = "GATEWAY_OUTCOME_UNKNOWN",
            invocationId = "reviewer",
            transportComplete = false,
            failureDetails = buildJsonObject {
                put("review_stage", "answer_review")
                put("requires_reconciliation", true)
                put("request_replay_allowed", false)
                put("remote_acceptance", "UNKNOWN")
            }
        )
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(failure)
        }
        val gate = GitHubVerifiedSession(provider, book, "Inspect repository findings and explain the evidence.", { 8192 }, { error("No verification generation while outcome is unknown") }, {}, {}, now = { 1000L })
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
            .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertTrue(events.any { it is ProviderEvent.TextDelta })
        assertTrue(events.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        val terminal = events.last() as ProviderEvent.Failed
        assertEquals(failure.errorCode, terminal.errorCode)
        assertFalse(terminal.transportComplete)
        assertEquals(failure.failureDetails, terminal.failureDetails)
    }

    @Test fun apparentlyCompleteReportRemainsPartialAtTheLiveBoundaryWhenWriteOutcomeIsUnknown() = runBlocking {
        val saved = mutableListOf<JsonObject>()
        var published: JsonObject? = null
        val sha = "a".repeat(40)
        val book = GitHubEvidenceBook("b", "o/r", "feature", setOf("github_context", "github_pr", "github_write"), now = { 1000L }, save = { id, value -> if (id.startsWith("verification_current_")) saved += value })
        book.observe(
            ProviderEvent.ToolCall("lost-write", "github_write", Json.parseToJsonElement("""{"action":"commit","branch":"feature"}""").jsonObject),
            AgentToolResult("lost-write", ToolResultContent.Text("Response lost"), true, errorCode = "TIMEOUT_OUTCOME_UNKNOWN", dispatched = true)
        )
        val sources = listOf(
            Triple("github_context", "status", """{"repository":{"full_name":"o/r"},"branch":"feature","commit_sha":"$sha","latest_workflow":{"head_sha":"$sha","head_branch":"feature","status":"completed","conclusion":"success"}}"""),
            Triple("github_context", "checks", """{"commit_sha":"$sha","checks":0,"statuses":0,"check_details":{"check_runs":[]}}"""),
            Triple("github_pr", "list", """{"pull_requests":[]}"""),
            Triple("github_context", "commits", """{"commit_sha":"$sha","items":[{"sha":"$sha"}]}""")
        )
        for ((tool, action, body) in sources) {
            book.observe(
                ProviderEvent.ToolCall(
                    action,
                    tool,
                    buildJsonObject {
                        put("action", action)
                        if (action == "list") put("state", "open")
                    }
                ),
                AgentToolResult(action, ToolResultContent.Json(JsonObject(mapOf("data" to Json.parseToJsonElement(body)))), false)
            )
        }
        val (receipts, epoch) = book.snapshot()
        assertEquals(JsonPrimitive("COMPLETED"), requireNotNull(GitHubEvidencePolicy.status(receipts, 1000, epoch, "status")).second["task_outcome"])
        val session = GitHubVerifiedSession(answer("unused"), book, "status", { 8192 }, { error("Status is built from receipts") }, {}, {}, now = { 1000L }, onPublication = { published = it })
        val events = session.streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.Completed })
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("PARTIAL", failure.taskOutcome)
        assertEquals("RECONCILIATION_REQUIRED", failure.errorCode)
        assertEquals(JsonPrimitive("tool_reconciliation"), failure.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("RECONCILE_REMOTE_OUTCOME"), failure.failureDetails?.get("recovery_action"))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("remote outcome unconfirmed"))
        assertEquals(JsonPrimitive("PARTIAL"), published?.get("task_outcome"))
        assertEquals(JsonPrimitive(false), published?.get("completion_verified"))
        assertEquals(JsonPrimitive(true), published?.get("response_delivered"))
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(events.filterIsInstance<ProviderEvent.TextDelta>().single().text)), published?.get("response_sha256"))
        assertEquals(JsonPrimitive("PARTIAL"), saved.last()["task_state"])
        assertEquals(JsonPrimitive(true), saved.last()["response_delivered"])
    }

    @Test fun checklistPlanningYieldsToTheComputationDispatcher() = runTest {
        val tools = listOf(AgentToolDefinition("github_context", "Status", JsonObject(emptyMap())))
        val gate = GitHubVerifiedSession(
            answer("unused"), GitHubEvidenceBook("b", "o/r", "main", setOf("github_context")),
            "test all tools", { 8192 }, { error("No model for checklist planning") }, {}, {},
            computationDispatcher = StandardTestDispatcher(testScheduler), authorizedTools = tools
        )
        val result = async(start = CoroutineStart.UNDISPATCHED) { gate.streamRound(tools, emptyList()).toList() }
        assertFalse(result.isCompleted)
        testScheduler.runCurrent()
        assertEquals(JsonPrimitive("status"), result.await().filterIsInstance<ProviderEvent.ToolCall>().single().arguments["action"])
    }

    @Test fun invalidReviewerRecoversReceiptFactsWithoutAnotherExtractionRequest() = runBlocking {
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
        val call = ProviderEvent.ToolCall("read", "github_context", Json.parseToJsonElement("""{"action":"checks"}""").jsonObject)
        book.observe(call, AgentToolResult("read", ToolResultContent.Text("""{"checks":3}"""), false))
        val id = book.snapshot().first.keys.single()
        val failure = ProviderEvent.Failed("Reviewer returned invalid JSON", errorCode = "GITHUB_REVIEW_INVALID_VERDICT")
        var providerRounds = 0
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                providerRounds++
                emit(failure)
            }
        }
        var extractions = 0
        val session = GitHubVerifiedSession(
            source, book, "Explain the integration issues", { 8192 },
            {
                extractions++
                answer("""{"claims":[{"kind":"fact","receipt_id":"$id","pointer":"/checks","value":3}]}""")
            }, {}, {}, now = { 1000L }, privateReviewCandidate = { "UNVERIFIED: everything is fixed" }
        )
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(session, emptyList()).toList()
            .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("3"))
        assertFalse(text.contains("everything is fixed"))
        assertEquals(0, extractions)
        assertEquals(1, providerRounds)
        val retainedFailure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("PARTIAL", retainedFailure.taskOutcome)
        assertEquals(failure.errorCode, retainedFailure.errorCode)
        assertEquals(retainedFailure, events.last())
        assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        val noEvidence = GitHubVerifiedSession(
            source,
            GitHubEvidenceBook("empty", "o/r", "main", emptySet()),
            "Explain",
            { 8192 },
            { error("No receipts") },
            {},
            {},
            privateReviewCandidate = { "UNVERIFIED: everything is fixed" }
        )
        val noEvidenceEvents = AgentRunner(AgentRunLimits(githubTask = true)).run(noEvidence, emptyList()).toList()
            .filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(2, providerRounds)
        assertEquals(0, extractions)
        assertEquals(failure, noEvidenceEvents.filterIsInstance<ProviderEvent.Failed>().single())
        assertEquals(failure, noEvidenceEvents.last())
        val unverifiedText = noEvidenceEvents.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(unverifiedText.contains("draft remains unverified"))
        assertFalse(unverifiedText.contains("everything is fixed"))
        assertFalse(noEvidenceEvents.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
    }

    @Test fun assistantFailureQuestionUsesOnlyHistoricalDiagnostics() = runBlocking {
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), latestVerdict = {
            Json.parseToJsonElement("""{"binding":"b","verification_failure":"GITHUB_TASK_INCOMPLETE"}""").jsonObject
        })
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("No unrelated CI investigation")
        }
        for (task in listOf("why are you failing?", "GitHub workspace: o/r\nBranch: main\n\nWhy is your response empty?")) {
            val gate = GitHubVerifiedSession(source, book, task, { 8192 }, { error("No extraction model") }, {}, {})
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("GITHUB_TASK_INCOMPLETE"))
            assertEquals(ProviderEvent.Completed, events.last())
        }
    }

    /** Explicitly bind the fixture's sole observation. An omitted mapping requests a different verifier round. */
    private fun singleCriterionAnswer(prompt: String, response: String): AgentProviderSession {
        val request = Json.parseToJsonElement(prompt).jsonObject
        val id = request.getValue("requirements").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
        val claim = Json.parseToJsonElement(response).jsonObject.getValue("claims").jsonArray.single()
        return answer(
            buildJsonObject {
                put("claims", JsonArray(listOf(claim)))
                put("requirement_claims", buildJsonObject { put(id, JsonArray(listOf(JsonPrimitive(0)))) })
            }.toString()
        )
    }

    /** A valid but unmapped batch may receive one narrower request, never a second full extraction. */
    private fun recordCriterionCorrection(request: JsonObject, batch: Int, primary: Collection<Int>, corrected: MutableSet<Int>): Boolean {
        if ("format_correction" !in request) return false
        assertEquals(batch, primary.last())
        val targets = request.getValue("requirements").jsonArray.map { it.jsonObject.getValue("id") }
        assertTrue(targets.size in 1..GitHubClaimBatches.REQUIREMENTS_PER_BATCH)
        assertEquals(targets.size, targets.toSet().size)
        val slots = request.getValue("criterion_evidence").jsonArray
        assertEquals(targets.toSet(), slots.map { it.jsonObject.getValue("requirement_id") }.toSet())
        assertTrue("Only one targeted correction per batch", corrected.add(batch))
        return true
    }

    private fun answer(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta(text), ProviderEvent.Completed)
    }

    @Test fun greetingsUseNoProviderToolsOrVerification() = runBlocking {
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("No generation for a plain greeting")
        }
        for (task in listOf("hi", "Hello!", " hey ", "GitHub workspace: o/r\nBranch: main\n\nhello")) {
            val gate = GitHubVerifiedSession(source, GitHubEvidenceBook("b", "o/r", "main", emptySet()), task, { 8000 }, { error("No extraction") }, { error("No repository claims") }, {})
            val events = gate.streamRound(listOf(AgentToolDefinition("github_context", "Status", JsonObject(emptyMap()))), emptyList()).toList()
            assertEquals(listOf(ProviderEvent.TextDelta("Hello! How can I help?", OutputLineage(OutputOrigin.APPLICATION_REPORT)), ProviderEvent.Completed), events)
        }
    }

    @Test fun statusAliasesCollectTheSamePinnedFourReads() {
        val tools = listOf("github_context", "github_pr").map { AgentToolDefinition(it, "Read", JsonObject(emptyMap())) }
        for (task in listOf("status", "status of repo", "github status", "Status of the repository?")) {
            assertTrue(GitHubStatusRequest.matches(task))
            val receipts = linkedMapOf<String, JsonObject>()
            val actions = mutableListOf<String>()
            repeat(4) { index ->
                val call = requireNotNull(GitHubStatusRequest.nextCall(tools, receipts, 1000L, task = task))
                actions += call.arguments.getValue("action").toString()
                if (index == 1 || index == 3) assertEquals(JsonPrimitive("a".repeat(40)), call.arguments["commit_sha"])
                val result = buildJsonObject {
                    put("commit_sha", "a".repeat(40))
                    if (call.arguments["action"] in listOf(JsonPrimitive("list"), JsonPrimitive("commits"))) {
                        put("items", JsonArray(emptyList()))
                        put("has_more", false)
                    }
                    if (call.arguments["action"] == JsonPrimitive("checks")) {
                        put("checks", 0)
                        put("statuses", 0)
                    }
                }
                receipts[index.toString()] = buildJsonObject {
                    put("tool", call.name)
                    put("arguments", call.arguments)
                    put("observed_at_ms", 1000L)
                    put("trusted", true)
                    put("success", true)
                    put("result", result)
                }
            }
            assertEquals(listOf("\"status\"", "\"checks\"", "\"list\"", "\"commits\""), actions)
            assertEquals(null, GitHubStatusRequest.nextCall(tools, receipts, 1000L, task = task))
            val untrusted = receipts.mapValues { JsonObject(it.value + ("trusted" to JsonPrimitive(false))) }
            assertEquals(JsonPrimitive("status"), GitHubStatusRequest.nextCall(tools, untrusted, 1000L, task = task)?.arguments?.get("action"))
        }
    }

    @Test fun statusWithoutAnObservedFullHeadNeverInventsPinnedChecksOrCommits() {
        val tools = listOf("github_context", "github_pr").map { AgentToolDefinition(it, "Read", JsonObject(emptyMap())) }
        for (head in listOf("", "abc123", "main")) {
            val status = Json.parseToJsonElement("""{"tool":"github_context","arguments":{"action":"status"},"trusted":true,"success":true,"observed_at_ms":1000,"result":{"branch":"main","commit_sha":"$head"}}""") as JsonObject
            val next = requireNotNull(GitHubStatusRequest.nextCall(tools, mapOf("status" to status), 1000L))
            assertEquals("github_pr", next.name)
            assertEquals(JsonPrimitive("list"), next.arguments["action"])
            val listed = Json.parseToJsonElement("""{"tool":"github_pr","arguments":${next.arguments},"trusted":true,"success":true,"observed_at_ms":1000,"result":{"items":[],"has_more":false}}""") as JsonObject
            assertEquals(null, GitHubStatusRequest.nextCall(tools, mapOf("status" to status, "list" to listed), 1000L))
        }
    }

    @Test fun failedContinuationRetainsOriginalCauseAndTaskWithPartialDelivery() = runBlocking {
        val reports = mutableListOf<JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), save = { id, value -> if (id.startsWith("verification_current_")) reports += value })
        book.observe(
            ProviderEvent.ToolCall("checks", "github_context", JsonObject(mapOf("action" to JsonPrimitive("checks")))),
            AgentToolResult("checks", ToolResultContent.Json(JsonObject(mapOf("checks" to JsonPrimitive(1)))), false)
        )
        val gate = GitHubVerifiedSession(answer("unused"), book, "inspect checks and recent changes", { 8192 }, { error("No extraction after failure") }, {}, {}, remainingToolCalls = { 7 })
        val failure = ProviderEvent.Failed("Gateway could not continue after tool result; job=job-7", errorCode = "client_tool_results_mismatch")
        val events = gate.retainedFailureResponse(failure).toList()
        val terminal = events.last() as ProviderEvent.Failed
        assertEquals(failure.message, terminal.message)
        assertEquals(failure.errorCode, terminal.errorCode)
        assertEquals("PARTIAL", terminal.taskOutcome)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains(failure.message))
        val report = reports.last()
        assertEquals(JsonPrimitive(true), report["response_delivered"])
        assertTrue(report.toString().contains("inspect checks and recent changes"))
        assertTrue(report.toString().contains("original_failure"))
        val budget = report.getValue("stage_budget").jsonObject
        assertEquals(JsonPrimitive(7), budget["remaining_calls"])
        assertFalse(budget.containsKey("effective_call_limit"))
        assertFalse(budget.containsKey("used_calls"))
    }

    @Test fun ciDiagnosisReadsSelectedHeadBeforeGeneratingAnUnverifiedDraft() = runTest {
        val task = "Diagnose CI failures"
        val tool = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context", "github_context__selected")
        val book = GitHubEvidenceBook("ci-bootstrap", "owner/repo", "main", setOf(tool.name), now = { 1000L })
        book.retainTaskContract(task, 1, listOf(tool), 48)
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Observe the selected head before generating.")
        }
        val session = GitHubVerifiedSession(
            provider, book, task, { 8192 }, { error("No extraction before observation") }, {}, {},
            now = { 1000L }, authorizedTools = listOf(tool), remainingToolCalls = { 48 }
        )
        val events = session.streamRound(listOf(tool), emptyList()).toList()
        val call = events.filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(tool.name, call.name)
        assertEquals(JsonPrimitive("status"), call.arguments["action"])
        assertTrue(events.none { it is ProviderEvent.Failed })
    }

    @Test fun ciDiagnosisWithoutRepositoryToolsBlocksBeforeGenerationOrExtraction() = runTest {
        val task = "Diagnose CI failures"
        val book = GitHubEvidenceBook("ci-no-tools", "owner/repo", "main", emptySet())
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("No GitHub operation is available.")
        }
        val session = GitHubVerifiedSession(
            provider,
            book,
            task,
            { 8192 },
            { error("No claims to extract") },
            {},
            {},
            remainingToolCalls = { 48 }
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", failure.errorCode)
        assertEquals(JsonPrimitive("CATALOG_NO_GITHUB_CAPABILITIES"), failure.failureDetails?.get("github_prerequisite_observation"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("resume_from_checkpoint"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("permission_bypass_allowed"))
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertTrue(failure.message.contains("repository authorization remains untested"))
        val body = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(body.contains("GitHub access blocked"))
        assertTrue(body.contains("No repository observations were collected"))
        assertFalse(body.contains("Not available / Not measured"))
        assertFalse(body.contains("Tool calls remaining"))
    }

    @Test fun unrelatedExposedToolCannotStandInForTheIntegrationCatalog() = runTest {
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet())
        val notices = mutableListOf<String>()
        val gate = GitHubVerifiedSession(answer("unused"), book, "Test GitHub tools and report.", { 8192 }, { error("No verifier without operation evidence") }, {}, { notices.add(it) }, remainingToolCalls = { 64 })
        val events = gate.streamRound(listOf(AgentToolDefinition("weather", "", JsonObject(emptyMap()))), emptyList()).toList()
        assertTrue(notices.none { it.contains("tool calls available") })
        val terminal = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", terminal.errorCode)
        assertEquals(JsonPrimitive("CATALOG_NO_GITHUB_CAPABILITIES"), terminal.failureDetails?.get("github_prerequisite_observation"))
        assertEquals(JsonPrimitive(0), terminal.failureDetails?.get("github_authorized_tool_count"))
        assertEquals(JsonPrimitive(0), terminal.failureDetails?.get("github_advertised_tool_count"))
        assertEquals(JsonPrimitive("RESTORE_AUTHORIZED_CONFIGURATION"), terminal.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("permission_bypass_allowed"))
        assertTrue(terminal.message.contains("selected GitHub connection"))
        assertTrue(terminal.message.contains("repository authorization remains untested"))
        assertTrue(events.none { it is ProviderEvent.ToolCall })
    }

    @Test fun unrelatedRoundToolsDoNotSatisfyTheIntegrationCatalog() = runTest {
        val unrelated = AgentToolDefinition("weather", "Weather", buildJsonObject { put("type", "object") })
        val deferred = unrelated.copy(name = "github_context")
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf(deferred.name))
        val gate = GitHubVerifiedSession(
            answer("unused"), book, "Test GitHub tools and report.", { 8192 }, { error("No verifier without receipts") },
            {}, {}, authorizedTools = listOf(deferred), remainingToolCalls = { 256 }
        )
        val events = gate.streamRound(listOf(unrelated), emptyList()).toList()
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("REQUIRED_TOOL_SCHEMA_UNAVAILABLE", failure.errorCode)
        assertEquals(JsonPrimitive("CATALOG_TOOL_NOT_EXPOSED"), failure.failureDetails?.get("github_prerequisite_observation"))
        assertEquals(JsonPrimitive("AUTHORIZED_SCHEMA_NOT_EXPOSED"), failure.failureDetails?.get("github_inventory_state"))
        assertEquals(JsonPrimitive("UNTESTED_BY_INVENTORY"), failure.failureDetails?.get("repository_authorization_state"))
        assertEquals(JsonPrimitive("REFRESH_TOOL_CATALOG"), failure.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("permission_bypass_allowed"))
        assertEquals(JsonPrimitive(1), failure.failureDetails?.get("github_authorized_tool_count"))
        assertEquals(JsonPrimitive(0), failure.failureDetails?.get("github_advertised_tool_count"))
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertTrue(book.snapshot().first.isEmpty())
    }

    @Test fun absentIntegrationCatalogStopsBeforeProviderDenialCanBeDispatched() = runTest {
        val task = "Test GitHub tools and report."
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet())
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("No provider request can repair an absent tool catalog")
        }
        val gate = GitHubVerifiedSession(provider, book, task, { 8192 }, { error("No verifier without operation evidence") }, {}, {})
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
        val visible = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val terminal = visible.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("BLOCKED", terminal.taskOutcome)
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", terminal.errorCode)
        assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("retryable"))
        assertEquals(JsonPrimitive("CATALOG_NO_GITHUB_CAPABILITIES"), terminal.failureDetails?.get("github_prerequisite_observation"))
        assertEquals(JsonPrimitive("RESTORE_AUTHORIZED_CONFIGURATION"), terminal.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("permission_bypass_allowed"))
        assertTrue(terminal.message.contains("repository authorization remains untested"))
        assertTrue(book.snapshot().first.isEmpty())
        assertTrue(visible.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("Recorded tool receipts: 0; dispatched tool calls: 0"))
        assertFalse(visible.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
    }

    @Test fun integrationRoundLimitPublishesItsStopInsteadOfReportingMissingCapabilities() = runBlocking {
        val task = "Test all GitHub tools and report."
        val definition = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context", "github_context__selected")
        val book = GitHubEvidenceBook("finalization", "o/r", "main", setOf(definition.name), now = { 1000L })
        var calls = 0
        val tool = object : AgentTool {
            override val definition = definition
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                val result = buildJsonObject {
                    put("commit_sha", "a".repeat(40))
                    put("branch", "main")
                }
                return AgentToolResult(callId, ToolResultContent.Json(result), false)
            }
        }
        var published: JsonObject? = null
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Integration finalization cannot dispatch another model round")
        }
        val session = GitHubVerifiedSession(
            provider, book, task, { 8192 }, { error("The saved integration report needs no extraction model") }, {}, {},
            now = { 1000L }, authorizedTools = listOf(definition), remainingToolCalls = { 64 - calls }, onPublication = { published = it }
        )
        val events = AgentRunner(
            AgentRunLimits(githubTask = true, githubTaskRequest = task, maxRounds = 1, maxToolCalls = 64),
            onToolResult = { call, result -> book.observe(call, result) }
        ).run(session, listOf(tool)).toList()
        val visible = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        val terminal = visible.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(1, calls)
        assertEquals("GITHUB_EXECUTION_ROUND_LIMIT", terminal.errorCode)
        assertEquals("PARTIAL", terminal.taskOutcome)
        assertEquals(JsonPrimitive("MODEL_TOOL_ROUND_LIMIT"), terminal.failureDetails?.get("stop_reason"))
        assertEquals(JsonPrimitive(1), terminal.failureDetails?.get("rounds_used"))
        assertEquals(JsonPrimitive(true), terminal.failureDetails?.get("tools_withheld_for_finalization"))
        assertEquals(JsonPrimitive("ACCEPTANCE"), terminal.failureDetails?.get("diagnostic_area"))
        assertEquals(JsonPrimitive("RETAINED_VERDICT"), terminal.failureDetails?.get("acceptance_evidence_scope"))
        val diagnostic = IssueReportContext.fromFields("CHAT_FAILURE", terminal.failureDetails.orEmpty())?.diagnostics
        assertEquals("ACCEPTANCE", diagnostic?.area)
        assertTrue(diagnostic?.values?.containsKey("unmet_criterion_count") == true)
        assertFalse(terminal.failureDetails.orEmpty().containsKey("github_prerequisite_observation"))
        assertEquals(JsonPrimitive("MODEL_TOOL_ROUND_LIMIT"), published?.get("stop_reason")?.jsonObject?.get("code"))
        assertEquals(JsonPrimitive(false), published?.get("completion_verified"))
        assertEquals(JsonPrimitive(true), published?.get("response_delivered"))
        assertEquals(1, book.snapshot().first.size)
        assertTrue(visible.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("round limit"))
        assertFalse(visible.last() is ProviderEvent.Completed)
    }

    @Test fun integrationFinalizationCannotTurnInitialAdmissionOrOtherWorkIntoRetainedExecution() {
        fun stop(github: Boolean = true, combined: Boolean = false, task: String = "Test all GitHub tools", finalizing: Boolean = true, pending: Boolean = false) = GitHubIntegrationFinalization.failure(
            github, combined, task, finalizing, pending, GitHubIntegrationFinalization.Reason.CONSECUTIVE_OPERATION_FAILURES, 3, 3, 20, 64
        )
        assertEquals(null, stop(github = false))
        assertEquals(null, stop(combined = true))
        assertEquals(null, stop(task = "Review this branch"))
        assertEquals(null, stop(finalizing = false))
        assertEquals(null, stop(pending = true))
        val failure = requireNotNull(stop())
        assertEquals("GITHUB_TASK_INCOMPLETE", failure.errorCode)
        assertEquals(JsonPrimitive("CONSECUTIVE_OPERATION_FAILURES"), failure.failureDetails?.get("stop_reason"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("permission_bypass_allowed"))
    }

    @Test fun completeIntegrationCheckpointDoesNotInheritTheRunnerStop() {
        val failure = requireNotNull(GitHubIntegrationFinalization.failure(true, false, "Test all GitHub tools", true, false, GitHubIntegrationFinalization.Reason.TOOL_CALL_LIMIT, 4, 4, 20, 4))
        val criterion = buildJsonObject {
            put("id", "observed-read")
            put("acceptance_state", "PASS")
        }
        val complete = buildJsonObject {
            put("requirements", JsonArray(listOf(criterion)))
            put("remaining_requirements", JsonArray(emptyList()))
        }
        assertEquals(null, GitHubIntegrationFinalization.failureForCheckpoint(failure, complete))
        val remaining = JsonObject(complete + ("remaining_requirements" to JsonArray(listOf(criterion))))
        assertSame(failure, GitHubIntegrationFinalization.failureForCheckpoint(failure, remaining))
        assertSame(failure, GitHubIntegrationFinalization.failureForCheckpoint(failure, JsonObject(emptyMap())))
        assertSame(failure, GitHubIntegrationFinalization.failureForCheckpoint(failure, JsonObject(complete + ("requirements" to JsonArray(emptyList())))))
    }

    @Test fun completeIntegrationCheckpointPreservesTheExplicitUserStop() {
        val failure = requireNotNull(GitHubIntegrationFinalization.failure(true, false, "Test all GitHub tools", true, false, GitHubIntegrationFinalization.Reason.USER_STOP, 4, 4, 20, 32))
        val complete = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "observed-read")
                            put("acceptance_state", "PASS")
                        }
                    )
                )
            )
            put("remaining_requirements", JsonArray(emptyList()))
        }
        assertSame(failure, GitHubIntegrationFinalization.failureForCheckpoint(failure, complete))
        assertEquals(JsonPrimitive("USER_STOP"), failure.failureDetails?.get("stop_reason"))
        assertEquals("BLOCKED", failure.taskOutcome)
    }

    @Test fun compactAuthorizedGraphSchemaIsDiscoveredBeforeStatusAndIndexPreparation() = runBlocking {
        for (name in listOf("repository_graph", "repository_graph__selected")) {
            val fixture = GraphDiscoveryFixture(name)
            val compact = fixture.observeInventoryAndRepository()
            assertFalse(compact.any { it.name == name })
            val discovery = fixture.session.streamRound(compact, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
            assertEquals(fixture.catalog.definition.name, discovery.name)
            assertEquals(buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive(name)))) }, discovery.arguments)

            val acquired = fixture.catalog.execute(discovery.callId, discovery.arguments)
            assertFalse(acquired.isError)
            val exposed = fixture.catalog.selected(fixture.authorized)
            assertTrue(exposed.any { it.name == name })
            val status = fixture.session.streamRound(exposed, listOf(AgentToolExchange(listOf(discovery), listOf(acquired))))
                .toList().filterIsInstance<ProviderEvent.ToolCall>().single()
            assertEquals(name, status.name)
            assertEquals(buildJsonObject { put("action", "status") }, status.arguments)

            val observation = AgentToolResult(
                status.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("status", "NOT_INDEXED")
                        put(
                            "graph",
                            buildJsonObject {
                                put("repository", "owner/repo")
                                put("branch", "main")
                                put("commit_sha", fixture.sha)
                            }
                        )
                    }
                ),
                false
            )
            val index = fixture.session.streamRound(exposed, listOf(AgentToolExchange(listOf(status), listOf(observation))))
                .toList().filterIsInstance<ProviderEvent.ToolCall>().single()
            assertEquals(name, index.name)
            assertEquals(buildJsonObject { put("action", "index") }, index.arguments)
            val retainedStatus = fixture.book.snapshot().first.values.single { it["tool"] == JsonPrimitive(name) }
            assertEquals(JsonPrimitive("task"), retainedStatus["binding"])
            assertEquals(JsonPrimitive("owner/repo"), retainedStatus["repository"])
            assertEquals(JsonPrimitive(fixture.sha), retainedStatus.getValue("result").jsonObject.getValue("graph").jsonObject["commit_sha"])
            val approval = fixture.book.fixtureApprovalPreflight()
            assertEquals(JsonPrimitive("ASK"), approval["decision_mode"])
            assertEquals(JsonPrimitive("CONDITIONAL"), approval["state"])
            assertEquals(JsonPrimitive(false), approval["mutation_dispatched"])
        }
    }

    @Test fun graphDiscoveryDoesNotInventAuthorizationOrMatchOtherGraphPrefixes() = runBlocking {
        val fixture = GraphDiscoveryFixture(authorizeGraph = false)
        val compact = fixture.observeInventoryAndRepository()
        assertFalse(fixture.authorized.any { it.name.substringBefore("__") == "repository_graph" })
        assertTrue(fixture.authorized.any { it.name == "repository_graph_export__selected" })
        val events = fixture.session.streamRound(compact, emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertTrue(fixture.book.snapshot().first.values.none { it["tool"] == JsonPrimitive(fixture.graph.name) })
    }

    @Test fun graphDiscoveryIsNotRepeatedWhenItsSchemaRemainsOutsideTheRound() = runBlocking {
        val fixture = GraphDiscoveryFixture()
        val compact = fixture.observeInventoryAndRepository()
        val discovery = fixture.session.streamRound(compact, emptyList()).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        val acquired = fixture.catalog.execute(discovery.callId, discovery.arguments)
        val first = AgentToolExchange(listOf(discovery), listOf(acquired))
        // The name-only lookup can be narrowed once to the exact missing action.
        // Withholding that schema again cannot repeat either acquisition or authorize indexing.
        val narrow = fixture.session.streamRound(compact, listOf(first)).toList().filterIsInstance<ProviderEvent.ToolCall>().single()
        assertEquals(fixture.catalog.definition.name, narrow.name)
        assertEquals(JsonObject(discovery.arguments + ("action" to JsonPrimitive("status"))), narrow.arguments)
        val targeted = fixture.catalog.execute(narrow.callId, narrow.arguments)
        assertFalse(targeted.isError)
        val second = AgentToolExchange(listOf(narrow), listOf(targeted))
        val events = fixture.session.streamRound(compact, listOf(first, second)).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        val receipts = fixture.book.snapshot().first.values.filter { it["tool"] == JsonPrimitive(discovery.name) }
        assertEquals(1, receipts.count { it["arguments"] == discovery.arguments })
        assertEquals(1, receipts.count { it["arguments"] == narrow.arguments })
    }

    @Test fun graphDiscoveryPreservesTheVerificationCallReserve() = runBlocking {
        val readOnly = GraphDiscoveryFixture(remaining = GitHubChecklistBudget.VERIFICATION_RESERVE)
        val readOnlyTools = readOnly.observeInventoryAndRepository()
        val readOnlyEvents = readOnly.session.streamRound(readOnlyTools, emptyList()).toList()
        assertEquals(readOnly.catalog.definition.name, readOnlyEvents.filterIsInstance<ProviderEvent.ToolCall>().single().name)
        val fixture = GraphDiscoveryFixture(remaining = GitHubChecklistBudget.VERIFICATION_RESERVE, stagedProof = true)
        val compact = fixture.observeInventoryAndRepository()
        assertTrue(GitHubProofObligations.observed(fixture.book.snapshot().first))
        val events = fixture.session.streamRound(compact, emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertEquals(3, fixture.book.snapshot().first.size)
    }

    @Test fun fixtureAndExecutionPrerequisitesAreVisibleBeforeTheNextIntegrationToolCall() = runBlocking {
        val fixture = GraphDiscoveryFixture()
        val compact = fixture.observeInventoryAndRepository()
        fixture.session.streamRound(compact, emptyList()).collect { event ->
            if (event is ProviderEvent.ToolCall) {
                assertTrue(fixture.progress.any { it.contains("existing exact approval interaction") })
                assertTrue(fixture.progress.any { it.contains("actual run/job receipts at the selected SHA") })
            }
        }
        val approval = fixture.book.fixtureApprovalPreflight()
        assertEquals(JsonPrimitive("ASK"), approval["decision_mode"])
        assertEquals(JsonPrimitive("CONDITIONAL"), approval["state"])
        assertEquals(JsonPrimitive(false), approval["mutation_dispatched"])
    }

    private class GraphDiscoveryFixture(
        graphName: String = "repository_graph__selected",
        authorizeGraph: Boolean = true,
        remaining: Int = 192,
        private val stagedProof: Boolean = false
    ) {
        val sha = "a".repeat(40)
        private val task = "Test GitHub tools and report." + if (stagedProof) "\nRun validation tests." else ""
        private fun definition(name: String, vararg actions: String) = AgentToolDefinition(
            name,
            "Bound repository operation",
            buildJsonObject {
                put("type", "object")
                put("required", JsonArray(listOf(JsonPrimitive("action"))))
                put("additionalProperties", false)
                put("properties", buildJsonObject { put("action", buildJsonObject { put("enum", JsonArray(actions.map(::JsonPrimitive))) }) })
            }
        )
        private val context = definition("github_context__selected", "status")
        private val write = definition("github_write__selected", "commit")
        val graph = definition(graphName, "status", "index")
        private val definitions = listOf(context, definition("repository_graph_export__selected", "status")) +
            (if (authorizeGraph) listOf(graph) else emptyList()) + (if (stagedProof) listOf(write) else emptyList())
        val catalog = ProgressiveToolCatalog(definitions, task, initialNames = setOf(context.name), githubMode = true)
        val authorized = definitions + catalog.definition
        val book = GitHubEvidenceBook("task", "owner/repo", "main", authorized.map { it.name }.toSet(), now = { 1000L }, fixtureDecisionMode = GitHubDecisionMode.ASK)
        val progress = mutableListOf<String>()
        val session = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Graph preparation uses existing authorized recipes")
            },
            book, task, { 8192 }, { error("No verifier is needed to prepare the graph") }, {}, { progress += it }, now = { 1000L },
            authorizedTools = authorized, remainingToolCalls = { remaining }
        )

        suspend fun observeInventoryAndRepository(): List<AgentToolDefinition> {
            val inventory = ProviderEvent.ToolCall("inventory", catalog.definition.name, JsonObject(emptyMap()))
            book.observe(inventory, catalog.execute(inventory.callId, inventory.arguments))
            val status = ProviderEvent.ToolCall("repository-status", context.name, buildJsonObject { put("action", "status") })
            book.observe(
                status,
                AgentToolResult(
                    status.callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("branch", "main")
                            put("commit_sha", sha)
                        }
                    ),
                    false
                )
            )
            if (stagedProof) {
                book.retainTaskContract(task, 1, authorized, 192)
                val staged = ProviderEvent.ToolCall("staged-proof", write.name, buildJsonObject { put("action", "commit") })
                book.observe(
                    staged,
                    AgentToolResult(
                        staged.callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("status", "STAGED")
                                put("stage_id", "graph-proof")
                                put("committed", false)
                            }
                        ),
                        false,
                        dispatched = false
                    )
                )
            }
            assertEquals(JsonPrimitive(true), GitHubAuthorizedCatalog.snapshot(book.snapshot().first, authorized)["complete"])
            return catalog.selected(authorized)
        }
    }

    @Test fun providerDenialRetainsPendingAcceptanceWithoutClaimingPartialVerification() = runTest {
        for (task in listOf("Inspect the repository", "Explain the repository issues")) {
            var rounds = 0
            val savedCheckpoints = mutableListOf<JsonObject>()
            val failure = ProviderEvent.Failed(
                "HTTP 402: provider budget restriction",
                errorCode = "PAYMENT_REQUIRED",
                failureDetails = JsonObject(mapOf("status" to JsonPrimitive(402)))
            )
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    emit(failure)
                }
            }
            val gate = GitHubVerifiedSession(
                provider,
                GitHubEvidenceBook("b", "o/r", "main", emptySet(), save = { id, checkpoint -> if (id.startsWith("verification_current_")) savedCheckpoints += checkpoint }),
                task,
                { 8192 },
                { error("A provider denial must not open a verifier") },
                {},
                {}
            )
            val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
            val terminal = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.filterIsInstance<ProviderEvent.Failed>().single()
            assertEquals(failure, terminal)
            assertEquals(1, rounds)
            assertTrue(savedCheckpoints.isNotEmpty())
            assertTrue(savedCheckpoints.all { it["completion_verified"] == JsonPrimitive(false) && it["response_delivered"] == JsonPrimitive(false) })
            assertEquals(JsonPrimitive("INTERRUPTED"), savedCheckpoints.last()["phase"])
            val visible = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val status = visible.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertTrue(status.contains("Status: BLOCKED"))
            assertTrue(status.contains("PAYMENT_REQUIRED"))
            assertTrue(status.contains("No tool result was delivered"))
            assertFalse(visible.any { it is ProviderEvent.Completed })
        }
    }

    @Test fun integrationRecoveryPreservesAnAlreadyObservedProviderDenial() = runTest {
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Retained failure delivery must not dispatch a provider request")
        }
        val gate = GitHubVerifiedSession(
            provider,
            GitHubEvidenceBook("b", "o/r", "main", emptySet()),
            "Test GitHub tools and report.",
            { 8192 },
            { error("A provider denial must not open a verifier") },
            {},
            {}
        )
        val failure = ProviderEvent.Failed(
            "HTTP 402: provider budget restriction",
            errorCode = "PAYMENT_REQUIRED",
            failureDetails = JsonObject(mapOf("status" to JsonPrimitive(402))),
            invocationId = "denied-integration-invocation"
        )
        assertEquals(listOf(failure), gate.retainedFailureResponse(failure).toList())
    }

    @Test fun untrustedToolOutputCannotTurnAProviderDenialIntoAVerificationReport() = runBlocking {
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet())
        book.observe(
            ProviderEvent.ToolCall("untrusted", "web_search", JsonObject(emptyMap())),
            AgentToolResult("untrusted", ToolResultContent.Text("unverified"), false)
        )
        val gate = GitHubVerifiedSession(answer("unused"), book, "Test GitHub tools and report.", { 8192 }, { error("No verifier") }, {}, {})
        val failure = ProviderEvent.Failed("HTTP 401: authentication failed", errorCode = "AUTHENTICATION_ERROR")
        assertEquals(listOf(failure), gate.retainedFailureResponse(failure).toList())
    }

    @Test fun completeStatusSnapshotRequiresAllCurrentObservations() = runBlocking {
        for (prField in listOf("items", "pull_requests")) {
            val sha = "a".repeat(40)
            val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context", "github_pr"), { 1000 })
            val sources = listOf(
                Triple("github_context", "status", """{"repository":{"full_name":"o/r"},"branch":"main","commit_sha":"$sha","latest_workflow":{"head_sha":"$sha","head_branch":"main","status":"completed","conclusion":"success"}}"""),
                Triple("github_context", "checks", """{"commit_sha":"$sha","checks":0,"statuses":0,"check_details":{"check_runs":[]}}"""),
                Triple("github_pr", "list", """{"$prField":[]}"""),
                Triple("github_context", "commits", """{"commit_sha":"$sha","items":[{"sha":"$sha"}]}""")
            )
            for ((tool, action, body) in sources) {
                val call = ProviderEvent.ToolCall(
                    action,
                    tool,
                    buildJsonObject {
                        put("action", action)
                        if (action == "list") put("state", "open")
                    }
                )
                book.observe(call, AgentToolResult(action, ToolResultContent.Json(JsonObject(mapOf("data" to Json.parseToJsonElement(body)))), false))
            }
            val (receipts, epoch) = book.snapshot()
            val (_, report) = requireNotNull(GitHubEvidencePolicy.status(receipts, 1000, epoch, "status of repo"))
            assertEquals(JsonPrimitive("COMPLETED"), report["task_outcome"])
            assertEquals(JsonPrimitive(true), report["completion_verified"])
            assertEquals(JsonPrimitive(false), report["partial"])
            assertEquals(JsonPrimitive("status of repo"), report["task"])
            val gate = GitHubVerifiedSession(answer("unused"), book, "status", { 8192 }, { error("Status uses receipts directly") }, {}, {}, now = { 1000L })
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            assertTrue(events.last() is ProviderEvent.Completed)
            assertTrue(events.none { it is ProviderEvent.Failed })
            val incomplete = requireNotNull(GitHubEvidencePolicy.status(receipts.filterValues { it["tool"] != JsonPrimitive("github_pr") }, 1000, epoch))
            assertEquals(JsonPrimitive("PARTIAL"), incomplete.second["task_outcome"])
            assertTrue(incomplete.first.contains("Unavailable observations"))
        }
    }

    @Test fun isolatedCheckReceiptDoesNotStopRemainingStatusCollection() = runBlocking {
        val book = GitHubEvidenceBook("binding", "o/r", "main", setOf("github_context"), now = { 1000L })
        val call = ProviderEvent.ToolCall("checks", "github_context", Json.parseToJsonElement("""{"action":"checks"}""") as JsonObject)
        book.observe(call, AgentToolResult("checks", ToolResultContent.Text("""{"state":"PASSED","checks":19}"""), false))
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.ToolCall("prs", "github_pr", Json.parseToJsonElement("""{"action":"list"}""") as JsonObject),
                ProviderEvent.Completed
            )
        }
        val gate = GitHubVerifiedSession(provider, book, "status", { 8000 }, { error("No final answer yet") }, {}, {}, now = { 1000L })
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, events.filterIsInstance<ProviderEvent.ToolCall>().size)
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().isEmpty())
    }

    @Test fun testingReportsKeepSavedReceiptsWhileBlockingMissingExecutableTools() = runBlocking {
        val book = GitHubEvidenceBook("binding", "o/r", "main", setOf("github_read"), now = { 1000L })
        val call = ProviderEvent.ToolCall("read", "github_read", Json.parseToJsonElement("""{"commit_sha":"${"a".repeat(40)}","ranges":[{"path":"Test.kt","start_line":1,"end_line":5}]}""") as JsonObject)
        book.observe(call, AgentToolResult("read", ToolResultContent.Text("test source"), false))
        val retained = book.snapshot()
        var published: JsonObject? = null
        val session = GitHubVerifiedSession(
            answer("all tests passed"),
            book,
            "test all functionality",
            { 8000 },
            { error("Deterministic coverage must not call the extraction model") },
            {},
            {},
            now = { 1000L },
            onPublication = { published = it }
        )
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text, text.contains("Task outcome: blocked; partial coverage retained"))
        assertTrue(text.contains("github_read / source read"))
        assertFalse(text.contains("all tests passed"))
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        val terminal = events.last() as ProviderEvent.Failed
        assertEquals("BLOCKED", terminal.taskOutcome)
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", terminal.errorCode)
        assertEquals(JsonPrimitive(false), terminal.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive("BLOCKED"), published?.get("task_outcome"))
        assertEquals(JsonPrimitive(false), published?.get("completion_verified"))
        assertEquals(JsonPrimitive(true), published?.get("partial"))
        assertEquals(JsonPrimitive(true), published?.get("response_delivered"))
        assertEquals(retained, book.snapshot())
    }

    @Test fun explicitAiModeRequiresTheSelectedAnalysisWhileAppModeNeverInvokesThePrimary() = runBlocking {
        for (mode in GitHubIntegrationExecutionMode.entries) {
            val tools = listOf("github_read", "github_commit").map { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition(it) }
            val saved = mutableMapOf<String, JsonObject>()
            val book = GitHubEvidenceBook("mode-${mode.name}", "o/r", "main", tools.map { it.name }.toSet(), now = { 1000L }, load = { saved[it] }, save = { id, value -> saved[id] = value }, fixtureDecisionMode = GitHubDecisionMode.ASK)
            val call = ProviderEvent.ToolCall("read", "github_read", Json.parseToJsonElement("""{"commit_sha":"${"a".repeat(40)}","ranges":[{"path":"Test.kt","start_line":1,"end_line":5}]}""").jsonObject)
            book.observe(call, AgentToolResult("read", ToolResultContent.Text("test source"), false))
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("App integration checks do not invoke the primary model")
            }
            var explanations = 0
            var published: JsonObject? = null
            val session = GitHubVerifiedSession(
                provider, book, mode.prompt("Test all GitHub tools."), { 8192 }, { error("No extraction model") }, {}, {},
                now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 64 }, finalExplanationOutputAllowance = { 512 }, onPublication = { published = it },
                openFinalExplanation = {
                    explanations++
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                            assertTrue(tools.isEmpty() && exchanges.isEmpty())
                            emit(ProviderEvent.Failed("Selected gateway unavailable", errorCode = "GATEWAY_CAPABILITY_UNAVAILABLE", invocationId = "selected-analysis"))
                        }
                    }
                }
            )
            val events = session.streamRound(tools, emptyList()).toList()
            val report = requireNotNull(published)
            assertEquals(if (mode == GitHubIntegrationExecutionMode.AI_ASSISTED) 1 else 0, explanations)
            assertEquals(JsonPrimitive(false), report["primary_ai_invoked"])
            assertEquals(JsonPrimitive(mode == GitHubIntegrationExecutionMode.AI_ASSISTED), report["ai_participation_required"])
            assertEquals(JsonPrimitive(false), report["ai_participation_verified"])
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            assertTrue(events.none { it is ProviderEvent.Completed })
            if (mode == GitHubIntegrationExecutionMode.AI_ASSISTED) {
                assertEquals(JsonPrimitive("selected-analysis"), report["final_explanation"]?.jsonObject?.get("invocation_id"))
                assertEquals(JsonPrimitive("GATEWAY_CAPABILITY_UNAVAILABLE"), report["final_explanation"]?.jsonObject?.get("failure_code"))
            }
        }
    }

    @Test fun integrationPrerequisiteCheckpointKeepsItsBlockedOutcomeAtDelivery() = runBlocking {
        val tools = listOf("github_read", "github_commit").map { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition(it) }
        val book = GitHubEvidenceBook("binding", "o/r", "main", tools.map { it.name }.toSet(), now = { 1000L }, fixtureDecisionMode = GitHubDecisionMode.ASK)
        val call = ProviderEvent.ToolCall("read", "github_read", Json.parseToJsonElement("""{"commit_sha":"${"a".repeat(40)}","ranges":[{"path":"Test.kt","start_line":1,"end_line":5}]}""").jsonObject)
        book.observe(call, AgentToolResult("read", ToolResultContent.Text("test source"), false))
        val retained = book.snapshot()
        var published: JsonObject? = null
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Fixture prerequisites cannot be supplied by another model round")
        }
        val session = GitHubVerifiedSession(
            provider, book, "Test all GitHub tools.", { 8000 }, { error("Deterministic coverage needs no extraction model") }, {}, {},
            now = { 1000L }, authorizedTools = tools, remainingToolCalls = { 64 }, onPublication = { published = it }
        )
        val events = session.streamRound(tools, emptyList()).toList()
        val verdict = requireNotNull(published)
        assertEquals(JsonPrimitive("INTEGRATION_CHECKPOINT"), GitHubAcceptancePublicationEvidence.fields(verdict)["acceptance_publication_entry"])
        assertEquals(JsonPrimitive("CAPABILITY_PREREQUISITES_MISSING"), verdict.getValue("stop_reason").jsonObject["code"])
        assertEquals(JsonPrimitive("BLOCKED"), verdict["task_outcome"])
        assertEquals(JsonPrimitive(false), verdict["completion_verified"])
        assertEquals(JsonPrimitive(true), verdict["partial"])
        assertEquals(JsonPrimitive(true), verdict["response_delivered"])
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("Task outcome: blocked; partial coverage retained"))
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        val terminal = events.last() as ProviderEvent.Failed
        assertEquals("GITHUB_TASK_INCOMPLETE", terminal.errorCode)
        assertEquals("BLOCKED", terminal.taskOutcome)
        val failureDetails = requireNotNull(terminal.failureDetails)
        assertEquals(JsonPrimitive("CAPABILITY_PREREQUISITES_MISSING"), failureDetails["stop_reason"])
        assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), failureDetails["recovery_action"])
        assertEquals(JsonPrimitive(false), failureDetails["resume_allowed"])
        assertEquals(JsonPrimitive(false), failureDetails["request_replay_allowed"])
        val context = IssueReportContext.fromFields("CHAT_FAILURE", failureDetails, 1_800_000_000_000)
        val diagnostic = requireNotNull(context.diagnostics)
        assertEquals("ACCEPTANCE", diagnostic.area)
        assertEquals(JsonPrimitive("RETAINED_VERDICT"), diagnostic.values["acceptance_evidence_scope"])
        assertTrue(diagnostic.values["acceptance_prerequisite_blockers"].toString().contains("FIXTURE_APPROVAL_MODE_REQUIRED"))
        assertTrue(diagnostic.values["acceptance_blocked_operation_families"].toString().contains("github_commit"))
        assertFalse(diagnostic.toString().contains("test source"))
        assertEquals(JsonPrimitive("CONDITIONAL"), book.fixtureApprovalPreflight()["state"])
        assertEquals(JsonPrimitive(false), book.fixtureApprovalPreflight()["mutation_dispatched"])
        assertEquals(retained, book.snapshot())
    }

    @Test fun offlineProviderKeepsItsConnectionErrorInsteadOfBecomingAVerificationError() = kotlinx.coroutines.runBlocking {
        val provider = object : dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession {
            override fun streamRound(tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>, exchanges: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange>) = kotlinx.coroutines.flow.flowOf(dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Completed)
        }
        val gate = GitHubVerifiedSession(provider, GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, { error("must not verify an offline model") }, {}, {})
        val failure = dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed("LOCAL_SERVICE_UNREACHABLE: CONNECT_TIMEOUT")
        val events = gate.retainedFailureResponse(failure).toList()
        val terminal = events.single() as dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.Failed
        assertEquals("LOCAL_SERVICE_UNREACHABLE", terminal.errorCode)
        assertEquals(failure.message, terminal.message)
    }

    @Test fun statusCollectsChecksWithoutModelPlanningOrVerifierRound() = runTest {
        var rounds = 0
        val sha = "a".repeat(40)
        val calls = mutableListOf<JsonObject>()
        var publicationChecks = 0
        val read = object : AgentTool {
            override val definition = AgentToolDefinition("github_context", "Status", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls += arguments
                val data = when (arguments["action"]) {
                    JsonPrimitive("status") -> """{"repository":{"full_name":"o/r","default_branch":"main"},"branch":"main","commit_sha":"$sha","open_pull_request_count":0,"latest_workflow":{"name":"Build","head_sha":"$sha","head_branch":"main","status":"completed","conclusion":"success"}}"""
                    JsonPrimitive("checks") -> """{"commit_sha":"$sha","checks":0,"statuses":0,"check_details":{"total_count":0,"check_runs":[]},"status_details":{"total_count":0,"statuses":[]},"page":1,"has_more":false}"""
                    JsonPrimitive("commits") -> """{"commit_sha":"$sha","items":[{"sha":"$sha","message":"Observed commit"}],"returned":1,"has_more":false}"""
                    else -> error("Unexpected status action: $arguments")
                }
                return AgentToolResult(callId, ToolResultContent.Json(Json.parseToJsonElement("""{"schema":"github.operation.v1","data":$data}""")), false)
            }
        }
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                check(++rounds == 1) { "Status must not drift into source inspection" }
                emit(ProviderEvent.ToolCall("status", "github_context", Json.parseToJsonElement("""{"action":"status"}""") as JsonObject))
                emit(ProviderEvent.Completed)
            }
        }
        val gate = GitHubVerifiedSession(provider, GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), { 1000 }), "status", { 8192 }, { error("Receipt-based status needs no model formatter") }, { publicationChecks++ }, {}, { 1000 }, StandardTestDispatcher(testScheduler))
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, listOf(read)).toList()
        val published = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals("The native report must be delivered once: $published", 1, published.filterIsInstance<ProviderEvent.TextDelta>().size)
        val text = published.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertEquals(0, rounds)
        assertEquals(listOf("status", "checks", "commits").map(::JsonPrimitive), calls.map { it["action"] })
        assertTrue(calls.drop(1).all { it["commit_sha"] == JsonPrimitive(sha) })
        assertEquals(2, publicationChecks)
        assertTrue(text.startsWith("# Repository status"))
        assertTrue(text, text.contains("| Branch main · Open pull requests | 0 |"))
        assertTrue(text, text.contains("| Branch main · Workflow result | success |"))
        assertFalse(text.contains("/data/") || text.contains("ev_") || text.contains("clean state"))
        val failure = published.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals("PARTIAL", failure.taskOutcome)
        assertEquals(failure, published.last())
        assertFalse(published.any { it == ProviderEvent.Completed })
    }

    @Test fun continuationRefusalPublishesOnlyAnUndeliveredApplicationReport() = runTest {
        val report = ProviderEvent.TextDelta("Saved repository observations remain partial.", OutputLineage(OutputOrigin.APPLICATION_REPORT))
        val failure = ProviderEvent.Failed(
            "The remaining acceptance criterion needs review.",
            errorCode = "GITHUB_TASK_INCOMPLETE",
            taskOutcome = "PARTIAL",
            failureDetails = buildJsonObject { put("logical_continuation_allowed", false) }
        )
        for (previous in listOf(null, ProviderEvent.TextDelta("Unverified model draft"), report.copy(text = " "), report)) {
            var rounds = 0
            var retainedReports = 0
            val session = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    previous?.let { emit(it) }
                    emit(failure)
                }

                override fun retainedFailureResponse(failure: ProviderEvent.Failed) = flow {
                    retainedReports++
                    emit(report)
                    emit(failure)
                }
            }
            val events = AgentRunner(AgentRunLimits(githubTask = true)).run(session, emptyList()).toList()
            val published = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val reports = published.filterIsInstance<ProviderEvent.TextDelta>().filter { it.lineage.origin == OutputOrigin.APPLICATION_REPORT && it.text.isNotBlank() }
            assertEquals("previous=$previous", listOf(report), reports)
            assertEquals(if (previous == report) 0 else 1, retainedReports)
            assertEquals(1, rounds)
            assertEquals(failure, published.filterIsInstance<ProviderEvent.Failed>().single())
            assertTrue(published.none { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
            assertTrue(events.none { it is AgentRunEvent.ToolStarted || it is AgentRunEvent.ToolFinished })
        }
    }

    @Test fun exhaustedStatusPublishesItsBudgetAndNextReadWithoutOpeningAModelContinuation() = runTest {
        val task = GitHubQuickWorkflow.defaults.single { it.id == "status" }.prompt + "\nBudget: 1 tool call."
        val tools = listOf("github_context", "github_pr", "github_ci").map { AgentToolDefinition(it, "Read", JsonObject(emptyMap())) }
        val saved = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("status-budget", "o/r", "main", tools.map { it.name }.toSet(), now = { 1000L }, save = { key, value -> saved[key] = value }, load = { saved[it] })
        book.retainTaskContract(task, 42, tools, 1)
        book.observe(
            ProviderEvent.ToolCall("status", "github_context", Json.parseToJsonElement("""{"action":"status"}""").jsonObject),
            AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"repository":{"full_name":"o/r"},"branch":"main","commit_sha":"${"a".repeat(40)}"}""")), false)
        )
        var report: JsonObject? = null
        val provider = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Deterministic status cannot invoke model planning")
        }
        val session = GitHubVerifiedSession(
            provider, book, task, { 8192 }, { error("Status needs no model formatter") }, {}, {},
            now = { 1000L }, computationDispatcher = StandardTestDispatcher(testScheduler), authorizedTools = tools,
            remainingToolCalls = { 0 }, onPublication = { report = it },
            openExecutionContinuation = { error("Budget exhaustion cannot open a model continuation") }
        )
        val events = session.streamRound(tools, emptyList()).toList()
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("accepted tool allowance is exhausted"))
        val verdict = requireNotNull(report)
        val budget = verdict.getValue("stage_budget").jsonObject
        assertEquals(JsonPrimitive(1), budget["effective_call_limit"])
        assertEquals(JsonPrimitive(1), budget["used_calls"])
        assertEquals(JsonPrimitive(0), budget["remaining_calls"])
        assertEquals(JsonPrimitive(0), budget["verification_reserve"])
        val next = verdict.getValue("status_checkpoint").jsonObject.getValue("next_read").jsonObject
        assertEquals(JsonPrimitive("checks"), next.getValue("arguments").jsonObject["action"])
        assertEquals(JsonPrimitive("a".repeat(40)), next.getValue("arguments").jsonObject["commit_sha"])
        val failure = events.filterIsInstance<ProviderEvent.Failed>().single()
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), failure.failureDetails?.get("stop_reason"))
        assertEquals("PARTIAL", failure.taskOutcome)
        val restored = GitHubEvidenceBook("status-budget", "o/r", "main", tools.map { it.name }.toSet(), load = { saved[it] }).stageBudget(emptyMap(), null, 0)
        for (key in listOf("effective_call_limit", "used_calls", "remaining_calls", "accepted_contract_identity")) assertEquals(budget[key], restored[key])
        assertEquals(JsonPrimitive("RETAINED_EXECUTION_CHECKPOINT"), restored["remaining_source"])
        val retainedBeforeForeignRead = saved.toMap()
        val foreignRead = runCatching {
            GitHubEvidenceBook("status-budget", "other/repo", "main", tools.map { it.name }.toSet(), load = { saved[it] }).stageBudget(emptyMap(), null, 0)
        }.exceptionOrNull()
        assertTrue(foreignRead is IllegalStateException)
        assertTrue(foreignRead?.message.orEmpty().startsWith("GITHUB_TASK_IDENTITY_CHANGED:"))
        assertEquals(retainedBeforeForeignRead, saved)
        val absent = GitHubEvidenceBook("other-task", "other/repo", "main", tools.map { it.name }.toSet(), load = { null }).stageBudget(emptyMap(), null, 0)
        assertFalse(absent.containsKey("effective_call_limit"))
        assertFalse(absent.containsKey("remaining_calls"))
    }

    @Test fun runnerRetriesTransientFailuresBeforePublishingWithoutRepeatingCompletedTools() = runTest {
        for (persistent in listOf(false, true)) {
            var rounds = 0
            var dispatches = 0
            var extractions = 0
            val read = object : AgentTool {
                override val definition = AgentToolDefinition("github_read", "Read", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    dispatches++
                    return AgentToolResult(callId, ToolResultContent.Json(JsonObject(mapOf("count" to JsonPrimitive(3)))), false)
                }
            }
            val provider = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    rounds++
                    when {
                        rounds == 1 -> {
                            emit(ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap())))
                            emit(ProviderEvent.Completed)
                        }
                        persistent || rounds == 2 -> emit(ProviderEvent.Failed("Connection reset"))
                        else -> {
                            assertTrue(exchanges.isNotEmpty())
                            emit(ProviderEvent.TextDelta("private candidate"))
                            emit(ProviderEvent.Completed)
                        }
                    }
                }
            }
            val gate = GitHubVerifiedSession(provider, GitHubEvidenceBook("b", "o/r", "main", setOf("github_read"), { 1000 }), "fix", { 8192 }, {
                extractions++
                singleCriterionAnswer(it, """{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
            }, {}, {}, { 1000 }, StandardTestDispatcher(testScheduler))
            val events = AgentRunner(AgentRunLimits(githubTask = true, maxRounds = 2)).run(gate, listOf(read)).toList()
            assertEquals(1, dispatches)
            assertEquals(if (persistent) GitHubTaskRecovery.MAX_RECOVERIES + 2 else 3, rounds)
            assertEquals(if (persistent) 0 else 1, extractions)
            val published = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }
            val failure = published.last() as ProviderEvent.Failed
            assertEquals("PARTIAL", failure.taskOutcome)
            val text = published.filterIsInstance<ProviderEvent.TextDelta>().single().text
            assertEquals(persistent, text.startsWith("**Task paused.**"))
            if (persistent) assertEquals("Connection reset", failure.message)
            assertFalse(text.contains("| Count | 3 |"))
            assertFalse(text.contains("private candidate"))
        }
    }

    @Test fun exhaustedToolFrameRepairPublishesRetainedFactsWithoutRepeatingTheRead() = runTest {
        var rounds = 0
        var dispatches = 0
        val read = object : AgentTool {
            override val definition = AgentToolDefinition("github_read", "Read", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Json(JsonObject(mapOf("count" to JsonPrimitive(3)))), false)
            }
        }
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (++rounds == 1) {
                    emit(ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap())))
                    emit(ProviderEvent.Completed)
                } else {
                    emit(ProviderEvent.Failed("Unparsed tool-call markup", errorCode = "TOOL_PROTOCOL_INVALID_FRAME"))
                }
            }
        }
        val gate = GitHubVerifiedSession(source, GitHubEvidenceBook("b", "o/r", "main", setOf("github_read"), { 1000 }), "inspect", { 8192 }, { error("No formatter after exhausted repair") }, {}, {}, { 1000 }, StandardTestDispatcher(testScheduler))
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, listOf(read)).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(4, rounds)
        assertEquals(1, dispatches)
        val text = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.startsWith("**Task paused.** Unparsed tool-call markup"))
        assertFalse(text.contains("| Count | 3 |"))
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("TOOL_PROTOCOL_INVALID_FRAME", failure.errorCode)
        assertEquals("PARTIAL", failure.taskOutcome)
    }

    @Test fun terminalFallbackCannotDisclosePrivateDraftAfterRevocation() = runTest {
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(ProviderEvent.TextDelta("PRIVATE_DRAFT_FROM_REVOKED_SOURCE"), ProviderEvent.Failed("403 forbidden"))
        }
        val gate = GitHubVerifiedSession(source, GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, { error("no formatter after failure") }, { error("access revoked") }, {})
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertTrue(events.last() is ProviderEvent.Failed)
        val status = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(status.contains("Status: BLOCKED"))
        assertFalse(status.contains("PRIVATE_DRAFT_FROM_REVOKED_SOURCE"))
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun unfinishedToolCallCannotBecomePartialCompletionOrDispatch() = runTest {
        var dispatches = 0
        var authorityChecks = 0
        var extractions = 0
        val write = object : AgentTool {
            override val definition = AgentToolDefinition("github_write", "Write", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatches++
                return AgentToolResult(callId, ToolResultContent.Text("unexpected"), false)
            }
        }
        val failure = ProviderEvent.Failed("403 forbidden")
        val privateDraft = "PRIVATE_DRAFT_FROM_UNFINISHED_WRITE"
        val source = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                ProviderEvent.TextDelta(privateDraft),
                ProviderEvent.ToolCall("pending", "github_write", JsonObject(emptyMap())),
                failure
            )
        }
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet())
        val gate = GitHubVerifiedSession(
            source,
            book,
            "fix",
            { 8192 },
            {
                extractions++
                error("must not extract")
            },
            { authorityChecks++ },
            {}
        )
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, listOf(write)).toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertEquals(0, dispatches)
        assertEquals(0, extractions)
        assertTrue("Retaining a preparation failure must still check authority", authorityChecks > 0)
        val expected = failure.copy(
            errorCode = "PROVIDER_INVOCATION_FAILED",
            failureDetails = buildJsonObject {
                put("failed_stage", "model_invocation")
                put("failure_origin", "UNKNOWN")
                put("provider_error_code_state", "ABSENT")
                put("retryable", false)
                put("request_replay_allowed", false)
                put("logical_continuation_allowed", false)
            }
        )
        assertEquals(expected, events.last())
        assertEquals(listOf(expected), events.filterIsInstance<ProviderEvent.Failed>())
        assertTrue(book.snapshot().first.isEmpty())
        val status = events.filterIsInstance<ProviderEvent.TextDelta>().single()
        assertEquals(OutputOrigin.SYSTEM_ERROR, status.lineage.origin)
        assertTrue(status.text.contains("Status: BLOCKED"))
        assertTrue(status.text.contains("No tool result was delivered for this attempt."))
        assertFalse(status.text.contains("Status: PARTIAL"))
        assertFalse(status.text.contains(privateDraft))
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.ToolResult })
        assertFalse(events.any { it is ProviderEvent.Completed })
    }

    @Test fun oversizedTaskStaysIncompleteAndOversizedDraftUsesABoundedExcerpt() = runBlocking {
        // The selector admits complete paragraphs. A single oversized paragraph cannot be sliced.
        val paragraph = "private".repeat(12)
        val oversized = "private".repeat(1000)
        assertEquals("", GitHubCandidateBlocks.select(oversized, listOf("task")))
        for ((largeTask, inputLimit) in listOf(false to 128, false to 512, false to 2048, true to 2048)) {
            val draft = if (largeTask) "private" else "$paragraph\n\n".repeat(100)
            val task = if (largeTask) "task".repeat(1000) else "task"
            val prompts = mutableListOf<String>()
            val gate = GitHubVerifiedSession(answer(draft), GitHubEvidenceBook("b", "o/r", "main", emptySet()), task, { inputLimit }, { prompt ->
                prompts += prompt
                answer("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
            }, {}, {})
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            if (largeTask || inputLimit == 128) {
                assertTrue(prompts.isEmpty())
            } else {
                val prompt = prompts.single()
                assertTrue(TextTokenEstimate.estimate(prompt) <= inputLimit)
                val request = Json.parseToJsonElement(prompt).jsonObject
                assertEquals(JsonPrimitive(task), request["task"])
                val candidate = request.getValue("candidate") as JsonPrimitive
                assertTrue(candidate.content.length in 1 until draft.length)
                assertTrue(draft.startsWith(candidate.content))
                assertTrue(candidate.content.split("\n\n").all { it == paragraph })
                if (inputLimit == 512) {
                    val longer = JsonObject(request + ("candidate" to JsonPrimitive("${candidate.content}\n\n$paragraph")))
                    assertTrue(TextTokenEstimate.estimate(longer.toString()) > inputLimit)
                }
                val requirements = request.getValue("requirements").jsonArray.map { it.jsonObject }
                assertEquals(GitHubRequestCompletion.requirements(task), requirements.map { (it.getValue("text") as JsonPrimitive).content })
                assertTrue(requirements.all { "criterion_contract" in it })
            }
            assertTrue(events.last() is ProviderEvent.Failed)
            assertFalse("An expected plan rejection is not an internal verifier fault", (events.last() as ProviderEvent.Failed).errorCode == GitHubVerificationFault.CODE)
            if (largeTask || inputLimit == 128) assertEquals("GITHUB_EXTRACTION_UNAVAILABLE", events.last().let { it as ProviderEvent.Failed }.errorCode)
            assertFalse(events.contains(ProviderEvent.Completed))
            assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().none { it.text.contains("private") })
        }
    }

    @Test fun boundedExcerptPreservesEveryCriterionAndEscapedUnicode() = runBlocking {
        val task = "Explain the change\n- Document the source\n- Explain the effect\n- List the remaining work\n- Give the result"
        // Four full criterion contracts and their evidence slots need 1,178 tokens
        // before any draft text. Leave room for a small but nonempty complete block.
        val inputLimit = 1280
        val paragraph = "Private context: 😀 quoted \"result\" at C:\\source.".repeat(3)
        val draft = "$paragraph\n\n".repeat(100)
        val prompts = mutableListOf<String>()
        val gate = GitHubVerifiedSession(answer(draft), GitHubEvidenceBook("b", "o/r", "main", emptySet()), task, { inputLimit }, { prompt ->
            prompts += prompt
            answer("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
        }, {}, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        val expected = GitHubRequestCompletion.requirements(task)
        val contracts = GitHubAcceptanceContract.criteria(task, expected).associateBy { it.id }
        val retained = prompts.flatMap { prompt ->
            assertTrue(TextTokenEstimate.estimate(prompt) <= inputLimit)
            val request = Json.parseToJsonElement(prompt).jsonObject
            assertEquals(JsonPrimitive(task), request["task"])
            val candidate = (request.getValue("candidate") as JsonPrimitive).content
            assertTrue(candidate.startsWith("Private context: 😀 quoted \"result\" at C:\\source."))
            assertTrue(candidate.length in 1 until draft.length)
            assertTrue(candidate.split("\n\n").all { it == paragraph })
            val longer = JsonObject(request + ("candidate" to JsonPrimitive("$candidate\n\n$paragraph")))
            assertTrue(TextTokenEstimate.estimate(longer.toString()) > inputLimit)
            assertEquals(candidate, candidate.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8))
            request.getValue("requirements").jsonArray.map { row ->
                val requirement = row.jsonObject
                val text = (requirement.getValue("text") as JsonPrimitive).content
                val id = GitHubRequestCompletion.id(text)
                assertEquals(JsonPrimitive(id), requirement["id"])
                assertEquals(contracts.getValue(id).json(), requirement["criterion_contract"])
                text
            }
        }
        assertEquals(expected, retained)
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.contains(ProviderEvent.Completed))
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().none { it.text.contains("Private context") })
    }

    @Test fun verificationRechecksTheInputLimitAfterFittingTheExcerpt() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L }, load = { saved[it] }, save = { id, value -> saved[id] = value })
        // Publication needs a retained tool observation even when extraction is refused by its input limit.
        book.observe(
            ProviderEvent.ToolCall("read", "github_context", buildJsonObject { put("action", "status") }),
            AgentToolResult("read", ToolResultContent.Json(buildJsonObject { put("branch", "main") }), false)
        )
        val retained = book.snapshot().first
        assertEquals(1, retained.size)
        var measurements = 0
        var extractionCalls = 0
        // The initial plan must fit the criterion and the mandatory status observation
        // together. A smaller limit on the second admission must stop dispatch.
        val initialLimit = 768
        val draft = "private paragraph with retained details.\n\n".repeat(175)
        val gate = GitHubVerifiedSession(answer(draft), book, "task", { if (measurements++ == 0) initialLimit else 128 }, {
            extractionCalls++
            error("The reduced input limit must prevent extraction")
        }, {}, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        val current = saved.filterKeys { it.startsWith("verification_current_") }.values.single()
        val observation = current.getValue(GitHubAcceptancePublicationEvidence.KEY).jsonObject
        assertEquals(JsonPrimitive("PLAN_LIMIT_CHANGED"), observation["acceptance_extraction_observation"])
        assertEquals(JsonPrimitive(128), observation["acceptance_extraction_input_limit_tokens"])
        assertTrue((observation.getValue("acceptance_extraction_required_tokens") as JsonPrimitive).content.toInt() in 513..initialLimit)
        assertEquals(JsonPrimitive(1), observation["acceptance_receipt_snapshot_count"])
        assertEquals(2, measurements)
        assertEquals(0, extractionCalls)
        assertEquals(retained, book.snapshot().first)
        assertEquals(JsonPrimitive(false), current["completion_verified"])
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.contains(ProviderEvent.Completed))
        // A refused check does not withhold the finished answer.
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("> private paragraph with retained details.") })
    }

    @Test fun exhaustedMinimumClaimBatchKeepsItsDiagnosisAndCompletedBatchesOnContinue() = runBlocking {
        val stored = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 }, load = { stored[it] }, save = { key, value -> stored[key] = value })
        val task = "Explain the change\n- Document the source\n- Explain the effect\n- List the remaining work\n- Give the result"
        val requests = mutableListOf<Pair<Int, Int>>()
        val response = """{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}"""
        fun batch(prompt: String): Int {
            val request = Json.parseToJsonElement(prompt).jsonObject
            val batch = request.getValue("batch").toString().toInt()
            requests += batch to request.getValue("claim_limit").toString().toInt()
            return batch
        }
        val privateDraft = "Private draft for the accepted request ".repeat(2_000)
        assertTrue(privateDraft.length > 64_000)
        val initial = GitHubVerifiedSession(answer(privateDraft), book(), task, { 8192 }, { prompt ->
            if (batch(prompt) == 1) {
                answer(response)
            } else {
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                        flowOf(ProviderEvent.TextDelta("{\"claims\":["), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
                }
            }
        }, {}, {}, { 1000 })
        val first = initial.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", first.errorCode)
        val firstRequests = listOf(1 to 8, 2 to 8, 2 to 1)
        assertEquals(firstRequests, requests)

        val unavailableDraft = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The saved draft must be reused")
        }
        val before = requireNotNull(book().retainedClaimExtraction())
        val completed = before.getValue("batches").jsonArray.first()
        assertTrue(completed is JsonObject)
        val resumed = GitHubVerifiedSession(unavailableDraft, book(), task, { 8192 }, {
            error("The exhausted unchanged batch must not reopen the verifier")
        }, {}, {}, { 1000 }, currentRequest = "Continue")
        val delivered = resumed.streamRound(emptyList(), emptyList()).toList()
        val repeated = delivered.last() as ProviderEvent.Failed
        assertEquals(firstRequests, requests)
        assertEquals(first.errorCode, repeated.errorCode)
        assertEquals(JsonPrimitive("UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST"), repeated.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(false), repeated.failureDetails?.get("retryable_without_new_input"))
        assertTrue(delivered.any { it is ProviderEvent.TextDelta })
        val checkpoint = requireNotNull(book().retainedClaimExtraction())
        assertEquals(JsonPrimitive(true), checkpoint["pending"])
        assertEquals(2, checkpoint.getValue("batches").jsonArray.size)
        assertEquals(completed, checkpoint.getValue("batches").jsonArray.first())
        assertEquals(JsonNull, checkpoint.getValue("batches").jsonArray[1])
    }

    @Test fun laterBatchOutputFailurePublishesQualifiedFindingsOnceAcrossRestartWithoutPendingDraft() = runBlocking {
        val stored = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook(
            "sections",
            "o/r",
            "main",
            setOf("github_context"),
            now = { 1000 },
            load = { stored[it] },
            save = { key, value -> stored[key] = value },
            retainedIds = { stored.keys.filter { it.startsWith("ev_") } }
        )
        val initialBook = book()
        initialBook.observe(
            ProviderEvent.ToolCall("branch", "github_context", buildJsonObject { put("action", "status") }),
            AgentToolResult("branch", ToolResultContent.Json(buildJsonObject { put("branch", "main") }), false)
        )
        val receiptId = initialBook.snapshot().first.keys.single()
        val task = "Explain the change\n- Document the source\n- Explain the effect\n- List the remaining work\n- Give the result"
        val finding = "The recorded branch supplies a starting point for the remaining analysis."
        val response = buildJsonObject {
            put(
                "claims",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("kind", "inferred")
                            put("text", finding)
                            put(
                                "sources",
                                JsonArray(
                                    listOf(
                                        buildJsonObject {
                                            put("receipt_id", receiptId)
                                            put("pointer", "/branch")
                                            put("value", "main")
                                        }
                                    )
                                )
                            )
                        }
                    )
                )
            )
        }.toString()
        val requests = mutableListOf<Int>()
        val targeted = mutableSetOf<Int>()
        val privateDraft = "Private pending section asserts an unverified implementation."
        val initial = GitHubVerifiedSession(answer(privateDraft), initialBook, task, { 8192 }, { prompt ->
            val request = Json.parseToJsonElement(prompt).jsonObject
            val batch = request.getValue("batch").jsonPrimitive.content.toInt()
            if (batch != 1 || !recordCriterionCorrection(request, batch, requests, targeted)) requests += batch
            if (batch == 1) {
                answer(response)
            } else {
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                        flowOf(ProviderEvent.TextDelta("{\"claims\":[\"Unverified pending claim"), ProviderEvent.Usage(finishReason = "length"), ProviderEvent.Completed)
                }
            }
        }, {}, {}, now = { 1000 })
        fun assertPartial(events: List<ProviderEvent>, draftShown: Boolean) {
            assertEquals("GITHUB_EXTRACTION_OUTPUT_LIMIT", (events.last() as ProviderEvent.Failed).errorCode)
            assertFalse(ProviderEvent.Completed in events)
            val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
            assertEquals(1, Regex(Regex.escape(finding)).findAll(text).count())
            // The finished answer appears once, marked as unverified. Unfinished checker output never does.
            assertEquals(draftShown, text.contains("## Unverified AI draft\n\n> $privateDraft"))
            assertEquals(draftShown, text.contains(privateDraft))
            assertFalse(text.contains("Unverified pending claim"))
            assertTrue(text.contains("incomplete", ignoreCase = true))
        }
        assertPartial(initial.streamRound(emptyList(), emptyList()).toList(), draftShown = true)
        assertEquals(listOf(1, 2, 2), requests)
        assertEquals(setOf(1), targeted)
        val before = requireNotNull(book().retainedClaimExtraction())
        assertEquals(JsonNull, before.getValue("batches").jsonArray[1])
        val completed = before.getValue("batches").jsonArray.first()
        val noRegeneration = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The saved private draft must not regenerate")
        }
        var publication: JsonObject? = null
        val restored = book()
        restored.restore()
        val restoredReceipts = restored.snapshot().first
        assertEquals(setOf(receiptId), restoredReceipts.keys)
        assertEquals(GitHubEvidencePolicy.catalog(initialBook.snapshot().first), GitHubEvidencePolicy.catalog(restoredReceipts))
        assertEquals(JsonPrimitive(true), restoredReceipts.getValue(receiptId)["verification_eligible"])
        val resumed = GitHubVerifiedSession(noRegeneration, restored, task, { 8192 }, { error("The unchanged exhausted batch must not renew its allowance") }, {}, {}, now = { 1000 }, currentRequest = "Continue", onPublication = { publication = it })
        assertPartial(resumed.streamRound(emptyList(), emptyList()).toList(), draftShown = false)
        assertEquals(listOf(1, 2, 2), requests)
        assertEquals(setOf(1), targeted)
        assertEquals(completed, requireNotNull(book().retainedClaimExtraction()).getValue("batches").jsonArray.first())
        val report = requireNotNull(publication)
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(true), report["resume_required"])
        assertEquals(JsonPrimitive("PARTIAL"), report["task_outcome"])
        assertEquals(JsonPrimitive("completed_claim_batches"), report["fallback"])
        val qualified = report.getValue("claims").jsonArray.map { it.jsonObject }.single { it["text"] == JsonPrimitive(finding) }
        assertEquals(JsonPrimitive("INFERRED"), qualified["status"])
        assertEquals(JsonPrimitive(receiptId), qualified.getValue("sources").jsonArray.single().jsonObject["receipt_id"])
    }

    @Test fun exhaustedSchemaRepairRetainsSuccessfulBatchesAndCannotRenewOnContinue() = runBlocking {
        val stored = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 }, load = { stored[it] }, save = { key, value -> stored[key] = value })
        val task = "Explain the change\n- Document the source\n- Explain the effect\n- List the remaining work\n- Give the result"
        val attempts = mutableListOf<Pair<Int, Int>>()
        val batchOne = """{"claims":[{"kind":"not_measured","subject":"Source verification is incomplete"}]}"""
        val initial = GitHubVerifiedSession(answer("Private unverified draft"), book(), task, { 8192 }, { payload ->
            val request = Json.parseToJsonElement(payload).jsonObject
            val batch = request.getValue("batch").jsonPrimitive.content.toInt()
            attempts += batch to request.getValue("claim_limit").jsonPrimitive.content.toInt()
            answer(if (batch == 1) batchOne else "Malformed completed output")
        }, {}, {}, { 1000 })
        val failed = initial.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", failed.errorCode)
        assertEquals(listOf(1 to 8, 2 to 8, 2 to 8), attempts)
        val before = requireNotNull(book().retainedClaimExtraction())
        assertEquals(JsonPrimitive(true), before["pending"])
        assertEquals(JsonPrimitive(true), before.getValue("batch_repairs").jsonArray[1].jsonObject["exhausted"])
        val completed = before.getValue("batches").jsonArray.first()

        val noGeneration = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The retained draft must not regenerate")
        }
        val resumed = GitHubVerifiedSession(noGeneration, book(), task, { 8192 }, { error("An exhausted unchanged batch must not open a verifier") }, {}, {}, { 1000 }, currentRequest = "Continue")
        val events = resumed.streamRound(emptyList(), emptyList()).toList()
        val repeated = events.last() as ProviderEvent.Failed
        assertEquals("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", repeated.errorCode)
        assertEquals(JsonPrimitive(false), repeated.failureDetails?.get("retryable_without_new_input"))
        assertEquals(JsonPrimitive("REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT"), repeated.failureDetails?.get("recovery_action"))
        assertEquals(JsonPrimitive(1), repeated.failureDetails?.get("extraction_batches_completed"))
        assertEquals(completed, requireNotNull(book().retainedClaimExtraction()).getValue("batches").jsonArray.first())
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().none { it.text.contains("Private unverified draft") })
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().any { it.text.contains("Continue cannot repeat this check, because its one correction is used.") })
    }

    @Test fun extractionProviderFailureKeepsItsOwnedAttemptWithoutAuthorizingPrimaryReplay() = runTest {
        val stored = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 }, load = { stored[it] }, save = { key, value -> stored[key] = value })
        var extractions = 0
        var generations = 0
        val original = ProviderEvent.Failed(
            "HTTP 429: provider rate limit reached",
            errorCode = "429",
            invocationId = "extraction-attempt",
            providerLimit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "selected", "selected-model", 31_156, "selected-scope", "RATE_LIMIT", true),
            failureDetails = buildJsonObject {
                put("failed_stage", "model_invocation")
                put("http_status", 429)
                put("retry_after_ms", 30_156)
                put("dispatched", true)
                put("remote_acceptance", "NO")
                put("retryable", true)
            }
        )
        val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                generations++
                emit(ProviderEvent.TextDelta("Saved draft"))
                emit(ProviderEvent.Completed)
            }
        }
        val gate = GitHubVerifiedSession(primary, book, "Explain the source", { 8192 }, {
            extractions++
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(original)
            }
        }, {}, {}, now = { 1000 }, computationDispatcher = StandardTestDispatcher(testScheduler))
        val events = AgentRunner(AgentRunLimits(githubTask = true)).run(gate, emptyList()).toList()
        val failed = events.filterIsInstance<AgentRunEvent.Provider>().map { it.event }.last() as ProviderEvent.Failed
        assertEquals(1, generations)
        assertEquals(1, extractions)
        assertEquals("429", failed.errorCode)
        assertEquals("extraction-attempt", failed.invocationId)
        assertEquals(null, failed.providerLimit)
        assertEquals(JsonPrimitive("claim_extraction"), failed.failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive("model_invocation"), failed.failureDetails?.get("provider_failed_stage"))
        assertEquals(JsonPrimitive(429), failed.failureDetails?.get("http_status"))
        assertEquals(JsonPrimitive(false), failed.failureDetails?.get("logical_continuation_allowed"))
        assertEquals(JsonPrimitive(false), failed.failureDetails?.get("automatic_retry_allowed"))
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitSchedulingResult.claimExtractionCheckpoint(failed.failureDetails))
        assertEquals(JsonPrimitive(31_156), failed.failureDetails?.get("retry_at_ms"))
        assertTrue(stored.values.any { it["pending"] == JsonPrimitive(true) && it["draft"] != null })

        val noGeneration = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Saved report delivery cannot dispatch a model")
        }
        val saved = GitHubVerifiedSession(noGeneration, book, "Explain the source", { 8192 }, { error("No extraction on saved report delivery") }, {}, {}, now = { 1000 }, currentRequest = "show the report")
        val redelivered = saved.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(null, redelivered.providerLimit)
        assertEquals(null, redelivered.invocationId)
        for (key in listOf("dispatched", "invocation_id", "http_status", "retry_after_ms", "remote_acceptance")) assertFalse(redelivered.failureDetails.orEmpty().containsKey(key))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun shortRejectedExtractionResumesOnlyItsOwnedBatchAndKeepsThePrimaryDraft() = runTest {
        val stored = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 + testScheduler.currentTime }, load = { stored[it] }, save = { key, value -> stored[key] = value })
        var generations = 0
        var extractions = 0
        var firstExtractionAt: Long? = null
        val primary = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                generations++
                emit(ProviderEvent.TextDelta("Saved draft"))
                emit(ProviderEvent.Completed)
            }
        }
        val rejected = ProviderEvent.Failed(
            "Rate limited",
            errorCode = "429",
            providerLimit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "selected", "selected-model", 2217, "selected-scope", "RATE_LIMIT", true, httpStatus = 429),
            invocationId = "rejected-claim-batch",
            failureDetails = buildJsonObject {
                put("remote_acceptance", "NO")
                put("request_replay_allowed", true)
            }
        )
        val gate = GitHubVerifiedSession(primary, book, "Explain the source", { 8192 }, {
            assertTrue(stored.values.any { it["pending"] == JsonPrimitive(true) && it["draft"] == JsonPrimitive("Saved draft") })
            extractions++
            if (extractions == 1) {
                firstExtractionAt = testScheduler.currentTime
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(rejected)
                }
            } else {
                assertTrue(testScheduler.currentTime >= 1217)
                val started = requireNotNull(firstExtractionAt)
                val remainingWait = (requireNotNull(rejected.providerLimit).retryAt - (1000 + started)).coerceAtLeast(0)
                assertEquals(remainingWait, testScheduler.currentTime - started)
                answer("""{"claims":[{"kind":"not_measured","subject":"Remaining acceptance"}]}""")
            }
        }, {}, {}, now = { 1000 + testScheduler.currentTime }, computationDispatcher = StandardTestDispatcher(testScheduler))
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertEquals(1, generations)
        assertEquals(2, extractions)
        assertTrue(events.none { it is ProviderEvent.Failed && it.errorCode == "429" })
        assertTrue(events.none { it is ProviderEvent.Failed && it.errorCode == "GITHUB_EXTRACTION_TIMEOUT" })
        val checkpoint = stored.entries.single { it.key.startsWith("claim_extraction_current_") }.value
        assertEquals(JsonPrimitive(false), checkpoint["pending"])
        assertEquals(JsonPrimitive("Saved draft"), checkpoint["draft"])
        assertEquals(1, checkpoint.getValue("batches").jsonArray.size)
        assertTrue(checkpoint.getValue("batches").jsonArray.all { it is JsonObject })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun secondShortExtractionRejectionRetainsAnExplicitCheckpointWithoutAnotherRetry() = runTest {
        var extractions = 0
        val stored = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", emptySet(), now = { 1000 + testScheduler.currentTime }, load = { stored[it] }, save = { key, value -> stored[key] = value })
        val gate = GitHubVerifiedSession(answer("Saved draft"), book, "Explain the source", { 8192 }, {
            extractions++
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                    ProviderEvent.Failed(
                        "Rate limited",
                        errorCode = "429",
                        providerLimit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "selected", "selected-model", 2217 + testScheduler.currentTime, "selected-scope", "RATE_LIMIT", true, httpStatus = 429),
                        invocationId = "rejected-batch-$extractions",
                        failureDetails = buildJsonObject {
                            put("failed_stage", "model_invocation")
                            put("remote_acceptance", "NO")
                            put("request_replay_allowed", true)
                        }
                    )
                )
            }
        }, {}, {}, now = { 1000 + testScheduler.currentTime }, computationDispatcher = StandardTestDispatcher(testScheduler))
        val failed = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(2, extractions)
        assertEquals("rejected-batch-2", failed.invocationId)
        assertEquals(null, failed.providerLimit)
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.ProviderWaitSchedulingResult.claimExtractionCheckpoint(failed.failureDetails))
        assertEquals(JsonPrimitive(false), failed.failureDetails?.get("automatic_retry_allowed"))
        assertEquals(JsonPrimitive(true), stored.entries.single { it.key.startsWith("claim_extraction_current_") }.value["pending"])
    }

    @Test fun providerExtractionCodesCannotBypassTheConfirmedRepairDisposition() = runBlocking {
        val prohibitions = listOf(
            buildJsonObject { put("requires_reconciliation", true) },
            buildJsonObject { put("remote_acceptance", "UNKNOWN") },
            buildJsonObject { put("request_replay_allowed", false) },
            buildJsonObject { put("logical_continuation_allowed", false) },
            buildJsonObject { put("automatic_retry_allowed", false) }
        )
        for (code in listOf("GITHUB_EXTRACTION_OUTPUT_LIMIT", "GITHUB_EXTRACTION_INVALID_RESPONSE")) {
            for (details in prohibitions) {
                var extractions = 0
                val original = ProviderEvent.Failed("Keep the original attempt", errorCode = code, transportComplete = true, invocationId = "original-attempt", failureDetails = details)
                val gate = GitHubVerifiedSession(answer("Saved draft"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "Explain the source", { 8192 }, {
                    extractions++
                    object : AgentProviderSession {
                        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(original, ProviderEvent.Completed)
                    }
                }, {}, {})
                val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
                assertEquals(1, extractions)
                assertEquals(code, failure.errorCode)
                assertEquals("original-attempt", failure.invocationId)
                details.forEach { (key, value) -> assertEquals(value, failure.failureDetails?.get(key)) }
            }
        }
    }

    @Test fun thrownExtractionTransportFailureDoesNotRepeatGenerationOrSchemaRepair() = runBlocking {
        var extractions = 0
        val gate = GitHubVerifiedSession(answer("Saved draft"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "Explain the source", { 8192 }, {
            extractions++
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> { throw java.io.IOException("connection reset") }
            }
        }, {}, {})
        val failure = gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
        assertEquals(1, extractions)
        assertEquals("CONNECTION_ABORTED", failure.errorCode)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("logical_continuation_allowed"))
        assertTrue(failure.failureDetails.toString().contains("java.io.IOException"))
    }

    @Test fun partialVerificationSavesTheCompletedDiagnosisSeparatelyFromTheVerdict() = runBlocking {
        val saved = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook(
            "diagnosis",
            "o/r",
            "main",
            setOf("github_context"),
            now = { 1000L },
            save = { key, value -> saved[key] = value },
            load = { saved[it] }
        )
        book.observe(
            ProviderEvent.ToolCall("read", "github_context", buildJsonObject { put("action", "checks") }),
            AgentToolResult("read", ToolResultContent.Json(buildJsonObject { put("checks", 1) }), false, dispatched = true)
        )
        val id = book.snapshot().first.keys.single()
        val draft = "The upstream archive may have been replaced. Compare the file size with the pinned copy."
        val session = GitHubVerifiedSession(answer(draft), book, "Fix the source code", { 8192 }, {
            answer("""{"claims":[{"kind":"fact","receipt_id":"$id","pointer":"/checks","value":1}]}""")
        }, {}, {}, now = { 1000L })
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val message = events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(message, message.contains("## Unverified AI draft"))
        assertTrue(message, message.contains(draft))
        val (retained, verdict) = requireNotNull(book.retainedAnswer())
        assertEquals(message, retained)
        assertFalse(verdict.getValue("claims").toString().contains(draft))
        assertEquals(JsonPrimitive(false), verdict["completion_verified"])
        assertTrue(events.last() is ProviderEvent.Failed)
    }

    @Test fun extractionFailureCannotOpenCorrectiveExecutionForResumableAcceptance() = runBlocking {
        val stored = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000 }, save = { key, value -> stored[key] = value })
        book.observe(
            ProviderEvent.ToolCall("read", "github_context", buildJsonObject { put("action", "checks") }),
            AgentToolResult("read", ToolResultContent.Json(buildJsonObject { put("checks", 1) }), false, dispatched = true)
        )
        var corrections = 0
        var extractions = 0
        val original = ProviderEvent.Failed(
            "The extractor's outcome needs inspection",
            errorCode = "GITHUB_TASK_INCOMPLETE",
            invocationId = "uncertain-extraction",
            failureDetails = buildJsonObject { put("requires_reconciliation", true) }
        )
        val gate = GitHubVerifiedSession(answer("Saved draft"), book, "Fix the source code", { 8192 }, {
            extractions++
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(original)
            }
        }, {}, {}, now = { 1000 }, openExecutionContinuation = {
            corrections++
            error("A failed extractor cannot authorize primary execution")
        })
        val events = gate.streamRound(listOf(AgentToolDefinition("github_context", "Repository context", JsonObject(emptyMap()))), emptyList()).toList()
        val report = stored.entries.single { it.key.startsWith("verification_current_") }.value
        val receipts = book.snapshot().first
        assertTrue(GitHubExecutionContinuation.progressKeys(receipts).isNotEmpty())
        assertFalse("An uncertain extractor outcome cannot authorize primary execution", GitHubExecutionContinuation.canResume(report, receipts, null, null, allowVerificationResume = true))
        assertEquals(GitHubEffectiveRecovery.Kind.RECONCILE_REMOTE_OUTCOME, GitHubEffectiveRecovery.resolve(report).kind)
        assertEquals(1, extractions)
        assertEquals(0, corrections)
        assertTrue(events.none { it is ProviderEvent.ToolCall || it is ProviderEvent.Completed })
        val failure = events.last() as ProviderEvent.Failed
        assertEquals("uncertain-extraction", failure.invocationId)
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("requires_reconciliation"))
    }

    @Test fun confirmedExtractionOutputLimitRetriesWithSmallerClaimsOnly() = runBlocking {
        val limits = mutableListOf<Int>()
        val gate = GitHubVerifiedSession(answer("Saved draft"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "Explain the source", { 8192 }, { prompt ->
            val limit = Json.parseToJsonElement(prompt).jsonObject.getValue("claim_limit").toString().toInt()
            limits += limit
            if (limit == 8) {
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                        ProviderEvent.TextDelta("{\"claims\":["),
                        ProviderEvent.Failed("Output limit", errorCode = "OUTPUT_LIMIT", transportComplete = true)
                    )
                }
            } else {
                answer("""{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
            }
        }, {}, {})
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertEquals(listOf(8, 1), limits)
        assertTrue(events.any { it is ProviderEvent.TextDelta })
        assertTrue((events.last() as ProviderEvent.Failed).errorCode != "GITHUB_EXTRACTION_OUTPUT_LIMIT")
    }

    @Test fun legacyReviewWithoutBatchIntentReextractsBeforeReusingClaims() = runBlocking {
        var clock = 1_000L
        val stored = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook(
            "b",
            "o/r",
            "main",
            setOf("github_pr", "github_ci"),
            now = { clock },
            load = { stored[it] },
            save = { key, value -> stored[key] = value }
        )
        suspend fun read(callId: String, tool: String, action: String, result: String) {
            val call = ProviderEvent.ToolCall(callId, tool, Json.parseToJsonElement("""{"action":"$action","pull_number":42,"verify_live":true}""").jsonObject)
            book.observe(call, AgentToolResult(callId, ToolResultContent.Json(Json.parseToJsonElement(result).jsonObject), false, dispatched = true))
        }
        read("old-pr", "github_pr", "context", """{"data":{"number":42,"title":"Old title"}}""")
        read("old-ci", "github_ci", "runs", """{"data":{"workflow_runs":[{"conclusion":"failure"}]}}""")

        val task = """Review the saved session capture and report current PR and CI status.
- Explain the original failure.
- Identify the related PR.
- Summarize the observed workflow.
- State the current result.
- Give the next action."""
        val requirements = GitHubRequestCompletion.requirements(task).distinct().chunked(GitHubClaimBatches.REQUIREMENTS_PER_BATCH)
        assertEquals(2, requirements.size)
        val requirementIds = requirements.map { group -> group.map(GitHubRequestCompletion::id).toSet() }
        val oldPrId = book.snapshot().first.entries.single { it.value["call_id"] == JsonPrimitive("old-pr") }.key
        val oldCiId = book.snapshot().first.entries.single { it.value["call_id"] == JsonPrimitive("old-ci") }.key
        fun fact(receipt: String, pointer: String, value: JsonPrimitive) = buildJsonObject {
            put("kind", "fact")
            put("receipt_id", receipt)
            put("pointer", pointer)
            put("value", value)
        }
        val completedBatch = buildJsonObject {
            put("claims", JsonArray(listOf(fact(oldPrId, "/data/number", JsonPrimitive(42)))))
            put("requirement_claims", JsonObject(emptyMap()))
            put("acceptance", JsonObject(emptyMap()))
            put("questions", JsonArray(emptyList()))
        }
        val staleBatch = buildJsonObject {
            put(
                "claims",
                JsonArray(
                    listOf(
                        fact(oldPrId, "/data/title", JsonPrimitive("Old title")),
                        fact(oldCiId, "/data/workflow_runs/0/conclusion", JsonPrimitive("failure"))
                    )
                )
            )
            put("requirement_claims", JsonObject(emptyMap()))
            put("acceptance", JsonObject(emptyMap()))
            put("questions", JsonArray(emptyList()))
        }
        book.retainClaimBatches("old-context", "old-plan", "Private saved draft", listOf(completedBatch, staleBatch), requirementIds, pending = true)

        clock = 200_000L
        read("fresh-pr", "github_pr", "context", """{"data":{"number":42,"title":"Current title"}}""")
        read("fresh-ci", "github_ci", "runs", """{"data":{"workflow_runs":[{"conclusion":"success"}]}}""")
        val fresh = book.snapshot().first
        val freshPrId = fresh.entries.single { it.value["call_id"] == JsonPrimitive("fresh-pr") }.key
        val freshCiId = fresh.entries.single { it.value["call_id"] == JsonPrimitive("fresh-ci") }.key
        val extractedBatches = mutableListOf<Int>()
        val targeted = mutableSetOf<Int>()
        val session = GitHubVerifiedSession(
            delegate = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("The retained session draft must be reused")
            },
            evidence = book,
            task = task,
            inputLimit = { 16_384 },
            openVerifier = verifier@{ prompt ->
                val request = Json.parseToJsonElement(prompt).jsonObject
                val batch = request.getValue("batch").jsonPrimitive.content.toInt()
                if (!recordCriterionCorrection(request, batch, extractedBatches, targeted)) extractedBatches += batch
                if (extractedBatches.last() == 1) {
                    return@verifier answer("""{"claims":[{"kind":"fact","receipt_id":"$freshPrId","pointer":"/data/number","value":42}],"requirement_claims":{},"acceptance":{},"questions":[]}""")
                }
                require(extractedBatches.last() == 2)
                answer(
                    """{"claims":[{"kind":"fact","receipt_id":"$freshPrId","pointer":"/data/title","value":"Current title"},{"kind":"fact","receipt_id":"$freshCiId","pointer":"/data/workflow_runs/0/conclusion","value":"success"}],"requirement_claims":{},"acceptance":{},"questions":[]}"""
                )
            },
            validatePublication = {},
            progress = {},
            now = { clock },
            resumeClaimExtraction = true,
            currentRequest = "Continue"
        )

        session.streamRound(emptyList(), emptyList()).toList()

        assertEquals(listOf(1, 2), extractedBatches)
        assertEquals(setOf(1, 2), targeted)
        val retained = requireNotNull(book.retainedClaimExtraction())
        val batches = retained.getValue("batches").jsonArray
        assertEquals("/data/number", batches[0].jsonObject.getValue("claims").jsonArray.single().jsonObject.getValue("pointer").toString().trim('"'))
        val refreshed = batches[1].jsonObject.getValue("claims").jsonArray
        assertTrue(refreshed.any { it.jsonObject["receipt_id"] == JsonPrimitive(freshPrId) })
        assertTrue(refreshed.any { it.jsonObject["receipt_id"] == JsonPrimitive(freshCiId) })
    }

    @Test fun cancellationWhilePlanningClaimsDoesNotRetainOrReplayTheCandidate() = runBlocking {
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
        book.observe(
            ProviderEvent.ToolCall("checks", "github_context", buildJsonObject { put("action", "checks") }),
            AgentToolResult("checks", ToolResultContent.Json(buildJsonObject { put("checks", 1) }), false)
        )
        val before = book.snapshot()
        var plans = 0
        var publications = 0
        val gate = GitHubVerifiedSession(
            answer("One repository check was observed."),
            book,
            "Explain the observed repository check count",
            { 8192 },
            { error("Cancelled planning must not start extraction") },
            {},
            { message ->
                if (message == "Verifying factual claims against exact tool receipts") {
                    plans++
                    throw CancellationException("Stop planning")
                }
            },
            now = { 1000L },
            onPublication = { publications++ }
        )
        val stopped = runCatching { gate.streamRound(emptyList(), emptyList()).toList() }.exceptionOrNull()
        assertTrue(stopped is CancellationException)
        assertEquals(1, plans)
        assertEquals(0, publications)
        assertEquals(before, book.snapshot())
    }

    @Test fun evidenceArrivingDuringVerificationCannotPublishAStaleCompletion() = runBlocking {
        var published: JsonObject? = null
        var verifierCalls = 0
        var descendantCompleted = false
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
        book.observe(
            ProviderEvent.ToolCall("checks", "github_context", Json.parseToJsonElement("""{"action":"checks"}""").jsonObject),
            AgentToolResult("checks", ToolResultContent.Json(Json.parseToJsonElement("""{"checks":1}""")), false)
        )
        val checksReceipt = book.snapshot().first.keys.single()
        val gate = GitHubVerifiedSession(
            answer("One repository check was observed."),
            book,
            "Explain the observed repository check count",
            { 8192 },
            {
                verifierCalls++
                // Simulate a slower owned operation completing while claim
                // extraction is inspecting the earlier receipt epoch.
                if (!descendantCompleted) {
                    descendantCompleted = true
                    book.observe(
                        ProviderEvent.ToolCall("status", "github_context", Json.parseToJsonElement("""{"action":"status"}""").jsonObject),
                        AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"commit_sha":"${"a".repeat(40)}"}""")), false)
                    )
                }
                singleCriterionAnswer(it, """{"claims":[{"kind":"fact","receipt_id":"$checksReceipt","pointer":"/checks","value":1}]}""")
            },
            {},
            {},
            now = { 1000L },
            onPublication = { published = it }
        )

        val events = gate.streamRound(emptyList(), emptyList()).toList()

        assertEquals(2, verifierCalls)
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(JsonPrimitive(true), published?.get("completion_verified"))
        assertEquals(JsonPrimitive(1), published?.get("verification_restarts"))
        assertEquals(JsonPrimitive(true), published?.get("owned_descendants_settled"))
        assertFalse(published?.get("verification_failure") == JsonPrimitive("GITHUB_EVIDENCE_ADVANCED_DURING_VERIFICATION"))
    }

    @Test fun terminalPublicationAwaitsAnOwnedDescendantReceiptBeforeSnapshotting() = runBlocking {
        var published: JsonObject? = null
        var waits = 0
        var verifierCalls = 0
        val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_context"), now = { 1000L })
        book.observe(
            ProviderEvent.ToolCall("checks", "github_context", Json.parseToJsonElement("""{"action":"checks"}""").jsonObject),
            AgentToolResult("checks", ToolResultContent.Json(Json.parseToJsonElement("""{"checks":1}""")), false)
        )
        val checksReceipt = book.snapshot().first.keys.single()
        val gate = GitHubVerifiedSession(
            answer("One repository check was observed."),
            book,
            "Explain the observed repository check count",
            { 8192 },
            {
                verifierCalls++
                singleCriterionAnswer(it, """{"claims":[{"kind":"fact","receipt_id":"$checksReceipt","pointer":"/checks","value":1}]}""")
            },
            {},
            {},
            now = { 1000L },
            onPublication = { published = it },
            awaitOwnedDescendants = { limit ->
                waits++
                assertEquals(30_000L, limit)
                // The child becomes terminal only after its final durable receipt
                // is visible to the accepted run.
                book.observe(
                    ProviderEvent.ToolCall("status", "github_context", Json.parseToJsonElement("""{"action":"status"}""").jsonObject),
                    AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"commit_sha":"${"b".repeat(40)}"}""")), false)
                )
                true
            }
        )

        val events = gate.streamRound(emptyList(), emptyList()).toList()

        assertEquals(1, waits)
        assertEquals(1, verifierCalls)
        assertEquals(ProviderEvent.Completed, events.last())
        assertEquals(JsonPrimitive(true), published?.get("owned_descendants_settled"))
        assertEquals(JsonPrimitive(2), (published?.get("execution_ledger") as? JsonObject)?.get("receipt_count"))
    }

    @Test fun largeAcceptedPlansVerifyEveryCriterionThroughBoundedDurableWindows() = runBlocking {
        for (count in listOf(33, 64, 169)) {
            val task = (1..count).joinToString("\n") { "Requirement $it must remain covered" }
            val stored = mutableMapOf<String, JsonObject>()
            val book = GitHubEvidenceBook("b-$count", "o/r", "main", emptySet(), load = { stored[it] }, save = { key, value -> stored[key] = value })
            val requested = mutableSetOf<String>()
            val batchNumbers = mutableListOf<Int>()
            var published: JsonObject? = null
            val gate = GitHubVerifiedSession(
                answer("Private draft"),
                book,
                task,
                { 8192 },
                { prompt ->
                    val request = Json.parseToJsonElement(prompt).jsonObject
                    val requirements = request.getValue("requirements").jsonArray
                    val ids = requirements.map { (it.jsonObject.getValue("id") as JsonPrimitive).content }
                    assertTrue(ids.size <= GitHubClaimBatches.REQUIREMENTS_PER_BATCH)
                    requested += ids
                    val batch = (request.getValue("batch") as JsonPrimitive).content.toInt()
                    batchNumbers += batch
                    assertEquals(JsonPrimitive((batch - 1) / GitHubClaimBatches.MAX_BATCHES + 1), request["window"])
                    answer(
                        buildJsonObject {
                            put(
                                "claims",
                                JsonArray(
                                    ids.map { id ->
                                        buildJsonObject {
                                            put("kind", "not_measured")
                                            put("subject", id)
                                        }
                                    }
                                )
                            )
                        }.toString()
                    )
                },
                {},
                {},
                onPublication = { published = it }
            )
            val events = gate.streamRound(emptyList(), emptyList()).toList()
            assertEquals(GitHubRequestCompletion.requirements(task).map(GitHubRequestCompletion::id).toSet(), requested)
            val expectedBatches = (count + GitHubClaimBatches.REQUIREMENTS_PER_BATCH - 1) / GitHubClaimBatches.REQUIREMENTS_PER_BATCH
            assertEquals((1..expectedBatches).toList(), batchNumbers)
            assertEquals(JsonPrimitive(expectedBatches), published?.get("extraction_batches_completed"))
            assertEquals(count, requireNotNull(published).getValue("requirements").jsonArray.size)
            assertEquals(JsonPrimitive(false), published?.get("completion_verified"))
            assertTrue(events.last() is ProviderEvent.Failed)
            val retained = requireNotNull(book.retainedClaimExtraction())
            assertEquals(expectedBatches, retained.getValue("batches").jsonArray.size)
            assertEquals(JsonPrimitive(expectedBatches + 1), retained["next_batch"])
            assertEquals(JsonPrimitive(false), retained["pending"])
        }
    }

    @Test fun interruptedLargePlanResumesOnlyAfterKnownRejectionAndRetainsUncertainAttempt() = runBlocking {
        val task = (1..64).joinToString("\n") { "Requirement $it must remain covered" }
        for (knownRejected in listOf(true, false)) {
            val stored = mutableMapOf<String, JsonObject>()
            var clock = 1000L
            fun book() = GitHubEvidenceBook("resumable", "o/r", "main", emptySet(), now = { clock }, load = { stored[it] }, save = { key, value -> stored[key] = value })
            val initial = mutableListOf<Int>()
            val resumed = mutableListOf<Int>()
            val retryAt = 100_000L
            val interrupted = if (knownRejected) {
                ProviderEvent.Failed(
                    "Known rejected rate limit",
                    errorCode = "429",
                    providerLimit = dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision("OPENROUTER", "selected", "model", retryAt, "scope", "RATE_LIMIT", true, httpStatus = 429),
                    failureDetails = buildJsonObject {
                        put("remote_acceptance", "NO")
                        put("request_replay_allowed", true)
                    }
                )
            } else {
                ProviderEvent.Failed(
                    "Interrupted extraction",
                    errorCode = "CONNECTION_ABORTED",
                    transportComplete = false,
                    failureDetails = buildJsonObject {
                        put("remote_acceptance", "UNKNOWN")
                        put("request_replay_allowed", false)
                    }
                )
            }
            val noGeneration = object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("A restored extraction must not regenerate the draft")
            }
            fun session(restart: Boolean) = GitHubVerifiedSession(
                if (restart) noGeneration else answer("Private draft"),
                book(),
                task,
                { 8192 },
                { prompt ->
                    val request = Json.parseToJsonElement(prompt).jsonObject
                    val batch = (request.getValue("batch") as JsonPrimitive).content.toInt()
                    (if (restart) resumed else initial) += batch
                    if (!restart && batch == 10) {
                        object : AgentProviderSession {
                            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(interrupted)
                        }
                    } else {
                        answer("""{"claims":[{"kind":"not_measured","subject":"Batch $batch"}]}""")
                    }
                },
                {},
                {},
                now = { clock },
                currentRequest = if (restart) "Continue" else task,
                resumeClaimExtraction = restart
            )
            val failed = session(false).streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed
            assertEquals(interrupted.errorCode, failed.errorCode)
            assertEquals((1..10).toList(), initial)
            val saved = requireNotNull(book().retainedClaimExtraction())
            assertEquals(JsonPrimitive(10), saved["next_batch"])
            assertEquals(JsonPrimitive(9), saved["completed_batches"])
            val completed = saved.getValue("batches").jsonArray.take(9)
            val repair = saved.getValue("batch_repairs").jsonArray[9].jsonObject
            assertEquals(JsonPrimitive(if (knownRejected) "READY" else "IN_FLIGHT"), repair["attempt_state"])
            if (knownRejected) {
                assertEquals(JsonPrimitive(retryAt), failed.failureDetails?.get("retry_not_before_ms"))
                clock = retryAt
            }
            val events = session(true).streamRound(emptyList(), emptyList()).toList()
            val retained = requireNotNull(book().retainedClaimExtraction())
            assertEquals(completed, retained.getValue("batches").jsonArray.take(9))
            if (knownRejected) {
                assertEquals((10..16).toList(), resumed)
                assertEquals(JsonPrimitive(17), retained["next_batch"])
                assertEquals(JsonPrimitive(16), retained["completed_batches"])
                assertEquals(JsonPrimitive(false), retained["pending"])
            } else {
                assertTrue(resumed.isEmpty())
                assertTrue(events.last() is ProviderEvent.Failed)
                assertEquals(JsonPrimitive(10), retained["next_batch"])
                assertEquals(JsonPrimitive(9), retained["completed_batches"])
                assertEquals(JsonPrimitive(true), retained["pending"])
                assertEquals(repair, retained.getValue("batch_repairs").jsonArray[9])
            }
        }
    }

    @Test fun claimBatchesRemapCoverageAfterDeduplicatingSharedFacts() {
        fun answer(value: String) = Json.parseToJsonElement(value).jsonObject
        val first = GitHubClaimBatches.validate(
            answer("""{"claims":[{"kind":"fact","receipt_id":"result","pointer":"/number","value":816}],"requirement_claims":{"one":[0]}}"""),
            GitHubClaimBatches.Request("", setOf("one"))
        )
        val second = GitHubClaimBatches.validate(
            answer("""{"claims":[{"kind":"fact","receipt_id":"result","pointer":"/state","value":"open"},{"kind":"fact","receipt_id":"result","pointer":"/number","value":816}],"requirement_claims":{"two":[0,1]}}"""),
            GitHubClaimBatches.Request("", setOf("two"))
        )
        val combined = GitHubClaimBatches.combine(listOf(first, second))
        assertEquals(2, combined.getValue("claims").jsonArray.size)
        assertEquals(answer("""{"one":[0],"two":[1,0]}"""), combined["requirement_claims"])
        assertTrue(runCatching { GitHubClaimBatches.validate(second, GitHubClaimBatches.Request("", setOf("one"))) }.isFailure)
    }

    @Test fun largeReviewReservesExactComparisonFactsInsideEveryVerificationBatch() = runBlocking {
        val head = "a".repeat(40)
        val base = "b".repeat(40)
        val book = GitHubEvidenceBook("review", "owner/repo", "main", setOf("github_context"), now = { 1000L })
        book.observe(
            ProviderEvent.ToolCall("status", "github_context", buildJsonObject { put("action", "status") }),
            AgentToolResult(
                "status",
                ToolResultContent.Json(
                    buildJsonObject {
                        put("branch", "main")
                        put("default_branch", "main")
                        put("commit_sha", head)
                    }
                ),
                false
            )
        )
        repeat(11) { index ->
            val count = if (index == 10) 55 else 100
            val id = "comparison-$index"
            book.observe(
                ProviderEvent.ToolCall(
                    id,
                    "github_context",
                    buildJsonObject {
                        put("action", "changes")
                        put("base_sha", base)
                        put("commit_sha", head)
                        put("page", index + 1)
                        put("per_page", 100)
                    }
                ),
                AgentToolResult(
                    id,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("base_sha", base)
                            put("head_sha", head)
                            put("files_total", 1055)
                            put("page", index + 1)
                            put("per_page", 100)
                            put("has_more", index < 10)
                            put(
                                "files",
                                JsonArray(
                                    (1..count).map { file ->
                                        buildJsonObject {
                                            put("filename", "src/Source${index * 100 + file}.kt")
                                            put("status", "modified")
                                        }
                                    }
                                )
                            )
                        }
                    ),
                    false
                )
            )
        }
        val task = "Review this branch.\nBaseline: $base\nAcceptance criteria:\n- Inspect the exact head/base revisions and changed files\n- Identify correctness findings with file/line evidence"
        val prompts = mutableListOf<JsonObject>()
        val gate = GitHubVerifiedSession(answer("Source review is incomplete."), book, task, { 6000 }, { prompt ->
            assertTrue(TextTokenEstimate.estimate(prompt) <= 6000)
            val payload = Json.parseToJsonElement(prompt).jsonObject
            prompts += payload
            val state = payload.getValue("review_state").jsonObject
            assertEquals(JsonPrimitive(base), state["base_sha"])
            assertEquals(JsonPrimitive(head), state["head_sha"])
            assertEquals(JsonPrimitive(true), state["comparison_verified"])
            assertEquals(JsonPrimitive(1055), state.getValue("comparison_coverage").jsonObject["changed_files_observed"])
            val compared = payload.getValue("catalog").jsonArray.map { it.jsonObject }
                .filter { it.getValue("arguments").jsonObject["action"] == JsonPrimitive("changes") }
            assertTrue(compared.size >= 2)
            assertTrue(compared.all { it.getValue("facts").jsonObject["/base_sha"] == JsonPrimitive(base) })
            answer("""{"claims":[{"kind":"not_measured","subject":"Source correctness review"}]}""")
        }, {}, {}, now = { 300_000L })
        val events = gate.streamRound(emptyList(), emptyList()).toList()
        assertTrue(prompts.isNotEmpty())
        assertTrue(events.none { it is ProviderEvent.ToolCall })
        assertEquals("PARTIAL", (events.last() as ProviderEvent.Failed).taskOutcome)
    }

    @Test fun newestReceiptPrefixFitsBudgetAndShrinkingCapacityPreventsDispatch() = runBlocking {
        for (shrink in listOf(false, true)) {
            var limits = 0
            var extractions = 0
            val book = GitHubEvidenceBook("b", "o/r", "main", setOf("github_read"), { 1000 })
            repeat(20) { index ->
                book.observe(ProviderEvent.ToolCall("r$index", "github_read", JsonObject(emptyMap())), AgentToolResult("r$index", ToolResultContent.Json(JsonObject(mapOf("count" to JsonPrimitive(index)))), false))
            }
            val gate = GitHubVerifiedSession(answer("private"), book, "task", { if (shrink && ++limits > 1) 1 else 700 }, { prompt ->
                extractions++
                assertTrue(TextTokenEstimate.estimate(prompt) <= 700)
                val catalog = Json.parseToJsonElement(prompt).jsonObject.getValue("catalog").jsonArray
                assertTrue(catalog.size in 1 until 20)
                assertEquals(JsonPrimitive(19), catalog.first().jsonObject.getValue("facts").jsonObject["/count"])
                singleCriterionAnswer(prompt, """{"claims":[{"kind":"not_measured","subject":"Feature acceptance"}]}""")
            }, {}, {}, { 1000 })
            assertEquals("PARTIAL", (gate.streamRound(emptyList(), emptyList()).toList().last() as ProviderEvent.Failed).taskOutcome)
            assertEquals(if (shrink) 0 else 1, extractions)
        }
    }

    @Test fun downstreamCollectorFailurePropagatesWithoutAnAlternativePublication() = runBlocking {
        val gate = GitHubVerifiedSession(answer("private"), GitHubEvidenceBook("b", "o/r", "main", emptySet()), "fix", { 8192 }, { answer("invalid JSON") }, {}, {})
        val failure = IllegalStateException("collector stopped")
        val result = runCatching { gate.streamRound(emptyList(), emptyList()).collect { throw failure } }
        assertSame(failure, result.exceptionOrNull())
    }

    @Test fun stalledChecklistRendersConcreteBlockersWithoutAnotherModelDraft() = runTest {
        var verdict: JsonObject? = null
        val book = GitHubEvidenceBook("task", "o/r", "main", setOf("github_context", "github_ci"), now = { 1000L }, save = { id, row -> if (id.startsWith("verification_current_")) verdict = row }, latestVerdict = { verdict })
        book.observe(ProviderEvent.ToolCall("status", "github_context", Json.parseToJsonElement("""{"action":"status"}""").jsonObject), AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"commit_sha":"${"a".repeat(40)}"}""")), false))
        val tools = listOf(AgentToolDefinition("github_ci", "logs", Json.parseToJsonElement("""{"properties":{"action":{"const":"logs"}}}""").jsonObject))
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("A coverage gap cannot be repaired by a model draft")
        }
        val session = GitHubVerifiedSession(delegate, book, "test all tools", { 8192 }, { error("No rewrite") }, {}, {}, now = { 1000L }, authorizedTools = tools)
        val first = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text
        val second = session.streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(first != second)
        assertTrue(second.contains("No new test evidence"))
        assertTrue(second.contains("completed job"))
        assertEquals(JsonPrimitive("BLOCKED_UNCHANGED"), verdict?.get("progress_state"))
    }

    @Test fun undeliveredChecklistSurvivesRestartAndIsPublishedBeforeStallSuppression() = runTest {
        val saved = linkedMapOf<String, JsonObject>()
        var verdict: JsonObject? = null
        fun book() = GitHubEvidenceBook(
            "task", "o/r", "main", setOf("github_context", "github_ci"), now = { 1000L },
            load = { saved[it] },
            save = { id, row ->
                saved[id] = row
                if (id.startsWith("verification_current_")) verdict = row
            },
            retainedIds = { saved.keys.filter { it.startsWith("ev_") } }, latestVerdict = { verdict }
        )
        val tools = listOf(AgentToolDefinition("github_ci", "logs", Json.parseToJsonElement("""{"properties":{"action":{"const":"logs"}}}""").jsonObject))
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent> = error("A saved checklist does not need another model draft")
        }
        fun session(evidence: GitHubEvidenceBook) = GitHubVerifiedSession(delegate, evidence, "test all tools", { 8192 }, { error("No rewrite") }, {}, {}, now = { 1000L }, authorizedTools = tools)
        val original = book()
        original.observe(ProviderEvent.ToolCall("status", "github_context", Json.parseToJsonElement("""{"action":"status"}""").jsonObject), AgentToolResult("status", ToolResultContent.Json(Json.parseToJsonElement("""{"commit_sha":"${"a".repeat(40)}"}""")), false))
        val interrupted = IllegalStateException("Delivery interrupted before acceptance")
        var preparedText: String? = null
        val failed = runCatching {
            session(original).streamRound(tools, emptyList()).collect { event ->
                if (event is ProviderEvent.TextDelta) {
                    preparedText = event.text
                    throw interrupted
                }
            }
        }
        assertSame(interrupted, failed.exceptionOrNull())
        assertEquals(JsonPrimitive(false), verdict?.get("response_delivered"))
        val restored = book()
        restored.restore()
        val resumed = session(restored).streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertEquals(preparedText, resumed)
        assertFalse(resumed.contains("No new test evidence"))
        assertEquals(JsonPrimitive(true), verdict?.get("response_delivered"))
        val deliveredAgain = session(restored).streamRound(tools, emptyList()).toList().filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(deliveredAgain.contains("No new test evidence"))
        assertEquals(JsonPrimitive("BLOCKED_UNCHANGED"), verdict?.get("progress_state"))
    }
}
