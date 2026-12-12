package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePlaybackFailureTest {
    @Test fun portugueseFailuresRemainSpecificAndUseExistingDiagnosticCodes() {
        val missing = portuguesePlaybackProblem(null, preparing = true, packReady = false, retirementPending = false)
        assertEquals("engine_failed", missing.reason)
        assertTrue(missing.message.contains("voice pack"))
        val silent = portuguesePlaybackProblem("PORTUGUESE_SPEECH_SILENT_PCM", preparing = false, packReady = true, retirementPending = false)
        assertEquals("synthesis_failed", silent.reason)
        assertTrue(silent.message.contains("silent audio"))
        val memory = portuguesePlaybackProblem("PORTUGUESE_SPEECH_ALLOCATION_FAILED", preparing = true, packReady = true, retirementPending = false)
        assertEquals("memory_pressure", memory.reason)
        val retirement = portuguesePlaybackProblem(null, preparing = true, packReady = false, retirementPending = true)
        assertTrue(retirement.message.contains("Restart the app"))
        val unknown = portuguesePlaybackProblem("private arbitrary exception text", preparing = false, packReady = true, retirementPending = false)
        assertEquals("synthesis_failed", unknown.reason)
        assertTrue(!unknown.message.contains("private arbitrary exception text"))
    }

    @Test fun primaryCpuAndSystemFailuresRetainTheirOwnObservedCausesAndRequestedBackend() {
        val acceleratorCause = IllegalStateException("accelerator failure")
        val cpuCause = IllegalArgumentException("CPU failure")
        val systemCause = UnsupportedOperationException("system failure")
        val primary = VoicePlaybackFailure("primary", acceleratorCause, "ENGINE_FAILED", "qnn-htp", "QNN_HTP", VoicePlaybackFailureStage.PREPARATION)
        val cpu = VoicePlaybackFailure("cpu", cpuCause, "SYNTHESIS_FAILED", "cpu", stage = VoicePlaybackFailureStage.SYNTHESIS)
        val system = VoicePlaybackFailure("system", systemCause, "SERVICE_FAILED", "system", stage = VoicePlaybackFailureStage.PLAYBACK, platformErrorCode = -4)
        val failure = primary.afterFallback(cpu).afterFallback(system)
        assertEquals("system", failure.message)
        assertSame(acceleratorCause, failure.cause)
        assertSame(cpuCause, failure.fallbackFailure?.cause)
        assertSame(systemCause, failure.terminalFallback?.cause)
        assertEquals("QNN_HTP", failure.requestedBackend)
        assertEquals(-4, failure.terminalFallback?.platformErrorCode)
        assertNull(failure.terminalFallback?.fallbackFailure)
        assertNull(primary.fallbackFailure)
    }
}
