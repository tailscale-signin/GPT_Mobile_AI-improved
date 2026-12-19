package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadPrerequisiteProgressTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun issue(id: Int, pull: Boolean = false): Pair<ProviderEvent.ToolCall, AgentToolResult> {
        val call = ProviderEvent.ToolCall("issue-$id", "github_issue", json("""{"action":"list","owner":"o","repo":"r"}"""))
        val body = json("""{"issues":[{"number":$id${if (pull) ",\"pull_request\":true" else ""}}]}""")
        val receipt = json("""{"schema":"github.dispatch.v1","phase":"OBSERVED","parent_result_successful":true,"read_response_observations":1,"mutation_requests":0,"resource_context":{"owner":"o","repo":"r"}}""")
        return call to AgentToolResult(call.callId, ToolResultContent.Json(body), false, executionReceipt = receipt)
    }

    @Test fun newTypedIdsCountOnceAndSurviveReceiptReplay() {
        val tracker = GitHubReadPrerequisiteProgress("Test all GitHub tools")
        for (number in 1..4) issue(number).let { assertTrue(tracker.advances(it.first, it.second)) }
        for (number in 1..4) issue(number).let { assertFalse(tracker.advances(it.first, it.second)) }
        issue(5, pull = true).let { assertFalse(tracker.advances(it.first, it.second)) }
        issue(5).let { assertTrue(tracker.advances(it.first, it.second)) }
    }

    @Test fun scopedCiRunsRecognizeTheHeadShaContractAndCountOnlyExactNewRunIds() {
        val head = "a".repeat(40)
        val other = "b".repeat(40)
        val tracker = GitHubReadPrerequisiteProgress("Test all GitHub tools")
        val call = ProviderEvent.ToolCall("runs", "github_ci", json("""{"action":"runs","owner":"o","repo":"r","head_sha":"$head"}"""))
        val receipt = json("""{"schema":"github.dispatch.v1","phase":"OBSERVED","parent_result_successful":true,"read_response_observations":1,"mutation_requests":0,"resource_context":{"owner":"o","repo":"r"}}""")
        fun result(body: String) = AgentToolResult(call.callId, ToolResultContent.Json(json(body)), false, executionReceipt = receipt)
        val foreign = result("""{"workflow_runs":[{"id":2,"head_sha":"$other","status":"completed","conclusion":"success"}]}""")
        val pinned = result("""{"workflow_runs":[{"id":1,"head_sha":"$head","status":"completed","conclusion":"success"}]}""")
        assertFalse(tracker.advances(call, foreign))
        assertTrue(tracker.advances(call, pinned))
        assertFalse(tracker.advances(call, pinned))
        val conflict = result("""{"commit_sha":"$other","workflow_runs":[{"id":3,"head_sha":"$head"}]}""")
        assertFalse(tracker.advances(call, conflict))
        val unpinned = call.copy(arguments = JsonObject(call.arguments - "head_sha"))
        assertFalse(tracker.advances(unpinned, pinned))
    }

    @Test fun failuresForeignScopeAndSavedOnlyResponsesDoNotResolveInputs() {
        val (call, result) = issue(1)
        val receipt = requireNotNull(result.executionReceipt)
        for (invalid in listOf(
            result.copy(isError = true),
            result.copy(sharedResult = true),
            result.copy(dispatched = false),
            result.copy(executionReceipt = JsonObject(receipt + ("mutation_requests" to JsonPrimitive(1)))),
            result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to json("""{"owner":"o","repo":"other"}"""))))
        )) {
            assertFalse(GitHubReadPrerequisiteProgress("Test all GitHub tools").advances(call, invalid))
        }
        assertFalse(GitHubReadPrerequisiteProgress("Review this branch").advances(call, result))
    }
}
