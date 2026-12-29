package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.modelCompatibleGitHubToolSchema
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubTool
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadContractRecoveryTest {
    private val head = "a".repeat(40)
    private fun args(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun portableSchemaRejectsConflictsInEveryRangeAndRetainsTheFullCorrection() {
        val ranges = (1..8).joinToString(",") { n ->
            val second = if (n <= 5) ",\"max_lines\":4" else ""
            """{"path":"source-$n.kt","start_line":1,"end_line":10$second}"""
        }
        val request = args("""{"owner":"fixture","repo":"app","ranges":[$ranges]}""")
        val full = GitHubOperationTool.definition("github_read")
        for (tool in listOf(full, requireNotNull(GitHubActionSchema.project(full, "ranges")))) {
            val wire = modelCompatibleGitHubToolSchema(tool.inputSchema)
            assertFalse(wire.toString().contains("oneOf"))
            assertTrue(ToolArgumentValidator.errors(request, wire).isNotEmpty())
            val rejection = ToolArgumentValidator.rejection("conflicts", tool.name, request, tool.inputSchema)
            assertFalse(rejection.dispatched)
            assertEquals(JsonPrimitive(5), rejection.executionReceipt?.get("read_invalid_window_count"))
            val fixed = (rejection.content as ToolResultContent.Json).value.jsonObject.getValue("correction_call").jsonObject.getValue("arguments").jsonObject
            assertEquals(8, (fixed["ranges"] as JsonArray).size)
            assertTrue(ToolArgumentValidator.errors(fixed, wire).isEmpty())
            for (field in listOf("", ",\"end_line\":-1", ",\"max_lines\":20")) {
                assertTrue(ToolArgumentValidator.errors(args("""{"ranges":[{"path":"a.kt"$field}]}"""), wire).isEmpty())
            }
        }
    }

    @Test fun knownRepositoryAndRefGetAnExplicitStatusProposalWithoutGuessingASearch() {
        val full = GitHubOperationTool.definition("github_context", "github_context__selected")
        val input = args("""{"action":"repositories","owner":"org","repo":"app","ref":"feature/topic"}""")
        for (action in listOf("repositories", "commit_search")) {
            for (tool in listOf(full, requireNotNull(GitHubActionSchema.project(full, action)))) {
                val wire = modelCompatibleGitHubToolSchema(tool.inputSchema)
                assertTrue(ToolArgumentValidator.errors(args("""{"action":"$action"}"""), wire).isNotEmpty())
                assertTrue(ToolArgumentValidator.errors(args("""{"action":"$action","query":"android"}"""), wire).isEmpty())
            }
        }
        fun proposal(request: JsonObject): JsonObject? {
            val rejection = ToolArgumentValidator.rejection("missing", full.name, request, full.inputSchema)
            assertFalse(rejection.dispatched)
            return (rejection.content as ToolResultContent.Json).value.jsonObject["correction_call"] as? JsonObject
        }
        val corrected = requireNotNull(proposal(input))
        assertEquals(JsonPrimitive(full.name), corrected["tool"])
        assertEquals(JsonObject(input + ("action" to JsonPrimitive("status"))), corrected["arguments"])
        assertNull(proposal(JsonObject(input - "repo")))
        assertNull(proposal(JsonObject(input + ("view_cursor" to JsonPrimitive("opaque")))))
        assertNull(proposal(JsonObject(input + ("action" to JsonPrimitive("changes")))))
    }

    @Test fun rejectedPinnedSearchCanKeepAnExplicitImmutableRef() {
        val tool = GitHubOperationTool.definition("github_search", "github_search__selected")
        val request = args("""{"action":"search","owner":"org","repo":"app","query":"Core","ref":"$head"}""")
        fun proposal(input: JsonObject): JsonObject? {
            val rejection = ToolArgumentValidator.rejection("search", tool.name, input, tool.inputSchema)
            assertFalse(rejection.dispatched)
            val call = (rejection.content as ToolResultContent.Json).value.jsonObject["correction_call"] as? JsonObject
            return call?.get("arguments") as? JsonObject
        }
        assertEquals(JsonObject(request - "ref" + ("commit_sha" to JsonPrimitive(head))), proposal(request))
        for ((key, value) in listOf("index_cursor" to JsonPrimitive(2), "ref" to JsonPrimitive("main"), "query" to JsonPrimitive("is:issue broken"), "commit_sha" to JsonPrimitive("b".repeat(40)))) {
            assertNull(proposal(JsonObject(request + (key to value))))
        }
    }

    @Test fun missingCiPagesResumeOnlyOnceWithExactNativeBindings() = runBlocking {
        for ((action, collection, selectors) in listOf(
            Triple("runs", "workflow_runs", ""","head_sha":"$head","status":"failure","workflow_id":81"""),
            Triple("workflows", "workflows", ""),
            Triple("jobs", "jobs", ""","run_id":5000000000,"run_attempt":2,"expected_head_sha":"$head""""),
            Triple("artifacts", "artifacts", ""","run_id":5000000000,"run_attempt":2,"expected_head_sha":"$head"""")
        )) {
            val tool = GitHubOperationTool.definition("github_ci", "github_ci__selected")
            val input = args("""{"action":"$action","owner":"team","repo":"app","page":2$selectors}""")
            val pageSize = if (action == "runs") 100 else 30
            val source = ProviderEvent.ToolCall("page", tool.name, input)
            val native = requireNotNull(GitHubOperationTool.nativeArguments(tool.name, input))
            val payload = args("""{"$collection":[{"id":8}],"page":2,"per_page":$pageSize,"total_count":${pageSize + 1},"has_more":false}""")
            val backend = object : AgentTool {
                override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    assertEquals(native, arguments)
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Json(payload),
                        false,
                        dispatched = true,
                        executionReceipt = buildJsonObject {
                            put("schema", "github.dispatch.v1")
                            put("phase", "OBSERVED")
                            put("parent_result_successful", true)
                            put("read_response_observations", 1)
                            put("mutation_requests", 0)
                            put("resource_context", JsonObject(native - setOf("action", "status")))
                        }
                    )
                }
            }
            val result = GitHubOperationTool("github_ci", backend, "scope", tool.name).execute(source.callId, input)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
            val receipt = requireNotNull(result.executionReceipt)
            val expected = JsonObject(input + ("page" to JsonPrimitive(1)))
            fun exchange(correction: JsonObject? = null, evidence: JsonObject = receipt): AgentToolExchange {
                val content = if (correction == null) {
                    result.content
                } else {
                    val body = (result.content as ToolResultContent.Json).value.jsonObject
                    val call = JsonObject(body.getValue("correction_call").jsonObject + ("arguments" to correction))
                    ToolResultContent.Json(JsonObject(body + ("correction_call" to call)))
                }
                return AgentToolExchange(listOf(source), listOf(result.copy(content = content, retainedContent = null, executionReceipt = evidence)))
            }
            fun next(vararg exchanges: AgentToolExchange) = GitHubReplayRecovery.nextRemoteRead(exchanges.toList(), listOf(tool))
            val recovered = requireNotNull(next(exchange())) { action }
            assertEquals(expected, recovered.arguments)
            assertNull(next(exchange(), AgentToolExchange(listOf(recovered), emptyList())))
            assertNull(next(exchange(JsonObject(expected + ("repo" to JsonPrimitive("other"))))))
            assertNull(next(exchange(evidence = JsonObject(receipt + ("mutation_requests" to JsonPrimitive(1))))))
            val foreign = JsonObject(native + ("action" to JsonPrimitive("rerun_workflow")))
            assertNull(next(exchange(evidence = JsonObject(receipt + ("resolved_arguments" to foreign)))))
            val stale = JsonObject(receipt.getValue("resource_context").jsonObject + ("run_attempt" to JsonPrimitive(3)))
            assertNull(next(exchange(evidence = JsonObject(receipt + ("resource_context" to stale)))))
        }
    }

    @Test fun selectedRepositoryRunPagination() = runBlocking {
        val observed = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                val page = requireNotNull(request.url.parameters["page"])
                observed += page
                assertEquals(head, request.url.parameters["head_sha"])
                assertEquals("1", request.url.parameters["per_page"])
                val body = """{"total_count":2,"workflow_runs":[{"id":$page,"head_sha":"$head"}]}"""
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
        )
        try {
            val backend = GitHubTool("", http, repositoryContext = GitHubRepositoryContext("Team", "Project", "main"), persistentState = false)
            val tool = backend.operations().single { it.definition.name == "github_ci" }
            val arguments = Json.parseToJsonElement("""{"action":"runs","page":2,"per_page":1,"head_sha":"$head"}""").jsonObject
            val call = ProviderEvent.ToolCall("page-2", tool.definition.name, arguments)
            val observedPage = tool.execute(call.callId, arguments)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", observedPage.errorCode)
            val next = requireNotNull(GitHubReplayRecovery.nextRemoteRead(listOf(AgentToolExchange(listOf(call), listOf(observedPage))), listOf(tool.definition)))
            assertEquals(JsonPrimitive(1), next.arguments["page"])
            val completed = tool.execute(next.callId, next.arguments)
            assertFalse(completed.toString(), completed.isError)
            assertEquals(JsonPrimitive(true), completed.executionReceipt?.get("pagination_progress")?.jsonObject?.get("complete"))
            assertEquals(listOf("2", "1"), observed)
        } finally {
            http.close()
        }
    }
}
