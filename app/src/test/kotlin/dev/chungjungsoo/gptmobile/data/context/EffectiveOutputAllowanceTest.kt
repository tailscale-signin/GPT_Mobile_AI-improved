package dev.chungjungsoo.gptmobile.data.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectiveOutputAllowanceTest {
    private val measurement = RequestMeasurement(100, 256, TokenMeasurementKind.UTF8_ESTIMATE)

    @Test fun capturedTaskResumeCannotDispatchThe192TokenRemainderAsAUsefulTaskTurn() {
        val captured = RequestMeasurement(4352, 1088, TokenMeasurementKind.UTF8_ESTIMATE)
        assertEquals(192L, EffectiveOutputAllowance.resolve(1310, null, 5632, captured).tokens)
        for (minimum in listOf(512L, 1024L)) {
            val failure = assertThrows(RequestCapacityException::class.java) {
                EffectiveOutputAllowance.resolve(1310, null, 5632, captured, minimum)
            }
            assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.code)
            assertEquals(minimum, failure.outputTokens)
            assertEquals(4352L, failure.promptTokens)
            assertEquals(1088L, failure.safetyTokens)
        }
    }

    @Test fun usefulMinimumHonorsDeliberateUserAndProviderCeilings() {
        assertEquals(128L, EffectiveOutputAllowance.resolve(128, null, 5632, measurement, 1024).tokens)
        assertEquals(256L, EffectiveOutputAllowance.resolve(1310, 256, 5632, measurement, 1024).tokens)
        assertEquals(1024L, EffectiveOutputAllowance.resolve(1310, null, 1380, measurement, 1024).tokens)
    }

    @Test fun absentAndUnlimitedCapsGetPositiveAdaptiveDefaults() {
        for (requested in listOf(null, 0L, -1L)) {
            val decision = EffectiveOutputAllowance.resolve(requested, 131072, null, measurement)
            assertEquals(4096L, decision.tokens)
            assertEquals("adaptive_default", decision.source)
        }
        assertEquals(4096L, EffectiveOutputAllowance.resolve(null, null, null, measurement).tokens)
    }

    @Test fun routeCeilingAndContextHeadroomBoundExplicitWriting() {
        assertEquals(1000L, EffectiveOutputAllowance.resolve(16000, 1000, null, measurement).tokens)
        assertEquals(644L, EffectiveOutputAllowance.resolve(16000, null, 1000, measurement).tokens)
        assertEquals(16000L, EffectiveOutputAllowance.resolve(16000, null, 20000, measurement).tokens)
        assertTrue(runCatching { EffectiveOutputAllowance.resolve(null, null, 356, measurement) }.isFailure)
    }

    @Test fun finiteCapacityAcceptsResolvedUnlimitedWithoutDroppingInput() {
        val runtime = RuntimeFingerprint("profile", "route", "credential", "model", "model", "runtime", "template", "allocation")
        val capacity = CapacitySnapshot(runtime, 10000, outputTokens = 2048)
        val allowance = EffectiveOutputAllowance.resolve(0, capacity.outputTokens, capacity.contextTokens, measurement)
        val request = RequestAdmission.prepare("complete input", "primary", capacity, measurement, allowance.tokens, "consent")
        assertEquals("complete input", request.dispatchPayload(runtime, "consent"))
        assertEquals(2048L, request.receipt.outputTokens)
    }
}
