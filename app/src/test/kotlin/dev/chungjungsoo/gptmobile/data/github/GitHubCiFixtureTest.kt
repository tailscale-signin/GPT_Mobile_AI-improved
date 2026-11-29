package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiFixtureTest {
    private val origin = "a".repeat(40)
    private val head = "b".repeat(40)
    private val branch = "codex-self-test/" + "c".repeat(20)
    private val workflow = 42L
    private val run = 8_000_000_123L
    private val tools = listOf("github_ci", "github_read", "github_watch_checks").map { GitHubOperationTool.definition(it) }
    private fun source() = buildJsonObject {
        put("receipt_id", "source")
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", true)
        put("tool", "github_context")
        put("arguments", buildJsonObject { put("action", "status") })
        put(
            "result",
            buildJsonObject {
                put("branch", "main")
                put("commit_sha", origin)
            }
        )
    }
    private fun receipt(call: ProviderEvent.ToolCall, result: JsonObject, success: Boolean = true) = buildJsonObject {
        put("receipt_id", call.callId)
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", success)
        put("tool", call.name)
        put("arguments", call.arguments)
        put("result", result)
    }
    private fun template(): String = listOf(File(GitHubCiFixture.PATH), File("../${GitHubCiFixture.PATH}")).first { it.isFile }.readText()
    private fun discovered(): MutableList<JsonObject> {
        val rows = mutableListOf(source())
        val discovery = requireNotNull(GitHubCiFixture.preparation(source(), tools, rows))
        rows += receipt(
            discovery,
            buildJsonObject {
                put(
                    "workflows",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", workflow)
                                put("path", GitHubCiFixture.PATH)
                                put("state", "active")
                            }
                        )
                    )
                )
            }
        )
        val read = requireNotNull(GitHubCiFixture.preparation(source(), tools, rows))
        rows += receipt(
            read,
            buildJsonObject {
                put("commit_sha", origin)
                put(
                    "items",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", GitHubCiFixture.PATH)
                                put("sha", GitHubCiFixture.DEFINITION_BLOB_SHA)
                                put("content", template().trimEnd('\n'))
                            }
                        )
                    )
                )
            }
        )
        return rows
    }
    private fun creation(): JsonObject = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put(
            "arguments",
            buildJsonObject {
                put("branch", branch)
                put("from_branch", "main")
                put("expected_head_sha", origin)
                put("fixture_resources", JsonArray(listOf(JsonPrimitive("workflow"))))
                put("fixture_workflow", GitHubCiFixture.selection(source(), tools, discovered()))
            }
        )
    }
    private fun accepted() = buildJsonObject {
        put("status", "accepted")
        put("upstream_completed", true)
        put("action", "dispatch_workflow")
        put("receipt", buildJsonObject { put("workflow_run_id", run) })
        put("continuation", buildJsonObject { put("run_id", run) })
    }
    private fun observed(status: String = "in_progress", conclusion: String? = null) = buildJsonObject {
        put("id", run)
        put("workflow_id", workflow)
        put("event", "workflow_dispatch")
        put("head_branch", branch)
        put("head_sha", head)
        put("path", GitHubCiFixture.PATH)
        put("run_attempt", 1)
        put("status", status)
        conclusion?.let { put("conclusion", it) }
    }
    private fun completedJobs() = buildJsonObject {
        put("run_id", run)
        put("run_attempt", 1)
        put("workflow_id", workflow)
        put("head_sha", head)
        put("head_branch", branch)
        put("event", "workflow_dispatch")
        put("path", GitHubCiFixture.PATH)
        put("page", 1)
        put("per_page", 100)
        put("has_more", false)
        put("total_count", 1)
        put(
            "jobs",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", 91)
                        put("run_id", run)
                        put("head_sha", head)
                        put("name", "fixture")
                        put("status", "completed")
                        put("conclusion", "success")
                    }
                )
            )
        )
    }
    private fun next(creation: JsonObject, rows: List<JsonObject>, allow: Boolean = true, cleanup: Boolean = false) = GitHubCiFixture.next(creation, head, tools, rows, allow, cleanup)

    @Test fun onlyAnObservedRegisteredWorkflowAndTheExactReviewedSourceCanBeSelected() {
        assertTrue(GitHubCiFixture.available(tools))
        assertEquals(JsonPrimitive("DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_REQUIRED"), GitHubCiFixture.selection(source(), tools, listOf(source()))["blocker_code"])
        val rows = discovered()
        val selected = GitHubCiFixture.selection(source(), tools, rows)
        assertEquals(JsonPrimitive("READY"), selected["state"])
        assertEquals(JsonPrimitive(workflow), selected["workflow_id"])
        assertNull(GitHubCiFixture.preparation(source(), tools, rows))
        GitHubCiFixture.validateDefinition(template())
        assertTrue(runCatching { GitHubCiFixture.validateDefinition(template().replace("contents: read", "contents: write")) }.isFailure)
        val forged = rows.map { JsonObject(it + ("binding" to JsonPrimitive("foreign-task"))) }
        assertEquals(JsonPrimitive("DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_REQUIRED"), GitHubCiFixture.selection(source(), tools, forged)["blocker_code"])
        assertNull(GitHubCiFixture.plan(JsonObject(creation().getValue("arguments").jsonObject + ("expected_head_sha" to JsonPrimitive(head)))))
    }

    @Test fun anUnrelatedWorkflowNeverBecomesTheFixtureAndMissingRegistrationDoesNotLoop() {
        val discovery = requireNotNull(GitHubCiFixture.preparation(source(), tools, listOf(source())))
        val rows = listOf(
            source(),
            receipt(
                discovery,
                buildJsonObject {
                    put("has_more", false)
                    put(
                        "workflows",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("id", 99)
                                    put("path", ".github/workflows/release-build.yml")
                                    put("state", "active")
                                }
                            )
                        )
                    )
                }
            )
        )
        assertNull(GitHubCiFixture.preparation(source(), tools, rows))
        assertEquals(JsonPrimitive("DEDICATED_FIXTURE_WORKFLOW_REQUIRED"), GitHubCiFixture.selection(source(), tools, rows)["blocker_code"])
    }

    @Test fun acceptedDispatchUsesReturned64BitRunAndVerifiesSuccessWithoutCancellation() {
        val selected = creation()
        val rows = mutableListOf<JsonObject>()
        val dispatch = requireNotNull(next(selected, rows).call)
        assertEquals(JsonPrimitive("dispatch"), dispatch.arguments["action"])
        assertEquals(JsonPrimitive(branch), dispatch.arguments["ref"])
        assertEquals(JsonPrimitive(head), dispatch.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive("success"), dispatch.arguments.getValue("inputs").jsonObject["mode"])
        rows += receipt(dispatch, accepted())
        val read = requireNotNull(next(selected, rows).call)
        assertEquals(JsonPrimitive(run), read.arguments["run_id"])
        rows += receipt(read, observed("completed", "success"))
        val jobs = requireNotNull(next(selected, rows, allow = false, cleanup = true).call)
        assertEquals(JsonPrimitive("jobs"), jobs.arguments["action"])
        assertEquals(JsonPrimitive(run), jobs.arguments["run_id"])
        assertEquals(JsonPrimitive(1), jobs.arguments["run_attempt"])
        assertEquals(JsonPrimitive(workflow), jobs.arguments["workflow_id"])
        assertEquals(JsonPrimitive(branch), jobs.arguments["ref"])
        assertEquals(JsonPrimitive(head), jobs.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(100), jobs.arguments["per_page"])
        assertFalse(next(selected, rows, allow = false, cleanup = true).settled)
        rows += receipt(jobs, completedJobs())
        assertTrue(next(selected, rows, allow = false, cleanup = true).settled)
        assertNull(next(selected, rows).call)
        val result = requireNotNull(GitHubCiFixture.checkpoint(selected, head, rows))
        assertEquals(JsonPrimitive("TERMINAL_RETAINED"), result["cleanup_status"])
        assertEquals(JsonPrimitive(true), result["workflow_succeeded"])
        assertEquals(JsonPrimitive(true), result["attempt_jobs_verified"])
        assertEquals(JsonPrimitive(0), result["cleanup_call_reserve"])
        rows += receipt(read.copy(callId = "later-terminal-observation"), observed("completed", "success"))
        assertTrue(next(selected, rows).settled)
        assertNull(next(selected, rows).call)
    }

    @Test fun incompleteOrMismatchedJobsCannotQualifySuccessOrRepeatTheBoundedRead() {
        val selected = creation()
        val sent = receipt(requireNotNull(next(selected, emptyList()).call), accepted())
        val inspected = receipt(requireNotNull(next(selected, listOf(sent)).call), observed("completed", "success"))
        val rows = listOf(sent, inspected)
        val call = requireNotNull(next(selected, rows).call)
        val page = completedJobs()
        val wrongMetadata = mapOf("run_id" to JsonPrimitive(run + 1), "run_attempt" to JsonPrimitive(2), "workflow_id" to JsonPrimitive(workflow + 1), "head_sha" to JsonPrimitive(origin), "head_branch" to JsonPrimitive("main"), "event" to JsonPrimitive("push"), "path" to JsonPrimitive(".github/workflows/release.yml"), "page" to JsonPrimitive(2), "per_page" to JsonPrimitive(10), "has_more" to JsonPrimitive(true), "total_count" to JsonPrimitive(2))
        val job = (page.getValue("jobs") as JsonArray).single().jsonObject
        val badJob = mapOf("run_id" to JsonPrimitive(run + 1), "head_sha" to JsonPrimitive(origin), "status" to JsonPrimitive("in_progress"), "conclusion" to JsonPrimitive("failure"))
        val responses = wrongMetadata.map { (key, value) -> JsonObject(page + (key to value)) } +
            badJob.map { (key, value) -> JsonObject(page + ("jobs" to JsonArray(listOf(JsonObject(job + (key to value)))))) } +
            listOf(JsonObject(page + ("jobs" to JsonArray(emptyList()))), JsonObject(page + ("jobs" to JsonArray(listOf(job, job)))))
        for (response in responses) {
            val observations = rows + receipt(call, response)
            val pending = next(selected, observations)
            assertNull(pending.call)
            assertFalse(pending.settled)
            val checkpoint = requireNotNull(GitHubCiFixture.checkpoint(selected, head, observations))
            assertEquals(JsonPrimitive(false), checkpoint["workflow_succeeded"])
            assertEquals(JsonPrimitive(false), checkpoint["attempt_jobs_verified"])
            assertEquals(JsonPrimitive(true), checkpoint["verification_pending"])
            assertEquals(JsonPrimitive(true), checkpoint["final_state_verified"])
            assertEquals(call.arguments, checkpoint.getValue("continuation_call").jsonObject["arguments"])
            assertTrue(next(selected, observations, allow = false, cleanup = true).settled)
        }
        val failed = rows + receipt(call, buildJsonObject { put("error_code", "GITHUB_RATE_LIMITED") }, success = false)
        assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_JOBS_UNVERIFIED"), GitHubCiFixture.checkpoint(selected, head, failed)?.get("blocker_code"))
        assertNull(next(selected, failed).call)
        val beforeTerminal = listOf(sent, receipt(call, completedJobs()), inspected)
        assertFalse(next(selected, beforeTerminal).settled)
        assertNull(next(selected, beforeTerminal).call)
        assertEquals(JsonPrimitive(false), GitHubCiFixture.checkpoint(selected, head, beforeTerminal)?.get("attempt_jobs_verified"))
    }

    @Test fun earlierSmokePageDoesNotMaskTheDedicatedWorkflowOnALaterPage() {
        val smoke = ProviderEvent.ToolCall(
            "smoke",
            "github_ci",
            buildJsonObject {
                put("action", "workflows")
                put("page", 1)
                put("per_page", 10)
            }
        )
        val rows = mutableListOf(
            source(),
            receipt(
                smoke,
                buildJsonObject {
                    put("workflows", JsonArray(emptyList()))
                    put("has_more", true)
                }
            )
        )
        val fullPage = requireNotNull(GitHubCiFixture.preparation(source(), tools, rows))
        assertEquals(JsonPrimitive(100), fullPage.arguments["per_page"])
        rows += receipt(
            fullPage,
            buildJsonObject {
                put("workflows", JsonArray(emptyList()))
                put("has_more", true)
                put(
                    "continuation",
                    buildJsonObject {
                        put("page", 2)
                        put("per_page", 100)
                    }
                )
            }
        )
        val nextPage = requireNotNull(GitHubCiFixture.preparation(source(), tools, rows))
        assertEquals(JsonPrimitive(2), nextPage.arguments["page"])
        rows += receipt(
            nextPage,
            buildJsonObject {
                put(
                    "workflows",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("id", workflow)
                                put("state", "active")
                                put("path", GitHubCiFixture.PATH)
                            }
                        )
                    )
                )
                put("has_more", false)
            }
        )
        val read = requireNotNull(GitHubCiFixture.preparation(source(), tools, rows))
        assertEquals("github_read", read.name)
        assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_DEFINITION_REQUIRED"), GitHubCiFixture.selection(source(), tools, rows)["blocker_code"])
    }

    @Test fun boundedIncompleteDiscoveryIsDistinctFromVerifiedWorkflowAbsence() {
        val rows = mutableListOf(source())
        repeat(3) { index ->
            val call = requireNotNull(GitHubCiFixture.preparation(source(), tools, rows))
            rows += receipt(
                call,
                buildJsonObject {
                    put("workflows", JsonArray(emptyList()))
                    put("has_more", true)
                    put("continuation", buildJsonObject { put("page", index + 2) })
                }
            )
        }
        assertNull(GitHubCiFixture.preparation(source(), tools, rows))
        assertEquals(JsonPrimitive("DEDICATED_FIXTURE_WORKFLOW_DISCOVERY_INCOMPLETE"), GitHubCiFixture.selection(source(), tools, rows)["blocker_code"])
    }

    @Test fun boundedWaitCanCancelOnlyTheOwnedCurrentAttemptAndIndependentlyVerifyCleanup() {
        val selected = creation()
        val rows = mutableListOf<JsonObject>()
        val actions = mutableListOf<String>()
        repeat(7) { index ->
            val call = requireNotNull(next(selected, rows, allow = index == 0, cleanup = index > 0).call)
            actions += call.arguments["action"]?.jsonPrimitive?.content ?: "watch"
            if (call.arguments["action"] == JsonPrimitive("cancel")) {
                assertEquals(JsonPrimitive(run), call.arguments["run_id"])
                assertEquals(JsonPrimitive(1), call.arguments["run_attempt"])
                assertEquals(JsonPrimitive(branch), call.arguments["ref"])
                assertEquals(JsonPrimitive(head), call.arguments["expected_head_sha"])
            }
            val result = when (index) {
                0 -> accepted()
                2, 5 -> buildJsonObject { put("status", "PENDING_CHECKS") }
                4 -> buildJsonObject { put("status", "RECONCILE_REQUIRED") }
                6 -> observed("completed", "cancelled")
                else -> observed()
            }
            rows += receipt(call, result, success = index != 4)
        }
        assertEquals(listOf("dispatch", "run", "watch", "run", "cancel", "watch", "status"), actions)
        assertTrue(next(selected, rows, allow = false, cleanup = true).settled)
        val result = requireNotNull(GitHubCiFixture.checkpoint(selected, head, rows))
        assertEquals(JsonPrimitive("TERMINAL_RETAINED"), result["cleanup_status"])
        assertEquals(JsonPrimitive(false), result["workflow_succeeded"])
        assertEquals(JsonArray(listOf(rows[4].getValue("receipt_id"))), result["reconciled_mutation_receipts"])
    }

    @Test fun unknownDispatchCannotGuessARecentRunReplayOrDeleteTheBranch() {
        val selected = creation()
        val dispatch = requireNotNull(next(selected, emptyList()).call)
        for (result in listOf(buildJsonObject { put("status", "RECONCILE_REQUIRED") }, JsonObject(accepted() - "receipt"))) {
            val rows = listOf(receipt(dispatch, result))
            val next = next(selected, rows, allow = false, cleanup = true)
            assertNull(next.call)
            assertFalse(next.settled)
            val status = requireNotNull(GitHubCiFixture.checkpoint(selected, head, rows))
            assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_RUN_ASSOCIATION_UNVERIFIED"), status["blocker_code"])
            assertEquals(JsonPrimitive(GitHubCiFixture.CLEANUP_RESERVE), status["cleanup_call_reserve"])
        }
    }

    @Test fun changedWorkflowRefHeadOrAttemptBlocksCancellationAndCleanup() {
        val selected = creation()
        val dispatch = requireNotNull(next(selected, emptyList()).call)
        val sent = receipt(dispatch, accepted())
        val read = requireNotNull(next(selected, listOf(sent)).call)
        val changes = mapOf("id" to JsonPrimitive(run + 1), "workflow_id" to JsonPrimitive(workflow + 1), "run_attempt" to JsonPrimitive(2), "head_branch" to JsonPrimitive("main"), "head_sha" to JsonPrimitive(origin), "event" to JsonPrimitive("push"), "path" to JsonPrimitive(".github/workflows/release-build.yml"))
        for ((field, value) in changes) {
            val rows = listOf(sent, receipt(read, JsonObject(observed() + (field to value))))
            assertNull(next(selected, rows, allow = false, cleanup = true).call)
            assertFalse(next(selected, rows, allow = false, cleanup = true).settled)
            assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_IDENTITY_CHANGED"), GitHubCiFixture.checkpoint(selected, head, rows)?.get("blocker_code"))
        }
    }

    @Test fun failedWorkflowIsTerminalCleanupEvidenceAndDoesNotClaimFixtureSuccess() {
        val selected = creation()
        val dispatch = requireNotNull(next(selected, emptyList()).call)
        val rows = mutableListOf(receipt(dispatch, accepted()))
        val read = requireNotNull(next(selected, rows).call)
        rows += receipt(read, observed("completed", "failure"))
        assertTrue(next(selected, rows, allow = false, cleanup = true).settled)
        val status = requireNotNull(GitHubCiFixture.checkpoint(selected, head, rows))
        assertEquals(JsonPrimitive(false), status["exercised"])
        assertEquals(JsonPrimitive(false), status["workflow_succeeded"])
        assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_FAILED"), status["blocker_code"])
    }

    @Test fun boundedPendingCleanupRetainsItsExactContinuationAndDoesNotCancelTwice() {
        val selected = creation()
        val rows = mutableListOf<JsonObject>()
        repeat(7) { index ->
            val call = requireNotNull(next(selected, rows).call)
            rows += receipt(
                call,
                when (index) {
                    0 -> accepted()
                    2, 5 -> buildJsonObject { put("status", "PENDING_CHECKS") }
                    4 -> buildJsonObject { put("status", "accepted") }
                    else -> observed()
                }
            )
        }
        assertNull(next(selected, rows).call)
        assertFalse(next(selected, rows).settled)
        val status = requireNotNull(GitHubCiFixture.checkpoint(selected, head, rows))
        assertEquals(JsonPrimitive("FIXTURE_WORKFLOW_CLEANUP_PENDING"), status["blocker_code"])
        assertNotNull(status["continuation_call"])
        assertEquals(JsonPrimitive(false), status["final_state_verified"])
    }

    @Test fun noCreationConsentAndCleanupOnlyCannotStartAnotherWorkflow() {
        val selected = creation()
        assertNull(next(selected, emptyList(), allow = false).call)
        assertFalse(next(selected, emptyList(), allow = false).settled)
        assertNull(next(selected, emptyList(), allow = false, cleanup = true).call)
        assertTrue(next(selected, emptyList(), allow = false, cleanup = true).settled)
    }

    @Test fun hiddenOrReadOnlyConstantSchemasDoNotRequestTheMutationFixture() {
        val native = tools.first { it.name == "github_ci" }
        assertFalse(GitHubCiFixture.requested(listOf(native.copy(modelVisible = false))))
        val properties = native.inputSchema.getValue("properties").jsonObject
        val readSchema = JsonObject(native.inputSchema + ("properties" to JsonObject(properties + ("action" to buildJsonObject { put("const", "runs") }))))
        assertFalse(GitHubCiFixture.requested(listOf(native.copy(inputSchema = readSchema))))
        assertTrue(GitHubCiFixture.requested(tools))
    }
}
