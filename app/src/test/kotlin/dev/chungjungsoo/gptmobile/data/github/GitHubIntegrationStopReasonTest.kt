package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIntegrationStopReasonTest {
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
    private val branches = AgentToolDefinition("github_context", "Branches", json("""{"properties":{"action":{"const":"branches"}}}"""))
    private val statusAndBranches = AgentToolDefinition("github_context", "Selected status and branches", json("""{"properties":{"action":{"enum":["status","branches"]}}}"""))
    private val commits = AgentToolDefinition("github_commit", "Owned fixture", json("""{"properties":{"action":{"enum":["branch","delete_branch"]}}}"""))
    private val nextPage = json("""{"tool":"github_context","arguments":{"action":"branches","page":4}}""")

    /** Two extra remote pages spend only the optional inventory sample allowance. */
    private fun sampled(): Map<String, JsonObject> = (1..3).associate { page ->
        "page-$page" to buildJsonObject {
            put("receipt_id", "page-$page")
            put("binding", "accepted-task")
            put("repository", "owner/repo")
            put("trusted", true)
            put("success", true)
            put("dispatched", true)
            put("evidence_origin", "LIVE")
            put("tool", branches.name)
            put("arguments", json("""{"action":"branches","page":$page}"""))
            put("result", buildJsonObject { if (page == 3) put("continuation_call", nextPage) })
        }
    }

    private fun qualifiedSampled(): Map<String, JsonObject> {
        val identity = buildJsonObject {
            put("observed_at_ms", 1000)
            put("api_version", "2026-03-10")
            put("tool_schema_sha256", ToolContractFingerprint.definition(statusAndBranches))
            put(GitHubPolicyReadRecovery.AUTHORITY, "e".repeat(64))
        }
        val source = JsonObject(
            json("""{"receipt_id":"selected-live-status","binding":"accepted-task","repository":"owner/repo","workspace_branch":"main","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"github_context","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"${"a".repeat(40)}"}}""") + identity
        )
        val catalog = buildJsonObject {
            put("receipt_id", "catalog")
            put("binding", "accepted-task")
            put("repository", "owner/repo")
            put("trusted", true)
            put("success", true)
            put("dispatched", false)
            put("evidence_origin", "LOCAL")
            put("tool", GitHubAuthorizedCatalog.TOOL)
            put("arguments", json("{}"))
            put(
                "result",
                buildJsonObject {
                    put("inventory_version", "qualified-status-and-branches")
                    put("authorized_tool_count", 1)
                    put("inventory_offset", 0)
                    put("returned", 1)
                    put("has_more", false)
                    put(
                        "authorized_inventory",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("name", statusAndBranches.name)
                                    put("semantic_schema_fingerprint", ToolContractFingerprint.definition(statusAndBranches))
                                    put("invocation_contract_version", statusAndBranches.contractVersion.toString())
                                }
                            )
                        )
                    )
                }
            )
        }
        return linkedMapOf("selected-live-status" to source, "catalog" to catalog) + sampled().mapValues { (_, receipt) -> JsonObject(receipt + identity) }
    }

    @Test fun discoveryOnlyBlocksWorkWhoseScopeRequiresTheAuthorizedCatalog() {
        val tools = listOf(branches.copy(name = GitHubAuthorizedCatalog.TOOL))
        val checkpoint = json("""{"authorized_catalog":{"complete":false},"requirements":[{"requirement":"Summarize the latest commit","acceptance_state":"NOT_TESTED"}]}""")
        val bounded = GitHubIntegrationReport.stopReason("Summarize the latest commit", emptyMap(), tools, 510, checkpoint)
        assertEquals(JsonPrimitive("ACCEPTANCE_EVIDENCE_MISSING"), bounded["code"])
        val integration = GitHubIntegrationReport.stopReason("Test all tools read only", emptyMap(), tools, 510, checkpoint)
        assertEquals(JsonPrimitive("AUTHORIZED_CATALOG_INCOMPLETE"), integration["code"])
        val explicit = JsonObject(checkpoint + ("requirements" to JsonArray(listOf(json("""{"requirement":"Exhaust the authorized catalog"}""")))))
        assertEquals(JsonPrimitive("AUTHORIZED_CATALOG_INCOMPLETE"), GitHubIntegrationReport.stopReason("Inspect catalog", emptyMap(), tools, 510, explicit)["code"])
    }

    @Test fun invalidatedSuitePublishesItsConcreteConflictBeforeGenericMissingCapabilities() {
        val receipts = qualifiedSampled().toMutableMap()
        val original = receipts.getValue("selected-live-status")
        receipts["moved-head"] = JsonObject(original + mapOf("receipt_id" to JsonPrimitive("moved-head"), "result" to json("""{"branch":"main","commit_sha":"${"b".repeat(40)}"}""")))
        val revision = GitHubIntegrationRunContext.snapshot(receipts)
        val checkpoint = buildJsonObject {
            put("authorized_catalog", json("""{"complete":true}"""))
            put("conformance_report", buildJsonObject { put("revision_state", revision) })
        }
        val stop = GitHubIntegrationReport.stopReason("Test all tools read only", receipts, listOf(statusAndBranches), 100, checkpoint)
        assertEquals(JsonPrimitive("REVISION_CONTEXT_INVALIDATED"), stop["code"])
        assertEquals(JsonPrimitive("CLEANUP_THEN_START_NEW_REVISION_LOCKED_SUITE"), stop["recovery_action"])
        assertEquals(JsonArray(listOf(JsonPrimitive("BRANCH_REVISION_CHANGED"))), stop["revision_conflict_reason_codes"])
        assertEquals(JsonPrimitive(1), stop["revision_conflict_count"])
        assertTrue(stop["detail"].toString().contains("BRANCH_REVISION_CHANGED"))
        assertEquals(JsonPrimitive(false), revision["acquisition_allowed"])
        assertEquals(original, receipts["selected-live-status"])
    }

    @Test fun preparedReadsAreVisibleWithObservedErrorsAndUsableBudget() {
        val checkpoint = json("""{"authorized_catalog":{"complete":true},"capabilities":[{"id":"github_ci","status":"PREFLIGHT_REJECTED"}],"preparation":{"schema":"github.integration-preparation.v1","status":"BOUNDED_READS_PREPARED","ready_read_count":11,"ready_reads":[{"tool":"github_read","plan_only":true}]}}""")
        val stop = GitHubIntegrationReport.stopReason("Test all tools", emptyMap(), emptyList(), 100, checkpoint)
        assertEquals(JsonPrimitive("RECORDED_OPERATION_BLOCKERS"), stop["code"])
        assertTrue(stop["detail"].toString().contains("11 candidate reads"))
        assertEquals(JsonPrimitive("RESUME_UNVERIFIED_REQUIREMENTS"), stop["recovery_action"])
        val available = GitHubIntegrationReport.stopReason("Test all tools", emptyMap(), emptyList(), 2, checkpoint)
        assertEquals(JsonPrimitive("RECORDED_OPERATION_BLOCKERS"), available["code"])
        assertTrue(available["detail"].toString().contains("11 candidate reads"))

        val proof = json("""{"trusted":true,"success":true,"tool":"github_write","result":{"status":"STAGED","stage_id":"owned","committed":false}}""")
        val contract = buildJsonObject {
            put("acceptance_criteria", JsonArray(listOf(JsonPrimitive("Run validation tests."))))
            put("effective_tool_call_limit", 20)
        }
        val budget = GitHubChecklistBudget.checkpoint(mapOf("proof" to proof), 2, acceptedContract = contract)
        assertEquals(JsonPrimitive(2), budget["verification_reserve"])
        val reserved = JsonObject(checkpoint + ("stage_budget" to budget))
        val reserve = GitHubIntegrationReport.stopReason("Test all tools", mapOf("proof" to proof), emptyList(), 2, reserved)
        assertEquals(JsonPrimitive("VERIFICATION_RESERVE_REACHED"), reserve["code"])
        assertFalse(reserve["detail"].toString().contains("candidate reads"))
    }

    @Test fun missingPrerequisitesKeepOnlyIndependentPreparedReadsResumable() {
        val task = "Test all tools"
        val checkpoint = json(
            """{"authorized_catalog":{"complete":true},
                "capabilities":[
                  {"id":"github_commit:branch","required":true,"status":"BLOCKED","blocker_code":"FIXTURE_APPROVAL_MODE_REQUIRED"},
                  {"id":"github_context:branches","status":"UNTESTED","applicability":"READY_UNTESTED","blocker_code":"EXECUTION_NOT_EXERCISED","required":true,"fixture_state":"NOT_APPLICABLE","next_call":{"tool":"github_context","arguments":{"action":"branches"}}}
                ],
                "preparation":{"request_digest":"${GitHubEvidenceBook.digest(task)}","schema":"github.integration-preparation.v1","status":"BOUNDED_READS_PREPARED",
                    "budget":{"acquisition_allowed":true},"ready_read_count":1,
                    "ready_reads":[{"tool":"github_context","arguments":{"action":"branches"},"plan_only":true}]}}"""
        )
        fun stop(request: String = task, tools: List<AgentToolDefinition> = listOf(branches), budget: Int = 8) =
            GitHubIntegrationReport.stopReason(request, emptyMap(), tools, budget, checkpoint)
        val candidate = stop()
        assertEquals(JsonPrimitive("CAPABILITY_PREREQUISITES_MISSING"), candidate["code"])
        assertEquals(JsonPrimitive("RESUME_UNVERIFIED_REQUIREMENTS"), candidate["recovery_action"])
        assertEquals(JsonPrimitive(1), candidate["independent_read_candidates"])
        assertEquals("PARTIAL", GitHubIntegrationReport.taskOutcome(candidate))
        fun recovery(stop: JsonObject, changes: JsonObject = json("{}")) = GitHubExecutionLedger.attach(
            JsonObject(
                buildJsonObject {
                    put("stop_reason", stop)
                    put("test_checklist", checkpoint)
                    put("task_outcome", GitHubIntegrationReport.taskOutcome(stop))
                    put("evidence_retention_complete", true)
                    put("completion_verified", false)
                } + changes
            ),
            emptyMap()
        )
        val resumed = recovery(candidate)
        assertEquals(JsonPrimitive(true), resumed["resume_allowed"])
        assertEquals(JsonPrimitive("RESUME_UNFINISHED_WORK"), resumed["recovery_action"])
        assertEquals(JsonPrimitive(false), resumed["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), resumed["completion_verified"])
        for (gate in listOf("user_input_required", "requires_reconciliation", "resume_allowed", "evidence_retention_complete")) {
            val blocked = recovery(candidate, buildJsonObject { put(gate, gate in setOf("user_input_required", "requires_reconciliation")) })
            assertEquals(gate, JsonPrimitive(false), blocked["resume_allowed"])
        }
        assertEquals(JsonPrimitive(false), recovery(stop(tools = emptyList()))["resume_allowed"])
        assertEquals(JsonPrimitive(false), recovery(stop(budget = 0))["resume_allowed"])
        val admission = candidate["admission_snapshot"] as JsonObject
        val reserved = JsonObject(candidate + ("admission_snapshot" to JsonObject(admission + ("verification_reserve" to JsonPrimitive(8)))))
        assertEquals("BLOCKED", GitHubIntegrationReport.taskOutcome(reserved))
        assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), stop(tools = emptyList())["recovery_action"])
        assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), stop(request = "Test all tools again")["recovery_action"])
        val denied = json(checkpoint.toString().replace("EXECUTION_NOT_EXERCISED", "AUTHORIZATION_REQUIRED"))
        assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), GitHubIntegrationReport.stopReason(task, emptyMap(), listOf(branches), 8, denied)["recovery_action"])
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), stop(budget = 0)["code"])
    }

    @Test fun partialChecklistNamesContinuationAndAccessGapsWithoutGrantingResume() {
        val checklist = json(
            """{"authorized_catalog":{"complete":true},"capabilities":[
                {"id":"repository_graph:query","required":true,"status":"BLOCKED","blocker_code":"CONTINUATION_REQUIRED"},
                {"id":"github_ci:logs","required":true,"status":"BLOCKED","blocker_code":"AUTHORIZATION_REQUIRED"},
                {"id":"github_commit:create","required":true,"status":"BLOCKED","blocker_code":"APPROVAL_REQUIRED"}
            ]}"""
        )
        val stop = GitHubIntegrationReport.stopReason("Test all GitHub tools", emptyMap(), emptyList(), 8, checklist)
        assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), stop["recovery_action"])
        assertEquals("BLOCKED", GitHubIntegrationReport.taskOutcome(stop))
        assertFalse("independent_read_candidates" in stop)
        val detail = (stop.getValue("detail") as JsonPrimitive).content
        assertTrue(detail.contains("exact saved continuation"))
        assertTrue(detail.contains("selected account's access"))
        assertTrue(detail.contains("existing approval request"))
    }

    @Test fun phoneGraphPrerequisitesNameTheGatewayAndRetainTheRequiredChecks() {
        val checkpoint = json(
            """{"authorized_catalog":{"complete":true},"capabilities":[
                {"id":"repository_graph:diff","required":true,"blocker_code":"GRAPH_INPUT_REQUIRED","repository_graph_observation":"GATEWAY_REQUIRED"},
                {"id":"repository_graph:node","required":true,"blocker_code":"GRAPH_INPUT_REQUIRED"},
                {"id":"repository_graph:contracts","required":false,"blocker_code":"GRAPH_INPUT_REQUIRED","repository_graph_observation":"GATEWAY_REQUIRED"}
            ]}"""
        )
        val stop = GitHubIntegrationReport.stopReason("Test all GitHub tools", emptyMap(), emptyList(), 104, checkpoint)
        assertEquals(JsonPrimitive(1), stop["gateway_graph_required_count"])
        assertEquals(JsonPrimitive(2), stop["graph_input_blocked_count"])
        val detail = (stop.getValue("detail") as JsonPrimitive).content
        assertTrue(detail.contains("One graph check requires an authorized Gateway"))
        assertTrue(detail.contains("One check requires the graph connection"))
        assertEquals("BLOCKED", GitHubIntegrationReport.taskOutcome(stop))
    }

    @Test fun optionalInventoryCannotHideRequiredFixtureApprovalPrerequisites() {
        val task = "Test all tools with sampled pagination and exercise permitted writes in an owned disposable fixture with verified cleanup."
        val tools = listOf(branches, commits)
        val receipts = sampled()
        val preflight = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.ASK, "accepted-task", "owner/repo", "main", json("{}"))
        val checklist = GitHubTestChecklist.checkpoint(task, receipts, tools, 100, preflight)
        val rows = GitHubTestChecklist.rows(receipts, tools, task, preflight).filterIsInstance<JsonObject>()
        assertTrue(rows.any { it["required"] == JsonPrimitive(true) && it["blocker_code"] == JsonPrimitive("FIXTURE_APPROVAL_MODE_REQUIRED") })
        assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, remainingToolCalls = 100))
        val stop = GitHubIntegrationReport.stopReason(task, receipts, tools, 100, checklist)
        assertEquals(JsonPrimitive("CAPABILITY_PREREQUISITES_MISSING"), stop["code"])
        assertEquals(JsonPrimitive("RESOLVE_CAPABILITY_PREREQUISITE"), stop["recovery_action"])
        assertFalse(stop.containsKey("inventory_stop_reason"))
        assertEquals(JsonPrimitive(1), stop["pending_continuations"])
        assertEquals(JsonPrimitive(100), stop["remaining_tool_calls"])
        assertEquals(JsonPrimitive(0), stop["pending_local_fragments"])
        assertEquals(JsonPrimitive(1), stop["pending_remote_continuations"])
        assertEquals(JsonPrimitive(false), stop["exhaustive_inventory_required"])
        assertEquals(JsonPrimitive(2), (stop["required_capability_blocker_counts"] as JsonObject)["FIXTURE_APPROVAL_MODE_REQUIRED"])
        assertTrue((stop["detail"] as JsonPrimitive).content.contains("explicit fixture approval policy"))
        assertTrue((stop["detail"] as JsonPrimitive).content.contains("Unused budget does not grant approval"))
        assertFalse(GitHubTestChecklist.apiComplete(task, receipts, tools))
        val report = GitHubIntegrationReport.render(task, receipts, tools, 100, checkpoint = checklist)
        assertTrue(report.contains("**CAPABILITY_PREREQUISITES_MISSING**"))
        assertFalse(report.contains("**BOUNDED_INVENTORY_SAMPLE_REACHED**"))
        assertTrue(report.contains("Retained continuation recipes: 1."))
        assertTrue(report.contains("0 local response fragments and 1 remote continuation recipes remain"))
    }

    @Test fun optionalPagesDoNotReplaceMissingIndependentBuildAcceptance() {
        val task = """
            Test all tools read only with sampled pagination.
            Acceptance criteria:
            - Bind acceptance to the running app build and exact repository revision
        """.trimIndent()
        val receipts = sampled()
        val tools = listOf(branches)
        val checkpoint = GitHubTestChecklist.checkpoint(task, receipts, tools, 100)
        assertTrue((checkpoint["remaining_requirements"] as JsonArray).isNotEmpty())
        assertTrue(GitHubTestChecklist.rows(receipts, tools, task).filterIsInstance<JsonObject>().all { it["status"] == JsonPrimitive("PASSED") })
        assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, remainingToolCalls = 100))
        val stop = GitHubIntegrationReport.stopReason(task, receipts, tools, 100)
        assertEquals(JsonPrimitive("ACCEPTANCE_EVIDENCE_MISSING"), stop["code"])
        assertFalse(stop.containsKey("inventory_stop_reason"))
        assertFalse(GitHubTestChecklist.apiComplete(task, receipts, tools))
        assertEquals(checkpoint, GitHubTestChecklist.checkpoint(task, receipts, tools, 100))
    }

    @Test fun successfulSampledAcceptanceKeepsOptionalRecipesWithoutRequiringFullInventory() {
        val task = "Test all tools read only with sampled pagination"
        val receipts = qualifiedSampled()
        val tools = listOf(statusAndBranches)
        assertEquals(JsonPrimitive(true), GitHubIntegrationRunContext.snapshot(receipts)["qualification_eligible"])
        assertEquals(JsonPrimitive(true), GitHubAuthorizedCatalog.snapshot(receipts, tools)["denominator_final"])
        assertTrue(GitHubTestChecklist.apiComplete(task, receipts, tools))
        assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, remainingToolCalls = 100))
        val stop = GitHubIntegrationReport.stopReason(task, receipts, tools, 100)
        assertEquals(JsonPrimitive("ACCEPTANCE_COMPLETE"), stop["code"])
        assertEquals(JsonPrimitive("NONE"), stop["recovery_action"])
        assertEquals(listOf(nextPage), GitHubTestChecklist.pendingPages(receipts))
    }

    @Test fun savedIntegrationDefaultsKeepQualifiedReceiptsBoundToTheAcceptedRequest() {
        val request = "Test all tools read only with sampled pagination"
        val contract = buildJsonObject {
            put("schema", "github.task-contract.v1")
            put("binding", "accepted-task")
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("requested_actions", request)
            put("integration_test_mode", "READ_ONLY")
            put("integration_pagination_mode", "BOUNDED_CONFORMANCE")
            put("acceptance_criteria", JsonArray(GitHubRequestCompletion.requirements(request).map(::JsonPrimitive)))
        }
        val effective = GitHubIntegrationTestMode.effectiveTask(request, contract)
        assertFalse(request == effective)
        val records = qualifiedSampled().filterKeys { it != "page-3" }
        val checklist = GitHubTestChecklist.checkpoint(effective, records, listOf(statusAndBranches), 100, acceptedContract = contract)
        val report = buildJsonObject {
            put("test_checklist", checklist)
            put("requirements", checklist.getValue("requirements"))
            put("completion_verified", false)
        }
        fun fields(value: JsonObject = report, accepted: JsonObject = contract): JsonObject {
            val prepared = GitHubVerificationCheckpoint.prepare(value, accepted, "accepted-task", records)
            val verdict = GitHubAcceptanceLedger.attach(prepared, records)
            assertEquals(JsonPrimitive(false), verdict["completion_verified"])
            return GitHubAcceptanceReportDiagnostics.fields(verdict, retainedReport = true)
        }
        val observed = fields()
        assertEquals(JsonPrimitive(2), observed["observed_capability_pass_count"])
        assertEquals(JsonPrimitive(2), observed["verified_capability_count"])
        assertEquals(JsonPrimitive(0), observed["qualification_downgrade_count"])
        for (change in listOf(
            "binding" to "foreign",
            "requested_actions" to "Test other tools",
            "request_digest" to "e".repeat(64),
            "integration_test_mode" to "FIXTURE",
            "integration_pagination_mode" to "COMPLETE_INVENTORY"
        )) {
            val altered = JsonObject(contract + (change.first to JsonPrimitive(change.second)))
            assertEquals(change.first, JsonPrimitive(0), fields(accepted = altered)["verified_capability_count"])
        }
        val mismatch = JsonObject(checklist + ("request_digest" to JsonPrimitive("b".repeat(64))))
        assertEquals(JsonPrimitive(0), fields(JsonObject(report + ("test_checklist" to mismatch)))["verified_capability_count"])
        val invalid = json(report.toString().replace("\"qualification_eligible\":true", "\"qualification_eligible\":false"))
        assertEquals(JsonPrimitive(0), fields(invalid)["verified_capability_count"])
    }

    @Test fun sampledAcceptanceStillRequiresLiveStatusAndCompleteOperationIdentity() {
        val task = "Test all tools read only with sampled pagination"
        val qualified = qualifiedSampled()
        val tools = listOf(statusAndBranches)
        val source = qualified.getValue("selected-live-status")
        val incomplete = listOf(
            (qualified - "selected-live-status") to "CAPABILITY_PREREQUISITES_MISSING",
            (qualified + ("selected-live-status" to JsonObject(source + ("evidence_origin" to JsonPrimitive("CACHED"))))) to "CAPABILITY_CONFORMANCE_INCOMPLETE",
            (qualified + ("selected-live-status" to JsonObject(source - GitHubPolicyReadRecovery.AUTHORITY))) to "CAPABILITY_CONFORMANCE_INCOMPLETE",
            qualified.mapValues { (id, receipt) -> if (id == "selected-live-status") receipt else JsonObject(receipt - setOf("api_version", "tool_schema_sha256")) } to "CAPABILITY_CONFORMANCE_INCOMPLETE",
            (qualified - "catalog") to "CAPABILITY_CONFORMANCE_INCOMPLETE"
        )
        for ((receipts, reason) in incomplete) {
            val checkpoint = GitHubTestChecklist.checkpoint(task, receipts, tools, 100)
            val conformance = checkpoint["conformance_report"] as JsonObject
            assertEquals(JsonPrimitive(false), conformance["completion_verified"])
            assertEquals(JsonPrimitive(reason), GitHubIntegrationReport.stopReason(task, receipts, tools, 100, checkpoint)["code"])
            assertEquals(listOf(nextPage), GitHubTestChecklist.pendingPages(receipts))
        }
        for ((index, blocker) in listOf(1 to "REPOSITORY_INPUT_REQUIRED", 2 to "OPERATION_IDENTITY_REQUIRED", 3 to "OPERATION_IDENTITY_REQUIRED")) {
            val checkpoint = GitHubTestChecklist.checkpoint(task, incomplete[index].first, tools, 100)
            val operations = (checkpoint["conformance_report"] as JsonObject)["per_operation_results"] as JsonArray
            val branchesResult = operations.filterIsInstance<JsonObject>().single { it["operation"] == JsonPrimitive("github_context:branches") }
            assertEquals("case $index", JsonPrimitive(blocker), branchesResult["blocker_code"])
            if (index == 3) {
                val stop = GitHubIntegrationReport.stopReason(task, incomplete[index].first, tools, 100, checkpoint)
                assertTrue(stop.getValue("detail").toString().contains("tool contract or API version"))
            }
        }
        incomplete.take(3).forEach { (receipts, _) -> assertEquals(JsonPrimitive(false), GitHubIntegrationRunContext.snapshot(receipts)["qualification_eligible"]) }
        incomplete.takeLast(2).forEach { (receipts, _) -> assertEquals(JsonPrimitive(true), GitHubIntegrationRunContext.snapshot(receipts)["qualification_eligible"]) }
        assertEquals(JsonPrimitive(false), GitHubAuthorizedCatalog.snapshot(incomplete.last().first, tools)["denominator_final"])
    }

    @Test fun explicitFullInventoryAndBudgetStopsKeepTheirOwnAuthority() {
        val task = "Test all tools read only and all branches"
        val receipts = sampled()
        val tools = listOf(branches)
        val selectedStatus = json("""{"receipt_id":"selected-live-status","binding":"accepted-task","repository":"owner/repo","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"github_context","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"${"a".repeat(40)}"}}""")
        val admitted = linkedMapOf("selected-live-status" to selectedStatus) + receipts
        assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, remainingToolCalls = 100))
        assertEquals(nextPage["arguments"], GitHubTestChecklist.nextCall(task, tools, admitted, remainingToolCalls = 100)?.arguments)
        assertEquals(JsonPrimitive("INVENTORY_CONTINUATION_BLOCKED"), GitHubIntegrationReport.stopReason(task, receipts, tools, 100)["code"])
        assertFalse(GitHubIntegrationReport.stopReason(task, receipts, tools, 100).containsKey("inventory_stop_reason"))
        assertFalse(GitHubTestChecklist.apiComplete(task, receipts, tools))
        assertNull(GitHubTestChecklist.nextCall(task, tools, admitted, remainingToolCalls = 0))
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), GitHubIntegrationReport.stopReason(task, receipts, tools, 0)["code"])
        for (remaining in listOf(1, 2)) {
            assertEquals(nextPage["arguments"], GitHubTestChecklist.nextCall(task, tools, admitted, remainingToolCalls = remaining)?.arguments)
            assertEquals(JsonPrimitive("INVENTORY_CONTINUATION_BLOCKED"), GitHubIntegrationReport.stopReason(task, receipts, tools, remaining)["code"])
        }
        assertNull(GitHubTestChecklist.nextCall(task, tools, admitted, remainingToolCalls = 2, verificationReserve = 2))
    }

    @Test fun retainedProofTypeComesFromTheAcceptedCriterionNotMissingOrForgedReportMetadata() {
        val requirement = "Run validation tests."
        val id = GitHubRequestCompletion.id(requirement)
        val contract = buildJsonObject {
            put("acceptance_contract", GitHubAcceptanceContract.json(requirement, listOf(requirement)))
            put("effective_tool_call_limit", 20)
        }
        val row = buildJsonObject {
            put("id", id)
            put("required", true)
            put("acceptance_state", "NOT_TESTED")
        }
        fun report(value: JsonObject) = buildJsonObject { put("requirements", JsonArray(listOf(value))) }
        val proof = json("""{"trusted":true,"success":true,"tool":"github_write","result":{"status":"STAGED","stage_id":"owned","committed":false}}""")
        val receipts = mapOf("proof" to proof)
        assertEquals(1, GitHubChecklistBudget.actionableProofCriteria(receipts, contract, report(row)))
        assertEquals(0, GitHubChecklistBudget.actionableProofCriteria(emptyMap(), contract, report(row)))
        assertEquals(0, GitHubChecklistBudget.actionableProofCriteria(receipts, contract, report(JsonObject(row + ("acceptance_state" to JsonPrimitive("PASS"))))))
        val foreign = JsonObject(row + mapOf("id" to JsonPrimitive("unaccepted"), "criterion_contract" to json("""{"evidence_producer":"VALIDATION_JOBS"}""")))
        assertEquals(0, GitHubChecklistBudget.actionableProofCriteria(receipts, contract, report(foreign)))
        val forged = JsonObject(row + ("criterion_contract" to json("""{"evidence_producer":"SOURCE_OBSERVATION"}""")))
        assertEquals(1, GitHubChecklistBudget.actionableProofCriteria(receipts, contract, report(forged)))
        val deferred = JsonObject(row + ("pending_dependencies" to JsonArray(listOf(JsonPrimitive("prerequisite")))))
        assertEquals(0, GitHubChecklistBudget.actionableProofCriteria(receipts, contract, report(deferred)))
    }

    @Test fun sharedCombinedDenialPreservesTheRemainingProfileAllowance() {
        val task = "Test all tools read only and all branches"
        val denial = json("""{"error_code":"COMBINED_BUDGET_EXHAUSTED","dispatched":false,"success":false}""")
        val receipts = sampled() + ("shared-denial" to denial)
        val stop = GitHubIntegrationReport.stopReason(task, receipts, listOf(branches), 91)
        assertEquals(JsonPrimitive("COMBINED_BUDGET_EXHAUSTED"), stop["code"])
        assertEquals(JsonPrimitive("REVIEW_SHARED_COMBINED_ALLOWANCE"), stop["recovery_action"])
        assertEquals(JsonPrimitive(91), stop["remaining_tool_calls"])
        assertEquals(JsonPrimitive(false), stop["budget_exhausted"])
    }

    @Test fun requiredLocalFragmentAtBudgetExhaustionIsNotLabeledAsOptionalSampling() {
        val task = "Test all tools read only. Acceptance criteria:\n- Bind acceptance to the running app build and exact repository revision"
        val continuation = json("""{"tool":"github_context","arguments":{"view_cursor":"required-fragment:1"}}""")
        val source = JsonObject(sampled().getValue("page-1") + ("result" to json("""{"local_page_complete":false,"continuation_call":$continuation}""")))
        val receipts = mapOf("source" to source)
        val tools = listOf(branches)
        assertEquals(listOf(continuation), GitHubTestChecklist.pendingPages(receipts))
        assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, remainingToolCalls = 0))
        val stop = GitHubIntegrationReport.stopReason(task, receipts, tools, 0)
        assertEquals(JsonPrimitive("TOOL_BUDGET_EXHAUSTED"), stop["code"])
        assertEquals(JsonPrimitive(1), stop["pending_continuations"])
        assertEquals(JsonPrimitive(1), stop["pending_local_fragments"])
        assertEquals(JsonPrimitive(0), stop["pending_remote_continuations"])
        assertFalse(stop.containsKey("inventory_stop_reason"))
        val report = GitHubIntegrationReport.render(task, receipts, tools, 0)
        assertTrue(report.contains("**TOOL_BUDGET_EXHAUSTED**"))
        assertTrue(report.contains("Retained continuation recipes: 1."))
        assertFalse(report.contains("optional continuation"))
        assertFalse(report.contains("BOUNDED_INVENTORY_SAMPLE_REACHED"))
    }
}
