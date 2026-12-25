package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolObservationRetention
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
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
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPaginationBoundaryTest {
    @Test fun overlappingRunPagesRemainIncompleteUntilOneIndependentLiveTraversal() {
        val boundary = GitHubPaginationBoundary()
        val initial = json("""{"action":"list_workflow_runs","owner":"o","repo":"r","branch":"work","page":1,"per_page":10}""")
        val second = JsonObject(initial + ("page" to JsonPrimitive(2)))
        fun body(ids: IntRange, more: Boolean) = buildJsonObject {
            put("total_count", 12)
            put("has_more", more)
            put("workflow_runs", JsonArray(ids.map { buildJsonObject { put("id", it) } }))
        }
        boundary.assessPage("github_ci", initial, body(1..10, true))
        val observed = boundary.assessPage("github_ci", second, body(10..11, false))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", observed.errorCode)
        val progress = observed.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(11), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(false), progress["complete"])
        val failed = buildJsonObject {
            put("trusted", true)
            put("dispatched", true)
            put("success", false)
            put("tool", "github_ci")
            put("binding", "account")
            put("repository", "o/r")
            put("error_code", "GITHUB_PAGINATION_INCOMPLETE")
            put("arguments", JsonObject(second + ("action" to JsonPrimitive("runs"))))
            put("result", observed.data)
        }
        val correction = requireNotNull(dev.chungjungsoo.gptmobile.data.github.GitHubPaginationConformance.overlappingRunRefresh(failed)).getValue("arguments").jsonObject
        assertEquals(JsonPrimitive(true), correction["verify_live"])
        assertEquals(JsonPrimitive("work"), correction["branch"])
        assertEquals(JsonPrimitive(1), correction["page"])
        assertEquals(JsonPrimitive(100), correction["per_page"])
        for (change in listOf("trusted" to JsonPrimitive(false), "shared_result" to JsonPrimitive(true), "arguments" to correction, "tool" to JsonPrimitive("github_write"))) {
            assertEquals(null, dev.chungjungsoo.gptmobile.data.github.GitHubPaginationConformance.overlappingRunRefresh(JsonObject(failed + change)))
        }
        val full = boundary.assessPage("github_ci", JsonObject(correction + ("action" to JsonPrimitive("list_workflow_runs"))), body(1..12, false))
        assertEquals(null, full.errorCode)
        assertEquals(JsonPrimitive(true), full.data.getValue("pagination_progress").jsonObject["complete"])
    }

    @Test fun checkContinuationPreservesCoverageWhenItAddsAnExplicitRef() {
        val sha = "a".repeat(40)
        val first = json("""{"action":"get_commit_status_summary","owner":"o","repo":"r","commit_sha":"$sha","verify_live":true}""")
        val next = json("""{"action":"get_commit_status_summary","owner":"O","repo":"R","commit_sha":"$sha","ref":"$sha","per_page":100,"page":2}""")
        val boundary = GitHubPaginationBoundary()
        assertEquals(boundary.checkpointKey("github_context", first), boundary.checkpointKey("github_context", next))
        val initial = boundary.preparePage("github_context", first)
        val pageOne = json("""{"commit_sha":"$sha","check_details":{"total_count":2,"check_runs":[{"id":1}]},"has_more":true}""")
        assertEquals(null, boundary.assessPage("github_context", first, pageOne, initial.observation).errorCode)

        val otherSha = "b".repeat(40)
        val wrong = boundary.preparePage("github_context", next)
        val mismatched = json("""{"commit_sha":"$otherSha","check_details":{"total_count":2,"check_runs":[{"id":2}]},"has_more":false}""")
        val rejected = boundary.assessPage("github_context", next, mismatched, wrong.observation)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", rejected.errorCode)
        assertEquals(JsonPrimitive("CHECK_TARGET_MISMATCH"), rejected.data["reason"])

        val continuation = boundary.preparePage("github_context", next)
        val pageTwo = json("""{"commit_sha":"$sha","check_details":{"total_count":2,"check_runs":[{"id":2}]},"has_more":false}""")
        val complete = boundary.assessPage("github_context", next, pageTwo, continuation.observation)
        assertEquals(null, complete.errorCode)
        assertEquals(JsonPrimitive(true), complete.data["complete"])
    }

    @Test fun checksAndCommitStatusesNeedSeparateCoverageEvenWhenIdsCoincide() {
        val args = json("""{"action":"checks","page":1}""")
        val both = json("""{"check_details":{"total_count":1,"check_runs":[{"id":7}]},"status_details":{"total_count":1,"statuses":[{"id":7}]},"has_more":false}""")
        val complete = GitHubPaginationBoundary().assessPage("github_context", args, both)
        assertEquals(JsonPrimitive(true), complete.data["complete"])
        assertEquals(JsonPrimitive(2), complete.data.getValue("pagination_progress").jsonObject["unique_records_observed"])

        val missing = json("""{"check_details":{"total_count":1,"check_runs":[{"id":7}]},"status_details":{"total_count":1,"statuses":[]},"has_more":false}""")
        val incomplete = GitHubPaginationBoundary().assessPage("github_context", args, missing)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", incomplete.errorCode)
        assertEquals(JsonPrimitive(false), incomplete.data["complete"])
    }

    @Test fun duplicateTerminalCheckPageRequiresFreshCoverageAtTheSameCommit() {
        val sha = "a".repeat(40)
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"checks","commit_sha":"$sha","page":$page}""")
        fun result(more: Boolean) = json("""{"commit_sha":"$sha","check_details":{"total_count":2,"check_runs":[{"id":1}]},"has_more":$more}""")
        assertEquals(null, boundary.assessPage("github_context", args(1), result(true)).errorCode)
        val terminal = boundary.assessPage("github_context", args(2), result(false))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", terminal.errorCode)
        assertEquals(JsonPrimitive(false), terminal.data["complete"])
        assertEquals(JsonPrimitive("REMOTE_SOURCE_CHANGED"), terminal.data["reason"])
        assertEquals(sha, dev.chungjungsoo.gptmobile.data.github.GitHubStatusEvidence.changedCheckHead(args(2), terminal.data))
    }

    @Test fun expiredIssueInventoryStopsItsOpaqueContinuationBeforeDispatch() {
        var now = 0L
        val boundary = GitHubPaginationBoundary { now }
        val first = json("""{"action":"list_issues","owner":"o","repo":"r","state":"all","page":1}""")
        val second = json("""{"action":"list_issues","owner":"o","repo":"r","state":"all","page":2,"after":"scope:2:cursor"}""")
        val page = json("""{"items":[{"id":1}],"total_count":2959,"has_more":true}""")
        val started = boundary.preparePage("github_issue", first)
        assertEquals(null, boundary.assessPage("github_issue", first, page, started.observation).errorCode)
        now = 300_000_000_000L
        val admitted = boundary.preparePage("github_issue", second)
        assertTrue(admitted.observation != null)
        now++
        val late = boundary.assessPage("github_issue", second, page, admitted.observation)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", late.errorCode)
        assertEquals(JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED"), late.data["reason"])
        assertEquals(JsonPrimitive(false), late.data["has_more"])
        assertEquals(null, boundary.checkpoint("github_issue", second, late.data))
        repeat(2) {
            val stop = boundary.preparePage("github_issue", second)
            assertEquals(null, stop.observation)
            assertEquals(1, stop.completedPage)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", stop.errorCode)
            assertTrue(stop.checkpointExpired)
        }
        val refresh = JsonObject(first + ("verify_live" to JsonPrimitive(true)))
        val restarted = boundary.preparePage("github_issue", refresh)
        assertTrue(restarted.observation != null)
        assertEquals(null, boundary.assessPage("github_issue", refresh, page, restarted.observation).errorCode)
        assertTrue(boundary.preparePage("github_issue", second).observation != null)
    }

    @Test fun repeatedOpaqueCursorStopsBeforeAnotherRequestAndCancelledReadsCanResume() {
        var now = 0L
        val boundary = GitHubPaginationBoundary { now }
        fun args(page: Int, cursor: String) = json("""{"action":"list_issues","owner":"o","repo":"r","page":$page,"per_page":1,"after":"scope:$page:$cursor"}""")
        fun result(id: Int) = json("""{"items":[{"id":$id}],"has_more":true}""")
        val second = args(2, "cursor-a")
        val cancelled = boundary.preparePage("github_issue", second)
        boundary.cancelPage(cancelled.observation)
        assertEquals(null, boundary.preparePage("github_issue", second).errorCode)
        boundary.assessPage("github_issue", second, result(2))
        boundary.assessPage("github_issue", args(3, "cursor-b"), result(3))
        val repeated = boundary.preparePage("github_issue", args(4, "cursor-a"))
        assertEquals("GITHUB_PAGINATION_STALLED", repeated.errorCode)
        assertEquals(null, repeated.observation)
        now = 300_000_000_001L
        val resumed = boundary.preparePage("github_issue", args(4, "cursor-a"))
        assertEquals(null, resumed.errorCode)
        assertTrue(resumed.observation != null)
    }

    @Test fun traversalPageLimitStopsBeforeDispatchAndRetainsIncompleteCoverage() {
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"list_branches","page":$page,"per_page":1}""")
        for (page in 1..dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.MAX_COVERAGE_PAGES) {
            boundary.assessPage("github_context", args(page), json("""{"items":[{"name":"branch-$page"}],"has_more":true}"""))
        }
        val stopped = boundary.preparePage("github_context", args(513))
        assertEquals("GITHUB_PAGINATION_LIMIT", stopped.errorCode)
        assertEquals(512, stopped.completedPage)
        assertEquals(null, stopped.observation)
        assertEquals(null, boundary.preparePage("github_context", args(512)).errorCode)
    }

    @Test fun partialUpstreamSearchCannotBecomeCompleteWhenTheReturnedCountMatches() {
        for ((tool, action) in listOf("github_context" to "search_commits", "github_context" to "search_repositories", "github_search" to "search_issues")) {
            val boundary = GitHubPaginationBoundary()
            fun args(page: Int) = json("""{"action":"$action","query":"fix","page":$page}""")
            val partial = json("""{"items":[{"id":1}],"incomplete_results":true,"total_count":2,"has_more":true}""")
            val terminal = json("""{"items":[{"id":2}],"incomplete_results":false,"total_count":2,"has_more":false}""")
            assertEquals(null, boundary.assessPage(tool, args(1), partial).errorCode)
            val end = boundary.assessPage(tool, args(2), terminal)
            assertEquals(action, "GITHUB_PAGINATION_INCOMPLETE", end.errorCode)
            assertEquals(JsonPrimitive(false), end.data["complete"])
            val empty = json("""{"total_count":0,"incomplete_results":true,"has_more":false}""")
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", GitHubPaginationBoundary().assessPage(tool, args(1), empty).errorCode)
            for (unknown in listOf("""{"total_count":0,"has_more":false,"items":[]}""", """{"total_count":0,"has_more":false,"items":[],"incomplete_results":null}""")) {
                assertEquals("GITHUB_PAGINATION_INCOMPLETE", GitHubPaginationBoundary().assessPage(tool, args(1), json(unknown)).errorCode)
            }
            val full = json("""{"items":[{"id":1}],"incomplete_results":false,"total_count":1,"has_more":false}""")
            assertEquals(JsonPrimitive(true), GitHubPaginationBoundary().assessPage(tool, args(1), full).data["complete"])
        }
    }

    @Test fun copilotTaskContinuationDispatchesTheSecondTaskPageOnTheOriginalConnection() = runBlocking {
        val received = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                received += arguments
                val more = received.size == 1
                return AgentToolResult(callId, ToolResultContent.Json(json("""{"tasks":[{"id":"task-${received.size}"}],"has_more":$more}""")), false)
            }
        }
        val tool = GitHubOperationTool("github_pr", backend, "task-list", "github_pr__one")
        val request = json("""{"action":"copilot_tasks","per_page":1}""")
        val first = tool.execute("first", request)
        val call = (first.content as ToolResultContent.Json).value.jsonObject.getValue("continuation_call").jsonObject
        assertEquals(JsonPrimitive("github_pr__one"), call["tool"])
        val next = call.getValue("arguments").jsonObject
        assertEquals(json("""{"action":"copilot_tasks","per_page":1,"page":2}"""), next)
        assertFalse(tool.execute("next", next).isError)
        assertEquals(next, received.last())
    }

    @Test fun emptyCopilotTaskListCompletesWithoutCreatingOrInventingATask() {
        val args = json("""{"action":"copilot_tasks","page":1,"per_page":30}""")
        val result = GitHubPaginationBoundary().assessPage("github_pr", args, json("""{"tasks":[],"has_more":false}"""))
        assertEquals(null, result.errorCode)
        assertEquals(JsonArray(emptyList()), result.data["tasks"])
        assertEquals(JsonPrimitive(true), result.data["complete"])
        assertEquals(JsonPrimitive(0), result.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun copilotTaskCoverageRejectsMissingMalformedAndUnrelatedCollections() {
        val args = json("""{"action":"copilot_tasks","page":1,"per_page":30}""")
        for (value in listOf(
            """{"has_more":false}""",
            """{"tasks":{},"has_more":false,"total_count":0}""",
            """{"items":[],"has_more":false,"total_count":0}""",
            """{"tasks":[null],"has_more":false}""",
            """{"tasks":[{}],"has_more":false}""",
            """{"tasks":[{"id":12}],"has_more":false}"""
        )) {
            val result = GitHubPaginationBoundary().assessPage("github_pr", args, json(value))
            assertEquals(value, "GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
            assertEquals(JsonPrimitive(false), result.data["complete"])
        }
        val unrelated = GitHubPaginationBoundary().assessPage("github_pr", json("""{"action":"list_pull_requests"}"""), json("""{"tasks":[],"has_more":false}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", unrelated.errorCode)
    }

    @Test fun copilotTaskPagesRetainUniqueIdsAndRequireAllPages() {
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"copilot_tasks","page":$page,"per_page":1}""")
        boundary.assessPage("github_pr", args(1), json("""{"tasks":[{"id":"task-1"}],"has_more":true}"""))
        val duplicate = boundary.assessPage("github_pr", args(2), json("""{"tasks":[{"id":"task-1"}],"has_more":false}"""))
        assertEquals("GITHUB_PAGINATION_STALLED", duplicate.errorCode)
        assertEquals(JsonArray(emptyList()), duplicate.data["tasks"])
        val complete = GitHubPaginationBoundary()
        complete.assessPage("github_pr", args(1), json("""{"tasks":[{"id":"task-1"}],"has_more":true}"""))
        val emptyTerminal = complete.assessPage("github_pr", args(2), json("""{"tasks":[],"has_more":false}"""))
        assertEquals(null, emptyTerminal.errorCode)
        assertEquals(JsonPrimitive(true), emptyTerminal.data["complete"])
        assertEquals(JsonPrimitive(1), emptyTerminal.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun sparseBranchInventoryIdentifiesTheFirstMissingPage() {
        val boundary = GitHubPaginationBoundary()
        fun read(page: Int, more: Boolean): GitHubPaginationBoundary.Assessment {
            val args = json("""{"action":"list_branches","page":$page,"per_page":100}""")
            return boundary.assessPage("github_context", args, json("""{"has_more":$more,"items":[{"name":"branch-$page"}]}"""))
        }
        read(1, true)
        read(2, true)
        val last = read(61, false)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", last.errorCode)
        assertEquals(JsonPrimitive(3), last.data.getValue("pagination_progress").jsonObject["first_unobserved_page"])
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun sparseTerminalInventoryNamesTheMissingPageAndPreservesItDuringRepair() {
        val boundary = GitHubPaginationBoundary()
        fun args(n: Int) = json("""{"action":"list_pull_requests","state":"all","per_page":100,"page":$n}""")
        fun result(n: Int, more: Boolean) = json("""{"items":[{"id":$n}],"has_more":$more}""")
        val sparse = boundary.assessPage("github_pr", args(3), result(3, false))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", sparse.errorCode)
        assertEquals(JsonPrimitive(1), sparse.data.getValue("pagination_progress").jsonObject["first_unobserved_page"])
        assertEquals(null, boundary.completedPage("github_pr", args(1)))
        val first = boundary.assessPage("github_pr", args(1), result(1, true))
        assertEquals(2, (first.data.getValue("pagination_progress").jsonObject["remote_pages_observed"] as JsonArray).size)
        boundary.assessPage("github_pr", args(2), result(2, true))
        assertEquals(null, boundary.assessPage("github_pr", args(3), result(3, false)).errorCode)
    }

    @Test fun fillingAnEarlierGapDetectsOverlapWithALaterObservedPage() {
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"list_pull_requests","state":"all","per_page":100,"page":$page}""")
        fun rows(id: Int, more: Boolean) = json("""{"items":[{"id":$id}],"has_more":$more}""")
        boundary.assessPage("github_pr", args(2), rows(42, true))
        boundary.assessPage("github_pr", args(3), rows(43, false))
        boundary.completedPage("github_pr", args(1))
        val overlap = boundary.assessPage("github_pr", args(1), rows(42, true))
        assertEquals(JsonPrimitive(true), overlap.data.getValue("pagination_progress").jsonObject["upstream_changed_during_traversal"])
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", boundary.assessPage("github_pr", args(3), rows(43, false)).errorCode)
    }

    @Test fun commitHistoryUsesTheObservedRevisionAcrossIssuedPagesAndFreshReads() {
        val boundary = GitHubPaginationBoundary()
        val head = "a".repeat(40)
        val moved = "b".repeat(40)
        val first = json("""{"action":"list_commits","owner":"O","repo":"R","ref":"main"}""")
        fun next(sha: String, page: Int) =
            json("""{"action":"list_commits","owner":"o","repo":"r","ref":"$sha","commit_sha":"$sha","per_page":30,"page":$page}""")
        fun result(sha: String, id: Int, more: Boolean) =
            json("""{"commit_sha":"$sha","items":[{"sha":"row-$id"}],"has_more":$more}""")

        boundary.assessPage("github_context", first, result(head, 1, true))
        val second = boundary.assessPage("github_context", next(head, 2), result(head, 2, false))
        assertEquals(null, second.errorCode)
        assertEquals(JsonPrimitive(2), second.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(2, boundary.completedPage("github_context", next(head, 3)))

        val foreign = boundary.assessPage("github_context", next(moved, 2), result(moved, 3, false))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", foreign.errorCode)
        val firstAgain = boundary.assessPage("github_context", first, result(head, 4, true))
        assertEquals(JsonPrimitive(1), firstAgain.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(null, boundary.completedPage("github_context", next(head, 3)))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", boundary.assessPage("github_context", next(head, 3), result(head, 5, false)).errorCode)
    }

    @Test fun pullRequestListDefaultsMatchItsIssuedContinuationButDifferentFiltersStaySeparate() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"list_pull_requests","owner":"o","repo":"r"}""")
        fun next(state: String, size: Int) =
            json("""{"action":"list_pull_requests","owner":"o","repo":"r","state":"$state","per_page":$size,"page":2}""")
        val last = json("""{"pull_requests":[{"number":21}],"has_more":false}""")
        boundary.assessPage("github_pr", first, json("""{"pull_requests":[{"number":1}],"has_more":true}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", boundary.assessPage("github_pr", next("open", 20), last).errorCode)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", boundary.assessPage("github_pr", next("all", 50), last).errorCode)
        assertEquals(null, boundary.assessPage("github_pr", next("all", 20), last).errorCode)
    }

    @Test fun branchPageCannotCountTheSameNameAgainWhenItsHeadMoves() {
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"list_branches","owner":"o","repo":"r","page":$page,"per_page":1}""")
        fun result(sha: String, more: Boolean) = json("""{"items":[{"name":"main","commit":{"sha":"$sha"}}],"has_more":$more}""")
        boundary.assessPage("github_context", args(1), result("old", true))
        val repeated = boundary.assessPage("github_context", args(2), result("new", false))
        assertEquals("GITHUB_PAGINATION_STALLED", repeated.errorCode)
        assertEquals(JsonPrimitive(1), repeated.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun overlappingMutableListPagesCannotCertifyCoverageWithoutATotal() {
        for ((operation, action, field) in listOf(
            Triple("github_context", "list_branches", "items"),
            Triple("github_pr", "list_pull_requests", "pull_requests")
        )) {
            val boundary = GitHubPaginationBoundary()
            fun args(page: Int) = json("""{"action":"$action","owner":"o","repo":"r","page":$page,"per_page":2}""")
            fun page(first: Int, last: Int, more: Boolean) = json(
                """{"$field":[{"name":"b$first","number":$first},{"name":"b$last","number":$last}],"has_more":$more}"""
            )
            boundary.assessPage(operation, args(1), page(1, 2, true))
            boundary.assessPage(operation, args(2), page(2, 3, true))
            val terminal = boundary.assessPage(operation, args(3), page(4, 5, false))
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", terminal.errorCode)
            assertEquals(JsonPrimitive(true), terminal.data.getValue("pagination_progress").jsonObject["upstream_changed_during_traversal"])
        }
    }

    @Test fun singletonContextsPreserveNestedExpansionWithoutRemotePagination() {
        val boundary = GitHubPaginationBoundary()
        val source = json("""{"has_more":true,"pull_request":{"number":1349},"branch":{"name":"main"}}""")
        for ((operation, action) in listOf(
            "github_pr" to "pr_context",
            "github_context" to "get_commit_detail",
            "github_context" to "branch_dependencies"
        )) {
            val args = json("""{"action":"$action","verify_live":true}""")
            assertFalse(boundary.expectsNumberedRemotePage(operation, args))
            val result = boundary.assessPage(operation, args, source)
            assertEquals(null, result.errorCode)
            assertEquals(source, result.data)
            assertFalse(result.data.containsKey("pagination_progress"))
            assertEquals(null, boundary.completedPage(operation, json("""{"action":"$action","page":2}""")))
        }
        assertTrue(boundary.expectsNumberedRemotePage("github_ci", json("""{"action":"runs"}""")))
        val invalid = boundary.assessPage("github_ci", json("""{"action":"runs"}"""), json("""{"has_more":true,"total_count":1}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", invalid.errorCode)
    }

    @Test fun requestedPrFilesCannotReportAnEmptyTerminalPageWith82ChangedFiles() {
        val boundary = GitHubPaginationBoundary()
        for (page in listOf(1, 3)) {
            val arguments = json("""{"action":"pr_context","pull_number":1534,"page":$page,"verify_live":true}""")
            val output = json(
                """{"files_total":82,"files_included":true,"files_returned":0,"files":[],"page":$page,"has_more":false,"files_continuation":{"page":4}}"""
            )
            val assessed = boundary.assessPage("github_pr", arguments, output)
            assertEquals("GITHUB_PAGINATION_INCOMPLETE", assessed.errorCode)
            assertEquals(JsonPrimitive("MISSING_REMOTE_RECORD_COLLECTION"), assessed.data["reason"])
            assertEquals(JsonPrimitive(false), assessed.data["complete"])
            assertFalse(assessed.data.containsKey("files_continuation"))
            assertEquals(
                JsonPrimitive("NOT_MEASURED"),
                assessed.data.getValue("pagination_progress").jsonObject["acceptance_status"]
            )
        }
    }

    @Test fun skippedPrFilesAndActuallyEmptyReviewsStayDistinctFromMissingRequestedFiles() {
        val boundary = GitHubPaginationBoundary()
        val pr = json("""{"action":"pr_context","pull_number":1534,"page":1}""")
        val omitted = json("""{"files_total":82,"files_included":false,"files":[],"has_more":false}""")
        val omittedResult = boundary.assessPage("github_pr", pr, omitted)
        assertEquals(null, omittedResult.errorCode)
        assertEquals(omitted, omittedResult.data)
        assertFalse(omittedResult.data.containsKey("pagination_progress"))

        val genuinelyEmpty = json(
            """{"files_total":0,"files_included":true,"files_returned":0,"files":[],"page":1,"has_more":false}"""
        )
        assertEquals(null, boundary.assessPage("github_pr", pr, genuinelyEmpty).errorCode)

        val reviewArgs = json("""{"action":"pull_request_reviews","pull_number":1534,"page":1}""")
        val emptyReviews = boundary.assessPage(
            "github_pr",
            reviewArgs,
            json("""{"reviews":[],"returned":0,"has_more":false}""")
        )
        assertEquals(null, emptyReviews.errorCode)
        val progress = emptyReviews.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(0), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), progress["acceptance_status"])

        val missingReviews = GitHubPaginationBoundary().assessPage(
            "github_pr",
            reviewArgs,
            json("""{"has_more":false,"total_count":1}""")
        )
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missingReviews.errorCode)
        assertEquals(JsonPrimitive("MISSING_REMOTE_RECORD_COLLECTION"), missingReviews.data["reason"])
    }

    @Test fun populatedLastPrFilePageIsAcceptedWithoutClaimingAllPagesOrTestsPassed() {
        val args = json("""{"action":"pr_context","pull_number":1534,"page":3,"verify_live":true}""")
        val rows = (61..82).joinToString(",") { """{"filename":"file$it"}""" }
        val result = json(
            """{"files_total":82,"files_included":true,"files_returned":22,"files":[$rows],"page":3,"has_more":false}"""
        )
        val assessment = GitHubPaginationBoundary().assessPage("github_pr", args, result)
        assertEquals(null, assessment.errorCode)
        assertEquals(result, assessment.data)
        assertFalse(assessment.data.containsKey("pagination_progress"))
    }

    @Test fun recoveryEvidenceIsCountedByRetainedHandleAcrossPages() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"recovery_context","page":1}""")
        val second = json("""{"action":"recovery_context","page":2}""")
        val pageOne = json("""{"evidence":[{"evidence_id":"a","available":false}],"upstream_record_ids":["a"],"total_count":2,"has_more":true}""")
        val pageTwo = json("""{"evidence":[{"evidence_id":"b","available":true}],"upstream_record_ids":["b"],"total_count":2,"has_more":false}""")
        assertEquals(null, boundary.assessPage("github_context", first, pageOne).errorCode)
        val result = boundary.assessPage("github_context", second, pageTwo)
        assertEquals(null, result.errorCode)
        assertEquals(JsonPrimitive(2), result.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(JsonPrimitive(true), result.data.getValue("pagination_progress").jsonObject["complete"])
    }

    @Test fun singletonPrContextDoesNotInventASyntheticSecondRemotePage() = runBlocking {
        var dispatched = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                dispatched++
                return AgentToolResult(callId, ToolResultContent.Json(json("""{"has_more":true,"pull_request":{"number":1349}}""")), false)
            }
        }
        val tool = GitHubOperationTool("github_pr", backend, "single-pr-context")
        val result = tool.execute("single", json("""{"action":"context","pull_number":1349}"""))
        assertFalse(result.toString(), result.isError)
        assertEquals(1, dispatched)
        val data = (result.content as ToolResultContent.Json).value.jsonObject
        assertFalse(data.containsKey("pagination_progress"))
        assertFalse(data.containsKey("remote_continuations"))
        val original = data.getValue("data").jsonObject
        assertEquals(JsonPrimitive(true), original["has_more"])
        assertFalse(original.containsKey("continuation"))
    }

    @Test fun nestedCommitChecksRequireRealRowsAndCompleteRemoteCoverage() {
        val boundary = GitHubPaginationBoundary()
        val first = boundary.assessPage(
            "github_context",
            json("""{"action":"checks","page":1,"per_page":2}"""),
            json("""{"has_more":true,"check_details":{"total_count":3,"check_runs":[{"id":1},{"id":2}]}}""")
        )
        assertEquals(null, first.errorCode)
        val last = boundary.assessPage(
            "github_context",
            json("""{"action":"checks","page":2,"per_page":2}"""),
            json("""{"has_more":false,"check_details":{"total_count":3,"check_runs":[{"id":3}]}}""")
        )
        assertEquals(null, last.errorCode)
        val progress = last.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(3), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["complete"])

        val missing = GitHubPaginationBoundary().assessPage(
            "github_context",
            json("""{"action":"checks","page":1}"""),
            json("""{"has_more":false,"check_details":{"total_count":1}}""")
        )
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missing.errorCode)
    }

    @Test fun changedCommitChecksReturnTheSameScopedReadAndRequireFreshTrailingRows() = runBlocking {
        val sha = "a".repeat(40)
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val first = arguments["page"] == JsonPrimitive(1)
                val ids = if (first) {
                    1..2
                } else if (callId == "overlap") {
                    2..3
                } else {
                    3..3
                }
                val data = buildJsonObject {
                    put("commit_sha", sha)
                    put("has_more", first)
                    put(
                        "check_details",
                        buildJsonObject {
                            put("check_runs", JsonArray(ids.map { id -> buildJsonObject { put("id", id) } }))
                            put("total_count", 3)
                        }
                    )
                }
                return AgentToolResult(callId, ToolResultContent.Json(data), false)
            }
        }
        val tool = GitHubOperationTool("github_context", backend, "checks-scope", "github_context__selected")
        val first = json("""{"action":"checks","owner":"o","repo":"r","per_page":2,"page":1}""")
        assertFalse(tool.execute("first", first).isError)
        val last = JsonObject(first + ("page" to JsonPrimitive(2)))
        val interrupted = tool.execute("overlap", last)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", interrupted.errorCode)
        val repair = (interrupted.content as ToolResultContent.Json).value.jsonObject.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive(tool.definition.name), repair["tool"])
        val refresh = repair.getValue("arguments").jsonObject
        assertEquals(JsonObject(first + mapOf("commit_sha" to JsonPrimitive(sha), "verify_live" to JsonPrimitive(true))), refresh)
        assertFalse(tool.execute("refresh", refresh).isError)
        assertFalse(tool.execute("settled", JsonObject(last + ("commit_sha" to JsonPrimitive(sha)))).isError)
    }

    @Test fun overlappingWorkflowRunPagesCanRefreshOnceWithTheSameFilters() = runBlocking {
        val seen = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                seen += arguments
                val ids = when (callId) {
                    "first" -> 1..30
                    "last" -> 30..32
                    else -> 1..33
                }
                val data = buildJsonObject {
                    put("workflow_runs", JsonArray(ids.map { id -> buildJsonObject { put("id", id) } }))
                    put("has_more", callId == "first")
                    put("total_count", 33)
                }
                return AgentToolResult(callId, ToolResultContent.Json(data), false)
            }
        }
        val tool = GitHubOperationTool("github_ci", backend, "overlap-test", "github_ci__selected")
        val first = json("""{"action":"runs","owner":"o","repo":"r","ref":"main","workflow_id":42,"per_page":30,"page":1}""")
        tool.execute("first", first)
        val last = JsonObject(first + ("page" to JsonPrimitive(2)))
        val failed = tool.execute("last", last)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", failed.errorCode)
        val correction = (failed.content as ToolResultContent.Json).value.jsonObject.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive("github_ci__selected"), correction["tool"])
        val fresh = correction.getValue("arguments").jsonObject
        assertEquals(JsonObject(first + mapOf("per_page" to JsonPrimitive(100), "verify_live" to JsonPrimitive(true))), fresh)
        assertEquals(2, seen.size)
        assertFalse(tool.execute("refresh", fresh).isError)
        assertEquals(3, seen.size)
    }

    @Test fun comparisonPageLimitKeepsItsScopedExplicitRestartThroughCompaction() = runBlocking {
        val seen = mutableListOf<JsonObject>()
        val base = "a".repeat(40)
        val head = "b".repeat(40)
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                seen += arguments
                val window = dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.window(arguments, 1001)
                val data = buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repository")
                    put("base_sha", base)
                    put("head_sha", head)
                    put("files_total", 1001)
                    put("effective_per_page", window.size)
                    put("total_pages", window.totalPages)
                    put("tree_complete", true)
                    put("has_more", window.hasMore)
                    put(
                        "files",
                        JsonArray(
                            (window.from until window.until).map {
                                buildJsonObject {
                                    put("filename", "File$it.kt")
                                    put("patch", "+line\n".repeat(5000))
                                }
                            }
                        )
                    )
                    if (window.hasMore) put("continuation", JsonObject(arguments + ("page" to JsonPrimitive(window.page + 1))))
                }
                return AgentToolResult(callId, ToolResultContent.Json(data), false)
            }
        }
        val tool = GitHubOperationTool("github_context", backend, "bounded-comparison", "github_context__selected")
        val request = buildJsonObject {
            put("action", "changes")
            put("owner", "owner")
            put("repo", "repository")
            put("base_sha", base)
            put("commit_sha", head)
            put("per_page", 1)
            put("page", 1000)
            put("include_patches", true)
        }
        val failed = tool.execute("sample", request)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", failed.errorCode)
        assertEquals(1, seen.size)
        assertEquals(JsonPrimitive(1), seen.single()["per_page"])
        val body = (failed.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(false), body["has_more"])
        assertFalse("continuation" in body)
        val correction = body.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive("github_context__selected"), correction["tool"])
        val corrected = correction.getValue("arguments").jsonObject
        assertEquals(JsonObject(request + mapOf("page" to JsonPrimitive(1), "per_page" to JsonPrimitive(2))), corrected)
        val compact = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.GitHubReplayRecovery.compact(failed.content, 2048)) as ToolResultContent.Json
        assertEquals(correction, compact.value.jsonObject["correction_call"])
        assertEquals(JsonPrimitive(1), compact.value.jsonObject.getValue("metadata").jsonObject["effective_per_page"])
        assertEquals(JsonPrimitive(2), compact.value.jsonObject.getValue("metadata").jsonObject["minimum_per_page"])
        val retained = ToolObservationRetention.content(failed.content, 8192) as ToolResultContent.Json
        assertEquals(correction, retained.value.jsonObject.getValue("excerpt").jsonObject["correction_call"])
        assertFalse(tool.execute("explicit-restart", corrected).isError)
        assertEquals(2, seen.size)
        assertEquals(JsonPrimitive(2), seen.last()["per_page"])
    }

    @Test fun repositoryRecoveryUsesTheSameAuthorizedConnectionAlias() = runBlocking {
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject) = AgentToolResult(
                callId,
                ToolResultContent.Json(json("""{"schema":"github.repository-admission.v1","dispatched":false,"recovery_call":{"tool":"github_context","arguments":{"action":"resolve","owner":"o","repo":"r","refresh":true}}}""")),
                true,
                errorCode = "GITHUB_REPOSITORY_UNAVAILABLE",
                dispatched = false
            )
        }
        val tool = GitHubOperationTool("github_ci", backend, "scoped-recovery", "github_ci__selected")
        val result = tool.execute("blocked", JsonObject(emptyMap()))
        assertFalse(result.dispatched)
        val recovery = (result.content as ToolResultContent.Json).value.jsonObject.getValue("data").jsonObject.getValue("recovery_call").jsonObject
        assertEquals(JsonPrimitive("github_context__selected"), recovery["tool"])
        assertEquals(json("""{"action":"resolve","owner":"o","repo":"r","refresh":true}"""), recovery["arguments"])
    }

    @Test fun reorderedNonAdjacentDuplicatePagesCannotInventTraversalProgress() {
        val boundary = GitHubPaginationBoundary()
        fun args(page: Int) = json("""{"action":"list_workflows","page":$page,"per_page":2}""")
        assertFalse(boundary.repeatsRemotePage("github_ci", args(1), json("""{"workflows":[{"id":1},{"id":2}]}""")))
        assertFalse(boundary.repeatsRemotePage("github_ci", args(2), json("""{"workflows":[{"id":3},{"id":4}]}""")))
        val repeated = boundary.assessPage("github_ci", args(3), json("""{"has_more":true,"total_count":8,"workflows":[{"id":2},{"id":1}]}"""))
        assertEquals("GITHUB_PAGINATION_STALLED", repeated.errorCode)
        val progress = repeated.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(4), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(0), progress["new_records_on_page"])
        assertEquals(JsonPrimitive(false), progress["complete"])
        assertFalse(repeated.data.containsKey("continuation"))
    }

    @Test fun allRunPagesShareCoverageWhenNativeContinuationsAddWorkspaceRef() {
        val boundary = GitHubPaginationBoundary()
        var final: GitHubPaginationBoundary.Assessment? = null
        for (page in 1..7) {
            val args = buildJsonObject {
                put("action", "list_workflow_runs")
                put("owner", if (page == 1) "Owner" else "owner")
                put("repo", "repo")
                put("commit_sha", "a".repeat(40))
                put("per_page", 30)
                put("page", page)
                if (page > 1) put("ref", "main")
            }
            val data = buildJsonObject {
                put("has_more", page < 7)
                put("total_count", 206)
                put("workflow_runs", JsonArray(((page - 1) * 30 + 1..minOf(page * 30, 206)).map { buildJsonObject { put("id", it) } }))
            }
            final = boundary.assessPage("github_ci", args, data)
            assertEquals(null, final.errorCode)
        }
        val progress = requireNotNull(final).data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(206), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["contiguous_from_first_page"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonPrimitive(false), progress["upstream_changed_during_traversal"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), progress["acceptance_status"])
    }

    @Test fun aDifferentRunFilterCannotBorrowAnotherTraversalFirstPage() {
        val baseline = json("""{"action":"list_workflow_runs","owner":"owner","repo":"repo","commit_sha":"${"a".repeat(40)}","branch":"main","status":"failure","workflow_id":"build.yml","per_page":30}""")
        for ((field, changed) in mapOf("repo" to "other", "commit_sha" to "b".repeat(40), "branch" to "release", "status" to "success", "workflow_id" to "release.yml")) {
            val boundary = GitHubPaginationBoundary()
            boundary.assessPage("github_ci", baseline, json("""{"has_more":true,"total_count":2,"workflow_runs":[{"id":1}]}"""))
            val next = JsonObject(baseline + mapOf(field to JsonPrimitive(changed), "page" to JsonPrimitive(2), "ref" to JsonPrimitive("main")))
            val observed = boundary.assessPage("github_ci", next, json("""{"has_more":false,"total_count":2,"workflow_runs":[{"id":2}]}"""))
            val progress = observed.data.getValue("pagination_progress").jsonObject
            assertEquals(field, JsonPrimitive(1), progress["unique_records_observed"])
            assertEquals(field, JsonPrimitive(false), progress["complete"])
        }
    }

    @Test fun blankCommitAliasDoesNotHideDistinctNativeHeadFilters() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"list_workflow_runs","owner":"owner","repo":"repo","commit_sha":"","head_sha":"${"a".repeat(40)}","per_page":30}""")
        boundary.assessPage("github_ci", first, json("""{"has_more":true,"total_count":2,"workflow_runs":[{"id":1}]}"""))
        val next = JsonObject(first + mapOf("head_sha" to JsonPrimitive("b".repeat(40)), "page" to JsonPrimitive(2)))
        val observed = boundary.assessPage("github_ci", next, json("""{"has_more":false,"total_count":2,"workflow_runs":[{"id":2}]}"""))
        val progress = observed.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(1), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(false), progress["complete"])
    }

    @Test fun partialOverlapsAreDeduplicatedAndAnUnaccountedReportedTotalStaysIncomplete() {
        val boundary = GitHubPaginationBoundary()
        boundary.assessPage("github_ci", json("""{"action":"list_workflows","page":1,"per_page":2}"""), json("""{"has_more":true,"total_count":4,"workflows":[{"id":1},{"id":2}]}"""))
        val final = boundary.assessPage("github_ci", json("""{"action":"list_workflows","page":2,"per_page":2}"""), json("""{"has_more":false,"total_count":4,"workflows":[{"id":2},{"id":3}]}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", final.errorCode)
        assertEquals(json("""{"workflows":[{"id":3}]}""")["workflows"], final.data["workflows"])
        assertEquals(JsonPrimitive(3), final.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(JsonPrimitive(false), final.data.getValue("pagination_progress").jsonObject["complete"])
    }

    @Test fun missingRemoteCollectionWithReportedRecordsIsNeverAcceptedAsComplete() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"list_workflow_runs","page":1,"per_page":30}""")
        val missing = boundary.assessPage("github_ci", args, json("""{"has_more":false,"total_count":1}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missing.errorCode)
        assertEquals(JsonPrimitive("MISSING_REMOTE_RECORD_COLLECTION"), missing.data["reason"])
        assertEquals(JsonPrimitive(1), missing.data.getValue("pagination_progress").jsonObject["reported_total"])
        assertEquals(JsonPrimitive(0), missing.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(JsonPrimitive(false), missing.data.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), missing.data.getValue("pagination_progress").jsonObject["acceptance_status"])
    }

    @Test fun terminalPageWithoutEarlierRemotePagesFailsExplicitly() {
        val boundary = GitHubPaginationBoundary()
        val result = boundary.assessPage(
            "github_ci",
            json("""{"action":"list_workflow_runs","page":2,"per_page":1}"""),
            json("""{"has_more":false,"total_count":1,"workflow_runs":[{"id":7}],"continuation":{"action":"list_workflow_runs","page":3}}""")
        )
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
        assertEquals(JsonPrimitive(false), result.data["has_more"])
        assertFalse(result.data.containsKey("continuation"))
        val progress = result.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(false), progress["contiguous_from_first_page"])
        assertEquals(JsonPrimitive(false), progress["complete"])
    }

    @Test fun issuedIssueCursorAndExplicitRestDefaultsPreserveOneRemoteTraversal() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"list_issues","page":1,"state":"open","per_page":20}""")
        val second = json("""{"action":"list_issues","page":2,"state":"open","per_page":20,"sort":"created","direction":"asc","after":"issued-opaque-cursor"}""")
        assertEquals(null, boundary.assessPage("github_issue", first, json("""{"has_more":true,"total_count":2,"items":[{"id":1}]}""")).errorCode)
        val final = boundary.assessPage("github_issue", second, json("""{"has_more":false,"total_count":2,"items":[{"id":2}]}"""))
        assertEquals(null, final.errorCode)
        assertEquals(JsonPrimitive(true), final.data.getValue("pagination_progress").jsonObject["complete"])
    }

    @Test fun jobLogWindowsCannotBeMistakenForIncompleteRemoteCollections() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"get_job_logs","job_id":8,"start_line":1,"end_line":2}""")
        val lines = json("""{"has_more":true,"excerpts":[{"line":1,"text":"error"}]}""")
        assertFalse(boundary.expectsNumberedRemotePage("github_ci", args))
        assertEquals(null, boundary.assessPage("github_ci", args, lines).errorCode)
        assertEquals(lines, boundary.assessPage("github_ci", args, lines).data)
    }

    @Test fun emptyTerminalWithoutExplicitZeroTotalFailsExplicitly() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"list_workflow_runs","page":1}""")
        val unknown = boundary.assessPage("github_ci", args, json("""{"has_more":false}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", unknown.errorCode)
        assertEquals(JsonPrimitive("MISSING_REMOTE_RECORD_COLLECTION"), unknown.data["reason"])
        val explicitZero = boundary.assessPage("github_ci", args, json("""{"has_more":false,"total_count":0}"""))
        assertEquals(null, explicitZero.errorCode)
    }

    @Test fun missingRemoteCollectionWhileMorePagesAdvertisedIsIncompleteButEmptyTerminalIsAllowed() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"list_workflow_runs","page":1}""")
        val missing = boundary.assessPage("github_ci", args, json("""{"has_more":true}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", missing.errorCode)
        assertEquals(JsonPrimitive(true), missing.data["upstream_has_more"])
        val empty = boundary.assessPage("github_ci", args, json("""{"has_more":false,"total_count":0}"""))
        assertEquals(null, empty.errorCode)
    }

    @Test fun omittedWorkflowDefaultsAndExplicitContinuationShareOneTraversal() = runBlocking {
        val requests = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                requests += arguments
                val body = if (arguments["page"] == JsonPrimitive(2)) {
                    """{"has_more":false,"total_count":2,"workflows":[{"id":2}]}"""
                } else {
                    """{"has_more":true,"total_count":2,"workflows":[{"id":1}],"continuation":{"action":"list_workflows","page":2,"per_page":30}}"""
                }
                return AgentToolResult(callId, ToolResultContent.Json(json(body)), false)
            }
        }
        val tool = GitHubOperationTool("github_ci", backend, "exact-pagination")
        val first = tool.execute("first", JsonObject(emptyMap()))
        val continuation = (first.content as ToolResultContent.Json).value.jsonObject.getValue("continuation_call").jsonObject
        assertEquals(JsonPrimitive("github_ci"), continuation["tool"])
        val final = tool.execute("second", continuation.getValue("arguments").jsonObject)
        assertFalse(final.toString(), final.isError)
        val progress = final.executionReceipt!!.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(2), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), progress["acceptance_status"])
        assertEquals(listOf(JsonPrimitive("list_workflows"), JsonPrimitive("list_workflows")), requests.map { it["action"] })
    }

    @Test fun repeatedRemoteRowsStopTraversalButDistinctPagesAndLocalFragmentsRemainAllowed() = runBlocking {
        var requests = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                requests++
                return AgentToolResult(callId, ToolResultContent.Json(json("""{"has_more":true,"workflow_runs":[{"id":1}]}""")), false)
            }
        }
        val tool = GitHubOperationTool("github_ci", backend, "repeated-pages")
        assertFalse(tool.execute("first", json("""{"action":"runs","page":1}""")).isError)
        assertEquals("GITHUB_PAGINATION_STALLED", tool.execute("repeat", json("""{"action":"runs","page":2}""")).errorCode)
        val blocked = tool.execute("later", json("""{"action":"runs","page":3}"""))
        assertEquals("GITHUB_PAGINATION_STALLED", blocked.errorCode)
        assertFalse(blocked.dispatched)
        assertEquals(2, requests)
        assertFalse(tool.execute("refresh", json("""{"action":"runs","page":1}""")).isError)
        val boundary = GitHubPaginationBoundary()
        assertFalse(boundary.repeatsRemotePage("github_ci", json("""{"page":1}"""), json("""{"workflow_runs":[1]}""")))
        assertFalse(boundary.repeatsRemotePage("github_ci", json("""{"page":2}"""), json("""{"workflow_runs":[2]}""")))
        assertFalse(boundary.repeatsRemotePage("github_ci", json("""{"view_cursor":"saved:1"}"""), json("""{"workflow_runs":[2]}""")))
    }

    @Test fun verifiedSecondPageRetainsTheFirstPageOfTheSameRemoteTraversal() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"runs","owner":"owner","repo":"repo","page":1,"per_page":2,"verify_live":true}""")
        val second = json("""{"action":"runs","owner":"owner","repo":"repo","page":2,"per_page":2,"verify_live":true}""")
        assertEquals(null, boundary.completedPage("github_ci", first))
        boundary.assessPage("github_ci", first, json("""{"has_more":true,"total_count":2,"workflow_runs":[{"id":1}]}"""))
        assertEquals(null, boundary.completedPage("github_ci", second))
        val result = boundary.assessPage("github_ci", second, json("""{"has_more":false,"total_count":2,"workflow_runs":[{"id":2}]}"""))
        assertEquals(null, result.errorCode)
        val progress = result.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(2), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["contiguous_from_first_page"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), progress["remote_pages_observed"])
    }

    @Test fun sixLiveWorkflowPagesCompleteOne170RunTraversal() {
        val boundary = GitHubPaginationBoundary()
        val action = "github_ci"
        for (page in 1..6) {
            val args = json("""{"action":"runs","owner":"owner","repo":"repo","page":$page,"per_page":30,"verify_live":true}""")
            assertEquals(null, boundary.completedPage(action, args))
            val first = (page - 1) * 30 + 1
            val last = minOf(page * 30, 170)
            val rows = (first..last).joinToString(",") { """{"id":$it}""" }
            val reply = json("""{"has_more":${page < 6},"total_count":170,"workflow_runs":[$rows]}""")
            val result = boundary.assessPage(action, args, reply)
            assertEquals("page $page: ${result.errorCode}", null, result.errorCode)
            val progress = result.data.getValue("pagination_progress").jsonObject
            assertEquals(JsonPrimitive(page == 6), progress["complete"])
            assertEquals(JsonPrimitive(last), progress["unique_records_observed"])
            assertEquals(JsonArray((1..page).map(::JsonPrimitive)), progress["remote_pages_observed"])
        }
    }

    @Test fun pullRequestCommentsAreCountedAsRealPaginatedRows() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"get_pull_request_comments","owner":"o","repo":"r","pull_number":1534,"page":1}""")
        val second = json("""{"action":"get_pull_request_comments","owner":"o","repo":"r","pull_number":1534,"page":2}""")
        val rows = (1..30).joinToString(",") { """{"id":$it}""" }
        val firstReply = json("""{"has_more":true,"returned":30,"comments":[$rows]}""")
        val firstAssessment = boundary.assessPage("github_pr", first, firstReply)
        assertEquals(null, firstAssessment.errorCode)
        assertEquals(JsonPrimitive(false), firstAssessment.data.getValue("pagination_progress").jsonObject["complete"])
        val finalReply = json("""{"has_more":false,"returned":2,"comments":[{"id":31},{"id":32}]}""")
        val final = boundary.assessPage("github_pr", second, finalReply)
        assertEquals(null, final.errorCode)
        val progress = final.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(32), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(true), progress["contiguous_from_first_page"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), progress["remote_pages_observed"])
    }

    @Test fun emptyFirstPullRequestCommentsPageCompletesWithoutInventingRows() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"get_pull_request_comments","owner":"o","repo":"r","pull_number":1534}""")
        val output = boundary.assessPage("github_pr", args, json("""{"has_more":false,"returned":0,"comments":[]}"""))
        assertEquals(null, output.errorCode)
        assertEquals(JsonPrimitive(true), output.data.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(JsonPrimitive(0), output.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
    }

    @Test fun laterEmptyTerminalCannotEraseEarlierNonemptyPage() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"runs","page":1,"per_page":30,"verify_live":true}""")
        val next = json("""{"action":"runs","page":2,"per_page":30,"verify_live":true}""")
        assertEquals(null, boundary.completedPage("github_ci", first))
        boundary.assessPage("github_ci", first, json("""{"has_more":true,"total_count":1,"workflow_runs":[{"id":7}]}"""))
        val result = boundary.assessPage("github_ci", next, json("""{"has_more":false,"total_count":0}"""))
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
        assertEquals(JsonPrimitive(false), result.data.getValue("complete"))
    }

    @Test fun terminalPagePreventsRemoteOverrunButAllowsRefreshAndDifferentScope() {
        var time = 0L
        val boundary = GitHubPaginationBoundary { time }
        val first = json("""{"action":"runs","owner":"o","repo":"r","workflow_id":"build.yml","page":1}""")
        val second = JsonObject(first + ("page" to JsonPrimitive(2)))
        boundary.observe("github_ci", first, json("""{"has_more":false}"""))
        assertEquals(1, boundary.completedPage("github_ci", second))
        assertEquals(null, boundary.completedPage("github_ci", JsonObject(second + ("workflow_id" to JsonPrimitive("release.yml")))))
        assertEquals(null, boundary.completedPage("github_ci", JsonObject(second + ("repo" to JsonPrimitive("other")))))
        assertEquals(null, boundary.completedPage("github_ci", JsonObject(second + ("view_cursor" to JsonPrimitive("local")))))
        time = 30_000_000_001L
        assertEquals(null, boundary.completedPage("github_ci", second))
        boundary.observe("github_ci", first, json("""{"has_more":false}"""))
        assertEquals(null, boundary.completedPage("github_ci", first))
        assertEquals(null, boundary.completedPage("github_ci", second))
    }

    @Test fun operationStopsAfterLastRemotePageAndRetainsMeasuredTrace() = runBlocking {
        var requests = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "test", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                requests++
                return AgentToolResult(callId, ToolResultContent.Json(json("""{"has_more":false,"workflow_runs":[]}""")), false)
            }
        }
        val tool = GitHubOperationTool("github_ci", backend, "scope")
        val first = tool.execute("one", json("""{"action":"runs","page":1}"""))
        assertTrue(first.executionReceipt!!.containsKey("tool_trace"))
        val next = tool.execute("two", json("""{"action":"runs","page":2}"""))
        assertFalse(next.dispatched)
        assertFalse(next.isError)
        assertEquals(1, requests)
        assertEquals(JsonPrimitive(true), (next.content as ToolResultContent.Json).value.jsonObject["pagination_complete"])
        tool.execute("refresh", json("""{"action":"runs","page":1}"""))
        assertEquals(2, requests)
        val invalid = tool.execute("ambiguous", json("""{"action":"status","workflow_id":"build.yml"}"""))
        assertEquals("INVALID_ARGUMENTS", invalid.errorCode)
        assertFalse(invalid.dispatched)
        assertEquals(2, requests)
    }

    @Test fun retainedJsonTextRemainsStructuredAndBounded() {
        val original = ToolResultContent.Text("""{"items":[${List(3000) { "\"${"😀".repeat(20)}\"" }.joinToString(",")}]}""")
        val bounded = ToolObservationRetention.content(original, 65536)
        assertTrue(bounded is ToolResultContent.Json)
        val text = (bounded as ToolResultContent.Json).value.toString()
        assertTrue(text.toByteArray().size <= 65536)
        assertEquals(JsonPrimitive(true), Json.parseToJsonElement(text).jsonObject["observationTruncated"])
    }

    @Test fun savedViewContextMismatchCorrectsToTheIssuingToolAlias() {
        val views = GitHubResultViews()
        val originalArguments = json("""{"action":"list","owner":"owner","repo":"repo"}""")
        val original = AgentToolResult(
            "original",
            ToolResultContent.Json(json("""{"items":[{"id":1}],"has_more":false}""")),
            false
        )
        val presented = views.present("authorized-scope", "github_pr", "github_pr__original", original, originalArguments)
        val initial = (presented.content as ToolResultContent.Json).value.jsonObject
        val cursor = initial.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject
            .getValue("view_cursor") as JsonPrimitive

        val rejected = views.read(
            "authorized-scope",
            "github_pr",
            "github_pr__other",
            cursor.content,
            "mismatched-context",
            json("""{"action":"context","owner":"owner","repo":"repo"}""")
        )
        assertFalse(rejected.dispatched)
        assertEquals("INVALID_ARGUMENTS", rejected.errorCode)
        val body = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("SAVED_VIEW_CONTEXT_MISMATCH"), body["reason"])
        val corrected = body.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive("github_pr__original"), corrected["tool"])
        assertEquals(cursor, corrected.getValue("arguments").jsonObject["view_cursor"])
        val identity = body.getValue("recovery_identity").jsonObject
        assertEquals(JsonPrimitive("github_pr__original"), identity["original_model_tool"])
        assertEquals(JsonPrimitive("github_pr__other"), identity["requested_model_tool"])
        assertEquals(JsonPrimitive(false), identity["mutation_replay_allowed"])
        assertFalse(rejected.executionReceipt.toString().contains(cursor.content))
    }

    @Test fun inventedSavedViewCursorOffersOnlyFreshAuthorizedReadWithoutSourceLeak() {
        val views = GitHubResultViews()
        val original = AgentToolResult(
            "original",
            ToolResultContent.Json(json("""{"items":[{"id":1}],"has_more":false}""")),
            false
        )
        val presented = views.present(
            "scope",
            "github_pr",
            "github_pr__original",
            original,
            json("""{"action":"list","owner":"owner","repo":"repo"}""")
        )
        val page = (presented.content as ToolResultContent.Json).value.jsonObject
        val issued = page.getValue("recovery_call").jsonObject
            .getValue("arguments").jsonObject
            .getValue("view_cursor").let { (it as JsonPrimitive).content }
        val invented = issued.substringBefore(':') + ":9999:2048"

        val result = views.read("scope", "github_pr", "github_pr__original", invented, "invented")
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals("SAVED_VIEW_UNAVAILABLE", result.errorCode)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("UNISSUED_CURSOR"), body["reason"])
        assertEquals(JsonPrimitive("START_FRESH_SCOPED_READ"), body["recovery_action"])
        assertEquals(JsonPrimitive(false), body["mutation_replay_allowed"])
        assertFalse(body.containsKey("correction_call"))
        assertFalse(body.containsKey("source_recovery_call"))
        assertFalse(body.toString().contains(issued))
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("saved_view_cursor_issued"))
    }

    @Test fun changedFileIdentityUsesFilenameEvenWhenBlobShasMatch() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"changed_since","base":"main","commit_sha":"head","page":1}""")
        val reply = json(
            """{"files_total":2,"files":[
                {"filename":"src/First.kt","sha":"same-blob"},
                {"filename":"src/Second.kt","sha":"same-blob"}
            ],"tree_complete":true,"has_more":false}"""
        )
        val result = boundary.assessPage("github_context", args, reply)
        assertEquals(null, result.errorCode)
        val progress = result.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(2), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(2), progress["reported_total"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), progress["acceptance_status"])
    }

    @Test fun changedFileCoverageRemainsContiguousAcrossOneHundredFilePages() {
        val boundary = GitHubPaginationBoundary()
        val first = json("""{"action":"changed_since","base":"main","commit_sha":"head","page":1}""")
        val second = json("""{"action":"changed_since","base":"main","commit_sha":"head","page":2}""")
        fun page(start: Int, end: Int, hasMore: Boolean) = buildJsonObject {
            put("files_total", 105)
            put("tree_complete", true)
            put("has_more", hasMore)
            put(
                "files",
                JsonArray(
                    (start..end).map { i ->
                        buildJsonObject {
                            put("filename", "src/File$i.kt")
                            put("sha", "shared-blob")
                        }
                    }
                )
            )
        }
        val initial = boundary.assessPage("github_context", first, page(1, 100, true))
        assertEquals(null, initial.errorCode)
        assertEquals(JsonPrimitive(false), initial.data.getValue("pagination_progress").jsonObject["complete"])
        val last = boundary.assessPage("github_context", second, page(101, 105, false))
        assertEquals(null, last.errorCode)
        val progress = last.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(105), progress["unique_records_observed"])
        assertEquals(JsonPrimitive(105), progress["reported_total"])
        assertEquals(JsonPrimitive(true), progress["complete"])
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), progress["remote_pages_observed"])
    }

    @Test fun mutableBaseRefAndPinnedContinuationShareOneComparisonTraversal() {
        val boundary = GitHubPaginationBoundary()
        val head = "a".repeat(40)
        val base = "b".repeat(40)
        fun request(value: String, page: Int, includeRef: Boolean) = buildJsonObject {
            put("action", "changed_since")
            put("owner", "Owner")
            put("repo", "Repo")
            put("base", value)
            put("base_sha", value)
            put("commit_sha", head)
            put("page", page)
            put("include_patches", false)
            if (includeRef) put("ref", "working-branch")
        }
        fun response(from: Int, to: Int, hasMore: Boolean) = buildJsonObject {
            put("base_sha", base)
            put("head_sha", head)
            put("files_total", 103)
            put("has_more", hasMore)
            put("tree_complete", true)
            put(
                "files",
                JsonArray(
                    (from..to).map { i ->
                        buildJsonObject {
                            put("filename", "src/File$i.kt")
                            put("sha", "shared-content")
                        }
                    }
                )
            )
        }
        val first = request("main", 1, true)
        val continuation = request(base, 2, false)
        val assessedFirst = boundary.assessPage("github_context", first, response(1, 100, true))
        assertEquals(null, assessedFirst.errorCode)
        val last = boundary.assessPage("github_context", continuation, response(101, 103, false))
        assertEquals(null, last.errorCode)
        assertEquals(JsonPrimitive(true), last.data.getValue("pagination_progress").jsonObject["complete"])
        assertEquals(JsonPrimitive(103), last.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(2, boundary.completedPage("github_context", request(base, 3, false)))
        val fresh = boundary.assessPage("github_context", first, response(1, 100, true))
        assertEquals(JsonPrimitive(100), fresh.data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertEquals(JsonPrimitive(false), fresh.data.getValue("pagination_progress").jsonObject["complete"])
    }

    @Test fun truncatedGitTreeNeverQualifiesACompleteComparison() {
        val boundary = GitHubPaginationBoundary()
        val args = json("""{"action":"changed_since","base":"main","commit_sha":"head","page":1}""")
        val truncated = json(
            """{"files_total":1,"tree_complete":false,
                "files":[{"filename":"src/Visible.kt","sha":"a"}],"has_more":false}"""
        )
        val result = boundary.assessPage("github_context", args, truncated)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", result.errorCode)
        val progress = result.data.getValue("pagination_progress").jsonObject
        assertEquals(JsonPrimitive(false), progress["complete"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), progress["acceptance_status"])
    }

    @Test fun savedReadsAcceptMatchingSelectorsAndRejectScopeChanges() {
        val views = GitHubResultViews()
        val request = json("""{"action":"runs","owner":"o","repo":"r","workflow_id":"build.yml","page":1,"per_page":20}""")
        val original = AgentToolResult("first", ToolResultContent.Json(json("""{"workflow_runs":[],"has_more":false}""")), false)
        val page = (views.present("scope", "github_ci", "github_ci", original, request).content as ToolResultContent.Json).value.jsonObject
        val cursor = (page.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor") as JsonPrimitive).content
        val carried = JsonObject(request + ("response_detail" to JsonPrimitive("compact")))
        val resumed = views.read("scope", "github_ci", "github_ci", cursor, "next", carried)
        assertFalse(resumed.isError)
        assertFalse(resumed.dispatched)
        for ((key, value) in mapOf("repo" to JsonPrimitive("other"), "workflow_id" to JsonPrimitive("release.yml"), "page" to JsonPrimitive(2))) {
            assertTrue(views.read("scope", "github_ci", "github_ci", cursor, "bad", JsonObject(carried + (key to value))).isError)
        }
        assertTrue(views.read("other-scope", "github_ci", "github_ci", cursor, "foreign", carried).isError)
    }
}
