package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionRecoveryGuidanceTest {
    @Test fun capacityAndMissingRouteRequireSettingsWithoutClaimingRetryIsSafe() {
        for (code in listOf("CONTINUATION_CONTEXT_CAPACITY", "GITHUB_TOOL_CONTEXT_BUDGET", "GATEWAY_REQUIRED_GATEWAY_UNSELECTED")) {
            assertEquals(ExecutionRecoveryGuidance.Action.SETTINGS, ExecutionRecoveryGuidance.from(code)?.action)
        }
    }

    @Test fun uncertainWriteCannotBecomeGenericRetry() {
        for (code in listOf("UNKNOWN_WRITE_RESULT", "EXECUTION_OPERATION_UNKNOWN_OUTCOME", "GATEWAY_ADMISSION_UNCONFIRMED")) {
            val advice = requireNotNull(ExecutionRecoveryGuidance.from(null, "$code: retained task"))
            assertEquals(ExecutionRecoveryGuidance.Action.RECONCILE_ORIGINAL, advice.action)
            assertTrue(advice.explanation.contains("before retrying a write"))
        }
    }

    @Test fun missingBaselineAndSavedPageRetainTheirDifferentRecoveryActions() {
        assertEquals(ExecutionRecoveryGuidance.Action.REVIEW_BASELINE, ExecutionRecoveryGuidance.from("REVIEW_INPUT_REQUIRED")?.action)
        assertEquals(ExecutionRecoveryGuidance.Action.INSPECT_CHECKPOINT, ExecutionRecoveryGuidance.from("GITHUB_SAVED_PAGE_BODY_MISMATCH")?.action)
        assertEquals(ExecutionRecoveryGuidance.Action.INSPECT_CHECKPOINT, ExecutionRecoveryGuidance.from("REPLAY_EVIDENCE_REQUIRED")?.action)
        assertEquals(ExecutionRecoveryGuidance.Action.INSPECT_CHECKPOINT, ExecutionRecoveryGuidance.from(null, "SAVED_PAGE_DELIVERY_MISMATCH")?.action)
        assertNull(ExecutionRecoveryGuidance.from("UNRELATED_ERROR", "network seems slow"))
        assertNull(ExecutionRecoveryGuidance.from("DNS_RESOLUTION_FAILED", "Connection failed; GITHUB_TOOL_CONTEXT_BUDGET is an unrelated quoted code"))
    }
}
