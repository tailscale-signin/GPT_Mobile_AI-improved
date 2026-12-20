package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistDiscoveryProgressTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun schema(action: String): AgentToolExchange {
        val args = json("""{"names":["github_search__selected"],"action":"$action"}""")
        val call = ProviderEvent.ToolCall("schema-$action", ProgressiveToolCatalog.NAME, args)
        val body = json("""{"available_next_round":[{"name":"github_search__selected"}],"selected_actions":{"github_search__selected":"$action"},"wire_context_budget_enforced":true}""")
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(body), false)))
    }

    private fun search(action: String, attempt: Int = 1): AgentToolExchange {
        val commit = "a".repeat(40)
        val args = json("""{"action":"$action","mode":"paths","query":"docs/README.md","path_suffix":"docs/README.md","commit_sha":"$commit"}""")
        val call = ProviderEvent.ToolCall("checklist-$action-$attempt", "github_search__selected", args)
        val data = json(
            """{"search_id":"${"b".repeat(64)}","commit_sha":"$commit","interval_start":0,"interval_end":1,"total_candidate_files":1,
                "complete":true,"has_more":false,"items":[{"path":"docs/README.md","sha":"${"c".repeat(40)}"}]}"""
        )
        val frontier = requireNotNull(GitHubSearchFrontier.capture(call.name, args, data, emptyList()))
        val receipt = json(
            """{"schema":"github.dispatch.v1","phase":"LOCAL_OR_REPLAYED","parent_result_successful":true,
                "read_source":"RETAINED","cached_read_observations":1,"mutation_requests":0,"requires_reconciliation":false,
                "model_tool_name":"${call.name}","resource_context":{"owner":"o","repo":"r","commit_sha":"$commit"},
                "tool_trace":{"schema":"github.trace.v1","call_id":"${call.callId}","tool":"github_search","action":"$action","success":true,"reused_receipt":false},
                "search_frontier":$frontier}"""
        )
        val body = json("""{"schema":"github.operation.v1","operation":"github_search","data":$data}""")
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(body), false, dispatched = false, executionReceipt = receipt)))
    }

    @Test fun twoRetainedAliasChecksFinishWithoutResettingTheSourceStallGuard() {
        val rounds = listOf(search("search"), schema("search_repository"), search("search_repository"), schema("search_code"), search("search_code"))
        val checklist = GitHubInvestigationProgress("Test all github tools")
        rounds.forEach { assertNull(checklist.observe(it)) }
        assertNotNull(checklist.observe(search("search_code", 2)))
        val restored = GitHubInvestigationProgress("Test all github tools")
        restored.restore(rounds)
        assertNotNull(restored.observe(search("search_repository", 2)))
        val engineering = GitHubInvestigationProgress("Inspect the README")
        rounds.dropLast(1).forEach { assertNull(engineering.observe(it)) }
        assertNotNull(engineering.observe(rounds.last()))
    }

    @Test fun aliasCompletionRequiresTheAcquiredSchemaAndMatchingNativeReceipt() {
        val progress = GitHubChecklistDiscoveryProgress("Test all GitHub tools")
        val exchange = search("search_code")
        val call = exchange.calls.single()
        val result = exchange.results.single()
        val receipt = requireNotNull(result.executionReceipt)
        assertFalse(progress.advances(call, result))
        val acquisition = schema("search_code")
        assertTrue(progress.advances(acquisition.calls.single(), acquisition.results.single()))
        assertFalse(progress.advances(call.copy(name = "github_search__other"), result))
        assertFalse(progress.advances(call.copy(arguments = JsonObject(call.arguments + ("verify_live" to JsonPrimitive(true)))), result))
        assertFalse(progress.advances(call.copy(arguments = JsonObject(call.arguments + ("commit_sha" to JsonPrimitive("d".repeat(40))))), result))
        assertFalse(progress.advances(call, result.copy(sharedResult = true)))
        assertFalse(progress.advances(call, result.copy(toolCallBudgetExhausted = true)))
        assertFalse(progress.advances(call, result.copy(executionReceipt = JsonObject(receipt - "search_frontier"))))
        assertFalse(progress.advances(call, result.copy(executionReceipt = JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true))))))
        assertFalse(progress.advances(call, result.copy(executionReceipt = search("search_code", 2).results.single().executionReceipt)))
        assertTrue(progress.advances(call, result))
        assertFalse(progress.advances(call, result))
    }

    @Test fun explicitChecklistTraversesTheIssuedCatalogWithoutRenewingSourceStaleness() = runTest {
        val tools = (1..61).map { AgentToolDefinition("external_$it", "External", JsonObject(emptyMap())) }
        val catalog = ProgressiveToolCatalog(tools, "Inspect tools")
        val checklist = GitHubInvestigationProgress("Test all GitHub tools")
        val engineering = GitHubInvestigationProgress("Repair a repository bug")
        var arguments = JsonObject(emptyMap())
        var last: AgentToolExchange? = null
        repeat(6) { page ->
            val call = ProviderEvent.ToolCall("directory-$page", catalog.definition.name, arguments)
            val result = catalog.execute(call.callId, call.arguments)
            assertFalse(result.isError)
            // Catalog coverage and source acquisition have distinct stall guards.
            assertFalse(DiscoveryArgumentProgress.stalled(result))
            val exchange = AgentToolExchange(listOf(call), listOf(result))
            assertNull(checklist.observe(exchange))
            val ordinary = engineering.observe(exchange)
            if (page >= 3) assertNotNull("General discovery must retain its no-progress guard", ordinary)
            val data = (result.content as ToolResultContent.Json).value.jsonObject
            arguments = (data["continuation_call"] as? JsonObject)?.get("arguments") as? JsonObject ?: JsonObject(emptyMap())
            last = exchange
        }
        assertNotNull("Catalog traversal does not reset source staleness or permit replay", checklist.observe(requireNotNull(last)))
    }

    @Test fun newExactActionSchemasGetOneHandoffButAlternationCannotResetTheGuard() = runTest {
        val definition = GitHubOperationTool.definition("github_context", "github_context__github_api")
        val catalog = ProgressiveToolCatalog(listOf(definition), "Test all GitHub tools", githubMode = true)
        val progress = GitHubInvestigationProgress("Test all GitHub tools")
        repeat(3) { index ->
            val call = ProviderEvent.ToolCall("unchanged-$index", catalog.definition.name, JsonObject(emptyMap()))
            assertNull(progress.observe(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(JsonObject(emptyMap())), false)))))
        }
        suspend fun acquire(action: String): AgentToolExchange {
            val call = ProviderEvent.ToolCall(
                "schema-$action",
                catalog.definition.name,
                buildJsonObject {
                    put("names", JsonArray(listOf(JsonPrimitive(definition.name))))
                    put("action", action)
                }
            )
            return AgentToolExchange(listOf(call), listOf(catalog.execute(call.callId, call.arguments)))
        }
        val repository = acquire("repository")
        assertNull(progress.observe(repository))
        assertNull(progress.observe(acquire("resolve")))
        assertNotNull(progress.observe(repository))
    }

    @Test fun inventedCursorsChangedVersionsAndUnadmittedNamesAreNotCoverage() = runTest {
        val catalog = ProgressiveToolCatalog((1..30).map { AgentToolDefinition("external_$it", "External", JsonObject(emptyMap())) }, "Inspect tools")
        val progress = GitHubChecklistDiscoveryProgress("Test all GitHub tools")
        val first = ProviderEvent.ToolCall("first", catalog.definition.name, JsonObject(emptyMap()))
        val initial = catalog.execute(first.callId, first.arguments)
        assertTrue(progress.advances(first, initial))
        val body = (initial.content as ToolResultContent.Json).value.jsonObject
        val next = ProviderEvent.ToolCall("next", catalog.definition.name, body.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject)
        val result = catalog.execute(next.callId, next.arguments)
        val changed = (result.content as ToolResultContent.Json).value.jsonObject
        assertFalse(progress.advances(next, result.copy(content = ToolResultContent.Json(JsonObject(changed + ("inventory_version" to JsonPrimitive("f".repeat(64))))))))
        assertFalse(progress.advances(next.copy(arguments = JsonObject(next.arguments + ("inventory_cursor" to JsonPrimitive(1)))), result))
        assertTrue(progress.advances(next, result))
        assertFalse(progress.advances(next, result))
        val unknown = ProviderEvent.ToolCall("unknown", catalog.definition.name, buildJsonObject { put("names", JsonArray(listOf(JsonPrimitive("not_authorized")))) })
        assertFalse(progress.advances(unknown, catalog.execute(unknown.callId, unknown.arguments)))
    }
}
