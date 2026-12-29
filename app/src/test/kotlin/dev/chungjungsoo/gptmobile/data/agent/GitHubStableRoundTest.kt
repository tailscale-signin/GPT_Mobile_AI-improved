package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubStableRoundTest {
    private val task = "Fix all open issues in the selected repository"
    private val definitions = listOf("github_issue", "github_search", "github_read", "github_context", "github_stage_patch", "github_ci")
        .map { GitHubOperationTool.definition(it, "${it}__selected") }

    @Test fun issueProgressIsSizedWithoutChangingTheOriginalBodyOrArguments() {
        val call = ProviderEvent.ToolCall("report", definitions.first().name, issue(7))
        val result = AgentToolResult(call.callId, ToolResultContent.Text("Exact report body"), false)
        val exchange = AgentToolExchange(listOf(call), listOf(result))
        val state = buildJsonObject { put("focus_issue", 7) }
        val history = listOf(exchange)
        val control = requireNotNull(GitHubContinuationMemory.issueControl(history, task, state, 8192))
        val projected = GitHubContinuationMemory.project(history, control.continuationMemory).single()
        assertEquals(exchange.calls, projected.calls)
        assertEquals(result.content, projected.results.single().content)
        assertTrue(result.assistMetadata.isEmpty())
        assertTrue(projected.results.single().assistMetadata.any { it["task_issue_progress"] == state })
        assertTrue(GitHubContinuationMemory.reservation(control.continuationMemory) in 1..4096)
        assertEquals(null, GitHubContinuationMemory.issueControl(history, task, state, 32))
    }

    @Test fun allAuthorizedSchemasStayStableAcrossFocusAndRevocation() {
        val catalog = ProgressiveToolCatalog(definitions, task, githubMode = true)
        val allowed = definitions + catalog.definition
        catalog.schemaRoom(allowed.sumOf { providerSchemaTokens(it, true) })
        val initial = catalog.selected(allowed)
        assertEquals(allowed.sortedBy { it.name }, initial)
        val focus = Json.parseToJsonElement("""{"acceptance_ledger":{"requirements":[{"id":"github_ci:jobs","state":"NOT_TESTED","required":true}]}}""").jsonObject
        catalog.focusRequirement(focus)
        assertEquals(initial, catalog.selected(allowed.reversed()))
        requireNotNull(catalog.admitRecoveryAction(definitions.first(), "context"))
        assertEquals(initial, catalog.selected(allowed.reversed()))
        val revoked = allowed.drop(1)
        assertEquals(revoked.sortedBy { it.name }, catalog.selected(revoked))
        catalog.schemaRoom(0)
        assertTrue(catalog.selected(revoked).size < revoked.size)
    }

    @Test fun smallerRouteRetiresItsPredecessorsRoomAndRevokedOffers() = runTest {
        val catalog = ProgressiveToolCatalog(definitions, task, githubMode = true, contextCeilingTokens = 128_000)
        val allowed = definitions + catalog.definition
        catalog.schemaRoom(allowed.sumOf { providerSchemaTokens(it, true) })
        assertEquals(allowed.size, catalog.selected(allowed).size)
        catalog.limitContext(512)
        assertFalse(catalog.stableOffer(definitions.first().name))
        assertTrue(catalog.selected(allowed).size < allowed.size)
        catalog.selected(listOf(catalog.definition))
        val raw = catalog.execute("inventory", buildJsonObject { put("catalog_only", true) })
        val body = (raw.content as ToolResultContent.Json).value.jsonObject
        assertTrue(body.getValue("available_next_round").jsonArray.isEmpty())
    }

    @Test fun implicitPinnedRangeReadClearsTheFocusedHandoff() {
        val catalog = ProgressiveToolCatalog(definitions, task, githubMode = true)
        val reader = definitions.first { it.name.startsWith("github_read__") }
        val arguments = Json.parseToJsonElement("""{"ranges":[{"path":"src/main.kt","start_line":1,"max_lines":40}]}""").jsonObject
        val selector = GitHubRoundPolicy.recoverySelector(reader.name, arguments)
        val projected = requireNotNull(catalog.admitRecoveryAction(reader, selector))
        assertTrue(ToolArgumentValidator.errors(arguments, projected.inputSchema).isEmpty())
        assertEquals(reader.name, catalog.focusedOperation(listOf(projected)))
        catalog.recordObservation(reader.name, AgentToolResult("fresh", ToolResultContent.Text("source"), false, dispatched = true), arguments = arguments)
        assertEquals(null, catalog.focusedOperation(listOf(projected)))
    }

    @Test fun mixedUnknownAcquisitionProducesAnExecutableLocalProposal() = runTest {
        var acquisitions = 0
        val catalog = ProgressiveToolCatalog(definitions, task, githubMode = true, acquireCold = { _, _ ->
            acquisitions++
            emptyList()
        })
        val visible = definitions.first()
        catalog.selected(listOf(visible, catalog.definition))
        val names = listOf(visible.name, "unknown_reader", definitions.last().name).map(::JsonPrimitive)
        val request = buildJsonObject {
            put("action", "acquire")
            put("names", JsonArray(names))
        }
        val rejected = catalog.execute("selector", request)
        assertTrue(rejected.isError)
        assertFalse(rejected.dispatched)
        val body = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertEquals(names.drop(1), body.getValue("unknown_names").jsonArray.toList())
        val proposal = body.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive(catalog.definition.name), proposal["tool"])
        val arguments = proposal.getValue("arguments").jsonObject
        assertEquals(JsonArray(names.take(1)), arguments["names"])
        assertTrue(ToolArgumentValidator.errors(arguments, catalog.definition.inputSchema).isEmpty())
        val corrected = catalog.execute("inspect", arguments)
        assertFalse(corrected.isError)
        assertFalse(corrected.dispatched)
        assertEquals(0, acquisitions)
    }

    @Test fun unfittedDiscoveryRecipesAreRemovedBeforeReplay() = runTest {
        val catalog = ProgressiveToolCatalog(definitions, task, githubMode = true)
        val call = ProviderEvent.ToolCall("inspect", catalog.definition.name, buildJsonObject {})
        val original = catalog.execute(call.callId, call.arguments)
        val payload = (original.content as ToolResultContent.Json).value.jsonObject
        val recipe = Json.parseToJsonElement("""{"tool":"${catalog.definition.name}","arguments":{"query":"missing","catalog_only":false}}""")
        val augmented = original.copy(content = ToolResultContent.Json(JsonObject(payload + ("acquisition_call" to recipe))))
        fun corrected(tools: List<AgentToolDefinition>) =
            (reconcileDiscoveryResults(listOf(call), listOf(augmented), tools).single().content as ToolResultContent.Json).value.jsonObject
        assertEquals(recipe, corrected(definitions + catalog.definition)["acquisition_call"])
        assertFalse("acquisition_call" in corrected(definitions))
    }

    @Test fun issueReadsRemainIndependentAndThrottleOnRateLimits() {
        val tool = object : AgentTool {
            override val definition = definitions.first()
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Planning only")
        }
        val calls = (1..8).map { id ->
            ProviderEvent.ToolCall("read-$id", tool.definition.name, issue(id))
        }
        val plan = planIntelligentBatch(calls, mapOf(tool.definition.name to tool))
        assertTrue(plan.all { it.parallelRead && it.dependencies.isEmpty() })
        val lane = plan.first().schedulingLane
        val window = AdaptiveBatchWindow(8, issueReadWidth = 8)
        assertEquals(8, window.capacity(lane))
        window.observe(lane, AgentToolResult("busy", ToolResultContent.Text("busy"), true, errorCode = "GITHUB_RATE_LIMITED"), 20)
        assertEquals(4, window.capacity(lane))
    }

    @Test fun healthyIssueReadsDoNotGrowPastTheAcceptedEffort() {
        val key = "github:selected:github_issue"
        val ok = AgentToolResult("ok", ToolResultContent.Text("ok"), false, dispatched = true)
        for (width in listOf(1, 2, 3, 4, 6, 8)) {
            val window = AdaptiveBatchWindow(12, issueReadWidth = width)
            repeat(80) { window.observe(key, ok, 40) }
            assertEquals(width, window.capacity(key))
            window.observe(key, ok.copy(isError = true, errorCode = "GITHUB_RATE_LIMITED"), 50)
            assertEquals(maxOf(1, width / 2), window.capacity(key))
            repeat(80) { window.observe(key, ok, 40) }
            assertEquals(width, window.capacity(key))
        }
    }

    @Test fun generousReplayRetainsEvidenceAndDistinctCallIdentities() = runTest {
        val value = ToolResultContent.Text("verified source line ".repeat(128))
        val exchanges = (1..2).map { index ->
            val call = ProviderEvent.ToolCall("source-$index", "github_issue", issue(4))
            AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, value, false)))
        }
        val prepared = ToolReplayPreparation.prepare(exchanges, 30_000, 256, true, task)
        assertEquals(exchanges.flatMap { it.calls }, prepared.exchanges.flatMap { it.calls })
        assertEquals(listOf(value, value), prepared.exchanges.flatMap { it.results }.map { it.content })
        assertTrue(prepared.compactedTokens <= 30_000)
    }

    private fun issue(id: Int) = buildJsonObject {
        put("action", "context")
        put("issue_number", id)
    }

    @Test fun threeLocalFailuresAllowOneFreshVerifiedReadWithoutAnotherModelProposal() = runTest {
        val observed = mutableListOf<String>()
        val issueTool = object : AgentTool {
            override val definition = GitHubOperationTool.definition("github_issue")
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                observed.add(callId)
                return if (callId == "fresh") {
                    AgentToolResult(callId, ToolResultContent.Text("Fresh issue evidence"), false)
                } else {
                    AgentToolResult(callId, ToolResultContent.Text("Local page refused"), true, errorCode = "SAVED_VIEW_PAGE_CAPACITY", dispatched = false)
                }
            }
        }
        val fresh = ProviderEvent.ToolCall("fresh", issueTool.definition.name, issue(4))
        var rounds = 0
        val session = object : AgentProviderSession {
            override suspend fun requiredToolAction(authorized: () -> List<AgentToolDefinition>) = fresh.takeIf { rounds == 3 && "fresh" !in observed }
            override suspend fun independentRecoveryAction(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                fresh.takeIf { tools.any { it.name == fresh.name } && exchanges.size == 3 }
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                if (++rounds <= 3 && tools.isNotEmpty()) {
                    emit(ProviderEvent.ToolCall("local-$rounds", issueTool.definition.name, issue(rounds)))
                } else {
                    emit(ProviderEvent.TextDelta("Retained observations and outstanding failed reads."))
                }
                emit(ProviderEvent.Completed)
            }
        }
        AgentRunner(AgentRunLimits(githubTask = true, githubTaskRequest = task, maxToolCalls = 12))
            .run(session, listOf(issueTool)).toList()
        assertEquals(listOf("local-1", "local-2", "local-3", "fresh"), observed)
    }
}
