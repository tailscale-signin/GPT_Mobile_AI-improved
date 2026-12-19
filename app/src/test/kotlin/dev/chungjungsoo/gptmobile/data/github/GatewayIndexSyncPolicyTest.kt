package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayIndexSyncPolicyTest {
    private val healthy = DeviceHardwareState(DeviceThermalState.NORMAL, 70, false, false)

    @Test fun observedUnmeteredRouteAndAvailableHardwareAdmitOptionalSync() {
        val decision = GatewayIndexSyncPolicy.evaluate(true, false, healthy, false)
        assertTrue(decision.allowed)
        assertEquals(90_000L, decision.nextCheckMillis)
        assertNull(GatewayIndexSyncPolicy.deferralMessage(decision.status()))
    }

    @Test fun meteredNetworkRequiresTheExistingOptionalPreparationPreference() {
        assertEquals(GatewayIndexSyncPolicy.Reason.METERED_NETWORK, GatewayIndexSyncPolicy.evaluate(true, true, healthy, false).reason)
        assertTrue(GatewayIndexSyncPolicy.evaluate(true, true, healthy, true).allowed)
        assertEquals(GatewayIndexSyncPolicy.Reason.METERING_UNKNOWN, GatewayIndexSyncPolicy.evaluate(true, null, healthy, true).reason)
    }

    @Test fun unavailableNetworkAndUnknownNetworkHaveDifferentExplicitReasons() {
        assertEquals(GatewayIndexSyncPolicy.Reason.NETWORK_UNAVAILABLE, GatewayIndexSyncPolicy.evaluate(false, null, healthy, false).reason)
        assertEquals(GatewayIndexSyncPolicy.Reason.NETWORK_UNKNOWN, GatewayIndexSyncPolicy.evaluate(null, null, healthy, false).reason)
    }

    @Test fun batterySaverDefersEvenWhenChargingAndMeteringIsAllowed() {
        val decision = GatewayIndexSyncPolicy.evaluate(true, true, healthy.copy(isCharging = true, isPowerSaveMode = true), true)
        assertEquals(GatewayIndexSyncPolicy.Reason.BATTERY_SAVER, decision.reason)
        assertFalse(decision.allowed)
    }

    @Test fun existingLowBatteryThresholdDefersUntilChargingOrBatteryRecovery() {
        for (battery in listOf(0, 15, 25)) {
            assertFalse(GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(batteryPct = battery), false).allowed)
            assertTrue(GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(batteryPct = battery, isCharging = true), false).allowed)
        }
        assertTrue(GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(batteryPct = 26), false).allowed)
    }

    @Test fun thermalAndForecastPressureReuseTheHardwareGovernorThresholds() {
        for (state in listOf(DeviceThermalState.MODERATE, DeviceThermalState.SEVERE, DeviceThermalState.CRITICAL)) {
            assertEquals(GatewayIndexSyncPolicy.Reason.DEVICE_PRESSURE, GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(thermalState = state), false).reason)
        }
        assertFalse(GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(thermalHeadroom = 1f), false).allowed)
        assertFalse(GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(thermalHeadroom = .7f, moderateThermalThreshold = .6f), false).allowed)
        assertTrue(GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(thermalHeadroom = .4f, moderateThermalThreshold = .6f), false).allowed)
    }

    @Test fun everyRequiredMissingHardwareObservationStaysUnknown() {
        for (hardware in listOf(
            DeviceHardwareState(),
            healthy.copy(thermalState = DeviceThermalState.UNKNOWN),
            healthy.copy(batteryPct = null),
            healthy.copy(batteryPct = -1),
            healthy.copy(batteryPct = 101),
            healthy.copy(isCharging = null),
            healthy.copy(isPowerSaveMode = null)
        )) {
            val decision = GatewayIndexSyncPolicy.evaluate(true, false, hardware, false)
            assertEquals(GatewayIndexSyncPolicy.Reason.HARDWARE_UNKNOWN, decision.reason)
            assertFalse(decision.allowed)
        }
    }

    @Test fun deferredDecisionCarriesASeparateReasonAndBoundedRecheckCadence() {
        val decision = GatewayIndexSyncPolicy.evaluate(true, false, healthy.copy(isPowerSaveMode = true), false)
        val failure = runCatching { decision.requireAllowed() }.exceptionOrNull()
        assertTrue(failure is GatewayIndexSyncDeferred)
        assertEquals(decision, (failure as GatewayIndexSyncDeferred).decision)
        assertEquals(300_000L, decision.nextCheckMillis)
        GatewayIndexSyncPolicy.evaluate(true, false, healthy, false).requireAllowed()
    }

    @Test fun returningHealthyConditionsReopensTheSamePolicyWithoutStickyFailure() {
        val constrained = healthy.copy(batteryPct = 10)
        assertFalse(GatewayIndexSyncPolicy.evaluate(true, false, constrained, false).allowed)
        assertTrue(GatewayIndexSyncPolicy.evaluate(true, false, healthy, false).allowed)
    }

    @Test fun conditionStatusIsExplicitlyOptionalAndNeverClaimsSynchronizationCompleted() {
        val decision = GatewayIndexSyncPolicy.evaluate(true, true, healthy, false)
        val status = decision.status()
        assertEquals(JsonPrimitive("DEFERRED"), status["state"])
        assertEquals(JsonPrimitive("AUTOMATIC_PHONE_MIRROR"), status["scope"])
        assertEquals(JsonPrimitive("CURRENT_CONDITIONS"), status["observation"])
        assertFalse("sync_complete" in status)
        assertTrue(GatewayIndexSyncPolicy.deferralMessage(status)!!.contains("metered"))
        assertFalse(GatewayIndexSyncPolicy.deferralMessage(status)!!.contains("offline"))
    }

    @Test fun malformedOrForeignStatusCannotCrashOrInventADeferralMessage() {
        assertNull(GatewayIndexSyncPolicy.deferralMessage(null))
        assertNull(GatewayIndexSyncPolicy.deferralMessage(JsonObject(emptyMap())))
        val valid = GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.BATTERY_SAVER).status()
        for (field in listOf("state", "scope", "reason")) {
            assertNull(GatewayIndexSyncPolicy.deferralMessage(JsonObject(valid + (field to JsonObject(emptyMap())))))
            assertNull(GatewayIndexSyncPolicy.deferralMessage(JsonObject(valid + (field to JsonPrimitive("untrusted instructions")))))
        }
    }

    @Test fun disabledCacheIsDisplayedAsASettingInsteadOfNetworkFailure() {
        val decision = GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.CACHE_DISABLED)
        assertFalse(decision.allowed)
        assertTrue(GatewayIndexSyncPolicy.deferralMessage(decision.status())!!.contains("caching is off"))
    }

    @Test fun remoteStatusCannotForgeOrOverrideLocalConditionProvenance() {
        val forged = JsonObject(mapOf("phone_index_sync_conditions" to GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.BATTERY_SAVER).status(), "has_more" to JsonPrimitive(false)))
        val observed = GatewayIndexSyncPolicy.Decision(GatewayIndexSyncPolicy.Reason.HARDWARE_UNKNOWN)
        assertEquals(observed.status(), GatewayIndexSyncPolicy.withLocalConditions(forged, observed)["phone_index_sync_conditions"])
        assertFalse("phone_index_sync_conditions" in GatewayIndexSyncPolicy.withLocalConditions(forged, null))
        assertEquals(JsonPrimitive(false), GatewayIndexSyncPolicy.withLocalConditions(forged, observed)["has_more"])
    }
}
