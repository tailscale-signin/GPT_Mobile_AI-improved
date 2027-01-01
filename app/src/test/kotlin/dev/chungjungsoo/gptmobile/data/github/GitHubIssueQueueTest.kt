package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueQueueTest {
    private val ids = (4315..4327).toList()
    private val cohort = buildJsonObject {
        put("repository", "owner/repo")
        put("binding", "original")
        put("groups", JsonArray(ids.map { id -> buildJsonObject { put("issue_number", id) } }))
    }

    private fun receipt(id: Int, report: String = """{"number":$id,"body":"description"}"""): JsonObject = buildJsonObject {
        put("repository", "owner/repo")
        put("binding", "original")
        put("tool", "github_issue__selected")
        put(
            "arguments",
            buildJsonObject {
                put("action", "context")
                put("issue_number", id)
            }
        )
        put("result", buildJsonObject { put("issue", Json.parseToJsonElement(report)) })
        put("success", true)
        put("trusted", true)
        put("verification_eligible", true)
    }

    private fun queue(vararg rows: JsonObject) = GitHubIssueQueue(cohort, emptyList(), rows.toList())

    @Test
    fun onlySavedBranchStatusInTheSelectedRepositoryAndConnectionCanFollowThePull() {
        fun obj(value: String) = Json.parseToJsonElement(value) as JsonObject
        val source = obj(
            """{"schema":"github.task-source-binding.v1","selector":"LATEST_OPEN_PR","repository":"owner/repo",
            "branch":"fix/selected","tool_connection":"selected","head_sha":"${"b".repeat(40)}","head_observation_receipt_id":"receipt"}"""
        )
        val args = obj("""{"action":"status","owner":"owner","repo":"repo","ref":"main","refresh":true,"verify_live":true}""")
        fun follow(input: JsonObject = args, binding: JsonObject = source, name: String = "github_context__selected") =
            GitHubIssueQueue.statusForTarget(name, input, obj("""{"accepted_branch":"main","repository":"owner/repo","task_source_binding":$binding}"""))
        assertEquals(JsonObject(args + ("ref" to JsonPrimitive("fix/selected"))), follow())
        assertEquals(follow(), follow(name = "github_context_inspect__selected"))
        for (name in listOf("github_context", "github_context__other", "github_write__selected")) assertEquals(null, follow(name = name))
        for ((key, value) in mapOf("ref" to "custom", "owner" to "other", "repo" to "other", "action" to "switch", "branch" to "main")) {
            assertEquals(null, follow(JsonObject(args + (key to JsonPrimitive(value)))))
        }
        for (key in listOf("head_sha", "repository", "head_observation_receipt_id", "branch", "selector")) {
            assertEquals(null, follow(binding = JsonObject(source - key)))
        }
        assertEquals(null, follow(binding = JsonObject(source + ("additional_read_sources" to JsonArray(emptyList())))))
    }

    @Test
    fun onlyVerifiedCompleteReportsSupplyInvestigationCodes() {
        val marker = "12345678-1234-1234-1234-123456789abc"
        val payload = """{"reportId":"$marker","source":"batch","batch":{"incidents":[{"errorCode":"INVALID_ARGUMENTS"},{"errorCode":"GITHUB_TASK_SOURCE_MISMATCH"}]}}"""
        val body = "### Approved app report\n\n    $payload\n\n<!-- gpt-mobile-report:$marker -->"
        val report = buildJsonObject {
            put("number", 4315)
            put("body", body)
        }
        val row = receipt(4315, report.toString())
        assertEquals(listOf("INVALID_ARGUMENTS", "GITHUB_TASK_SOURCE_MISMATCH"), queue(row).reportedCodes(4315))
        assertTrue(queue(row).reportedCodes(4316).isEmpty())
        assertTrue(queue(JsonObject(row + ("trusted" to JsonPrimitive(false)))).reportedCodes(4315).isEmpty())
        val incomplete = JsonObject(report + ("body_truncated" to JsonPrimitive(true)))
        assertTrue(queue(receipt(4315, incomplete.toString())).reportedCodes(4315).isEmpty())
    }

    @Test
    fun fullInventoryAndThreeIndependentWavesCoverThirteenOnce() {
        for (effort in IntelligenceEffort.entries.take(6)) {
            val width = GitHubIssueQueue.evaluateWidth(effort)
            val ledger = mutableListOf<JsonObject>()
            val order = mutableListOf<Int>()
            var rounds = 1
            while (order.size < ids.size) {
                val wave = GitHubIssueQueue(cohort, emptyList(), ledger).pending(width)
                assertTrue(wave.size in 1..width)
                order.addAll(wave)
                wave.reversed().forEach { ledger += receipt(it) }
                rounds++
            }
            assertEquals(ids, order)
            val resumed = GitHubIssueQueue(cohort, emptyList(), ledger)
            assertEquals(JsonPrimitive(13), resumed.progress(null)["complete_report_receipts"])
            assertTrue(resumed.pending(8).isEmpty())
            if (width >= 6) assertTrue(rounds <= 4)
        }
    }

    @Test
    fun acceptedEffortAndAvailableInputJointlyLimitReadWaves() {
        assertEquals(listOf(1, 2, 3, 4, 6, 8), IntelligenceEffort.entries.take(6).map { GitHubIssueQueue.evaluateWidth(it) })
        assertEquals(3, GitHubIssueQueue.evaluateWidth(null))
        for (effort in IntelligenceEffort.entries.take(6)) {
            assertEquals(1, GitHubIssueQueue.evaluateWidth(effort, 1024))
            assertEquals(minOf(2, GitHubIssueQueue.evaluateWidth(effort)), GitHubIssueQueue.evaluateWidth(effort, 4096))
        }
    }

    @Test
    fun intakeHoldsBackWorkSlotsAndNeverDrainsASmallRemainingAllowance() {
        val initial = queue()
        val started = queue(receipt(ids.first()))
        assertEquals(0, initial.intakeCapacity(1, 8))
        assertEquals(1, initial.intakeCapacity(2, 8))
        assertEquals(0, started.intakeCapacity(4, 8))
        assertEquals(1, started.intakeCapacity(5, 8))
        assertEquals(3, started.intakeCapacity(7, 8))
        assertEquals(0, started.intakeCapacity(20, 0))
        assertEquals(8, initial.intakeCapacity(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(0, initial.intakeCapacity(Int.MIN_VALUE, 1))
        for (allowance in 6..30) {
            var remaining = allowance
            val stored = mutableListOf<JsonObject>()
            while (true) {
                val queue = GitHubIssueQueue(cohort, emptyList(), stored)
                val wave = queue.pending(queue.intakeCapacity(remaining, 8))
                if (wave.isEmpty()) break
                remaining -= wave.size
                wave.forEach { stored += receipt(it) }
            }
            assertTrue(remaining >= 4)
            assertEquals(minOf(allowance - 4, ids.size), stored.size)
        }
    }

    @Test
    fun zeroOrNegativeBudgetAndPreviouslyQueuedCallsAreRespected() {
        assertTrue(queue().pending(-1).isEmpty())
        assertTrue(queue().pending(0).isEmpty())
        assertEquals(ids.drop(2).take(8), queue().pending(100, ids.take(2).toSet()))
    }

    @Test
    fun wrongBindingForeignRepositoryAndUntrustedResultsCannotSkipReads() {
        for ((key, value) in mapOf("binding" to JsonPrimitive("other"), "repository" to JsonPrimitive("org/new"), "trusted" to JsonPrimitive(false), "repository_role" to JsonPrimitive("READ_SOURCE"))) {
            assertEquals(ids.take(1), queue(JsonObject(receipt(4315) + (key to value))).pending(1))
        }
    }

    @Test
    fun missingTruncatedWrongIssueAndPullRequestNeverCountAsFullReports() {
        for (raw in listOf("""{"number":4315}""", """{"number":4315,"body":"partial","body_truncated":true}""", """{"number":5,"body":"text"}""", """{"number":4315,"body":"text","pull_request":{}}""")) {
            val queue = queue(receipt(4315, raw))
            assertEquals(JsonPrimitive(0), queue.progress(null)["complete_report_receipts"])
            assertEquals(listOf(4316), queue.pending(1))
        }
        assertEquals(JsonPrimitive(1), queue(receipt(4315, """{"number":4315,"body":null}""")).progress(null)["complete_report_receipts"])
    }

    @Test
    fun failedCallsLeaveAnExplicitRecoveryInsteadOfAnImmediateLoop() {
        for (field in listOf("success", "verification_eligible")) {
            val row = JsonObject(receipt(4315) + (field to JsonPrimitive(false)))
            val status = queue(row).progress(null)
            assertEquals(JsonPrimitive(4316), status["focus_issue"])
            assertEquals(JsonPrimitive("RECOVER_READ"), (status["next_by_issue"] as JsonObject)["4315"])
        }
    }

    @Test
    fun priorProgressSurvivesCompactionAndDoesNotExposeIssueTextOrSecrets() {
        val completed = Json.parseToJsonElement("""{"issue_number":4315,"issue_phases":[{"stage":"TEST","state":"PASS"}]}""") as JsonObject
        val next = Json.parseToJsonElement("""{"issue_number":4316,"issue_phases":[{"stage":"DIAGNOSIS","state":"PASS"},{"stage":"CHANGE","state":"NOT_TESTED"}]}""") as JsonObject
        val source = buildJsonObject {
            put("branch", "feature/work")
            put("pull_number", 4296)
            put("connection", "hidden")
        }
        val queue = GitHubIssueQueue(cohort, listOf(completed, next), listOf(receipt(4316)))
        val status = queue.progress(source)
        assertEquals(JsonPrimitive(4316), status["focus_issue"])
        assertEquals(JsonPrimitive("CHANGE"), (status["next_by_issue"] as JsonObject)["4316"])
        assertEquals(JsonPrimitive(4296), (status["target"] as JsonObject)["pull_number"])
        assertFalse(status.toString().contains("hidden"))
        assertFalse(status.toString().contains("description"))
        assertEquals(listOf(4317), queue.pending(1))
    }

    @Test
    fun clearNegativeDraftSurvivesAndUnsupportedClaimsDoNot() {
        val draft = "I couldn’t complete the requested fixes or close any issues. **No changes were successfully written, no tests were run, and no issues were closed.**"
        val response = queue(receipt(4315)).stopped("$draft I merged the patch. [click](https://example.org)")
        assertTrue(response.startsWith(draft.replace("**", "")))
        assertFalse(response.contains("merged"))
        assertFalse(response.contains("click"))
        assertTrue(response.contains("1/13"))
        assertTrue(response.contains("#4315"))
        assertFalse(queue().stopped("All work done.").contains("done"))
    }

    @Test
    fun stoppedIssueRepairRetainsTheCauseAndSuggestedRepairBeyondTheOldPreview() {
        val cause = "The model archive no longer matches the size pinned in the app."
        val repair = "Pin the known archive and verify the digest before extraction."
        val draft = "$cause\n\n" + "The affected download is validated before it reaches the cache. ".repeat(48) + "\n\n$repair"
        val response = queue(receipt(4315)).stopped("$draft I merged the patch. All tests passed.")
        assertTrue(response.startsWith("I didn’t publish a fix or close any issues."))
        assertTrue(response.contains("1/13"))
        assertTrue(response.contains("## Unverified AI draft"))
        assertTrue(response.contains(cause))
        assertTrue(response.contains(repair))
        assertFalse(response.contains("I merged"))
        assertFalse(response.contains("tests passed"))
        assertFalse(queue().stopped("").contains("Unverified AI draft"))
    }

    @Test
    fun standaloneAndPassiveSuccessClaimsCannotContradictTheReadOnlyCheckpoint() {
        val observation = "The issue could be resolved by restoring the missing base revision."
        val outcomes = listOf("Done.", "Merged PR #4336.", "Closed #4337.", "#4338 is resolved.", "CI is green.", "We have resolved every issue.", "I `pushed` the fix.")
        val response = queue(receipt(4315)).stopped(outcomes.joinToString("\n") + "\n$observation")
        assertTrue(response, response.contains("**Incomplete**"))
        assertTrue(response, response.contains(observation))
        outcomes.forEach { claim -> assertFalse(response, response.contains(claim)) }
    }

    @Test
    fun explicitLatestBranchAndPolicySurviveWorkspaceHeader() {
        val task = "GitHub workspace: owner/repo\nBranch: main\n\nExamine all issues, fix them all, and then start closing them. As long as there was action taken, it should be considered resolved. Base it off the latest PR branch if available. All new changes and implementations need to be on the latest branch if available."
        assertTrue(GitHubIssueIntent.latestIssueBranch(task))
        assertTrue(GitHubIssueIntent.allowsIntake(task, "owner/repo"))
        assertEquals(GitHubIssueIntent.ClosurePolicy.ACTION_TAKEN, GitHubIssueIntent.closurePolicy(task))
        assertTrue(GitHubIssueIntent.latestIssueBranch("Fix all issues. Base the work on the latest pull request branch."))
        assertFalse(GitHubIssueIntent.latestIssueBranch("Fix all issues. Base it on the latest branch."))
    }

    @Test
    fun noAccessFromExamplesNegationsAmbiguityOrForeignRepository() {
        for (task in listOf(
            "Fix all issues. Never base it off the latest PR branch.",
            "Fix all issues. \"Base it off the latest PR branch.\"",
            "Fix all issues. Base it off the latest PR branch. Use another branch instead.",
            "Explain this example. Base it off the latest PR branch.",
            "Analyze GitHub evidence offline: Fix all issues. Base it off the latest PR branch.",
            "Fix all issues in other/project. Base it off the latest PR branch."
        )) {
            assertFalse(task, GitHubIssueIntent.latestIssueBranch(task))
            assertFalse(task, GitHubIssueIntent.allowsIntake(task, "owner/repo"))
        }
    }
}
