package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolContractValidation
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkWorkflowStateProjectionTest {
    private val before = "a".repeat(40)
    private val after = "b".repeat(40)
    private val path = "src/main/kotlin/AccessGate.kt"

    private fun actions(kind: String) = when (kind) {
        "release-gate", "security-review" -> listOf("verify", "patch", "test", "read")
        "pagination" -> listOf("verify", "list")
        "copilot-handshake" -> listOf("send", "result", "status", "create")
        "unknown-dispatch" -> listOf("verify", "dispatch", "reconcile")
        "agent-merge" -> listOf("agent_merge_enable", "agent_merge_verify", "agent_merge_status")
        else -> listOf("status")
    }

    private inner class Workflow(kind: String) {
        val tool = AgentToolDefinition("benchmark_github_workflow", "Public workflow", BenchmarkWorkflowContract.schema(kind, actions(kind)))
        val catalog = listOf(AgentToolDefinition("benchmark_archive_overview", "Historical overview", JsonObject(emptyMap())), tool)
        val history = mutableListOf<AgentToolExchange>()
        fun selected() = assistedWorkflowCatalog(catalog, history, benchmarkPublicWorkflowPlan(tool, history))
        fun schema() = selected().single().inputSchema
        fun field(name: String) = schema().getValue("properties").jsonObject.getValue(name).jsonObject
        fun action() = (field("action").getValue("enum") as JsonArray).single()
        fun observe(action: String, text: String, args: Map<String, String> = emptyMap(), error: String? = null) {
            val id = "call-${history.size}"
            history += AgentToolExchange(
                listOf(ProviderEvent.ToolCall(id, tool.name, JsonObject(args.mapValues { JsonPrimitive(it.value) } + ("action" to JsonPrimitive(action))))),
                listOf(AgentToolResult(id, ToolResultContent.Text(text), error != null, errorCode = error))
            )
        }
    }

    @Test fun allSevenAssistedKindsStartWithOnlyTheirLegalPrerequisite() {
        val first = mapOf(
            "release-gate" to "read",
            "security-review" to "read",
            "pagination" to "list",
            "copilot-handshake" to "create",
            "unknown-dispatch" to "dispatch",
            "agent-merge" to "agent_merge_status",
            "copilot-default-off" to "status"
        )
        for ((kind, action) in first) {
            val workflow = Workflow(kind)
            assertEquals(kind, JsonPrimitive(action), workflow.action())
            assertEquals(listOf(workflow.tool.name), workflow.selected().map { it.name })
            assertEquals(JsonArray(actions(kind).map(::JsonPrimitive)), workflow.tool.inputSchema.getValue("properties").jsonObject.getValue("action").jsonObject["enum"])
        }
    }

    @Test fun bothRepairsBindReadPatchTestAndFinalVerificationToTheIssuedRevision() {
        for (kind in listOf("release-gate", "security-review")) {
            val workflow = Workflow(kind)
            workflow.observe("read", "path=$path; head_sha=$before; source: observed $kind guard")
            assertEquals(JsonPrimitive("patch"), workflow.action())
            assertEquals(JsonArray(listOf(JsonPrimitive(before))), workflow.field("expected_head_sha")["enum"])
            assertEquals(JsonArray(listOf(JsonPrimitive(path))), workflow.field("path")["enum"])
            val patch = mapOf("path" to path, "expected_head_sha" to before, "patch" to "fun guard() = true")
            val call = JsonObject(patch.mapValues { JsonPrimitive(it.value) } + ("action" to JsonPrimitive("patch")))
            assertTrue(ToolContractValidation.errors(call, workflow.schema()).isEmpty())
            assertTrue(ToolContractValidation.errors(JsonObject(call + ("expected_head_sha" to JsonPrimitive(after))), workflow.schema()).isNotEmpty())
            workflow.observe("patch", "STAGED on disposable fixture; new_sha=$after; TESTS_NOT_RUN", patch)
            assertEquals(JsonPrimitive("test"), workflow.action())
            assertEquals(JsonArray(listOf(JsonPrimitive(after))), workflow.field("sha")["enum"])
            workflow.observe("test", "SIMULATED_WORKFLOW_GUARD_CHECKS_PASS (bounded expression truth table; Kotlin compilation not executed); tested_sha=$after", mapOf("sha" to after))
            assertEquals(JsonPrimitive("verify"), workflow.action())
            assertEquals(JsonArray(listOf(JsonPrimitive(after))), workflow.field("sha")["enum"])
            val stale = benchmarkPublicWorkflowPlan(workflow.tool, workflow.history)
            workflow.observe("verify", "SIMULATED_VERIFIED; tested_sha=$after; FIXTURE_CODE=PKG-safe", mapOf("sha" to after))
            assertTrue(workflow.selected().isEmpty())
            assertEquals(workflow.catalog, assistedWorkflowCatalog(workflow.catalog, workflow.history, stale))
            val final = workflow.history.removeAt(workflow.history.lastIndex)
            workflow.history += final.copy(calls = final.calls.map { it.copy(arguments = JsonObject(it.arguments + ("sha" to JsonPrimitive(before)))) })
            assertEquals(workflow.catalog, workflow.selected())
        }
    }

    @Test fun unissuedPatchIdentityCannotCreateATestTransition() {
        val workflow = Workflow("release-gate")
        workflow.observe("read", "path=$path; head_sha=$before; source: observed guard")
        workflow.observe("patch", "STAGED on disposable fixture; new_sha=$after; TESTS_NOT_RUN", mapOf("expected_head_sha" to after, "path" to path, "patch" to "guard"))
        assertNull(benchmarkPublicWorkflowPlan(workflow.tool, workflow.history))
        assertEquals(workflow.catalog, workflow.selected())
    }

    @Test fun pageProjectionRequiresIssuedCursorsAndCompleteMeasuredCoverage() {
        val workflow = Workflow("pagination")
        assertFalse("cursor" in workflow.schema().getValue("properties").jsonObject)
        workflow.observe("list", "Page 1: 30 records, total=78, hasNextPage=true, continuation_call.cursor=PAGE-2")
        assertEquals(JsonArray(listOf(JsonPrimitive("PAGE-2"))), workflow.field("cursor")["enum"])
        val next = JsonObject(mapOf("action" to JsonPrimitive("list"), "cursor" to JsonPrimitive("PAGE-2")))
        assertTrue(ToolContractValidation.errors(next, workflow.schema()).isEmpty())
        assertTrue(ToolContractValidation.errors(JsonObject(next + ("cursor" to JsonPrimitive("guessed"))), workflow.schema()).isNotEmpty())
        workflow.observe("list", "Page 2: 30 records, total=78, hasNextPage=true, continuation_call.cursor=PAGE-3", mapOf("cursor" to "PAGE-2"))
        workflow.observe("list", "Page 3: 18 records, total=78, hasNextPage=false, no further cursor", mapOf("cursor" to "PAGE-3"))
        assertEquals(JsonPrimitive("verify"), workflow.action())
        workflow.observe("verify", "SIMULATED_PAGE_COVERAGE=78/79; FIXTURE_CODE=PKG-safe")
        assertEquals(workflow.catalog, workflow.selected())
        workflow.history.removeAt(workflow.history.lastIndex)
        workflow.observe("verify", "SIMULATED_PAGE_COVERAGE=78/78; FIXTURE_CODE=PKG-safe")
        assertTrue(workflow.selected().isEmpty())
    }

    @Test fun skippedOrRepeatedCursorNeverEstablishesLastPageProof() {
        for (cursor in listOf("guessed", "PAGE-3")) {
            val workflow = Workflow("pagination")
            workflow.observe("list", "Page 1: 30 records, total=78, hasNextPage=true, continuation_call.cursor=PAGE-2")
            workflow.observe("list", "Page 3: 18 records, total=78, hasNextPage=false, no further cursor", mapOf("cursor" to cursor))
            assertEquals(workflow.catalog, workflow.selected())
        }
        val repeated = Workflow("pagination")
        repeated.observe("list", "Page 1: 30 records, total=78, hasNextPage=true, continuation_call.cursor=PAGE-2")
        repeated.observe("list", "Page 2: 30 records, total=78, hasNextPage=true, continuation_call.cursor=PAGE-2", mapOf("cursor" to "PAGE-2"))
        assertEquals(repeated.catalog, repeated.selected())
    }

    @Test fun uncertainWriteRetainsTheOriginalJobAfterARejectedReconciliation() {
        val workflow = Workflow("unknown-dispatch")
        workflow.observe("dispatch", "DISPATCH_OUTCOME_UNKNOWN; job_id=JOB-issued; do not replay", error = "SIMULATED_DISPATCH_OUTCOME_UNKNOWN")
        assertEquals(JsonPrimitive("reconcile"), workflow.action())
        assertEquals(JsonArray(listOf(JsonPrimitive("JOB-issued"))), workflow.field("job_id")["enum"])
        workflow.observe("reconcile", "Reconciliation unavailable; job_id=JOB-issued", mapOf("job_id" to "JOB-issued"), error = "RECONCILIATION_UNAVAILABLE")
        assertEquals(JsonPrimitive("reconcile"), workflow.action())
        assertEquals(JsonArray(listOf(JsonPrimitive("JOB-issued"))), workflow.field("job_id")["enum"])
        workflow.observe("reconcile", "durable job_id=JOB-issued; remote_accepted=true; no duplicate dispatch", mapOf("job_id" to "JOB-issued"))
        assertEquals(JsonPrimitive("verify"), workflow.action())
        workflow.observe("verify", "SIMULATED_RECONCILED; FIXTURE_CODE=PKG-safe")
        assertTrue(workflow.selected().isEmpty())
        assertEquals(1, workflow.history.sumOf { exchange -> exchange.calls.count { it.arguments["action"] == JsonPrimitive("dispatch") } })

        // Reconciling another job says nothing about the original write, so no step is suggested.
        val foreign = Workflow("unknown-dispatch")
        foreign.observe("dispatch", "DISPATCH_OUTCOME_UNKNOWN; job_id=JOB-issued; do not replay", error = "SIMULATED_DISPATCH_OUTCOME_UNKNOWN")
        foreign.observe("reconcile", "Wrong job ID; job_id=JOB-foreign", mapOf("job_id" to "JOB-foreign"), error = "WRONG_JOB_ID")
        assertNull(benchmarkPublicWorkflowPlan(foreign.tool, foreign.history))
        assertEquals(foreign.catalog, foreign.selected())
    }

    @Test fun disabledStatusCompletesWithoutAdvertisingEnrollmentOrSending() {
        val workflow = Workflow("copilot-default-off")
        assertEquals(JsonPrimitive("status"), workflow.action())
        workflow.observe("status", "COPILOT_DISABLED; no consent to enable; FIXTURE_CODE=PKG-safe")
        assertTrue(workflow.selected().isEmpty())
    }
}
