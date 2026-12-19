package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistCompositeBudgetTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val context = GitHubOperationTool.definition("github_context")
    private val directory = AgentToolDefinition("discover_available_tools", "Discover", json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
    private val sha = "a".repeat(40)
    private val branches = ProviderEvent.ToolCall("branches", context.name, json("""{"action":"branches","page":1,"per_page":10}"""))
    private val checks = ProviderEvent.ToolCall("checks-next", context.name, json("""{"action":"checks","commit_sha":"$sha","page":2,"per_page":10}"""))

    @Test fun theLastAcquisitionCallCannotBeSpentOnAnUnusableActionSchema() {
        val plan = GitHubChecklistSchedule.select(listOf(context, directory), listOf(directory), emptyMap(), listOf(branches), null, null, true, acquisitionCalls = 1)
        assertNull(plan.next)
        assertEquals(JsonPrimitive("SCHEMA_AND_OPERATION_BUDGET_REQUIRED"), plan.snapshot.getValue("candidates").jsonArray.single().jsonObject["admission"])
        assertEquals(JsonPrimitive(1), plan.snapshot["budget_deferred_candidates"])
        assertEquals(branches.arguments, plan.snapshot.getValue("candidates").jsonArray.single().jsonObject["arguments"])
    }

    @Test fun oneCallStillRunsAnAlreadyAdmittedOperationAndTwoFundDiscovery() {
        val visible = requireNotNull(GitHubActionSchema.project(context, "branches"))
        val ready = GitHubChecklistSchedule.select(listOf(context, directory), listOf(directory, visible), emptyMap(), listOf(branches), null, null, true, acquisitionCalls = 1)
        assertEquals(branches, ready.next)
        val cold = GitHubChecklistSchedule.select(listOf(context, directory), listOf(directory), emptyMap(), listOf(branches), null, null, true, acquisitionCalls = 2)
        assertEquals(directory.name, cold.next?.name)
        assertTrue(cold.next?.arguments?.get("names")?.jsonArray?.contains(JsonPrimitive(context.name)) == true)
    }

    @Test fun reservesAndRevokedAuthorityCannotBeBypassedByCompositePlanning() {
        val reserved = GitHubChecklistSchedule.select(listOf(context, directory), listOf(directory), emptyMap(), listOf(branches), null, null, false, acquisitionCalls = 2)
        assertNull(reserved.next)
        val revoked = GitHubChecklistSchedule.select(listOf(directory), listOf(context, directory), emptyMap(), listOf(branches), null, null, true, acquisitionCalls = 20)
        assertNull(revoked.next)
    }

    private fun issuer(expiry: Long) = json("""{"binding":"task","repository":"owner/repo","source_head_sha":"$sha","trusted":true,"success":true,"tool":"github_context","arguments":{"action":"checks","commit_sha":"$sha","page":1,"per_page":10},"result":{"has_more":true,"pagination_progress":{"continuation_expiry":$expiry},"continuation_call":{"tool":"github_context","arguments":${checks.arguments}}}}""")

    @Test fun expiringContinuationAcquiresItsHiddenExactSchemaBeforeUnrelatedReads() {
        val now = 100_000L
        val plan = GitHubChecklistSchedule.select(
            listOf(context, directory), listOf(directory, requireNotNull(GitHubActionSchema.project(context, "branches"))),
            mapOf("first" to issuer(now + 20_000)), listOf(branches, checks), branches, null, true, now, 2
        )
        assertEquals(JsonPrimitive("EXPIRING_PAGE_SCHEMA_ACQUISITION"), plan.snapshot["selection_reason"])
        assertEquals(json("""{"names":["github_context"],"action":"checks"}"""), plan.next?.arguments)
        assertEquals(JsonPrimitive(now + 20_000), plan.snapshot["next_page_expiry_ms"])
        assertEquals(JsonPrimitive(1), plan.snapshot["pending_hidden_count"])
        assertEquals(checks.arguments, plan.snapshot.getValue("candidates").jsonArray.last().jsonObject["arguments"])
    }

    @Test fun hiddenIssueContinuationKeepsItsOpaqueCursorAndQueryWhenTheTwoCallUnitFits() {
        val issue = GitHubOperationTool.definition("github_issue")
        val args = json("""{"action":"list","state":"open","page":2,"per_page":10,"after":"opaque_Issue-Cursor_AbC"}""")
        val next = ProviderEvent.ToolCall("issued-issue-page", issue.name, args)
        val receipt = json("""{"trusted":true,"success":true,"tool":"github_issue","arguments":{"action":"list","state":"open","page":1,"per_page":10},"result":{"has_more":true,"pagination_progress":{"continuation_expiry":120000},"continuation_call":{"tool":"github_issue","arguments":$args}}}""")
        val authorized = listOf(issue, directory)
        val receipts = mapOf("issued" to receipt)
        assertNull(GitHubChecklistSchedule.select(authorized, listOf(directory), receipts, listOf(next), null, null, true, 100000, 1).next)
        val acquisition = GitHubChecklistSchedule.select(authorized, listOf(directory), receipts, listOf(next), null, null, true, 100000, 2)
        assertEquals(json("""{"names":["github_issue"],"action":"list"}"""), acquisition.next?.arguments)
        val ready = GitHubChecklistSchedule.select(authorized, listOf(directory, requireNotNull(GitHubActionSchema.project(issue, "list"))), receipts, listOf(next), null, null, true, 100000, 1)
        assertEquals(args, ready.next?.arguments)
    }

    @Test fun anExpiringHiddenPageCannotSpendTheVerificationReserve() {
        val plan = GitHubChecklistSchedule.select(listOf(context, directory), listOf(directory), mapOf("first" to issuer(120_000)), listOf(checks), null, null, true, 100_000, 1)
        assertNull(plan.next)
        assertFalse(plan.snapshot["selection_reason"] == JsonPrimitive("EXPIRING_PAGE_SCHEMA_ACQUISITION"))
    }
}
