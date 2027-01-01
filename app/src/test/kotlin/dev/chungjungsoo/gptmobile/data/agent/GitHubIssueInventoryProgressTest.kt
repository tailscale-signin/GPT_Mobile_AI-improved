package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubCorrectionProgress
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIssueInventoryProgressTest {
    @Test fun identicalEmptyIssueInventoriesCannotRenewProgressThroughCaptureMetadata() {
        val progress = GitHubInvestigationProgress("Examine all issues and bugs")
        repeat(4) { assertNull(progress.observe(inventory(it))) }
        assertNotNull(progress.observe(inventory(4)))
    }

    @Test fun checklistProgressCannotRenewTheSameCompletedIssuePage() {
        val progress = GitHubInvestigationProgress("Test all GitHub tools")
        repeat(4) { assertNull(progress.observe(inventory(it))) }
        assertNotNull(progress.observe(inventory(4)))
    }

    @Test fun identicalNonEmptyIssueInventoriesCannotRenewProgressThroughDisplayOrFieldOrder() {
        val progress = GitHubInvestigationProgress("Examine all issues and bugs")
        repeat(4) { index ->
            val row = issue()
            val ordered = if (index % 2 == 0) row else JsonObject(row.entries.reversed().associate { it.toPair() })
            assertNull(progress.observe(inventory(index, listOf(ordered))))
        }
        assertNotNull(progress.observe(inventory(4, listOf(issue()))))
    }

    @Test fun refreshingAnIdenticalPageDoesNotEarnProgressForLocalInventoryDeltas() {
        val progress = GitHubInvestigationProgress("Review open issues")
        fun read(index: Int, changedElsewhere: Boolean = false) = inventory(
            index,
            listOf(issue(7)),
            retained = buildJsonObject {
                put("last_complete_scan_received_at_ms", 1000L + index)
                put("added_issue_numbers", JsonArray(if (index == 0) listOf(JsonPrimitive(7)) else emptyList()))
                val changed = when {
                    changedElsewhere -> listOf(JsonPrimitive(8))
                    index == 1 -> listOf(JsonPrimitive(7))
                    else -> emptyList()
                }
                put("changed_issue_numbers", JsonArray(changed))
                put("inventory_complete", true)
            }
        )
        repeat(4) { assertNull(progress.observe(read(it))) }
        assertNotNull(progress.observe(read(4)))
        assertNull(progress.observe(read(5, changedElsewhere = true)))
    }

    @Test fun everyObservedIssueFieldStillCountsWithoutDependingOnUpdatedAt() {
        val progress = GitHubInvestigationProgress("Examine all issues and bugs")
        val original = issue()
        val variants = listOf(
            original,
            JsonObject(original + ("body" to JsonPrimitive("Additional diagnostic details"))),
            JsonObject(original + ("labels" to JsonArray(listOf(JsonPrimitive("regression"))))),
            JsonObject(original + ("comments" to JsonPrimitive(2))),
            JsonObject(original + ("state" to JsonPrimitive("closed"))),
            JsonObject(original + ("title" to JsonPrimitive("Revised issue title")))
        )
        var sequence = 0
        for (row in variants) {
            assertNull("Changed source facts must remain progress", progress.observe(inventory(sequence++, listOf(row))))
            repeat(3) { assertNull(progress.observe(inventory(sequence++, listOf(row)))) }
        }
        assertNotNull(progress.observe(inventory(sequence, listOf(variants.last()))))
    }

    @Test fun changedQueryRepositoryAndConnectionRemainIndependentObservations() {
        val variants = listOf(
            inventory(0),
            inventory(1, selectors = buildJsonObject { put("state", "closed") }),
            inventory(2, selectors = buildJsonObject { put("labels", "bug") }),
            inventory(3, repository = "another"),
            inventory(4, connection = "other-account")
        )
        val progress = GitHubInvestigationProgress("Examine all issues and bugs")
        for (exchange in variants) {
            assertNull(progress.observe(exchange))
            repeat(3) { assertNull(progress.observe(exchange)) }
        }
        assertNotNull(progress.observe(variants.last()))
    }

    @Test fun newIssuePagesAndChangedCoverageRemainProgress() {
        val progress = GitHubInvestigationProgress("Examine all issues and bugs")
        val pages = (1..6).map { page -> inventory(page, listOf(issue(page)), page = page, complete = page == 6) }
        pages.forEach { assertNull(progress.observe(it)) }
        repeat(3) { assertNull(progress.observe(pages.last())) }
        assertNotNull(progress.observe(pages.last()))
    }

    @Test fun restartDoesNotRenewIdenticalIssueInventoryProgress() {
        val original = (0..3).map { inventory(it) }
        val restored = GitHubInvestigationProgress("Examine all issues and bugs")
        restored.restore(original)
        assertNotNull(restored.observe(inventory(4)))
    }

    @Test fun savedIssuePageOffsetsRetainTheirExistingSourceIdentity() {
        fun saved(index: Int): AgentToolExchange {
            val original = inventory(index)
            val call = original.calls.single().copy(arguments = buildJsonObject { put("view_cursor", "saved-source:$index:1536") })
            val result = original.results.single().copy(
                dispatched = false,
                executionReceipt = JsonObject(requireNotNull(original.results.single().executionReceipt) + ("source_result_sha256" to JsonPrimitive("a".repeat(64))))
            )
            return AgentToolExchange(listOf(call), listOf(result))
        }
        val progress = GitHubInvestigationProgress("Examine all issues and bugs")
        repeat(6) { assertNull(progress.observe(saved(it))) }
        repeat(3) { assertNull(progress.observe(saved(5))) }
        assertNotNull(progress.observe(saved(5)))
    }

    @Test fun repeatedPullAndBranchListsCannotBuyProgressWithFreshCaptureIds() {
        for (family in listOf("github_pr", "github_context")) {
            val progress = GitHubInvestigationProgress("Review the latest PR and its branch")
            fun page(index: Int, revision: String): AgentToolExchange {
                val source = inventory(index)
                val action = if (family == "github_pr") "list" else "branches"
                val tool = if (index % 2 == 0) family else "${family}_inspect"
                val call = source.calls.single().copy(
                    name = "${tool}__github_api",
                    arguments = buildJsonObject {
                        put("action", action)
                        put("response_detail", if (index % 2 == 0) "full" else "compact")
                        if (index % 2 == 0) put("page", 1)
                    }
                )
                val result = source.results.single()
                val data = buildJsonObject {
                    put("page", 1)
                    put("pagination_progress", requireNotNull(result.executionReceipt)["pagination_progress"]!!)
                    val row = buildJsonObject {
                        put(if (family == "github_pr") "head" else "commit", buildJsonObject { put("sha", revision) })
                    }
                    put(if (family == "github_pr") "pull_requests" else "items", JsonArray(listOf(row)))
                }
                return AgentToolExchange(listOf(call), listOf(result.copy(content = ToolResultContent.Json(data))))
            }
            repeat(4) { assertNull(progress.observe(page(it, "a".repeat(40)))) }
            repeat(4) { assertNull(progress.observe(page(it + 4, "b".repeat(40)))) }
            assertNotNull(progress.observe(page(8, "b".repeat(40))))
        }
    }

    @Test fun repeatedIssueDetailsDoNotGainProgressFromRefreshControlsAcrossResume() {
        fun detail(index: Int, row: JsonObject = issue(7)): AgentToolExchange {
            val exchange = inventory(index)
            val call = exchange.calls.single().copy(
                arguments = buildJsonObject {
                    put("action", "context")
                    put("verify_live", index % 2 == 0)
                    put("issue_number", 7)
                }
            )
            val data = buildJsonObject {
                put("issue", row)
                put("comments_continuation", buildJsonObject { put("verify_live", index % 2 == 0) })
                put("history_continuation", buildJsonObject { put("verify_live", index % 2 == 0) })
                put(
                    "retained_issue_inventory",
                    buildJsonObject {
                        put("last_complete_scan_received_at_ms", 1000L + index)
                        put(if (index % 2 == 0) "added_issue_numbers" else "changed_issue_numbers", JsonArray(listOf(JsonPrimitive(7))))
                    }
                )
            }
            val content = if (index % 2 == 0) ToolResultContent.Text(data.toString()) else ToolResultContent.Json(data)
            return AgentToolExchange(listOf(call), listOf(exchange.results.single().copy(content = content)))
        }
        val progress = GitHubInvestigationProgress("Review issue #7")
        progress.restore((0..3).map { detail(it) })
        assertNotNull(progress.observe(detail(4)))
        assertNull(progress.observe(detail(5, JsonObject(issue(7) + ("comments" to JsonPrimitive(2))))))
        assertNull(progress.observe(detail(6, JsonObject(issue(7) + ("body" to JsonPrimitive("Edited details"))))))
    }

    @Test fun branchCaptureClockCannotHideAChangedPolicyOrRevision() {
        fun branch(index: Int, sha: Char = 'a', protected: Boolean = true): AgentToolExchange {
            val source = inventory(index)
            val call = source.calls.single().copy(
                name = if (index % 2 == 0) "github_context__account" else "github_context_inspect__account",
                arguments = buildJsonObject {
                    put("action", "branch")
                    put("branch", "topic")
                }
            )
            val data = buildJsonObject {
                put("observed_at", 1000L + index)
                put("observed_head_sha", sha.toString().repeat(40))
                put("branch", "topic")
                put("protection", protected)
            }
            return AgentToolExchange(listOf(call), listOf(source.results.single().copy(content = ToolResultContent.Json(data))))
        }
        val progress = GitHubInvestigationProgress("Review the branch")
        repeat(4) { assertNull(progress.observe(branch(it))) }
        assertNotNull(progress.observe(branch(4)))
        repeat(4) { assertNull(progress.observe(branch(it + 5, 'b'))) }
        assertNull(progress.observe(branch(9, 'b', false)))
    }

    @Test fun shrinkingAReceiptWindowCannotRenewTheSameCorrection() {
        val progress = GitHubCorrectionProgress()
        progress.remember(setOf("one", "two"))
        assertTrue(progress.advances(setOf("two", "three")))
        progress.remember(setOf("two", "three"))
        assertFalse(progress.advances(setOf("one", "three")))
        assertTrue(progress.advances(setOf("one", "four")))
        progress.remember((0..4096).mapTo(hashSetOf()) { it.toString() })
        assertFalse(progress.advances(setOf("one", "four")))
    }

    private fun issue(number: Int = 1): JsonObject = buildJsonObject {
        put("number", number)
        put("title", "Observed failure")
        put("body", "Original diagnostic details")
        put("state", "open")
        put("updated_at", "2026-12-05T12:00:00Z")
        put("comments", 1)
        put("labels", JsonArray(listOf(JsonPrimitive("bug"))))
    }

    private fun inventory(
        index: Int,
        issues: List<JsonObject> = emptyList(),
        selectors: JsonObject = JsonObject(emptyMap()),
        repository: String = "repo",
        connection: String = "github_api",
        page: Int = 1,
        complete: Boolean = true,
        retained: JsonObject? = null
    ): AgentToolExchange {
        val perPage = if (index % 2 == 0) 100 else 30
        val arguments = buildJsonObject {
            put("action", "list")
            if (index % 2 == 0) put("state", "open")
            put("per_page", perPage)
            put("page", page)
            put("response_detail", if (index % 2 == 0) "full" else "compact")
            put("verify_live", index % 2 == 0)
            if (index % 2 == 0) {
                put("owner", "OWNER")
                put("repo", repository.uppercase(java.util.Locale.ROOT))
                put("sort", "created")
                put("direction", "asc")
            }
            selectors.forEach { (key, value) -> put(key, value) }
        }
        val call = ProviderEvent.ToolCall("call-$index", "github_issue__$connection", arguments)
        val pagination = buildJsonObject {
            put("schema", "github.pagination-progress.v1")
            put("operation_id", "capture-$index")
            put("query_id", "query-$index")
            put("continuation_expiry", 1000L + index)
            put("continuation_expiry_scope", "LOCAL_COVERAGE_OBSERVATION")
            put("remote_page", page)
            put("remote_pages_observed", JsonArray((1..page).map(::JsonPrimitive)))
            put("unique_records_observed", issues.size * page)
            put("complete", complete)
        }
        val payload = buildJsonObject {
            put("resource_type", "issue")
            put("items", JsonArray(issues))
            retained?.let { put("retained_issue_inventory", it) }
            put("returned", issues.size)
            put("page", page)
            put("per_page", perPage)
            put("complete", complete)
            put("has_more", !complete)
            put("pagination_progress", pagination)
            put("pagination_checkpoint_state", if (index % 2 == 0) "RETAINED" else "LOCAL")
        }
        val displayed = buildJsonObject {
            put("schema", "github.operation.v1")
            put("data", payload)
            put("recovery_call", buildJsonObject { put("view_cursor", "capture-$index:0:1536") })
        }
        val receipt = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("phase", "OBSERVED")
            put("source_result_sha256", index.toString(16).padStart(64, '0'))
            put("parent_result_successful", true)
            put("read_response_observations", 1)
            put("mutation_requests", 0)
            put("pagination_progress", pagination)
            put(
                "resource_context",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", repository)
                }
            )
        }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(displayed), false, executionReceipt = receipt)))
    }
}
