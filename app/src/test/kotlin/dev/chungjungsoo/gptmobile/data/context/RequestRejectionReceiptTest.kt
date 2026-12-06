package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestRejectionReceiptTest {
    @Test fun rejectedCandidateFreezesBudgetCollectionsBeforePlanningCanChangeThem() {
        val payload = "schema ".repeat(5000)
        val measurement = RequestAdmission.estimate(payload)
        val components = mutableListOf(PromptBudgetComponent("tool_schemas", measurement.promptTokens, payload.toByteArray().size.toLong()))
        val compactions = mutableListOf("initial_projection")
        val budget = PromptBudgets.capture(payload, measurement, 512, 8192, "template").copy(components = components, deliberateCompactions = compactions)
        val runtime = RuntimeFingerprint("profile", "local", "local", "model", "model", "runtime", "template", "8192")
        val error = runCatching { RequestAdmission.prepare(payload, "primary", CapacitySnapshot(runtime, 8192), measurement, 512, "authority", promptBudget = budget) }.exceptionOrNull() as RequestCapacityException
        val receipt = RequestRejectionReceipt.capture(payload, runtime, "authority", 1, 1, false, error)
        val before = Json.encodeToString(receipt)
        components.clear()
        compactions += "later_projection"
        assertEquals(before, Json.encodeToString(receipt))
        assertTrue(runCatching { (receipt.promptBudget.components as MutableList<*>).clear() }.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(runCatching { (receipt.promptBudget.deliberateCompactions as MutableList<*>).clear() }.exceptionOrNull() is UnsupportedOperationException)
    }
}
