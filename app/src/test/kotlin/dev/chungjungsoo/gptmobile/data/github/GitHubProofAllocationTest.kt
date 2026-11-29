package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubProofAllocationTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun diagnosticCriteriaDoNotHoldCallsNeededToReadTheirEvidence() {
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Inspect source files","Identify correctness issues","Report validation results"]}""")
        val budget = GitHubChecklistBudget.checkpoint(emptyMap(), current = 2, acceptedContract = contract)
        assertEquals(3, GitHubChecklistBudget.pendingCriteria(contract, null))
        assertEquals(0, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        assertEquals(JsonPrimitive(0), budget["verification_reserve"])
        assertEquals(JsonPrimitive(0), budget["proof_pending_criteria"])
        assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
        assertEquals(0, GitHubChecklistBudget.ordinaryVerificationReserve(12))
    }

    @Test fun onlyActionablePendingProofReservesCallsAndCompletedOrDeferredProofReleasesThem() {
        fun report(state: String, deferred: Boolean = false): JsonObject = buildJsonObject {
            put(
                "remaining_requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "validation")
                            put("state", state)
                            put("criterion_contract", json("""{"evidence_producer":"VALIDATION_JOBS"}"""))
                            if (deferred) put("pending_dependencies", JsonArray(listOf(JsonPrimitive("approved-revision"))))
                        }
                    )
                )
            )
        }
        val contract = json("""{"effective_tool_call_limit":12,"acceptance_criteria":["Run validation tests"]}""")
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        val pending = GitHubChecklistBudget.checkpoint(emptyMap(), current = 2, acceptedContract = contract, verificationReport = report("NOT_TESTED"))
        assertEquals(JsonPrimitive(1), pending["proof_pending_criteria"])
        assertEquals(JsonPrimitive(2), pending["verification_reserve"])
        assertEquals(JsonPrimitive(false), pending["acquisition_allowed"])
        for (cleared in listOf(report("PASSED"), report("NOT_TESTED", deferred = true))) {
            val budget = GitHubChecklistBudget.checkpoint(emptyMap(), current = 2, acceptedContract = contract, verificationReport = cleared)
            assertEquals(JsonPrimitive(0), budget["proof_pending_criteria"])
            assertEquals(JsonPrimitive(0), budget["verification_reserve"])
            assertEquals(JsonPrimitive(true), budget["acquisition_allowed"])
        }
    }

    @Test fun readOnlyValidationStillHasAConcreteProofReserveAndScopeRemainsSeparate() {
        val task = "Inspect source files and run validation tests and report validation results"
        assertEquals(1, GitHubChecklistBudget.requestedProofCriteria(task))
        val requirements = GitHubRequestCompletion.requirements(task)
        val contract = buildJsonObject {
            put("effective_tool_call_limit", 12)
            put("acceptance_criteria", JsonArray(requirements.map(::JsonPrimitive)))
            put("acceptance_contract", GitHubAcceptanceContract.json(task, requirements))
        }
        assertEquals(3, GitHubChecklistBudget.pendingCriteria(contract, null))
        assertEquals(1, GitHubChecklistBudget.pendingProofCriteria(contract, null))
        assertEquals(2, GitHubChecklistBudget.ordinaryVerificationReserve(12, GitHubChecklistBudget.pendingProofCriteria(contract, null)))
        assertEquals(0, GitHubChecklistBudget.ordinaryVerificationReserve(2, 1))
    }
}
