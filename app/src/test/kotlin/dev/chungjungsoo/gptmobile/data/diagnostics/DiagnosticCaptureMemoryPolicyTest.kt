package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticCaptureMemoryPolicyTest {
    private val mib = 1024L * 1024
    private fun memory(max: Long, free: Long) = DiagnosticExportMemory(1, max * mib, max * mib, (max - free) * mib, free * mib)

    @Test fun constrainedHeapSwitchesBeforeTheOldThirtyTwoMebibyteThreshold() {
        assertTrue(DiagnosticCaptureMemoryPolicy.reduced(false, memory(256, 48)))
        assertTrue(DiagnosticCaptureMemoryPolicy.reduced(false, memory(256, 16)))
        assertFalse(DiagnosticCaptureMemoryPolicy.reduced(false, memory(256, 128)))
        assertTrue(DiagnosticCaptureMemoryPolicy.reduced(true, memory(512, 400)))
    }

    @Test fun healthySmallHeapUsesOneRowWithoutReducingTheFullCaptureLimits() {
        val healthy = memory(256, 200)
        val reduced = DiagnosticCaptureMemoryPolicy.reduced(false, healthy)
        assertFalse(reduced)
        assertTrue(DiagnosticCaptureMemoryPolicy.cooperative(healthy, reduced))
        assertFalse(DiagnosticCaptureMemoryPolicy.cooperative(memory(1024, 900), false))
    }

    @Test fun inFlightPressureUsesAHeapRelativeSoftFloorWithoutChangingHardAdmission() {
        assertFalse(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(256, 128), 4 * mib))
        assertFalse(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(256, 64), 4 * mib))
        assertTrue(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(256, 63), 4 * mib))
        assertTrue(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(256, 15), mib))
        assertFalse(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(1024, 96), 4 * mib))
        assertTrue(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(1024, 95), 4 * mib))
        assertTrue(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(64, 20), 16 * mib))
        assertFalse(DiagnosticCaptureMemoryPolicy.constrainSourceReads(memory(64, 24), 16 * mib))
    }

    @Test fun constrainedKnownRowsStreamWithoutChangingHealthyWorkspaceBehavior() {
        assertTrue(DiagnosticCaptureMemoryPolicy.streamKnownRow("workspace_records", 4096, 0, 2048, false))
        assertFalse(DiagnosticCaptureMemoryPolicy.streamKnownRow("messages", 4096, 0, 2048, false))
        assertTrue(DiagnosticCaptureMemoryPolicy.streamKnownRow("messages", 4096, 0, 2048, true))
        assertTrue(DiagnosticCaptureMemoryPolicy.streamKnownRow("agent_runs", 128, 4096, 2048, true))
        assertFalse(DiagnosticCaptureMemoryPolicy.streamKnownRow("messages", 1024, 0, 2048, true))
        assertFalse(DiagnosticCaptureMemoryPolicy.streamKnownRow("messages", 4096, 0, 1024, true))
    }
}
