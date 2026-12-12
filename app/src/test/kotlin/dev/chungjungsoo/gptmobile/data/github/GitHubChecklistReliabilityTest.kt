package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistReliabilityTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun tool(name: String, actions: String) = AgentToolDefinition(name, name, json("""{"properties":{"action":{"enum":[$actions]},"verify_live":{"type":"boolean"},"view_cursor":{"type":"string"},"branch":{"type":"string"},"ref":{"type":"string"},"from_branch":{"type":"string"},"expected_head_sha":{"type":"string"},"refresh":{"type":"boolean"}}}"""))
    private val branches = tool("github_context", "\"branches\"")
    private val remote = json("""{"tool":"github_context","arguments":{"action":"branches","page":2}}""")
    private val fragmented = json("""{"trusted":true,"success":true,"dispatched":true,"tool":"github_context","arguments":{"action":"branches"},"result":{"items":[{"name":"main"}],"has_more":true},"view":{"local_page_complete":false,"continuation_call":{"tool":"github_context","arguments":{"view_cursor":"saved:1"}}},"retained_result_complete":true,"result_sha256":"source-digest","retained_remote_continuations":[{"call":$remote}]}""")
    private fun selectedSource(fixtureRepository: Boolean = false): JsonObject {
        val repository = if (fixtureRepository) {
            json("""{"default_branch":"main","full_name":"o/r","private":true,"topics":["gpt-mobile-integration-fixtures"]}""")
        } else {
            json("""{"default_branch":"main"}""")
        }
        return json("""{"receipt_id":"source","binding":"task","repository":"o/r","workspace_branch":"main","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"github_context","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"${"a".repeat(40)}","repository":$repository}}""")
    }

    @Test fun completeRetainedSourceSkipsDisplayFragmentsButKeepsExactRemoteRecipe() {
        val receipts = mapOf("selected" to selectedSource(), "source" to fragmented)
        assertEquals(listOf(remote), GitHubTestChecklist.pendingPages(receipts))
        assertEquals(remote["arguments"], GitHubTestChecklist.nextCall("test all tools and all branches", listOf(branches), receipts)?.arguments)
        // Older/partial evidence still needs the exact saved display pages.
        val legacy = JsonObject(fragmented - "retained_result_complete")
        assertEquals(json("""{"view_cursor":"saved:1"}"""), GitHubTestChecklist.pendingPages(mapOf("source" to legacy)).single()["arguments"])
    }

    @Test fun retainedContinuationsRequireLiveTaskBoundSelectedSource() {
        val selected = selectedSource()
        val unavailable = listOf(
            "missing status" to null,
            "cached status" to JsonObject(selected + ("evidence_origin" to JsonPrimitive("CACHED"))),
            "missing task binding" to JsonObject(selected - "binding"),
            "missing repository" to JsonObject(selected - "repository"),
            "missing source revision" to JsonObject(selected + ("result" to json("""{"branch":"main"}"""))),
            "selected branch mismatch" to JsonObject(selected + ("workspace_branch" to JsonPrimitive("other")))
        )
        unavailable.forEach { (reason, source) ->
            val receipts = linkedMapOf("fragmented" to fragmented)
            source?.let { receipts["selected"] = it }
            assertEquals(reason, listOf(remote), GitHubTestChecklist.pendingPages(receipts))
            assertEquals(reason, null, GitHubTestChecklist.nextCall("test all tools and all branches", listOf(branches), receipts, remainingToolCalls = 3))
        }
    }

    @Test fun diagnosticReadsUseTheRemainingAllowanceWhileConcreteProofStillReservesCalls() {
        val receipts = mapOf("selected" to selectedSource())
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(branches), receipts, remainingToolCalls = 0))
        assertNotNull(GitHubTestChecklist.nextCall("test all tools", listOf(branches), receipts, remainingToolCalls = 2))
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(branches), receipts, remainingToolCalls = 2, verificationReserve = 2))
        assertNotNull(GitHubTestChecklist.nextCall("test all tools", listOf(branches), receipts, remainingToolCalls = 3))
        val checkpoint = GitHubTestChecklist.checkpoint("test all tools", emptyMap(), listOf(branches), remainingToolCalls = 2)
        assertEquals(JsonPrimitive(true), (checkpoint["stage_budget"] as JsonObject)["acquisition_allowed"])
        assertEquals(JsonPrimitive(0), (checkpoint["stage_budget"] as JsonObject)["verification_reserve"])
        assertTrue((checkpoint["resume_plan"] as JsonObject).containsKey("pending_capabilities"))
        val historical = mapOf("call" to json("""{"tool_budget":{"used":98,"limit":100,"configured":102,"final_response_reserved":2}}"""))
        assertEquals(2, GitHubChecklistBudget.remaining(historical))
        assertEquals(0, GitHubChecklistBudget.remaining(historical, current = 0))
    }

    @Test fun proofReservationScalesWithUnverifiedCriteriaInsideTheAcceptedCeiling() {
        for (count in listOf(33, 64, 169)) {
            assertEquals(8, GitHubChecklistBudget.ordinaryVerificationReserve(32, count))
        }
        val accepted = buildJsonObject { put("acceptance_criteria", kotlinx.serialization.json.JsonArray((1..169).map { JsonPrimitive("criterion-$it") })) }
        assertEquals(169, GitHubChecklistBudget.pendingCriteria(accepted, null))
        assertEquals(8, GitHubChecklistBudget.ordinaryVerificationReserve(32, GitHubChecklistBudget.pendingCriteria(accepted, null)))
        assertEquals(1, GitHubChecklistBudget.pendingCriteria(accepted, json("""{"remaining_requirements":[{"id":"last","state":"NOT_TESTED"}]}""")))
        assertEquals(0, GitHubChecklistBudget.ordinaryVerificationReserve(2, 169))
        assertEquals(2, GitHubChecklistBudget.ordinaryVerificationReserve(8, 169))
        val contract = json("""{"tool_call_limit":32,"acceptance_criteria":["Inspect source files","Run validation tests","Report validation results"]}""")
        val observed = mapOf("staged" to json("""{"tool":"github_write","trusted":true,"success":true,"arguments":{},"result":{"status":"STAGED","stage_id":"proof-reserve","committed":false}}"""))
        val budget = GitHubChecklistBudget.checkpoint(observed, current = 1, acceptedContract = contract)
        assertEquals(JsonPrimitive(32), budget["effective_call_limit"])
        assertEquals(JsonPrimitive(31), budget["used_calls"])
        assertEquals(JsonPrimitive(1), budget["verification_reserve"])
        assertEquals(JsonPrimitive(false), budget["acquisition_allowed"])
        assertEquals(JsonPrimitive(true), budget["verification_acquisition_allowed"])
        assertEquals(JsonPrimitive(false), GitHubChecklistBudget.afterDeadline(budget)["verification_acquisition_allowed"])
        assertEquals(JsonPrimitive(false), GitHubChecklistBudget.checkpoint(emptyMap(), current = 0, acceptedContract = contract)["verification_acquisition_allowed"])
        assertEquals(JsonPrimitive(false), GitHubChecklistBudget.checkpoint(emptyMap(), acceptedContract = contract)["verification_acquisition_allowed"])
    }

    @Test fun acceptedBudgetSurvivesAbsentTransportCountersAndReachesTheFinalReport() {
        val contract = json("""{"tool_call_limit":256,"tool_call_limit_source":"AUTHORIZED_RUN_CONTRACT"}""")
        val checkpoint = GitHubTestChecklist.checkpoint("test all tools", emptyMap(), listOf(branches), remainingToolCalls = 203, acceptedContract = contract)
        val budget = checkpoint["stage_budget"] as JsonObject
        assertEquals(JsonPrimitive(256), budget["effective_call_limit"])
        assertEquals(JsonPrimitive("AUTHORIZED_RUN_CONTRACT"), budget["limit_source"])
        assertEquals(JsonPrimitive(53), budget["used_calls"])
        assertEquals(JsonPrimitive(203), budget["remaining_calls"])
        assertEquals(budget, (checkpoint["preparation"] as JsonObject)["budget"])
        val (report, verdict) = GitHubEvidencePolicy.testing(emptyMap(), 1_000, 0, "test all tools", listOf(branches), 203, acceptedContract = contract)
        assertTrue(report, report.contains("Effective tool-call limit: 256 (AUTHORIZED_RUN_CONTRACT)"))
        assertEquals(budget, ((verdict["test_checklist"] as JsonObject)["stage_budget"]))
        assertEquals(JsonPrimitive(false), verdict["completion_verified"])
    }

    @Test fun restoredBudgetCannotRaiseAnAcceptedCeilingOrInventSpentCalls() {
        val contract = json("""{"tool_call_limit":256}""")
        val larger = mapOf("old" to json("""{"tool_budget":{"limit":512,"used":5}}"""))
        val checkpoint = GitHubChecklistBudget.checkpoint(larger, current = 203, acceptedContract = contract)
        assertEquals(JsonPrimitive(256), checkpoint["effective_call_limit"])
        assertEquals(JsonPrimitive("AUTHORIZED_RUN_CONTRACT"), checkpoint["limit_source"])
        val tighter = mapOf("current" to json("""{"tool_budget":{"limit":100,"used":98}}"""))
        assertEquals(JsonPrimitive(100), GitHubChecklistBudget.checkpoint(tighter, acceptedContract = contract)["effective_call_limit"])
        val withoutCounter = GitHubChecklistBudget.checkpoint(emptyMap(), acceptedContract = contract)
        assertEquals(JsonPrimitive(256), withoutCounter["effective_call_limit"])
        assertFalse(withoutCounter.containsKey("remaining_calls"))
        assertFalse(withoutCounter.containsKey("used_calls"))
        assertEquals(JsonPrimitive("NOT_RECORDED"), GitHubChecklistBudget.checkpoint(emptyMap())["limit_source"])
    }

    @Test fun resumedAllowanceRebasesConsumedCallsBeforeReservingProof() {
        val contract = json("""{"tool_call_limit":32}""")
        val receipts = mapOf("first" to json("""{"tool_budget":{"limit":64,"used":40}}"""))
        val consumed = GitHubChecklistBudget.checkpoint(receipts, acceptedContract = contract)
        assertEquals(JsonPrimitive(0), consumed["remaining_calls"])
        assertEquals(JsonPrimitive(false), consumed["verification_acquisition_allowed"])
        val smaller = GitHubChecklistBudget.checkpoint(mapOf("second" to json("""{"tool_budget":{"limit":64,"used":11}}""")), acceptedContract = contract)
        assertEquals(JsonPrimitive(21), smaller["remaining_calls"])
        val unknown = GitHubChecklistBudget.checkpoint(emptyMap(), current = 64, acceptedContract = contract)
        assertFalse(unknown.containsKey("used_calls"))
        assertFalse(unknown.containsKey("remaining_calls"))
        assertEquals(JsonPrimitive(false), unknown["acquisition_allowed"])
        assertEquals(JsonPrimitive(false), GitHubStatusRequest.budget(unknown)["acquisition_allowed"])
        assertEquals(JsonPrimitive(false), GitHubStatusRequest.budget(GitHubChecklistBudget.afterDeadline(smaller))["acquisition_allowed"])
    }

    @Test fun progressAfterRestartUsesTheOriginalAcceptedBudget() = runBlocking {
        val saved = mutableMapOf<String, JsonObject>()
        fun open() = GitHubEvidenceBook(
            "task",
            "owner/repository",
            "main",
            setOf(branches.name),
            now = { 1_000 },
            load = { saved[it] },
            save = { key, value -> saved[key] = value },
            runtimeIdentity = { json("{}") }
        )
        val task = "Test all tools"
        open().retainTaskContract(task, 7, listOf(branches), 256)
        val restored = open()
        restored.restore()
        restored.retainTaskContract(task, 7, listOf(branches), 512)
        restored.retainProgress(task, listOf(branches), remainingToolCalls = 203)
        val progress = requireNotNull(saved["verification_current_" + GitHubEvidenceBook.digest("task").take(24)])
        val budget = (progress["test_checklist"] as JsonObject)["stage_budget"] as JsonObject
        assertEquals(JsonPrimitive(256), budget["effective_call_limit"])
        assertEquals(JsonPrimitive("AUTHORIZED_RUN_CONTRACT"), budget["limit_source"])
        assertEquals(JsonPrimitive(53), budget["used_calls"])
        assertEquals(JsonPrimitive(false), progress["completion_verified"])
    }

    @Test fun unrequestedCiMutationsAreConditionalWithoutAWorkflowRunOrJob() {
        val ci = tool("github_ci", "\"runs\",\"dispatch\",\"rerun\",\"cancel\"")
        val request = "Test GitHub integration coverage"
        val mode = requireNotNull(GitHubIntegrationTestMode.newlyAccepted(request))
        assertEquals(GitHubIntegrationTestMode.READ_ONLY, mode)
        val rows = GitHubTestChecklist.rows(emptyMap(), listOf(ci), "$request\n\n${mode.marker}").filterIsInstance<JsonObject>()
        for (action in listOf("dispatch", "rerun", "cancel")) {
            val row = rows.single { it["id"] == JsonPrimitive("github_ci:$action") }
            assertEquals(JsonPrimitive("NOT_REQUESTED"), row["status"])
            assertEquals(JsonPrimitive(false), row["required"])
            assertEquals(JsonPrimitive("EXCLUDED_BY_READ_ONLY_MODE"), row["exclusion_reason"])
            assertEquals(JsonPrimitive("CONDITIONAL_RESOURCE_NOT_PRESENT"), row["applicability"])
            assertEquals(JsonPrimitive("OUT_OF_SCOPE"), row["blocker_code"])
        }
        val fixtureRows = GitHubTestChecklist.rows(emptyMap(), listOf(ci), "$request\n\n${GitHubIntegrationTestMode.FIXTURE.marker}").filterIsInstance<JsonObject>()
        for (action in listOf("dispatch", "cancel")) {
            val row = fixtureRows.single { it["id"] == JsonPrimitive("github_ci:$action") }
            assertEquals(JsonPrimitive("CONDITIONAL"), row["status"])
            assertEquals(JsonPrimitive(true), row["required"])
            assertEquals(JsonPrimitive("FIXTURE_APPROVAL_STATE_UNKNOWN"), row["blocker_code"])
        }
        val rerun = fixtureRows.single { it["id"] == JsonPrimitive("github_ci:rerun") }
        assertEquals(JsonPrimitive("EXCLUDED_NO_SUPPORTED_FIXTURE_LIFECYCLE"), rerun["exclusion_reason"])
        assertEquals(JsonPrimitive(false), rerun["required"])
    }

    @Test fun existingOwnedFixtureCleanupRunsBeforeOptionalAcquisition() {
        val sha = "a".repeat(40)
        val fixture = "codex-self-test/" + GitHubEvidenceBook.digest("tasksource").take(20)
        val source = selectedSource()
        val creation = json("""{"trusted":true,"success":true,"tool":"github_commit","arguments":{"action":"branch","branch":"$fixture"},"result":{"created":true,"receipt_verified":true,"head_sha":"$sha"}}""")
        val tools = listOf(tool("github_context", "\"status\",\"branches\",\"resolve\",\"branch_dependencies\""), tool("github_commit", "\"branch\",\"delete_branch\""))
        val call = GitHubTestChecklist.nextCall("test all tools", tools, linkedMapOf("source" to source, "created" to creation), remainingToolCalls = 2)
        assertEquals(json("""{"action":"resolve","ref":"main","refresh":true}"""), call?.arguments)
        // Do not create a new fixture without its cleanup authorization.
        val createOnly = listOf(tools.first(), tool("github_commit", "\"branch\""))
        assertEquals(null, GitHubSelfTestFixtures.next("test all tools", createOnly, mapOf("source" to source)))
        assertEquals(null, GitHubSelfTestFixtures.next("test all tools", tools, mapOf("source" to source), allowCreate = false))
    }

    @Test fun cachedCapabilityHasOneAuthorizedLiveRefreshAndCannotLoopOnResume() {
        val cached = json("""{"receipt_id":"cached","trusted":true,"success":true,"dispatched":false,"evidence_origin":"CACHED","tool":"github_context","arguments":{"action":"branches"},"result":{}}""")
        val records = linkedMapOf("selected" to selectedSource(), "cached" to cached)
        val row = GitHubTestChecklist.rows(records, listOf(branches)).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_context:branches") }
        assertEquals(JsonPrimitive("CACHED"), row["status"])
        assertEquals(JsonPrimitive(false), row["live_verified"])
        assertFalse(GitHubTestChecklist.apiComplete("test all tools", records, listOf(branches)))
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(branches), records, remainingToolCalls = 0))
        val next = requireNotNull(GitHubTestChecklist.nextCall("test all tools", listOf(branches), records, remainingToolCalls = 2))
        assertEquals(json("""{"action":"branches","verify_live":true}"""), next.arguments)
        records["retry"] = JsonObject(cached + ("arguments" to next.arguments))
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(branches), records.toMap()))
        records["retry"] = JsonObject(records.getValue("retry") + ("evidence_origin" to JsonPrimitive("LIVE")))
        assertEquals(JsonPrimitive("PASSED"), GitHubTestChecklist.rows(records, listOf(branches)).filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("github_context:branches") }["status"])
    }

    @Test fun automaticInventoryUsesOneLiveAttemptAndDoesNotScheduleARedundantRefresh() {
        val selected = selectedSource()
        val call = requireNotNull(GitHubTestChecklist.nextCall("test all tools", listOf(branches), mapOf("selected" to selected)))
        assertEquals(JsonPrimitive(true), call.arguments["verify_live"])
        val receipt = json("""{"trusted":true,"success":true,"tool":"github_context","dispatched":true,"evidence_origin":"LIVE","arguments":${call.arguments},"result":{"has_more":false}}""")
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(branches), mapOf("selected" to selected, "live" to receipt)))
    }

    @Test fun oneLiveDefinitionPageQualifiesTransportOnlyForTheSamePinnedTreeAndAuthority() {
        val sha = "a".repeat(40)
        val ci = tool("github_ci", "\"definitions\"")
        val cached = json("""{"binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"github_ci","evidence_origin":"CACHED","arguments":{"action":"definitions","commit_sha":"$sha","index_cursor":4},"result":{}}""")
        val live = JsonObject(cached + mapOf("evidence_origin" to JsonPrimitive("LIVE"), "arguments" to json("""{"action":"definitions","commit_sha":"$sha","index_cursor":8,"verify_live":true}""")))
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(ci), linkedMapOf("selected" to selectedSource(), "cached" to cached, "live" to live)))
        val changedTask = linkedMapOf("selected" to selectedSource(), "cached" to cached, "other" to JsonObject(live + ("binding" to JsonPrimitive("other-task"))))
        assertTrue(GitHubIntegrationRunContext.invalidated(changedTask))
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", listOf(ci), changedTask))
        val mismatches = listOf(
            JsonObject(live + ("repository" to JsonPrimitive("o/other"))),
            JsonObject(live + (GitHubPolicyReadRecovery.AUTHORITY to JsonPrimitive("b".repeat(64)))),
            JsonObject(live + ("arguments" to json("""{"action":"definitions","commit_sha":"${"b".repeat(40)}","index_cursor":8,"verify_live":true}""")))
        )
        mismatches.forEach { other ->
            val refresh = requireNotNull(GitHubTestChecklist.nextCall("test all tools", listOf(ci), linkedMapOf("selected" to selectedSource(), "cached" to cached, "other" to other)))
            assertEquals(JsonPrimitive(sha), refresh.arguments["commit_sha"])
            assertEquals(JsonPrimitive(4), refresh.arguments["index_cursor"])
            assertEquals(JsonPrimitive(true), refresh.arguments["verify_live"])
        }
    }

    @Test fun approvedFixtureStartsBeforeOptionalReadsButNeverWithoutCleanupReserve() {
        val source = selectedSource(fixtureRepository = true)
        val tools = listOf(tool("github_context", "\"status\",\"resolve\",\"branch_dependencies\""), tool("github_commit", "\"branch\",\"delete_branch\""))
        val ready = json("""{"state":"READY"}""")
        val minimum = GitHubSelfTestFixtures.minimumCalls(tools)
        assertEquals(GitHubChecklistBudget.FIXTURE_CALLS, minimum)
        for (remaining in minimum..6) {
            val admitted = requireNotNull(GitHubTestChecklist.nextCall("test all tools", tools, mapOf("source" to source), remainingToolCalls = remaining, fixturePreflight = ready))
            assertEquals("github_commit", admitted.name)
            assertEquals(JsonPrimitive("branch"), admitted.arguments["action"])
            assertEquals(JsonPrimitive(false), admitted.arguments["select_created_branch"])
        }
        for (remaining in 1 until minimum) {
            val optional = GitHubTestChecklist.nextCall("test all tools", tools, mapOf("source" to source), remainingToolCalls = remaining, fixturePreflight = ready)
            assertEquals("github_context", optional?.name)
            assertEquals(JsonPrimitive("resolve"), optional?.arguments?.get("action"))
        }
        val staged = json("""{"binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"github_write","arguments":{},"result":{"status":"STAGED","stage_id":"proof-reserve","committed":false}}""")
        val observed = linkedMapOf("source" to source, "staged" to staged)
        val contract = json("""{"tool_call_limit":32,"acceptance_criteria":["Run validation tests"]}""")
        val budget = GitHubChecklistBudget.checkpoint(observed, current = 6, acceptedContract = contract)
        assertEquals(JsonPrimitive(GitHubChecklistBudget.VERIFICATION_RESERVE), budget["verification_reserve"])
        val reserve = (budget.getValue("verification_reserve") as JsonPrimitive).content.toInt()
        assertEquals(JsonPrimitive("branch"), GitHubTestChecklist.nextCall("test all tools", tools, observed, remainingToolCalls = minimum + reserve, fixturePreflight = ready, verificationReserve = reserve)?.arguments?.get("action"))
        assertEquals(JsonPrimitive("resolve"), GitHubTestChecklist.nextCall("test all tools", tools, observed, remainingToolCalls = minimum + reserve - 1, fixturePreflight = ready, verificationReserve = reserve)?.arguments?.get("action"))
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", tools, observed, remainingToolCalls = reserve, fixturePreflight = ready, verificationReserve = reserve))
        val manual = GitHubTestChecklist.nextCall("test all tools", tools, mapOf("source" to source), remainingToolCalls = 64, fixturePreflight = json("""{"state":"CONDITIONAL"}"""))
        assertEquals("github_context", manual?.name)
        assertEquals(null, GitHubTestChecklist.nextCall("test all tools", tools, mapOf("source" to source), remainingToolCalls = 0, fixturePreflight = ready))
        val withoutIsolation = GitHubTestChecklist.nextCall("test all tools", tools, mapOf("source" to selectedSource()), remainingToolCalls = 6, fixturePreflight = ready)
        assertEquals("github_context", withoutIsolation?.name)
        assertEquals(JsonPrimitive("resolve"), withoutIsolation?.arguments?.get("action"))
    }

    @Test fun cachedReadAcceptanceExplicitlyStatesItsResponseScope() {
        val tool = tool("github_context", "\"index\"")
        val cached = json("""{"receipt_id":"cached","trusted":true,"success":true,"dispatched":false,"evidence_origin":"CACHED","tool":"github_context","arguments":{"action":"index"},"result":{}}""")
        val row = GitHubTestChecklist.rows(mapOf("cached" to cached), listOf(tool), "test all tools").single() as JsonObject
        assertEquals(JsonPrimitive("PASS"), row["acceptance_state"])
        assertEquals(JsonPrimitive("RETAINED_RESPONSE"), row["acceptance_basis"])
        assertEquals(JsonPrimitive(false), row["live_verified"])
        assertEquals(JsonPrimitive(false), row["requires_live_transport"])
        val ledger = GitHubAcceptanceLedger.snapshot(capabilities = kotlinx.serialization.json.JsonArray(listOf(row)))
        val retained = (ledger["capabilities"] as kotlinx.serialization.json.JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive("RETAINED_RESPONSE"), retained["acceptance_basis"])
    }

    @Test fun mixedNonLiveSuccessesCannotQualifyARemoteCapability() {
        for (otherOrigin in listOf("MOCKED", "LOCAL", "NOT_TESTED")) {
            val cached = json("""{"trusted":true,"success":true,"evidence_origin":"CACHED","tool":"github_context","arguments":{"action":"branches"},"result":{}}""")
            val other = JsonObject(cached + ("evidence_origin" to JsonPrimitive(otherOrigin)))
            val records = mapOf("cached" to cached, "other" to other)
            val row = GitHubTestChecklist.rows(records, listOf(branches)).single() as JsonObject
            assertEquals(JsonPrimitive("CACHED"), row["status"])
            assertFalse(GitHubTestChecklist.apiComplete("test all tools", records, listOf(branches)))
        }
    }

    @Test fun explicitTransportProvenanceTakesPriorityOverLegacyDispatchedFlag() {
        assertEquals("LOCAL", GitHubEvidenceOrigin.classify(true, false, json("""{"phase":"LOCAL_OR_REPLAYED","read_requests":0,"mutation_requests":0}""")))
        assertEquals("CACHED", GitHubEvidenceOrigin.classify(true, false, json("""{"phase":"LOCAL_OR_REPLAYED","cached_read_observations":1}""")))
        assertEquals("CACHED", GitHubEvidenceOrigin.classify(true, true, json("""{"read_requests":1}""")))
        assertEquals("LIVE", GitHubEvidenceOrigin.classify(false, false, json("""{"read_requests":1}""")))
        assertEquals("NOT_TESTED", GitHubEvidenceOrigin.classify(false, false, null))
    }
}
