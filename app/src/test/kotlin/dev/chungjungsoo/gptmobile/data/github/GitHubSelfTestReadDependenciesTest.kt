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

    @Test fun restoredMixedInventoriesRetargetCiWithoutReadingSkippedWorkspaceJobs() {
        val sha = "c".repeat(40)
        val ci = GitHubOperationTool.definition("github_ci").copy(name = "github_ci__selected")
        val releases = GitHubOperationTool.definition("github_release").copy(name = "github_release__selected")
        val watch = GitHubOperationTool.definition("github_watch_checks").copy(name = "github_watch_checks__selected")
        val tools = listOf(ci, releases, watch, inspect, full, issues)
        val run = """{"id":10,"run_attempt":1,"head_sha":"$sha","status":"completed","conclusion":"skipped"}"""
        val history = listOf(
            selected,
            receipt(issues.name, """{"action":"list"}""", """{"items":[{"number":7,"state":"closed"}]}"""),
            receipt(issues.name, """{"action":"milestones"}""", """{"items":[]}"""),
            receipt(inspect.name, """{"action":"list"}""", """{"pull_requests":[{"number":8,"state":"open","head":{"sha":"$oldHead"}}]}"""),
            receipt(inspect.name, """{"action":"headers","pull_number":8,"expected_head_sha":"$oldHead"}""", """{"number":8,"head_sha":"$oldHead"}"""),
            receipt(inspect.name, """{"action":"context","pull_number":8,"expected_head_sha":"$oldHead"}""", """{"number":8,"head_sha":"$oldHead"}"""),
            receipt(releases.name, """{"action":"tags"}""", """{"items":[{"name":"v1"}]}"""),
            receipt(releases.name, """{"action":"list"}""", """{"items":[{"id":9,"tag_name":"v1"}]}"""),
            receipt(ci.name, """{"action":"runs","commit_sha":"$sha"}""", """{"workflow_runs":[$run]}"""),
            receipt(ci.name, """{"action":"run","run_id":10,"expected_head_sha":"$sha"}""", run),
            receipt(ci.name, """{"action":"status","run_id":10,"expected_head_sha":"$sha"}""", run),
            receipt(ci.name, """{"action":"definitions","commit_sha":"$sha"}""", """{"items":[]}"""),
            receipt(ci.name, """{"action":"artifacts","run_id":10,"expected_head_sha":"$sha"}""", """{"artifacts":[]}"""),
            receipt(ci.name, """{"action":"failure","expected_head_sha":"$sha"}""", """{"no_failed_run":true}"""),
            receipt(ci.name, """{"action":"jobs","run_id":10,"run_attempt":1,"expected_head_sha":"$sha"}""", """{"jobs":[{"run_id":10,"run_attempt":1,"id":11,"head_sha":"$sha","status":"completed","conclusion":"skipped","steps":[]}]}""")
        )
        val calls = GitHubSelfTestReads.available(tools, history)
        val expected = mapOf(
            "github_issue" to setOf("headers", "context", "comments", "history", "dependencies", "dependents"),
            "github_pr" to setOf("comments", "reviews", "threads", "agent_merge_status", "copilot_tasks"),
            "github_release" to setOf("status", "tag", "detail"),
            "github_ci" to setOf("runs", "failure"),
            "github_watch_checks" to setOf("default")
        )
        assertEquals(
            expected,
            calls.groupBy { it.name.githubOperationFamily() }.mapValues { (_, group) ->
                group.map { (it.arguments["action"] as? JsonPrimitive)?.content ?: "default" }.toSet()
            }
        )
        val watchArgs = calls.single { it.name == watch.name }.arguments
        assertEquals(JsonPrimitive(oldHead), watchArgs["commit_sha"])
        assertEquals(JsonPrimitive(true), watchArgs["all_checks"])
        val ciCalls = calls.filter { it.name == ci.name }
        assertTrue(ciCalls.all { (it.arguments["commit_sha"] ?: it.arguments["expected_head_sha"]) == JsonPrimitive(oldHead) })
        assertTrue(calls.filter { it.name == issues.name }.all { it.arguments["issue_number"] == JsonPrimitive(7) })
        assertTrue(calls.none { it.arguments["action"] == JsonPrimitive("logs") })
    }

    @Test fun newestOpenPullSuppliesBothRevisionsAndNeverComparesAgainstItself() {
        val older = receipt(inspect.name, """{"action":"list","page":2}""", """{"items":[{"number":5,"state":"open","head_sha":"$freshHead"}]}""")
        val selection = requireNotNull(GitHubSelfTestPullReads.select(listOf(selected, listed, older)))
        assertEquals(JsonPrimitive(2651), selection.row["number"])
        val head = JsonPrimitive(oldHead)
        assertEquals(head, GitHubSelfTestPullReads.activeHead(selection, listOf(selected, listed, older)))
        assertEquals(null, GitHubSelfTestPullReads.comparisonBase(JsonObject(mapOf("base_sha" to head)), head))
        assertEquals(JsonPrimitive(freshHead), GitHubSelfTestPullReads.comparisonBase(json("""{"base":{"sha":"$freshHead"}}"""), head))
    }

    @Test fun retainedInventoriesSkipUnusableRowsAndPreferOpenIssuesAcrossPages() {
        val releases = GitHubOperationTool.definition("github_release").copy(name = "github_release__selected")
        val active = receipt(issues.name, """{"action":"list"}""", """{"items":[{"number":-1},{"number":4071,"state":"open"}]}""")
        val historical = receipt(issues.name, """{"action":"list","page":2}""", """{"items":[{"number":74,"state":"closed"}]}""")
        val release = receipt(releases.name, """{"action":"list"}""", """{"items":[{"id":-1},{"id":42,"tag_name":"v2"}]}""")
        val tags = receipt(releases.name, """{"action":"tags"}""", """{"items":[{"name":null},{"name":"v2"}]}""")
        val history = listOf(selected, active, historical, release, tags)
        val calls = GitHubSelfTestReads.available(listOf(issues, releases), history)
        assertEquals(JsonPrimitive(4071), calls.single { it.arguments["action"] == JsonPrimitive("headers") }.arguments["issue_number"])
        assertEquals(JsonPrimitive(42), calls.single { it.arguments["action"] == JsonPrimitive("detail") }.arguments["release_id"])
        assertEquals(JsonPrimitive("v2"), calls.single { it.arguments["action"] == JsonPrimitive("tag") }.arguments["tag_name"])
        val foreign = GitHubSelfTestReads.available(listOf(releases.copy(name = "github_release__other")), history)
        assertFalse(foreign.any { "release_id" in it.arguments || "tag_name" in it.arguments })
    }

    @Test fun opaqueTaskSelectorNeedsUsableIdentityOnTheSameConnection() {
        val tasks = receipt(full.name, """{"action":"copilot_tasks"}""", """{"tasks":[{"id":null},{"request_id":"bad id"},{"task_id":"observed_42"}]}""")
        fun status(record: JsonObject) = GitHubSelfTestReads.available(listOf(full), listOf(selected, record)).filter { it.arguments["action"] == JsonPrimitive("copilot_task_status") }
        val call = status(tasks).single()
        assertEquals(JsonPrimitive("observed_42"), call.arguments["task_id"])
        assertTrue(GitHubSelfTestReads.valid(requireNotNull(GitHubActionSchema.project(full, "copilot_task_status")), call.arguments))
        assertTrue(status(JsonObject(tasks + ("tool" to JsonPrimitive("github_pr__other")))).isEmpty())
        val gateway = "cp_" + "a".repeat(32)
        for ((schema, key, id) in listOf(
            Triple("github.copilot-task.v1", "task_id", "native"),
            Triple("github.copilot-tasks.v1", "gateway_job_id", gateway)
        )) {
            val source = json("""{"schema":"$schema","tasks":[{"name":"private-title","id":"native","gateway_job_id":"$gateway"}]}""")
            val capture = requireNotNull(GitHubInventoryObservation.capture(source))
            assertFalse(capture.toString().contains("private-title"))
            val restored = JsonObject(tasks + mapOf("result" to json("""{"observationTruncated":true}"""), "inventory_observation" to capture))
            assertEquals(JsonPrimitive(id), status(restored).single().arguments[key])
        }
    }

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
