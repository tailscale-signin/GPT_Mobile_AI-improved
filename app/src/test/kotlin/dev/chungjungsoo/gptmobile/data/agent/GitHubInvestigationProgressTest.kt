package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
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

class GitHubInvestigationProgressTest {
    @Test fun advancingIncompleteFilePagesDoNotConsumeTheNoProgressAllowance() {
        val progress = GitHubInvestigationProgress("Test all GitHub tools and finish pagination")
        val fixture = GitHubPartialReadProgressTest.Fixture()
        val pages = (1..8).map { number -> fixture.page(number).let { (call, result) -> AgentToolExchange(listOf(call), listOf(result)) } }
        pages.forEach { page ->
            assertTrue(page.results.single().isError)
            assertNull(progress.observe(page))
        }
        repeat(3) { assertNull(progress.observe(pages.last())) }
        assertNotNull("Replaying the same incomplete page still reaches the existing guard", progress.observe(pages.last()))
    }

    @Test fun restoredPartialPageCoverageDoesNotMakeReplayNewProgress() {
        val fixture = GitHubPartialReadProgressTest.Fixture()
        val pages = (1..4).map { number -> fixture.page(number).let { (call, result) -> AgentToolExchange(listOf(call), listOf(result)) } }
        val progress = GitHubInvestigationProgress()
        progress.restore(pages)
        repeat(3) { assertNull(progress.observe(pages.last())) }
        assertNotNull(progress.observe(pages.last()))
        val (call, result) = fixture.page(5)
        assertNull(progress.observe(AgentToolExchange(listOf(call), listOf(result))))
    }

    @Test fun invalidNativeProofCannotResetThePublishedPartialPageCounter() {
        for (kind in listOf("failed_read", "foreign_repository", "foreign_revision", "unbound_progress")) {
            val progress = GitHubInvestigationProgress()
            val fixture = GitHubPartialReadProgressTest.Fixture()
            for (page in 1..4) {
                val (call, original) = fixture.page(page)
                val receipt = original.executionReceipt!!
                val resource = receipt.getValue("resource_context").jsonObject
                val invalid = when (kind) {
                    "failed_read" -> JsonObject(receipt + ("phase" to JsonPrimitive("READ_FAILED")))
                    "foreign_repository" -> JsonObject(receipt + ("resource_context" to JsonObject(resource + ("repo" to JsonPrimitive("different")))))
                    "foreign_revision" -> JsonObject(receipt + ("resource_context" to JsonObject(resource + ("expected_head_sha" to JsonPrimitive("e".repeat(40))))))
                    else -> JsonObject(receipt - "pagination_progress")
                }
                val reason = progress.observe(AgentToolExchange(listOf(call), listOf(original.copy(executionReceipt = invalid))))
                assertFalse("$kind is not a successful native page observation", progress.partialPageAdvanced)
                if (page < 4) assertNull(reason) else assertNotNull(reason)
            }
        }
    }

    @Test fun raisedCountWithoutANewPageCannotResetThePublishedPartialPageCounter() {
        val progress = GitHubInvestigationProgress()
        val (call, original) = GitHubPartialReadProgressTest.Fixture().page(1)
        assertNull(progress.observe(AgentToolExchange(listOf(call), listOf(original))))
        assertTrue(progress.partialPageAdvanced)
        val body = (original.content as ToolResultContent.Json).value.jsonObject
        val coverage = body.getValue("changed_file_coverage").jsonObject
        val pagination = body.getValue("pagination_progress").jsonObject
        for (index in 1..4) {
            val count = 637 + index
            val changedProgress = JsonObject(pagination + ("unique_records_observed" to JsonPrimitive(count)))
            val changed = original.copy(
                content = ToolResultContent.Json(JsonObject(body + mapOf("pagination_progress" to changedProgress, "changed_file_coverage" to JsonObject(coverage + mapOf("observed_unique" to JsonPrimitive(count), "missing" to JsonPrimitive(1087 - count)))))),
                executionReceipt = JsonObject(original.executionReceipt.orEmpty() + ("pagination_progress" to changedProgress))
            )
            val reason = progress.observe(AgentToolExchange(listOf(call), listOf(changed)))
            assertFalse(progress.partialPageAdvanced)
            if (index < 4) assertNull(reason) else assertNotNull(reason)
        }
    }

    private fun exchange(index: Int, failure: Boolean = false): AgentToolExchange {
        val call = ProviderEvent.ToolCall("call-$index", "github_read", buildJsonObject { put("path", "File$index.kt") })
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("source"), failure, errorCode = if (failure) "SAVED_VIEW_UNAVAILABLE" else null)))
    }

    @Test fun expiredRestartGraceDoesNotResetProgressOrExceedItsBound() {
        val progress = GitHubInvestigationProgress()
        val repeated = exchange(0)
        repeat(4) { assertNull(progress.observe(repeated)) }
        assertNotNull(progress.observe(repeated))
        fun restart(index: Int) = ProviderEvent.ToolCall("remote-result-consume-expired-$index", "github_read", JsonObject(emptyMap()))
        assertFalse(progress.claimExpiredRestartGrace(repeated.calls.single()))
        assertFalse(progress.claimExpiredRestartGrace(null))
        repeat(32) { index ->
            val call = restart(index)
            assertTrue(progress.claimExpiredRestartGrace(call))
            assertFalse(progress.claimExpiredRestartGrace(call))
            assertFalse(progress.partialPageAdvanced)
        }
        assertFalse(progress.claimExpiredRestartGrace(restart(32)))
        assertNotNull(progress.observe(repeated))

        val failing = GitHubInvestigationProgress()
        repeat(3) { assertNull(failing.observe(exchange(it, true))) }
        assertTrue(failing.claimExpiredRestartGrace(restart(0)))
        val reason = requireNotNull(failing.observe(exchange(3, true)))
        assertTrue(reason.startsWith("Repeated saved-page failures"))
    }

    @Test fun alternatingSuccessfulReadsDoNotHideRecurringPageFailures() {
        val progress = GitHubInvestigationProgress()
        repeat(6) { assertNull(progress.observe(exchange(it, it % 2 == 0))) }
        assertNotNull(progress.observe(exchange(6, true)))
    }

    @Test fun repeatedReceiptsAreNotNewEvidenceButDifferentReadsAre() {
        val progress = GitHubInvestigationProgress()
        repeat(20) { assertNull(progress.observe(exchange(it))) }
        repeat(3) { assertNull(progress.observe(exchange(19))) }
        assertNotNull(progress.observe(exchange(19)))
    }

    @Test fun ordinaryReadDoesNotRegainProgressAfterLongInvestigation() {
        val progress = GitHubInvestigationProgress()
        val first = exchange(0)
        assertNull(progress.observe(first))
        repeat(300) { assertNull(progress.observe(exchange(it + 1))) }
        repeat(3) { assertNull(progress.observe(first)) }
        assertNotNull("An old read must not acquire new progress when the old window would have evicted it", progress.observe(first))
        assertNull(progress.observe(exchange(301)))
    }

    @Test fun restoredLongHistoryDoesNotRecreditOldRead() {
        val progress = GitHubInvestigationProgress()
        val history = (0..300).map { exchange(it) }
        progress.restore(history)
        repeat(3) { assertNull(progress.observe(history.first())) }
        assertNotNull(progress.observe(history.first()))
    }

    @Test fun observationCapacityDoesNotRenewProgressOrSilentlyDiscardOldIdentities() {
        val progress = GitHubInvestigationProgress()
        repeat(4096) { assertNull(progress.observe(exchange(it))) }
        repeat(3) { assertNull(progress.observe(exchange(4096 + it))) }
        val reason = requireNotNull(progress.observe(exchange(4099)))
        assertTrue(reason.contains("observation inventory is full"))
        assertNotNull(progress.observe(exchange(0)))
    }

    @Test fun distinctNativeSavedPagesAdvanceWhileIdenticalPageReplayStillStalls() {
        val pages = (0 until 6).map { index ->
            val fixture = GitHubSavedPageCapacityTest.Fixture("source-$index")
            val call = requireNotNull(fixture.next(tokens = 3000))
            val result = fixture.read(call)
            assertFalse(result.isError)
            assertFalse(result.dispatched)
            AgentToolExchange(listOf(call), listOf(result))
        }
        assertEquals(6, pages.map { requireNotNull(it.results.single().executionReceipt)["saved_view_source_sha256"] }.toSet().size)
        val progress = GitHubInvestigationProgress()
        pages.forEach { assertNull("Different immutable pages are useful source progress", progress.observe(it)) }
        repeat(3) { assertNull(progress.observe(pages.last())) }
        assertNotNull("The same source and offset still exhaust the stale-read allowance", progress.observe(pages.last()))
    }

    @Test fun unchangedLiveStatusStillStallsDespiteNewReceiptHashes() {
        fun status(index: Int): AgentToolExchange {
            val call = ProviderEvent.ToolCall(
                "status-$index",
                "github_context",
                buildJsonObject {
                    put("action", "status")
                    put("owner", "owner")
                    put("repo", "repo")
                }
            )
            val data = buildJsonObject {
                put("open_issue_count", 3)
                put("observed_at_ms", index)
            }
            val receipt = buildJsonObject { put("source_result_sha256", index.toString(16).padStart(64, '0')) }
            return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(data), false, executionReceipt = receipt)))
        }
        val progress = GitHubInvestigationProgress()
        repeat(4) { assertNull(progress.observe(status(it))) }
        assertNotNull(progress.observe(status(4)))
    }

    @Test fun independentNativeSavedPagesRemainProgressWithoutRenewingAnUnchangedPage() {
        val progress = GitHubInvestigationProgress()
        val pages = (0 until 6).map { index ->
            val views = GitHubResultViews(pageBytes = 8192)
            val source = views.present(
                "scope",
                "github_context",
                "github_context",
                AgentToolResult("source-$index", ToolResultContent.Json(buildJsonObject { put("body", "retained source ".repeat(600) + index) }), false),
                buildJsonObject { put("action", "status") }
            )
            val recipe = (source.content as ToolResultContent.Json).value.jsonObject.getValue("recovery_call").jsonObject
            val call = ProviderEvent.ToolCall("page-$index", "github_context", recipe.getValue("arguments").jsonObject)
            val result = views.read("scope", "github_context", call.name, call.arguments.getValue("view_cursor").jsonPrimitive.content, call.callId)
            assertTrue(!result.isError && !result.dispatched)
            assertTrue(result.executionReceipt?.get("saved_view_source_sha256") != null)
            AgentToolExchange(listOf(call), listOf(result))
        }
        pages.forEach { assertNull("A distinct retained source is new evidence", progress.observe(it)) }
        repeat(3) { assertNull(progress.observe(pages.last())) }
        assertNotNull("The same source interval must still reach the no-progress guard", progress.observe(pages.last()))
    }

    @Test fun repeatedPageFailureCanReplanOnceWithoutRemovingUntriedCiReads() {
        val progress = GitHubInvestigationProgress()
        val failed = (1..3).map { exchange(it, true) }
        failed.forEach(progress::observe)
        val replan = progress.replan(failed, listOf(GitHubOperationTool.definition("github_ci")))
        assertNotNull(replan)
        assertTrue(requireNotNull(replan).contains("github_ci action=runs"))
        assertTrue(replan.contains("or repeat a write", ignoreCase = true))
        repeat(3) { assertNull(progress.observe(exchange(10 + it, true))) }
        assertNotNull(progress.observe(exchange(20, true)))
        assertNull(progress.replan(failed, listOf(GitHubOperationTool.definition("github_ci"))))
    }

    @Test fun noAuthorizedAlternativeDoesNotRenewTheLoop() {
        val progress = GitHubInvestigationProgress()
        assertNull(progress.replan(listOf(exchange(1, true)), emptyList()))
        assertNull(progress.replan(listOf(exchange(1, true)), listOf(GitHubOperationTool.definition("github_write"))))
    }

    @Test fun theFirstSuccessfulRecoveryOfAFailedReadIsNewEvidence() {
        val progress = GitHubInvestigationProgress()
        repeat(3) { assertNull(progress.observe(exchange(it, true))) }
        assertNull(progress.observe(exchange(2)))
        repeat(3) { assertNull(progress.observe(exchange(2))) }
        assertNotNull(progress.observe(exchange(2)))
    }

    private fun resolved(index: Int, connection: String = "github_api", repository: String = "repo", head: String = "a".repeat(40), tree: String = "b".repeat(40)): AgentToolExchange {
        val name = if (index % 2 == 0) "github_context__$connection" else "github_context_inspect__$connection"
        val call = ProviderEvent.ToolCall(
            "resolve-$index",
            name,
            buildJsonObject {
                put("action", "resolve")
                put(if (index % 2 == 0) "ref" else "branch", "main")
                put("verify_live", index % 2 == 0)
                put("response_detail", if (index % 3 == 0) "full" else "compact")
            }
        )
        val data = buildJsonObject {
            put("owner", "owner")
            put("repo", repository)
            put("ref", "main")
            put("commit_sha", head)
            put("tree_sha", tree)
            put("observation_sequence", index)
        }
        val receipt = buildJsonObject { put("source_result_sha256", index.toString(16).padStart(64, '0')) }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(data), false, executionReceipt = receipt)))
    }

    @Test fun sameResolvedRevisionCannotRenewProgressThroughNewReceiptsAliasesOrDisplayOptions() {
        val progress = GitHubInvestigationProgress()
        repeat(4) { assertNull(progress.observe(resolved(it))) }
        assertNotNull(progress.observe(resolved(4)))
    }

    @Test fun resolvedRevisionIsNotRecreditedAfterOrdinaryObservationEviction() {
        val progress = GitHubInvestigationProgress()
        assertNull(progress.observe(resolved(0)))
        repeat(300) { assertNull(progress.observe(exchange(it + 100))) }
        repeat(3) { assertNull(progress.observe(resolved(it + 1))) }
        assertNotNull(progress.observe(resolved(4)))
        assertNull(progress.observe(resolved(5, head = "c".repeat(40))))
    }

    @Test fun changedSourceRepositoryAndConnectionRemainIndependentProgress() {
        val progress = GitHubInvestigationProgress()
        repeat(4) { assertNull(progress.observe(resolved(it))) }
        assertNull(progress.observe(resolved(4, head = "c".repeat(40))))
        repeat(3) { assertNull(progress.observe(resolved(5 + it, head = "c".repeat(40)))) }
        assertNull(progress.observe(resolved(8, repository = "another", head = "c".repeat(40))))
        repeat(3) { assertNull(progress.observe(resolved(9 + it, repository = "another", head = "c".repeat(40)))) }
        assertNull(progress.observe(resolved(12, connection = "other", repository = "another", head = "c".repeat(40))))
        assertNull(progress.observe(resolved(13, connection = "other", repository = "another", head = "c".repeat(40), tree = "d".repeat(40))))
    }

    @Test fun replanDoesNotTreatAnInspectAliasAsAnUnreadResolveAction() {
        val progress = GitHubInvestigationProgress()
        val replan = requireNotNull(progress.replan(listOf(resolved(0)), listOf(GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__github_api"))))
        assertTrue(!replan.contains("action=resolve"))
        assertTrue(replan.contains("action=checks"))
    }
    private fun search(index: Int, path: String? = null, line: Int = 1): AgentToolExchange {
        val call = ProviderEvent.ToolCall(
            "search-$index",
            "github_search__github_api",
            buildJsonObject {
                put("owner", "owner")
                put("repo", "repo")
                put("query", "TODO")
                put("index_cursor", index * 10)
            }
        )
        val result = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put("interval_end", (index + 1) * 10)
            put(
                "items",
                kotlinx.serialization.json.JsonArray(
                    if (path == null) {
                        emptyList()
                    } else {
                        listOf(
                            buildJsonObject {
                                put("path", path)
                                put("sha", "b".repeat(40))
                                put(
                                    "matches",
                                    kotlinx.serialization.json.JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put("line", line)
                                                put("text", "TODO repair")
                                            }
                                        )
                                    )
                                )
                            }
                        )
                    }
                )
            )
        }
        val receipt = buildJsonObject { put("source_result_sha256", index.toString(16).padStart(64, '0')) }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(result), false, executionReceipt = receipt)))
    }

    @Test fun advancingEmptySearchCursorsAndResponseDigestsDoNotConcealNoSourceProgress() {
        val progress = GitHubInvestigationProgress()
        repeat(3) { assertNull(progress.observe(search(it))) }
        assertNotNull(progress.observe(search(3)))
    }

    @Test fun newSearchMatchesRemainUsefulButRepeatedSourceCannotResetTheGuard() {
        val progress = GitHubInvestigationProgress()
        repeat(10) { assertNull(progress.observe(search(it, "src/Repair.kt", it + 1))) }
        repeat(3) { assertNull(progress.observe(search(10 + it, "src/Repair.kt", 10))) }
        assertNotNull(progress.observe(search(13, "src/Repair.kt", 10)))
    }

    @Test fun oldSearchMatchDoesNotRegainProgressAfterLongSourceTraversal() {
        val progress = GitHubInvestigationProgress()
        val first = search(0, "src/Repair.kt", 1)
        assertNull(progress.observe(first))
        repeat(300) { assertNull(progress.observe(search(it + 1, "src/Repair.kt", it + 2))) }
        repeat(3) { assertNull(progress.observe(first)) }
        assertNotNull(progress.observe(first))
        assertNull(progress.observe(search(301, "src/Repair.kt", 302)))
    }

    @Test fun exhaustiveSearchConsumesOnlyExactIssuedFrontiersWithoutResettingSourceStaleness() {
        val progress = GitHubInvestigationProgress("Find every TODO in this repository")
        repeat(6) { assertNull(progress.observe(nativeSearch(it))) }
        // A completed required search is an allowed coverage result, but does not
        // refresh the source counter or authorize replay of its final interval.
        assertNotNull(progress.observe(nativeSearch(5)))
    }

    @Test fun broadAuditCannotEvadeTheGuardWithNewQueriesOrUnrelatedInstructionScope() {
        val changedQueries = GitHubInvestigationProgress("Examine all issues and bugs")
        repeat(3) { assertNull(changedQueries.observe(nativeSearch(0, "needle-$it"))) }
        assertNotNull(changedQueries.observe(nativeSearch(0, "needle-3")))
        val instructions = GitHubInvestigationProgress("Read all repository instructions")
        repeat(3) { assertNull(instructions.observe(nativeSearch(it))) }
        assertNotNull(instructions.observe(nativeSearch(3)))
    }

    @Test fun replayingAnEarlierFrontierCannotReissueItsConsumedExhaustiveSearchAllowance() {
        val progress = GitHubInvestigationProgress("Find every TODO in this repository")
        assertNull(progress.observe(nativeSearch(0)))
        assertNull(progress.observe(nativeSearch(1)))
        assertNull(progress.observe(nativeSearch(0)))
        assertNotNull(progress.observe(nativeSearch(1)))
    }

    private fun nativeSearch(index: Int, query: String = "TODO"): AgentToolExchange {
        val arguments = buildJsonObject {
            put("owner", "owner")
            put("repo", "repo")
            put("query", query)
            put("index_cursor", index * 10)
            if (index > 0) {
                put("commit_sha", "a".repeat(40))
                put("search_id", "c".repeat(64))
            }
        }
        val call = ProviderEvent.ToolCall("native-$index-$query", "github_search__github_api", arguments)
        val data = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put("search_id", "c".repeat(64))
            put("interval_start", index * 10)
            put("interval_end", (index + 1) * 10)
            put("total_candidate_files", 60)
            put("has_more", index < 5)
            put("complete", index == 5)
            put("items", kotlinx.serialization.json.JsonArray(emptyList()))
        }
        val recipe = buildJsonObject {
            put("tool", call.name)
            put("arguments", JsonObject(arguments + mapOf("commit_sha" to data.getValue("commit_sha"), "search_id" to data.getValue("search_id"), "index_cursor" to data.getValue("interval_end"))))
        }
        val frontier = requireNotNull(dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier.capture(call.name, arguments, data, listOf(recipe)))
        val execution = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("resolved_arguments", JsonObject(arguments + ("action" to JsonPrimitive("search_repository"))))
            put(
                "resource_context",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                }
            )
            put("search_frontier", frontier)
            put("source_result_sha256", index.toString(16).padStart(64, '0'))
        }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Json(data), false, executionReceipt = execution)))
    }
}
