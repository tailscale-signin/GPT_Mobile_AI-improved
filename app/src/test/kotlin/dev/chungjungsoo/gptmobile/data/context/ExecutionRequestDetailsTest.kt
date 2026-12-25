package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionRequestDetailsTest {
    private val measured = ExecutionRequestDetails(
        invocationId = "invocation-1", role = "primary", physicalRound = 2, runtime = "LITERT_LM", accelerator = "GPU", onDevice = true,
        contextTokens = 8192, outputTokens = 446, promptTokens = 5867, safetyTokens = 3103, configuredOutputTokens = 16384,
        capacityProvenance = "VERIFIED_ROUTE", tokenMeasurement = "UTF8_ESTIMATE", toolMode = ToolExecutionMode.PROMPT_BRIDGE, admitted = false, blocker = "CONTEXT_CAPACITY_EXCEEDED"
    )

    @Test fun rejectedNativeRoundKeepsProfilePreferenceSeparateFromAdmittedCapacity() {
        val text = measured.presentation().joinToString("\n")
        assertTrue(text.contains("Context: 8192 tokens (verified route)"))
        assertTrue(text.contains("Planned output cap: 446"))
        assertTrue(text.contains("Profile output preference: 16384"))
        assertTrue(text.contains("5867 estimated"))
        assertTrue(text.contains("Rejected before inference: CONTEXT_CAPACITY_EXCEEDED"))
        assertFalse(text.contains("Admitted output cap"))
        assertEquals(measured, Json.decodeFromString<ExecutionRequestDetails>(Json.encodeToString(measured)))
    }

    @Test fun unknownCapacityIsNeverFilledFromAProfilePreference() {
        val text = measured.copy(contextTokens = null, outputTokens = null, capacityProvenance = null, toolMode = ToolExecutionMode.UNKNOWN).presentation().joinToString("\n")
        assertTrue(text.contains("Context: no serving limit was verified"))
        assertTrue(text.contains("Output cap: not observed"))
        assertTrue(text.contains("Tool mode: not observed"))
        assertFalse(text.contains("Context: 16384"))
    }

    @Test fun admissionDoesNotClaimExecutionOrQualification() {
        val text = measured.copy(admitted = true, blocker = null, tokenMeasurement = "SERVING_TOKENIZER", toolMode = ToolExecutionMode.NATIVE).presentation().joinToString("\n")
        assertTrue(text.contains("Admitted output cap: 446"))
        assertTrue(text.contains("5867 measured"))
        assertTrue(text.contains("native schema calls"))
        assertFalse(text.contains("qualified"))
        assertFalse(text.contains("Rejected"))
    }
}
