package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSelfTestReadDependenciesTest {
    private val oldHead = "a".repeat(40)
    private val freshHead = "b".repeat(40)
    private val selected = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"github_context_inspect__selected","arguments":{"action":"status"},"result":{"commit_sha":"${"c".repeat(40)}","branch":"main"}}""")
    private val inspect = GitHubOperationTool.definition("github_pr_inspect").copy(name = "github_pr_inspect__selected")
    private val full = GitHubOperationTool.definition("github_pr").copy(name = "github_pr__selected")
    private val issues = GitHubOperationTool.definition("github_issue").copy(name = "github_issue__selected")
    private val listed = receipt(inspect.name, """{"action":"list"}""", """{"pull_requests":[{"number":2651,"state":"open","head":{"sha":"$oldHead"}}]}""")

    @Test fun inspectedPullCanAcquireEveryReadOnTheSameConnectionsFullFacade() {
        val observations = listOf(selected, listed)
        val calls = GitHubSelfTestReads.available(listOf(inspect, full), observations)
        for (action in listOf("comments", "reviews", "threads")) {
            val call = calls.single { it.arguments["action"] == JsonPrimitive(action) }
            assertEquals(full.name, call.name)
            assertEquals(JsonPrimitive(2651), call.arguments["pull_number"])
            assertEquals(JsonPrimitive(oldHead), call.arguments["expected_head_sha"])
            val projected = requireNotNull(GitHubActionSchema.project(full, action))
            assertTrue(GitHubSelfTestReads.valid(projected, call.arguments))
            assertEquals(call.arguments, GitHubSelfTestReads.available(listOf(projected), observations).single { it.arguments["action"] == JsonPrimitive(action) }.arguments)
        }
        val foreign = full.copy(name = "github_pr__other")
        assertFalse(GitHubSelfTestReads.available(listOf(inspect, foreign), observations).any { it.arguments["action"] in listOf("comments", "reviews", "threads").map(::JsonPrimitive) })
        assertFalse(GitHubSelfTestReads.available(listOf(inspect, full.copy(modelVisible = false)), observations).any { it.arguments["action"] == JsonPrimitive("reviews") })
    }

    @Test fun sameConnectionHeaderCanAdvanceAnInspectedPullWithoutAcceptingForeignEvidence() {
        val headers = receipt(full.name, """{"action":"headers","pull_number":2651}""", """{"pull_request":{"number":2651,"head":{"sha":"$freshHead"}}}""")
        val selection = requireNotNull(GitHubSelfTestPullReads.select(listOf(selected, listed, headers)))
        assertEquals(JsonPrimitive(freshHead), (selection.row["head"] as JsonObject)["sha"])
        for (changed in listOf(
            JsonObject(headers + ("tool" to JsonPrimitive("github_pr__other"))),
            JsonObject(headers + ("binding" to JsonPrimitive("another-task"))),
            JsonObject(headers + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(headers + ("trusted" to JsonPrimitive(false)))
        )) {
            val original = requireNotNull(GitHubSelfTestPullReads.select(listOf(selected, listed, changed)))
            assertEquals(JsonPrimitive(oldHead), (original.row["head"] as JsonObject)["sha"])
        }
    }

    @Test fun fullFacadeFailureUsesTheInspectedFreshHeadOnceWithoutChangingInvocationIdentity() {
        val failed = JsonObject(
            receipt(full.name, """{"action":"comments","pull_number":2651,"expected_head_sha":"$oldHead","verify_live":true}""", "{}") +
                mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GITHUB_PR_HEAD_CHANGED"), "call_id" to JsonPrimitive("failed-comments"))
        )
        val headers = receipt(inspect.name, """{"action":"headers","pull_number":2651}""", """{"number":2651,"head":{"sha":"$freshHead"}}""")
        val observations = listOf(selected, listed, failed, headers)
        val retry = GitHubSelfTestReads.available(listOf(inspect, full), observations).single { it.callId.startsWith("pr-head-retry-") }
        assertEquals(full.name, retry.name)
        assertEquals(JsonPrimitive(freshHead), retry.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive("comments"), retry.arguments["action"])
        assertTrue(GitHubSelfTestReads.valid(requireNotNull(GitHubActionSchema.project(full, "comments")), retry.arguments))
        val retried = JsonObject(failed + mapOf("call_id" to JsonPrimitive(retry.callId), "arguments" to retry.arguments))
        assertFalse(GitHubSelfTestReads.available(listOf(inspect, full), observations + retried).any { it.callId.startsWith("pr-head-retry-") })
        assertFalse(GitHubSelfTestReads.available(listOf(inspect, full.copy(name = "github_pr__other")), observations).any { it.callId.startsWith("pr-head-retry-") })
    }

    @Test fun milestoneInventoryNeedsNoIssueAndDetailUsesOnlyItsOwnObservedNumber() {
        fun reads(receipts: List<JsonObject>) = GitHubSelfTestReads.available(listOf(issues), listOf(selected) + receipts, "Test all github tools\n[github-integration-pagination:BOUNDED_CONFORMANCE]")
        val inventory = reads(emptyList()).single { it.arguments["action"] == JsonPrimitive("milestones") }
        assertEquals(json("""{"action":"milestones","state":"all","per_page":10,"verify_live":true}"""), inventory.arguments)
        assertFalse("issue_number" in inventory.arguments)
        assertFalse(reads(emptyList()).any { it.arguments["action"] == JsonPrimitive("milestone") })
        val observed = receipt(issues.name, """{"action":"milestones"}""", """{"items":[{"id":800,"number":17,"title":"Next"}]}""")
        val detail = reads(listOf(observed)).single { it.arguments["action"] == JsonPrimitive("milestone") }
        assertEquals(JsonPrimitive(17), detail.arguments["milestone_number"])
        assertTrue(GitHubSelfTestReads.valid(requireNotNull(GitHubActionSchema.project(issues, "milestone")), detail.arguments))
        val issueInventory = receipt(issues.name, """{"action":"list"}""", """{"items":[{"id":800,"number":17}]}""")
        assertFalse(reads(listOf(issueInventory)).any { it.arguments["action"] == JsonPrimitive("milestone") })
        for (invalid in listOf(
            JsonObject(observed + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(observed + ("tool" to JsonPrimitive("github_issue__other"))),
            JsonObject(observed + ("trusted" to JsonPrimitive(false))),
            JsonObject(observed + ("result" to json("""{"items":[{"number":-1}]}"""))),
            JsonObject(observed + ("result" to json("""{"items":[{"number":"17"}]}""")))
        )) {
            assertFalse(reads(listOf(invalid)).any { it.arguments["action"] == JsonPrimitive("milestone") })
        }
        assertFalse(reads(listOf(observed, completed(detail))).any { it.arguments["action"] == JsonPrimitive("milestone") })
    }

    @Test fun issueDependenciesUseAnObservedIssueAndCannotSubstituteAPullRequest() {
        fun relationships(receipts: List<JsonObject>) = GitHubSelfTestReads.available(listOf(issues), listOf(selected) + receipts)
            .filter { it.arguments["action"] in listOf("dependencies", "dependents").map(::JsonPrimitive) }
        val observed = receipt(issues.name, """{"action":"list"}""", """{"items":[{"number":7,"pull_request":{}},{"number":8}]}""")
        val reads = relationships(listOf(observed))
        assertEquals(2, reads.size)
        reads.forEach { call ->
            assertEquals(JsonPrimitive(8), call.arguments["issue_number"])
            assertTrue(GitHubSelfTestReads.valid(requireNotNull(GitHubActionSchema.project(issues, (call.arguments["action"] as JsonPrimitive).content)), call.arguments))
        }
        assertTrue(relationships(listOf(listed)).isEmpty())
        assertTrue(relationships(listOf(JsonObject(observed + ("result" to json("""{"items":[{"number":7,"pull_request":{}}]}"""))))).isEmpty())
        assertTrue(relationships(listOf(observed) + reads.map(::completed)).isEmpty())
    }

    @Test fun missingMilestoneSelectorHasItsOwnPrerequisite() {
        val row = GitHubTestChecklist.rows(mapOf("source" to selected), listOf(issues), "Test all github tools")
            .filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_issue:milestone") }
        assertEquals(JsonPrimitive("MILESTONE_ID_REQUIRED"), row["blocker_code"])
        assertNotNull(row["blocker"])
    }

    private fun receipt(tool: String, arguments: String, result: String) = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"$tool","arguments":$arguments,"result":$result}""")
    private fun completed(call: ProviderEvent.ToolCall) = receipt(call.name, call.arguments.toString(), "{}")
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
}
