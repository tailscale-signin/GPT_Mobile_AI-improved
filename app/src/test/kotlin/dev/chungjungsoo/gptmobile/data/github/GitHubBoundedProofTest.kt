package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proof rules for a bounded suite. Each rule has the evidence that qualifies and the evidence that must not. */
class GitHubBoundedProofTest {
    private val head = "a".repeat(40)
    private val change = "c".repeat(40)
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun JsonObject.with(vararg fields: Pair<String, Any>) = JsonObject(
        this + fields.associate { (key, value) ->
            key to when (value) {
                is JsonObject -> value
                is Boolean -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            }
        }
    )
    private val localExecution = json("""{"schema":"github.dispatch.v1","phase":"LOCAL_OR_REPLAYED","parent_result_successful":true,"mutation_requests":0,"operation_outcome":{"handler":"COMPLETED"}}""")
    private fun receipt(tool: String, arguments: String, result: String, execution: JsonObject = localExecution, origin: String = "LOCAL") = json(
        """{"tool":"$tool","trusted":true,"success":true,"dispatched":${origin == "LIVE"},"shared_result":false,"evidence_origin":"$origin","arguments":$arguments,"result":$result,"execution":$execution}"""
    )

    @Test fun aCompletedPhoneHandlerIsTheExecutionOfALocalOperation() {
        val search = receipt("github_search", """{"action":"search_code","query":"x"}""", """{"items":[]}""", origin = "CACHED")
        assertFalse(GitHubConformanceSummary.executionObserved(search))
        assertTrue(GitHubConformanceSummary.operationObserved(search))
        assertFalse(GitHubConformanceSummary.operationObserved(search.with("shared_result" to true)))
        assertFalse(GitHubConformanceSummary.operationObserved(search.with("success" to false)))
        assertFalse(GitHubConformanceSummary.operationObserved(JsonObject(search - "execution")))
        assertFalse(GitHubConformanceSummary.operationObserved(search.with("execution" to localExecution.with("operation_outcome" to json("""{"handler":"FAILED"}""")))))
        assertFalse(GitHubConformanceSummary.operationObserved(search.with("execution" to localExecution.with("phase" to "PRECHECK_REJECTED"))))
    }

    @Test fun aRemoteOperationNeverQualifiesFromALocalOrSavedReply() {
        val runs = receipt("github_ci", """{"action":"runs"}""", """{"workflow_runs":[]}""")
        assertFalse(GitHubConformanceSummary.operationObserved(runs))
        assertFalse(GitHubConformanceSummary.operationObserved(runs.with("evidence_origin" to "CACHED")))
        assertFalse(GitHubConformanceSummary.operationObserved(receipt("github_watch_checks", """{"run_id":1,"wait_timeout_seconds":5}""", """{}""")))
        assertFalse(GitHubConformanceSummary.operationObserved(receipt("github_stage_patch", """{"path":"a"}""", """{}""")))
    }

    @Test fun onlyThePhoneMapQualifiesWithoutALiveRequest() {
        val phone = json("""{"schema":"gptmobile.repository-graph.v1","phase":"COMPLETED","map_source":"phone","parent_result_successful":true,"mutation_requests":0,"operation_outcome":{"handler":"COMPLETED"}}""")
        val query = receipt("repository_graph", """{"action":"query","query":"A"}""", """{}""", phone, "CACHED")
        assertTrue(GitHubConformanceSummary.operationObserved(query))
        assertFalse(GitHubConformanceSummary.operationObserved(query.with("execution" to phone.with("map_source" to "gateway"))))
    }

    @Test fun aFinishedReadQualifiesWhileItsSubjectIsStillIncomplete() {
        val index = receipt("github_context", """{"action":"index"}""", """{"commit_sha":"$head","indexed_blobs":2,"eligible_paths":9,"complete":false}""")
        assertTrue(GitHubBoundedObservation.completed("github_context:index", index))
        assertFalse(GitHubBoundedObservation.completed("github_context:index", receipt("github_context", """{"action":"index"}""", """{"indexed_blobs":2,"eligible_paths":9,"complete":false}""")))
        assertFalse(GitHubBoundedObservation.completed("github_context:branches", index))
        val live = json("""{"schema":"github.dispatch.v1","phase":"OBSERVED","read_requests":3}""")
        fun comparison(base: String, walk: String) = receipt("github_context", """{"action":"changes","base_sha":"$head","commit_sha":"$change"}""", """{"base_sha":"$base","head_sha":"$change","tree_walk":$walk,"complete":false}""", live, "LIVE")
        assertTrue(GitHubBoundedObservation.completed("github_context:changes", comparison(head, """{"status":"IN_PROGRESS","directories_compared":4}""")))
        assertFalse(GitHubBoundedObservation.completed("github_context:changes", comparison(head, """{"status":"BLOCKED","directories_compared":4}""")))
        assertFalse(GitHubBoundedObservation.completed("github_context:changes", comparison(head, """{"status":"IN_PROGRESS","directories_compared":0}""")))
        assertFalse(GitHubBoundedObservation.completed("github_context:changes", comparison("d".repeat(40), """{"status":"IN_PROGRESS","directories_compared":4}""")))
        // The recorded reply counted 39 changed files and named none of them.
        val started = comparison(head, """{"status":"IN_PROGRESS","directories_compared":4}""")
        fun counted(files: String) = JsonObject(started + ("result" to JsonObject(started.getValue("result").jsonObject + json("""{"files_observed":39,"files_confirmed":$files}"""))))
        assertFalse(GitHubBoundedObservation.completed("github_context:changes", counted("[]")))
        assertTrue(GitHubBoundedObservation.completed("github_context:changes", counted("""[{"filename":"app/Main.kt","status":"modified"}]""")))
    }

    @Test fun aBoundedSearchNeedsOneContiguousFollowOnWindow() {
        fun window(start: Int, end: Int, search: String = "s") = receipt(
            "github_search",
            """{"action":"search","query":"README","index_cursor":$start}""",
            """{"search_id":"$search","commit_sha":"$head","query":"README","page_complete":true,"interval_start":$start,"interval_end":$end,"has_more":true}""",
            origin = "CACHED"
        )
        val next = json("""{"tool":"github_search","arguments":{"action":"search","query":"README","search_id":"s","commit_sha":"$head","index_cursor":2000}}""")
        assertTrue(GitHubBoundedObservation.searchAdvanced(next, listOf(window(0, 1000), window(1000, 2000))))
        assertFalse(GitHubBoundedObservation.searchAdvanced(next, listOf(window(0, 1000))))
        assertFalse(GitHubBoundedObservation.searchAdvanced(next, listOf(window(0, 1000), window(3000, 4000))))
        assertFalse(GitHubBoundedObservation.searchAdvanced(next, listOf(window(0, 1000), window(1000, 2000, "other"))))
        assertFalse(GitHubBoundedObservation.searchAdvanced(next, listOf(window(0, 1000), window(1000, 2000).with("success" to false))))
    }

    /** The recorded test read all 34 workflow files in nine calls and every run page of a branch. One hop is the proof. */
    @Test fun aBoundedTestNeedsOneFollowingPageOfWorkflowFilesAndBranchUses() {
        val live = json("""{"schema":"github.dispatch.v1","phase":"OBSERVED","read_requests":6}""")
        fun files(start: Int, count: Int = 4, revision: String = head, first: Int = start) = receipt(
            "github_ci",
            """{"action":"definitions","commit_sha":"$revision"${if (start > 0) ",\"index_cursor\":$start" else ""}}""",
            """{"commit_sha":"$revision","total_count":34,"page_complete":true,"has_more":true,"workflows":[${(first until first + count).joinToString { """{"path":".github/workflows/$it.yml"}""" }}]}""",
            live,
            "LIVE"
        )
        val next = json("""{"tool":"github_ci","arguments":{"action":"definitions","commit_sha":"$head","index_cursor":8}}""")
        assertTrue(GitHubBoundedObservation.windowAdvanced(next, listOf(files(0), files(4))))
        for (weak in listOf(files(8), files(4, revision = change), files(4, first = 0), files(4, count = 0), files(4).with("success" to false), files(4).with("evidence_origin" to "CACHED"))) {
            assertFalse(weak.toString(), GitHubBoundedObservation.windowAdvanced(next, listOf(files(0), weak)))
        }
        fun uses(page: Int, first: Int = page * 30, branch: String = "main") = receipt(
            "github_context",
            """{"action":"branch_dependencies","branch":"$branch","page":$page}""",
            """{"page":$page,"has_more":true,"workflow_runs":{"total_count":2500,"workflow_runs":[${(first until first + 30).joinToString { """{"id":$it}""" }}]}}""",
            live,
            "LIVE"
        )
        val further = json("""{"tool":"github_context","arguments":{"action":"branch_dependencies","branch":"main","page":3}}""")
        assertTrue(GitHubBoundedObservation.windowAdvanced(further, listOf(uses(1), uses(2))))
        for (weak in listOf(uses(3), uses(2, first = 30), uses(2, branch = "other"), uses(2).with("success" to false))) {
            assertFalse(weak.toString(), GitHubBoundedObservation.windowAdvanced(further, listOf(uses(1), weak)))
        }
        assertFalse(GitHubBoundedObservation.windowAdvanced(json("""{"tool":"github_ci","arguments":{"action":"definitions","view_cursor":"saved"}}"""), listOf(files(0), files(4))))
        // Page one was read under one name of the tool and page two under the other.
        fun commit(tool: String, page: Int, file: String = "file-$page.kt") = receipt(
            tool,
            """{"action":"commit","commit_sha":"$head","page":$page}""",
            """{"commit_sha":"$head","page":$page,"files":[{"filename":"$file"}],"has_more":true}""",
            live,
            "LIVE"
        )
        val third = json("""{"tool":"github_context__a","arguments":{"action":"commit","commit_sha":"$head","page":3}}""")
        assertTrue(GitHubBoundedObservation.windowAdvanced(third, listOf(commit("github_context__a", 1), commit("github_context_inspect__a", 2))))
        assertFalse(GitHubBoundedObservation.windowAdvanced(third, listOf(commit("github_context__a", 1), commit("github_context_inspect__b", 2))))
        assertFalse(GitHubBoundedObservation.windowAdvanced(third, listOf(commit("github_context__a", 1), commit("github_context__a", 2, file = "file-1.kt"))))
    }

    @Test fun anAnswerThatAllowsTwoReadingsIsNamedAndNotPassed() {
        fun answer(state: String) = json("""{"schema":"github.agent-merge.v1","state":"$state","pull_number":9}""")
        fun code(action: String, result: JsonObject?) = GitHubInapplicableChecks.inconclusiveAnswer("github_pr", action, result)
        assertEquals(GitHubInapplicableChecks.AGENT_MERGE_NOT_VISIBLE, code("agent_merge_status", answer("NOT_ENROLLED_OR_INACCESSIBLE")))
        assertNull(code("agent_merge_status", answer("ENROLLED")))
        assertNull(code("agent_merge_status", null))
        assertNull(code("headers", answer("NOT_ENROLLED_OR_INACCESSIBLE")))
        val row = json("""{"id":"github_pr:agent_merge_status","required":false,"exclusion_reason":"${GitHubInapplicableChecks.AGENT_MERGE_NOT_VISIBLE}"}""")
        val summary = GitHubInapplicableChecks.summary(listOf(row)).single()
        assertTrue(summary, summary.startsWith("**No clear answer (1):** agent_merge_status.") && "does not count as passed" in summary)
    }

    @Test fun onlyACompleteLiveInventoryProvesThatAResourceIsAbsent() {
        val live = json("""{"schema":"github.dispatch.v1","phase":"OBSERVED","read_requests":1}""")
        val status = receipt("github_context", """{"action":"status"}""", """{"commit_sha":"$head","branch":"main"}""", live, "LIVE").with("repository" to "owner/repo", "binding" to "task")
        fun milestones(arguments: String = """{"action":"milestones","state":"all","per_page":10}""", result: String = """{"items":[],"has_more":false,"complete":true}""", origin: String = "LIVE") =
            receipt("github_issue", arguments, result, live, origin).with("repository" to "owner/repo", "binding" to "task")
        fun code(vararg inventory: JsonObject) = GitHubInapplicableChecks.exclusion("github_issue", "milestone", listOf(status) + inventory)
        assertEquals("EXCLUDED_REPOSITORY_HAS_NO_MILESTONES", code(milestones()))
        assertNotNull(GitHubInapplicableChecks.explain("EXCLUDED_REPOSITORY_HAS_NO_MILESTONES"))
        assertNull(code())
        assertNull(code(milestones(result = """{"items":[],"has_more":true,"complete":false}""")))
        assertNull(code(milestones(result = """{"items":[{"number":1}],"has_more":false,"complete":true}""")))
        assertNull(code(milestones(arguments = """{"action":"milestones","state":"open"}""")))
        assertNull(code(milestones(arguments = """{"action":"milestones","state":"all","page":2}""")))
        assertNull(code(milestones(arguments = """{"action":"milestones","state":"all","query":"v2"}""")))
        assertNull(code(milestones(origin = "CACHED")))
        assertNull(code(milestones().with("success" to false)))
        // A later inventory that found rows replaces the earlier empty one.
        assertNull(code(milestones(), milestones(result = """{"items":[{"number":1}],"has_more":false,"complete":true}""")))
        assertNull(GitHubInapplicableChecks.exclusion("repository_graph", "diff", listOf(status, milestones())))
        assertNull(GitHubInapplicableChecks.explain("EXCLUDED_BY_READ_ONLY_MODE"))
    }
}
