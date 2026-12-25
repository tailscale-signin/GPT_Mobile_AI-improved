package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyShadowObservationTest {
    @Test fun disagreeingCandidateCannotChangeTheSelectedPreflightOrTheOriginalResult() {
        val request = "Do not search. Read the supplied page."
        val scope = TaskObjectiveScope.accepted(TaskObjectiveLineage.accepted("41:23", request, "run-a"), request)
        val reader = AgentToolDefinition("private-reader-name", "fixture", buildJsonObject { put("type", "object") }, capabilities = setOf(AgentToolCapability.PAGE_READER))
        val original = AgentToolResult("call-a", ToolResultContent.Text("Observed source"), false)
        val before = scope.rejection("call-a", reader)
        val observed = scope.observePolicy(reader, original)
        val shadow = requireNotNull(observed.executionReceipt?.get("policy_shadow")?.jsonObject)
        assertEquals(null, before)
        assertEquals(before, scope.rejection("call-a", reader))
        assertEquals(original.content, observed.content)
        assertEquals(original.isError, observed.isError)
        assertEquals(original.dispatched, observed.dispatched)
        assertEquals(JsonPrimitive("ALLOW"), shadow["selected_decision"])
        assertEquals(JsonPrimitive("BLOCK"), shadow["candidate_decision"])
        assertEquals(JsonPrimitive(false), shadow["decisions_agree"])
        assertEquals(JsonPrimitive(false), shadow["execution_authority"])
        assertEquals(JsonPrimitive(false), shadow["budget_authority"])
        assertTrue(shadow.toString().length <= 768)
        assertFalse(shadow.toString().contains("private-reader-name"))
        assertFalse(shadow.toString().contains("supplied page"))
        assertEquals(null, original.executionReceipt)
    }

    @Test fun unavailableCandidatesAndMalformedAttributionCannotFabricateComparisonEvidence() {
        val record = PolicyShadowObservation.record("a".repeat(64), "active.v1", PolicyShadowObservation.Decision.ALLOW, null)
        assertEquals(JsonPrimitive("UNAVAILABLE"), record["candidate_state"])
        assertFalse("candidate_decision" in record)
        assertFalse("decisions_agree" in record)
        assertThrows(IllegalArgumentException::class.java) { PolicyShadowObservation.record("raw prompt", "active.v1", PolicyShadowObservation.Decision.ALLOW, null) }
        assertThrows(IllegalArgumentException::class.java) { PolicyShadowObservation.Candidate("x".repeat(97), PolicyShadowObservation.Decision.BLOCK) }
    }
}
