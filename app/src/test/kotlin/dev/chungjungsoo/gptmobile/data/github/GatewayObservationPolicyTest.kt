package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayObservationPolicyTest {
    private val healthy = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)

    @Test fun exhaustedPhonePollingRetainsServerCheckpoint() {
        for (attempt in 0..2) assertEquals(GatewayObservationPolicy.Next.RETRY, GatewayObservationPolicy.next(false, attempt))
        for (attempt in 3..10) assertEquals(GatewayObservationPolicy.Next.KEEP_CHECKPOINT, GatewayObservationPolicy.next(false, attempt))
        assertEquals(GatewayObservationPolicy.Next.OBSERVED, GatewayObservationPolicy.next(true, 10))
    }

    @Test fun healthyObservationHasABoundedNormalCadence() {
        val decision = GatewayObservationPolicy.evaluate(true, false, healthy)
        assertTrue(decision.allowed)
        assertEquals(60_000L, decision.nextCheckMillis)
        assertEquals(16, decision.maxJobs)
        assertEquals(2, decision.maxPages)
        assertEquals(45_000L, decision.sliceMillis)
    }

    @Test fun meteringBatterySaverAndModeratePressureKeepSmallStatusReads() {
        val decisions = listOf(
            GatewayObservationPolicy.evaluate(true, true, healthy),
            GatewayObservationPolicy.evaluate(true, false, healthy.copy(isPowerSaveMode = true)),
            GatewayObservationPolicy.evaluate(true, false, healthy.copy(batteryPct = 10)),
            GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalState = DeviceThermalState.MODERATE))
        )
        decisions.forEach {
            assertTrue(it.allowed)
            assertEquals(300_000L, it.nextCheckMillis)
            assertEquals(4, it.maxJobs)
            assertEquals(1, it.maxPages)
            assertEquals(15_000L, it.sliceMillis)
        }
    }

    @Test fun missingSensorsAndMeteringNeverSelectTheHealthyCadence() {
        assertEquals(GatewayObservationPolicy.Reason.HARDWARE_UNKNOWN, GatewayObservationPolicy.evaluate(true, false, DeviceHardwareState()).reason)
        val metering = GatewayObservationPolicy.evaluate(true, null, healthy)
        assertEquals(GatewayObservationPolicy.Reason.METERING_UNKNOWN, metering.reason)
        assertEquals(300_000L, metering.nextCheckMillis)
    }

    @Test fun unavailableRouteAndCriticalPressureDeferPassiveTransfers() {
        val decisions = listOf(
            GatewayObservationPolicy.evaluate(false, false, healthy),
            GatewayObservationPolicy.evaluate(null, false, healthy),
            GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalState = DeviceThermalState.SEVERE)),
            GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalHeadroom = 1f)),
            GatewayObservationPolicy.evaluate(true, false, healthy.copy(batteryPct = 5))
        )
        decisions.forEach {
            assertFalse(it.allowed)
            assertEquals(0, it.maxJobs)
            assertEquals(0, it.maxPages)
        }
        assertTrue(GatewayObservationPolicy.evaluate(true, false, healthy.copy(batteryPct = 5, isCharging = true)).allowed)
    }

    @Test fun resourceDeferralsDoNotRequestTransportRetries() {
        for (attempt in 0..10) {
            assertEquals(GatewayObservationPolicy.Next.KEEP_CHECKPOINT, GatewayObservationPolicy.next(GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.FOREGROUND_ACTIVE), attempt))
            assertEquals(GatewayObservationPolicy.Next.OBSERVED, GatewayObservationPolicy.next(GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.IDLE, 60_000), attempt))
        }
        assertEquals(GatewayObservationPolicy.Next.RETRY, GatewayObservationPolicy.next(GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.FAILED, 60_000), 0))
    }

    @Test fun visibleCadencePreservesHealthyResponsivenessAndConservesAutomaticRefreshes() {
        val observed = GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, 60_000)
        assertEquals(5_000L, GatewayObservationPolicy.visibleInterval(observed, true))
        assertEquals(30_000L, GatewayObservationPolicy.visibleInterval(observed, false))
        val conserving = observed.copy(reason = GatewayObservationPolicy.Reason.BATTERY_SAVER)
        assertEquals(30_000L, GatewayObservationPolicy.visibleInterval(conserving, true))
        assertEquals(60_000L, GatewayObservationPolicy.visibleInterval(conserving, false))
        assertEquals(60_000L, GatewayObservationPolicy.visibleInterval(GatewayObservationPolicy.deferred(GatewayObservationPolicy.Reason.NETWORK_UNAVAILABLE), true))
    }

    @Test fun acceptedPausedCadenceStaysIdleAfterControlEligibilityExpires() {
        val pause = GatewayEngineeringPause(
            schema = "gateway.engineering-pause.v1", status = "PAUSED", pauseId = "pause_" + "a".repeat(32),
            jobId = "eng_" + "b".repeat(32), requestId = "original", repository = "owner/repo", branch = "work",
            taskScope = "implement", checkpointRevision = 4, requestRevision = 3, requestedAt = 100.0,
            confirmedRevision = 4, confirmedAt = 101.0, phase = "IMPLEMENT", headSha = "c".repeat(40)
        )
        val snapshot = GatewayEngineeringControlPolicy.Snapshot(
            pause.jobId, pause.requestId, pause.repository, pause.branch, pause.taskScope, "IMPLEMENT", 4,
            pause.headSha, acceptedOwner = true, supported = true, deadline = 200.0, observedAt = 101.0,
            pause = pause, observationAgeMillis = 30_001L
        )
        val controls = GatewayEngineeringControlPolicy.present(snapshot)
        assertEquals(GatewayEngineeringControlPolicy.Status.PAUSED, controls.status)
        assertFalse(controls.isCurrent)
        assertFalse(controls.canResume)
        assertFalse(GatewayObservationPolicy.isActiveState(snapshot.state, snapshot.acceptedOwner, controls.status))
        assertTrue(GatewayObservationPolicy.isActiveState(snapshot.state, false, controls.status))
        val requested = GatewayEngineeringControlPolicy.present(snapshot.copy(pause = pause.copy(status = "REQUESTED", confirmedRevision = null, confirmedAt = null)))
        assertFalse(requested.isCurrent)
        assertTrue(GatewayObservationPolicy.isActiveState("NEEDS_INPUT", true, requested.status))
        val unconfirmed = GatewayEngineeringControlPolicy.present(snapshot.copy(pause = pause.copy(headSha = "d".repeat(40))))
        assertEquals(GatewayEngineeringControlPolicy.Status.UNCONFIRMED, unconfirmed.status)
        assertTrue(GatewayObservationPolicy.isActiveState("NEEDS_INPUT", true, unconfirmed.status))
        assertFalse(GatewayObservationPolicy.isActiveState("COMPLETED", true, requested.status))
    }

    @Test fun lowHeapDefersBackgroundTransfersAndResumesAfterRecovery() {
        val mib = 1024L * 1024
        assertTrue(GatewayObservationPolicy.lowHeap(256 * mib, 256 * mib, 8 * mib))
        assertFalse(GatewayObservationPolicy.lowHeap(256 * mib, 128 * mib, 8 * mib))
        val decision = GatewayObservationPolicy.evaluate(true, false, healthy, lowMemory = true)
        assertEquals(GatewayObservationPolicy.Reason.DEVICE_PRESSURE, decision.reason)
        assertEquals(0, decision.maxPages)
        assertTrue(GatewayObservationPolicy.evaluate(true, false, healthy, lowMemory = false).allowed)
    }
}
