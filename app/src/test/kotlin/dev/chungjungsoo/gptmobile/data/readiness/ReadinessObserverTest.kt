package dev.chungjungsoo.gptmobile.data.readiness

import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReadinessObserverTest {
    @Test fun memoryWaitNeedsCapacityEvenWhenWakeSignalsArrive() = runTest {
        val changes = MutableStateFlow(0L)
        var available = false
        var resumed = false
        val job = backgroundScope.launch {
            awaitReadinessMemory(JavaHeapWorkDeferred(), changes) { available }
            resumed = true
        }
        advanceTimeBy(5_001)
        runCurrent()
        assertFalse(resumed)
        changes.value++
        runCurrent()
        assertFalse(resumed)
        available = true
        changes.value++
        runCurrent()
        assertTrue(resumed)
        job.cancelAndJoin()
    }

    @Test fun memoryWaitRecoversWithoutSignalAndCancellationStopsPolling() = runTest {
        val changes = MutableStateFlow(0L)
        var available = false
        var resumed = false
        val job = backgroundScope.launch {
            awaitReadinessMemory(JavaHeapWorkDeferred(), changes) { available }
            resumed = true
        }
        advanceTimeBy(1_000)
        runCurrent()
        available = true
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(resumed)
        job.cancelAndJoin()
        resumed = false
        available = false
        val cancelled = backgroundScope.launch {
            awaitReadinessMemory(JavaHeapWorkDeferred(), changes) { available }
            resumed = true
        }
        runCurrent()
        cancelled.cancelAndJoin()
        available = true
        changes.value++
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse(resumed)
    }

    @Test fun failedObserverRestartsAfterBackoffAndCancellationStopsIt() = runTest {
        var attempts = 0
        var failures = 0
        val job = backgroundScope.launchReadinessObserver("test", onFailure = { failures++ }) {
            attempts++
            if (attempts == 1) throw NoSuchElementException()
            awaitCancellation()
        }
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(1, failures)
        advanceTimeBy(5000)
        runCurrent()
        assertEquals(2, attempts)
        job.cancelAndJoin()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(1, failures)
    }
}
