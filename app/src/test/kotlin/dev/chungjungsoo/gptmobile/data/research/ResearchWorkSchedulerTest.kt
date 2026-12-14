package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchWorkSchedulerTest {
    @Test fun sixContributorsShareEightAcquisitionAndTwoInferenceSlots() = runBlocking {
        val scheduler = ResearchWorkScheduler(8, 2)
        coroutineScope {
            (1..6).map { contributor ->
                async {
                    (1..10).map { page ->
                        async {
                            scheduler.withPermit(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY, "host-$contributor-$page") { yield() }
                            scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE) { yield() }
                        }
                    }.awaitAll()
                }
            }.awaitAll()
        }
        val observed = scheduler.observation()
        assertEquals(8, observed.peakAcquisition)
        assertEquals(2, observed.peakInference)
        assertEquals(0, observed.activeAcquisition + observed.activeInference + observed.queued)
    }

    @Test fun completionOvertakesQueuedDiscoveryWithoutPreemptingActiveWork() = runBlocking {
        val scheduler = ResearchWorkScheduler(1, 1)
        val held = scheduler.acquire(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE)
        val order = mutableListOf<String>()
        val discovery = launch { scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.DISCOVERY) { order += "discovery" } }
        yield()
        val writer = launch { scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.COMPLETION) { order += "writer" } }
        yield()
        scheduler.release(held)
        writer.join()
        discovery.join()
        assertEquals(listOf("writer", "discovery"), order)
    }

    @Test fun cancellationRemovesOnlyMatchingQueuedOrActivePermit() = runBlocking {
        val scheduler = ResearchWorkScheduler(1, 1)
        val held = scheduler.acquire(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE)
        val waiter = launch { scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE) { error("cancelled request ran") } }
        yield()
        waiter.cancelAndJoin()
        assertEquals(1, scheduler.observation().activeInference)
        scheduler.release(held)
        val entered = CompletableDeferred<Unit>()
        val active = launch {
            scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE) {
                entered.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        entered.await()
        active.cancelAndJoin()
        assertEquals(0, scheduler.observation().activeInference)
        assertEquals(0, scheduler.observation().queued)
    }

    @Test fun blockedHostDoesNotStarveAnotherHostOrChildInference() = runBlocking {
        val scheduler = ResearchWorkScheduler(8, 2)
        val first = scheduler.acquire(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY, "slow")
        val second = scheduler.acquire(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY, "slow")
        val entered = AtomicInteger()
        val waiting = launch { scheduler.withPermit(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY, "slow") { entered.incrementAndGet() } }
        yield()
        scheduler.withPermit(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY, "healthy") { assertEquals(0, entered.get()) }
        scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.REQUIRED_REVIEW) { assertEquals(0, entered.get()) }
        scheduler.release(first)
        waiting.join()
        scheduler.release(second)
        assertTrue(entered.get() == 1)
    }

    @Test fun memoryPressureNarrowsNewWorkAndClearingItRestoresOnlyAcceptedCeilings() = runBlocking {
        var pressure = ResearchWorkScheduler.Pressure.EMERGENCY
        val scheduler = ResearchWorkScheduler(4, 2) { pressure }
        val held = scheduler.acquire(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.EVIDENCE, "first")
        val release = CompletableDeferred<Unit>()
        val waiting = (1..3).map { host ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                scheduler.withPermit(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY, "host-$host") { release.await() }
            }
        }
        val constrained = scheduler.observation()
        assertEquals(1, constrained.activeAcquisition)
        assertEquals(1, constrained.effectiveAcquisition)
        assertEquals(1, constrained.effectiveInference)
        assertEquals(3, constrained.queued)
        assertEquals(4, constrained.requestedAcquisition)
        assertEquals(2, constrained.requestedInference)
        pressure = ResearchWorkScheduler.Pressure.NORMAL
        scheduler.release(held)
        val recovered = scheduler.observation()
        assertEquals(3, recovered.activeAcquisition)
        assertEquals(4, recovered.effectiveAcquisition)
        assertEquals(2, recovered.effectiveInference)
        assertEquals(0, recovered.queued)
        release.complete(Unit)
        waiting.forEach { it.join() }
        assertEquals(0, scheduler.observation().activeAcquisition)
    }

    @Test fun pressureNeverRevokesActiveWorkAndCompletionStillPassesQueuedDiscovery() = runBlocking {
        var pressure = ResearchWorkScheduler.Pressure.NORMAL
        val scheduler = ResearchWorkScheduler(8, 2) { pressure }
        val first = scheduler.acquire(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE)
        val second = scheduler.acquire(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE)
        pressure = ResearchWorkScheduler.Pressure.CONSTRAINED
        val order = mutableListOf<String>()
        val discovery = launch(start = CoroutineStart.UNDISPATCHED) { scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.DISCOVERY) { order += "discovery" } }
        val writer = launch(start = CoroutineStart.UNDISPATCHED) { scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.COMPLETION) { order += "writer" } }
        assertEquals(2, scheduler.observation().activeInference)
        assertEquals(1, scheduler.observation().effectiveInference)
        assertEquals(4, scheduler.observation().effectiveAcquisition)
        scheduler.release(first)
        yield()
        assertTrue(order.isEmpty())
        scheduler.release(second)
        writer.join()
        discovery.join()
        assertEquals(listOf("writer", "discovery"), order)
        assertEquals(0, scheduler.observation().activeInference)
    }

    @Test fun minimumAcceptedCeilingsStayUsableInEveryPressureBand() = runBlocking {
        for (band in ResearchWorkScheduler.Pressure.entries) {
            val scheduler = ResearchWorkScheduler(1, 1) { band }
            scheduler.withPermit(ResearchWorkScheduler.Lane.ACQUISITION, ResearchWorkScheduler.Priority.DISCOVERY) { }
            scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.COMPLETION) { }
            val observation = scheduler.observation()
            assertEquals(1, observation.effectiveAcquisition)
            assertEquals(1, observation.effectiveInference)
            assertEquals(0, observation.queued)
        }
    }

    @Test fun unavailableTelemetryCannotStrandWorkOrPretendTheHeapWasMeasured() = runBlocking {
        var available = false
        val scheduler = ResearchWorkScheduler(4, 2) {
            check(available) { "telemetry unavailable" }
            ResearchWorkScheduler.Pressure.NORMAL
        }
        val held = scheduler.acquire(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.EVIDENCE)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.withPermit(ResearchWorkScheduler.Lane.INFERENCE, ResearchWorkScheduler.Priority.COMPLETION) {
                entered.complete(Unit)
                release.await()
            }
        }
        assertEquals(ResearchWorkScheduler.Pressure.UNAVAILABLE, scheduler.observation().pressure)
        assertEquals(1, scheduler.observation().effectiveInference)
        assertEquals(1, scheduler.observation().queued)
        available = true
        scheduler.release(held)
        entered.await()
        assertEquals(ResearchWorkScheduler.Pressure.NORMAL, scheduler.observation().pressure)
        assertEquals(2, scheduler.observation().effectiveInference)
        release.complete(Unit)
        waiting.join()
        assertEquals(0, scheduler.observation().queued)
        assertEquals(0, scheduler.observation().activeInference)
    }
}
