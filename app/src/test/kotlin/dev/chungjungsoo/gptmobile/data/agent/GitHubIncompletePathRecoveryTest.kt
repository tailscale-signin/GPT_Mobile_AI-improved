package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubIncompletePathRecoveryTest {
    private val commit = "a".repeat(40)
    private val base = "b".repeat(40)
    private val tool = GitHubOperationTool.definition("github_read", "github_read__selected")
    private fun json(body: String) = Json.parseToJsonElement(body).jsonObject

    private fun exchange(call: ProviderEvent.ToolCall, nativeAction: String, data: JsonObject, frontier: JsonObject? = null): AgentToolExchange {
        val receipt = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("saved_view_source_call_id", call.callId)
            put("saved_view_source_sha256", GitHubEvidenceBook.digest(data.toString()))
            put("parent_result_successful", true)
            put("mutation_requests", 0)
            put("requires_reconciliation", false)
            put("resolved_arguments", JsonObject(call.arguments + ("action" to JsonPrimitive(nativeAction))))
            put("resource_context", JsonObject(call.arguments + ("repo" to JsonPrimitive("repo"))))
            frontier?.let { put("search_frontier", it) }
        }
        val page = buildJsonObject {
            put("schema", "github.operation.v1")
            put("data", data)
        }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(page), false, executionReceipt = receipt)))
    }

    private fun inventory(
        paths: String = """{"filename":"app/Target.kt","status":"modified"}""",
        head: String = commit,
        owner: String = "owner",
        connection: String = "selected"
    ): AgentToolExchange {
        val args = json("""{"owner":"$owner","repo":"Repo","action":"context","pull_number":42,"expected_head_sha":"$head","expected_base_sha":"$base","review_inventory":true}""")
        val data = json("""{"pull_number":42,"head_sha":"$head","base_sha":"$base","incident_sample":[$paths]}""")
        return exchange(ProviderEvent.ToolCall("pr", "github_pr_inspect__$connection", args), "pr_context", data)
    }

    private fun search(complete: Boolean = false, prefix: String = "app/"): AgentToolExchange {
        val args = json("""{"action":"search_code","owner":"owner","repo":"Repo","commit_sha":"$commit","query":"Target","mode":"paths","path_prefix":"$prefix","file_extension":"kt"}""")
        val data = json("""{"commit_sha":"$commit","search_id":"${"d".repeat(64)}","interval_start":0,"interval_end":33,"total_candidate_files":33,"returned":0,"has_more":false,"tree_complete":$complete,"complete":$complete}""")
        val call = ProviderEvent.ToolCall("search", "github_search__selected", args)
        return exchange(call, "search_repository", data, requireNotNull(GitHubSearchFrontier.capture(call.name, args, data, emptyList())))
    }

    @Test fun partialPathMissUsesAnObservedPinnedPathOnceWithoutClaimingCoverage() {
        val exchanges = listOf(inventory(), search())
        val read = requireNotNull(GitHubReplayRecovery.nextRemoteRead(exchanges, listOf(tool)))
        assertEquals(tool.name, read.name)
        assertEquals(json("""{"owner":"owner","repo":"Repo","commit_sha":"$commit","ranges":[{"path":"app/Target.kt","start_line":1,"max_lines":160}]}"""), read.arguments)
        assertNull(GitHubReplayRecovery.nextRemoteRead(exchanges, listOf(tool), GitHubReplayRecovery.State(listOf(read))))
        assertNull(GitHubReplayRecovery.nextRemoteRead(exchanges, listOf(tool.copy(modelVisible = false))))
        assertNull(GitHubReplayRecovery.nextRemoteRead(exchanges, listOf(tool.copy(githubSelectedRepository = "owner/other"))))
        assertNull(GitHubReplayRecovery.nextRemoteRead(exchanges, listOf(tool), allowPageRecovery = false))
    }

    @Test fun mismatchesAmbiguityAndUnverifiedRowsNeverTriggerARead() {
        val valid = inventory()
        val altered = valid.results.single().copy(content = inventory("""{"filename":"app/fake/Target.kt","status":"modified"}""").results.single().content)
        for (previous in listOf(
            valid.copy(results = listOf(altered)),
            inventory(head = "c".repeat(40)),
            inventory(owner = "elsewhere"),
            inventory(connection = "other"),
            inventory("""{"filename":"app/Target.kt","status":"removed"}"""),
            inventory("""{"filename":"app/../Target.kt","status":"modified"}"""),
            inventory("""{"filename":"app/Target.kt","status":"added"},{"filename":"app/other/Target.kt","status":"modified"}""")
        )) {
            assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(previous, search()), listOf(tool)))
        }
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(valid, search(complete = true)), listOf(tool)))
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(valid, search(prefix = "src/")), listOf(tool)))
    }
}
