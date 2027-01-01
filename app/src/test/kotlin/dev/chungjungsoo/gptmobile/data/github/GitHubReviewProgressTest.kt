package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolCapability
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewProgressTest {
    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val task = "Review this branch.\nBaseline: $base"
    private val contextTool = AgentToolDefinition("github_context", "Context", json("""{"type":"object","properties":{"action":{"type":"string"},"ref":{"type":"string"},"base_sha":{"type":"string"},"commit_sha":{"type":"string"},"include_patches":{"type":"boolean"},"view_cursor":{"type":"string"}}}"""))
    private val readTool = AgentToolDefinition("github_read", "Read", json("""{"type":"object","properties":{"commit_sha":{"type":"string"},"ranges":{"type":"array","maxItems":8},"view_cursor":{"type":"string"}},"additionalProperties":false}"""))
    private val tools = listOf(contextTool, readTool)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject, success: Boolean = true) = buildJsonObject {
        put("tool", tool)
        put("binding", "selected")
        put("repository", "owner/repo")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", success)
        put("arguments", arguments)
        put("result", result)
        put("observed_at_ms", 1000)
        put("epoch", 1)
        put("immutable", false)
    }
    private fun status() = receipt("github_context", json("""{"action":"status"}"""), json("""{"branch":"main","default_branch":"main","commit_sha":"$head"}"""))
    private fun comparison(files: List<JsonObject>, page: Int = 1, total: Int = files.size, more: Boolean = false) = receipt(
        "github_context",
        json("""{"action":"changes","base_sha":"$base","commit_sha":"$head","page":$page,"per_page":100}"""),
        buildJsonObject {
            put("base_sha", base)
            put("head_sha", head)
            put("files", JsonArray(files))
            put("files_total", total)
            put("page", page)
            put("per_page", 100)
            put("has_more", more)
        }
    )

    @Test fun reviewInventoryNeverReplaysAnUncertainOrExhaustedAttempt() {
        val cases = listOf(
            """{"phase":"OUTCOME_UNKNOWN"}""",
            """{"requires_reconciliation":true}""",
            """{"retry_allowance":{"retries_remaining":0}}""",
            """{"retry_allowance":{}}"""
        )
        for (flags in cases) {
            assertTrue(GitHubReviewComparison.inventoryRetryBlocked(json("""{"execution":$flags}""")))
        }
        assertFalse(GitHubReviewComparison.inventoryRetryBlocked(json("""{"execution":{"phase":"READ_FAILED","retry_allowance":{"retries_remaining":1}}}""")))
    }

    @Test fun widePullTimeoutGetsOneMetadataReadAndRetainsItsCauseIfThatReadTimesOut() {
        val request = "Inspect PR #2651"
        val pull = GitHubOperationTool.definition("github_pr").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val tools = listOf(pull, contextTool, readTool)
        fun timeout(arguments: JsonObject) = JsonObject(
            receipt(pull.name, arguments, json("{}"), success = false) + ("error_code" to JsonPrimitive("READ_DEADLINE"))
        )
        val broad = timeout(json("""{"action":"context","pull_number":2651}"""))
        val retry = requireNotNull(GitHubReviewComparison.plan(request, tools, mapOf("broad" to broad))?.nextCall)
        assertEquals(pull.name, retry.name)
        assertEquals(JsonPrimitive(2651), retry.arguments["pull_number"])
        assertEquals(JsonPrimitive("owner"), retry.arguments["owner"])
        assertEquals(JsonPrimitive("repo"), retry.arguments["repo"])
        assertEquals(JsonPrimitive(false), retry.arguments["include_files"])
        assertEquals(JsonPrimitive(false), retry.arguments["include_checks"])
        assertEquals(JsonPrimitive(true), retry.arguments["verify_live"])
        val stopped = requireNotNull(GitHubReviewComparison.plan(request, tools, mapOf("broad" to broad, "narrow" to timeout(retry.arguments))))
        assertNull(stopped.nextCall)
        assertEquals("READ_DEADLINE", GitHubReviewComparison.blockedFailure(stopped).errorCode)
        assertEquals(JsonPrimitive(false), stopped.checkpoint["comparison_verified"])
    }

    @Test fun broadApplicationFailureCanUseOneSmallerAuthorizedRead() {
        val request = "Inspect PR #2651"
        val pull = GitHubOperationTool.definition("github_pr").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val tools = listOf(pull, contextTool, readTool)
        val broad = JsonObject(receipt(pull.name, json("""{"action":"context","pull_number":2651}"""), json("{}"), success = false) + ("error_code" to JsonPrimitive("APP_ERROR")))
        val retry = requireNotNull(GitHubReviewComparison.plan(request, tools, mapOf("failed" to broad))?.nextCall)
        assertEquals(JsonPrimitive(false), retry.arguments["include_files"])
        assertEquals(JsonPrimitive(false), retry.arguments["include_checks"])
        val narrower = JsonObject(broad + ("arguments" to retry.arguments))
        assertNull(GitHubReviewComparison.plan(request, tools, mapOf("failed" to broad, "narrow" to narrower))?.nextCall)
    }

    @Test fun movingPullGetsOneLiveMetadataReadWithoutReusingItsSupersededPages() {
        val request = "Inspect PR #2651"
        val pull = GitHubOperationTool.definition("github_pr").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val tools = listOf(pull, contextTool, readTool)
        val input = json("""{"action":"context","pull_number":2651}""")
        val dispatch = json(
            """{"error_code":"GITHUB_PR_HEAD_CHANGED","dispatched":true,"execution":{"schema":"github.dispatch.v1",
            "phase":"READ_FAILED","requires_reconciliation":false,"mutation_requests":0,"accepted_mutations":0,"rejected_mutations":0,"unknown_mutations":0}}"""
        )
        fun drift(args: JsonObject) = JsonObject(receipt(pull.name, args, json("{}"), success = false) + dispatch)
        val failed = drift(input)
        val first = requireNotNull(GitHubReviewComparison.plan(request, tools, mapOf("failed" to failed)))
        val refresh = requireNotNull(first.nextCall)
        assertEquals(pull.name, refresh.name)
        assertEquals(JsonPrimitive(2651), refresh.arguments["pull_number"])
        assertEquals(JsonPrimitive(false), refresh.arguments["include_files"])
        assertEquals(JsonPrimitive(false), refresh.arguments["include_checks"])
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        assertEquals(JsonPrimitive(false), first.checkpoint["comparison_verified"])
        assertNull(GitHubReviewComparison.plan(request, tools, mapOf("failed" to failed, "metadata" to drift(refresh.arguments)))?.nextCall)
        for (invalid in listOf(
            JsonObject(failed - "execution"),
            JsonObject(failed + ("requires_reconciliation" to JsonPrimitive(true))),
            drift(JsonObject(input + ("page" to JsonPrimitive(2)))),
            drift(JsonObject(input + ("check_page" to JsonPrimitive(2)))),
            drift(JsonObject(input + mapOf("expected_head_sha" to JsonPrimitive(head), "include_files" to JsonPrimitive(false))))
        )) {
            assertNull(GitHubReviewComparison.plan(request, tools, mapOf("failed" to invalid))?.nextCall)
        }
    }

    @Test fun explicitLargePullUsesAuthorizedNativeInventoryAndRefreshesAfterMovement() {
        val task = "Inspect PR #2651"
        val pull = GitHubOperationTool.definition("github_pr").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val context = GitHubOperationTool.definition("github_context").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val tools = listOf(pull, context, readTool)
        val initial = requireNotNull(GitHubReviewComparison.plan(task, tools, emptyMap())?.nextCall)
        assertEquals(JsonPrimitive(false), initial.arguments["include_files"])
        val ref = json("""{"repo":{"full_name":"owner/repo"}}""")
        val metadata = buildJsonObject {
            put(
                "pull_request",
                buildJsonObject {
                    put("number", 2651)
                    put("changed_files", 2233)
                    put("head", JsonObject(ref + ("sha" to JsonPrimitive(head))))
                    put("base", JsonObject(ref + ("sha" to JsonPrimitive(base))))
                }
            )
        }
        val rows = linkedMapOf("metadata" to receipt(pull.name, initial.arguments, metadata))
        val inventory = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(pull.name, inventory.name)
        assertEquals(JsonPrimitive(true), inventory.arguments["review_inventory"])
        assertEquals(JsonPrimitive(head), inventory.arguments["expected_head_sha"])
        assertEquals(JsonPrimitive(base), inventory.arguments["expected_base_sha"])
        val progress = json("""{"base_sha":"$base","head_sha":"$head","pull_number":2651,"files_total":2233,"verified_paths":800,"inventory_after_page":16,"file_inventory_complete":false}""")
        rows["progress"] = JsonObject(receipt(pull.name, inventory.arguments, progress) + ("dispatched" to JsonPrimitive(true)))
        val continuing = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertEquals(JsonPrimitive(false), continuing.checkpoint["comparison_verified"])
        val nextPage = requireNotNull(continuing.nextCall)
        assertEquals(JsonPrimitive(16), nextPage.arguments["inventory_after_page"])
        val failure = JsonObject(receipt(pull.name, nextPage.arguments, json("{}"), success = false) + ("error_code" to JsonPrimitive("READ_DEADLINE")))
        val timedOut = requireNotNull(GitHubReviewComparison.plan(task, tools, rows + ("deadline" to failure)))
        assertEquals("READ_DEADLINE", GitHubReviewComparison.blockedFailure(timedOut).errorCode)
        assertEquals(JsonPrimitive(true), timedOut.nextCall?.arguments?.get("verify_live"))
        assertEquals(JsonPrimitive(16), timedOut.nextCall?.arguments?.get("inventory_after_page"))
        val interrupted = GitHubReviewComparison.blockedFailure(timedOut)
        assertEquals(JsonPrimitive(true), interrupted.failureDetails?.get("resume_allowed"))
        assertEquals(JsonPrimitive(false), interrupted.failureDetails?.get("request_replay_allowed"))
        val automatic = requireNotNull(timedOut.nextCall)
        val secondFailure = JsonObject(receipt(pull.name, automatic.arguments, json("{}"), success = false) + mapOf("error_code" to JsonPrimitive("READ_DEADLINE"), "call_id" to JsonPrimitive(automatic.callId)))
        val stopped = rows + ("deadline" to failure) + ("second" to secondFailure)
        assertNull(GitHubReviewComparison.plan(task, tools, stopped)?.nextCall)
        val manual = requireNotNull(GitHubReviewComparison.plan(task, tools, stopped, resumeTurn = "4:21")?.nextCall)
        assertEquals(automatic.arguments, manual.arguments)
        val consumed = stopped + ("manual" to JsonObject(secondFailure + ("call_id" to JsonPrimitive(manual.callId))))
        assertNull(GitHubReviewComparison.plan(task, tools, consumed, resumeTurn = "4:21")?.nextCall)
        assertNull(GitHubReviewComparison.plan(task, tools, consumed, resumeTurn = "unbound")?.nextCall)
        rows["moved"] = JsonObject(receipt(pull.name, inventory.arguments, json("{}"), success = false) + ("error_code" to JsonPrimitive("EVIDENCE_REVISION_MISMATCH")))
        val refresh = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        assertNull(refresh.arguments["expected_head_sha"])
    }

    @Test fun issuePlacementBindsOnlyTheNewestPrBeforeEngineeringWork() {
        val task = "Fix all issues. Base it off the latest PR branch if available."
        val pull = GitHubOperationTool.definition("github_pr").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val tools = listOf(pull)
        assertTrue(GitHubReviewComparison.latestPullRequested(task))
        assertFalse(GitHubReviewComparison.matches(task))
        val initial = requireNotNull(GitHubReviewComparison.plan(task, tools, emptyMap(), bindSourceOnly = true)?.nextCall)
        assertEquals(JsonPrimitive("list"), initial.arguments["action"])
        val inventory = receipt(pull.name, initial.arguments, json("""{"items":[{"number":4296,"state":"open"}],"has_more":false}"""))
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, mapOf("list" to inventory), bindSourceOnly = true)?.nextCall)
        assertEquals(JsonPrimitive(4296), next.arguments["pull_number"])
        assertNull(GitHubReviewComparison.taskSourceBinding(task, mapOf("list" to inventory), tools))
        val observed = receipt(
            pull.name,
            next.arguments,
            json("""{"pull_request":{"number":4296,"head":{"sha":"$head","ref":"feature","repo":{"full_name":"owner/repo"}},"base":{"sha":"$base","ref":"main","repo":{"full_name":"owner/repo"}}},"head_sha":"$head","base_sha":"$base"}""")
        )
        val source = requireNotNull(GitHubReviewComparison.taskSourceBinding(task, mapOf("list" to inventory, "pr" to observed), tools))
        assertEquals(JsonPrimitive("feature"), source["branch"])
        assertEquals(JsonPrimitive(head), source["head_sha"])
        assertEquals(JsonPrimitive(false), source["changes_saved_workspace"])
    }

    @Test fun latestPullReviewResolvesOneOpenPrWithoutSelectingMainAsItsHead() {
        val request = "Do a very deep analysis Of this current interaction with GitHub and see what can be improved, especially compared to the repo's latest PR branch."
        val context = GitHubOperationTool.definition("github_context").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val pull = GitHubOperationTool.definition("github_pr").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
        val authorized = listOf(context, pull, readTool)
        assertTrue(GitHubReviewComparison.matches(request))
        assertFalse(GitHubTaskContinuity.reuse(request, "Review the selected branch"))
        val initial = requireNotNull(GitHubReviewComparison.plan(request, authorized, emptyMap())?.nextCall)
        assertEquals("github_pr", initial.name)
        assertEquals(JsonPrimitive("list"), initial.arguments["action"])
        assertEquals(JsonPrimitive(true), initial.arguments["verify_live"])
        assertNull(initial.arguments["head"])
        val inventory = receipt(pull.name, initial.arguments, json("""{"items":[{"number":2651,"state":"open"}],"has_more":false}"""))
        val next = requireNotNull(GitHubReviewComparison.plan(request, authorized, mapOf("list" to inventory))?.nextCall)
        assertEquals(JsonPrimitive("context"), next.arguments["action"])
        assertEquals(JsonPrimitive(2651), next.arguments["pull_number"])
        val observed = receipt(
            pull.name,
            next.arguments,
            json("""{"pull_request":{"number":2651,"head":{"sha":"$head","ref":"feature","repo":{"full_name":"owner/repo"}},"base":{"sha":"$base","ref":"main","repo":{"full_name":"owner/repo"}}},"head_sha":"$head","base_sha":"$base"}""")
        )
        val plan = requireNotNull(GitHubReviewComparison.plan(request, authorized, mapOf("list" to inventory, "pr" to observed)))
        assertEquals(JsonPrimitive("LATEST_OPEN_PR_BASE"), plan.checkpoint["comparison_policy"])
        assertEquals(JsonPrimitive(head), plan.nextCall?.arguments?.get("commit_sha"))
        assertEquals(JsonPrimitive(base), plan.nextCall?.arguments?.get("base_sha"))
        for (data in listOf(
            """{"items":[{"number":2651},{"number":2652}],"has_more":false}""",
            """{"items":[{"number":2651}],"has_more":true}""",
            """{"items":[{"number":2651}]}""",
            """{"items":[{"number":2651,"state":"closed"}],"has_more":false}"""
        )) {
            val ambiguous = requireNotNull(GitHubReviewComparison.plan(request, authorized, mapOf("list" to receipt(pull.name, initial.arguments, json(data)))))
            assertNull(ambiguous.nextCall)
            assertEquals(JsonPrimitive("PR_SELECTION_REQUIRED"), ambiguous.checkpoint["state"])
        }
        // Creation time, not last update or list order, resolves an explicit
        // newest-PR request when the complete inventory has multiple open PRs.
        val complete = json("""{"items":[{"number":2652,"state":"open","created_at":"2026-11-27T10:00:00Z","updated_at":"2026-12-02T10:00:00Z"},{"number":2653,"state":"open","created_at":"2026-12-01T10:00:00Z","updated_at":"2026-12-01T10:00:00Z"}],"total_count":2,"has_more":false}""")
        val newest = requireNotNull(GitHubReviewComparison.plan(request, authorized, mapOf("list" to receipt(pull.name, initial.arguments, complete)))?.nextCall)
        assertEquals(JsonPrimitive("context"), newest.arguments["action"])
        assertEquals(JsonPrimitive(2653), newest.arguments["pull_number"])
        for (invalid in listOf(
            """{"items":[{"number":2652,"state":"open","created_at":"2026-12-01T10:00:00Z"},{"number":2653,"state":"open","created_at":"2026-12-01T10:00:00Z"}],"has_more":false}""",
            """{"items":[{"number":2652,"state":"open","created_at":"2026-11-27T10:00:00Z"},{"number":2652,"state":"open","created_at":"2026-12-01T10:00:00Z"}],"has_more":false}""",
            """{"items":[{"number":2652,"state":"open","created_at":"2026-11-27T10:00:00Z"},{"number":2653,"state":"open","created_at":"not-a-date"}],"has_more":false}""",
            """{"items":[{"number":2652,"state":"open","created_at":"2026-11-27T10:00:00Z"},{"number":2653,"state":"open","created_at":"2026-12-01T10:00:00Z"}],"total_count":3,"has_more":false}""",
            """{"items":[{"number":2652,"state":"open","created_at":"2026-11-27T10:00:00Z"},{"number":2653,"state":"closed","created_at":"2026-12-01T10:00:00Z"}],"has_more":false}"""
        )) {
            val unresolved = requireNotNull(GitHubReviewComparison.plan(request, authorized, mapOf("list" to receipt(pull.name, initial.arguments, json(invalid)))))
            assertNull(unresolved.nextCall)
            assertEquals(JsonPrimitive("PR_SELECTION_REQUIRED"), unresolved.checkpoint["state"])
        }
        assertTrue(GitHubReviewComparison.latestPullRequested("Review the latest open PR"))
        assertTrue(GitHubReviewComparison.latestPullRequested("Implement changes on the latest PR branch"))
        assertFalse(GitHubReviewComparison.latestPullRequested("The previous logs say: \"Review the latest PR\""))
    }

    @Test fun explicitPullReviewPinsItsOwnHeadInsteadOfTheSelectedMainBranch() {
        val request = "Compare PR #2651 against main"
        val context = GitHubOperationTool.definition("github_context").copy(
            githubSelectedRepository = "owner/repo",
            githubSelectedRef = "main"
        )
        val pull = GitHubOperationTool.definition("github_pr").copy(
            githubSelectedRepository = "owner/repo",
            githubSelectedRef = "main"
        )
        val authorized = listOf(context, pull, readTool)
        val first = requireNotNull(GitHubReviewComparison.plan(request, authorized, emptyMap())?.nextCall)
        assertEquals(pull.name, first.name)
        assertEquals(JsonPrimitive(2651), first.arguments["pull_number"])
        assertEquals(JsonPrimitive(true), first.arguments["verify_live"])
        val observed = receipt(
            pull.name,
            first.arguments,
            json("""{"pull_request":{"number":2651,"head":{"sha":"$head","ref":"feature","repo":{"full_name":"owner/repo"}},"base":{"sha":"$base","ref":"main","repo":{"full_name":"owner/repo"}}},"head_sha":"$head","base_sha":"$base"}""")
        )
        val plan = requireNotNull(GitHubReviewComparison.plan(request, authorized, mapOf("pr" to observed)))
        assertEquals(JsonPrimitive("EXPLICIT_PR_BASE"), plan.checkpoint["comparison_policy"])
        assertEquals(JsonPrimitive(head), plan.nextCall?.arguments?.get("commit_sha"))
        assertEquals(JsonPrimitive(base), plan.nextCall?.arguments?.get("base_sha"))
        assertEquals(JsonPrimitive(false), plan.checkpoint["comparison_verified"])
        assertTrue(GitHubReviewComparison.matches("Compare main with PR #2651"))
        assertTrue(GitHubReviewComparison.matches("Inspect PR #2651"))
        assertTrue(GitHubReviewComparison.matches("Please inspect pull request 2651"))
        assertFalse(GitHubReviewComparison.matches("The logs mention Inspect PR #2651"))
        assertFalse(GitHubReviewComparison.matches("Compare PR #2651 with PR #2652"))
        val failure = receipt(pull.name, first.arguments, json("{}"), success = false)
        val blocked = requireNotNull(GitHubReviewComparison.plan(request, authorized, linkedMapOf("pr" to observed, "new-failure" to failure)))
        assertNull(blocked.nextCall)
        assertEquals(JsonPrimitive("HEAD_REQUIRED"), blocked.checkpoint["state"])
    }

    @Test fun largeComparisonSamplesPinnedSourceBeforeContinuingAndNeverClaimsFullCoverage() {
        val files = listOf(json("""{"filename":"src/GitHubTool.kt","status":"modified","patch":"@@ -100,4 +200,5 @@"}"""))
        val rows = linkedMapOf("status" to status(), "compare" to comparison(files, total = 1000, more = true))
        val planned = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        val first = requireNotNull(planned.nextCall)
        assertEquals("github_read", first.name)
        assertEquals(JsonPrimitive(head), first.arguments["commit_sha"])
        assertEquals(JsonPrimitive(48), first.arguments.getValue("ranges").let { it as JsonArray }.single().jsonObject["max_lines"])
        assertEquals(JsonPrimitive(false), planned.checkpoint["comparison_verified"])
        assertEquals(JsonPrimitive(false), planned.checkpoint["source_review_verified"])
        assertFalse(GitHubReviewComparison.plan(task, tools, rows, acquireSource = false)?.nextCall?.name == "github_read")
        rows["sample-head"] = receipt(first.name, first.arguments, json("{}"))
        val second = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals("github_read", second.name)
        assertEquals(JsonPrimitive(base), second.arguments["commit_sha"])
        rows["sample-base"] = receipt(second.name, second.arguments, json("{}"), success = false)
        val resumed = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        assertFalse(resumed.nextCall?.name == "github_read")
        assertEquals(JsonPrimitive(false), resumed.checkpoint["comparison_verified"])
    }

    @Test fun selectedReviewStatusUsesExactNativeRepositoryAndRef() {
        val native = GitHubOperationTool.definition("github_context", "github_context__selected").copy(
            githubSelectedRepository = "owner/repo",
            githubSelectedRef = "feature"
        )
        val foreign = JsonObject(status() + mapOf("repository" to JsonPrimitive("owner/other"), "tool" to JsonPrimitive(native.name)))
        val plan = requireNotNull(GitHubReviewComparison.plan("Review this branch", listOf(native), mapOf("foreign" to foreign)))
        assertEquals(JsonPrimitive("HEAD_REQUIRED"), plan.checkpoint["state"])
        val call = requireNotNull(plan.nextCall)
        assertEquals(native.name, call.name)
        assertEquals(JsonPrimitive("owner"), call.arguments["owner"])
        assertEquals(JsonPrimitive("repo"), call.arguments["repo"])
        assertEquals(JsonPrimitive("feature"), call.arguments["ref"])
        assertEquals(JsonPrimitive(true), call.arguments["verify_live"])
    }

    @Test fun reviewWithoutAuthorizedStatusReportsConfigurationInsteadOfRemoteRejection() {
        val plan = requireNotNull(GitHubReviewComparison.plan("Review this branch", emptyList(), emptyMap()))
        assertNull(plan.nextCall)
        assertEquals(JsonPrimitive("STATUS_TOOL_NOT_EXPOSED"), plan.checkpoint["github_prerequisite_observation"])
        val failure = GitHubReviewComparison.blockedFailure(plan)
        assertEquals("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE", failure.errorCode)
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("dispatched"))
        assertEquals(JsonPrimitive(true), failure.failureDetails?.get("resume_from_checkpoint"))
        assertEquals(JsonPrimitive(false), failure.failureDetails?.get("permission_bypass_allowed"))
        assertEquals(JsonPrimitive("RESTORE_AUTHORIZED_CONFIGURATION"), failure.failureDetails?.get("recovery_action"))
        assertTrue(failure.message.contains("remote access remains untested"))
    }

    @Test fun nativeReviewPrLookupFiltersBySelectedHeadBranch() {
        val native = GitHubOperationTool.definition("github_context").copy(githubSelectedRepository = "owner/repo", githubSelectedRef = "feature")
        val pull = GitHubOperationTool.definition("github_pr")
        val feature = receipt("github_context", json("""{"action":"status","ref":"feature","verify_live":true}"""), json("""{"branch":"feature","default_branch":"main","commit_sha":"$head"}"""))
        val next = requireNotNull(GitHubReviewComparison.plan("Review this branch", listOf(native, pull), mapOf("status" to feature))?.nextCall)
        assertEquals(pull.name, next.name)
        assertEquals(JsonPrimitive("owner:feature"), next.arguments["head"])
        assertEquals(JsonPrimitive(true), next.arguments["verify_live"])
    }

    @Test fun flatPrHeaderPinsComparisonAndConflictingBasesRequireExplicitSelection() {
        val feature = receipt("github_context", json("""{"action":"status"}"""), json("""{"branch":"feature","default_branch":"main","commit_sha":"$head"}"""))
        fun header(number: Int, revision: String) = receipt(
            "github_pr",
            buildJsonObject {
                put("action", "headers")
                put("pull_number", number)
            },
            buildJsonObject {
                put("number", number)
                put("head_sha", head)
                put("head_ref", "feature")
                put("base_sha", revision)
            }
        )
        val rows = mapOf("status" to feature, "pr" to header(1, base))
        val resolved = requireNotNull(GitHubReviewComparison.plan("Review this branch", tools, rows))
        assertEquals(JsonPrimitive("OBSERVED_PR_BASE"), resolved.checkpoint["comparison_policy"])
        assertEquals(JsonPrimitive(base), resolved.nextCall?.arguments?.get("base_sha"))
        val ambiguous = requireNotNull(GitHubReviewComparison.plan("Review this branch", tools, rows + ("second" to header(2, "c".repeat(40)))))
        assertEquals(JsonPrimitive("BASELINE_REQUIRED"), ambiguous.checkpoint["state"])
        assertNull(ambiguous.nextCall)
    }

    @Test fun issueSearchAndRestoredFragmentsRemainMutableAtASelectedCommit() {
        val tool = "github_search__selected"
        fun args(query: String) = json("""{"query":"$query","commit_sha":"$head"}""")
        fun legacy(arguments: JsonObject) = JsonObject(receipt(tool, arguments, json("{}")) + ("immutable" to JsonPrimitive(true)))
        val fragment = JsonObject(legacy(json("""{"view_cursor":"saved"}""")) + ("source_observation_receipt_id" to JsonPrimitive("original")))
        for (query in listOf("is:issue crash", "open type:pr")) {
            assertFalse(GitHubOperationTool.immutableRead(tool, args(query)))
            val original = legacy(args(query))
            assertFalse(GitHubEvidencePolicy.immutable(original, emptyMap()))
            assertFalse(GitHubEvidencePolicy.immutable(fragment, mapOf("original" to original)))
        }
        assertFalse(GitHubEvidencePolicy.immutable(fragment, emptyMap()))
        val source = legacy(args("GitHubTool"))
        assertTrue(GitHubOperationTool.immutableRead(tool, args("GitHubTool")))
        assertTrue(GitHubEvidencePolicy.immutable(fragment, mapOf("original" to source)))
    }

    @Test fun pinnedComparisonAndItsRestoredFragmentsSurviveAgeAndEpochChanges() {
        val compared = comparison(listOf(json("""{"filename":"src/A.kt","status":"modified"}""")))
        val arguments = compared.getValue("arguments").jsonObject
        assertTrue(GitHubOperationTool.immutableRead("github_context_inspect__selected", arguments))
        for (mutable in listOf(
            JsonObject(arguments + ("base_sha" to JsonPrimitive("main"))),
            JsonObject(arguments + ("commit_sha" to JsonPrimitive("feature"))),
            JsonObject(arguments + ("action" to JsonPrimitive("checks"))),
            json("""{"view_cursor":"saved:100:8192"}""")
        )) {
            assertFalse(GitHubOperationTool.immutableRead("github_context", mutable))
        }
        val saved = JsonObject(receipt("github_context", json("""{"view_cursor":"saved:100:8192"}"""), json("""{"metadata":{"base_sha":"$base","head_sha":"$head"}}""")) + ("source_observation_receipt_id" to JsonPrimitive("compare")))
        val rows = mapOf("compare" to compared, "saved" to saved)
        val claim = json("""{"receipt_id":"saved","pointer":"/metadata/base_sha","value":"$base"}""")
        assertEquals(JsonPrimitive("VERIFIED"), GitHubEvidencePolicy.verify(claim, rows, 300_000, 9)["status"])
        val foreign = JsonObject(compared + ("binding" to JsonPrimitive("other")))
        assertEquals(JsonPrimitive("STALE"), GitHubEvidencePolicy.verify(claim, rows + ("compare" to foreign), 300_000, 9)["status"])
        val check = receipt("github_context", json("""{"action":"checks","commit_sha":"$head"}"""), json("""{"status":"success"}"""))
        assertEquals(JsonPrimitive("STALE"), GitHubEvidencePolicy.verify(json("""{"receipt_id":"checks","pointer":"/status","value":"success"}"""), mapOf("checks" to check), 300_000, 9)["status"])
    }

    @Test fun sourceWavesAreDeterministicBoundedAndStopAtTheVerificationReserve() {
        val files = (1..30).map { json("""{"filename":"src/File$it.kt","status":"modified","patch":"@@ -400,4 +500,5 @@"}""") }
        val rows = linkedMapOf("status" to status(), "compare" to comparison(files))
        val first = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals("github_read", first.name)
        assertEquals(JsonPrimitive(head), first.arguments["commit_sha"])
        val ranges = first.arguments["ranges"] as JsonArray
        assertEquals(4, ranges.size)
        assertTrue(ranges.all { it.jsonObject["start_line"] == JsonPrimitive(480) && it.jsonObject["max_lines"] == JsonPrimitive(160) })
        assertEquals(first.arguments, GitHubReviewComparison.plan(task, tools, rows.toMap())?.nextCall?.arguments)
        assertNull(GitHubReviewComparison.plan(task, tools, rows, acquireSource = false)?.nextCall)
        rows["head-read"] = receipt(first.name, first.arguments, json("""{"commit_sha":"$head","items":[]}"""))
        val second = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(JsonPrimitive(base), second.arguments["commit_sha"])
        rows["base-read-failed"] = receipt(second.name, second.arguments, json("{}"), success = false)
        val completeSeed = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
        val nextWave = requireNotNull(completeSeed.nextCall)
        assertEquals(JsonPrimitive(head), nextWave.arguments["commit_sha"])
        val nextRanges = nextWave.arguments["ranges"] as JsonArray
        assertEquals(4, nextRanges.size)
        assertTrue(nextRanges.none { it in ranges })
        assertNull(GitHubReviewComparison.plan(task, tools, rows, acquireSource = false)?.nextCall)
        assertEquals(JsonPrimitive(52), completeSeed.checkpoint["source_work_queue"]?.jsonObject?.get("remaining_windows"))
        assertEquals(JsonPrimitive(8), completeSeed.checkpoint["source_work_queue"]?.jsonObject?.get("attempted_windows"))
        assertEquals(JsonPrimitive(false), completeSeed.checkpoint["source_review_verified"])
        assertEquals(JsonPrimitive(30), completeSeed.checkpoint["comparison_coverage"]?.jsonObject?.get("changed_files_without_source_observation"))
        assertNotNull(GitHubReviewComparison.incompleteReason(task, rows))
    }

    @Test fun separatedHunksRemainPendingAfterTheFirstChangedRegionAndNearbyHunksShareAWindow() {
        val files = listOf(
            json("""{"filename":"src/A.kt","status":"modified","patch":"@@ -400,4 +500,5 @@\n@@ -430,2 +540,2 @@\n@@ -1000,3 +1300,4 @@"}"""),
            json("""{"filename":"src/B.kt","status":"modified","patch":"@@ -10,3 +20,5 @@"}""")
        )
        val rows = linkedMapOf("status" to status(), "compare" to comparison(files))
        val first = GitHubReviewSourceQueue.plan(task, mapOf("compare" to rows.getValue("compare")), rows, base, head, "owner/repo", "selected")
        assertEquals(JsonPrimitive(6), first.checkpoint["total_windows"])
        assertEquals(JsonPrimitive("SEPARATED_HUNKS_FAIR_FILE_ORDER"), first.checkpoint["window_selection"])
        val headRead = first.recipes.single { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }.getValue("arguments").jsonObject
        val baseRead = first.recipes.single { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(base) }.getValue("arguments").jsonObject
        fun starts(args: JsonObject) = (args["ranges"] as JsonArray).map { it.jsonObject["path"] to it.jsonObject["start_line"] }
        assertEquals(listOf("src/A.kt" to 480, "src/B.kt" to 1, "src/A.kt" to 1280).map { JsonPrimitive(it.first) to JsonPrimitive(it.second) }, starts(headRead))
        assertEquals(listOf("src/A.kt" to 380, "src/B.kt" to 1, "src/A.kt" to 980).map { JsonPrimitive(it.first) to JsonPrimitive(it.second) }, starts(baseRead))
        rows["first-head"] = receipt("github_read", JsonObject(headRead + ("ranges" to JsonArray((headRead["ranges"] as JsonArray).take(1)))), json("{}"))
        val remaining = GitHubReviewSourceQueue.plan(task, mapOf("compare" to rows.getValue("compare")), rows, base, head, "owner/repo", "selected")
        assertEquals(JsonPrimitive(1), remaining.checkpoint["attempted_windows"])
        assertEquals(JsonPrimitive(5), remaining.checkpoint["remaining_windows"])
        val nextHead = remaining.recipes.single { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }.getValue("arguments").jsonObject
        assertEquals(listOf("src/B.kt" to 1, "src/A.kt" to 1280).map { JsonPrimitive(it.first) to JsonPrimitive(it.second) }, starts(nextHead))
        val preview = GitHubReviewSourceQueue.plan(task, mapOf("compare" to rows.getValue("compare")), emptyMap(), base, head, "owner/repo", "selected", preview = true)
        assertEquals(JsonPrimitive(2), preview.checkpoint["total_windows"])
        assertEquals(JsonPrimitive("FIRST_HUNK_PREVIEW"), preview.checkpoint["window_selection"])
    }

    @Test fun incidentSampleCannotShadowTheFullComparisonPatch() {
        val request = "Review this current interaction with GitHub against the latest PR branch."
        assertTrue(GitHubRequestCompletion.interactionReview(request))
        val full = json("""{"filename":"src/Review.kt","status":"modified","sha":"cccccccccccccccccccccccccccccccccccccccc","patch":"@@ -400,4 +500,5 @@\n@@ -900,4 +1000,5 @@"}""")
        val sample = json("""{"filename":"src/Review.kt","status":"modified","hunk_headers":"@@ -400,4 +500,5 @@"}""")
        val partial = receipt("github_context", json("{}"), buildJsonObject { put("incident_sample", JsonArray(listOf(sample))) })
        val work = GitHubReviewSourceQueue.plan(request, linkedMapOf("sample" to partial, "full" to comparison(listOf(full))), emptyMap(), base, head, "owner/repo", "selected")
        assertEquals(JsonPrimitive(4), work.checkpoint["total_windows"])
        val args = work.recipes.map { it.getValue("arguments").jsonObject }
        val headRanges = args.single { it["commit_sha"] == JsonPrimitive(head) }["ranges"] as JsonArray
        assertEquals(listOf(480, 980).map(::JsonPrimitive), headRanges.map { it.jsonObject["start_line"] })
    }

    @Test fun exactLineAnnotationUpgradesAnEarlierBarePathEvenAtThePathLimit() {
        val paths = (1..16).map { "src/File$it.kt" }.joinToString(" ")
        val result = buildJsonObject {
            put("text", paths)
            put("message", "src/File1.kt:420 src/File1.kt:800 src/Extra.kt:20")
        }
        val locations = GitHubReviewSourceHints.exactSourceLocations(result)
        assertEquals(16, locations.size)
        assertEquals(JsonPrimitive(412), locations.first()["start_line"])
        assertEquals(JsonPrimitive(571), locations.first()["end_line"])
        assertTrue(locations.none { it["path"] == JsonPrimitive("src/Extra.kt") })
    }

    @Test fun oneSidedDiffUsesBothBoundedReadBatchesWithoutRepeatingWindows() {
        val files = (1..10).map { json("""{"filename":"src/Added$it.kt","status":"added","patch":"@@ -0,0 +1,5 @@"}""") }
        val compared = comparison(files)
        val work = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), emptyMap(), base, head, "owner/repo", "selected")
        assertEquals(2, work.recipes.size)
        assertEquals(JsonPrimitive(8), work.checkpoint["pending_windows"])
        val arguments = work.recipes.map { it.getValue("arguments").jsonObject }
        assertTrue(arguments.all { it["commit_sha"] == JsonPrimitive(head) })
        val ranges = arguments.flatMap { it["ranges"] as JsonArray }
        assertEquals(8, ranges.distinct().size)
        assertTrue(arguments.all { (it["ranges"] as JsonArray).size == 4 })
        val rows = arguments.mapIndexed { index, args -> "read-$index" to receipt("github_read", args, json("{}")) }.toMap()
        val next = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), rows, base, head, "owner/repo", "selected")
        assertEquals(JsonPrimitive(2), next.checkpoint["remaining_windows"])
        val remaining = next.recipes.single().getValue("arguments").jsonObject["ranges"] as JsonArray
        assertEquals(2, remaining.size)
        assertTrue(remaining.none { it in ranges })
    }

    @Test fun unevenDiffKeepsFirstBatchOnEachRevisionAheadOfExtraBatches() {
        val files = (1..6).map { json("""{"filename":"src/Added$it.kt","status":"added"}""") } +
            (1..2).map { json("""{"filename":"src/Removed$it.kt","status":"removed"}""") }
        val compared = comparison(files)
        val work = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), emptyMap(), base, head, "owner/repo", "selected")
        val args = work.recipes.map { it.getValue("arguments").jsonObject }
        assertEquals(listOf(head, base, head).map(::JsonPrimitive), args.map { it["commit_sha"] })
        assertEquals(listOf(4, 2, 2), args.map { (it["ranges"] as JsonArray).size })
    }

    @Test fun longDiffHunksScheduleAllBoundedWindowsAndPreserveProgress() {
        val compared = comparison(listOf(json("""{"filename":"src/Long.kt","status":"modified","patch":"@@ -400,340 +500,340 @@"}""")))
        val rows = linkedMapOf("status" to status(), "compare" to compared)
        fun plan() = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), rows, base, head, "owner/repo", "selected")
        fun starts(args: JsonObject) = (args.getValue("ranges") as JsonArray).map { it.jsonObject["start_line"] }
        val first = plan()
        assertEquals(JsonPrimitive(6), first.checkpoint["total_windows"])
        assertEquals(JsonPrimitive(0), first.checkpoint["truncated_hunk_spans"])
        val headRead = first.recipes.single { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }.getValue("arguments").jsonObject
        val baseRead = first.recipes.single { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(base) }.getValue("arguments").jsonObject
        assertEquals(listOf(480, 640, 800).map(::JsonPrimitive), starts(headRead))
        assertEquals(listOf(380, 540, 700).map(::JsonPrimitive), starts(baseRead))
        rows["first"] = receipt("github_read", JsonObject(headRead + ("ranges" to JsonArray((headRead.getValue("ranges") as JsonArray).take(1)))), json("{}"))
        val next = plan()
        assertEquals(JsonPrimitive(1), next.checkpoint["attempted_windows"])
        assertEquals(JsonPrimitive(5), next.checkpoint["remaining_windows"])
        assertEquals(listOf(640, 800).map(::JsonPrimitive), starts(next.recipes.single { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }.getValue("arguments").jsonObject))
    }

    @Test fun extremelyLargeHunksAreBoundedAndReportedAsTruncated() {
        val compared = comparison(listOf(json("""{"filename":"src/Huge.kt","status":"modified","patch":"@@ -1,999999999999999999999 +1,999999999999999999999 @@"}""")))
        val work = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), emptyMap(), base, head, "owner/repo", "selected")
        assertEquals(JsonPrimitive(16), work.checkpoint["total_windows"])
        assertEquals(JsonPrimitive(2), work.checkpoint["truncated_hunk_spans"])
        assertEquals(JsonPrimitive(8), work.checkpoint["maximum_windows_per_hunk_side"])
        assertEquals(JsonPrimitive(16), work.checkpoint["remaining_windows"])
        assertTrue(work.recipes.all { (it.getValue("arguments").jsonObject.getValue("ranges") as JsonArray).size <= 4 })
        val preview = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), emptyMap(), base, head, "owner/repo", "selected", preview = true)
        assertEquals(JsonPrimitive(2), preview.checkpoint["total_windows"])
    }

    @Test fun clippedDiffSpansRemainVisibleInBothPartialAndFinalReviewReports() {
        val compared = comparison(listOf(json("""{"filename":"src/Huge.kt","status":"modified","patch":"@@ -1,3000 +1,3000 @@"}""")))
        val rows = linkedMapOf("status" to status(), "compare" to compared)
        val partial = GitHubEvidencePolicy.partial(rows, 1000, 1, task, "REPLAY_EVIDENCE_REQUIRED")
        assertTrue(partial.first, partial.first.contains("2 diff hunk side(s) exceed the automatic source-window limit"))
        assertEquals(JsonPrimitive(false), partial.second["completion_verified"])
        val final = GitHubEvidencePolicy.render(json("""{"claims":[{"kind":"not_measured","subject":"Source correctness"}],"questions":[]}"""), rows, 1000, 1, task)
        assertTrue(final.first, final.first.contains("2 diff hunk side(s) exceed the automatic source-window limit"))
        assertEquals(JsonPrimitive(false), final.second["completion_verified"])
    }

    @Test fun largeReviewIndexesAttemptedWindowsByExactRevisionAndPathWithoutLosingFairOrder() {
        fun path(index: Int) = "src/File${index.toString().padStart(4, '0')}.kt"
        val files = (0 until 2227).map { index ->
            json("""{"filename":"${path(index)}","status":"modified","patch":"@@ -400,4 +500,5 @@"}""")
        }
        val compared = comparison(files)
        val rows = linkedMapOf("status" to status(), "compare" to compared)
        fun source(index: Int, revision: String, start: Int, count: Int = 160) =
            receipt("github_read", json("""{"commit_sha":"$revision","ranges":[{"path":"${path(index)}","start_line":$start,"max_lines":$count}]}"""), json("{}"))
        for (index in 0 until 200) {
            rows["head-$index"] = source(index, head, 480)
            rows["base-$index"] = source(index, base, 380)
        }
        rows["foreign"] = JsonObject(source(200, head, 480) + ("binding" to JsonPrimitive("other-task")))
        rows["untrusted"] = JsonObject(source(201, head, 480) + ("trusted" to JsonPrimitive(false)))
        rows["short"] = source(202, head, 480, count = 159)
        rows["external"] = JsonObject(source(203, head, 480) + ("repository_role" to JsonPrimitive("READ_SOURCE")))
        rows["other-revision"] = source(204, "c".repeat(40), 480)
        val work = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), rows, base, head, "owner/repo", "selected")
        assertEquals(JsonPrimitive(4454), work.checkpoint["total_windows"])
        assertEquals(JsonPrimitive(400), work.checkpoint["attempted_windows"])
        assertEquals(JsonPrimitive(4054), work.checkpoint["remaining_windows"])
        assertEquals(2, work.recipes.size)
        for (recipe in work.recipes) {
            val args = recipe.getValue("arguments").jsonObject
            val expectedStart = if (args["commit_sha"] == JsonPrimitive(head)) 480 else 380
            val ranges = (args["ranges"] as JsonArray).map { it.jsonObject }
            assertEquals((200..203).map { JsonPrimitive(path(it)) }, ranges.map { it["path"] })
            assertTrue(ranges.all { it["start_line"] == JsonPrimitive(expectedStart) })
        }
    }

    @Test fun restoredReviewReplenishesAllWavesWithoutAcceptingForeignReadsOrClaimingCompletion() {
        val files = (1..12).map { json("""{"filename":"src/File$it.kt","status":"modified"}""") }
        val rows = linkedMapOf("status" to status(), "compare" to comparison(files))
        val attempted = mutableSetOf<Pair<String, String>>()
        repeat(6) { index ->
            val planned = requireNotNull(GitHubReviewComparison.plan(task, tools, rows.toMap()))
            val call = requireNotNull(planned.nextCall)
            val ranges = call.arguments["ranges"] as JsonArray
            assertTrue(ranges.size in 1..4)
            val foreign = JsonObject(receipt(call.name, call.arguments, json("{}")) + ("binding" to JsonPrimitive("another-task")))
            assertEquals(call.arguments, GitHubReviewComparison.plan(task, tools, rows + ("foreign" to foreign))?.nextCall?.arguments)
            for (range in ranges) assertTrue(attempted.add(call.arguments["commit_sha"].toString() to range.jsonObject["path"].toString()))
            rows["read-$index"] = receipt(call.name, call.arguments, json("{}"))
        }
        val exhausted = requireNotNull(GitHubReviewComparison.plan(task, tools, rows.toMap()))
        assertEquals(24, attempted.size)
        assertNull(exhausted.nextCall)
        assertEquals(JsonPrimitive(24), exhausted.checkpoint["source_work_queue"]?.jsonObject?.get("attempted_windows"))
        assertEquals(JsonPrimitive(0), exhausted.checkpoint["source_work_queue"]?.jsonObject?.get("remaining_windows"))
        assertEquals(JsonPrimitive(false), exhausted.checkpoint["source_review_verified"])
        assertNotNull(GitHubReviewComparison.incompleteReason(task, rows))
    }

    @Test fun sourceQueueUsesTheIssuedCursorAfterAnInventedCursorWasRejected() {
        val rows = linkedMapOf("status" to status(), "compare" to comparison(listOf(json("""{"filename":"src/A.kt","status":"added"}"""))))
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        val continuation = json("""{"tool":"github_read","arguments":{"view_cursor":"saved:230:8192"}}""")
        rows["source"] = JsonObject(
            receipt(next.name, next.arguments, json("""{"commit_sha":"$head","items":[]}""")) +
                ("view" to buildJsonObject { put("continuation_call", continuation) })
        )
        rows["rejected"] = JsonObject(receipt("github_read", json("""{"view_cursor":"saved:208:8192"}"""), json("{}"), false) + ("error_code" to JsonPrimitive("UNISSUED_CURSOR")))
        val recovered = requireNotNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
        assertEquals(continuation["arguments"], recovered.arguments)
        assertEquals("github_read", recovered.name)
        rows["continued"] = receipt(recovered.name, recovered.arguments, json("""{"commit_sha":"$head","items":[]}"""))
        assertNull(GitHubReviewComparison.plan(task, tools, rows)?.nextCall)
    }

    @Test fun exhaustedSavedSourceViewDoesNotStarveAnIndependentView() {
        val compared = comparison(
            listOf(
                json("""{"filename":"src/A.kt","status":"added"}"""),
                json("""{"filename":"src/B.kt","status":"added"}""")
            )
        )
        val rows = linkedMapOf("status" to status(), "compare" to compared)
        fun withNext(read: JsonObject, cursor: String) = JsonObject(
            read + (
                "view" to buildJsonObject {
                    put("continuation_call", json("""{"tool":"github_read","arguments":{"view_cursor":"$cursor"}}"""))
                }
                )
        )
        fun root(path: String, cursor: String) = withNext(
            receipt("github_read", json("""{"commit_sha":"$head","ranges":[{"path":"$path","start_line":1,"max_lines":160}]}"""), json("{}")),
            cursor
        )
        rows["a-root"] = root("src/A.kt", "view-a:10:8192")
        rows["b-root"] = root("src/B.kt", "view-b:10:8192")
        for (page in 1..4) {
            rows["a-page-$page"] = withNext(
                receipt("github_read", json("""{"view_cursor":"view-a:${page * 10}:8192"}"""), json("{}")),
                "view-a:${(page + 1) * 10}:8192"
            )
        }
        fun plan() = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), rows, base, head, "owner/repo", "selected")
        val work = plan()
        assertEquals(JsonPrimitive(2), work.checkpoint["issued_local_pages_pending"])
        assertEquals(JsonPrimitive(1), work.checkpoint["local_page_views_at_limit"])
        assertEquals(JsonPrimitive(1), work.checkpoint["local_page_views_ready"])
        assertEquals(JsonPrimitive("PER_SAVED_RESULT_VIEW"), work.checkpoint["automatic_local_page_limit_scope"])
        assertEquals(json("""{"view_cursor":"view-b:10:8192"}"""), work.recipes.single().getValue("arguments"))
        rows["b-page"] = receipt("github_read", json("""{"view_cursor":"view-b:10:8192"}"""), json("{}"))
        val exhausted = plan()
        assertTrue(exhausted.recipes.isEmpty())
        assertEquals(JsonPrimitive(1), exhausted.checkpoint["issued_local_pages_pending"])
        assertEquals(JsonPrimitive(0), exhausted.checkpoint["local_page_views_ready"])
        assertEquals(JsonPrimitive(true), exhausted.checkpoint["automatic_local_page_limit_reached"])
    }

    @Test fun earlierHeadersAndPartialRangesCannotRetireTheChangedSourceWindow() {
        val compared = comparison(listOf(json("""{"filename":"src/A.kt","status":"modified","patch":"@@ -400,4 +500,5 @@"}""")))
        val priorRanges = listOf(
            """{"path":"src/A.kt","start_line":1,"max_lines":20}""",
            """{"path":"src/A.kt","start_line":400,"max_lines":160}""",
            """{"path":"src/A.kt","start_line":500,"max_lines":160}""",
            """{"path":"src/A.kt","start_line":480,"max_lines":160,"start_offset":10}"""
        )
        for (priorRange in priorRanges) {
            val rows = linkedMapOf(
                "status" to status(),
                "compare" to compared,
                "earlier-read" to receipt("github_read", json("""{"commit_sha":"$head","ranges":[$priorRange]}"""), json("""{"commit_sha":"$head","items":[]}"""))
            )
            val planned = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
            val next = requireNotNull(planned.nextCall)
            assertEquals(JsonPrimitive(head), next.arguments["commit_sha"])
            assertEquals(json("""{"path":"src/A.kt","start_line":480,"max_lines":160}"""), (next.arguments["ranges"] as JsonArray).single())
            assertEquals(JsonPrimitive(0), planned.checkpoint["source_work_queue"]?.jsonObject?.get("attempted_windows"))
        }
    }

    @Test fun aContainingReadRetiresItsWindowButNotTheOtherRevision() {
        val compared = comparison(listOf(json("""{"filename":"src/A.kt","status":"modified","patch":"@@ -400,4 +500,5 @@"}""")))
        for (range in listOf(
            """{"path":"src/A.kt","start_line":400,"end_line":700}""",
            """{"path":"src/A.kt","start_line":480,"max_lines":160}"""
        )) {
            val rows = linkedMapOf(
                "status" to status(),
                "compare" to compared,
                "head-read" to receipt("github_read", json("""{"commit_sha":"$head","ranges":[$range]}"""), json("""{"commit_sha":"$head","items":[]}"""))
            )
            val planned = requireNotNull(GitHubReviewComparison.plan(task, tools, rows))
            assertEquals(JsonPrimitive(base), requireNotNull(planned.nextCall).arguments["commit_sha"])
            assertEquals(JsonPrimitive(1), planned.checkpoint["source_work_queue"]?.jsonObject?.get("attempted_windows"))
            assertEquals(JsonPrimitive(false), planned.checkpoint["source_review_verified"])
        }
    }

    @Test fun deletedAndRenamedSourceUsesExistingPathsAtEachRevision() {
        val compared = comparison(
            listOf(
                json("""{"filename":"src/Deleted.kt","status":"removed"}"""),
                json("""{"filename":"src/New.kt","previous_filename":"src/Old.kt","status":"renamed"}"""),
                json("""{"filename":"src/Added.kt","status":"added"}""")
            )
        )
        val work = GitHubReviewSourceQueue.plan(task, mapOf("compare" to compared), mapOf("status" to status()), base, head, "owner/repo", "selected")
        val byRevision = work.recipes.associate { recipe ->
            val args = recipe.getValue("arguments").jsonObject
            args["commit_sha"] to (args["ranges"] as JsonArray).map { it.jsonObject["path"] }.toSet()
        }
        assertEquals(setOf("src/Added.kt", "src/New.kt").map(::JsonPrimitive).toSet(), byRevision[JsonPrimitive(head)])
        assertEquals(setOf("src/Deleted.kt", "src/Old.kt").map(::JsonPrimitive).toSet(), byRevision[JsonPrimitive(base)])
        val observed = JsonObject(
            receipt("github_read", json("""{"commit_sha":"$base","ranges":[{"path":"src/Old.kt"}]}"""), json("""{"commit_sha":"$base","items":[{"path":"src/Old.kt","commit_sha":"$base","sha":"${"c".repeat(40)}","expected_blob_sha":"${"c".repeat(40)}","content":"fun beforeRename() = true","start_line":1,"end_line":1,"total_lines":1,"range_complete":true}]}""")) +
                ("source_head_sha" to JsonPrimitive(base))
        )
        val state = requireNotNull(GitHubReviewComparison.plan(task, emptyList(), mapOf("status" to status(), "compare" to compared, "source" to observed))).checkpoint
        assertEquals(JsonPrimitive(1), state["comparison_coverage"]?.jsonObject?.get("changed_files_with_source_observation"))
    }

    @Test fun reviewCountsSourceOnlyOnTheRevisionWhereTheChangedPathExists() {
        val files = listOf(
            json("""{"filename":"New.kt","status":"added"}"""),
            json("""{"filename":"Gone.kt","status":"removed"}"""),
            json("""{"filename":"After.kt","previous_filename":"Before.kt","status":"renamed"}""")
        )
        fun read(path: String, revision: String) = JsonObject(
            receipt("github_read", json("""{"commit_sha":"$revision","ranges":[{"path":"$path"}]}"""), json("""{"commit_sha":"$revision","items":[{"path":"$path","commit_sha":"$revision","sha":"${"c".repeat(40)}","expected_blob_sha":"${"c".repeat(40)}","content":"fun example() = true","start_line":1,"end_line":1,"total_lines":1,"range_complete":true}]}""")) +
                ("source_head_sha" to JsonPrimitive(revision))
        )
        val rows = mapOf("status" to status(), "comparison" to comparison(files), "wrong-added" to read("New.kt", base), "wrong-deleted" to read("Gone.kt", head), "wrong-renamed" to read("Before.kt", head))
        fun count(receipts: Map<String, JsonObject>) = GitHubReviewComparison.plan(task, emptyList(), receipts)?.checkpoint?.get("comparison_coverage")?.jsonObject?.get("changed_files_with_source_observation")
        assertEquals(JsonPrimitive(0), count(rows))
        assertNotNull(GitHubReviewComparison.incompleteReason(task, rows))
        val correct = rows + mapOf("added" to read("New.kt", head), "removed" to read("Gone.kt", base), "renamed" to read("Before.kt", base))
        assertEquals(JsonPrimitive(3), count(correct))
        assertNull(GitHubReviewComparison.incompleteReason(task, correct))
    }

    @Test fun interruptedBranchReviewSummarizesTheComparisonAndKeepsFullCoverageInTheReport() {
        val files = (1..119).map { json("""{"filename":"src/File$it.kt","status":"modified"}""") }
        val receipts = linkedMapOf(
            "status" to status(),
            "first" to comparison(files.take(100), page = 1, total = 119, more = true),
            "second" to comparison(files.drop(100), page = 2, total = 119)
        )
        val (text, report) = GitHubEvidencePolicy.partial(receipts, 1000, 1, task, "REPLAY_EVIDENCE_REQUIRED")
        assertTrue(text, text.contains("0 of 119 changed files"))
        assertTrue(text.contains(base) && text.contains(head) && text.contains("src/File1.kt"))
        assertTrue(text.contains("Comparison receipts: `first`, `second`"))
        assertFalse(text.contains("src/File4.kt") || text.contains("## Repository details"))
        assertTrue(text.contains("results for this head remain unverified") && text.length < 1000)
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(119), report.getValue("review_state").jsonObject.getValue("comparison_coverage").jsonObject["changed_files_without_source_observation"])
        assertEquals(JsonPrimitive(true), report["compact_review_checkpoint"])
        // Partial input must never become a complete comparison by being summarized.
        val incomplete = GitHubEvidencePolicy.partial(receipts - "second", 1000, 1, task, "REPLAY_EVIDENCE_REQUIRED")
        assertFalse(incomplete.first.contains("0 of 119 changed files"))
        assertTrue(incomplete.first.contains("0 of 100 observed changed files"))
        assertTrue(incomplete.first.contains("changed-file inventory is incomplete"))
        assertTrue(incomplete.first.contains("**Remaining comparison**"))
        assertTrue(incomplete.first.contains("**Answer incomplete.**"))
        assertEquals(JsonPrimitive(true), incomplete.second["compact_review_checkpoint"])
        assertEquals(JsonPrimitive(false), incomplete.second["completion_verified"])
    }

    @Test fun exhaustedIncompleteReviewPublishesUsefulScopeWithoutRepeatingTheOperationLedger() {
        val files = (1..100).map { json("""{"filename":"src/File$it.kt","status":"modified"}""") }
        val receipts = linkedMapOf("status" to status(), "first" to comparison(files, total = 1100, more = true))
        val (text, report) = GitHubEvidencePolicy.partial(receipts, 1000, 1, task, "GITHUB_TOOL_BUDGET_EXHAUSTED", remainingToolCalls = 0)
        assertTrue(text, text.contains("0 of 100 observed changed files"))
        assertTrue(text.contains("not the full review scope"))
        assertTrue(text.contains("Publish the evidence already gathered"))
        assertFalse(text.contains("## Recorded operations") || text.contains("## Repository details"))
        assertTrue(text.length < 1500)
        assertTrue(report.getValue("operation_coverage").let { it is JsonArray && it.isNotEmpty() })
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive("PUBLISH_RETAINED_EVIDENCE_AND_SAVE_REMAINING_CHECKS"), report["recovery_action"])
    }

    @Test fun formatterFailureKeepsItsRecoveryReasonAlongsideTheCompactComparison() {
        val receipts = linkedMapOf("status" to status(), "first" to comparison(listOf(json("""{"filename":"src/File.kt","status":"modified"}""")), total = 2, more = true))
        val (text, report) = GitHubEvidencePolicy.partial(receipts, 1000, 1, task, "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED")
        assertTrue(text, text.contains("0 of 1 observed changed files"))
        assertTrue(text.contains("could not read the result of its own answer check"))
        assertTrue(text.contains("**Report limit:**"))
        assertEquals(JsonPrimitive(false), report["retryable_without_new_input"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun missingBaselineUsesRetainedDecisionRatherThanExtractorQuestions() {
        val review = "Review this branch."
        val answer = json("""{"claims":[{"kind":"not_measured","subject":"Source correctness"}],"questions":["Should this review use the first parent instead?","Can we use more tool calls?"]}""")
        val (rendered, report) = GitHubEvidencePolicy.render(answer, mapOf("status" to status()), 1000, 1, review)
        val state = report.getValue("review_state").jsonObject
        assertEquals(JsonPrimitive("BASELINE_REQUIRED"), state["state"])
        assertEquals(JsonPrimitive(true), state["user_input_required"])
        assertFalse(state.containsKey("base_sha"))
        val nextSteps = rendered.substringAfter("## Next steps\n\n", "").substringBefore("\n\n## Retained review scope")
        assertTrue(nextSteps, nextSteps.contains("Baseline:"))
        assertTrue(nextSteps, nextSteps.contains("commit, tag or branch"))
        assertFalse(rendered.contains("Should this review use the first parent instead?"))
        assertFalse(rendered.contains("Can we use more tool calls?"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun mandatoryProjectionRetainsTheAnsweredBaselineAndCompletedLargeComparison() {
        val review = "Review this branch."
        val chooser = AgentToolDefinition("github_decide", "Choose", json("{}"), capabilities = setOf(AgentToolCapability.USER_DECISION))
        val rows = linkedMapOf("status" to status(), "head-detail" to receipt("github_context", json("""{"action":"commit","ref":"$head"}"""), json("""{"commit_sha":"$head","parents":[{"sha":"$base"}]}""")))
        val offered = requireNotNull(GitHubReviewComparison.plan(review, tools + chooser, rows)?.nextCall)
        rows["decision"] = JsonObject(
            receipt(offered.name, offered.arguments, json("""{"user_answer":"Before this commit (${base.take(12)})","cancelled":false}""")) + mapOf(
                "call_id" to JsonPrimitive(offered.callId),
                "shared_result" to JsonPrimitive(true),
                "dispatched" to JsonPrimitive(false)
            )
        )
        repeat(11) { page ->
            val count = if (page == 10) 55 else 100
            rows["page-$page"] = comparison((1..count).map { json("""{"filename":"src/Source${page * 100 + it}.kt","status":"modified"}""") }, page + 1, 1055, page < 10)
        }
        val state = requireNotNull(GitHubReviewComparison.plan(review, emptyList(), rows)).checkpoint
        assertEquals(JsonPrimitive(true), state["comparison_verified"])
        assertEquals(JsonPrimitive("decision"), state["baseline_decision_receipt_id"])
        val mandatory = GitHubVerificationCatalog.mandatory(GitHubEvidencePolicy.catalog(rows), state)
        assertEquals(setOf("decision", "status", "page-0", "page-10").map(::JsonPrimitive).toSet(), mandatory.map { it["receipt_id"] }.toSet())
        val last = mandatory.single { it["receipt_id"] == JsonPrimitive("page-10") }.getValue("facts").jsonObject
        assertEquals(JsonPrimitive(base), last["/base_sha"])
        assertEquals(JsonPrimitive(head), last["/head_sha"])
        assertEquals(JsonPrimitive(1055), last["/files_total"])
        val selected = GitHubVerificationCatalog.select(GitHubEvidencePolicy.catalog(rows), "Review changed files status status status")
        assertTrue(selected.filter { it["arguments"]?.jsonObject?.get("action") == JsonPrimitive("changes") }.all { "/base_sha" in it.getValue("facts").jsonObject })
        val answer = json("""{"claims":[{"kind":"not_measured","subject":"Source correctness"}],"questions":["Which baseline should I use?"]}""")
        val (rendered, report) = GitHubEvidencePolicy.render(answer, rows, 300_000, 9, review)
        assertFalse(rendered.contains("Which baseline should I use?"))
        assertTrue(rendered.contains(base))
        assertEquals(JsonPrimitive(base), report["review_state"]?.jsonObject?.get("base_sha"))
    }

    @Test fun comparisonPrerequisiteCanPassWhileSourceCorrectnessRemainsUnverified() {
        val prerequisite = "Inspect the exact head/base revisions and changed files"
        val correctness = "Identify correctness findings with file/line evidence"
        val request = "$task\nAcceptance criteria:\n- $prerequisite\n- $correctness"
        val rows = mapOf("status" to status(), "compare" to comparison(listOf(json("""{"filename":"src/A.kt","status":"modified"}"""))))
        assertNull(GitHubReviewComparison.comparisonIncompleteReason(request, rows))
        assertNotNull(GitHubReviewComparison.incompleteReason(request, rows))
        assertEquals(GitHubAcceptanceContract.Producer.COMPARISON_OBSERVATION, GitHubAcceptanceContract.producer(prerequisite))
        assertEquals(GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION, GitHubAcceptanceContract.producer("Inspect changed files and their source code"))
        assertEquals(GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION, GitHubAcceptanceContract.producer("Inspect changed files for security implications"))
        assertFalse(GitHubReviewComparison.comparisonOnly("Inspect the exact head/base revisions and changed files for security implications"))
        val claims = listOf(json("""{"kind":"fact","status":"VERIFIED","receipt_id":"compare"}"""))
        val answer = buildJsonObject {
            put(
                "requirement_claims",
                buildJsonObject {
                    put(GitHubRequestCompletion.id(prerequisite), JsonArray(listOf(JsonPrimitive(0))))
                    put(GitHubRequestCompletion.id(correctness), JsonArray(listOf(JsonPrimitive(0))))
                }
            )
        }
        val completion = GitHubRequestCompletion.evaluate(request, claims, answer, rows, 1000)
        val acceptance = completion.getValue("requirements").let { it as JsonArray }.map { it.jsonObject }.associateBy { it["requirement"] }
        assertEquals(JsonPrimitive("PASSED"), acceptance[JsonPrimitive(prerequisite)]?.get("status"))
        assertFalse(acceptance[JsonPrimitive(correctness)]?.get("status") == JsonPrimitive("PASSED"))
        assertEquals(JsonPrimitive(false), completion["completion_verified"])
    }

    @Test fun naturalLatestPrRecommendationsSelectTheLiveComparison() {
        for (task in listOf("Examine gateway and list improvements based off the latest PR", "List Intelligence System Upgrades based on the latest PR branch", "List improvements basedoff the latest open PR")) {
            assertTrue(task, GitHubReviewComparison.latestPullRequested(task))
        }
        assertTrue(GitHubReviewComparison.latestPullRequested("Implement all improvements based off the latest PR"))
        assertFalse(GitHubReviewComparison.latestPullRequested("The report said: \"List improvements based off the latest PR\""))
    }
}
