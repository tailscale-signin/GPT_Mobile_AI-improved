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

    @Test fun preparedReadsAreVisibleWithObservedErrorsAndUsableBudget() {
        val checkpoint = json("""{"authorized_catalog":{"complete":true},"capabilities":[{"id":"github_ci","status":"PREFLIGHT_REJECTED"}],"preparation":{"schema":"github.integration-preparation.v1","status":"BOUNDED_READS_PREPARED","ready_read_count":11,"ready_reads":[{"tool":"github_read","plan_only":true}]}}""")
        val stop = GitHubIntegrationReport.stopReason("Test all tools", emptyMap(), emptyList(), 100, checkpoint)
        assertEquals(JsonPrimitive("RECORDED_OPERATION_BLOCKERS"), stop["code"])
        assertTrue(stop["detail"].toString().contains("11 candidate reads"))
        assertEquals(JsonPrimitive("RESUME_UNVERIFIED_REQUIREMENTS"), stop["recovery_action"])
        val reserve = GitHubIntegrationReport.stopReason("Test all tools", emptyMap(), emptyList(), 2, checkpoint)
        assertEquals(JsonPrimitive("VERIFICATION_RESERVE_REACHED"), reserve["code"])
        assertFalse(reserve["detail"].toString().contains("candidate reads"))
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
        for ((remaining, reason) in listOf(0 to "TOOL_BUDGET_EXHAUSTED", 2 to "VERIFICATION_RESERVE_REACHED")) {
            assertNull(GitHubTestChecklist.nextCall(task, tools, admitted, remainingToolCalls = remaining))
            assertEquals(JsonPrimitive(reason), GitHubIntegrationReport.stopReason(task, receipts, tools, remaining)["code"])
        }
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
