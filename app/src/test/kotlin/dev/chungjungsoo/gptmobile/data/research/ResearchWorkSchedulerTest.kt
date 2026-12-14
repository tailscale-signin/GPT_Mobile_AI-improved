package dev.chungjungsoo.gptmobile.data.research

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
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
}
