package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentRunEvent
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentRunner
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolBatchCheckpoint
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewContinuationTest {
    private val base = "b".repeat(40)
    private val head = "a".repeat(40)
    private val installed = "c".repeat(40)
    private val task = "Inspect PR #2651"
    private val pull = GitHubOperationTool.definition("github_pr", "github_pr__selected").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
    private val context = GitHubOperationTool.definition("github_context", "github_context__selected").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
    private val reader = GitHubOperationTool.definition("github_read", "github_read__selected")
    private val discovery = AgentToolDefinition(GitHubAuthorizedCatalog.TOOL, "Discover authorized actions", json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}},"action":{"type":"string"}},"additionalProperties":false}"""))
    private val tools = listOf(pull, context, reader, discovery)
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun metadata() = json("""{"pull_request":{"number":2651,"changed_files":2479,"head":{"sha":"$head","ref":"feature","repo":{"full_name":"owner/repo"}},"base":{"sha":"$base","ref":"main","repo":{"full_name":"owner/repo"}}}}""")
    private fun receipt(call: ProviderEvent.ToolCall, result: JsonObject) = buildJsonObject {
        put("call_id", call.callId)
        put("tool", call.name)
        put("binding", "selected")
        put("repository", "owner/repo")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("dispatched", call.name != discovery.name)
        put("arguments", call.arguments)
        put("result", result)
    }
    private fun progress(after: Int = 16) = json("""{"base_sha":"$base","head_sha":"$head","pull_number":2651,"files_total":2479,"verified_paths":${after * 50},"inventory_after_page":$after,"file_inventory_complete":false}""")
    private fun pendingRows(): LinkedHashMap<String, JsonObject> {
        val initial = requireNotNull(GitHubReviewComparison.plan(task, tools, emptyMap())?.nextCall)
        val rows = linkedMapOf("metadata" to receipt(initial, metadata()))
        val inventory = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        rows["progress"] = receipt(inventory, progress())
        return rows
    }

    @Test fun successfulPageSixteenIsPartialWorkWithOneExactReadAndOneRecoveryDecision() {
        val pending = requireNotNull(GitHubReviewComparison.plan(task, listOf(reader), pendingRows(), tools))
        assertNull(pending.nextCall)
        assertEquals(JsonPrimitive("PR_INVENTORY_PENDING"), pending.checkpoint["state"])
        val required = pending.checkpoint.getValue("required_read").jsonObject
        assertEquals(JsonPrimitive(pull.name), required["tool"])
        assertEquals(JsonPrimitive(16), required.getValue("arguments").jsonObject["inventory_after_page"])
        val failure = GitHubReviewComparison.blockedFailure(pending)
        assertEquals("GITHUB_TASK_INCOMPLETE", failure.errorCode)
        assertEquals("PARTIAL", failure.taskOutcome)
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive(true), details["resume_allowed"])
        assertEquals(JsonPrimitive(true), details["retryable_without_new_input"])
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), details["user_input_required"])
        val report = buildJsonObject {
            put("task_outcome", "PARTIAL")
            put("completion_verified", false)
            put("evidence_retention_complete", true)
            put("execution_ledger", json("""{"recovery":"RESUME_VERIFICATION","unresolved_remote_outcomes":0}"""))
            put("original_failure", JsonObject(details + ("code" to JsonPrimitive(requireNotNull(failure.errorCode)))))
        }
        val attached = GitHubEffectiveRecovery.attach(report)
        assertEquals(GitHubEffectiveRecovery.Kind.CONTINUE_WORK, GitHubEffectiveRecovery.resolve(attached).kind)
        assertEquals(JsonPrimitive("RESUME_UNFINISHED_WORK"), attached.getValue("effective_recovery").jsonObject["action"])
        assertEquals(JsonPrimitive(false), attached.getValue("effective_recovery").jsonObject["verification_only"])
        for (blocker in listOf(
            json("""{"user_input_required":true}"""),
            json("""{"resume_allowed":false}"""),
            json("""{"execution_ledger":{"unresolved_remote_outcomes":1}}"""),
            json("""{"evidence_retention_complete":false}""")
        )) {
            assertFalse(GitHubEffectiveRecovery.resolve(JsonObject(report + blocker)).continueWork)
        }
        assertFalse(GitHubReviewComparison.resumableInventoryCheckpoint(JsonObject(details + ("required_read" to json("""{"tool":"github_write","arguments":{}}""")))))
    }

    private fun assertPinnedFallback(plan: GitHubReviewComparison.Plan) {
        assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        if (!GitHubAdaptiveReview.enabled) {
            assertNull(plan.nextCall)
            assertEquals(JsonPrimitive("TARGETED_SOURCE_REQUIRED"), plan.checkpoint["state"])
            return
        }
        val next = requireNotNull(plan.nextCall)
        assertEquals(context.name, next.name)
        assertEquals(json("""{"action":"changes","base_sha":"$base","commit_sha":"$head","include_patches":false}"""), next.arguments)
        assertEquals(JsonPrimitive("PR_ENDPOINT_TREES"), plan.checkpoint["comparison_scope"])
        assertEquals(JsonPrimitive(false), plan.checkpoint["whole_pr_inventory_verified"])
        val limit = plan.checkpoint.getValue("pr_rest_inventory_limit").jsonObject
        assertEquals(JsonPrimitive(true), limit["automatic_git_tree_comparison_selected"])
        assertEquals(JsonPrimitive(false), limit["retry_same_inventory"])
    }

    @Test fun oversizedReviewComparesEndpointsOnceAndCannotCertifyWholePrFromTrees() {
        if (!GitHubAdaptiveReview.enabled) return
        val initial = requireNotNull(GitHubReviewComparison.plan(task, tools, emptyMap())?.nextCall)
        val rows = linkedMapOf("metadata" to receipt(initial, json(metadata().toString().replace("2479", "8150"))))
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertPinnedFallback(plan)
        assertNull(GitHubReviewComparison.plan(task, tools, rows, sourceCallLimit = 0)?.nextCall)
        assertNull(GitHubReviewComparison.plan(task, tools, rows, acquireSource = false)?.nextCall)
        assertNull(GitHubReviewComparison.plan(task, listOf(pull, context.copy(name = "github_context__other")), rows)?.nextCall)
        val compare = requireNotNull(plan.nextCall)
        val denied = JsonObject(receipt(compare, json("{}")) + json("""{"success":false,"error_code":"ACCESS_FORBIDDEN"}"""))
        assertNull(GitHubReviewComparison.plan(task, tools, rows + ("denied" to denied))?.nextCall)
        val result = json("""{"base_sha":"$base","head_sha":"$head","tree_complete":true,"has_more":false,"files_total":0,"files":[]}""")
        rows["trees"] = receipt(compare, result)
        val scoped = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertEquals(JsonPrimitive(true), scoped.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), scoped.checkpoint["whole_pr_inventory_verified"])
        assertNull(scoped.nextCall)
        val exhaustive = "Review the latest PR branch and inspect every changed file"
        val selection = requireNotNull(GitHubReviewComparison.plan(exhaustive, tools, emptyMap())?.nextCall)
        val selected = receipt(selection, json("""{"items":[{"number":2651,"state":"open"}],"has_more":false}"""))
        val full = requireNotNull(GitHubReviewComparison.plan(exhaustive, tools, mapOf("list" to selected) + rows))
        assertEquals(JsonPrimitive(false), full.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), full.checkpoint["whole_pr_review_verified"])
        assertTrue(full.checkpoint["detail"].toString().contains("merge-base"))
    }

    @Test fun movingPinnedInventoryRefreshesOnlyMetadataAndResetsOffsetsForNewHead() {
        val rows = pendingRows()
        val inventory = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        val failure = JsonObject(
            receipt(inventory, json("{}")) +
                json("""{"success":false,"error_code":"GITHUB_PR_HEAD_CHANGED","execution":{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}}""")
        )
        for (altered in listOf("""{"shared_result":true}""", """{"requires_reconciliation":true}""", """{"execution":{}}""")) {
            assertNull(GitHubReviewComparison.plan(task, tools, rows + ("failed" to JsonObject(failure + json(altered))))?.nextCall)
        }
        rows["failed"] = failure
        val refresh = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(pull.name, refresh.name)
        assertEquals(JsonPrimitive(2651), refresh.arguments["pull_number"])
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        assertEquals(JsonPrimitive(false), refresh.arguments["include_files"])
        assertNull(refresh.arguments["expected_head_sha"])
        assertNull(refresh.arguments["inventory_after_page"])
        rows["refreshed"] = receipt(refresh, json(metadata().toString().replace(head, installed)))
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(JsonPrimitive(installed), next.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(base), next.arguments["expected_base_sha"])
        assertNull(next.arguments["inventory_after_page"])
    }

    @Test fun permanentRestCeilingSurvivesAChangedInventoryCursorAndRoutesToThePinnedComparison() {
        val rows = pendingRows()
        val pending = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(pull.name, pending.name)
        assertEquals(JsonPrimitive(16), pending.arguments["inventory_after_page"])
        val failedCall = pending.copy(
            callId = "rest-ceiling",
            arguments = JsonObject(pending.arguments + ("inventory_after_page" to JsonPrimitive(15)))
        )
        val refusal = buildJsonObject {
            put("reason", "PR_FILE_COUNT_OUTSIDE_REST_COVERAGE")
            put("complete", false)
            put("file_inventory_complete", false)
            put("observed_files_total", 4156)
            put("rest_file_limit", 3000)
            put("pull_number", 2651)
            put("base_sha", base)
            put("head_sha", head)
            put("retry_same_inventory", false)
            put("next_action", "PINNED_COMPARISON_OR_TARGETED_SOURCE")
        }
        val native = JsonObject(
            receipt(failedCall, refusal) + mapOf(
                "schema" to JsonPrimitive("github.evidence.v1"),
                "success" to JsonPrimitive(false),
                "shared_result" to JsonPrimitive(false),
                "remote_mutation" to JsonPrimitive(false),
                "error_code" to JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE")
            )
        )
        // A foreign or revoked receipt, a transient failure, or an unproven
        // ceiling may not suppress the still-useful authorized inventory read.
        val invalid = listOf(
            JsonObject(native + ("binding" to JsonPrimitive("another-task"))),
            JsonObject(native + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(native + ("tool" to JsonPrimitive("github_pr__other"))),
            JsonObject(native + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(native + ("shared_result" to JsonPrimitive(true))),
            JsonObject(native + ("dispatched" to JsonPrimitive(false))),
            JsonObject(native + ("result" to JsonObject(refusal + ("head_sha" to JsonPrimitive(installed))))),
            JsonObject(native + ("result" to JsonObject(refusal + ("observed_files_total" to JsonPrimitive(3000))))),
            JsonObject(native + ("result" to JsonObject(refusal + ("retry_same_inventory" to JsonPrimitive(true))))),
            JsonObject(native + ("error_code" to JsonPrimitive("READ_DEADLINE")))
        )
        for (unqualified in invalid) {
            val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, rows + ("failed" to unqualified)))
            assertEquals(pull.name, plan.nextCall?.name)
            assertEquals(pending.arguments, plan.nextCall?.arguments)
        }
        val retained = rows + ("failed" to native)
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, retained))
        assertPinnedFallback(plan)
        assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        assertTrue(plan.checkpoint.toString().contains("exceeds REST"))
        val unavailable = requireNotNull(GitHubReviewComparison.plan(task, listOf(pull, reader), retained))
        assertNull(unavailable.nextCall)
        assertEquals(JsonPrimitive(false), unavailable.checkpoint["comparison_verified"])
        assertTrue(unavailable.checkpoint.toString().contains("coverage gap"))
        val limit = unavailable.checkpoint.getValue("pr_rest_inventory_limit").jsonObject
        assertEquals(JsonPrimitive(4156), limit["observed_changed_files_total"])
        assertEquals(JsonPrimitive(1156), limit["outside_rest_limit"])
        assertNull(limit["rest_prefix_files_verified"])
        val exactSource = receipt(
            ProviderEvent.ToolCall("ci-observation", "github_ci__selected", json("""{"action":"logs","job_id":7,"expected_head_sha":"$head"}""")),
            json("""{"head_sha":"$head","excerpt":"python3 scripts/audit_locked_dependencies.py failed"}""")
        )
        val targeted = requireNotNull(GitHubReviewComparison.plan(task, tools, retained + ("ci-source" to exactSource)))
        assertEquals(JsonPrimitive("TARGETED_SOURCE_REVIEW"), targeted.checkpoint["state"])
        assertEquals(reader.name, targeted.nextCall?.name)
        assertTrue(targeted.nextCall?.arguments.toString().contains("scripts/audit_locked_dependencies.py"))
        assertTrue(targeted.nextCall?.arguments?.get("commit_sha") in setOf(JsonPrimitive(base), JsonPrimitive(head)))
        assertEquals(JsonPrimitive(false), targeted.checkpoint["comparison_verified"])
    }

    @Test fun terminalPinnedPrFilePageAlsoSuppressesRestInventoryReplayAndReportsTheGap() {
        val rows = pendingRows()
        val pending = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        val input = JsonObject(
            pending.arguments - setOf("review_inventory", "inventory_after_page") + mapOf(
                "include_files" to JsonPrimitive(true),
                "page" to JsonPrimitive(30),
                "per_page" to JsonPrimitive(100)
            )
        )
        val coverage = json(
            """{"source":"GITHUB_PR_FILES","base_sha":"$base","head_sha":"$head","expected":4210,"observed_unique":3000,"missing":1210,"outside_rest_limit":1210,"complete":false,"has_more":false,"reason":"GITHUB_PR_FILE_LIMIT"}"""
        )
        val observation = buildJsonObject {
            put("base_sha", base)
            put("head_sha", head)
            put("reason", "INCOMPLETE_REMOTE_COVERAGE")
            put("complete", false)
            put("has_more", false)
            put("files_included", true)
            put("files_total", 4210)
            put("changed_file_coverage", coverage)
        }
        val native = JsonObject(
            receipt(pending.copy(callId = "terminal-rest-page", arguments = input), observation) + mapOf(
                "schema" to JsonPrimitive("github.evidence.v1"),
                "success" to JsonPrimitive(false),
                "shared_result" to JsonPrimitive(false),
                "remote_mutation" to JsonPrimitive(false),
                "error_code" to JsonPrimitive("GITHUB_PAGINATION_INCOMPLETE")
            )
        )
        fun alteredCoverage(changed: JsonObject) = JsonObject(native + ("result" to JsonObject(observation + ("changed_file_coverage" to changed))))
        val unbound = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("terminal" to native)))
        val metadataRead = requireNotNull(unbound.nextCall)
        assertEquals(pull.name, metadataRead.name)
        assertEquals(JsonPrimitive(false), metadataRead.arguments["include_files"])
        assertEquals(JsonPrimitive(false), metadataRead.arguments["include_checks"])
        for (invalid in listOf(
            JsonObject(native + ("binding" to JsonPrimitive("another-task"))),
            JsonObject(native + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(native + ("shared_result" to JsonPrimitive(true))),
            JsonObject(native + ("arguments" to JsonObject(input + ("expected_base_sha" to JsonPrimitive(installed))))),
            alteredCoverage(JsonObject(coverage + ("head_sha" to JsonPrimitive(installed)))),
            alteredCoverage(JsonObject(coverage + ("observed_unique" to JsonPrimitive(2999)))),
            alteredCoverage(JsonObject(coverage + ("missing" to JsonPrimitive(1211)))),
            alteredCoverage(JsonObject(coverage + ("first_unobserved_page" to JsonPrimitive(17))))
        )) {
            val retry = requireNotNull(GitHubReviewComparison.plan(task, tools, rows + ("terminal" to invalid)))
            assertEquals(pull.name, retry.nextCall?.name)
            assertEquals(pending.arguments, retry.nextCall?.arguments)
        }
        val retained = rows + ("terminal" to native)
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, retained))
        assertPinnedFallback(plan)
        val unavailable = requireNotNull(GitHubReviewComparison.plan(task, listOf(pull, reader), retained))
        assertNull(unavailable.nextCall)
        assertEquals(JsonPrimitive(false), unavailable.checkpoint["comparison_verified"])
        val gap = unavailable.checkpoint.getValue("pr_rest_inventory_limit").jsonObject
        assertEquals(JsonPrimitive(4210), gap["observed_changed_files_total"])
        assertEquals(JsonPrimitive(3000), gap["rest_prefix_files_verified"])
        assertEquals(JsonPrimitive(1210), gap["outside_rest_limit"])
        assertEquals(JsonPrimitive(false), gap["complete"])
        assertEquals(JsonPrimitive(false), gap["retry_same_inventory"])
    }

    @Test fun changedSchemaWindowCanReadmitItsActionOnceWithoutReplayingTheRemotePage() {
        val rows = pendingRows()
        val window = listOf(discovery, reader)
        val first = requireNotNull(GitHubReviewComparison.plan(task, window, rows, tools)?.nextCall)
        assertEquals(discovery.name, first.name)
        rows["acquired"] = receipt(first, json("{}"))
        assertNull(GitHubReviewComparison.plan(task, window, rows, tools)?.nextCall)
        val differentWindow = window + context
        val readmitted = requireNotNull(GitHubReviewComparison.plan(task, differentWindow, rows, tools)?.nextCall)
        assertEquals(first.arguments, readmitted.arguments)
        assertNotEquals(first.callId, readmitted.callId)
        rows["readmitted"] = receipt(readmitted, json("{}"))
        assertNull(GitHubReviewComparison.plan(task, differentWindow, rows, tools)?.nextCall)
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(pull.name, next.name)
        assertEquals(JsonPrimitive(16), next.arguments["inventory_after_page"])
        // A successful duplicate delivery with no newer page is evidence, not a
        // fresh permission to execute the same remote request indefinitely.
        rows["duplicate-delivery"] = receipt(next, progress())
        val duplicate = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertNull(duplicate.nextCall)
        assertFalse(GitHubReviewComparison.resumableInventoryCheckpoint(duplicate.checkpoint))
        val evictedDuplicate = requireNotNull(GitHubReviewComparison.plan(task, differentWindow, rows, tools))
        assertNull(evictedDuplicate.nextCall)
        assertFalse(GitHubReviewComparison.resumableInventoryCheckpoint(evictedDuplicate.checkpoint))
        rows["next-progress"] = receipt(next.copy(callId = "independent-progress"), progress(20))
        assertEquals(JsonPrimitive(20), GitHubReviewComparison.plan(task, tools, rows)?.nextCall?.arguments?.get("inventory_after_page"))
    }

    @Test fun incidentDeltaReachesAnalysisWithoutClaimingAnExhaustivePrReview() {
        val request = "Analyze all issues in this current GitHub interaction compared to the latest PR branch."
        assertTrue(GitHubRequestCompletion.interactionReview(request))
        val list = requireNotNull(GitHubReviewComparison.plan(request, tools, emptyMap())?.nextCall)
        val rows = linkedMapOf("list" to receipt(list, json("""{"items":[{"number":2651,"state":"open"}],"has_more":false}""")))
        val read = requireNotNull(GitHubReviewComparison.plan(request, tools, rows)?.nextCall)
        rows["metadata"] = JsonObject(receipt(read, metadata()) + ("runtime_identity" to json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_sha":"$installed","app_source_repository":"owner/repo"}""")))
        val delta = requireNotNull(GitHubReviewComparison.plan(request, tools, rows)?.nextCall)
        assertEquals(JsonPrimitive(installed), delta.arguments["base_sha"])
        val diff = json("""{"base_sha":"$installed","head_sha":"$head","files":[{"filename":"src/AgentRunner.kt","status":"modified"}],"files_total":1,"has_more":false}""")
        rows["delta"] = receipt(delta, diff)
        val scoped = requireNotNull(GitHubReviewComparison.plan(request, tools, rows, acquireSource = false))
        assertEquals(scoped.checkpoint.toString(), JsonPrimitive("RUNNING_BUILD_DELTA"), scoped.checkpoint["comparison_scope"])
        assertEquals(JsonPrimitive(installed), scoped.checkpoint["base_sha"])
        assertEquals(JsonPrimitive(base), scoped.checkpoint["pr_base_sha"])
        assertEquals(JsonPrimitive(true), scoped.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), scoped.checkpoint["whole_pr_inventory_verified"])
        assertEquals(JsonPrimitive(false), scoped.checkpoint["whole_pr_review_verified"])
        assertEquals(JsonPrimitive(false), scoped.checkpoint["source_review_verified"])
        assertEquals(JsonPrimitive(1), scoped.checkpoint.getValue("comparison_coverage").jsonObject["changed_files_observed"])
        val brief = GitHubEngineeringMemoryPolicy.workingBrief(request, null, rows)
        val review = json(GitHubEngineeringMemoryPolicy.minimumWorkingBrief(brief)).getValue("selection").jsonObject.getValue("review").jsonObject
        assertEquals(JsonPrimitive("RUNNING_BUILD_DELTA"), review["comparison_scope"])
        assertEquals(JsonPrimitive(installed), review["base_sha"])
        assertEquals(JsonPrimitive(base), review["pr_base_sha"])
        assertEquals(JsonPrimitive(head), review["head_sha"])
        assertEquals(JsonPrimitive(true), review["comparison_verified"])
        assertEquals(JsonPrimitive(false), review["whole_pr_inventory_verified"])
        assertEquals(JsonPrimitive(1), review.getValue("coverage").jsonObject["changed_files_without_source_observation"])
        assertFalse(review.toString().contains("src/AgentRunner.kt"))
        for (suffix in listOf(" Review every changed file.", " Review the whole PR.", " Review exhaustively.", " Make an exhaustive review.")) {
            val whole = requireNotNull(GitHubReviewComparison.plan(request + suffix, tools, rows, acquireSource = false))
            assertNotEquals(JsonPrimitive("RUNNING_BUILD_DELTA"), whole.checkpoint["comparison_scope"])
            assertEquals(JsonPrimitive(base), whole.checkpoint["base_sha"])
        }
        val partial = rows + ("delta" to receipt(delta, JsonObject(diff + ("has_more" to JsonPrimitive(true)))))
        assertNotEquals(JsonPrimitive("RUNNING_BUILD_DELTA"), GitHubReviewComparison.plan(request, tools, partial, acquireSource = false)?.checkpoint?.get("comparison_scope"))
        val foreign = rows + ("metadata" to JsonObject(rows.getValue("metadata") + ("runtime_identity" to json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_sha":"$installed","app_source_repository":"another/repo"}"""))))
        assertNotEquals(JsonPrimitive("RUNNING_BUILD_DELTA"), GitHubReviewComparison.plan(request, tools, foreign, acquireSource = false)?.checkpoint?.get("comparison_scope"))
    }

    @Test fun incidentHeaderHandoffDoesNotMarkUnobservedSourceOrTheWholePullAsReviewed() {
        val request = "Analyze this current GitHub interaction compared to the latest PR branch."
        val rows = linkedMapOf<String, JsonObject>()
        fun plan() = requireNotNull(GitHubReviewComparison.plan(request, tools, rows))
        rows["list"] = receipt(requireNotNull(plan().nextCall), json("""{"items":[{"number":2651,"state":"open"}],"has_more":false}"""))
        val identity = json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_sha":"$installed","app_source_repository":"owner/repo"}""")
        rows["metadata"] = JsonObject(receipt(requireNotNull(plan().nextCall), metadata()) + ("runtime_identity" to identity))
        val files = JsonArray((1..12).map { json("""{"filename":"src/Module$it.kt","status":"modified"}""") })
        rows["delta"] = receipt(requireNotNull(plan().nextCall), json("""{"base_sha":"$installed","head_sha":"$head","files":$files,"files_total":12,"has_more":false}"""))
        repeat(4) {
            val next = plan().nextCalls
            assertTrue(next.all { it.name == reader.name })
            next.forEach { call -> rows[call.callId] = receipt(call, json("{}")) }
        }
        val handoff = plan()
        assertNull(handoff.nextCall)
        val queue = handoff.checkpoint.getValue("source_work_queue").jsonObject
        assertEquals(JsonPrimitive(8), queue["attempted_windows"])
        assertEquals(JsonPrimitive(16), queue["deferred_header_windows"])
        assertEquals(JsonPrimitive(false), handoff.checkpoint["source_review_verified"])
        assertEquals(JsonPrimitive(false), handoff.checkpoint["whole_pr_review_verified"])
        assertEquals(JsonPrimitive(12), handoff.checkpoint.getValue("comparison_coverage").jsonObject["changed_files_without_source_observation"])
        assertTrue(GitHubReviewComparison.incompleteReason(request, rows) != null)
    }

    @Test fun ordinaryVerifiedSessionDoesNotReadTheOptionalReviewCatalog() = runBlocking {
        val request = "Find the declaration of CursorStore in the selected repository."
        assertFalse(GitHubReviewComparison.matches(request))
        val book = GitHubEvidenceBook("ordinary-catalog", "owner/repo", "main", tools.map { it.name }.toSet())
        book.retainTaskContract(request, 1, tools, 64)
        var budgetReads = 0
        val session = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Catalog admission cannot invoke a model")
            },
            book, request, { 32_768 }, { error("Catalog admission cannot verify claims") }, {}, {},
            authorizedTools = tools, remainingToolCalls = {
                budgetReads++
                44
            }, executionCallLimit = 64
        )
        assertNull(session.requiredToolAction { error("An ordinary task has no retained review or transport obligation") })
        assertEquals(1, budgetReads)
    }

    @Test fun restoredSessionReAdmitsItsOmittedPrActionBeforeReadingTheNextNativePages() = runBlocking {
        restoredSessionAdmission(dynamicOnly = false, restoreRunnerCheckpoint = false)
    }

    @Test fun restoredRunnerAndEvidenceBookResumeTheirExactNativeInventoryPages() = runBlocking {
        restoredSessionAdmission(dynamicOnly = false, restoreRunnerCheckpoint = true)
    }

    @Test fun restoredSessionMaterializesItsAuthorizedPrActionWithoutGenericPreflight() = runBlocking {
        restoredSessionAdmission(dynamicOnly = true, restoreRunnerCheckpoint = true)
    }

    @Test fun restoredSessionResumesPrHistoryOutsideItsInitialExecutorInventory() = runBlocking {
        restoredSessionAdmission(dynamicOnly = true, restoreRunnerCheckpoint = true, retainAdmittedHistory = false)
    }

    private suspend fun restoredSessionAdmission(dynamicOnly: Boolean, restoreRunnerCheckpoint: Boolean, retainAdmittedHistory: Boolean = true) {
        val saved = mutableMapOf<String, JsonObject>()
        fun book() = GitHubEvidenceBook("review-continuation", "owner/repo", "main", tools.map { it.name }.toSet(), load = { saved[it] }, save = { id, row -> saved[id] = row }, retainedIds = { saved.keys.filter { it.startsWith("ev_") } })
        val firstBook = book()
        firstBook.retainTaskContract(task, 1, tools, 64)
        val checkpoint = if (restoreRunnerCheckpoint) ToolBatchCheckpoint(null, "review-continuation") else null
        val rows = pendingRows()
        if (dynamicOnly && retainAdmittedHistory) {
            // PR receipts are retained by the evidence book, but the runner can
            // initially restore only tools in its current executable inventory.
            // Keep a native remote receipt whose executor is still admitted so
            // this case really bypasses fresh-task capability preflight.
            val status = requireNotNull(GitHubCapabilityReadiness.statusProbe(listOf(context)))
            rows["retained-context"] = receipt(status, json("""{"repository":"owner/repo","ref":"main"}"""))
        }
        for (row in rows.values) {
            val call = ProviderEvent.ToolCall((row.getValue("call_id") as JsonPrimitive).content, (row.getValue("tool") as JsonPrimitive).content, row.getValue("arguments").jsonObject)
            val result = AgentToolResult(call.callId, ToolResultContent.Json(row.getValue("result").jsonObject), false)
            firstBook.observe(call, result)
            checkpoint?.let {
                it.enqueue(listOf(call))
                it.execute(call, replayableRead = true) { result }
                it.finish()
            }
        }
        checkpoint?.recoverySnapshot()?.let { retained ->
            assertEquals(rows.size, retained.dispatchedCount)
            assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(retained.completedExchanges))
            if (dynamicOnly) {
                val admittedHistory = retained.completedExchanges.filter { exchange -> exchange.calls.all { it.name != pull.name } }
                if (retainAdmittedHistory) {
                    assertEquals(1, admittedHistory.size)
                    assertFalse(GitHubCapabilityReadiness.onlyLocalCatalogHistory(admittedHistory))
                } else {
                    // Even when no completed exchange can enter the initial
                    // schema window, retained remote work owns its continuation.
                    assertTrue(admittedHistory.isEmpty())
                }
            }
        }
        var providerCalls = 0
        fun verified(book: GitHubEvidenceBook, remaining: Int = 44) = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf<ProviderEvent>(ProviderEvent.Completed).also { providerCalls++ }
            },
            book, task, { 32_768 }, { error("An unfinished inventory cannot enter claim verification") }, {}, {},
            authorizedTools = tools, remainingToolCalls = { remaining }, executionCallLimit = 64
        )
        val expected = requireNotNull(verified(firstBook).requiredToolAction { tools })
        assertEquals(JsonPrimitive(16), expected.arguments["inventory_after_page"])
        val restoredBook = book().also { it.restore() }
        val session = verified(restoredBook)
        assertEquals(expected, session.requiredToolAction { tools })
        assertNull(verified(restoredBook, 0).requiredToolAction { error("Exhausted acquisition cannot enumerate the catalog") })
        assertNull(session.requiredToolAction { listOf(reader) })
        val nativeSaved = mutableMapOf<String, JsonObject>()
        val requestedPages = mutableListOf<Int>()
        suspend fun collect() = GitHubReviewInventory.collect(
            "owner/repo", 2651, base, head, maxNewPages = 4, preferredPageSize = 50,
            metadata = { metadata().getValue("pull_request").jsonObject },
            page = { page, size ->
                requestedPages += page
                JsonArray(((page - 1) * size until minOf(2479, page * size)).map { json("""{"filename":"src/File$it.kt","status":"modified"}""") })
            },
            load = { nativeSaved[it] }, save = { key, value -> nativeSaved[key] = value }, checkAuthority = {}
        )
        repeat(4) { collect() }
        requestedPages.clear()
        val executions = mutableListOf<ProviderEvent.ToolCall>()
        val executors = listOf(pull, context, reader).map { definition ->
            object : AgentTool {
                override val definition = definition
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    val call = ProviderEvent.ToolCall(callId, definition.name, arguments)
                    executions += call
                    assertEquals(expected.name, call.name)
                    assertEquals(expected.arguments, call.arguments)
                    return AgentToolResult(call.callId, ToolResultContent.Json(collect()), false)
                }
            }
        }
        var discoveries = 0
        val runner = AgentRunner(
            AgentRunLimits(maxToolCalls = 64, maxRounds = 4, githubTask = true, githubMode = true, githubTaskRequest = task),
            checkpoint = checkpoint,
            onToolResult = { call, result -> restoredBook.observe(call, result) }
        )
        // Reproduce a catalog window that has evicted github_pr. The evidence
        // hook must restore its exact context action before the schema is fitted.
        // Exercise both an evidence-book-only restart and a restored runner.
        // Remote checkpoint history suppresses generic fresh-task preflight;
        // the protected hook must still acquire a dynamic-only PR executor.
        val completed = runner.run(
            session,
            executors.filterNot { dynamicOnly && it.definition.name == pull.name },
            dynamicTools = {
                discoveries++
                executors
            },
            selectDefinitions = { available -> available.filter { it.name != pull.name } }
        )
            .first { it is AgentRunEvent.ToolFinished } as AgentRunEvent.ToolFinished
        assertFalse(completed.result.isError)
        assertEquals(1, executions.size)
        assertEquals(expected.name, completed.call.name)
        assertEquals(expected.arguments, completed.call.arguments)
        assertEquals(listOf(17, 18, 19, 20), requestedPages)
        assertEquals(0, providerCalls)
        // Protected planning owns one current catalog snapshot. A fresh live-task
        // initialization also checks the admitted inventory before entering the loop.
        assertEquals(if (restoreRunnerCheckpoint) 1 else 2, discoveries)
        val next = requireNotNull(session.requiredToolAction { tools })
        assertEquals(JsonPrimitive(20), next.arguments["inventory_after_page"])
        val thirdBook = book().also { it.restore() }
        assertEquals(next, verified(thirdBook).requiredToolAction { tools })
        val uncertain = ProviderEvent.ToolCall("unsettled", context.name, json("""{"action":"status"}"""))
        thirdBook.observe(uncertain, AgentToolResult(uncertain.callId, ToolResultContent.Text("Outcome unknown"), true, errorCode = "TOOL_OUTCOME_UNKNOWN", dispatched = true))
        assertNull(verified(thirdBook).requiredToolAction { error("An unsettled operation blocks catalog planning") })
    }

    @Test fun retainedMutationUncertaintyBlocksAdmissionUntilItsExactRemoteProofIsObserved() = runBlocking {
        val writer = GitHubOperationTool.definition("github_commit", "github_commit__selected")
        val authorized = tools + writer
        val book = GitHubEvidenceBook("review-reconciliation", "owner/repo", "main", authorized.map { it.name }.toSet())
        book.retainTaskContract(task, 1, authorized, 64)
        for (row in pendingRows().values) {
            val call = ProviderEvent.ToolCall((row.getValue("call_id") as JsonPrimitive).content, (row.getValue("tool") as JsonPrimitive).content, row.getValue("arguments").jsonObject)
            book.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(row.getValue("result").jsonObject), false))
        }
        val session = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = error("Local admission cannot invoke a model")
            },
            book, task, { 32_768 }, { error("Local admission cannot verify a final claim") }, {}, {},
            authorizedTools = authorized, remainingToolCalls = { 44 }, executionCallLimit = 64
        )
        assertTrue(session.requiredToolAction { authorized } != null)
        val uncertain = ProviderEvent.ToolCall("lost-commit", writer.name, json("""{"action":"commit","stage_id":"reviewed-stage","branch":"main","expected_head_sha":"$head","message":"Apply reviewed change"}"""))
        book.observe(uncertain, AgentToolResult(uncertain.callId, ToolResultContent.Text("Response lost"), true, errorCode = "TIMEOUT_OUTCOME_UNKNOWN", dispatched = true))
        assertNull(session.requiredToolAction { authorized })
        val committed = "d".repeat(40)
        val proof = json("""{"reconciled":true,"verification":"REMOTE_REF_PARENT_MESSAGE_AND_COMPLETE_TREE","sha":"$committed","tree_sha":"${"e".repeat(40)}","expected_head_sha":"$committed","parent_sha":"$head","branch":"main","stage_id":"reviewed-stage"}""")
        val readback = uncertain.copy(callId = "exact-remote-proof")
        book.observe(readback, AgentToolResult(readback.callId, ToolResultContent.Json(proof), false))
        assertEquals(1, GitHubExecutionLedger.reconciledReceiptIds(book.snapshot().first).size)
        assertTrue(session.requiredToolAction { authorized } != null)
    }
}
