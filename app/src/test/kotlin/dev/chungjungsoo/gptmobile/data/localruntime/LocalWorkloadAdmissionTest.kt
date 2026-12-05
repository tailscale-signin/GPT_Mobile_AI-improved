package dev.chungjungsoo.gptmobile.data.localruntime

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalWorkloadAdmissionTest {
    private val observedNormal = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)

    @Test fun `unknown sensors defer helpers and resume only after stable readings`() {
        var now = 0L
        val admission = LocalWorkloadAdmission { now }
        val missing = requireNotNull(admission.evaluate(DeviceHardwareState(), 1_000, 100, 100, true))
        org.junit.Assert.assertEquals(LocalAdmissionReason.TELEMETRY_UNAVAILABLE, missing.reason)
        assertNull(admission.evaluate(DeviceHardwareState(), 1_000, 100, 100, false))
        val recovered = requireNotNull(admission.evaluate(observedNormal, 1_000, 100, 100, true))
        org.junit.Assert.assertEquals(LocalAdmissionReason.TELEMETRY_UNAVAILABLE, recovered.recoveryCause)
        now = 30_000
        assertNull(admission.evaluate(observedNormal, 1_000, 100, 100, true))
    }

    @Test fun `unknown memory defers optional work without changing explicit inference`() {
        var now = 0L
        val admission = LocalWorkloadAdmission { now }
        assertNull(admission.evaluate(observedNormal, 1_000, 100, 100, true))

        val missing = requireNotNull(admission.evaluate(observedNormal, null, 100, 100, true))
        org.junit.Assert.assertEquals(LocalAdmissionReason.TELEMETRY_UNAVAILABLE, missing.reason)
        org.junit.Assert.assertTrue(missing.message.contains("available memory"))
        assertNull(admission.evaluate(observedNormal, null, 100, 100, false))

        val recovered = requireNotNull(admission.evaluate(observedNormal, 1_000, 100, 100, true))
        org.junit.Assert.assertEquals(LocalAdmissionReason.RECOVERING, recovered.reason)
        org.junit.Assert.assertEquals(LocalAdmissionReason.TELEMETRY_UNAVAILABLE, recovered.recoveryCause)
        now = 30_000
        assertNull(admission.evaluate(observedNormal, 1_000, 100, 100, true))
    }

    @Test fun `helpers recover after stable headroom and yield immediately under pressure`() {
        var now = 0L
        val admission = LocalWorkloadAdmission { now }
        val normal = observedNormal
        assertNull(admission.rejection(normal, 1000, 100, 100, true))
        now = 30_000
        assertNull(admission.rejection(normal, 1000, 100, 100, true))
        assertNotNull(admission.rejection(normal.copy(thermalState = DeviceThermalState.MODERATE), 1000, 100, 100, true))
        assertNotNull(admission.rejection(normal, 1000, 100, 100, true))
        assertNull(admission.rejection(normal, 1000, 100, 100, false))
        now = 59_999
        assertNotNull(admission.rejection(normal, 1000, 100, 100, true))
        now = 60_000
        assertNull(admission.rejection(normal, 1000, 100, 100, true))
    }

    @Test fun `low memory and severe heat reject work without mutating budgets`() {
        val admission = LocalWorkloadAdmission { 0L }
        assertNotNull(admission.rejection(observedNormal, 199, 100, 100, false))
        assertNotNull(admission.rejection(DeviceHardwareState(thermalState = DeviceThermalState.SEVERE), 1000, 100, 100, false))
    }

    @Test fun `documented log values reject with four GB reserve but admit with recommended default`() {
        val admission = LocalWorkloadAdmission { 0L }
        val required = 4_123_590_656L
        val available = 6_505_603_072L
        val fourGiB = 4_294_967_296L
        val default = 768L * 1024 * 1024

        assertNotNull(admission.rejection(observedNormal, available, required, fourGiB, false))
        assertNull(admission.rejection(observedNormal, available, required, default, false))
    }

    @Test fun `recovery records original pressure cause and remaining time`() {
        var now = 0L
        val admission = LocalWorkloadAdmission { now }
        admission.evaluate(observedNormal.copy(isPowerSaveMode = true), 1000, 100, 100, true)
        val recovering = requireNotNull(admission.evaluate(observedNormal, 1000, 100, 100, true))
        org.junit.Assert.assertEquals(LocalAdmissionReason.PRESSURE, recovering.recoveryCause)
        org.junit.Assert.assertEquals(30_000L, recovering.remainingMillis)
        org.junit.Assert.assertTrue(recovering.message.contains("Battery Saver"))
        now = 12_000
        org.junit.Assert.assertEquals(18_000L, admission.evaluate(observedNormal, 1000, 100, 100, true)?.remainingMillis)
        now = 30_000
        assertNull(admission.evaluate(observedNormal, 1000, 100, 100, true))
    }
}
