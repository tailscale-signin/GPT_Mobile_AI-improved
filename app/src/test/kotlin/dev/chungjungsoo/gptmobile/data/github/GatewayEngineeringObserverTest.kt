package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState
import dev.chungjungsoo.gptmobile.data.localruntime.DeviceThermalState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayEngineeringObserverTest {
    private val healthy = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)
    private var decision = GatewayObservationPolicy.evaluate(true, false, healthy)
    private var pending = (1..20).map { "original-$it" }
    private val attempts = mutableMapOf<String, Long>()
    private var clock = 1L
    private val reads = mutableListOf<Pair<String, Int>>()

    private fun observer(read: suspend (String, Int) -> Unit = { id, pages -> reads += id to pages }) = GatewayEngineeringObserver(
        conditions = { decision },
        pendingRequests = { pending },
        select = { requests, limit -> GatewayObserverPolling.select(requests, attempts, limit) },
        observe = read,
        attempted = { id -> GatewayObserverPolling.record(attempts, id, clock++) }
    )

    @Test fun resourceBudgetsBoundExistingRequestIdsAndContinuationPages() = runTest {
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        val result = observer().synchronize()
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, result.status)
        assertEquals(4, reads.size)
        assertTrue(reads.all { it.first in pending && it.second == 1 })
        assertEquals(300_000L, result.nextCheckMillis)
        assertEquals(reads.map { it.first }.toSet(), attempts.keys)
    }

    @Test fun simultaneousPeriodicAndProcessObserversShareOneInflightSlice() = runTest {
        pending = listOf("original")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val observer = observer { id, pages ->
            reads += id to pages
            entered.complete(Unit)
            release.await()
        }
        val first = async { observer.synchronize() }
        entered.await()
        val second = observer.synchronize()
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, second.status)
        assertEquals(GatewayObservationPolicy.Reason.OBSERVER_ACTIVE, second.reason)
        assertEquals(1, reads.size)
        release.complete(Unit)
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, first.await().status)
    }

    @Test fun resourceChangeKeepsTheReceivedCheckpointAndDefersTheNextJob() = runTest {
        pending = listOf("first", "second")
        val cursors = mutableMapOf("first" to 7, "second" to 11)
        val result = observer { id, pages ->
            reads += id to pages
            cursors[id] = requireNotNull(cursors[id]) + 1
            decision = GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalState = DeviceThermalState.SEVERE))
        }.synchronize()
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, result.status)
        assertEquals(listOf("first" to 2), reads)
        assertEquals(mapOf("first" to 8, "second" to 11), cursors)
        assertEquals(setOf("first"), attempts.keys)
    }

    @Test fun conditionsAreRecheckedBeforeEveryJobWhenTheBudgetShrinks() = runTest {
        val result = observer { id, pages ->
            reads += id to pages
            decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        }.synchronize()
        assertEquals(4, reads.size)
        assertEquals(2, reads.first().second)
        assertTrue(reads.drop(1).all { it.second == 1 })
        assertEquals(300_000L, result.nextCheckMillis)
    }

    @Test fun aShorterResourceSliceDoesNotDiscardAReceivedPageOrStartAnotherRead() = runTest {
        var elapsed = 0L
        var cursor = 11
        val observer = GatewayEngineeringObserver(
            conditions = { decision },
            pendingRequests = { listOf("first", "second") },
            select = { ids, limit -> ids.take(limit) },
            observe = { id, pages ->
                reads += id to pages
                cursor++
                elapsed = 16_000
                decision = GatewayObservationPolicy.evaluate(true, true, healthy)
            },
            attempted = {},
            monotonicMillis = { elapsed }
        )
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, observer.synchronize().status)
        assertEquals(12, cursor)
        assertEquals(listOf("first" to 2), reads)
    }

    @Test fun unavailableGatewayDoesNotStarveUnattemptedSavedJobs() = runTest {
        val observer = observer { id, pages ->
            reads += id to pages
            error("unavailable")
        }
        assertEquals(GatewayObservationPolicy.Status.FAILED, observer.synchronize().status)
        val first = reads.map { it.first }.toSet()
        reads.clear()
        observer.synchronize()
        assertTrue(reads.take(4).all { it.first !in first })
        assertEquals(pending.toSet(), attempts.keys)
    }

    @Test fun stalledInstanceCannotConsumeTheReadSliceOfAnotherRegisteredGateway() = runTest {
        val jobs = listOf("a-1", "a-2", "b-1", "c-1")
        val instances = jobs.associateWith { it.substringBefore('-') }
        val retained = mutableMapOf("b-1" to 7, "c-1" to 11)
        val observer = GatewayEngineeringObserver(
            conditions = { decision },
            pendingRequests = { jobs },
            select = { ids, limit -> GatewayObserverPolling.select(ids, attempts, limit, instances) },
            observe = { id, _ ->
                if (instances[id] == "a") awaitCancellation()
                retained[id] = requireNotNull(retained[id]) + 1
            },
            attempted = { id -> GatewayObserverPolling.record(attempts, id, testScheduler.currentTime) },
            monotonicMillis = { testScheduler.currentTime }
        )
        val result = observer.synchronize()
        assertEquals(GatewayObservationPolicy.Status.FAILED, result.status)
        assertEquals(mapOf("b-1" to 8, "c-1" to 12), retained)
        assertEquals(jobs.toSet(), attempts.keys)
        assertEquals(16_000L, testScheduler.currentTime)
    }

    @Test fun manyUnavailableInstancesCannotRenewTheOriginalResourceSlice() = runTest {
        val observer = GatewayEngineeringObserver(
            conditions = { decision },
            pendingRequests = { (1..16).map { "instance-$it" } },
            select = { ids, limit -> ids.take(limit) },
            observe = { _, _ -> awaitCancellation() },
            attempted = { id -> GatewayObserverPolling.record(attempts, id, testScheduler.currentTime) },
            monotonicMillis = { testScheduler.currentTime }
        )
        assertEquals(GatewayObservationPolicy.Status.FAILED, observer.synchronize().status)
        assertEquals(GatewayObservationPolicy.SLICE_MILLIS, testScheduler.currentTime)
        assertEquals(6, attempts.size)
    }

    @Test fun singleSavedRequestRetainsItsWholeConservingReadBudget() = runTest {
        pending = listOf("original")
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        var received = false
        val result = observer { _, _ ->
            delay(12_000)
            received = true
        }.synchronize()
        assertTrue(received)
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, result.status)
        assertEquals(12_000L, testScheduler.currentTime)
    }

    @Test fun exhaustedReadFailureCannotBecomeDeferredWhenAWorkspaceFollowupIsPending() = runTest {
        var elapsed = 0L
        var followedUp = false
        val observer = GatewayEngineeringObserver(
            conditions = { decision },
            pendingRequests = { listOf("original") },
            select = { ids, limit -> ids.take(limit) },
            observe = { _, _ ->
                elapsed = GatewayObservationPolicy.SLICE_MILLIS
                error("gateway_unavailable")
            },
            attempted = {},
            monotonicMillis = { elapsed }
        )
        val result = observer.synchronize(followUp = { followedUp = true })
        assertEquals(GatewayObservationPolicy.Status.FAILED, result.status)
        assertEquals("gateway_unavailable", result.failure?.message)
        assertTrue(!followedUp)
    }

    @Test fun severePressureNeverStartsATransfer() = runTest {
        decision = GatewayObservationPolicy.evaluate(true, false, healthy.copy(batteryPct = 2))
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, observer().synchronize().status)
        assertTrue(reads.isEmpty())
        assertTrue(attempts.isEmpty())
    }

    @Test fun timedOutSliceRetainsAttemptFairnessAndReleasesItsOwner() = runTest {
        pending = listOf("original")
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        var block = true
        val observer = observer { _, _ -> if (block) awaitCancellation() }
        val first = async { observer.synchronize() }
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(GatewayObservationPolicy.Status.FAILED, first.await().status)
        assertEquals(setOf("original"), attempts.keys)
        block = false
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, observer.synchronize().status)
    }

    @Test fun lifecycleCancellationPropagatesAndRecordsTheAttempt() = runTest {
        pending = listOf("original")
        var cancelled = false
        val work = async {
            try {
                observer { _, _ -> awaitCancellation() }.synchronize()
            } catch (failure: CancellationException) {
                cancelled = true
                throw failure
            }
        }
        runCurrent()
        work.cancelAndJoin()
        assertTrue(cancelled)
        assertEquals(setOf("original"), attempts.keys)
    }

    @Test fun explicitControlPreemptsThePassiveReadEvenWhileConservingResources() = runTest {
        pending = listOf("original")
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        val access = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val entered = CompletableDeferred<Unit>()
        val observer = observer { id, _ ->
            access.observe(id) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val reading = async { observer.synchronize() }
        entered.await()
        var controlled = false
        access.control("original") { controlled = true }
        assertTrue(controlled)
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, reading.await().status)
    }

    @Test fun emptySavedWorkNeedsNoConditionReadOrTransfer() = runTest {
        val observer = GatewayEngineeringObserver(
            conditions = { error("no conditions needed") },
            pendingRequests = { emptyList() },
            select = { _, _ -> error("no selection needed") },
            observe = { _, _ -> error("no transfer") },
            attempted = { error("no attempt") }
        )
        assertEquals(GatewayObservationPolicy.Status.IDLE, observer.synchronize().status)
    }

    @Test fun visibleScopeReadsOnlyItsRetainedRequestsAndThenItsWorkspace() = runTest {
        var followedUp = false
        val result = observer().synchronize(pending = { listOf("visible-original") }, followUp = { followedUp = true })
        assertEquals(listOf("visible-original" to 2), reads)
        assertTrue(followedUp)
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, result.status)
    }

    @Test fun aResourceChangeAfterJobReadDefersWorkspaceReadback() = runTest {
        pending = listOf("original")
        var followedUp = false
        val result = observer { id, pages ->
            reads += id to pages
            decision = GatewayObservationPolicy.evaluate(true, false, healthy.copy(thermalState = DeviceThermalState.SEVERE))
        }.synchronize(followUp = { followedUp = true })
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, result.status)
        assertEquals(1, reads.size)
        assertTrue(!followedUp)
    }

    @Test fun aTranscriptWithoutEngineeringBindingsStillGetsABoundedResourceAdmittedFollowUp() = runTest {
        pending = emptyList()
        var transcriptReads = 0
        val observer = observer()
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, observer.synchronize(followUp = { transcriptReads++ }).status)
        decision = GatewayObservationPolicy.evaluate(false, false, healthy)
        assertEquals(GatewayObservationPolicy.Status.DEFERRED, observer.synchronize(followUp = { transcriptReads++ }).status)
        assertEquals(1, transcriptReads)
        assertTrue(reads.isEmpty())
    }

    @Test fun slowWorkspaceReadbackUsesTheRemainingSliceAndReleasesTheSharedOwner() = runTest {
        pending = listOf("original")
        decision = GatewayObservationPolicy.evaluate(true, true, healthy)
        val observer = observer()
        val pendingWorkspace = async { observer.synchronize(followUp = { awaitCancellation() }) }
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(GatewayObservationPolicy.Status.FAILED, pendingWorkspace.await().status)
        assertEquals(GatewayObservationPolicy.Status.OBSERVED, observer.synchronize().status)
    }

    @Test fun unavailableJobPreservesItsErrorWhileLaterWorkspaceReadbackCanProceed() = runTest {
        pending = listOf("original")
        var followedUp = false
        val failure = java.io.IOException("unavailable original Gateway")
        val result = observer { _, _ -> throw failure }.synchronize(followUp = { followedUp = true })
        assertEquals(GatewayObservationPolicy.Status.FAILED, result.status)
        assertEquals(failure.javaClass, result.failure?.javaClass)
        assertTrue(generateSequence<Throwable>(result.failure) { it.cause }.any { it === failure })
        assertTrue(followedUp)
    }
}
