package dev.chungjungsoo.gptmobile.data.localruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceHardwareStateTest {
    private val normal = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)

    @Test fun missingReadingsNeverImplyFullBatteryChargingOrNormalTemperature() {
        val missing = DeviceHardwareState()
        assertEquals(DeviceThermalState.UNKNOWN, missing.thermalState)
        assertNull(missing.batteryPct)
        assertNull(missing.isCharging)
        assertNull(missing.isPowerSaveMode)
        assertEquals(4, missing.unavailableReadings.size)
        assertFalse(missing.allowsOptionalWork)
        assertFalse(missing.summary().contains("100%"))
        assertTrue(missing.summary().contains("charging unknown"))
    }

    @Test fun eachMissingSensorDefersOptionalWorkWithoutChangingPromptSemantics() {
        assertTrue(normal.allowsOptionalWork)
        for (state in listOf(normal.copy(thermalState = DeviceThermalState.UNKNOWN), normal.copy(batteryPct = null), normal.copy(isCharging = null), normal.copy(isPowerSaveMode = null))) {
            assertFalse(state.telemetryAvailable)
            assertFalse(state.allowsOptionalWork)
            val policy = deviceThrottlingPolicy(state, true)
            assertEquals(33L, policy.streamPublishIntervalMillis)
            assertNull(policy.maxTokensClamp)
            assertEquals(1f, policy.topKReductionRatio, 0f)
        }
    }

    @Test fun observedLowBatteryCannotBeExcusedByUnknownChargingState() {
        val low = normal.copy(batteryPct = 10, isCharging = null)
        assertTrue(low.isThrottlingRequired)
        assertFalse(low.allowsOptionalWork)
        assertFalse(normal.copy(batteryPct = 10, isCharging = true).isThrottlingRequired)
    }

    @Test fun invalidBatteryReadingsRemainUnknownWithoutOverflow() {
        assertNull(observedBatteryPercent(-1, 100))
        assertNull(observedBatteryPercent(10, 0))
        assertNull(observedBatteryPercent(101, 100))
        assertEquals(100, observedBatteryPercent(Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(0, observedBatteryPercent(0, 100))
    }
}
