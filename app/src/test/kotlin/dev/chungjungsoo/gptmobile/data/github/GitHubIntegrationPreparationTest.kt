package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationPreparationTest {
    private val task = "Test all authorized GitHub integration tools and verify cleanup."
    private val sha = "a".repeat(40)
    private val fixture = "codex-self-test/" + GitHubEvidenceBook.digest("tasksource").take(20)

    @Test fun fullAuthorizedPlanDiscoversReadyHiddenReadAndReportsItsExactAdmissionIfExposureFails() {
        val native = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition("github_context")
        val repository = native.copy(inputSchema = JsonObject(native.inputSchema + ("properties" to JsonObject(native.inputSchema.getValue("properties").jsonObject + ("action" to json("""{"const":"repository"}"""))))))
        val discovery = AgentToolDefinition("discover_available_tools", "Discover", json("""{"type":"object","properties":{"names":{"type":"array","items":{"type":"string"}}},"additionalProperties":false}"""))
        val authorized = listOf(repository, discovery)
        val receipts = linkedMapOf(
            "source" to source(),
            "catalog-failed" to json("""{"trusted":true,"success":false,"tool":"discover_available_tools","arguments":{},"error_code":"CATALOG_CONTRACT_CHANGED"}"""),
            "earlier-read" to json("""{"trusted":true,"success":true,"tool":"github_context","arguments":{"action":"resolve"},"result":{}}""")
        )
        val request = "Test all GitHub tools read-only."
        val plan = GitHubTestChecklist.schedule(request, authorized, listOf(discovery), receipts, 220)
        assertEquals(discovery.name, plan.next?.name)
        assertEquals(json("""{"names":["github_context"]}"""), plan.next?.arguments)
        val ready = GitHubTestChecklist.checkpoint(request, receipts, authorized, 220, executionPlan = plan.snapshot)
        assertEquals(JsonPrimitive("ADMISSIBLE_WORK_REMAINING"), GitHubIntegrationReport.stopReason(request, receipts, authorized, 220, ready)["code"])
        receipts["discovered"] = json("""{"receipt_id":"discovered","trusted":true,"success":true,"tool":"discover_available_tools","arguments":{"names":["github_context"]},"result":{}}""")
        val blocked = GitHubTestChecklist.schedule(request, authorized, listOf(discovery), receipts, 219)
        assertNull(blocked.next)
        val (text, report) = GitHubEvidencePolicy.testing(receipts, 1000, 0, request, authorized, 219, executionPlan = blocked.snapshot)
        val checklist = report.getValue("test_checklist").jsonObject
        assertEquals(blocked.snapshot, checklist["execution_plan"])
        assertEquals(JsonPrimitive("CANDIDATE_ADMISSION_BLOCKED"), GitHubIntegrationReport.stopReason(request, receipts, authorized, 219, checklist)["code"])
        assertTrue(text.contains("TOOL_NOT_ADVERTISED_AFTER_DISCOVERY"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        assertEquals(JsonPrimitive(false), checklist.getValue("authorized_catalog").jsonObject["complete"])
        val stale = GitHubTestChecklist.checkpoint(request, receipts, authorized, 219, executionPlan = plan.snapshot)
        assertNull(stale["execution_plan"])
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun tool(name: String, vararg actions: String) = AgentToolDefinition(
        name,
        name,
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("action", buildJsonObject { put("enum", JsonArray(actions.map(::JsonPrimitive))) }) })
        }
    )
    private val tools = listOf(tool("github_context", "status", "resolve", "branch_dependencies"), tool("github_commit", "branch", "delete_branch"), tool("github_issue", "list", "create"))
    private fun receipt(id: String, name: String, args: String, result: String) = buildJsonObject {
        put("receipt_id", id)
        put("call_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("trusted", true)
        put("success", true)
        put("dispatched", true)
        put("evidence_origin", "LIVE")
        put("tool", name)
        put("arguments", json(args))
        put("result", json(result))
    }
    private fun source() = receipt("source", "github_context", """{"action":"status"}""", """{"branch":"main","commit_sha":"$sha","repository":{"full_name":"owner/repo","default_branch":"main","private":true,"topics":["gpt-mobile-integration-fixtures"]}}""")
    private fun active() = linkedMapOf(
        "source" to source(),
        "creation" to receipt(
            "creation",
            "github_commit",
            """{"action":"branch","branch":"$fixture","from_branch":"main","expected_head_sha":"$sha"}""",
            """{"branch":"$fixture","created":true,"receipt_verified":true,"head_sha":"$sha"}"""
        )
    )

    @Test fun acceptedCeilingAndLiveCounterSurviveCheckpointResumeAndFinalReport() = runBlocking {
        val stored = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("budget-task", "owner/repo", "main", emptySet(), load = { stored[it] }, save = { id, value -> stored[id] = value })
        book.retainTaskContract(task, 7, tools, 256)
        book.retainProgress(task, tools, remainingToolCalls = 203)
        val key = "verification_current_" + GitHubEvidenceBook.digest("budget-task").take(24)
        val checkpoint = stored.getValue(key).getValue("test_checklist").jsonObject
        val budget = checkpoint.getValue("stage_budget").jsonObject
        assertEquals(JsonPrimitive(256), budget["effective_call_limit"])
        assertEquals(JsonPrimitive(53), budget["used_calls"])
        assertEquals(JsonPrimitive(203), budget["remaining_calls"])
        assertEquals(JsonPrimitive("AUTHORIZED_RUN_CONTRACT"), budget["limit_source"])
        assertEquals(JsonPrimitive("LIVE_EXECUTION_LEDGER"), budget["remaining_source"])
        assertEquals(budget, checkpoint.getValue("preparation").jsonObject["budget"])

        val serialized = stored.mapValues { json(it.value.toString()) }
        val resumed = GitHubEvidenceBook("budget-task", "owner/repo", "main", emptySet(), load = { serialized[it] })
        resumed.retainTaskContract(task, 7, tools, 512)
        val resumedBudget = resumed.stageBudget(emptyMap(), null, GitHubSelfTestFixtures.minimumCalls(tools))
        assertEquals(JsonPrimitive(256), resumedBudget["effective_call_limit"])
        assertEquals(JsonPrimitive(53), resumedBudget["used_calls"])
        assertEquals(JsonPrimitive(203), resumedBudget["remaining_calls"])
        assertEquals(JsonPrimitive("RETAINED_EXECUTION_CHECKPOINT"), resumedBudget["remaining_source"])
        val (text, report) = GitHubEvidencePolicy.testing(emptyMap(), 1000, 0, task, tools, stageBudget = resumedBudget)
        assertEquals(resumedBudget, report.getValue("test_checklist").jsonObject["stage_budget"])
        assertTrue(text.contains("Effective tool-call limit: 256 (AUTHORIZED_RUN_CONTRACT). Calls used: 53. Budget remaining: 203"))
        assertEquals(JsonPrimitive(false), report["completion_verified"])
    }

    @Test fun executableReserveAndTaskIdentityStayAttachedToTheirCounter() = runBlocking {
        var contract: JsonObject? = null
        val book = GitHubEvidenceBook("budget-task", "owner/repo", "main", emptySet(), save = { id, value -> if (id == "task_contract") contract = value })
        book.retainTaskContract(task, 7, tools, 256, executionCallLimit = 254)
        val budget = GitHubChecklistBudget.checkpoint(emptyMap(), 201, acceptedContract = contract)
        assertEquals(JsonPrimitive(256), budget["configured_call_limit"])
        assertEquals(JsonPrimitive(254), budget["effective_call_limit"])
        assertEquals(JsonPrimitive(53), budget["used_calls"])
        val other = JsonObject(requireNotNull(contract) + ("source_message_id" to JsonPrimitive(8)))
        val unrelated = GitHubChecklistBudget.checkpoint(emptyMap(), acceptedContract = other, retainedBudget = budget)
        assertNull(unrelated["remaining_calls"])
        assertNull(unrelated["used_calls"])
    }

    @Test fun exhaustedRetainedCounterAlsoControlsTheResumedStopReason() = runBlocking {
        val stored = linkedMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("exhausted-task", "owner/repo", "main", emptySet(), load = { stored[it] }, save = { id, value -> stored[id] = value })
        book.retainTaskContract(task, 7, tools, 256)
        book.retainProgress(task, tools, remainingToolCalls = 0)
        val serialized = stored.mapValues { json(it.value.toString()) }
        val resumed = GitHubEvidenceBook("exhausted-task", "owner/repo", "main", emptySet(), load = { serialized[it] })
        val budget = resumed.stageBudget(emptyMap(), null, GitHubSelfTestFixtures.minimumCalls(tools))
        val (text, report) = GitHubEvidencePolicy.testing(emptyMap(), 1000, 0, task, tools, stageBudget = budget)
        assertEquals(JsonPrimitive(0), budget["remaining_calls"])
        assertTrue(text.contains("**TOOL_BUDGET_EXHAUSTED**"))
        assertTrue(text.contains("Calls used: 256. Budget remaining: 0"))
        val preparation = report.getValue("test_checklist").jsonObject.getValue("preparation").jsonObject
        assertEquals(JsonPrimitive(false), preparation.getValue("budget").jsonObject["acquisition_allowed"])
        assertEquals(JsonPrimitive(0), preparation["ready_read_count"])
        assertEquals(JsonPrimitive(false), report["completion_verified"])
        val (partialText, partialReport) = GitHubEvidencePolicy.partial(emptyMap(), 1000, 0, task, "GITHUB_EXTRACTION_TIMEOUT", tools, stageBudget = budget)
        assertTrue(partialText.contains("**TOOL_BUDGET_EXHAUSTED**"))
        assertEquals(budget, partialReport.getValue("test_checklist").jsonObject["stage_budget"])
        assertEquals(JsonPrimitive(0), partialReport.getValue("test_checklist").jsonObject.getValue("preparation").jsonObject["ready_read_count"])
        assertEquals(JsonPrimitive(false), partialReport["completion_verified"])
    }

    @Test fun expiredWindowDefersPlannedReadsAndFixtureWorkUntilRenewal() {
        val receipts = mapOf("source" to source())
        val open = GitHubChecklistBudget.checkpoint(receipts, 100)
        val approval = json("""{"state":"READY"}""")
        fun prepare(budget: JsonObject) = GitHubIntegrationPreparation.snapshot(task, receipts, tools, JsonArray(emptyList()), 100, approval, stageBudget = budget)
        val expired = prepare(JsonObject(open + ("stop_reason" to JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED"))))
        assertEquals(JsonPrimitive("TIME_WINDOW_EXPIRED"), expired["status"])
        assertEquals(JsonArray(emptyList()), expired["ready_reads"])
        assertEquals(JsonPrimitive(0), expired["ready_read_count"])
        assertEquals(JsonPrimitive(false), expired["owned_fixture_creation_admissible"])
        assertNull(expired["next_owned_fixture_call"])
        assertNull(expired["fixture_approval_proposal"])
        assertEquals(JsonPrimitive(100), expired.getValue("budget").jsonObject["remaining_calls"])
        fun evidence(plan: JsonObject) = GitHubAcceptanceRecoveryEvidence.fields(buildJsonObject { put("test_checklist", buildJsonObject { put("preparation", plan) }) })
        val projection = evidence(expired)
        assertEquals(JsonPrimitive(false), projection["acceptance_acquisition_allowed"])
        assertEquals(JsonPrimitive(0), projection["acceptance_ready_read_count"])
        assertNull(projection["acceptance_preparation_state"])
        assertEquals(JsonPrimitive("WINDOW_EXPIRED"), projection["task_deadline_observation"])
        val unknown = GitHubChecklistBudget.checkpoint(receipts)
        val unknownExpired = prepare(GitHubChecklistBudget.afterDeadline(unknown))
        assertEquals(JsonPrimitive(false), evidence(unknownExpired)["acceptance_acquisition_allowed"])
        assertTrue(prepare(open).getValue("ready_reads").jsonArray.isNotEmpty())
    }

    @Test fun manualApprovalAndUnsupportedResourceLifecyclesExposeExactPrerequisitesWithoutMutations() {
        val preflight = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.ASK, "task", "owner/repo", "main", JsonObject(emptyMap()))
        val available = tools + tool("github_pr", "merge")
        val checkpoint = GitHubTestChecklist.checkpoint(task, mapOf("source" to source()), available, 64, preflight)
        val preparation = checkpoint.getValue("preparation").jsonObject
        assertEquals(JsonPrimitive(false), preparation["automatic_permission_changes"])
        assertEquals(JsonPrimitive(false), preparation["owned_fixture_creation_admissible"])
        assertNull(preparation["next_owned_fixture_call"])
        val proposal = preparation.getValue("fixture_approval_proposal").jsonObject.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive("branch"), proposal["action"])
        assertEquals(JsonPrimitive(fixture), proposal["branch"])
        assertEquals(JsonPrimitive(sha), proposal["expected_head_sha"])
        val reserved = GitHubTestChecklist.checkpoint(task, mapOf("source" to source()), available, 1, preflight)
        assertNull(reserved.getValue("preparation").jsonObject["fixture_approval_proposal"])
        val blockers = preparation.getValue("blockers").jsonArray.map { it.jsonObject }
        val approval = blockers.single { it["code"] == JsonPrimitive("FIXTURE_APPROVAL_MODE_REQUIRED") }
        assertTrue(approval.getValue("capability_ids").jsonArray.contains(JsonPrimitive("github_commit:branch")))
        assertTrue(approval.getValue("required_inputs").toString().contains("Chat decisions > Fixture-only auto-approval"))
        assertTrue(approval.getValue("required_inputs").toString().contains("retained task approval preflight"))
        val owned = blockers.single { it["code"] == JsonPrimitive("OWNED_FIXTURE_REQUIRED") }
        assertEquals(JsonArray(listOf(JsonPrimitive("github_pr:merge"))), owned["capability_ids"])
        assertTrue(owned.getValue("required_inputs").jsonArray.any { it.toString().contains("cleanup") })
        assertTrue(owned.getValue("supported_preparation_ids").jsonArray.isEmpty())
    }

    @Test fun unindexedGraphKeepsItsExactPrerequisiteSeparateFromMissingRepositorySelection() {
        val available = listOf(tool("github_context", "status"), tool("repository_graph", "status", "index", "query", "node"))
        val graph = receipt("graph", "repository_graph", """{"action":"status"}""", """{"status":"NOT_INDEXED","repository":"owner/repo","commit_sha":"$sha","next_action":"index"}""")
        val records = mapOf("source" to source(), "graph" to graph)
        val checkpoint = GitHubTestChecklist.checkpoint(task, records, available, 173)
        val blocked = checkpoint.getValue("capabilities").jsonArray.map { it.jsonObject }.filter { it["blocker_code"] == JsonPrimitive("GRAPH_INDEX_REQUIRED") }
        assertEquals(2, blocked.size)
        assertTrue(blocked.all { it["repository_graph_observation"] == JsonPrimitive("NOT_INDEXED") })
        assertTrue(blocked.all { it.getValue("required_inputs").jsonArray.any { field -> field.toString().contains("index", ignoreCase = true) } })
        assertTrue(blocked.all { it.getValue("next_action").toString().contains("NOT_INDEXED") })
        val stop = GitHubIntegrationReport.stopReason(task, records, available, 173, checkpoint)
        assertTrue(stop.getValue("detail").toString().contains("2 require a graph index"))
        assertEquals(JsonPrimitive(2), stop["graph_input_blocked_count"])
        assertEquals(json("""{"action":"index"}"""), GitHubTestChecklist.nextCall(task, available, records, 173)?.arguments)
        val index = checkpoint.getValue("capabilities").jsonArray.map { it.jsonObject }.single { it["id"] == JsonPrimitive("repository_graph:index") }
        assertEquals(JsonPrimitive("EXECUTION_NOT_EXERCISED"), index["blocker_code"])
        assertEquals(JsonPrimitive("UNTESTED"), index["status"])
        assertEquals(2, records.size)
        for (changed in listOf(
            JsonObject(graph + ("binding" to JsonPrimitive("another-task"))),
            json(graph.toString().replace(sha, "b".repeat(40))),
            JsonObject(graph + ("repository_role" to JsonPrimitive("READ_SOURCE")))
        )) {
            val rows = GitHubTestChecklist.rows(records + ("graph" to changed), available, task).map { it.jsonObject }
            assertFalse(rows.any { it["repository_graph_observation"] == JsonPrimitive("NOT_INDEXED") })
        }
    }

    @Test fun existingFixtureReservesCleanupBeforeOptionalReadsAndSurvivesCheckpointSerialization() {
        val receipts = active()
        val verification = GitHubChecklistBudget.VERIFICATION_RESERVE
        val contract = json("""{"tool_call_limit":64,"acceptance_contract":{"criteria":[{"id":"ci","evidence_producer":"VALIDATION_JOBS"}]}}""")
        assertEquals(4, GitHubChecklistBudget.cleanupReserve(receipts))
        assertFalse(GitHubChecklistBudget.acquisitionAllowed(receipts, 6, verification))
        assertTrue(GitHubChecklistBudget.acquisitionAllowed(receipts, 7, verification))
        val next = requireNotNull(GitHubTestChecklist.nextCall(task, tools, receipts, 6, verificationReserve = verification))
        assertEquals("github_context", next.name)
        assertEquals(JsonPrimitive("resolve"), next.arguments["action"])
        val stored = GitHubTestChecklist.checkpoint(task, receipts, tools, 6, acceptedContract = contract).toString()
        val restored = json(stored)
        assertEquals(JsonPrimitive(4), restored.getValue("stage_budget").jsonObject["cleanup_reserve"])
        assertEquals(JsonPrimitive(verification), restored.getValue("stage_budget").jsonObject["verification_reserve"])
        assertEquals(JsonPrimitive(false), restored.getValue("stage_budget").jsonObject["acquisition_allowed"])
        assertEquals(JsonPrimitive("CLEANUP_RESERVE_ACTIVE"), restored.getValue("preparation").jsonObject["status"])
        assertEquals(JsonPrimitive("github_context"), restored.getValue("preparation").jsonObject.getValue("next_owned_fixture_call").jsonObject["tool"])
        assertEquals(2, receipts.size)
    }

    @Test fun cachedLiveVerificationCannotSpendAnActiveFixturesCleanupReserve() {
        val branches = AgentToolDefinition(
            "github_context",
            "Read branches",
            json("""{"type":"object","properties":{"action":{"enum":["branches"]},"verify_live":{"type":"boolean"}},"required":["action"],"additionalProperties":false}""")
        )
        val receipts = active()
        receipts["cached"] = JsonObject(
            receipt("cached", "github_context", """{"action":"branches"}""", """{"has_more":false}""") + mapOf(
                "dispatched" to JsonPrimitive(false),
                "evidence_origin" to JsonPrimitive("CACHED")
            )
        )
        val retained = receipts.toMap()
        val available = listOf(branches)
        assertEquals(4, GitHubChecklistBudget.cleanupReserve(receipts))
        assertNull(GitHubSelfTestFixtures.next(task, available, receipts, allowCreate = false, cleanupOnly = true))
        assertNull(GitHubTestChecklist.nextCall(task, available, receipts, remainingToolCalls = 4))

        val verification = requireNotNull(GitHubTestChecklist.nextCall(task, available, receipts, remainingToolCalls = 5))
        assertEquals("github_context", verification.name)
        assertEquals(json("""{"action":"branches","verify_live":true}"""), verification.arguments)
        assertEquals(retained, receipts)
        assertEquals(4, GitHubChecklistBudget.cleanupReserve(receipts))
        val checkpoint = GitHubTestChecklist.checkpoint(task, receipts, available, remainingToolCalls = 4)
        assertEquals(JsonPrimitive(4), checkpoint.getValue("stage_budget").jsonObject["cleanup_reserve"])
    }

    @Test fun advertisedPaginationCannotSpendTheOwnedFixtureCleanupReserve() {
        val available = tools + tool("github_ci", "logs")
        val receipts = active()
        val next = json("""{"tool":"github_ci","arguments":{"action":"logs","job_id":7,"start_line":41,"end_line":80}}""")
        receipts["logs"] = receipt("logs", "github_ci", """{"action":"logs","job_id":7,"start_line":1,"end_line":40}""", """{"continuation_call":$next}""")
        val retained = receipts.toMap()
        val request = "$task Complete pending pagination."
        val verification = GitHubChecklistBudget.VERIFICATION_RESERVE
        val reserved = GitHubTestChecklist.paginationResume(request, receipts, available, remainingToolCalls = 6, verificationReserve = verification)
        assertEquals(JsonPrimitive(4), reserved["cleanup_reserve"])
        assertEquals(JsonPrimitive(false), reserved["acquisition_allowed"])
        assertFalse(reserved.containsKey("next_call"))
        assertTrue(reserved.getValue("next_action").toString().contains("owned-fixture cleanup"))
        assertEquals(JsonPrimitive("resolve"), GitHubTestChecklist.nextCall(request, available, receipts, remainingToolCalls = 6, verificationReserve = verification)?.arguments?.get("action"))

        val resumed = GitHubTestChecklist.paginationResume(request, receipts, available, remainingToolCalls = 7, verificationReserve = verification)
        assertEquals(JsonPrimitive(true), resumed["acquisition_allowed"])
        assertEquals(next, resumed["next_call"])
        assertEquals(retained, receipts)
    }

    @Test fun cleanupReserveIsReleasedOnlyAfterExactOwnedAbsenceIsVerified() {
        val receipts = active()
        val deletion = receipt("cleanup", "github_commit", """{"action":"delete_branch","branch":"$fixture","expected_head_sha":"$sha"}""", """{"deleted":true,"absence_verified":true,"branch":"$fixture","observed_head_sha":"$sha"}""")
        receipts["cleanup"] = JsonObject(deletion + ("result" to JsonObject(deletion.getValue("result").jsonObject + ("absence_verified" to JsonPrimitive(false)))))
        assertEquals(4, GitHubChecklistBudget.cleanupReserve(receipts))
        receipts["cleanup"] = deletion
        assertEquals(0, GitHubChecklistBudget.cleanupReserve(receipts))
        assertTrue(GitHubChecklistBudget.acquisitionAllowed(receipts, 6))
    }
}
