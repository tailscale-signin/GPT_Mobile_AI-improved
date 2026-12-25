package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayVisibleObservationCadenceTest {
    private val healthy = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)
    private var decision = GatewayObservationPolicy.evaluate(true, false, healthy)
    private var clock = 0L
    private var reads = 0
    private val cadence = GatewayVisibleObservationCadence({ decision }, { clock })
    private suspend fun observe(chat: Int = 1, conversation: Boolean = false) = cadence.observe(chat, active = true, conversation = conversation) {
        reads++
        GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, decision.nextCheckMillis, decision.reason)
    }

    @Test fun repeatedVisibleCallersCannotBypassConservingCadence() = runTest {
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        observe()
        clock = 5_000
        val skipped = observe()
        assertEquals(GatewayObservationPolicy.Reason.CADENCE, skipped.reason)
        assertEquals(25_000L, GatewayObservationPolicy.visibleInterval(skipped, true))
        assertEquals(1, reads)
        clock = 30_000
        observe()
        assertEquals(2, reads)
    }

    @Test fun recoveringResourcesUseTheCurrentCadenceWithoutAStickyOldDeferral() = runTest {
        decision = GatewayObservationPolicy.evaluate(true, false, healthy.copy(isPowerSaveMode = true))
        observe()
        clock = 5_000
        decision = GatewayObservationPolicy.evaluate(true, false, healthy)
        observe()
        assertEquals(2, reads)
        decision = GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalState = DeviceThermalState.SEVERE))
        clock = 60_000
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, observe().status)
        assertEquals(2, reads)
    }

    @Test fun transcriptAndWorkspaceFollowUpsDoNotStarveEachOther() = runTest {
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        observe(conversation = true)
        observe(conversation = false)
        repeat(10) {
            observe(conversation = true)
            observe(conversation = false)
        }
        assertEquals(2, reads)
        observe(chat = 2)
        assertEquals(3, reads)
    }

    @Test fun simultaneousObserversAndLifecycleCancellationRetainOneOwner() = runTest {
        val entered = CompletableDeferred<Unit>()
        val first = async {
            cadence.observe(1, true) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        assertEquals(GatewayObservationPolicy.Reason.OBSERVER_ACTIVE, observe().reason)
        assertEquals(0, reads)
        first.cancelAndJoin()
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, observe().status)
        assertEquals(1, reads)
    }

    @Test fun failedSlicesKeepTheirErrorAndDoNotRetryAtHealthyFiveSecondCadence() = runTest {
        val failure = java.io.IOException("saved route unavailable")
        val failed = cadence.observe(1, true) { throw failure }
        assertSame(failure, failed.failure)
        clock = 5_000
        assertEquals(GatewayObservationPolicy.Reason.CADENCE, observe().reason)
        assertEquals(0, reads)
        clock = 30_000
        observe()
        assertEquals(1, reads)
    }

    @Test fun manualControlDoesNotJoinOrWaitForTheAutomaticCadence() = runTest {
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        val access = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val entered = CompletableDeferred<Unit>()
        val automatic = async {
            cadence.observe(1, true) {
                access.observe("saved-command") {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                GatewayObservationPolicy.Observation(GatewayObservationPolicy.Status.OBSERVED, 300_000, decision.reason)
            }
        }
        entered.await()
        var manual = false
        access.control("saved-command") { manual = true }
        runCurrent()
        automatic.await()
        assertTrue(manual)
        assertEquals(GatewayObservationPolicy.Reason.CADENCE, observe().reason)
    }
}
