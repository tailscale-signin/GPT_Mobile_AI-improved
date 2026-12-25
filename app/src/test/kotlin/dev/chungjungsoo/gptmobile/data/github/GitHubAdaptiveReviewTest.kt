package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.planToolBatch
import dev.chungjungsoo.gptmobile.data.agent.toolRepeatKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sanitized reconstructions of oversized responses and terminal partial-tree observations. */
class GitHubAdaptiveReviewTest {
    private val installed = "73e24d7aa4f9358f2b6db43f1078c391c955ed39"
    private val head = "4263626f7770f9d18bad8aa26762f1bd4316f3aa"
    private val base = "6435462ac6f306d63b720205a9f2aafc33de1e4d"
    private val repository = "tailscale-signin/GPT_Mobile_AI-improved"
    private val task = "Analyze all issues in this current GitHub interaction compared to the latest PR branch."
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private val tools = listOf("github_pr", "github_context").map {
        AgentToolDefinition(it, "Read", json("""{"type":"object"}"""), githubSelectedRepository = repository, githubSelectedRef = "main")
    }

    private fun row(id: String, tool: String, arguments: JsonObject, result: JsonObject) = json(
        """{"receipt_id":"$id","schema":"github.evidence.v1","binding":"accepted","repository":"$repository","tool":"$tool","arguments":$arguments,"trusted":true,"verification_eligible":true,"dispatched":true,"success":true,"result":$result}"""
    )

    private fun origin() = linkedMapOf(
        "list" to row("list", "github_pr", json("""{"action":"list","state":"open","verify_live":true,"per_page":100,"page":1}"""), json("""{"items":[{"number":2651,"state":"open"}],"has_more":false}""")),
        "metadata" to JsonObject(
            row(
                "metadata",
                "github_pr",
                json("""{"action":"context","pull_number":2651,"include_files":false,"include_checks":false,"verify_live":true}"""),
                json("""{"pull_request":{"number":2651,"changed_files":8150,"draft":true,"mergeable":true,"mergeable_state":"blocked","base":{"sha":"$base","ref":"main","repo":{"full_name":"$repository"}},"head":{"sha":"$head","ref":"feature/windows-native-benchmark-kit","repo":{"full_name":"$repository"}}}}""")
            ) +
                ("runtime_identity" to json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_sha":"$installed","app_source_repository":"$repository"}"""))
        )
    )

    private fun args(patches: Boolean) = json("""{"action":"changes","base_sha":"$installed","commit_sha":"$head","include_patches":$patches}""")
    private fun failure(patches: Boolean) = JsonObject(
        row("read-$patches", "github_context", args(patches), json("""{"local_limit_bytes":4194304,"view_cursor":"error-only"}""")) +
            json("""{"success":false,"error_code":"GITHUB_RESPONSE_TOO_LARGE","execution":{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}}""")
    )

    @Test fun exactThreeCallFailureUsesAnInventoryWithoutClaimingPRCoverage() {
        val rows = origin()
        fun plan() = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertEquals(args(!GitHubAdaptiveReview.enabled), plan().nextCall?.arguments)
        rows["third"] = failure(true)
        val recovered = plan()
        if (!GitHubAdaptiveReview.enabled) {
            assertNull(recovered.nextCall)
            return
        }
        assertEquals(args(false), recovered.nextCall?.arguments)
        assertEquals(JsonPrimitive(installed), recovered.checkpoint["base_sha"])
        assertEquals(JsonPrimitive(base), recovered.checkpoint["pr_base_sha"])
        assertEquals(JsonPrimitive(false), recovered.checkpoint["comparison_verified"])
        assertFalse("pr_rest_inventory_limit" in recovered.checkpoint)
        assertFalse("view_cursor" in requireNotNull(recovered.nextCall).arguments)
        rows["fourth"] = failure(false)
        val stopped = plan()
        assertNull(stopped.nextCall)
        assertEquals(JsonPrimitive(false), stopped.checkpoint["whole_pr_inventory_verified"])
        assertTrue(stopped.checkpoint["detail"].toString().contains(installed.take(12)))
        assertEquals(JsonPrimitive(false), stopped.checkpoint["source_review_verified"])
        val partial = GitHubReviewComparison.blockedFailure(stopped)
        assertEquals("PARTIAL", partial.taskOutcome)
        assertTrue(partial.message.contains("#2651"))
        assertFalse(partial.message.contains("8150"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("inventory_total_known"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("request_replay_allowed"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("completion_verified"))
        rows["fourth"] = row("inventory", "github_context", args(false), json("""{"base_sha":"$installed","head_sha":"$head","files":[{"filename":"app/Review.kt","status":"modified"}],"files_total":1,"has_more":false}"""))
        val scoped = plan()
        assertEquals(scoped.checkpoint.toString(), JsonPrimitive(true), scoped.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), scoped.checkpoint["whole_pr_review_verified"])
        assertEquals(JsonPrimitive(false), scoped.checkpoint["source_review_verified"])
    }

    @Test fun noRecoveryThroughRevocationAmbiguousMutationOrUnrelatedScope() {
        val rows = origin()
        for (change in listOf("""{"requires_reconciliation":true}""", """{"error_code":"AUTH_REQUIRED"}""", """{"execution":{}}""")) {
            rows["third"] = JsonObject(failure(true) + json(change))
            val blocked = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
            assertNull(blocked.nextCall)
            assertEquals("BLOCKED", GitHubReviewComparison.blockedFailure(blocked).taskOutcome)
        }
        rows["third"] = failure(true)
        assertNull(GitHubReviewComparison.plan(task, tools.take(1), rows)?.nextCall)
        val pair = GitHubAdaptiveReview.PairScope(repository, "accepted", "", installed, head)
        for (change in listOf("""{"repository":"other/repo"}""", """{"binding":"other"}""", """{"tool":"github_context__other"}""", """{"trusted":false}""")) {
            assertFalse(GitHubAdaptiveReview.attemptedInventory(pair, listOf(JsonObject(failure(false) + json(change)))))
        }
    }

    /**
     * E20-120. Both arms receive the same two PR observations and one remaining
     * comparison slot. The fixed sequence is list, metadata, patches. The
     * production planner selects the third read in the other arm. The same
     * planner assesses both outcomes without funding another acquisition.
     * Byte counts simulate the local transport limit, not elapsed time.
     */
    @Test fun sequentialControlAndPlannerShareTheSameComparisonBudget() {
        val cap = 4 * 1024 * 1024
        data class Case(val name: String, val inventoryBytes: Int, val patchBytes: Int, val valid: Boolean = true)
        data class Score(val verified: Int, val sizeRejections: Int)
        val cases = listOf(
            Case("small", 512, 512),
            Case("at-limit", 512, cap - 512),
            Case("patch-one-over", 512, cap - 511),
            Case("oversized-patches", 512, cap * 2),
            Case("oversized-inventory", cap + 1, 512),
            Case("wrong-head", 512, 512, false),
            Case("partial-tree", 512, 512, false),
            Case("access-denied", 512, 512, false)
        )
        fun measure(sequential: Boolean): Score {
            var verified = 0
            var rejections = 0
            for (case in cases) {
                val rows = origin()
                fun plan(acquire: Boolean) = requireNotNull(GitHubReviewComparison.plan(task, tools, rows, acquireSource = acquire, nowMillis = 1000L))
                val request = if (sequential) {
                    args(true)
                } else {
                    val read = plan(true).nextCalls.single()
                    assertEquals("github_context", read.name)
                    read.arguments
                }
                val patches = request["include_patches"] == JsonPrimitive(true)
                assertEquals(args(patches), request)
                val oversized = case.inventoryBytes + (if (patches) case.patchBytes else 0) > cap
                rows["comparison"] = when {
                    oversized -> {
                        rejections++
                        failure(patches)
                    }
                    case.name == "access-denied" -> JsonObject(failure(patches) + json("""{"error_code":"AUTH_REQUIRED","result":{}}"""))
                    else -> {
                        val revision = if (case.name == "wrong-head") base else head
                        val complete = case.name != "partial-tree"
                        val response = json(
                            """{"base_sha":"$installed","head_sha":"$revision","files":[{"filename":"app/Review.kt","status":"modified"}],
                            "files_total":1,"tree_complete":$complete,"file_inventory_complete":$complete,"has_more":false}"""
                        )
                        row("comparison", "github_context", request, response)
                    }
                }
                val checkpoint = plan(false).checkpoint
                val accepted = checkpoint["comparison_verified"] == JsonPrimitive(true)
                assertEquals(case.name, case.valid && !oversized, accepted)
                if (accepted) {
                    assertEquals(JsonPrimitive(installed), checkpoint["base_sha"])
                    assertEquals(JsonPrimitive(head), checkpoint["head_sha"])
                    verified++
                }
                for (key in listOf("whole_pr_inventory_verified", "whole_pr_review_verified", "source_review_verified")) {
                    assertFalse(case.name + " " + key, checkpoint[key] == JsonPrimitive(true))
                }
            }
            return Score(verified, rejections)
        }
        val control = measure(sequential = true)
        val planner = measure(sequential = false)
        assertEquals(Score(2, 3), control)
        assertEquals(if (GitHubAdaptiveReview.enabled) Score(4, 1) else control, planner)
        println("E20-120 cases=${cases.size} callsPerArm=${cases.size * 3} adaptive=${GitHubAdaptiveReview.enabled} sequential=$control planner=$planner")
    }

    private fun partialTree(patches: Boolean = true): JsonObject {
        val result = json(
            """{
                "owner":"tailscale-signin","repo":"GPT_Mobile_AI-improved","base_sha":"$installed","head_sha":"$head",
                "files_total":2,"total_pages":1,"page":1,"effective_per_page":100,"files_truncated":false,
                "files":[{"filename":"RELEASE_NOTES.md"},{"filename":"release-scope.json","patch_unavailable":true}],
                "tree_complete":false,"base_tree_complete":false,"head_tree_complete":false,"file_inventory_complete":false,
                "complete":false,"files_total_scope":"CONFIRMED_DIFFERENCES_ONLY","has_more":false,"upstream_has_more":false,
                "reason":"INCONSISTENT_REMOTE_PAGINATION","pagination_progress":{"schema":"github.pagination-progress.v1",
                "contiguous_from_first_page":true,"upstream_changed_during_traversal":false,"complete":false,"source_revision":"$head"}
            }"""
        )
        val dispatch = json(
            """{
                "success":false,"shared_result":false,"remote_mutation":false,"error_code":"GITHUB_PAGINATION_INCOMPLETE",
                "execution":{"schema":"github.dispatch.v1","tool":"github_context","phase":"OBSERVED","dispatched":true,
                "parent_result_successful":true,"http_status":200,"read_requests":1,"requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,
                "rejected_mutations":0,"unknown_mutations":0,"retry_allowance":{"retries_remaining":2,"retry_not_before_ms":0}}
            }"""
        )
        return JsonObject(row("partial-$patches", "github_context", args(patches), result) + dispatch)
    }

    @Test fun terminalPartialTreesAllowOnlyOneNarrowerReadAndNeverProveCoverage() {
        if (!GitHubAdaptiveReview.enabled) return
        val rows = origin()
        rows["legacy"] = partialTree()
        fun plan() = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertFalse(GitHubTransportRecovery.provenNoMutation(rows.getValue("legacy")))
        val recovery = plan()
        assertEquals(args(false), recovery.nextCall?.arguments)
        assertEquals("github_context", recovery.nextCall?.name)
        assertEquals(JsonPrimitive(installed), recovery.checkpoint["base_sha"])
        assertEquals(JsonPrimitive(base), recovery.checkpoint["pr_base_sha"])
        assertEquals(JsonPrimitive(false), recovery.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), recovery.checkpoint["whole_pr_inventory_verified"])
        rows["narrow"] = partialTree(false)
        val stopped = plan()
        assertNull(stopped.nextCall)
        val partial = GitHubReviewComparison.blockedFailure(stopped)
        assertEquals("PARTIAL", partial.taskOutcome)
        assertTrue(partial.message.contains("both trees"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("inventory_total_known"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("source_review_verified"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("completion_verified"))
        assertEquals(JsonPrimitive(false), partial.failureDetails?.get("request_replay_allowed"))
        rows["legacy-again"] = partialTree()
        assertNull(plan().nextCall)
    }

    @Test fun partialTreeCannotAuthorizeReplayThroughInvalidOrBlockedReceipts() {
        if (!GitHubAdaptiveReview.enabled) return
        val rows = origin()
        val valid = partialTree()
        for ((field, change) in listOf(
            "execution" to """{"phase":"LOCAL_OR_REPLAYED","dispatched":false}""",
            "execution" to """{"requires_reconciliation":true}""",
            "execution" to """{"unknown_mutations":1}""",
            "execution" to """{"http_status":403}""",
            "execution" to """{"read_requests":0}""",
            "execution" to """{"tool":"github_context__other"}""",
            "execution" to """{"parent_result_successful":false}""",
            "execution" to """{"retry_allowance":{"retries_remaining":0}}""",
            "execution" to """{"retry_allowance":{"retries_remaining":1,"retry_not_before_ms":12346}}""",
            "execution" to """{"retry_allowance":{"retries_remaining":1,"deadline_ms":12345}}""",
            "result" to """{"reason":"REPEATED_REMOTE_PAGE"}""",
            "result" to """{"base_sha":"$base"}""",
            "result" to """{"repo":"other"}""",
            "result" to """{"tree_walk":{"status":"BLOCKED"}}""",
            "result" to """{"has_more":true}""",
            "result" to """{"files_total":3}""",
            "result" to """{"view_cursor":"local-only"}""",
            "result" to """{"retry_after_ms":1000}"""
        )) {
            val changed = JsonObject(valid.getValue(field).jsonObject + json(change))
            rows["legacy"] = JsonObject(valid + (field to changed))
            val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, rows, nowMillis = 12345))
            assertNull(change, plan.nextCall)
            assertEquals(change, "BLOCKED", GitHubReviewComparison.blockedFailure(plan).taskOutcome)
        }
    }

    @Test fun partialBaseOnlyReadPinsTheObservedHeadForTheNextReviewStep() {
        if (!GitHubAdaptiveReview.enabled) return
        val rows = origin()
        val query = json("""{"action":"changes","base_sha":"$installed"}""")
        val result = json(
            """{"comparison_method":"PINNED_TREE_PAIR","base_sha":"$installed","head_sha":"$head","tree_complete":false,"files":[],
            "base_tree_sha":"${"a".repeat(40)}","head_tree_sha":"${"b".repeat(40)}","tree_walk":{"status":"IN_PROGRESS","directories_compared":4}}"""
        )
        rows["walk"] = row("walk", "github_context", query, result)
        val step = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals("PINNED_TREE_ADVANCE:4", step.localReadReason)
        assertEquals(JsonObject(args(false) + ("verify_live" to JsonPrimitive(true))), step.arguments)
        val pair = GitHubAdaptiveReview.PairScope(repository, "accepted", "", installed, head)
        for (selector in listOf("head", "ref", "branch", "commit_sha")) {
            val other = JsonObject(query + (selector to JsonPrimitive(base)))
            assertNull(GitHubAdaptiveReview.advance(pair, listOf(row("other", "github_context", other, result))))
        }
        val foreign = JsonObject(query + mapOf("owner" to JsonPrimitive("other"), "repo" to JsonPrimitive("repo")))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(row("foreign", "github_context", foreign, result))))
        assertNull(GitHubAdaptiveReview.advance(pair.copy(head = base), rows.values))
        assertNull(GitHubAdaptiveReview.advance(pair.copy(binding = "other"), rows.values))
    }

    @Test fun advancingWalksSurviveDispatchWithoutRelaxingTheRepeatGuard() {
        if (!GitHubAdaptiveReview.enabled) return
        val rows = origin()
        val used = mutableMapOf<String, Int>()
        for (wave in 1..24) {
            val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
            val call = requireNotNull(plan.nextCall)
            val admission = planToolBatch(listOf(call), 1, setOf(call.name), used, emptySet(), 64) { it.name }
            assertEquals("walk $wave", listOf(call), admission.executable)
            assertFalse("localReadReason" in call.arguments)
            if (wave > 1) {
                assertEquals("PINNED_TREE_ADVANCE:${(wave - 1) * 4}", call.localReadReason)
                val ordinary = call.copy(callId = "review-base-$wave", localReadReason = null)
                val same = mapOf(toolRepeatKey(ordinary) to 3, toolRepeatKey(call) to 3)
                val repeat = planToolBatch(listOf(ordinary, call), 2, setOf(call.name), same, emptySet(), 64) { it.name }
                assertEquals(setOf(ordinary.callId, call.callId), repeat.perToolSuppressedIds)
                assertTrue(planToolBatch(listOf(call), 0, setOf(call.name), used, emptySet(), 64) { it.name }.executable.isEmpty())
            }
            admission.acceptedByName.forEach { (key, count) -> used[key] = (used[key] ?: 0) + count }
            if (wave == 24) break
            val result = json(
                """{"comparison_method":"PINNED_TREE_PAIR","base_sha":"$installed","head_sha":"$head","tree_complete":false,"files":[],
                "base_tree_sha":"${"a".repeat(40)}","head_tree_sha":"${"b".repeat(40)}","tree_walk":{"status":"IN_PROGRESS","directories_compared":${wave * 4}}}"""
            )
            rows["walk-$wave"] = row("walk-$wave", call.name, call.arguments, result)
        }
        assertEquals(24, used.size)
    }

    @Test fun onlyGrowingPinnedTreeReadsMayContinueAndWavesAreFinite() {
        val pair = GitHubAdaptiveReview.PairScope(repository, "accepted", "", installed, head)
        fun page(n: Int, status: String = "IN_PROGRESS") = row(
            "p$n",
            "github_context",
            args(false),
            json("""{"comparison_method":"PINNED_TREE_PAIR","base_sha":"$installed","head_sha":"$head","tree_complete":false,"base_tree_sha":"${"a".repeat(40)}","head_tree_sha":"${"b".repeat(40)}","tree_walk":{"status":"$status","directories_compared":$n}}""")
        )
        assertEquals(JsonPrimitive(true), GitHubAdaptiveReview.advance(pair, listOf(page(4), page(8)))?.arguments?.get("verify_live"))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(page(4), page(4))))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(page(4), page(8, "BLOCKED"))))
        // The installed-to-observed pair has 24 confirmed files with one
        // directory still outstanding after nine walks. Only wave ten can
        // establish all 25 files. Equal or declining progress must stop.
        val nineWalks = (1..9).map { page(it * 4) }
        assertEquals(36, GitHubAdaptiveReview.advance(pair, nineWalks)?.directories)
        assertNull(GitHubAdaptiveReview.advance(pair, nineWalks + page(36)))
        assertNull(GitHubAdaptiveReview.advance(pair, nineWalks + page(32)))
        assertNull(GitHubAdaptiveReview.advance(pair, nineWalks + page(37, "COMPLETE")))
        assertEquals(44, GitHubAdaptiveReview.advance(pair, (1..11).map { page(it * 4) })?.directories)
        val deployment = (1..23).map { page(it * 4) }
        assertEquals(92, GitHubAdaptiveReview.advance(pair, deployment)?.directories)
        assertNull(GitHubAdaptiveReview.advance(pair, deployment + page(93, "COMPLETE")))
        assertNull(GitHubAdaptiveReview.advance(pair, deployment + page(92)))
        assertEquals(124, GitHubAdaptiveReview.advance(pair, (1..31).map { page(it * 4) })?.directories)
        assertNull(GitHubAdaptiveReview.advance(pair, (1..32).map { page(it * 4) }))
        val malformed = json(page(4).toString().replace("a".repeat(40), "not-a-tree"))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(malformed)))
        assertNull(GitHubAdaptiveReview.advance(pair.copy(base = base), listOf(page(4))))
        assertNull(GitHubAdaptiveReview.advance(pair, listOf(page(4), failure(false))))
    }
}
