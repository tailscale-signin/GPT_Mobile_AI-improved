package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayEngineeringRecoveryObserverTest {
    private fun result(status: GatewayObservationPolicy.Status = GatewayObservationPolicy.Status.OBSERVED, interval: Long = 60_000L) = GatewayObservationPolicy.Observation(status, interval)

    @Test fun startupWaitsForRecoveryThenRestoresThePeriodicObserverEvenOffline() = runTest {
        val ready = CompletableDeferred<Unit>()
        var restored = 0
        var reads = 0
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, { ready.await() }, { restored++ }, {
            reads++
            result(GatewayObservationPolicy.Status.IDLE)
        })
        observer.wake()
        runCurrent()
        assertEquals(0, restored)
        ready.complete(Unit)
        runCurrent()
        assertEquals(1, restored)
        assertEquals(0, reads)
        observer.routeChanged(true)
        runCurrent()
        assertEquals(2, restored)
        assertEquals(1, reads)
        advanceTimeBy(3_600_000)
        assertEquals(1, reads)
    }

    @Test fun foregroundReturnWakesTheSameRetainedTaskBeforeItsNextCadence() = runTest {
        val readTimes = mutableListOf<Long>()
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {}, {
            readTimes += testScheduler.currentTime
            result(interval = 300_000)
        })
        observer.routeChanged(true)
        runCurrent()
        advanceTimeBy(1_000)
        observer.wake()
        runCurrent()
        assertEquals(listOf(0L, 1_000L), readTimes)
        advanceTimeBy(299_999)
        runCurrent()
        assertEquals(2, readTimes.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, readTimes.size)
    }

    @Test fun repeatedWakeupsDuringAReadDoNotStartAnotherObserverOrBypassCadence() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {}, {
            reads++
            if (reads == 1) {
                entered.complete(Unit)
                release.await()
            }
            result()
        })
        observer.routeChanged(true)
        entered.await()
        repeat(30) { observer.wake() }
        release.complete(Unit)
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(59_999)
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, reads)
    }

    @Test fun losingTheRouteCancelsOnlyTheReadAndReturningReusesItsCursor() = runTest {
        var cursor = 17
        var reads = 0
        var cancellations = 0
        val observed = mutableListOf<Pair<String, Int>>()
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {}, {
            reads++
            observed += "accepted-original" to cursor
            if (reads == 1) {
                try {
                    awaitCancellation()
                } finally {
                    cancellations++
                }
            }
            cursor++
            result(GatewayObservationPolicy.Status.IDLE)
        })
        observer.routeChanged(true)
        runCurrent()
        observer.routeChanged(false)
        runCurrent()
        assertEquals(1, cancellations)
        assertEquals(17, cursor)
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(1, reads)
        observer.routeChanged(true)
        runCurrent()
        assertEquals(listOf("accepted-original" to 17, "accepted-original" to 17), observed)
        assertEquals(18, cursor)
    }

    @Test fun resourceDeferralsContinueAtTheirOwnCadenceWithoutExhaustingFailureRetries() = runTest {
        var reads = 0
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {}, {
            reads++
            result(GatewayObservationPolicy.Status.DEFERRED, 300_000)
        })
        observer.routeChanged(true)
        runCurrent()
        advanceTimeBy(1_500_001)
        runCurrent()
        assertEquals(6, reads)
    }

    @Test fun repeatedFailuresStopUntilANewWakeWithoutDiscardingSavedWork() = runTest {
        var reads = 0
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {}, {
            reads++
            result(GatewayObservationPolicy.Status.FAILED)
        })
        observer.routeChanged(true)
        runCurrent()
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(3, reads)
        observer.wake()
        runCurrent()
        assertEquals(4, reads)
    }

    @Test fun periodicRegistrationFailureIsRetriedAndAnOfflineWakeCanRepairIt() = runTest {
        var fail = true
        var restores = 0
        var failures = 0
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {
            restores++
            if (fail) error("scheduler unavailable")
        }, { error("offline") }, { failures++ })
        runCurrent()
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(3, failures)
        fail = false
        observer.wake()
        runCurrent()
        assertEquals(4, restores)
    }

    @Test fun processScopeCancellationStopsTheReadAndFurtherWakeups() = runTest {
        val owner = SupervisorJob(backgroundScope.coroutineContext[Job])
        val scope = CoroutineScope(backgroundScope.coroutineContext + owner)
        var reads = 0
        var cancelled = false
        val observer = GatewayEngineeringRecoveryObserver(scope, {}, {}, {
            reads++
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        })
        observer.routeChanged(true)
        runCurrent()
        owner.cancelAndJoin()
        assertTrue(cancelled)
        observer.wake()
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(1, reads)
    }

    @Test fun freshProcessRestoresAcceptedWorkEvenWhenPeriodicRegistrationStalls() = runTest {
        val saved = "gateway-a/original-task" to 17
        val reads = mutableListOf<Pair<String, Int>>()
        var restored = false
        val observer = GatewayEngineeringRecoveryObserver(backgroundScope, {}, {
            if (!restored) awaitCancellation()
        }, {
            reads += saved
            result(GatewayObservationPolicy.Status.IDLE)
        })
        observer.routeChanged(true)
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(listOf(saved), reads)
        restored = true
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(listOf(saved, saved), reads)
        advanceTimeBy(300_000)
        assertEquals(2, reads.size)
    }
}
