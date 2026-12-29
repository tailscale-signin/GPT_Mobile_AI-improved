package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLinePacingQueueTest {
    @Test fun aSinglePreviewLineTakesExactlyOneAndAHalfSeconds() {
        val queue = GitHubLinePacingQueue()
        queue.append(1, 30f)
        assertEquals(1500L, queue.remainingMillis)
        assertEquals(20f, queue.advance(1000), 0.001f)
        assertEquals(500L, queue.remainingMillis)
        assertEquals(10f, queue.advance(500), 0.001f)
        assertTrue(queue.isEmpty)
    }

    @Test fun threeVisualLinesTakeExactlyThreeSeconds() {
        val queue = GitHubLinePacingQueue()
        queue.append(3, 90f)
        assertEquals(3000L, queue.remainingMillis)
        assertEquals(30f, queue.advance(1000), 0.001f)
        assertEquals(2000L, queue.remainingMillis)
        assertEquals(60f, queue.advance(2000), 0.001f)
        assertTrue(queue.isEmpty)
    }

    @Test fun arrivalsAppendTimeWithoutCompressingTheRunningSegment() {
        val queue = GitHubLinePacingQueue()
        queue.append(3, 90f)
        assertEquals(30f, queue.advance(1000), 0.001f)
        queue.append(2, 80f)
        assertEquals(4000L, queue.remainingMillis)
        assertEquals(60f, queue.advance(2000), 0.001f)
        assertEquals(2000L, queue.remainingMillis)
        assertEquals(40f, queue.advance(1000), 0.001f)
        assertEquals(40f, queue.advance(1000), 0.001f)
        assertTrue(queue.isEmpty)
    }

    @Test fun previewArrivalKeepsItsOwnTimingWhileAMultilineSummaryIsScrolling() {
        val queue = GitHubLinePacingQueue()
        queue.append(3, 90f)
        assertEquals(30f, queue.advance(1000), 0.001f)
        queue.append(1, 30f)
        assertEquals(3500L, queue.remainingMillis)
        assertEquals(60f, queue.advance(2000), 0.001f)
        assertEquals(1500L, queue.remainingMillis)
        assertEquals(30f, queue.advance(1500), 0.001f)
        assertTrue(queue.isEmpty)
    }

    @Test fun geometryCorrectionChangesDistanceWithoutChargingOrDiscardingReadingTime() {
        val queue = GitHubLinePacingQueue()
        queue.append(2, 60f)
        queue.advance(500)
        queue.reconcileDistance(100f)
        assertEquals(1500L, queue.remainingMillis)
        queue.append(1, 30f)
        assertEquals(3000L, queue.remainingMillis)
        assertEquals(100f, queue.advance(1500), 0.001f)
        assertEquals(30f, queue.advance(1500), 0.001f)
    }

    @Test fun repeatedViewportChangesPreserveTheProportionsOfALongBacklog() {
        val queue = GitHubLinePacingQueue()
        repeat(512) { queue.append(1, 28f) }
        repeat(512) { queue.append(1, 48f) }
        val original = 512 * (28f + 48f)
        repeat(1024) { queue.reconcileDistance(original + it * 5 % 256) }
        queue.reconcileDistance(original)
        assertEquals(1024 * 1500L, queue.remainingMillis)
        assertEquals(512 * 28f, queue.advance(512 * 1500L), 0.001f)
        assertEquals(512 * 48f, queue.remainingPixels, 0.001f)
        assertEquals(512 * 1500L, queue.remainingMillis)
        assertEquals(512 * 48f, queue.advance(Long.MAX_VALUE), 0.001f)
        assertEquals(0f, queue.remainingPixels, 0f)
        assertEquals(0L, queue.remainingMillis)
    }

    @Test fun reflowWhileCrossingSegmentsPreservesNewArrivalsAndResetClearsAllTotals() {
        val queue = GitHubLinePacingQueue()
        queue.append(1, 30f)
        queue.append(2, 40f)
        assertEquals(10f, queue.advance(500), 0.001f)
        queue.reconcileDistance(90f)
        queue.append(1, 15f)
        queue.reconcileDistance(70f)
        assertEquals(30f, queue.advance(1500), 0.001f)
        assertEquals(40f, queue.remainingPixels, 0.001f)
        assertEquals(3000L, queue.remainingMillis)
        assertEquals(30f, queue.advance(1500), 0.001f)
        queue.clear()
        assertEquals(0L, queue.remainingMillis)
        assertEquals(0f, queue.remainingPixels, 0f)
        queue.append(1, 24f)
        assertEquals(24f, queue.advance(1500), 0.001f)
    }

    @Test fun extremeRepeatedShrinksAndAppendsKeepTheLastLineFiniteAndOnTime() {
        val queue = GitHubLinePacingQueue()
        queue.append(1, 30f)
        repeat(400) {
            queue.reconcileDistance(1f)
            queue.append(1, 30f)
        }
        assertEquals(31f, queue.remainingPixels, 0.001f)
        assertEquals(1f, queue.advance(400 * 1500L), 0.001f)
        assertEquals(1500L, queue.remainingMillis)
        assertEquals(30f, queue.advance(1500), 0.001f)
        assertTrue(queue.isEmpty)
    }

    @Test fun reachingTheFooterDuringReflowDoesNotDelayTheNextLine() {
        val queue = GitHubLinePacingQueue()
        queue.append(3, 90f)
        queue.advance(500)
        queue.reconcileDistance(0f)
        assertTrue(queue.isEmpty)
        queue.append(1, 30f)
        assertEquals(1500L, queue.remainingMillis)
        assertEquals(20f, queue.advance(1000), 0.001f)
    }

    @Test fun fittingContentDoesNotCreateMotionAndDetachDiscardsTheBacklog() {
        val queue = GitHubLinePacingQueue()
        queue.append(3, 0f)
        assertTrue(queue.isEmpty)
        queue.append(100, 3000f)
        assertEquals(100000L, queue.remainingMillis)
        queue.clear()
        assertEquals(0L, queue.remainingMillis)
        assertEquals(0f, queue.advance(10000), 0f)
    }
}
