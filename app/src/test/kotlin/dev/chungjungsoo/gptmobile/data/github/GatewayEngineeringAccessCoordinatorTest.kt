package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GatewayEngineeringAccessCoordinatorTest {
    @Test fun controlCancelsOnlyThePassiveReadAndRetainsItsCommittedCursor() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        var cursor = 0
        val events = mutableListOf<String>()
        val observation = async {
            coordinator.observe("original") {
                cursor = 17
                events += "page committed"
                try {
                    awaitCancellation()
                } finally {
                    events += "read retired"
                }
            }
        }
        runCurrent()
        val control = async {
            coordinator.control("original") {
                assertEquals(17, cursor)
                events += "cancel original"
                "same command"
            }
        }
        runCurrent()
        assertNull(observation.await())
        assertEquals("same command", control.await())
        assertEquals(listOf("page committed", "read retired", "cancel original"), events)
        assertTrue(coroutineContext[kotlinx.coroutines.Job]!!.isActive)
    }

    @Test fun stalledUnrelatedTaskCannotBlockAControlOrRead() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val stalled = launch { coordinator.observe("offline") { awaitCancellation() } }
        runCurrent()
        assertEquals("cancelled", coordinator.control("selected") { "cancelled" })
        assertEquals("fresh", coordinator.observe("selected") { "fresh" })
        assertTrue(stalled.isActive)
        stalled.cancelAndJoin()
    }

    @Test fun acceptedWritesRemainSerializedAndObserversDoNotCancelThem() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        val mutations = mutableListOf<String>()
        val first = async {
            coordinator.control("saved") {
                mutations += "first entered"
                release.await()
                mutations += "first complete"
            }
        }
        runCurrent()
        val second = async { coordinator.control("saved") { mutations += "second entered" } }
        runCurrent()
        assertNull(coordinator.observe("saved") { error("Must not enter while controls are queued") })
        assertFalse(first.isCancelled)
        assertFalse(second.isCompleted)
        release.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf("first entered", "first complete", "second entered"), mutations)
        assertEquals("settled", coordinator.observe("saved") { "settled" })
    }

    @Test fun controlRetiresQueuedAndInflightObservationsBeforeEntering() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val entered = mutableListOf<Int>()
        val reads = (1..8).map { index ->
            async {
                coordinator.observe("saved") {
                    entered += index
                    awaitCancellation()
                }
            }
        }
        runCurrent()
        assertEquals(listOf(1), entered)
        assertEquals("controlled", coordinator.control("saved") { "controlled" })
        reads.forEach { assertNull(it.await()) }
        assertEquals(listOf(1), entered)
    }

    @Test fun normalObservationsSerializePagesWithoutCancellingEachOther() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        val pages = mutableListOf<Int>()
        val first = async {
            coordinator.observe("saved") {
                pages += 1
                release.await()
                1
            }
        }
        runCurrent()
        val second = async {
            coordinator.observe("saved") {
                pages += 2
                2
            }
        }
        runCurrent()
        assertEquals(listOf(1), pages)
        release.complete(Unit)
        assertEquals(1, first.await())
        assertEquals(2, second.await())
        assertEquals(listOf(1, 2), pages)
    }

    @Test fun lifecycleCancellationStillPropagatesAndReleasesTheTask() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        var cancelled = false
        val owner = launch {
            try {
                coordinator.observe("saved") { awaitCancellation() }
            } catch (failure: CancellationException) {
                cancelled = true
                throw failure
            }
        }
        runCurrent()
        owner.cancelAndJoin()
        assertTrue(cancelled)
        assertEquals("restored", coordinator.control("saved") { "restored" })
        assertEquals("read", coordinator.observe("saved") { "read" })
    }

    @Test fun cancelledQueuedControlCannotKeepReadOnlyRecoverySuppressed() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        val accepted = async {
            coordinator.control("saved") {
                release.await()
                "receipt"
            }
        }
        runCurrent()
        val cancelled = launch { coordinator.control("saved") { error("Cancelled control must never dispatch") } }
        runCurrent()
        cancelled.cancelAndJoin()
        release.complete(Unit)
        assertEquals("receipt", accepted.await())
        assertEquals("retained", coordinator.observe("saved") { "retained" })
    }

    @Test fun productionDispatchMovesControlAndReadOffTheCallerThread() = kotlinx.coroutines.runBlocking {
        val caller = Thread.currentThread()
        val coordinator = GatewayEngineeringAccessCoordinator()
        assertFalse(caller === coordinator.control("saved") { Thread.currentThread() })
        assertFalse(caller === coordinator.observe("saved") { Thread.currentThread() })
    }

    @Test fun repeatedReadsCannotAccumulateAnUnboundedControlBacklog() = runTest {
        val coordinator = GatewayEngineeringAccessCoordinator(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        val first = async { coordinator.observe("saved") { release.await() } }
        val next = async { coordinator.observe("saved") { 2 } }
        runCurrent()
        repeat(1000) { assertNull(coordinator.observe("saved") { error("read queue exceeded") }) }
        assertEquals("cancelled", coordinator.control("saved") { "cancelled" })
        assertNull(first.await())
        assertNull(next.await())
    }
}
