package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool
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

/**
 * Replays the archive's observed counts and local decision transitions. Generated
 * IDs replace private archive IDs; this is not a live GitHub or Android replay.
 */
class GitHubArchivedExecutionReplayTest {
    private val head = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun repeatedChecksNeverCertifyCoverageAndConflictsSuppressObservedOutcomes() {
        fun observe(second: String): GitHubStatusEvidence.CheckInventory {
            fun row(result: String) = json("""{"id":1,"status":"completed","conclusion":"$result","head_sha":"$head"}""")
            val runs = JsonArray(listOf(row("success"), row(second)))
            val page = json(
                """{"trusted":true,"success":true,"observed_at_ms":1000,"tool":"github_context","arguments":{"action":"checks","commit_sha":"$head","page":1},"result":{"commit_sha":"$head","page":1,"checks":1,"statuses":0,"has_more":false,"check_details":{"total_count":1,"check_runs":$runs},"status_details":{"total_count":0,"statuses":[]}}}"""
            )
            return GitHubStatusEvidence.checks(mapOf("page" to page), head, 1000, null)
        }
        val repeated = observe("success")
        assertEquals(mapOf("success" to 1), repeated.outcomes)
        assertFalse(repeated.complete)
        assertNull(repeated.nextPage)
        val conflict = observe("failure")
        assertTrue(conflict.outcomes.isEmpty())
        assertFalse(conflict.complete)
        assertNull(conflict.nextPage)
    }

    @Test fun capabilityHealthFailureSourceAndCancelledBaselineKeepTheirIndependentEvidenceStates() = runBlocking {
        val capabilities = GitHubQualificationSummary.capabilityStates(
            JsonArray(
                (1..142).map { number ->
                    buildJsonObject {
                        put("id", "capability-$number")
                        put("required", number <= 75)
                        put(
                            "status",
                            if (number <= 37) {
                                "PASSED"
                            } else if (number <= 75) {
                                "BLOCKED"
                            } else {
                                "OUT_OF_SCOPE"
                            }
                        )
                        put("acceptance_state", if (number <= 37) "PASS" else "BLOCKED")
                        put("attempted", if (number <= 37) 1 else 0)
                    }
                }
            )
        )
        assertEquals(JsonPrimitive(37), capabilities["verified"])
        assertEquals(JsonPrimitive(38), capabilities["prerequisite_blocked"])
        assertEquals(JsonPrimitive(67), capabilities["policy_skipped"])
        assertEquals(JsonPrimitive(0), capabilities["execution_failed"])

        // The archive used five pages of 30. Its final row repeats an earlier
        // skipped check: 150 physical rows, 149 unique IDs, 1,000 reported.
        val pages = linkedMapOf<String, JsonObject>()
        for (number in 1..5) {
            val runs = ((number - 1) * 30 + 1..number * 30).map { index ->
                val id = if (index == 150) 149 else index
                json("""{"id":$id,"status":"completed","conclusion":"${if (id == 1) "success" else "skipped"}","head_sha":"$head"}""")
            }
            pages["page-$number"] = json(
                """{"trusted":true,"success":true,"observed_at_ms":1000,"tool":"github_context","arguments":{"action":"checks","commit_sha":"$head","page":$number,"per_page":30},"result":{"commit_sha":"$head","page":$number,"per_page":30,"checks":1000,"statuses":0,"has_more":true,"check_details":{"total_count":1000,"check_runs":${JsonArray(runs)}},"status_details":{"state":"pending","total_count":0,"statuses":[]}}}"""
            )
        }
        val partial = GitHubStatusEvidence.checks(pages, head, 1000, null)
        assertEquals(149, partial.observedChecks)
        assertEquals(1000, partial.totalChecks)
        assertEquals(mapOf("success" to 1, "skipped" to 148), partial.outcomes)
        assertFalse(partial.complete)
        assertNull(partial.nextPage)
        assertEquals("CHECK_TRAVERSAL_INCOMPLETE", GitHubStatusEvidence.checkBlocker(pages, head, 1000, null, partial))
        assertEquals(JsonPrimitive("EMPTY"), partial.row()["legacy_status_feed_state"])
        assertEquals(JsonPrimitive("NOT_REQUESTED"), partial.row()["historical_attempt_coverage"])

        // Current pagination translates observed membership drift into a typed
        // invalidation. Prior receipts remain retained; their offsets cannot
        // complete a new traversal and do not imply a permission denial.
        pages["drift"] = json("""{"trusted":true,"success":false,"observed_at_ms":1000,"tool":"github_context","error_code":"GITHUB_PAGINATION_INCOMPLETE","arguments":{"action":"checks","commit_sha":"$head","page":5,"per_page":30},"result":{"commit_sha":"$head","pagination_progress":{"remote_page":5,"duplicate_records_on_page":1,"contiguous_from_first_page":true,"upstream_changed_during_traversal":true}}}""")
        val changed = GitHubStatusEvidence.checks(pages, head, 1000, null)
        assertEquals("UPSTREAM_CHANGED", changed.traversalState)
        assertEquals("CHECK_MEMBERSHIP_CHANGED", GitHubStatusEvidence.checkBlocker(pages, head, 1000, null, changed))
        assertEquals(6, pages.size)
        assertFalse(changed.complete)

        val failure = json("""{"head_sha":"$head","conclusion":"failure","steps":[{"conclusion":"failure","command":"python3 scripts/audit_locked_dependencies.py"}]}""")
        val locations = GitHubReviewSourceHints.exactSourceLocations(failure)
        assertEquals(1, locations.size)
        assertEquals(JsonPrimitive("scripts/audit_locked_dependencies.py"), locations.single()["path"])
        val candidate = JsonObject(locations.single() + ("commit_sha" to JsonPrimitive(head)))
        val read = requireNotNull(GitHubReviewSourceQueue.hydrationRecipe("github_read", "owner", "repo", candidate))
        val readArguments = read.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive(head), readArguments["commit_sha"])
        assertEquals(locations.single()["path"], (readArguments.getValue("ranges") as JsonArray).single().jsonObject["path"])
        assertFalse(read.containsKey("root_cause_verified"))

        val workspace = GitHubConversationContext("connection", "owner", "repo", "main", head, "profile")
        val store = GitHubRepositoryStateStore()
        var offers = 0
        val decisions = GitHubChatDecisions(store)
        fun tool(owner: GitHubChatDecisions) = GitHubDecisionTool(owner, 1, 2, "profile", workspace, true, { true }, offered = { offers++ })
        val arguments = json("""{"question":"Choose the review baseline","context":"The saved check traversal is incomplete; the CI source location is a read target.","options":[{"label":"Previous commit"},{"label":"Enter baseline","enter_value":true}]}""")
        val pending = tool(decisions).execute("baseline", arguments)
        assertEquals(GitHubDecisionTool.PENDING, pending.errorCode)
        assertFalse(pending.dispatched)
        val id = decisions.decisions.value.single().id
        decisions.dismiss(id, 1)

        // Recreate the actual decision owner over retained storage. Polling the
        // same accepted action delivers its stop, with no second question.
        val restored = GitHubChatDecisions(store)
        val stopped = tool(restored).execute("baseline-after-restore", arguments)
        val stoppedBody = (stopped.content as ToolResultContent.Json).value.jsonObject
        assertEquals("GITHUB_USER_STOP", stopped.errorCode)
        assertEquals(JsonPrimitive(true), stoppedBody["cancelled"])
        assertEquals(JsonPrimitive(head), stoppedBody["expected_head_sha"])
        assertFalse(stopped.dispatched)
        assertTrue(stopped.sharedResult)
        assertEquals("GITHUB_USER_STOP", tool(restored).execute("baseline-again", arguments).errorCode)
        assertEquals(1, offers)
        assertEquals(1, restored.decisions.value.size)

        // The full planner owns producing this checkpoint. Exercise its actual
        // terminal projection here without inventing an inference failure.
        val checkpoint = json("""{"state":"PAUSED_USER_CANCELLED","head_sha":"$head","detail":"Baseline selection was cancelled.","comparison_verified":false}""")
        val outcome = GitHubReviewComparison.blockedFailure(GitHubReviewComparison.Plan(checkpoint, null))
        assertEquals("GITHUB_USER_STOP", outcome.errorCode)
        assertEquals("PAUSED", outcome.taskOutcome)
        assertTrue(outcome.transportComplete)
        val details = requireNotNull(outcome.failureDetails)
        assertEquals(JsonPrimitive("PAUSED_USER_CANCELLED"), details["task_state"])
        assertEquals(JsonPrimitive("USER_DECISION"), details["failure_origin"])
        assertEquals(JsonPrimitive(false), details["inference_dispatched"])
        assertEquals(JsonPrimitive(false), details["automatic_retry_allowed"])
        assertEquals(JsonPrimitive("EXPLICIT_CONTINUE_REQUIRED"), details["recovery_action"])
        assertEquals(JsonPrimitive(false), details["comparison_verified"])
        assertEquals(149, partial.observedChecks)
        assertEquals(JsonPrimitive(37), capabilities["verified"])
    }
}
