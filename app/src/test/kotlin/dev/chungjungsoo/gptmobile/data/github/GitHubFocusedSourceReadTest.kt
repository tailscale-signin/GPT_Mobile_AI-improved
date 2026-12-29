package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFocusedSourceReadTest {
    private val head = "a".repeat(40)
    private val searchId = "b".repeat(64)
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private val schema = json("""{"type":"object","properties":{"owner":{"type":"string"},"repo":{"type":"string"},"commit_sha":{"type":"string"},"query":{"type":"string"},"index_cursor":{"type":"integer"},"search_id":{"type":"string"},"ranges":{"type":"array","items":{"type":"object"}}},"required":["owner","repo","commit_sha"],"additionalProperties":false}""")
    private val tools = listOf("github_read__selected", "github_search__selected").map { AgentToolDefinition(it, "Read the selected source", schema) }
    private fun verdict(families: List<String> = listOf("github_read", "github_search")) = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put("completion_verified", false)
        put("task_outcome", "PARTIAL")
        put("execution_ledger", json("""{"recovery":"RESUME_UNFINISHED_WORK","required_criteria":2,"verified_criteria":0,"remaining_criteria":2}"""))
        put("stage_budget", json("""{"acquisition_allowed":true,"remaining_calls":20}"""))
        put(
            "next_action_decision",
            buildJsonObject {
                put("schema", "github.next-action.v1")
                put("mode", "ACTIVE")
                put("action", "ACQUIRE")
                put("tool_families", JsonArray(families.map(::JsonPrimitive)))
            }
        )
    }

    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject, callId: String = "observed") = buildJsonObject {
        put("call_id", callId)
        put("binding", "task")
        put("repository", "owner/repo")
        put("tool", tool)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("source_head_sha", head)
        put("arguments", arguments)
        put("result", result)
        put("source_result_sha256", GitHubRepositoryStateStore.digest(result.toString()))
    }

    private fun search(start: Int = 0, end: Int = 4, complete: Boolean = false): Pair<JsonObject, JsonObject> {
        val args = json("""{"owner":"owner","repo":"repo","query":"saved page"}""").let {
            if (start == 0) it else JsonObject(it + mapOf("index_cursor" to JsonPrimitive(start), "search_id" to JsonPrimitive(searchId), "commit_sha" to JsonPrimitive(head)))
        }
        val nextArgs = JsonObject(args + mapOf("index_cursor" to JsonPrimitive(end), "search_id" to JsonPrimitive(searchId), "commit_sha" to JsonPrimitive(head)))
        val recipe = buildJsonObject {
            put("tool", "github_search__selected")
            put("arguments", nextArgs)
        }
        val data = json("""{"commit_sha":"$head","search_id":"$searchId","interval_start":$start,"interval_end":$end,"total_candidate_files":12,"returned":0,"complete":$complete,"has_more":${!complete},"items":[]}""")
        val frontier = requireNotNull(GitHubSearchFrontier.capture("github_search__selected", args, data, listOf(recipe)))
        val native = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("resolved_arguments", JsonObject(args + ("action" to JsonPrimitive("search_repository"))))
            put("resource_context", json("""{"owner":"owner","repo":"repo"}"""))
            put("search_frontier", frontier)
        }
        return JsonObject(receipt("github_search__selected", args, data) + ("execution" to native)) to recipe
    }

    private fun context() = receipt("repository_graph__selected", json("""{"action":"context"}"""), json("""{"schema":"repository.task_context.v1","repository":"owner/repo","source_sha":"$head","source_identity_kind":"GIT_COMMIT","source_read_candidates":[{"path":"src/Parser.kt","blob_sha":"${"c".repeat(40)}","source_loaded":false,"start_line":120,"end_line":183},{"path":"test/ParserTest.kt","blob_sha":"${"d".repeat(40)}","source_loaded":false,"start_line":40,"end_line":103}]}"""))

    private fun next(records: Map<String, JsonObject>, report: JsonObject = verdict(), available: List<AgentToolDefinition> = tools, revision: String = head, calls: Int = 20, millis: Long = 1000) =
        GitHubExecutionContinuation.nextFocusedSourceRead(report, records, available, revision, calls, millis)

    private fun hit(): JsonObject {
        val args = json("""{"owner":"owner","repo":"repo","query":"Parser","commit_sha":"$head"}""")
        val page = json("""{"commit_sha":"$head","items":[{"path":"src/Parser.kt","sha":"${"c".repeat(40)}","matches":[{"line":125}]}]}""")
        val recipe = requireNotNull(GitHubSearchSourceRead.recipe("github_read__selected", args, page))
        val data = JsonObject(page + ("source_read_call" to recipe))
        return JsonObject(receipt("github_search__selected", args, data) + ("receipt_id" to JsonPrimitive("match")))
    }

    @Test fun anIssuedHitAdvancesToSourceBeforeAnotherPageWithoutRepeatingARead() {
        val records = linkedMapOf("empty" to search().first, "match" to hit())
        val read = requireNotNull(next(records))
        assertEquals("github_read__selected", read.name)
        assertEquals(JsonPrimitive(head), read.arguments["commit_sha"])
        assertEquals(json("""{"path":"src/Parser.kt","start_line":125,"max_lines":32}"""), (read.arguments["ranges"] as JsonArray).single())
        records["read"] = receipt(read.name, read.arguments, json("""{"commit_sha":"$head","items":[]}"""), read.callId)
        assertEquals("github_search__selected", requireNotNull(next(records)).name)
    }

    @Test fun aSearchHitRequiresTheOriginalReceiptCurrentReaderAndExactRevision() {
        val row = hit()
        val records = mapOf("match" to row)
        assertNotNull(next(records))
        assertNull(next(records, revision = "d".repeat(40)))
        assertNull(next(records, available = tools.filterNot { it.name.startsWith("github_read") }))
        assertNull(next(records, report = verdict(listOf("github_issue"))))
        assertNull(next(records, calls = 1))
        assertNull(next(records, millis = 0))
        for ((key, value) in mapOf(
            "trusted" to JsonPrimitive(false),
            "binding" to JsonPrimitive("other"),
            "repository_role" to JsonPrimitive("READ_SOURCE"),
            "repository" to JsonPrimitive("other/project"),
            "source_result_sha256" to JsonPrimitive("0".repeat(64)),
            "receipt_id" to JsonPrimitive("wrong")
        )) {
            assertNull(key, next(mapOf("match" to JsonObject(row + (key to value)))))
        }
    }

    @Test fun localRunnerPathRefusalMayOnlyAdvanceToAnIndependentRead() {
        val refused = json("""{"tool":"github_read__selected","binding":"task","repository":"owner/repo","trusted":true,"success":false,"dispatched":false,"remote_mutation":false,"error_code":"GITHUB_RUNNER_TEMP_PATH","arguments":{"ranges":[{"path":"RUNNER_TEMP/inputs.json"}]}}""")
        val records = linkedMapOf("match" to hit(), "refused" to refused)
        val read = requireNotNull(next(records))
        assertEquals(JsonPrimitive("src/Parser.kt"), ((read.arguments["ranges"] as JsonArray).single() as JsonObject)["path"])
        assertFalse(GitHubExecutionContinuation.canResume(verdict(), records, 20, 1000))
        assertNull(next(mapOf("refused" to refused)))
        for ((key, value) in mapOf(
            "trusted" to JsonPrimitive(false),
            "dispatched" to JsonPrimitive(true),
            "remote_mutation" to JsonPrimitive(true),
            "error_code" to JsonPrimitive("AUTH_REQUIRED")
        )) {
            assertNull(key, next(records + ("refused" to JsonObject(refused + (key to value)))))
        }
    }

    private fun incompleteTree(): JsonObject {
        val args = json("""{"owner":"owner","repo":"repo","ranges":[{"path":"src/Parser.kt","start_line":125}]}""")
        val range = (args.getValue("ranges") as JsonArray).single()
        val result = json(
            """{"schema":"github.read_validation.v1","status":"PRECHECK_REJECTED","failed_stage":"resolve_path","error_code":"GITHUB_TREE_INCOMPLETE","tree_complete":false,"read_dispatched":false,"retry_unchanged":false,"range_index":0,"requested_range":$range,"path":"src/Parser.kt","commit_sha":"$head","owner":"owner","repo":"repo","corrective_actions":[{"tool":"github_search__selected","arguments":{"mode":"paths","query":"Parser.kt","commit_sha":"$head","index_cursor":0}}]}"""
        )
        return JsonObject(
            receipt("github_read__selected", args, result, "unresolved-range") + buildJsonObject {
                put("success", false)
                put("dispatched", false)
                put("remote_mutation", false)
                put("error_code", "GITHUB_TREE_INCOMPLETE")
            }
        )
    }

    @Test fun incompleteTreeSearchUsesTheNativeHeadOnceAndNeverReplaysTheRefusedRange() {
        val refused = incompleteTree()
        val records = linkedMapOf("match" to hit(), "refused" to refused)
        val available = listOf("github_read", "github_search").map {
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition(it, it + "__selected")
        }
        val search = requireNotNull(next(records, available = available))
        assertEquals("github_search__selected", search.name)
        assertEquals(json("""{"owner":"owner","repo":"repo","commit_sha":"$head","mode":"paths","query":"Parser.kt","index_cursor":0}"""), search.arguments)
        val wrapped = json("""{"schema":"github.operation.v1","operation":"github_read","local_page_complete":true,"data":${refused.getValue("result")}}""")
        fun withEnvelope(value: JsonObject) = JsonObject(
            refused + mapOf("result" to value, "source_result_sha256" to JsonPrimitive(GitHubRepositoryStateStore.digest(value.toString())))
        )
        val scoped = requireNotNull(next(mapOf("refused" to withEnvelope(wrapped)), available = available))
        assertEquals(search.arguments, scoped.arguments)
        assertEquals(search.callId, scoped.callId)
        val incomplete = JsonObject(wrapped + ("local_page_complete" to JsonPrimitive(false)))
        assertNull(next(mapOf("refused" to withEnvelope(incomplete)), available = available))
        assertFalse(GitHubExecutionContinuation.canResume(verdict(), records, 20, 1000))
        val attempt = receipt(search.name, JsonObject(search.arguments - "index_cursor"), json("{}"))
        assertNull(next(linkedMapOf("attempt" to attempt, "refused" to refused), available = available))
        assertNull(next(records, report = verdict(listOf("github_read")), available = available))
        assertNull(next(records, available = available.take(1)))
        assertNull(next(records, available = available, revision = "e".repeat(40)))
        assertNull(next(records, available = available, calls = 1))
        assertNull(next(records, available = available, millis = 0))
        for ((key, value) in mapOf(
            "dispatched" to JsonPrimitive(true),
            "trusted" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false),
            "binding" to JsonPrimitive("other"),
            "repository_role" to JsonPrimitive("READ_SOURCE"),
            "source_result_sha256" to JsonPrimitive("changed"),
            "remote_mutation" to JsonPrimitive(true)
        )) {
            assertNull(key, next(records + ("refused" to JsonObject(refused + (key to value))), available = available))
        }
        val wrong = JsonObject((refused.getValue("result") as JsonObject) + ("path" to JsonPrimitive("different.kt")))
        val changed = JsonObject(refused + mapOf("result" to wrong, "source_result_sha256" to JsonPrimitive(GitHubRepositoryStateStore.digest(wrong.toString()))))
        assertNull(next(mapOf("refused" to changed), available = available))
    }

    @Test fun oneOfFourVerifiedCanSelectOnlyTheLiveReadOnlySourceGap() {
        val criteria = json("""{"requirements":[{"id":"compared","state":"PASS"},{"id":"inspect","state":"NOT_TESTED","blocker_code":"MATCHING_EVIDENCE_MISSING","criterion_contract":{"evidence_producer":"DEFECT_ANALYSIS"}},{"id":"fix","state":"BLOCKED","pending_dependencies":["inspect"]},{"id":"test","state":"BLOCKED","pending_dependencies":["fix"]}]}""")
        fun report(id: String, action: String = "ACQUIRE"): JsonObject {
            val decision = JsonObject(
                (verdict().getValue("next_action_decision") as JsonObject) + mapOf(
                    "criterion_digest" to JsonPrimitive(GitHubEvidenceBook.digest(id)),
                    "action" to JsonPrimitive(action)
                )
            )
            return JsonObject(
                verdict() + mapOf(
                    "acceptance_ledger" to criteria,
                    "execution_ledger" to json("""{"recovery":"RESUME_UNFINISHED_WORK","required_criteria":4,"verified_criteria":1,"remaining_criteria":3}"""),
                    "next_action_decision" to decision
                )
            )
        }
        val active = report("inspect")
        assertTrue(GitHubExecutionContinuation.selectedSourceGap(active))
        val records = (1..8).associate { "prior-$it" to receipt("github_issue__selected", json("{}"), json("{}")) } + ("match" to hit())
        assertEquals("github_read__selected", requireNotNull(next(records, report = active)).name)
        assertEquals(3, GitHubAcceptanceWork.outstanding(active).size)
        for (id in listOf("compared", "fix", "test", "unknown")) assertFalse(GitHubExecutionContinuation.selectedSourceGap(report(id)))
        assertFalse(GitHubExecutionContinuation.selectedSourceGap(report("inspect", "WAIT")))
    }

    @Test fun inventoryCompletionConsumesTheExactPendingZeroHitFrontierWithoutClaimingAbsence() {
        val (search, recipe) = search()
        val inventory = receipt("github_issue__selected", json("""{"action":"list"}"""), json("""{"items":[],"complete":true}"""))
        val records = linkedMapOf("search" to search, "inventory" to inventory)
        val before = records.toMap()
        val selected = requireNotNull(next(records))
        assertEquals(recipe["tool"], JsonPrimitive(selected.name))
        assertEquals(recipe["arguments"], selected.arguments)
        assertEquals(before, records)
        val frontier = ((search["execution"] as JsonObject)["search_frontier"] as JsonObject)
        assertEquals(JsonPrimitive(false), frontier["complete"])
        assertEquals(JsonPrimitive(0), frontier["returned"])
        assertFalse(frontier["coverage_policy"].toString().contains("absence proof while coverage is complete"))
        assertNull(next(records, report = verdict(listOf("github_issue"))))
    }

    @Test fun rankedSourceWindowsPrecedeMoreTraversalAndAttemptedWindowsDoNotStarveTheNextPath() {
        val records = linkedMapOf("search" to search().first, "context" to context())
        val first = requireNotNull(next(records))
        assertEquals("github_read__selected", first.name)
        assertEquals(json("""{"path":"src/Parser.kt","start_line":120,"end_line":183}"""), (first.arguments["ranges"] as JsonArray).single())
        records["attempted"] = receipt(first.name, first.arguments, json("""{"commit_sha":"$head","items":[]}"""), first.callId)
        val second = requireNotNull(next(records))
        assertEquals(JsonPrimitive("test/ParserTest.kt"), ((second.arguments["ranges"] as JsonArray).single() as JsonObject)["path"])
        records["second"] = receipt(second.name, second.arguments, json("""{"commit_sha":"$head","items":[]}"""), second.callId)
        assertEquals("github_search__selected", requireNotNull(next(records)).name)
        assertEquals(first.callId, requireNotNull(next(linkedMapOf("context" to context()))).callId)
    }

    @Test fun pendingSearchRetiresOnlyItsOwnCompletedRevisionAndNeverRepeatsAnAttempt() {
        val (initial, recipe) = search()
        val records = linkedMapOf("initial" to initial, "advanced" to search(4, 8).first)
        assertEquals(JsonPrimitive(8), requireNotNull(next(records)).arguments["index_cursor"])
        records["terminal"] = search(8, 12, complete = true).first
        assertNull(next(records))
        val attempted = receipt("github_search__selected", recipe["arguments"] as JsonObject, json("""{"items":[]}"""))
        assertNull(next(linkedMapOf("attempted" to attempted, "old" to initial)))
        val changedQuery = JsonObject(initial + ("arguments" to json("""{"owner":"owner","repo":"repo","query":"other"}""")))
        assertNull(next(mapOf("changed" to changedQuery)))
    }

    @Test fun currentAuthorityBindingRevisionAndDurableBudgetRemainMandatory() {
        val records = mapOf("context" to context())
        assertNotNull(next(records))
        for (change in listOf(
            mapOf("binding" to JsonPrimitive("another")),
            mapOf("repository" to JsonPrimitive("other/repo")),
            mapOf("task_outcome" to JsonPrimitive("CONFIGURATION_INVALIDATED")),
            mapOf("task_outcome" to JsonPrimitive("BLOCKED")),
            mapOf("stage_budget" to json("""{"acquisition_allowed":false}""")),
            mapOf("next_action_decision" to json("""{"schema":"github.next-action.v1","mode":"ACTIVE","action":"WAIT"}""")),
            mapOf("execution_ledger" to json("""{"recovery":"RECONCILE_REMOTE_OUTCOME","remaining_criteria":2,"unresolved_remote_outcomes":1}"""))
        )) {
            assertNull(next(records, JsonObject(verdict() + change)))
        }
        assertNull(next(records, available = emptyList()))
        assertNull(next(records, available = tools.map { it.copy(modelVisible = false) }))
        assertNull(next(records, revision = "f".repeat(40)))
        assertNull(next(records, calls = 1))
        assertNull(next(records, millis = 0))
        val exhausted = (1..8).associate { "read-$it" to receipt("github_read__selected", json("{}"), json("{}"), "focused-source-$it") } + records
        assertNull(next(exhausted))
        for (change in listOf(mapOf("trusted" to JsonPrimitive(false)), mapOf("verification_eligible" to JsonPrimitive(false)), mapOf("source_result_sha256" to JsonPrimitive("0".repeat(64))))) {
            assertNull(next(mapOf("invalid" to JsonObject(context() + change))))
        }
    }

    @Test fun hydrationCannotInventRangesOrTraverseOutsideTheRetainedPath() {
        val candidate = GitHubExecutionContinuation.sourceHydrationCandidates(mapOf("context" to context())).first() as JsonObject
        for (change in listOf(
            mapOf("path" to JsonPrimitive("../private")),
            mapOf("path" to JsonPrimitive("src\\Parser.kt")),
            mapOf("start_line" to JsonPrimitive("120")),
            mapOf("end_line" to JsonPrimitive(119)),
            mapOf("end_line" to JsonPrimitive(280))
        )) {
            assertNull(GitHubReviewSourceQueue.hydrationRecipe("github_read__selected", "owner", "repo", JsonObject(candidate + change)))
        }
    }

    @Test fun aCapturedHeaderCannotRetireADifferentRankedSourceWindow() {
        fun read(start: Int, end: Int) = receipt("github_read__selected", json("{}"), json("""{"commit_sha":"$head","items":[{"path":"src/Parser.kt","sha":"${"c".repeat(40)}","range_complete":true,"start_line":$start,"end_line":$end}]}"""))
        val records = linkedMapOf("context" to context(), "header" to read(1, 64))
        assertEquals(JsonPrimitive("src/Parser.kt"), ((requireNotNull(next(records)).arguments["ranges"] as JsonArray).single() as JsonObject)["path"])
        records["target-window"] = read(120, 183)
        assertEquals(JsonPrimitive("test/ParserTest.kt"), ((requireNotNull(next(records)).arguments["ranges"] as JsonArray).single() as JsonObject)["path"])
        val unknown = JsonObject(receipt("github_write__selected", json("{}"), json("{}")) + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("REMOTE_OUTCOME_UNKNOWN")))
        assertNull(next(linkedMapOf("unknown" to unknown) + records))
        val pending = receipt("github_write__selected", json("{}"), json("""{"status":"WAITING_FOR_APPROVAL","committed":false,"engineering_task_id":"retained-patch"}"""))
        assertNull(next(linkedMapOf("pending" to pending) + records))
    }

    @Test fun refreshSelectionRestrictsOnlyCompleteValidNativeMappings() {
        val base = json("""{"unresolved_claims":[{"status":"STALE","receipt_id":"a"},{"sources":[{"status":"STALE","receipt_id":"b"}]}]}""")
        assertEquals(listOf("a", "b"), GitHubExecutionContinuation.staleReceiptIds(base))
        fun marked(value: JsonElement) = JsonObject(base + mapOf("refresh_scope" to JsonPrimitive("COMPLETE_REQUIRED_CLAIM_MAPPING"), "refresh_required_receipt_ids" to value))
        assertEquals(listOf("b"), GitHubExecutionContinuation.staleReceiptIds(marked(JsonArray(listOf(JsonPrimitive("b"))))))
        assertEquals(emptyList<String>(), GitHubExecutionContinuation.staleReceiptIds(marked(JsonArray(emptyList()))))
        for (value in listOf(JsonPrimitive("b"), JsonArray(listOf(JsonPrimitive("foreign"))), JsonArray(listOf(JsonPrimitive("b"), JsonPrimitive("b"))), JsonArray(listOf(JsonPrimitive(1))), JsonArray(listOf(JsonPrimitive(""))))) {
            assertEquals(listOf("a", "b"), GitHubExecutionContinuation.staleReceiptIds(marked(value)))
        }
    }

    @Test fun refreshSelectionIncludesNestedStaleSources() {
        val report = json("""{"unresolved_claims":[{"sources":[{"sources":[{"status":"STALE","receipt_id":"deep"}]}]}],"refresh_scope":"COMPLETE_REQUIRED_CLAIM_MAPPING","refresh_required_receipt_ids":["deep"]}""")
        assertEquals(listOf("deep"), GitHubExecutionContinuation.staleReceiptIds(report))
    }
}
