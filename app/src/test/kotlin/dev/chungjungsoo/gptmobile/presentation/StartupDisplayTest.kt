package dev.chungjungsoo.gptmobile.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupDisplayTest {
    @Test fun foregroundObserversWaitTogetherWithoutDelayingTheDisplay() = runTest {
        val display = StartupDisplay()
        val observers = List(4) { launch { display.awaitIfVisible(true) } }
        runCurrent()
        assertTrue(observers.all { it.isActive })
        advanceTimeBy(85)
        display.onDrawn()
        display.onDrawn()
        observers.forEach { it.join() }
        display.awaitIfVisible(true)
        assertEquals(85L, currentTime)
    }

    @Test fun backgroundWorkerNeedsNoActivityOrTimer() = runTest {
        val display = StartupDisplay()
        display.awaitIfVisible(false)
        assertEquals(0L, currentTime)
    }

    @Test fun absentDrawReportIsBoundedAndCancellationCannotStrandOtherObservers() = runTest {
        val display = StartupDisplay()
        val first = launch { display.awaitIfVisible(true) }
        val second = launch { display.awaitIfVisible(true) }
        runCurrent()
        first.cancel()
        advanceTimeBy(1_999)
        assertFalse(second.isCompleted)
        second.join()
        display.awaitIfVisible(true)
        assertEquals(2_000L, currentTime)
    }
}
