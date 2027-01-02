package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceObjectivesTest {
    private fun node(id: String, size: Int = 1, depends: Set<String> = emptySet(), read: Boolean = true) = ToolBatchNode(
        ProviderEvent.ToolCall(id, "read_url", buildJsonObject { put("per_page", size) }),
        depends,
        read
    )

    private fun success(id: String) = AgentToolResult(id, ToolResultContent.Text("private body"), false)

    @Test fun invalidGraphsNeverReachTheExecutor() {
        listOf(
            listOf(node("a"), node("a")),
            listOf(node("a", depends = setOf("missing"))),
            listOf(node("a", depends = setOf("b")), node("b", depends = setOf("a")))
        ).forEach { rows ->
            assertThrows(IllegalArgumentException::class.java) { IntelligenceObjectives(rows, emptySet()) }
        }
    }

    @Test fun schedulerEvaluatesBothOrdersOnceAndCannotCrossAnEffect() = runTest {
        val rows = listOf(node("big", 100), node("small"), node("save", depends = setOf("big", "small"), read = false), node("after", depends = setOf("save")))
        for (active in listOf(false, true)) {
            val sent = mutableListOf<String>()
            var changes = 0
            val results = withContext(IntelligenceSchedulingScope(active) { changes += it }) {
                IntelligentToolBatch(AdaptiveBatchWindow(1)).execute(
                    rows,
                    dispatch = {
                        sent += it.callId
                        success(it.callId)
                    },
                    completed = { _, _ -> },
                    progress = {}
                )
            }
            assertEquals(2, changes)
            assertEquals(if (active) listOf("small", "big", "save", "after") else rows.map { it.call.callId }, sent)
            assertEquals(rows.map { it.call.callId }, results.map { it.callId })
        }
    }

    @Test fun successfulEnvelopeWithExplicitDebtDoesNotReleaseDependentWrite() = runTest {
        val sent = mutableListOf<String>()
        val rows = listOf(node("check"), node("independent"), node("effect", depends = setOf("check"), read = false))
        val results = IntelligentToolBatch(AdaptiveBatchWindow(2)).execute(
            rows,
            dispatch = {
                sent += it.callId
                success(it.callId)
            },
            completed = { _, _ -> },
            progress = {},
            restored = mapOf("check" to success("check").copy(executionReceipt = buildJsonObject { put("requires_reconciliation", true) }))
        )
        assertEquals(listOf("independent"), sent)
        assertTrue(results.last().isError)
        assertFalse(results.last().dispatched)
    }

    @Test fun discoveryAndDeclinedLookupsCannotEstablishFreshEvidence() {
        val ledger = IntelligenceTurnLedger(IntelligenceExecutionOwner.ORDINARY, AgentRunLimits(), 4, null, false)
        ledger.observe(AgentRunEvent.ToolFinished(node("catalog").call.copy(name = ProgressiveToolCatalog.NAME), success("catalog")))
        val data = ToolResultContent.Text("""{"lookup":{"answer":null,"evidence":null,"refusal_reason":"tool_error"}}""")
        ledger.observe(AgentRunEvent.ToolFinished(node("read").call.copy(name = "lookup"), success("read").copy(content = data)))
        ledger.observe(AgentRunEvent.Provider(ProviderEvent.Completed))
        val report = ledger.receipt(true)
        assertEquals(JsonPrimitive(0), report["fresh_successes"])
        assertEquals(JsonPrimitive(1), report["discovery_receipts"])
        assertEquals(JsonPrimitive(1), report["declined_lookups"])
        assertEquals(JsonPrimitive("ANSWER_WITH_GAPS"), report["outcome"])
    }

    @Test fun ledgerSeparatesScopeReceiptRestorationAndDelivery() {
        var now = 100L
        val objective = TaskObjectiveLineage.accepted("private-turn", "private request", "private-run")
        val ledger = IntelligenceTurnLedger(IntelligenceExecutionOwner.GITHUB, AgentRunLimits(taskObjective = objective), 28, 3, false) { now }
        val admission = ledger.admission("private-user", "private-route", "private-policy", "PRO", true)
        assertEquals(JsonPrimitive(3), admission["calls_already_used"])
        assertEquals(JsonPrimitive(objective.objectiveVersion), admission["objective_version"])
        assertFalse(admission.toString().contains("private"))
        ledger.observe(AgentRunEvent.ToolResultsRestored(4))
        ledger.observe(AgentRunEvent.ToolFinished(node("shared").call, success("shared").copy(sharedResult = true)))
        now = 120
        ledger.observe(AgentRunEvent.ToolFinished(node("fresh").call, success("fresh").copy(toolCallBudgetUsed = 5, toolCallBudgetLimit = 28)))
        now = 130
        ledger.answerEmitted()
        ledger.observe(AgentRunEvent.ToolFinished(node("unresolved").call, success("unresolved").copy(executionReceipt = JsonObject(mapOf("requires_reconciliation" to JsonPrimitive(true))))))
        ledger.observe(AgentRunEvent.Provider(ProviderEvent.Completed))
        val report = ledger.receipt(true)
        assertEquals(JsonPrimitive(4), report["restored_receipts"])
        assertEquals(JsonPrimitive(1), report["shared_receipts"])
        assertEquals(JsonPrimitive(1), report["fresh_successes"])
        assertEquals(JsonPrimitive(20L), report["first_tool_success_ms"])
        assertEquals(JsonPrimitive(30L), report["first_answer_ms"])
        assertEquals(JsonPrimitive(23), report["minimum_observed_calls_remaining"])
        assertEquals(JsonPrimitive("RECONCILIATION_REQUIRED"), report["outcome"])
        assertEquals(JsonPrimitive(false), report["acceptance_authority"])
        assertFalse(report.toString().contains("private"))
    }

    @Test fun onlyApplicationCodesAndTheFirstFailureAreRetained() {
        val ledger = IntelligenceTurnLedger(IntelligenceExecutionOwner.ORDINARY, AgentRunLimits(), 1, null, false)
        ledger.observe(AgentRunEvent.Provider(ProviderEvent.Failed("private", errorCode = "OPAQUE_PRIVATE_KEY")))
        ledger.observe(AgentRunEvent.Provider(ProviderEvent.Failed("other", errorCode = "NETWORK_TIMEOUT")))
        val report = ledger.receipt(false)
        assertEquals(JsonPrimitive("UNCLASSIFIED"), report["first_failure_code"])
        assertEquals(JsonPrimitive("PROVIDER_STREAM"), report["first_failure_stage"])
        assertFalse(report.toString().contains("PRIVATE"))
    }

    @Test fun partialAnswerAndEmptyTransportCannotBecomeVerified() {
        IntelligenceExecutionOwner.entries.forEach { owner ->
            val ledger = IntelligenceTurnLedger(owner, AgentRunLimits(), 1, null, false)
            assertEquals(JsonPrimitive("INTERRUPTED"), ledger.receipt(false)["outcome"])
            ledger.observe(AgentRunEvent.Provider(ProviderEvent.Completed))
            assertEquals(JsonPrimitive("NO_VISIBLE_ANSWER"), ledger.receipt(false)["outcome"])
            ledger.observe(AgentRunEvent.Provider(ProviderEvent.Failed("private cause", errorCode = "https://private.example")))
            assertEquals(JsonPrimitive("PARTIAL"), ledger.receipt(true)["outcome"])
            assertFalse(ledger.receipt(true).toString().contains("private"))
        }
    }
}
