package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundary
import dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPartialReadProgressTest {
    @Test fun nativePullListMissingPagesAdvanceWithoutErasingIncompleteCoverage() {
        nativeCollection("github_pr", "list", "list_pull_requests", "pull_requests")
    }

    @Test fun nativeCommitMissingPagesStayBoundToTheirResolvedRevision() {
        nativeCollection("github_context", "commits", "list_commits", "commits")
    }

    private fun nativeCollection(tool: String, action: String, nativeAction: String, collection: String) {
        val boundary = GitHubPaginationBoundary()
        val progress = GitHubPartialReadProgress()
        val head = "c".repeat(40)
        fun arguments(page: Int) = buildJsonObject {
            put("action", action)
            put("owner", "owner")
            put("repo", "project")
            put("page", page)
            put("per_page", 100)
            if (tool == "github_context") put("commit_sha", head)
        }
        fun assess(page: Int) = boundary.assessPage(
            tool,
            JsonObject(arguments(page) + ("action" to JsonPrimitive(nativeAction))),
            buildJsonObject {
                put(collection, JsonArray(((page - 1) * 100 + 1..minOf(page * 100, 605)).map { number -> buildJsonObject { put("id", number) } }))
                put("has_more", page < 7)
                if (tool == "github_context") put("commit_sha", head)
            }
        )
        for (page in 4..6) assertEquals(null, assess(page).errorCode)
        for (page in listOf(7, 1, 2)) {
            val call = ProviderEvent.ToolCall("$tool-$page", tool, arguments(page))
            val assessment = assess(page)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", assessment.errorCode)
            val coverage = assessment.data.getValue("pagination_progress").jsonObject
            val correction = buildJsonObject {
                arguments(page).forEach { (key, value) -> put(key, value) }
                put("page", coverage.getValue("first_unobserved_page"))
                if (tool == "github_context") put("ref", head)
            }
            val data = JsonObject(
                assessment.data + (
                    "correction_call" to buildJsonObject {
                        put("tool", tool)
                        put("arguments", correction)
                    }
                    )
            )
            val receipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "OBSERVED")
                put("parent_result_successful", true)
                put("read_response_observations", 1)
                put(
                    "resource_context",
                    buildJsonObject {
                        put("owner", "owner")
                        put("repo", "project")
                        put("page", page)
                    }
                )
                put("pagination_progress", coverage)
            }
            val result = AgentToolResult(call.callId, ToolResultContent.Json(data), true, errorCode = assessment.errorCode, executionReceipt = receipt)
            if (tool == "github_context") {
                val resource = receipt.getValue("resource_context").jsonObject
                for ((key, value) in listOf("commit_sha" to JsonPrimitive("d".repeat(40)), "ref" to JsonPrimitive("d".repeat(40)), "commit_sha" to JsonPrimitive(123))) {
                    val foreign = result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to JsonObject(resource + (key to value)))))
                    assertFalse(GitHubPartialReadProgress().observe(call, foreign))
                }
            }
            assertTrue(progress.observe(call, result))
            assertFalse(progress.observe(call, result))
            assertTrue(result.isError)
            assertEquals(JsonPrimitive(false), coverage["complete"])
        }
        assertEquals(null, assess(3).errorCode)
    }

    @Test fun sparsePullFilePagesAdvanceWithoutQualifyingTheirIncompleteInventory() {
        val progress = GitHubPartialReadProgress()
        val fixture = Fixture()
        for (page in 1..8) {
            val (call, result) = fixture.page(page)
            assertTrue("New filenames on missing page $page are acquisition progress", progress.observe(call, result))
            assertTrue(result.isError)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
            assertEquals(JsonPrimitive(false), result.executionReceipt?.get("pagination_progress")?.jsonObject?.get("complete"))
        }
    }

    @Test fun omittedPrContextActionUsesTheSameNativeTraversal() {
        val progress = GitHubPartialReadProgress()
        val fixture = Fixture()
        val first = fixture.page(1, includeAction = false)
        assertTrue(progress.observe(first.first, first.second))
        val explicitReplay = fixture.page(1)
        assertFalse(progress.observe(explicitReplay.first, explicitReplay.second))
        val second = fixture.page(2)
        assertTrue(progress.observe(second.first, second.second))
    }

    @Test fun incidentSizedTraversalRetains607Then637Then667ObservedNames() {
        val progress = GitHubPartialReadProgress()
        val fixture = Fixture()
        val terminal = fixture.page(37)
        assertEquals(JsonPrimitive(607), terminal.second.executionReceipt?.get("pagination_progress")?.jsonObject?.get("unique_records_observed"))
        assertTrue(progress.observe(terminal.first, terminal.second))
        for ((page, records) in listOf(1 to 637, 2 to 667)) {
            val (call, result) = fixture.page(page)
            assertEquals(JsonPrimitive(records), result.executionReceipt?.get("pagination_progress")?.jsonObject?.get("unique_records_observed"))
            assertTrue(progress.observe(call, result))
        }
    }

    @Test fun replayCannotRenewProgressWithAnotherCallOrReceiptIdentity() {
        val progress = GitHubPartialReadProgress()
        val (call, result) = Fixture().page(1)
        assertTrue(progress.observe(call, result))
        repeat(5) { index ->
            val id = "repeated-$index"
            assertFalse(progress.observe(call.copy(callId = id), result.copy(callId = id)))
        }
        assertFalse(progress.observe(call, result.copy(sharedResult = true)))
        assertFalse(progress.observe(call, result.copy(dispatched = false)))
    }

    @Test fun repeatedPageCannotBorrowAnotherPagesAccumulatedProgress() {
        val progress = GitHubPartialReadProgress()
        val fixture = Fixture()
        val first = fixture.page(1)
        assertTrue(progress.observe(first.first, first.second))
        val second = fixture.page(2)
        // Simulate an aggregate from a different observation arriving on a
        // repeated page before the new page receipt is processed.
        val replay = fixture.page(1)
        assertFalse(progress.observe(replay.first, replay.second))
        assertTrue(progress.observe(second.first, second.second))
        assertFalse(progress.observe(second.first, second.second))
        val malformed = first.first.copy(arguments = JsonObject(first.first.arguments + ("page" to JsonPrimitive("1"))))
        assertFalse(GitHubPartialReadProgress().observe(malformed, first.second))
    }

    @Test fun missingOrForeignDispatchProofCannotTurnAnErrorIntoProgress() {
        val (call, result) = Fixture().page(1)
        assertFalse(GitHubPartialReadProgress().observe(call, result.copy(executionReceipt = null)))
        for ((key, value) in listOf("phase" to JsonPrimitive("READ_FAILED"), "parent_result_successful" to JsonPrimitive(false), "read_response_observations" to JsonPrimitive(0))) {
            assertFalse(GitHubPartialReadProgress().observe(call, result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + (key to value)))))
        }
        val other = JsonObject(call.arguments + ("repo" to JsonPrimitive("different")))
        assertFalse(GitHubPartialReadProgress().observe(call.copy(arguments = other), result))
        assertFalse(GitHubPartialReadProgress().observe(call, result.copy(callId = "different-call")))
        for (key in listOf("call_id", "saved_view_source_call_id")) {
            assertFalse(GitHubPartialReadProgress().observe(call, result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + (key to JsonPrimitive("different-call"))))))
        }
    }

    @Test fun remoteFailureAndExhaustedAllowancesRemainFailures() {
        val (call, result) = Fixture().page(1)
        for (error in listOf("GITHUB_TRANSIENT_NETWORK", "GITHUB_PR_HEAD_CHANGED", "GITHUB_PAGINATION_STALLED", "AUTH_REQUIRED")) {
            assertFalse(GitHubPartialReadProgress().observe(call, result.copy(errorCode = error)))
        }
        for (limited in listOf(result.copy(toolCallBudgetExhausted = true), result.copy(outputBudgetExhausted = true), result.copy(combinedWorkBudgetExhausted = true))) {
            assertFalse(GitHubPartialReadProgress().observe(call, limited))
        }
    }

    @Test fun aChangedRevisionOrQueryInTheCorrectionCannotBorrowProgress() {
        val (call, result) = Fixture().page(1)
        val data = (result.content as ToolResultContent.Json).value.jsonObject
        val recipe = data.getValue("correction_call").jsonObject
        val arguments = recipe.getValue("arguments").jsonObject
        for ((key, value) in listOf("expected_head_sha" to JsonPrimitive("c".repeat(40)), "repo" to JsonPrimitive("other"), "page" to JsonPrimitive(9))) {
            val changed = JsonObject(data + ("correction_call" to JsonObject(recipe + ("arguments" to JsonObject(arguments + (key to value))))))
            assertFalse(GitHubPartialReadProgress().observe(call, result.copy(content = ToolResultContent.Json(changed))))
        }
    }

    @Test fun countOnlyOrPageOnlyMovementDoesNotRenewTheSameTraversal() {
        val progress = GitHubPartialReadProgress()
        val fixture = Fixture()
        val first = fixture.page(1)
        assertTrue(progress.observe(first.first, first.second))
        val second = fixture.page(2)
        val data = (second.second.content as ToolResultContent.Json).value.jsonObject
        val original = data.getValue("pagination_progress").jsonObject
        val before = first.second.executionReceipt!!.getValue("pagination_progress").jsonObject
        for ((key, value) in listOf("unique_records_observed" to before.getValue("unique_records_observed"), "remote_pages_observed" to before.getValue("remote_pages_observed"))) {
            val changed = JsonObject(original + (key to value))
            val result = second.second.copy(
                content = ToolResultContent.Json(JsonObject(data + ("pagination_progress" to changed))),
                executionReceipt = JsonObject(second.second.executionReceipt.orEmpty() + ("pagination_progress" to changed))
            )
            assertFalse(progress.observe(second.first, result))
        }
        assertTrue(progress.observe(second.first, second.second))
    }

    @Test fun changedOrUnboundCoverageCannotRenewProgress() {
        val (call, original) = Fixture().page(1)
        val data = (original.content as ToolResultContent.Json).value.jsonObject
        val oldProgress = data.getValue("pagination_progress").jsonObject
        for ((key, value) in listOf("upstream_changed_during_traversal" to JsonPrimitive(true), "complete" to JsonPrimitive(true), "acceptance_status" to JsonPrimitive("PASS"))) {
            val progress = JsonObject(oldProgress + (key to value))
            val result = original.copy(
                content = ToolResultContent.Json(JsonObject(data + ("pagination_progress" to progress))),
                executionReceipt = JsonObject(original.executionReceipt.orEmpty() + ("pagination_progress" to progress))
            )
            assertFalse(GitHubPartialReadProgress().observe(call, result))
        }
        val unbound = original.copy(content = ToolResultContent.Json(JsonObject(data + ("pagination_progress" to JsonObject(oldProgress + ("unique_records_observed" to JsonPrimitive(999)))))))
        assertFalse(GitHubPartialReadProgress().observe(call, unbound))
    }

    @Test fun contradictoryCountsAndNativeRequestBindingCannotAdvanceCoverage() {
        val (call, original) = Fixture().page(1)
        val data = (original.content as ToolResultContent.Json).value.jsonObject
        val oldProgress = data.getValue("pagination_progress").jsonObject
        for ((key, value) in listOf("reported_total" to JsonPrimitive(1), "unique_records_observed" to JsonPrimitive(1088), "reported_total" to JsonPrimitive("1087"))) {
            val progress = JsonObject(oldProgress + (key to value))
            val result = original.copy(
                content = ToolResultContent.Json(JsonObject(data + ("pagination_progress" to progress))),
                executionReceipt = JsonObject(original.executionReceipt.orEmpty() + ("pagination_progress" to progress))
            )
            assertFalse(GitHubPartialReadProgress().observe(call, result))
        }
        val resource = original.executionReceipt!!.getValue("resource_context").jsonObject
        for ((key, value) in listOf("page" to JsonPrimitive(2), "page" to JsonPrimitive("1"), "per_page" to JsonPrimitive(100), "per_page" to JsonPrimitive("30"), "expected_head_sha" to JsonPrimitive("c".repeat(40)), "expected_base_sha" to JsonPrimitive("c".repeat(40)), "expected_head_sha" to JsonPrimitive(123))) {
            val result = original.copy(executionReceipt = JsonObject(original.executionReceipt + ("resource_context" to JsonObject(resource + (key to value)))))
            assertFalse(GitHubPartialReadProgress().observe(call, result))
        }
    }

    @Test fun contradictoryPrFileCoverageCannotRenewProgress() {
        val (call, original) = Fixture().page(1)
        val data = (original.content as ToolResultContent.Json).value.jsonObject
        val coverage = data.getValue("changed_file_coverage").jsonObject
        for ((key, value) in listOf("remote_pages_observed" to JsonArray(listOf(JsonPrimitive(1))), "complete" to JsonPrimitive(true))) {
            val result = original.copy(content = ToolResultContent.Json(JsonObject(data + ("changed_file_coverage" to JsonObject(coverage + (key to value))))))
            assertFalse(GitHubPartialReadProgress().observe(call, result))
        }
    }

    @Test fun aPrFileReadKeepsItsIndependentWorkspaceRevision() {
        val (originalCall, original) = Fixture().page(1)
        val workspace = JsonPrimitive("d".repeat(40))
        val call = originalCall.copy(arguments = JsonObject(originalCall.arguments + ("commit_sha" to workspace)))
        val data = (original.content as ToolResultContent.Json).value.jsonObject
        val recipe = data.getValue("correction_call").jsonObject
        val retained = JsonObject(data + ("correction_call" to JsonObject(recipe + ("arguments" to JsonObject(recipe.getValue("arguments").jsonObject + ("commit_sha" to workspace))))))
        val receipt = original.executionReceipt!!
        val resource = receipt.getValue("resource_context").jsonObject
        val result = original.copy(content = ToolResultContent.Json(retained), executionReceipt = JsonObject(receipt + ("resource_context" to JsonObject(resource + ("commit_sha" to workspace)))))
        assertTrue(GitHubPartialReadProgress().observe(call, result))
        assertFalse(GitHubPartialReadProgress().observe(call, result.copy(executionReceipt = JsonObject(receipt + ("resource_context" to JsonObject(resource + ("commit_sha" to JsonPrimitive("e".repeat(40)))))))))
    }

    /** Actual filename inventory and native pagination boundary; only the HTTP receipt is injected. */
    internal class Fixture {
        private val inventory = GitHubPullFileInventory()
        private val head = "a".repeat(40)
        private val base = "b".repeat(40)
        private val owner = "owner"
        private val repo = "project"

        init {
            for (page in 17..37) observe(page)
        }

        private fun files(page: Int) = JsonArray(((page - 1) * 30 + 1..minOf(page * 30, 1087)).map { number -> buildJsonObject { put("filename", "src/File$number.kt") } })
        private fun observe(page: Int) = inventory.observe("$owner/$repo", 12, base, head, 1087, 30, page, files(page), false)

        fun page(number: Int, includeAction: Boolean = true): Pair<ProviderEvent.ToolCall, AgentToolResult> {
            val arguments = buildJsonObject {
                if (includeAction) put("action", "context")
                put("owner", owner)
                put("repo", repo)
                put("pull_number", 12)
                put("page", number)
                put("per_page", 30)
            }
            val call = ProviderEvent.ToolCall("page-$number", "github_pr", arguments)
            val coverage = observe(number)
            val source = buildJsonObject {
                put("base_sha", base)
                put("head_sha", head)
                put("files_total", 1087)
                put("files", files(number))
                put("files_returned", files(number).size)
                put("files_included", true)
                put("has_more", coverage.getValue("has_more"))
                put("effective_per_page", 30)
                put("changed_file_coverage", coverage)
            }
            val assessment = GitHubPaginationBoundary().assessPage("github_pr", JsonObject(arguments + ("action" to JsonPrimitive("pr_context"))), source)
            check(assessment.errorCode == "GITHUB_PAGINATION_INCOMPLETE")
            val data = assessment.data
            val progress = data.getValue("pagination_progress").jsonObject
            val body = JsonObject(
                data + (
                    "correction_call" to buildJsonObject {
                        put("tool", call.name)
                        put("arguments", requireNotNull(GitHubPullFileInventory.recoveryArguments(arguments, data, coverage.getValue("first_unobserved_page"))))
                    }
                    )
            )
            val receipt = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "OBSERVED")
                put("parent_result_successful", true)
                put("read_response_observations", 1)
                put(
                    "resource_context",
                    buildJsonObject {
                        put("owner", owner)
                        put("repo", repo)
                    }
                )
                put("pagination_progress", progress)
            }
            return call to AgentToolResult(call.callId, ToolResultContent.Json(body), true, errorCode = "GITHUB_PAGINATION_INCOMPLETE", executionReceipt = receipt)
        }
    }
}
