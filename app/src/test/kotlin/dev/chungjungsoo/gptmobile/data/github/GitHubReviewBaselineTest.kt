package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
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

class GitHubReviewBaselineTest {
    @Test fun comparisonCoverageSeparatesObservedSourceFromPendingFilesAndReviewAcceptance() {
        val compared = receipt("github_context", json("""{"action":"changes","base_sha":"$base","commit_sha":"$head"}"""), json("""{"base_sha":"$base","head_sha":"$head","files":[{"filename":"A.kt"},{"filename":"B.kt"}],"has_more":false}"""))
        val source = JsonObject(
            receipt("github_read", json("""{"commit_sha":"$head"}"""), json("""{"commit_sha":"$head","items":[{"path":"A.kt","commit_sha":"$head","sha":"${"c".repeat(40)}","expected_blob_sha":"${"c".repeat(40)}","content":"fun observed() = true","start_line":1,"end_line":1,"total_lines":1,"range_complete":true}]}""")) +
                ("source_head_sha" to JsonPrimitive(head))
        )
        val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $base", tools, mapOf("status" to context(), "comparison" to compared, "source" to source)))
        assertEquals(JsonPrimitive("READ_CHANGED_SOURCE"), plan.checkpoint["state"])
        val coverage = plan.checkpoint.getValue("comparison_coverage").jsonObject
        assertEquals(JsonPrimitive(true), coverage["pages_complete"])
        assertEquals(JsonPrimitive(2), coverage["changed_files_observed"])
        assertEquals(JsonPrimitive(1), coverage["changed_files_with_source_observation"])
        assertEquals(JsonPrimitive(1), coverage["changed_files_without_source_observation"])
        assertEquals(JsonPrimitive(false), coverage["source_review_verified"])
    }

    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val review = "Review the selected branch against its base."
    private val tools = listOf(
        AgentToolDefinition("github_context", "Read repository context", json("""{"type":"object","properties":{"action":{"type":"string"},"ref":{"type":"string"},"base_sha":{"type":"string"},"commit_sha":{"type":"string"},"include_patches":{"type":"boolean"}},"required":["action"],"additionalProperties":false}""")),
        AgentToolDefinition("github_pr", "Read pull requests", json("""{"type":"object","properties":{"action":{"type":"string"},"state":{"type":"string"},"per_page":{"type":"integer"}},"required":["action"],"additionalProperties":false}"""))
    )

    @Test fun anUnmeasuredFindingDoesNotAcceptOrRestartAnAlreadyObservedComparison() {
        val requirement = "Inspect the exact head and base revisions and changed files"
        val task = "$review\nBaseline: $base\n$requirement"
        val id = GitHubRequestCompletion.id(requirement)
        val compared = receipt(
            "github_context",
            json("""{"action":"changes","base_sha":"$base","commit_sha":"$head"}"""),
            json("""{"base_sha":"$base","head_sha":"$head","files":[{"filename":"A.kt"}],"has_more":false}""")
        )
        val records = mapOf("status" to context(), "comparison" to compared)
        fun evaluate(status: String, kind: String): JsonObject {
            val claims = listOf(
                json("""{"kind":"fact","status":"VERIFIED","receipt_id":"comparison"}"""),
                json("""{"kind":"$kind","status":"$status"}""")
            )
            val answer = json("""{"requirement_claims":{"$id":[0,1]}}""")
            val report = GitHubRequestCompletion.evaluate(task, claims, answer, records)
            assertEquals(JsonPrimitive(false), report["completion_verified"])
            return GitHubAcceptanceWork.outstanding(report).single { it["id"] == JsonPrimitive(id) }
        }
        val incomplete = evaluate("NOT_MEASURED", "not_measured")
        assertEquals(JsonPrimitive("BLOCKED"), incomplete["acceptance_state"])
        assertEquals(JsonPrimitive("ACCEPTANCE_MAPPING_REQUIRED"), incomplete["acceptance_mismatch"])
        assertTrue(GitHubAcceptanceWork.reuseLinkedEvidence(incomplete))
        assertFalse(GitHubAcceptanceWork.reuseLinkedEvidence(evaluate("CONTRADICTED", "fact")))
    }

    @Test fun discoveryCanRestoreTheBoundReviewStatusToolWithoutReplayingAnAcquisition() {
        val discovery = AgentToolDefinition(GitHubAuthorizedCatalog.TOOL, "Discover", json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}}},"additionalProperties":false}"""))
        val scoped = tools.first().copy(name = "github_context__selected")
        val available = listOf(discovery)
        val authorized = listOf(scoped, discovery)
        val next = requireNotNull(GitHubReviewComparison.plan(review, available, emptyMap(), authorized)?.nextCall)
        assertEquals(discovery.name, next.name)
        assertEquals(json("""{"names":["github_context__selected"]}"""), next.arguments)
        val observed = mapOf("discover" to receipt(discovery.name, next.arguments, json("{}")))
        val acquired = requireNotNull(GitHubReviewComparison.plan(review, available, observed, authorized))
        assertNull(acquired.nextCall)
        assertEquals(JsonPrimitive("STATUS_ACQUISITION_UNAVAILABLE"), acquired.checkpoint["github_prerequisite_observation"])
        val ambiguous = requireNotNull(GitHubReviewComparison.plan(review, available, emptyMap(), authorized + scoped.copy(name = "github_context__other")))
        assertNull(ambiguous.nextCall)
        assertEquals(JsonPrimitive("STATUS_CONNECTION_AMBIGUOUS"), ambiguous.checkpoint["github_prerequisite_observation"])
        val hidden = requireNotNull(GitHubReviewComparison.plan(review, emptyList(), emptyMap(), authorized))
        assertEquals(JsonPrimitive("STATUS_DISCOVERY_UNAVAILABLE"), hidden.checkpoint["github_prerequisite_observation"])
        assertNull(GitHubReviewComparison.plan(review, available, emptyMap(), available)?.nextCall)
        assertEquals(scoped.name, GitHubReviewComparison.plan(review, listOf(scoped, discovery), observed, authorized)?.nextCall?.name)
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun receipt(tool: String, arguments: JsonObject, data: JsonObject, repository: String = "owner/repo", success: Boolean = true) = buildJsonObject {
        put("repository", repository)
        put("trusted", true)
        put("verification_eligible", true)
        put("success", success)
        put("tool", tool)
        put("arguments", arguments)
        put("result", data)
    }

    private fun context() = receipt("github_context", json("""{"action":"status"}"""), json("""{"branch":"main","commit_sha":"$head","repository":{"default_branch":"main"}}"""))
    private fun featureContext() = receipt("github_context", json("""{"action":"status"}"""), json("""{"branch":"feature","commit_sha":"$head","default_branch":"main"}"""))
    private fun noPulls() = receipt("github_pr", json("""{"action":"list","state":"open","per_page":100}"""), json("""{"items":[],"has_more":false}"""))
    private fun matchingPull() = receipt("github_pr", json("""{"action":"list"}"""), json("""{"items":[{"head":{"sha":"$head"},"base":{"sha":"${"c".repeat(40)}"}}],"has_more":false}"""))
    private fun resolved(ref: String, repository: String = "owner/repo", success: Boolean = true, action: String = "commit") = receipt(
        "github_context",
        buildJsonObject {
            put("action", action)
            put("ref", ref)
        },
        buildJsonObject { if (success) put("commit_sha", base) },
        repository,
        success
    )

    private fun failed(ref: String, code: String, action: String = "commit") = JsonObject(resolved(ref, success = false, action = action) + ("error_code" to JsonPrimitive(code)))

    @Test fun answeredBaselineSurvivesContinuationEnvelopes() {
        val chooser = AgentToolDefinition("github_decide", "Choose", json("{}"), capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.USER_DECISION))
        val records = linkedMapOf("status" to context(), "parent" to receipt("github_context", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"}]}""")))
        val question = requireNotNull(GitHubReviewComparison.plan(review, tools + chooser, records)?.nextCall)
        records[question.callId] = JsonObject(
            receipt(question.name, question.arguments, json("""{"cancelled":false,"user_answer":"Before this commit (${base.take(12)})"}""")) + mapOf(
                "call_id" to JsonPrimitive(question.callId),
                "shared_result" to JsonPrimitive(true),
                "dispatched" to JsonPrimitive(false)
            )
        )
        val continued = GitHubTaskContinuity.resolved("yes", review)
        val continuedAgain = GitHubTaskContinuity.resolved("continue the work", continued)
        for (task in listOf(review, continued, continuedAgain)) {
            val compare = requireNotNull(GitHubReviewComparison.plan(task, tools + chooser, records, resumeTurn = "12:47")?.nextCall)
            assertEquals(JsonPrimitive(base), compare.arguments["base_sha"])
            assertEquals(JsonPrimitive(head), compare.arguments["commit_sha"])
        }
    }

    @Test fun cancelledBaselineReopensOncePerExplicitTurnAndKeepsThePinnedHead() {
        val chooser = AgentToolDefinition("github_decide", "Choose", json("{}"), capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.USER_DECISION))
        val available = tools + chooser
        val records = linkedMapOf("status" to context(), "parent" to receipt("github_context", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"}]}""")))
        fun plan(turn: String? = null) = requireNotNull(GitHubReviewComparison.plan(review, available, records, resumeTurn = turn))
        fun save(call: dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall, cancelled: Boolean) {
            val result = buildJsonObject {
                put("cancelled", cancelled)
                if (!cancelled) put("user_answer", "Before this commit (${base.take(12)})")
            }
            records[call.callId] = JsonObject(
                receipt(call.name, call.arguments, result, success = !cancelled) + mapOf(
                    "call_id" to JsonPrimitive(call.callId),
                    "shared_result" to JsonPrimitive(true),
                    "dispatched" to JsonPrimitive(false)
                )
            )
        }
        val original = requireNotNull(plan().nextCall)
        save(original, true)
        assertNull(plan().nextCall)
        assertEquals(JsonPrimitive("PAUSED_USER_CANCELLED"), plan().checkpoint["state"])
        assertEquals("PAUSED", GitHubReviewComparison.blockedFailure(plan()).taskOutcome)
        assertEquals(JsonPrimitive(false), GitHubReviewComparison.blockedFailure(plan()).failureDetails?.get("automatic_retry_allowed"))
        val reopened = requireNotNull(plan("12:45").nextCall)
        assertEquals(original.arguments, reopened.arguments)
        assertFalse(original.callId == reopened.callId)
        save(reopened, true)
        assertNull(plan("12:45").nextCall)
        assertNull(plan().nextCall)
        val resumed = requireNotNull(plan("12:46").nextCall)
        save(resumed, false)
        for (turn in listOf(null, "12:46", "12:47")) {
            val compare = requireNotNull(plan(turn).nextCall)
            assertEquals(JsonPrimitive(base), compare.arguments["base_sha"])
            assertEquals(JsonPrimitive(head), compare.arguments["commit_sha"])
        }
    }

    @Test fun explicitCurrentSourceAuditDoesNotInventADiffBaseline() {
        for (task in listOf("Review current source on this branch for correctness findings with file/line references", "Audit existing implementation on main", "Inspect the source snapshot on the current branch")) {
            assertTrue(task, GitHubReviewComparison.snapshotRequested(task))
            assertFalse(task, GitHubReviewComparison.requiresComparison(task))
            assertNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context())))
        }
        assertTrue(GitHubReviewComparison.requiresComparison("Review current source on this branch against release/stable"))
        assertTrue(GitHubReviewComparison.requiresComparison("Review current source based on the latest PR"))
    }

    @Test fun inlineFirstParentDecisionContinuesTheSameReviewAtPinnedRevisions() {
        val chooser = AgentToolDefinition("github_decide", "Choose", json("{}"), capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.USER_DECISION))
        val available = tools + chooser
        val parents = receipt("github_context", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"},{"sha":"${"c".repeat(40)}"}]}"""))
        val observations = mapOf("head" to context(), "parents" to parents)
        val offered = requireNotNull(GitHubReviewComparison.plan(review, available, observations)?.nextCall)
        assertEquals("github_decide", offered.name)
        val answer = JsonObject(
            receipt(offered.name, offered.arguments, json("""{"user_answer":"Before this commit (${base.take(12)})","cancelled":false}""")) + mapOf(
                "call_id" to JsonPrimitive(offered.callId),
                "shared_result" to JsonPrimitive(true),
                "dispatched" to JsonPrimitive(false)
            )
        )
        val comparison = requireNotNull(GitHubReviewComparison.plan(review, available, observations + ("decision" to answer))?.nextCall)
        assertEquals(JsonPrimitive("changes"), comparison.arguments["action"])
        assertEquals(JsonPrimitive(base), comparison.arguments["base_sha"])
        assertEquals(JsonPrimitive(head), comparison.arguments["commit_sha"])
    }

    @Test fun oversizedComparisonHasOneNarrowerReadAtTheOriginalPairAndPreservesItsCause() {
        val task = "$review\nBaseline: $base"
        val rows = linkedMapOf("status" to context())
        fun plan() = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        val first = requireNotNull(plan().nextCall)
        val execution = json("""{"schema":"github.dispatch.v1","phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0,"http_status":200}""")
        fun failure(arguments: JsonObject, id: String) = JsonObject(
            receipt("github_context", arguments, json("{}"), success = false) + mapOf(
                "error_code" to JsonPrimitive("GITHUB_RESPONSE_TOO_LARGE"),
                "call_id" to JsonPrimitive(id),
                "dispatched" to JsonPrimitive(true),
                "execution" to execution
            )
        )
        assertEquals(JsonPrimitive(!GitHubAdaptiveReview.enabled), first.arguments["include_patches"])
        // Rehydrate the pre-migration patch-first attempt, even in inventory-first builds.
        rows["initial"] = failure(JsonObject(first.arguments + ("include_patches" to JsonPrimitive(true))), "first")
        val narrowed = requireNotNull(plan().nextCall)
        assertEquals(first.name, narrowed.name)
        assertEquals(JsonObject(first.arguments + ("include_patches" to JsonPrimitive(false))), narrowed.arguments)
        rows["retry"] = failure(narrowed.arguments, "second")
        assertNull(plan().nextCall)
        val blocked = GitHubReviewComparison.blockedFailure(plan())
        assertEquals("GITHUB_RESPONSE_TOO_LARGE", blocked.errorCode)
        assertEquals(JsonPrimitive("second"), blocked.failureDetails?.get("causal_id"))
        assertEquals(JsonPrimitive(200), blocked.failureDetails?.get("http_status"))
        rows.remove("retry")
        rows["initial"] = JsonObject(rows.getValue("initial") + ("requires_reconciliation" to JsonPrimitive(true)))
        assertNull(plan().nextCall)
    }

    @Test fun missingHeadPreservesTheCauseOfTheSelectedStatusRead() {
        val status = JsonObject(context() + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("NETWORK_TIMEOUT")))
        val plan = requireNotNull(GitHubReviewComparison.plan(review, tools, mapOf("status" to status)))
        assertNull(plan.nextCall)
        val failure = GitHubReviewComparison.blockedFailure(plan)
        assertEquals("NETWORK_TIMEOUT", failure.errorCode)
        assertEquals(JsonPrimitive("STATUS_READ_FAILED"), failure.failureDetails?.get("github_prerequisite_observation"))
        val absent = requireNotNull(GitHubReviewComparison.plan(review, emptyList(), emptyMap()))
        assertEquals(JsonPrimitive("STATUS_TOOL_NOT_EXPOSED"), absent.checkpoint["github_prerequisite_observation"])
    }

    @Test fun blockedComparisonPreservesOnlyTheConcreteFailedLookupCause() {
        val original = JsonObject(failed("release/stable", "GITHUB_REF_UNAVAILABLE") + ("call_id" to JsonPrimitive("baseline-lookup")))
        val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: release/stable", tools, mapOf("status" to context(), "failed" to original)))
        val failure = GitHubReviewComparison.blockedFailure(plan)
        assertEquals(JsonPrimitive("baseline-lookup"), failure.failureDetails?.get("causal_id"))
        assertEquals(JsonPrimitive("TOOL_CALL"), failure.failureDetails?.get("causal_provenance"))
        assertEquals(JsonPrimitive("GITHUB_REF_UNAVAILABLE"), failure.failureDetails?.get("causal_failure_code"))
        val withoutCall = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: release/stable", tools, mapOf("status" to context(), "failed" to failed("release/stable", "GITHUB_REF_UNAVAILABLE"))))
        assertFalse(requireNotNull(GitHubReviewComparison.blockedFailure(withoutCall).failureDetails).containsKey("causal_id"))
        val unclassified = JsonObject(original + ("error_code" to JsonPrimitive("UNRECOGNIZED_PRIVATE_ERROR")))
        val unknown = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: release/stable", tools, mapOf("status" to context(), "failed" to unclassified)))
        assertFalse(requireNotNull(GitHubReviewComparison.blockedFailure(unknown).failureDetails).containsKey("causal_failure_code"))
    }

    @Test fun toolAndIssueReviewsOnABranchDoNotBecomeChangedSourceReviews() {
        for (task in listOf("Review all GitHub tools on the selected branch", "Review open issues on this branch", "Review this session and list the branch status", "Review the integration test results on branch main", "Review source tool permissions on this branch", "Review code test results on this branch", "Explain this quoted request: `Review code on this branch`")) {
            assertFalse(task, GitHubReviewComparison.matches(task))
            assertNull(task, GitHubReviewComparison.plan(task, tools, mapOf("status" to context(), "prs" to noPulls())))
        }
    }

    @Test fun directBranchAndChangedSourceReviewsStillRequireAComparison() {
        for (task in listOf(review, "Please review this branch", "Review and fix the selected branch", "Review changes on our current branch", "Review changes in current branch", "Review the diff for the feature branch", "Review code on this branch", "Review source on the selected branch", "Review the source code in our current branch", "Review code/source on this branch", "[github-workflow-preset:review_branch]")) {
            assertTrue(task, GitHubReviewComparison.matches(task))
            assertTrue(task, GitHubReviewComparison.requiresComparison(task))
            assertTrue(task, requireNotNull(GitHubReviewComparison.incompleteReason(task, mapOf("status" to context(), "prs" to noPulls()))).contains("Baseline:"))
        }
    }

    @Test fun latestPullReviewRequiresAnAuthorizedPrTargetInsteadOfTheSelectedBranchBaseline() {
        val task = "Review the latest PR branch"
        val observations = mapOf("status" to context(), "prs" to noPulls())
        assertTrue(GitHubReviewComparison.matches(task))
        assertTrue(GitHubReviewComparison.requiresComparison(task))
        assertTrue(GitHubReviewComparison.latestPullRequested(task))
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, observations))
        assertEquals(JsonPrimitive("HEAD_REQUIRED"), plan.checkpoint["state"])
        assertEquals(JsonPrimitive("LATEST_OPEN_PR"), plan.checkpoint["requested_pr_selector"])
        assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        assertNull(plan.checkpoint["head_sha"])
        assertNull(plan.checkpoint["base_sha"])
        assertNull(plan.nextCall)
        val reason = requireNotNull(GitHubReviewComparison.incompleteReason(task, observations))
        assertTrue(reason.contains("Select an authorized repository"))
        assertFalse(reason.contains("Baseline:"))
    }

    @Test fun workflowPresetDoesNotInterpretHeadBaseRevisionsAsALiteralBaseline() {
        val task = "Review the selected branch against its base.\nAcceptance criteria:\n- Inspect the exact head/base revisions and changed files\n[github-workflow-preset:review_branch]"
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context(), "prs" to noPulls())))
        assertEquals(JsonPrimitive("HEAD_REQUIRED"), plan.checkpoint["state"])
        assertEquals(json("""{"action":"commit","ref":"$head"}"""), plan.nextCall?.arguments)
        val explicit = requireNotNull(GitHubReviewComparison.plan(task + "\nBaseline: release/stable", tools, mapOf("status" to context())))
        assertEquals(JsonPrimitive("release/stable"), explicit.nextCall?.arguments?.get("ref"))
    }

    @Test fun defaultBranchWithoutBaselineStaysBlockedWithoutInventingAComparison() {
        for (task in listOf(review, "Review the selected branch against its base branch", "Review this branch against its baseline\nAcceptance criteria: inspect the source")) {
            val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context(), "prs" to noPulls())))
            assertEquals(task, JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive(true), plan.checkpoint["user_input_required"])
            assertFalse(plan.checkpoint.containsKey("base_sha"))
            assertNull(plan.nextCall)
            assertTrue(plan.checkpoint.toString().contains("Baseline:"))
            val failure = GitHubReviewComparison.blockedFailure(plan)
            assertEquals("REVIEW_INPUT_REQUIRED", failure.errorCode)
            assertTrue(failure.transportComplete)
            assertEquals(JsonPrimitive("SELECT_REVIEW_BASELINE"), failure.failureDetails?.get("next_action"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        }
    }

    @Test fun defaultBranchAsksForBaselineWithoutSpendingCallsOnPrInventory() {
        // A user-selected main branch is not a review of every unrelated open PR.
        // The exported regression repeatedly spent a run before asking for a base.
        val missing = requireNotNull(GitHubReviewComparison.plan(review, tools, mapOf("status" to context())))
        assertEquals(JsonPrimitive("BASELINE_REQUIRED"), missing.checkpoint["state"])
        assertEquals(JsonPrimitive(true), missing.checkpoint["user_input_required"])
        assertNull(missing.nextCall)
        assertFalse(missing.checkpoint.containsKey("base_sha"))
        assertTrue(missing.checkpoint.toString().contains("Baseline:"))
    }

    @Test fun defaultBranchCanStillUseAnAlreadyObservedExactPrHeadAndBase() {
        val matching = requireNotNull(
            GitHubReviewComparison.plan(review, tools, mapOf("status" to context(), "pr" to matchingPull()))
        )
        assertEquals(JsonPrimitive("OBSERVED_PR_BASE"), matching.checkpoint["comparison_policy"])
        assertEquals(JsonPrimitive("COMPARE_REQUIRED"), matching.checkpoint["state"])
        assertEquals(JsonPrimitive("c".repeat(40)), matching.nextCall?.arguments?.get("base_sha"))
        assertEquals(JsonPrimitive(head), matching.nextCall?.arguments?.get("commit_sha"))
    }

    /** The recorded run stopped after 23 seconds with a question that had one concrete answer. */
    @Test fun theReviewPresetComparesTheDefaultBranchWithItsPreviousState() {
        val chooser = AgentToolDefinition("github_decide", "Choose", json("{}"), capabilities = setOf(dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability.USER_DECISION))
        val preset = GitHubWorkflowPreset.selected("review_branch").prompt()
        val commit = receipt("github_context", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"},{"sha":"${"d".repeat(40)}"}]}"""))
        val observed = mapOf("status" to context(), "commit" to commit)
        val plan = requireNotNull(GitHubReviewComparison.plan(preset, tools + chooser, observed))
        assertEquals(JsonPrimitive(GitHubReviewComparison.PRESET_PARENT), plan.checkpoint["comparison_policy"])
        assertEquals("changes", (plan.nextCall?.arguments?.get("action") as JsonPrimitive).content)
        assertEquals(JsonPrimitive(base), plan.nextCall?.arguments?.get("base_sha"))
        assertEquals(JsonPrimitive(head), plan.nextCall?.arguments?.get("commit_sha"))
        // A named base still wins, a written request is still asked, and a first commit has no earlier state.
        val named = requireNotNull(GitHubReviewComparison.plan("$preset\nBaseline: release/stable", tools + chooser, observed))
        assertEquals(JsonPrimitive("release/stable"), named.nextCall?.arguments?.get("ref"))
        assertEquals("github_decide", GitHubReviewComparison.plan(review, tools + chooser, observed)?.nextCall?.name)
        val root = JsonObject(commit + ("result" to json("""{"commit_sha":"$head","parents":[]}""")))
        assertEquals("github_decide", GitHubReviewComparison.plan(preset, tools + chooser, mapOf("status" to context(), "commit" to root))?.nextCall?.name)
    }

    @Test fun reviewPresetRetainsTheObservedFirstParentInTheModelPrompt() {
        val preset = GitHubWorkflowPreset.selected("review_branch").prompt()
        val commit = receipt("github_context", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"},{"sha":"${"d".repeat(40)}"}]}"""))
        val observed = mapOf("status" to context(), "commit" to commit)
        val plan = requireNotNull(GitHubReviewComparison.plan(preset, tools, observed))
        val note = (plan.checkpoint.getValue("scope_note") as JsonPrimitive).content
        assertTrue(note.contains("base_sha=$base (observed first parent)"))
        assertTrue(note.contains("head_sha=$head"))
        assertEquals(JsonPrimitive(false), plan.checkpoint["user_input_required"])
        assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        assertTrue(GitHubReviewComparison.CORE_INSTRUCTION.contains(GitHubReviewComparison.PRESET_PARENT))
        assertTrue(GitHubExecutionContinuation.prompt(preset, "Continue", observed, null).contains(note))
        val compactBudget = GitHubContinuationBudget(4096, 512, "Review", emptyList(), 4096)
        val compact = GitHubExecutionContinuation.prompt(preset, "Continue", observed, null, budget = compactBudget)
        assertTrue(compact.contains("Retained receipts:"))
        assertTrue(compact.contains(note))
        assertEquals("", GitHubReviewComparison.presetScope(review, observed))
        assertEquals("", GitHubReviewComparison.presetScope("$preset\nBaseline: release/stable", observed))
        assertEquals("", GitHubReviewComparison.presetScope(preset, observed - "commit"))
        for (invalid in listOf(
            JsonObject(commit + ("trusted" to JsonPrimitive(false))),
            JsonObject(commit + ("tool" to JsonPrimitive("github_context__other"))),
            JsonObject(commit + ("result" to json("""{"commit_sha":"$head","parents":[{"sha":"${"0".repeat(40)}"}]}"""))),
            JsonObject(commit + ("result" to json("""{"commit_sha":"$head","parents":[{"sha":"$head"}]}"""))),
            JsonObject(commit + ("result" to json("""{"commit_sha":"$head","parents":[]}""")))
        )) {
            assertEquals("", GitHubReviewComparison.presetScope(preset, observed + ("commit" to invalid)))
        }
    }

    @Test fun quotedPresetAndDefaultHeadBaselineCannotStartAnImplicitComparison() {
        val marker = "[github-workflow-preset:review_branch]"
        val observed = mapOf(
            "status" to context(),
            "commit" to receipt("github_context", json("""{"action":"commit","ref":"main"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"}]}"""))
        )
        for (task in listOf(
            "$review\nLog entry: `$marker`",
            "$review\n> $marker",
            "$review\nBaseline: $head",
            "$review\nBaseline: main"
        )) {
            val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, observed))
            assertEquals(task, JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertEquals(task, JsonPrimitive(true), plan.checkpoint["user_input_required"])
            assertEquals(task, "REVIEW_INPUT_REQUIRED", GitHubReviewComparison.blockedFailure(plan).errorCode)
            assertNull(plan.nextCall)
            assertEquals("", GitHubReviewComparison.presetScope(task, observed))
        }
    }

    @Test fun completeShippedReviewPresetNeverTreatsHeadBaseProseAsARef() {
        val preset = GitHubWorkflowPreset.selected("review_branch").prompt()
        assertTrue(preset.contains("head/base revisions"))
        for (task in listOf(preset, preset.replace("head/base", "base/head"), preset + "\nInspect feature/base and base/head source paths.")) {
            val missing = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context(), "prs" to noPulls())))
            assertEquals(JsonPrimitive("HEAD_REQUIRED"), missing.checkpoint["state"])
            assertEquals(json("""{"action":"commit","ref":"$head"}"""), missing.nextCall?.arguments)
            val feature = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to featureContext(), "prs" to noPulls())))
            assertEquals(JsonPrimitive("main"), feature.nextCall?.arguments?.get("ref"))
            val explicit = requireNotNull(GitHubReviewComparison.plan("$task\nBaseline: release/stable", tools, mapOf("status" to context())))
            assertEquals(JsonPrimitive("release/stable"), explicit.nextCall?.arguments?.get("ref"))
            val observed = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to featureContext(), "prs" to matchingPull())))
            assertEquals(JsonPrimitive("changes"), observed.nextCall?.arguments?.get("action"))
            assertEquals(JsonPrimitive("c".repeat(40)), observed.nextCall?.arguments?.get("base_sha"))
            assertEquals(JsonPrimitive(head), observed.nextCall?.arguments?.get("commit_sha"))
        }
    }

    @Test fun explicitTagBranchAndShortCommitResolveBeforeComparingPinnedRevisions() {
        for (ref in listOf("v0.9.66.7", "release/stable", "97f10ff7a1f3")) {
            val task = "$review\nBaseline: $ref"
            val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context())))
            assertEquals(JsonPrimitive("BASE_REF_REQUIRED"), plan.checkpoint["state"])
            assertEquals("github_context", plan.nextCall?.name)
            assertEquals(
                buildJsonObject {
                    put("action", "commit")
                    put("ref", ref)
                },
                plan.nextCall?.arguments
            )
            assertFalse(plan.checkpoint.containsKey("base_sha"))
            val pinned = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context(), "baseline" to resolved(ref))))
            assertEquals(JsonPrimitive("EXPLICIT_BASE_REF"), pinned.checkpoint["comparison_policy"])
            assertEquals(JsonPrimitive(base), pinned.checkpoint["base_sha"])
            assertEquals(JsonPrimitive(head), pinned.nextCall?.arguments?.get("commit_sha"))
            assertEquals(JsonPrimitive(base), pinned.nextCall?.arguments?.get("base_sha"))
        }
    }

    @Test fun quotedLiteralRefsAreAcceptedOnlyAfterTheUserBaselineSelector() {
        for (literal in listOf("`release/stable`", "\"release/stable\"", "'release/stable'", "“release/stable”")) {
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $literal", tools, mapOf("status" to context())))
            assertEquals(JsonPrimitive("release/stable"), plan.nextCall?.arguments?.get("ref"))
        }
        for (excerpt in listOf("\"Baseline: release/stable\"", "`Baseline: release/stable`", "```text\nBaseline: release/stable\n```", "> Baseline: `release/stable`")) {
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nHistorical excerpt:\n$excerpt", tools, mapOf("status" to context(), "prs" to noPulls())))
            assertEquals(excerpt, JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertNull(plan.nextCall)
        }
    }

    @Test fun explicitFullShaIsNormalizedWithoutAnUnnecessaryResolution() {
        val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: `${base.uppercase()}`", tools, mapOf("status" to context())))
        assertEquals(JsonPrimitive("EXPLICIT_BASE_SHA"), plan.checkpoint["comparison_policy"])
        assertEquals(JsonPrimitive(base), plan.checkpoint["base_sha"])
        assertEquals(JsonPrimitive("changes"), plan.nextCall?.arguments?.get("action"))
    }

    @Test fun explicitLiteralRefsCannotSilentlyFallBackToAnObservedPrBase() {
        for (ref in listOf("v1.0+build.2", "_baseline", "feature/_name+suffix", "branch/stable", "tag+stable", "ref/stable", "default")) {
            for (literal in listOf(ref, "`$ref`", "\"$ref\"")) {
                val task = "Review this branch.\nBaseline: $literal"
                val receipts = mapOf("status" to featureContext(), "pr" to matchingPull())
                val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts))
                assertEquals(task, JsonPrimitive("BASE_REF_REQUIRED"), plan.checkpoint["state"])
                assertEquals(JsonPrimitive("EXPLICIT_BASE_REF"), plan.checkpoint["comparison_policy"])
                assertEquals(JsonPrimitive(ref), plan.nextCall?.arguments?.get("ref"))
                assertFalse(plan.checkpoint.containsKey("base_sha"))
                val pinned = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts + ("baseline" to resolved(ref))))
                assertEquals(JsonPrimitive(base), pinned.nextCall?.arguments?.get("base_sha"))
                assertEquals(JsonPrimitive(head), pinned.nextCall?.arguments?.get("commit_sha"))
            }
            if (ref != "default") {
                val implicit = requireNotNull(GitHubReviewComparison.plan("Review this branch against $ref", tools, mapOf("status" to featureContext(), "pr" to matchingPull())))
                assertEquals(JsonPrimitive(ref), implicit.nextCall?.arguments?.get("ref"))
            }
        }
    }

    @Test fun malformedOrUnsupportedExplicitSelectorsCannotAuthorizeAnotherComparison() {
        val selectors = listOf("", "main release/stable", "`release candidate`", "release^candidate", "release[0]", "a".repeat(256), "\"unterminated")
            .map { "Baseline: $it" } + listOf("against release^candidate", "against `release candidate`", "against release!candidate", "against release,candidate", "against release;candidate")
        for (selector in selectors) {
            val plan = requireNotNull(GitHubReviewComparison.plan("Review this branch.\n$selector", tools, mapOf("status" to featureContext(), "pr" to matchingPull())))
            assertEquals(selector, JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive(true), plan.checkpoint["user_input_required"])
            assertFalse(plan.checkpoint.containsKey("base_sha"))
            assertNull(plan.nextCall)
            assertEquals("REVIEW_INPUT_REQUIRED", GitHubReviewComparison.blockedFailure(plan).errorCode)
        }
    }

    @Test fun conflictingExplicitBaselinesRequireOneUnambiguousSelection() {
        for (selectors in listOf("Baseline: main\nBaseline: release/stable", "Baseline: `main`\nAgainst: `release/stable`", "against main\nBaseline: release/stable")) {
            val plan = requireNotNull(GitHubReviewComparison.plan("Review this branch.\n$selectors", tools, mapOf("status" to featureContext(), "pr" to matchingPull())))
            assertEquals(selectors, JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertNull(plan.nextCall)
            assertFalse(plan.checkpoint.containsKey("base_sha"))
        }
        val repeated = requireNotNull(GitHubReviewComparison.plan("Review this branch against main\nBaseline: main", tools, mapOf("status" to featureContext())))
        assertEquals(JsonPrimitive("main"), repeated.nextCall?.arguments?.get("ref"))
    }

    @Test fun explicitRefCannotBorrowAnotherRepositoryOrUntrustedResolution() {
        val ref = "release/stable"
        val variants = listOf(
            resolved(ref, "other/repo"),
            JsonObject(resolved(ref) + ("trusted" to JsonPrimitive(false))),
            JsonObject(resolved(ref) + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(resolved(ref) + ("repository_role" to JsonPrimitive("READ_SOURCE")))
        )
        for (resolution in variants) {
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to resolution)))
            assertEquals(JsonPrimitive("BASE_REF_REQUIRED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive("commit"), plan.nextCall?.arguments?.get("action"))
            assertFalse(plan.checkpoint.containsKey("base_sha"))
        }
    }

    @Test fun invalidBaselineRequestsCorrectedInputWithoutRepeatingTheSameLookup() {
        val ref = "release/missing"
        for (code in listOf("INVALID_ARGUMENTS", "GITHUB_VALIDATION_FAILED")) {
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to failed(ref, code))))
            assertEquals(JsonPrimitive("BASELINE_REQUIRED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive(true), plan.checkpoint["user_input_required"])
            assertNull(plan.nextCall)
            assertFalse(plan.checkpoint.containsKey("base_sha"))
            val failure = GitHubReviewComparison.blockedFailure(plan)
            assertEquals(code, failure.errorCode)
            assertEquals(JsonPrimitive("SELECT_REVIEW_BASELINE"), failure.failureDetails?.get("next_action"))
        }
    }

    @Test fun authenticationTransportAndRateFailuresDoNotDisproveTheRequestedBaseline() {
        val ref = "release/stable"
        for (code in listOf("AUTH_REQUIRED", "PERMISSION_DENIED", "NETWORK_TIMEOUT", "TRANSPORT_EOF", "TOOL_OUTCOME_UNKNOWN", "GITHUB_TRANSIENT_NETWORK", "GITHUB_TRANSIENT_SERVER", "GITHUB_CIRCUIT_OPEN", "GITHUB_PRIMARY_RATE_LIMITED", "GITHUB_SECONDARY_RATE_LIMITED")) {
            val receipts = mapOf("status" to context(), "baseline" to failed(ref, code))
            val retained = receipts.toString()
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, receipts))
            assertEquals(code, JsonPrimitive("BASE_REF_BLOCKED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive(false), plan.checkpoint["user_input_required"])
            assertNull(plan.nextCall)
            assertFalse(plan.checkpoint.containsKey("base_sha"))
            assertFalse(plan.checkpoint.toString().contains("SELECT_REVIEW_BASELINE"))
            val failure = GitHubReviewComparison.blockedFailure(plan)
            assertEquals(code, failure.errorCode)
            assertFalse(code, failure.transportComplete)
            assertEquals("BLOCKED", failure.taskOutcome)
            assertEquals(JsonPrimitive(code), failure.failureDetails?.get("error_code"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("inference_dispatched"))
            for (flag in listOf("retryable", "resume_allowed", "request_replay_allowed")) assertEquals(flag, JsonPrimitive(false), failure.failureDetails?.get(flag))
            assertFalse(requireNotNull(failure.failureDetails).containsKey("dispatched"))
            assertEquals(retained, receipts.toString())
        }
    }

    @Test fun unavailableOrInaccessibleRefRetainsItsCauseWithoutClaimingMissingInput() {
        val ref = "release/stable"
        for (code in listOf("GITHUB_NOT_FOUND_OR_INACCESSIBLE", "GITHUB_REF_UNAVAILABLE")) {
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to failed(ref, code))))
            assertEquals(JsonPrimitive(false), plan.checkpoint["user_input_required"])
            assertNull(plan.nextCall)
            val failure = GitHubReviewComparison.blockedFailure(plan)
            assertEquals(code, failure.errorCode)
            assertTrue(failure.message.contains("baseline remains unresolved"))
            assertFalse(failure.message.contains("that exists"))
            assertFalse(failure.message.contains("Baseline:"))
        }
    }

    @Test fun blockedEventRetainsSafeRecoveryAndDispatchFactsWithoutRawBodiesOrRetryAuthority() {
        val ref = "release/stable"
        val observed = JsonObject(
            failed(ref, "GITHUB_PRIMARY_RATE_LIMITED") + json(
                """{"dispatched":true,"execution":{"phase":"READ_FAILED","http_status":429,"retry_not_before_ms":1700000000000,"requires_reconciliation":false},"result":{"message":"private response body","retry_after_ms":60000,"next_action":"REFRESH_REPOSITORY_ACCESS","recovery_actions":["SELECT_REF","REFRESH_REPOSITORY_ACCESS","private instruction"],"retryable":true,"request_replay_allowed":true,"resume_allowed":true,"authorization":"private credential"}}"""
            )
        )
        val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to observed)))
        val original = plan.checkpoint["baseline_resolution_failure"] as JsonObject
        assertEquals(JsonPrimitive(1700000000000L), original["retry_not_before_ms"])
        val failure = GitHubReviewComparison.blockedFailure(plan)
        val details = requireNotNull(failure.failureDetails)
        assertEquals(JsonPrimitive(true), details["dispatched"])
        assertEquals(JsonPrimitive("DISPATCHED"), details["dispatch_state"])
        assertEquals(JsonPrimitive("READ_FAILED"), details["resolution_dispatch_phase"])
        assertEquals(JsonPrimitive(false), details["inference_dispatched"])
        assertEquals(JsonPrimitive(429), details["http_status"])
        assertEquals(JsonPrimitive(60000), details["retry_after_ms"])
        assertEquals(JsonPrimitive(1700000000000L), details["retry_not_before_ms"])
        assertEquals(json("""{"actions":["SELECT_REF","REFRESH_REPOSITORY_ACCESS"]}""")["actions"], details["recovery_actions"])
        assertEquals(JsonPrimitive("REFRESH_REPOSITORY_ACCESS"), details["next_action"])
        for (flag in listOf("retryable", "resume_allowed", "request_replay_allowed")) assertEquals(flag, JsonPrimitive(false), details[flag])
        assertFalse(details.toString().contains("private"))
        assertFalse(details.containsKey("remote_acceptance"))
    }

    @Test fun untypedFailureDoesNotBecomeInvalidInputOrAcquireDispatchAndRetryFacts() {
        val ref = "release/stable"
        val observed = JsonObject(resolved(ref, success = false) + json("""{"error_code":"private unrecognized code","dispatched":"false","execution":{"phase":"private phase","retry_not_before_ms":-1},"result":{"message":"AUTH_REQUIRED private message","http_status":999,"retry_after_ms":"60000","next_action":"private instruction","retryable":true}}"""))
        val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to observed)))
        assertEquals(JsonPrimitive(false), plan.checkpoint["user_input_required"])
        assertNull(plan.nextCall)
        val failure = GitHubReviewComparison.blockedFailure(plan)
        assertEquals("GITHUB_OPERATION_FAILED", failure.errorCode)
        assertFalse(failure.transportComplete)
        val details = requireNotNull(failure.failureDetails)
        assertFalse(details.toString().contains("private"))
        for (key in listOf("dispatched", "dispatch_state", "http_status", "retry_after_ms", "retry_not_before_ms", "resolution_dispatch_phase")) assertFalse(key, details.containsKey(key))
        assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
    }

    @Test fun onlyAnExplicitExecutionReceiptCanEstablishFailedLookupTransportCompletion() {
        val ref = "release/stable"
        for ((execution, expected) in listOf("{}" to false, """{"transport_complete":"true"}""" to false, """{"transport_complete":false}""" to false, """{"transport_complete":true}""" to true)) {
            val observed = JsonObject(failed(ref, "AUTH_REQUIRED") + json("""{"execution":$execution,"result":{"transport_complete":true}}"""))
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to observed)))
            val failure = GitHubReviewComparison.blockedFailure(plan)
            assertEquals(execution, expected, failure.transportComplete)
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("request_replay_allowed"))
        }
    }

    @Test fun aFailureFromAnotherRepositoryOrExcludedReceiptCannotBlockBaselineResolution() {
        val ref = "release/stable"
        val variants = listOf(
            JsonObject(failed(ref, "AUTH_REQUIRED") + ("repository" to JsonPrimitive("other/repo"))),
            JsonObject(failed(ref, "AUTH_REQUIRED") + ("trusted" to JsonPrimitive(false))),
            JsonObject(failed(ref, "AUTH_REQUIRED") + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(failed(ref, "AUTH_REQUIRED") + ("repository_role" to JsonPrimitive("READ_SOURCE")))
        )
        for (resolution in variants) {
            val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, mapOf("status" to context(), "baseline" to resolution)))
            assertEquals(JsonPrimitive("BASE_REF_REQUIRED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive("commit"), plan.nextCall?.arguments?.get("action"))
            assertFalse(plan.checkpoint.containsKey("baseline_resolution_failure"))
        }
    }

    @Test fun successfulRecoveryUsesPinnedComparisonWithoutDiscardingThePriorFailure() {
        val ref = "release/stable"
        val receipts = mapOf("status" to context(), "failure" to failed(ref, "NETWORK_TIMEOUT"), "baseline" to resolved(ref))
        val retained = receipts.toString()
        val plan = requireNotNull(GitHubReviewComparison.plan("$review\nBaseline: $ref", tools, receipts))
        assertEquals(JsonPrimitive("COMPARE_REQUIRED"), plan.checkpoint["state"])
        assertEquals(JsonPrimitive(base), plan.nextCall?.arguments?.get("base_sha"))
        assertEquals(JsonPrimitive(head), plan.nextCall?.arguments?.get("commit_sha"))
        assertFalse(plan.checkpoint.containsKey("baseline_resolution_failure"))
        assertEquals(retained, receipts.toString())
    }

    @Test fun automaticDefaultBaselineRetainsItsFailedLookupAndAcceptsObservedRecovery() {
        for (code in listOf("NETWORK_TIMEOUT", "AUTH_REQUIRED", "GITHUB_PRIMARY_RATE_LIMITED")) {
            val observed = JsonObject(failed("main", code) + json("""{"dispatched":true,"execution":{"phase":"READ_FAILED","transport_complete":false},"result":{}}"""))
            val receipts = mapOf("status" to featureContext(), "prs" to noPulls(), "failure" to observed)
            val retained = receipts.toString()
            val plan = requireNotNull(GitHubReviewComparison.plan("Review this branch", tools, receipts))
            assertEquals(JsonPrimitive("DEFAULT_BRANCH_HEAD"), plan.checkpoint["comparison_policy"])
            assertEquals(JsonPrimitive("BASE_REF_BLOCKED"), plan.checkpoint["state"])
            assertEquals(JsonPrimitive(false), plan.checkpoint["user_input_required"])
            assertNull(plan.nextCall)
            val failure = GitHubReviewComparison.blockedFailure(plan)
            assertEquals(code, failure.errorCode)
            assertFalse(failure.transportComplete)
            assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
            assertEquals(JsonPrimitive("DISPATCHED"), failure.failureDetails?.get("dispatch_state"))
            assertEquals(JsonPrimitive(false), failure.failureDetails?.get("inference_dispatched"))
            for (flag in listOf("retryable", "resume_allowed", "request_replay_allowed")) assertEquals(flag, JsonPrimitive(false), failure.failureDetails?.get(flag))
            val recovered = requireNotNull(GitHubReviewComparison.plan("Review this branch", tools, receipts + ("baseline" to resolved("main"))))
            assertEquals(JsonPrimitive("COMPARE_REQUIRED"), recovered.checkpoint["state"])
            assertEquals(JsonPrimitive(base), recovered.nextCall?.arguments?.get("base_sha"))
            assertEquals(retained, receipts.toString())
        }
    }

    @Test fun baselineCommitReadsPreserveTheHeadAndReuseLegacyResolveObservations() {
        val cases = listOf(
            Triple("Review this branch.\nBaseline: release/stable", "release/stable", mapOf("status" to featureContext())),
            Triple("Review this branch", "main", mapOf("status" to featureContext(), "prs" to noPulls()))
        )
        for ((task, ref, receipts) in cases) {
            val initial = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts))
            assertEquals(json("""{"action":"commit","ref":"$ref"}"""), initial.nextCall?.arguments)
            assertEquals(JsonPrimitive(head), initial.checkpoint["head_sha"])
            for (action in listOf("commit", "resolve")) {
                val observed = receipts + ("baseline" to resolved(ref, action = action))
                val retained = observed.toString()
                val pinned = requireNotNull(GitHubReviewComparison.plan(task, tools, observed))
                assertEquals(JsonPrimitive("COMPARE_REQUIRED"), pinned.checkpoint["state"])
                assertEquals(JsonPrimitive("changes"), pinned.nextCall?.arguments?.get("action"))
                assertEquals(JsonPrimitive(base), pinned.nextCall?.arguments?.get("base_sha"))
                assertEquals(JsonPrimitive(head), pinned.nextCall?.arguments?.get("commit_sha"))
                assertEquals(retained, observed.toString())
            }
        }
    }

    @Test fun failedCommitOrLegacyResolveCannotAuthorizeAnotherLookupAction() {
        val cases = listOf(
            Triple("Review this branch.\nBaseline: release/stable", "release/stable", mapOf("status" to featureContext())),
            Triple("Review this branch", "main", mapOf("status" to featureContext(), "prs" to noPulls()))
        )
        for ((task, ref, receipts) in cases) {
            for (action in listOf("commit", "resolve")) {
                for (code in listOf("NETWORK_TIMEOUT", "AUTH_REQUIRED", "TOOL_OUTCOME_UNKNOWN")) {
                    val observed = JsonObject(failed(ref, code, action) + json("""{"dispatched":true,"execution":{"phase":"READ_FAILED","transport_complete":false},"result":{}}"""))
                    val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, receipts + ("failure" to observed)))
                    assertEquals(JsonPrimitive("BASE_REF_BLOCKED"), plan.checkpoint["state"])
                    assertNull(plan.nextCall)
                    val failure = GitHubReviewComparison.blockedFailure(plan)
                    assertEquals(code, failure.errorCode)
                    assertFalse(failure.transportComplete)
                    assertEquals(JsonPrimitive(true), failure.failureDetails?.get("dispatched"))
                    assertEquals(JsonPrimitive(false), failure.failureDetails?.get("inference_dispatched"))
                    for (flag in listOf("retryable", "resume_allowed", "request_replay_allowed")) assertEquals(flag, JsonPrimitive(false), failure.failureDetails?.get(flag))
                }
            }
        }
    }

    @Test fun baselineReceiptsMustMatchTheEffectiveSelectorAndCannotUseSavedViews() {
        val ref = "release/stable"
        val task = "Review this branch.\nBaseline: $ref"
        for (action in listOf("commit", "resolve")) {
            for (arguments in listOf(
                json("""{"action":"$action","ref":"$ref","commit_sha":"${"d".repeat(40)}"}"""),
                json("""{"action":"$action","ref":"$ref","view_cursor":"another-response"}""")
            )) {
                val success = JsonObject(resolved(ref, action = action) + ("arguments" to arguments))
                val failure = JsonObject(success + json("""{"success":false,"error_code":"AUTH_REQUIRED"}"""))
                for (observed in listOf(success, failure)) {
                    val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to featureContext(), "baseline" to observed)))
                    assertEquals(JsonPrimitive("BASE_REF_REQUIRED"), plan.checkpoint["state"])
                    assertEquals(json("""{"action":"commit","ref":"$ref"}"""), plan.nextCall?.arguments)
                    assertFalse(plan.checkpoint.containsKey("base_sha"))
                    assertFalse(plan.checkpoint.containsKey("baseline_resolution_failure"))
                }
            }
        }
    }

    @Test fun matchingCommitNamesFromAnotherRepositoryCannotVerifyTheReview() {
        val task = "$review\nBaseline: $base"
        fun changes(repository: String) = receipt(
            "github_context",
            json("""{"action":"changes","base_sha":"$base","commit_sha":"$head","include_patches":true}"""),
            json("""{"base_sha":"$base","head_sha":"$head","files":[{"filename":"src/File.kt"}],"files_total":1,"has_more":false}"""),
            repository
        )
        fun source(repository: String) = JsonObject(
            receipt(
                "github_read",
                json("""{"commit_sha":"$head","ranges":[{"path":"src/File.kt"}]}"""),
                json("""{"commit_sha":"$head","items":[{"path":"src/File.kt","commit_sha":"$head","sha":"${"c".repeat(40)}","expected_blob_sha":"${"c".repeat(40)}","content":"fun observed() = true","start_line":1,"end_line":1,"total_lines":1,"range_complete":true}]}"""),
                repository
            ) + ("source_head_sha" to JsonPrimitive(head))
        )
        val foreignComparison = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("status" to context(), "changes" to changes("other/repo"))))
        assertEquals(JsonPrimitive("COMPARE_REQUIRED"), foreignComparison.checkpoint["state"])
        assertEquals(JsonPrimitive("changes"), foreignComparison.nextCall?.arguments?.get("action"))
        val receipts = mapOf("status" to context(), "changes" to changes("owner/repo"), "source" to source("other/repo"))
        assertTrue(requireNotNull(GitHubReviewComparison.incompleteReason(task, receipts)).contains("no relevant changed-source read"))
        assertNull(GitHubReviewComparison.incompleteReason(task, receipts + ("source" to source("owner/repo"))))
    }
}
