package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptivePlanningOutputTest {
    private fun policy(effort: IntelligenceEffort, output: Int = 4096) =
        IntelligenceExecutionPolicy.accept(
            "Research and compare multiple sources",
            effort,
            IntelligenceExecutionOwner.ORDINARY,
            "profile",
            64,
            output,
            4,
            1000L
        )

    @Test fun freshPlansGetMoreRoomWithinAcceptedCeiling() {
        val role = IntelligenceWorkflowSession.PLAN_ROLE
        assertEquals(1024, policy(IntelligenceEffort.BALANCED).outputFor(role))
        assertEquals(1536, policy(IntelligenceEffort.DEEP).outputFor(role))
        assertEquals(2048, policy(IntelligenceEffort.PRO).outputFor(role))
        assertEquals(600, policy(IntelligenceEffort.PRO, 600).outputFor(role))
    }

    @Test fun retainedPlansKeepOriginalAllocation() {
        val role = IntelligenceWorkflowSession.PLAN_ROLE
        val fresh = policy(IntelligenceEffort.PRO)
        assertTrue("ADAPTIVE_PLAN_OUTPUT" in fresh.limitReasons)
        assertEquals(fresh.outputFor(role), IntelligenceExecutionPolicy.restore(fresh.receipt()).outputFor(role))
        val oldReasons = JsonArray(fresh.limitReasons.filterNot { it == "ADAPTIVE_PLAN_OUTPUT" }.map(::JsonPrimitive))
        val oldPayload = JsonObject(fresh.receipt().filterKeys { it != "policyId" } + ("limitReasons" to oldReasons))
        val oldReceipt = JsonObject(oldPayload + ("policyId" to JsonPrimitive(IntelligenceExecutionPolicy.digest(oldPayload.toString()))))
        assertEquals(768, IntelligenceExecutionPolicy.restore(oldReceipt).outputFor(role))
    }
}
