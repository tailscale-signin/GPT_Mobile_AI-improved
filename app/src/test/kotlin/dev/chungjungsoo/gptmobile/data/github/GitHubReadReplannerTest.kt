package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadReplannerTest {
    private val tools = listOf("github_context", "github_release", "github_pr_inspect").map { GitHubOperationTool.definition(it) }
    private val task = GitHubIntegrationExecutionMode.AI_ASSISTED.prompt("Test all GitHub tools read-only")
    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private val records = listOf("changes", "commit_search").associateWith {
        json("""{"trusted":true,"success":false,"tool":"github_context","arguments":{"action":"$it","query":"secret query"}}""")
    }
    private val calls = listOf("repository", "tags", "list").mapIndexed { i, action ->
        ProviderEvent.ToolCall("read-$i", tools[i].name, json("""{"action":"$action"}"""))
    }
    private val plan = GitHubChecklistSchedule.select(tools, tools, records, calls, null, null, true)
    private fun options(request: String = task, candidate: GitHubChecklistSchedule.Plan = plan, receipts: Map<String, JsonObject> = records, remaining: Int = 10) =
        GitHubReadReplanner.options(request, candidate, receipts, tools, remaining, 1)

    @Test fun optionalRankingCannotSpendTheSelectedAnalysisAllowance() {
        fun allows(limit: Int, committed: Long?, finalOutput: Int = 768) = GitHubReadReplanner.canFundRanking(limit, committed, 256, 128, 4096, finalOutput)
        val minimum = 256 + 128 + 4096 + 768 + 2 * 1536
        assertTrue(allows(minimum + 5, 5L))
        assertFalse(allows(minimum + 5, 6L))
        assertFalse(allows(minimum, null))
        assertFalse(allows(minimum, Long.MAX_VALUE))
        assertFalse(allows(Int.MAX_VALUE, null, 255))
        assertTrue(allows(Int.MAX_VALUE, null))
    }

    @Test fun rankingCanChooseOnlyAnExistingReadAndCannotInjectSelectors() {
        val choices = requireNotNull(options())
        assertFalse(choices.prompt.contains("secret"))
        assertTrue(choices.prompt.contains("github_release/tags"))
        for (bad in listOf("0", "9", "2.0", "1\n2", "1 delete", """{"action":"merge"}""")) {
            assertSame(plan, choices.apply(plan, bad))
        }
        val result = choices.apply(plan, "2")
        val call = requireNotNull(result.next)
        assertTrue(calls.any { it.name == call.name && it.arguments == call.arguments })
        assertEquals(JsonPrimitive("AI_RANKED_AUTHORIZED_READ"), result.snapshot["selection_reason"])
        assertEquals(call.arguments, result.snapshot.getValue("next_call").jsonObject["arguments"])
    }

    @Test fun noProviderRankingForUnselectedModeStaleLedgerReservedCallsOrUrgentPages() {
        assertNull(options("Test all GitHub tools"))
        assertNull(options(GitHubIntegrationExecutionMode.APPLICATION_CHECKS.prompt(task)))
        assertNull(options(remaining = 1))
        assertNull(options(receipts = records - "changes"))
        assertNull(options(candidate = plan.copy(snapshot = JsonObject(plan.snapshot + ("selection_reason" to JsonPrimitive("EXPIRING_PENDING_PAGE"))))))
        assertNull(GitHubReadReplanner.options(task, plan, records, tools.take(1), 10, 1))
    }

    @Test fun schedulingStopDoesNotInventAnApiFailureOrImplyPermissionToReplay() {
        val report = json("""{"task_outcome":"PARTIAL","original_failure":{"code":"GITHUB_TASK_INCOMPLETE","failed_stage":"execution_boundary","stop_reason":"NO_PROGRESS","dispatched":false,"recovery_action":"INSPECT_EXECUTION_FAILURE"},"test_checklist":{"stage_budget":{"remaining_calls":190},"pending_pages":[{},{}]}}""")
        val text = GitHubEffectiveRecovery.publicationText("Partial\n**Next action** · inspect failure", report, emptyMap())
        assertTrue(text, "190 calls left" in text && "2 continuation requests" in text)
        assertFalse(text.contains("Inspect the recorded failure"))
        assertFalse(GitHubEffectiveRecovery.resolve(report).continueWork)
        val uncertain = JsonObject(report + ("requires_reconciliation" to JsonPrimitive(true)))
        assertEquals("Reconcile", GitHubEffectiveRecovery.publicationText("Reconcile", uncertain, emptyMap()))
    }
}
