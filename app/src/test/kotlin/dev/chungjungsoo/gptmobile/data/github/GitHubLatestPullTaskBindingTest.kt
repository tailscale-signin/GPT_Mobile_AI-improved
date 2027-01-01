package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubTaskScope
import dev.chungjungsoo.gptmobile.data.agent.GitHubTaskSourceRejected
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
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

class GitHubLatestPullTaskBindingTest {
    private val request = "Examine all issues and bugs, offer solutions based on the latest PR branch. Update the intelligence system"
    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val newer = "c".repeat(40)
    private val scope = GitHubTaskScope(true, GitHubRepositoryContext("owner", "repo", "main"), "connection", null, 1)
    private fun tool(family: String) = GitHubOperationTool.definition(family).copy(name = family + "__connection", githubSelectedRepository = "owner/repo", githubSelectedRef = "main")
    private val tools = listOf(tool("github_context"), tool("github_pr"), tool("github_read"), tool("github_search"), tool("github_write"), tool("github_commit"), tool("github_stage_patch"))
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject) = buildJsonObject {
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
        put("repository", "owner/repo")
        put("binding", "accepted-task")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("dispatched", true)
    }

    private fun inventory(number: Int = 12) = receipt(
        tool("github_pr").name,
        json("""{"action":"list","state":"open","per_page":100,"page":1,"verify_live":true}"""),
        json("""{"items":[{"number":$number,"state":"open","created_at":"2026-12-05T10:00:00Z"}],"total_count":1,"has_more":false,"complete":true}""")
    )

    private fun metadata(sha: String = head, number: Int = 12, sourceRepo: String = "owner/repo") = receipt(
        tool("github_pr").name,
        json("""{"action":"context","pull_number":$number,"include_files":false,"include_checks":false,"verify_live":true}"""),
        json("""{"pull_request":{"number":$number,"head":{"ref":"feature/repair","sha":"$sha","repo":{"full_name":"$sourceRepo"}},"base":{"ref":"main","sha":"$base","repo":{"full_name":"owner/repo"}}}}""")
    )

    private fun rows() = linkedMapOf("selected-pr" to inventory(), "pr-head" to metadata())
    private fun bind(family: String, arguments: JsonObject, rows: Map<String, JsonObject> = rows(), task: String = request): JsonObject = scope.sourceArguments(task, tool(family), arguments, rows, tools)
    private fun rejected(code: String, block: () -> Unit) {
        val failure = runCatching(block).exceptionOrNull()
        assertTrue(failure.toString(), failure is GitHubTaskSourceRejected)
        assertEquals(code, (failure as GitHubTaskSourceRejected).errorCode)
    }

    @Test fun suppliedReviewAndTestWordingsBindReferencesWithoutGrantingWrites() {
        for (task in listOf(
            "Examine this on the latest PR branches:",
            "Examine this on the latest PR branch",
            "Test all GitHub tools on the latest PR branch",
            "Please diagnose CI on the newest open pull request",
            "Run all tests on the latest PR branch"
        )) {
            assertTrue(task, GitHubReviewComparison.latestPullRequested(task))
            assertEquals(task, JsonPrimitive(head), scope.sourceBinding(task, rows(), tools)?.get("head_sha"))
            assertEquals(task, JsonPrimitive(head), bind("github_search", json("""{"query":"foo"}"""), task = task)["commit_sha"])
        }
        for (task in listOf(
            "Do not examine this on the latest PR branches",
            "Examine this, but not on the latest PR branch",
            "Review this on the latest PR. Don't review this on the latest PR.",
            "Why did you test all GitHub tools on the latest PR branch?",
            "Explain this example: \u0060Test all GitHub tools on the latest PR branch\u0060",
            "Examine this:\n> Examine this on the latest PR branches"
        )) {
            assertFalse(task, GitHubReviewComparison.latestPullRequested(task))
        }
    }

    private fun pairInventory() = JsonObject(
        inventory() + ("result" to json("""{"items":[{"number":99,"state":"open","created_at":"2026-12-04T10:00:00Z"},{"number":12,"state":"open","created_at":"2026-12-05T10:00:00Z"}],"total_count":2,"has_more":false,"complete":true}"""))
    )

    @Test fun pluralReadPinsEachBranchAndRefusesAnAmbiguousWrite() {
        val task = "Examine this on the latest PR branches:"
        val retained = linkedMapOf("list" to pairInventory(), "first" to metadata(), "second" to metadata(newer, 99))
        val plan = requireNotNull(GitHubReviewComparison.plan(task, tools, retained))
        assertEquals("[12,99]", plan.checkpoint["requested_pull_numbers"].toString())
        assertEquals(JsonPrimitive(2), plan.checkpoint["remaining_pull_count"])
        assertEquals(JsonPrimitive(head), plan.nextCall?.arguments?.get("commit_sha"))
        assertEquals(JsonPrimitive(newer), bind("github_search", json("""{"query":"app","commit_sha":"$newer"}"""), retained, task)["commit_sha"])
        rejected("GITHUB_TASK_SOURCE_MISMATCH") {
            bind("github_context", json("""{"action":"changes","base_sha":"$head","commit_sha":"$newer"}"""), retained, task)
        }
        assertNotNull(GitHubReviewComparison.incompleteReason(task, retained))
        fun recordEmptyComparison(sha: String) {
            val call = requireNotNull(GitHubReviewComparison.plan(task, tools, retained)?.nextCall)
            assertEquals(JsonPrimitive(sha), call.arguments["commit_sha"])
            retained[call.callId] = receipt(call.name, call.arguments, json("""{"base_sha":"$base","head_sha":"$sha","tree_complete":true,"has_more":false,"files_total":0,"files":[]}"""))
        }
        recordEmptyComparison(head)
        assertEquals(JsonPrimitive(1), GitHubReviewComparison.plan(task, tools, retained)?.checkpoint?.get("remaining_pull_count"))
        assertNotNull(GitHubReviewComparison.incompleteReason(task, retained))
        recordEmptyComparison(newer)
        assertEquals(JsonPrimitive(0), GitHubReviewComparison.plan(task, tools, retained)?.checkpoint?.get("remaining_pull_count"))
        assertNull(GitHubReviewComparison.incompleteReason(task, retained))
        val mutation = "Implement all repairs on the latest PR branches"
        assertNull(scope.sourceBinding(mutation, retained, tools))
        assertEquals(JsonPrimitive(true), GitHubReviewComparison.plan(mutation, tools, retained)?.checkpoint?.get("user_input_required"))
    }

    @Test fun suiteResolvesPullBeforeStatusAndNeverFreezesWorkspaceMain() {
        val task = "Test all GitHub tools on the latest PR branch"
        val retained = linkedMapOf<String, JsonObject>()
        fun next() = requireNotNull(GitHubTestChecklist.nextCall(task, tools, retained, 80))
        assertTrue(GitHubTestChecklist.integration(task))
        assertEquals(JsonPrimitive("list"), next().arguments["action"])
        assertEquals(JsonPrimitive("list"), GitHubTestChecklist.schedule(task, tools, tools, retained, 80).next?.arguments?.get("action"))
        val sample = "$task\n" + GitHubIntegrationTestMode.READ_ONLY.marker + "\n" + GitHubRepresentativeScope.marker(20)
        assertEquals(JsonPrimitive("list"), GitHubTestChecklist.schedule(sample, tools, tools, retained, 80).next?.arguments?.get("action"))
        rejected("GITHUB_TASK_SOURCE_REQUIRED") { bind("github_context", json("""{"action":"status"}"""), retained, task) }
        retained["list"] = pairInventory()
        assertEquals(JsonPrimitive("context"), next().arguments["action"])
        assertEquals(JsonPrimitive(12), next().arguments["pull_number"])
        retained["metadata"] = metadata()
        val status = next()
        assertEquals(JsonPrimitive("status"), status.arguments["action"])
        assertEquals(JsonPrimitive("feature/repair"), status.arguments["ref"])
        assertEquals(JsonPrimitive(head), status.arguments["commit_sha"])
        assertEquals(status.arguments, bind("github_context", status.arguments, retained, task))
        val checkpoint = GitHubTestChecklist.checkpoint(task, retained, tools, 80)
        assertTrue(GitHubTestChecklist.progressSummary(checkpoint, status).contains("PR #12"))
        assertEquals(JsonPrimitive(head), (checkpoint["suite_source"] as JsonObject)["head_sha"])
        val ambiguous = task + "es"
        val stop = GitHubIntegrationReport.stopReason(ambiguous, retained, tools, 80)
        assertEquals(JsonPrimitive("PR_SELECTION_REQUIRED"), stop["code"])
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_context", json("""{"action":"status","ref":"main"}"""), retained, task) }
        // The refusal names the accepted source, so the model does not have to guess it in another round.
        val elsewhere = runCatching { bind("github_context", json("""{"action":"status","ref":"main"}"""), retained, task) }.exceptionOrNull() as GitHubTaskSourceRejected
        assertEquals(json("""{"action":"status","ref":"feature/repair"}"""), elsewhere.correction)
        assertTrue(elsewhere.message.orEmpty(), "feature/repair at $head" in elsewhere.message.orEmpty())
        assertEquals(status.arguments["ref"], bind("github_context", requireNotNull(elsewhere.correction), retained, task)["ref"])
        val ci = bind("github_ci", json("""{"action":"runs","per_page":10}"""), retained, task)
        assertEquals(JsonPrimitive(head), ci["commit_sha"])
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_ci", json("""{"action":"runs","head_sha":"$newer"}"""), retained, task) }
        fun live(sha: String) = receipt(status.name, status.arguments, json("""{"commit_sha":"$sha","branch":"feature/repair"}"""))
        assertNull(GitHubIntegrationRunContext.capture(live(newer), "2022-11-28"))
        retained["drift"] = live(newer)
        assertEquals(JsonPrimitive("context"), next().arguments["action"])
        assertEquals(JsonPrimitive(12), next().arguments["pull_number"])
        retained["refreshed"] = metadata(newer)
        assertEquals(JsonPrimitive(newer), next().arguments["commit_sha"])
        retained.remove("drift")
        retained.remove("refreshed")
        retained["status"] = live(head)
        assertFalse(GitHubIntegrationRunContext.invalidated(retained, task))
        assertEquals(JsonPrimitive(head), GitHubIntegrationRunContext.snapshot(retained, task)["requested_head_sha"])
        val locked = requireNotNull(GitHubIntegrationRunContext.capture(retained.getValue("status"), "2022-11-28"))
        val orphan = retained - "status" + ("metadata" to JsonObject(metadata() + ("execution_context" to locked)))
        assertTrue(GitHubIntegrationRunContext.invalidated(orphan, task))
        assertEquals(JsonPrimitive(12), GitHubSelfTestPullReads.select(retained.values.toList())?.row?.get("number"))
        retained["status"] = receipt(status.name, json("""{"action":"status"}"""), json("""{"commit_sha":"$newer","branch":"main"}"""))
        assertTrue(GitHubIntegrationRunContext.invalidated(retained, task))
        assertNull(GitHubTestChecklist.nextCall(task, tools, retained, 80))
    }

    @Test fun selectedConnectionUidAndModelAliasBindTheSameVerifiedPullAfterRestore() {
        val uid = "00000000-0000-4000-8000-000000000001"
        val repository = requireNotNull(scope.repository)
        val context = GitHubPlanningContext(uid, "__github_api", repository)
        val selected = GitHubTaskScope.select(request, null, listOf(context), true)
        val aliased = tools.map { it.copy(name = it.name.substringBefore("__") + "__github_api") }
        val retained = rows().mapValues { (_, row) ->
            JsonObject(row + ("tool" to JsonPrimitive(row.getValue("tool").toString().trim('"').substringBefore("__") + "__github_api")))
        }
        val restored = Json.parseToJsonElement(JsonObject(retained).toString()).jsonObject.mapValues { it.value.jsonObject }
        assertEquals(uid, selected.connectionUid)
        assertEquals(JsonPrimitive(head), selected.sourceBinding(request, restored, aliased)?.get("head_sha"))
        val comparison = requireNotNull(GitHubReviewComparison.plan(request, aliased, restored)?.nextCall)
        val comparisonTool = aliased.single { it.name == comparison.name }
        assertEquals(JsonPrimitive(base), comparison.arguments["base_sha"])
        assertEquals(JsonPrimitive(head), comparison.arguments["commit_sha"])
        assertEquals(comparison.arguments, selected.sourceArguments(request, comparisonTool, comparison.arguments, restored, aliased))
        val read = aliased.single { it.name == "github_read__github_api" }
        val args = json("""{"ranges":[{"path":"app.kt","start_line":1,"end_line":3}]}""")
        assertEquals(JsonPrimitive(head), selected.sourceArguments(request, read, args, restored, aliased)["commit_sha"])

        assertNull(selected.copy(connectionUid = "another-connection").sourceBinding(request, restored, aliased))
        rejected("GITHUB_REPOSITORY_TARGET_MISMATCH") {
            selected.sourceArguments(request, read.copy(name = "github_read__other"), args, restored, aliased)
        }
        val workspace = GitHubConversationContext(uid, repository.owner, repository.repo, repository.ref, base, "profile")
        val collision = GitHubTaskScope.select(request, workspace, listOf(context, context.copy(connectionUid = "other-uid")), true)
        assertNull(collision.sourceBinding(request, restored, aliased))
        val changedAlias = GitHubTaskScope.select(request, workspace, listOf(context.copy(toolSuffix = "__new_alias")), true)
        assertNull(changedAlias.sourceBinding(request, restored, aliased))
    }

    @Test fun mixedImplementationStartsWithTheExistingReadOnlyPrPrerequisite() {
        assertTrue(GitHubRequestCompletion.requestsExecution(request))
        assertTrue(GitHubReviewComparison.latestPullRequested(request))
        val plan = requireNotNull(GitHubReviewComparison.plan(request, tools, emptyMap()))
        assertEquals(JsonPrimitive("list"), plan.nextCall?.arguments?.get("action"))
        assertEquals(JsonPrimitive(true), plan.nextCall?.arguments?.get("verify_live"))
        assertEquals(tool("github_pr").name, plan.nextCall?.name)
        assertNull(plan.checkpoint["task_source_binding"])
        rejected("GITHUB_TASK_SOURCE_REQUIRED") { bind("github_search", json("""{"query":"intelligence"}"""), emptyMap()) }
        val discovery = json("""{"action":"list","state":"open"}""")
        assertEquals(discovery, bind("github_pr", discovery, emptyMap()))
        assertFalse(GitHubReviewComparison.latestPullRequested("Explain this example: `Review the latest PR and implement changes`"))
        assertFalse(GitHubReviewComparison.latestPullRequested("Do not implement changes on the latest PR"))
    }

    @Test fun omittedReadAndEditSelectorsUseTheExactPrWithoutChangingTheWorkspace() {
        val search = bind("github_search", json("""{"query":"intelligence","mode":"literal"}"""))
        assertEquals(JsonPrimitive(head), search["commit_sha"])
        val write = bind("github_write", json("""{"files":[{"path":"app.kt","content":"fixed"}],"message":"Repair behavior"}"""))
        assertEquals(JsonPrimitive("feature/repair"), write["branch"])
        assertEquals(JsonPrimitive(head), write["expected_head_sha"])
        val branch = bind("github_commit", json("""{"action":"branch","branch":"feature/requested-child"}"""))
        assertEquals(JsonPrimitive("feature/requested-child"), branch["branch"])
        assertEquals(JsonPrimitive("feature/repair"), branch["from_branch"])
        assertEquals(JsonPrimitive(head), branch["expected_head_sha"])
        assertEquals("main", scope.repository?.ref)
        assertNull(scope.observedCommitSha)
        val binding = requireNotNull(scope.sourceBinding(request, rows(), tools))
        assertEquals(JsonPrimitive(GitHubEvidenceBook.digest(request)), binding["request_digest"])
        assertEquals(JsonPrimitive("selected-pr"), binding["selection_receipt_id"])
        assertEquals(JsonPrimitive(false), binding["changes_saved_workspace"])
        val baseRead = json("""{"commit_sha":"$base","ranges":[{"path":"app.kt","start_line":1,"end_line":3}]}""")
        assertEquals(baseRead, bind("github_read", baseRead))
    }

    @Test fun rejectedSearchSuggestsAReplayableReadWithoutChangingTheOriginal() {
        val stale = json("""{"query":"bug","commit_sha":"$newer"}""")
        val rejection = runCatching { bind("github_search", stale) }.exceptionOrNull() as GitHubTaskSourceRejected
        val corrected = requireNotNull(rejection.correction)
        assertEquals(json("""{"query":"bug","commit_sha":"$head"}"""), corrected)
        assertEquals(corrected, bind("github_search", corrected))
        assertEquals(JsonPrimitive(newer), stale["commit_sha"])
    }

    @Test fun qualifiedPrBranchSelectorsResolveForReadsOnly() {
        val status = bind("github_context", json("""{"action":"status","ref":"refs/heads/feature/repair"}"""))
        assertEquals(JsonPrimitive("feature/repair"), status["ref"])
        val branch = bind("github_context", json("""{"action":"branch","branch":"refs/heads/feature/repair"}"""))
        assertEquals(JsonPrimitive("feature/repair"), branch["branch"])
        for (ref in listOf("refs/heads/main", "refs/tags/feature/repair")) {
            rejected("GITHUB_TASK_SOURCE_MISMATCH") {
                bind("github_context", json("""{"action":"status","ref":"$ref"}"""))
            }
        }
        rejected("GITHUB_TASK_SOURCE_MISMATCH") {
            bind("github_write", json("""{"branch":"refs/heads/feature/repair","files":[],"message":"Keep write binding exact"}"""))
        }
    }

    @Test fun explicitConflictingTargetsAndReadOnlyImplementationNeverDispatch() {
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_search", json("""{"query":"bug","commit_sha":"$newer"}""")) }
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_write", json("""{"branch":"main","files":[],"message":"bad"}""")) }
        rejected("GITHUB_REPOSITORY_TARGET_MISMATCH") { bind("github_read", json("""{"owner":"other","repo":"repo","ranges":[]}""")) }
        rejected("PERMISSION_DENIED") { bind("github_write", json("""{"files":[],"message":"bad"}"""), task = "Review the latest PR") }
        val cursor = json("""{"view_cursor":"saved-source:4:1024"}""")
        assertEquals(cursor, bind("github_read", cursor, emptyMap()))
        assertNull(scope.sourceBinding(request, mapOf("selected-pr" to inventory(), "foreign" to metadata(sourceRepo = "other/repo")), tools))
    }

    @Test fun rawNativeActionsCannotBypassSourcePinningOrSchemaAdmission() {
        val raw = AgentToolDefinition("github__connection", "Native fixture", json("""{"type":"object","properties":{"action":{"type":"string"},"owner":{"type":"string"},"repo":{"type":"string"},"path":{"type":"string"},"commit_sha":{"type":"string"},"branch":{"type":"string"},"expected_head_sha":{"type":"string"}},"additionalProperties":true}"""))
        val read = scope.sourceArguments(request, raw, json("""{"action":"read_code","path":"app.kt"}"""), rows(), tools)
        assertEquals(JsonPrimitive(head), read["commit_sha"])
        for (selector in listOf("ref", "branch")) {
            val selected = json("""{"action":"read_code","path":"app.kt","$selector":"$base"}""")
            val bounded = scope.sourceArguments(request, raw, selected, rows(), tools)
            assertEquals(JsonPrimitive(base), bounded["commit_sha"])
            assertEquals(selected[selector], bounded[selector])
            rejected("GITHUB_TASK_SOURCE_MISMATCH") { scope.sourceArguments(request, raw, JsonObject(selected + ("commit_sha" to JsonPrimitive(head))), rows(), tools) }
        }
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { scope.sourceArguments(request, raw, json("""{"action":"commit_files","branch":"main"}"""), rows(), tools) }
        val narrow = tool("github_search").copy(inputSchema = json("""{"type":"object","properties":{"query":{"type":"string"}},"additionalProperties":false}"""))
        rejected("GITHUB_TASK_SOURCE_SCHEMA_REQUIRED") { scope.sourceArguments(request, narrow, json("""{"query":"bug"}"""), rows(), tools) }
    }

    @Test fun headChangeRetainsItsTypedFailureAndRequiresFreshMetadata() {
        val code = "GITHUB_PR_HEAD_CHANGED"
        assertEquals(code, GitHubFailurePolicy.recordedCode("Read failed: $code"))
        assertTrue(GitHubFailurePolicy.requiresCorrection(code))
        val hint = GitHubFailurePolicy.recoveryHint(code)
        assertTrue(hint.contains("same selected pull request"))
        assertTrue(hint.contains("do not retry stale inventory arguments"))
    }

    @Test fun resumeKeepsItsSelectedPrAndUpdatesOnlyItsObservedRevision() {
        val original = rows()
        val selected = requireNotNull(scope.sourceBinding(request, original, tools))
        val restored = Json.parseToJsonElement(JsonObject(original).toString()).jsonObject.mapValues { it.value.jsonObject }.toMutableMap()
        restored["later-inventory"] = inventory(13)
        restored["unrelated-pr"] = metadata(newer, 13)
        assertEquals(selected, scope.sourceBinding(request, restored, tools))
        restored["same-pr-new-head"] = metadata(newer)
        val current = requireNotNull(scope.sourceBinding(request, restored, tools))
        assertEquals(JsonPrimitive(12), current["pull_number"])
        assertEquals(selected["selection_receipt_id"], current["selection_receipt_id"])
        assertEquals(JsonPrimitive(newer), current["head_sha"])
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_search", json("""{"query":"bug","commit_sha":"$head"}"""), restored) }
        assertEquals(JsonPrimitive(newer), bind("github_search", json("""{"query":"bug"}"""), restored)["commit_sha"])
        assertNull(GitHubReviewComparison.taskSourceBinding(request, restored, repository = "other/repo", binding = "accepted-task"))
        assertNull(GitHubReviewComparison.taskSourceBinding(request, restored, repository = "owner/repo", binding = "other-task"))
        assertNotNull(current["head_observation_receipt_id"])
    }

    @Test fun onlyVerifiedPublicationOnTheSelectedBranchAdvancesTheTaskHead() {
        fun published(branch: String, expected: String = head) = JsonObject(
            receipt(
                tool("github_write").name,
                json("""{"files":[],"branch":"$branch","expected_head_sha":"$expected"}"""),
                json("""{"sha":"$newer","committed":true,"remote_state_verified":true,"receipt_verified":true}""")
            ) + ("source_head_sha" to JsonPrimitive(newer))
        )
        val retained = rows()
        retained["other-branch"] = published("other/branch")
        retained["stale-parent"] = published("feature/repair", base)
        retained["other-connection"] = JsonObject(published("feature/repair") + ("tool" to JsonPrimitive("github_write__other")))
        retained["ineligible"] = JsonObject(published("feature/repair") + ("verification_eligible" to JsonPrimitive(false)))
        assertEquals(JsonPrimitive(head), scope.sourceBinding(request, retained, tools)?.get("head_sha"))
        retained["verified-publication"] = published("feature/repair")
        val current = requireNotNull(scope.sourceBinding(request, retained, tools))
        assertEquals(JsonPrimitive(newer), current["head_sha"])
        assertEquals(JsonPrimitive("verified-publication"), current["head_observation_receipt_id"])
        assertEquals(JsonPrimitive("selected-pr"), current["selection_receipt_id"])
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_read", json("""{"commit_sha":"$head","ranges":[]}"""), retained) }
        assertNull(scope.copy(connectionUid = "other").sourceBinding(request, retained, tools))
    }

    @Test fun failedCurrentMetadataCannotReuseTheEarlierPrHead() {
        val retained = rows()
        retained["failed-refresh"] = JsonObject(metadata(newer) + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GITHUB_ACCESS_REQUIRED")))
        assertNull(scope.sourceBinding(request, retained, tools))
        rejected("GITHUB_TASK_SOURCE_REQUIRED") { bind("github_read", json("""{"ranges":[]}"""), retained) }
    }

    @Test fun interactionComparisonReadsItsObservedRuntimeWithoutChangingTheImplementationHead() {
        val task = "Analyze all issues in this current GitHub interaction compared to the latest PR branch. Implement the repairs."
        val installed = "d".repeat(40)
        val retained = rows()
        retained["pr-head"] = JsonObject(metadata() + ("runtime_identity" to json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_repository":"owner/repo","app_source_sha":"$installed"}""")))
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, retained)?.nextCall)
        assertEquals(tool("github_context").name, next.name)
        assertEquals(JsonPrimitive(installed), next.arguments["base_sha"])
        assertEquals(next.arguments, bind("github_context", next.arguments, retained, task))
        assertEquals(JsonPrimitive(installed), bind("github_read", json("""{"commit_sha":"$installed","ranges":[{"path":"app.kt","start_line":1,"end_line":3}]}"""), retained, task)["commit_sha"])

        val write = bind("github_write", json("""{"files":[{"path":"app.kt","content":"fixed"}],"message":"Repair observed behavior"}"""), retained, task)
        assertEquals(JsonPrimitive("feature/repair"), write["branch"])
        assertEquals(JsonPrimitive(head), write["expected_head_sha"])
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_write", json("""{"branch":"$installed","files":[],"message":"Wrong branch"}"""), retained, task) }
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_context", JsonObject(next.arguments + ("base_sha" to JsonPrimitive(newer))), retained, task) }
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_context", JsonObject(next.arguments + ("commit_sha" to JsonPrimitive(installed))), retained, task) }

        val restored = Json.parseToJsonElement(JsonObject(retained).toString()).jsonObject.mapValues { it.value.jsonObject }
        assertEquals(scope.sourceBinding(task, retained, tools), scope.sourceBinding(task, restored, tools))
        retained["pr-head"] = JsonObject(metadata() + ("runtime_identity" to json("""{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_repository":"other/repo","app_source_sha":"$installed"}""")))
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_context", next.arguments, retained, task) }
    }

    @Test fun interactionComparisonAllowsOnlyAnObservedEarlierHeadOfItsSelectedPr() {
        val task = "Analyze the issues in this current interaction compared to the latest PR branch. Implement repairs."
        val retained = rows()
        retained["new-head"] = metadata(newer)
        val next = requireNotNull(GitHubReviewComparison.plan(task, tools, retained)?.nextCall)
        assertEquals(JsonPrimitive(head), next.arguments["base_sha"])
        assertEquals(JsonPrimitive(newer), next.arguments["commit_sha"])
        assertEquals(next.arguments, bind("github_context", next.arguments, retained, task))
        assertEquals(JsonPrimitive(head), bind("github_read", json("""{"commit_sha":"$head","ranges":[{"path":"app.kt","start_line":1,"end_line":3}]}"""), retained, task)["commit_sha"])
        assertEquals(JsonPrimitive(newer), bind("github_write", json("""{"files":[{"path":"app.kt","content":"fixed"}],"message":"Repair current head"}"""), retained, task)["expected_head_sha"])

        val unrelated = linkedMapOf("selected-pr" to inventory(), "other-pr-head" to metadata(number = 13), "new-head" to metadata(newer))
        rejected("GITHUB_TASK_SOURCE_MISMATCH") { bind("github_read", json("""{"commit_sha":"$head","ranges":[]}"""), unrelated, task) }
    }

    @Test fun sourceBindingDoesNotRequireOptionalReviewToolsOrDistinctBaseline() {
        val task = "Analyze all issues in this current GitHub interaction compared to the latest PR branch. Implement repairs."
        val readOnlyTools = listOf(tool("github_pr"), tool("github_read"))
        val retained = rows()
        assertEquals(JsonPrimitive(head), scope.sourceBinding(task, retained, readOnlyTools)?.get("head_sha"))
        assertEquals(JsonPrimitive(head), scope.sourceArguments(task, tool("github_read"), json("""{"ranges":[{"path":"app.kt","start_line":1,"end_line":3}]}"""), retained, readOnlyTools)["commit_sha"])

        retained["pr-head"] = metadata(base)
        assertEquals(JsonPrimitive("BASELINE_REQUIRED"), GitHubReviewComparison.plan(request, tools, retained)?.checkpoint?.get("state"))
        assertEquals(JsonPrimitive(base), scope.sourceBinding(request, retained, tools)?.get("head_sha"))
        assertEquals(JsonPrimitive(base), bind("github_write", json("""{"files":[{"path":"app.kt","content":"fixed"}],"message":"Repair on selected PR"}"""), retained)["expected_head_sha"])
    }
}
