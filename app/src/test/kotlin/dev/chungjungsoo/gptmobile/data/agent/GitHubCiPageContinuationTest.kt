package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubCiPageContinuationTest {
    private val tool = GitHubOperationTool.definition("github_ci", "github_ci__selected")
    private val head = "a".repeat(40)
    private fun arguments(action: String) = buildJsonObject {
        put("action", action)
        put("owner", "fixture")
        put("repo", "project")
        put("run_id", 7)
        put("run_attempt", 2)
        put("expected_head_sha", head)
        if (action == "logs") put("job_id", 17)
    }

    private fun exchange(action: String, next: JsonObject): AgentToolExchange {
        val args = arguments(action)
        val call = ProviderEvent.ToolCall("native-page", tool.name, args)
        val data = buildJsonObject {
            put("run_id", 7)
            put("run_attempt", 2)
            put("head_sha", head)
            put("has_more", true)
            if (action == "logs") {
                put("job_id", 17)
                put("job_status", "completed")
                put("source_capture_complete", true)
                put("transport_complete", true)
                put("log_complete", true)
                put("source_sha256", "d".repeat(64))
                put("total_lines", 600)
            }
        }
        val recipe = buildJsonObject {
            put("tool", tool.name)
            put("arguments", next)
        }
        val source = buildJsonObject {
            put("schema", "github.operation.v1")
            put("data", data)
            put("continuation_call", recipe)
        }
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(source),
            false,
            executionReceipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("parent_result_successful", true)
                put("mutation_requests", 0)
                put("requires_reconciliation", false)
                put("saved_view_source_call_id", call.callId)
                put(
                    "resource_context",
                    buildJsonObject {
                        put("owner", "fixture")
                        put("repo", "project")
                    }
                )
            }
        )
        return AgentToolExchange(listOf(call), listOf(result))
    }

    @Test fun exactJobPageUsesNativeContinuationOnceWithinTheExistingAutomaticAllowance() {
        val next = JsonObject(arguments("jobs") + ("page" to JsonPrimitive(2)))
        val first = exchange("jobs", next)
        val state = GitHubReplayRecovery.State(first.calls, first.results)
        val planned = requireNotNull(GitHubReplayRecovery.nextRemoteRead(listOf(first), listOf(tool), state))
        assertEquals(next, planned.arguments)
        state.record(listOf(planned))
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(first), listOf(tool), state))
        val exhausted = GitHubReplayRecovery.State((1..32).map { ProviderEvent.ToolCall("remote-result-consume-$it", tool.name, buildJsonObject { put("page", it) }) })
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(first), listOf(tool), exhausted))
    }

    @Test fun completedLogPaginationRequiresTheExactContentDigestAndKeepsExplicitLivePolicy() {
        val next = JsonObject(arguments("logs") + mapOf("start_line" to JsonPrimitive(201), "start_offset" to JsonPrimitive(0), "expected_source_sha256" to JsonPrimitive("d".repeat(64))))
        val first = exchange("logs", next)
        assertEquals(next, GitHubReplayRecovery.nextRemoteRead(listOf(first), listOf(tool))?.arguments)
        for (change in listOf(
            "run_attempt" to JsonPrimitive(3),
            "job_id" to JsonPrimitive(18),
            "repo" to JsonPrimitive("other"),
            "expected_source_sha256" to JsonPrimitive("e".repeat(64)),
            "start_line" to JsonPrimitive(1),
            "verify_live" to JsonPrimitive(false)
        )) {
            val invalid = exchange("logs", JsonObject(next + change))
            assertNull(change.first, GitHubReplayRecovery.nextRemoteRead(listOf(invalid), listOf(tool)))
        }
        val liveArgs = JsonObject(first.calls.single().arguments + ("verify_live" to JsonPrimitive(true)))
        val liveNext = JsonObject(next + ("verify_live" to JsonPrimitive(true)))
        val live = exchange("logs", liveNext).copy(calls = listOf(first.calls.single().copy(arguments = liveArgs)))
        assertEquals(JsonPrimitive(true), GitHubReplayRecovery.nextRemoteRead(listOf(live), listOf(tool))?.arguments?.get("verify_live"))
    }

    @Test fun missingNativeProofFailedCallsAndSpentBudgetsCannotScheduleMorePages() {
        val first = exchange("jobs", JsonObject(arguments("jobs") + ("page" to JsonPrimitive(2))))
        val result = first.results.single()
        for (invalid in listOf(
            result.copy(isError = true),
            result.copy(executionReceipt = null),
            result.copy(sharedResult = true),
            result.copy(toolCallBudgetExhausted = true),
            result.copy(outputBudgetExhausted = true),
            result.copy(combinedWorkBudgetExhausted = true),
            result.copy(executionReceipt = JsonObject(requireNotNull(result.executionReceipt) + ("requires_reconciliation" to JsonPrimitive(true))))
        )) {
            assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(first.copy(results = listOf(invalid))), listOf(tool)))
        }
        assertNull(GitHubReplayRecovery.nextRemoteRead(listOf(first), emptyList()))
    }
}
