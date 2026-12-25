package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLatestPullTaskPersistenceTest {
    private val request = "Review the latest PR branch and implement the intelligence fix"
    private val main = "a".repeat(40)
    private val head = "b".repeat(40)
    private val newer = "c".repeat(40)
    private val durable = mutableMapOf<String, JsonObject>()
    private val tools = listOf("github_context", "github_pr").map { GitHubOperationTool.definition(it).copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main") }
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun book() = GitHubEvidenceBook(
        "accepted-task", "owner/repo", "main", tools.map { it.name }.toSet(),
        load = { durable[it] }, save = { key, value -> durable[key] = value },
        retainedIds = { durable.keys.filter { it.startsWith("ev_") } },
        now = { 1000 }, runtimeIdentity = { JsonObject(emptyMap()) }
    )

    private suspend fun observe(book: GitHubEvidenceBook, id: String, tool: String, arguments: JsonObject, result: JsonObject) {
        book.observe(ProviderEvent.ToolCall(id, tool, arguments), AgentToolResult(id, ToolResultContent.Json(result), false))
    }

    private suspend fun metadata(book: GitHubEvidenceBook, id: String, sha: String) = observe(
        book,
        id,
        "github_pr",
        json("""{"action":"context","pull_number":12,"include_files":false,"include_checks":false,"verify_live":true}"""),
        json("""{"pull_request":{"number":12,"head":{"ref":"feature/repair","sha":"$sha","repo":{"full_name":"owner/repo"}},"base":{"ref":"main","sha":"$main","repo":{"full_name":"owner/repo"}}}}""")
    )

    @Test fun acceptedHeadAndPromptRehydrateThePrWithoutRewritingTheOriginalTaskContract() = runBlocking {
        val initial = book()
        initial.retainTaskContract(request, 2, tools, 48, acceptedHeadSha = main)
        val accepted = requireNotNull(durable["task_contract"])
        observe(initial, "old-main", "github_context", json("""{"action":"status","ref":"main"}"""), json("""{"commit_sha":"$main","branch":"main"}"""))
        assertNull(initial.acceptedHeadSha(main))
        observe(initial, "latest-pr", "github_pr", json("""{"action":"list","state":"open","per_page":100,"page":1,"verify_live":true}"""), json("""{"items":[{"number":12,"state":"open"}],"total_count":1,"has_more":false,"complete":true}"""))
        metadata(initial, "pr-head", head)
        assertEquals(head, initial.acceptedHeadSha(main))
        val prompt = requireNotNull(initial.acceptedPromptContract())
        assertEquals(JsonPrimitive(main), prompt["accepted_head_sha"])
        assertEquals(JsonPrimitive(head), prompt["task_source_binding"]?.jsonObject?.get("head_sha"))
        assertEquals(accepted, durable["task_contract"])
        val restored = book()
        restored.restore()
        assertEquals(head, restored.acceptedHeadSha(main))
        assertEquals(prompt, restored.acceptedPromptContract())
        metadata(restored, "new-pr-head", newer)
        assertEquals(newer, restored.acceptedHeadSha(main))
        assertEquals(JsonPrimitive(12), restored.acceptedPromptContract()?.get("task_source_binding")?.jsonObject?.get("pull_number"))
        assertEquals(accepted, durable["task_contract"])
        assertTrue(restored.snapshot().first.values.any { it["call_id"] == JsonPrimitive("old-main") })
    }
}
