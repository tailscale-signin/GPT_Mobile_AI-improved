package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubIncident2930AcceptanceRegressionTest {
    @Test fun largeReadOnlyChecklistDoesNotReserveUnneededProofCalls() {
        val contract = buildJsonObject {
            put("effective_tool_call_limit", 64)
            put("acceptance_criteria", JsonArray((1..193).map { JsonPrimitive("Inspect source file $it") }))
        }
        val budget = GitHubChecklistBudget.checkpoint(emptyMap(), current = 8, acceptedContract = contract)
        assertEquals(JsonPrimitive(193), budget["verification_pending_criteria"])
        assertEquals(JsonPrimitive(0), budget["verification_reserve"])
        assertEquals(JsonPrimitive(8), budget["remaining_calls"])
        assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
    }

    @Test fun unstartedProofIntentDoesNotReserveCallsForNonexistentWork() {
        val contract = buildJsonObject {
            put("effective_tool_call_limit", 64)
            put("acceptance_criteria", JsonArray(listOf(JsonPrimitive("Run validation tests"))))
        }
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        assertEquals(0, GitHubChecklistBudget.actionableProofCriteria(emptyMap(), contract, null))
        val budget = GitHubChecklistBudget.checkpoint(emptyMap(), current = 8, acceptedContract = contract)
        assertEquals(JsonPrimitive(0), budget["verification_reserve"])
        assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
    }

    @Test fun unexecutedValidationRemainsOutstandingAndRequiresActualJobEvidence() {
        val row = buildJsonObject {
            put("id", "executed-validation")
            put("state", "NOT_TESTED")
            put("required", true)
            put("eligible_receipt_count", 0)
            put("criterion_contract", buildJsonObject { put("evidence_producer", "VALIDATION_JOBS") })
        }
        val report = buildJsonObject {
            put("remaining_requirements", JsonArray(listOf(row)))
        }
        assertEquals(listOf(row), GitHubAcceptanceWork.outstanding(report))
        val step = requireNotNull(GitHubAcceptanceWork.step(row))
        assertEquals(listOf("github_ci"), step.tools)
        assertTrue(step.action.contains("executed test jobs"))
    }
}
