package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolBatchPlannerTest {
    @Test fun onlyANewBoundStatusMayReopenThreeUnsentRevisionPrechecks() {
        val head = "a".repeat(40)
        val call = ProviderEvent.ToolCall(
            "retry",
            "github_context__one",
            buildJsonObject {
                put("action", "checks")
                put("commit_sha", head)
            }
        )
        val nodes = listOf(ToolBatchNode(call, emptySet(), true))
        val used = mapOf(toolRepeatKey(call) to 3)
        val admission = planToolBatch(listOf(call), 1, setOf(call.name), used, emptySet(), 8) { it.name }
        val prior = (1..3).map { index ->
            val attempt = call.copy(callId = "prior-$index")
            val rejected = AgentToolResult(attempt.callId, ToolResultContent.Text(""), isError = true, dispatched = false, errorCode = "GITHUB_REF_UNAVAILABLE")
            AgentToolExchange(listOf(attempt), listOf(rejected))
        }
        val refresh = call.copy(callId = "observed", arguments = buildJsonObject { put("action", "status") })
        val observed = AgentToolResult(
            refresh.callId,
            ToolResultContent.Json(buildJsonObject { put("commit_sha", head) }),
            isError = false,
            executionReceipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "OBSERVED")
                put("parent_result_successful", true)
                put("call_id", refresh.callId)
                put("read_response_observations", 1)
                put("mutation_requests", 0)
                put(
                    "resource_context",
                    buildJsonObject {
                        put("owner", "o")
                        put("repo", "r")
                    }
                )
            }
        )
        val confirmation = AgentToolExchange(listOf(refresh), listOf(observed))
        fun reopen(history: List<AgentToolExchange>, repo: String = "o/r") = recoveredPinnedRead(nodes, admission, used, history) { repo }
        assertEquals(call.callId, reopen(prior + confirmation))
        assertEquals(null, reopen(prior))
        assertEquals(null, reopen(listOf(confirmation) + prior))
        assertEquals(null, reopen(prior + confirmation, "o/another"))
        assertEquals(null, reopen(prior + confirmation.copy(results = listOf(observed.copy(sharedResult = true)))))
        assertEquals(null, reopen(prior.dropLast(1) + prior.last().copy(results = listOf(prior.last().results.single().copy(dispatched = true))) + confirmation))
        assertEquals(null, reopen(prior + confirmation + prior.first()))

        fun reopenWith(name: String, args: JsonObject): String? {
            val retry = call.copy(name = name, arguments = args)
            val counts = mapOf(toolRepeatKey(retry) to 3)
            val plan = planToolBatch(listOf(retry), 1, setOf(name), counts, emptySet(), 8) { it.name }
            val attempts = prior.map { exchange ->
                exchange.copy(calls = listOf(retry.copy(callId = exchange.calls.single().callId)))
            }
            return recoveredPinnedRead(listOf(ToolBatchNode(retry, emptySet(), true)), plan, counts, attempts + confirmation) { "o/r" }
        }
        val checks = buildJsonObject {
            put("action", "checks")
            put("ref", head.uppercase())
        }
        val runs = buildJsonObject {
            put("action", "runs")
            put("head_sha", head)
            put("branch", "main")
        }
        assertEquals(call.callId, reopenWith(call.name, checks))
        assertEquals(call.callId, reopenWith("github_ci__one", runs))
        for (extra in listOf(
            buildJsonObject { put("commit_sha", "b".repeat(40)) },
            buildJsonObject { put("ref", "main") },
            buildJsonObject { put("view_cursor", "saved") },
            buildJsonObject { put("evidence_id", "saved") }
        )) {
            assertEquals(null, reopenWith(call.name, JsonObject(checks + extra)))
            assertEquals(null, reopenWith("github_ci__one", JsonObject(runs + extra)))
        }
        assertEquals(
            null,
            reopenWith(
                "github_ci__one",
                buildJsonObject {
                    put("action", "runs")
                    put("ref", head)
                }
            )
        )
    }

    @Test fun savedEvidencePaginationDoesNotConsumeTheSameInvocationRepeatLimit() {
        val first = ProviderEvent.ToolCall("first", "read_recovery_context", buildJsonObject { put("offset", 0) })
        val next = first.copy(callId = "next", arguments = buildJsonObject { put("offset", 8000) })
        val plan = planToolBatch(listOf(first, next), 40, setOf(first.name), mapOf(toolRepeatKey(first) to 3), emptySet(), 24) { it.name }
        assertEquals(listOf(next), plan.executable)
        assertEquals(setOf(first.callId), plan.perToolSuppressedIds)
    }

    @Test fun freshDependentReadsCanRevalidateAnEarlierSuccessfulContextWithinTheCallBudget() {
        val context = ProviderEvent.ToolCall("context", "github_context", buildJsonObject { put("action", "resolve") })
        val read = ProviderEvent.ToolCall("read", "github_read", buildJsonObject { put("path", "README.md") })
        val calls = listOf(context, read)
        val used = mapOf(toolRepeatKey(context) to 3)
        val nodes = listOf(ToolBatchNode(context, emptySet(), false), ToolBatchNode(read, setOf(context.callId), true))
        val available = calls.mapTo(hashSetOf()) { it.name }
        val admission = planToolBatch(calls, 2, available, used, emptySet(), 3) { it.name }
        val previous = AgentToolResult("past", ToolResultContent.Text("Resolved"), false)
        fun history(result: AgentToolResult) = listOf(AgentToolExchange(listOf(context.copy(callId = "past")), listOf(result)))
        val refresh = contextRefreshPrerequisite(nodes, admission, used, history(previous), 2)
        assertEquals(context.callId, refresh)
        val replanned = planToolBatch(calls, 2, available, used, emptySet(), 3, refreshContextId = refresh) { it.name }
        assertEquals(calls, dependencyClosedPlan(replanned, nodes).executable)
        assertEquals(2, replanned.acceptedByName.values.sum())
        assertEquals(null, contextRefreshPrerequisite(nodes, admission, used, history(previous.copy(isError = true)), 2))
        assertEquals(null, contextRefreshPrerequisite(nodes, admission, used, history(previous), 1))
        assertEquals(null, contextRefreshPrerequisite(nodes, admission, used + (toolRepeatKey(read) to 1), history(previous), 2))
        assertEquals(null, contextRefreshPrerequisite(nodes.dropLast(1) + nodes.last().copy(parallelRead = false), admission, used, history(previous), 2))
    }

    @Test fun retainedCallsAfterQueuedCallsDoNotIncreaseFreshDispatchCapacity() {
        val calls = listOf("fresh-1", "fresh-2", "retained").map { ProviderEvent.ToolCall(it, "write", JsonObject(emptyMap())) }
        val plan = planToolBatch(calls, 1, setOf("write"), emptyMap(), emptySet(), 24, setOf("retained")) { it.name }
        assertEquals(listOf("fresh-1", "retained"), plan.executable.map { it.callId })
        assertEquals(listOf("fresh-2"), plan.deferred.map { it.callId })
        assertEquals(1, plan.acceptedByName["write"])
    }

    @Test fun separateSourcesDoNotExhaustTheReaderRepeatLimit() {
        fun call(id: String, url: String) = ProviderEvent.ToolCall(id, "mcp__jina__read_url", kotlinx.serialization.json.buildJsonObject { put("url", kotlinx.serialization.json.JsonPrimitive(url)) })
        val first = call("1", "https://example.org/one")
        val second = call("2", "https://example.org/two")
        val plan = planToolBatch(listOf(first, second), 40, setOf(first.name), mapOf(toolRepeatKey(first) to 3), emptySet(), 24) { it.name }
        assertEquals(listOf(second), plan.executable)
        assertEquals(setOf("1"), plan.perToolSuppressedIds)
        assertTrue(plan.disabledNames.isEmpty())
    }

    @Test fun admittedCallsSurviveRemovalOfARepeatedTool() {
        val calls = (0..3).map { ProviderEvent.ToolCall("$it", "search_nodes", JsonObject(emptyMap())) }
        val plan = planToolBatch(calls, 10, setOf("search_nodes"), mapOf("search_nodes" to 1), emptySet(), 16) { it.name }
        assertEquals(listOf("0", "1"), plan.executable.map { it.callId })
        assertEquals(setOf("2", "3"), plan.perToolSuppressedIds)
        assertEquals(setOf("search_nodes"), plan.disabledNames)
        assertEquals(2, plan.acceptedByName["search_nodes"])
    }

    @Test fun hostSuppressionDoesNotBlockIndependentEndpoints() {
        val calls = (0..2).map { ProviderEvent.ToolCall("$it", "read_url", JsonObject(emptyMap())) }
        val plan = planToolBatch(calls, 2, setOf("read_url"), emptyMap(), setOf("0"), 16) { it.callId }
        assertEquals(listOf("1", "2"), plan.executable.map { it.callId })
        assertEquals(listOf("0"), plan.deferred.map { it.callId })
        assertEquals(setOf("0"), plan.hostSuppressedIds)
        assertTrue(plan.disabledNames.isEmpty())
    }

    @Test fun unavailableNamesAreNotReportedAsRepeatLimits() {
        val call = ProviderEvent.ToolCall("first", "github_read_file", JsonObject(emptyMap()))
        val plan = planToolBatch(listOf(call), 10, setOf("github_read__github_api"), emptyMap(), emptySet(), 24) { it.name }
        assertTrue(plan.executable.isEmpty())
        assertTrue(plan.perToolSuppressedIds.isEmpty())
        assertEquals(setOf("first"), plan.unavailableIds)
        assertTrue(plan.acceptedByName.isEmpty())
    }

    @Test fun bareReadAliasResolvesOnlyToOneAuthorizedCapability() {
        val call = ProviderEvent.ToolCall("read", "github_search", JsonObject(emptyMap()))
        assertEquals("github_search__github_api", resolveGitHubReadAlias(call, setOf("github_search__github_api")).name)
        assertEquals(call, resolveGitHubReadAlias(call, emptySet()))
        assertEquals(call, resolveGitHubReadAlias(call, setOf("github_search__one", "github_search__two")))
        assertEquals(call, resolveGitHubReadAlias(call, setOf("github_search", "github_search__one")))
        val foreign = call.copy(name = "github_search__removed")
        assertEquals(foreign, resolveGitHubReadAlias(foreign, setOf("github_search__github_api")))
        val mutation = call.copy(name = "github_write")
        assertEquals(mutation, resolveGitHubReadAlias(mutation, setOf("github_write__github_api")))
    }
}
