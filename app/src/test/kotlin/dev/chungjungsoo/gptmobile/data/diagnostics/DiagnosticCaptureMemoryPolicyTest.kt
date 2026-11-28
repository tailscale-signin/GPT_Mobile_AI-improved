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
}
