package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkBookkeepingTest {
    @Test fun onlinePhaseMomentsAreBoundedAndNeverInventSingleObservationVariance() {
        val first = BenchmarkBookkeepingSummary().observe("canonical_persistence", 2.0)
        assertNull(first.phases.getValue("canonical_persistence").standardDeviationMs)
        var measured = first.observe("canonical_persistence", 4.0)
        assertEquals(1.41421356, requireNotNull(measured.phases.getValue("canonical_persistence").standardDeviationMs), 0.00001)
        repeat(10_000) { measured = measured.observe("result_presentation", 1.0) }
        assertEquals(2, measured.phases.size)
        assertEquals(10_000L, measured.phases.getValue("result_presentation").count)
        assertEquals(measured, measured.observe("result_presentation", Double.NaN))
        assertTrue(runCatching { measured.observe("unbounded-user-key", 1.0) }.isFailure)
    }

    @Test fun incrementalHistoryPreservesUnchangedObjectsAndCanonicalIdentity() {
        val old = BenchmarkRun("old", "p", "p", "OPENAI", "m", "k", false, BenchmarkMode.STANDARD, 1)
        val active = old.copy(id = "active", startedAt = 2, finished = false)
        val updated = active.copy(finished = true, endedAt = 3)
        val history = benchmarkUpdatedHistory(listOf(active, old), listOf(updated))
        assertEquals(listOf("active", "old"), history.map { it.id })
        assertSame(old, history.last())
        assertSame(updated, history.first())
        assertEquals(2, benchmarkUpdatedHistory(history, listOf(updated, updated)).size)
    }

    @Test fun invalidOrOverflowingMomentsDoNotCorruptRetainedObservations() {
        val normal = BenchmarkBookkeepingPhase().observe(2.0).observe(4.0)
        val saturated = normal.copy(count = Long.MAX_VALUE)
        assertSame(saturated, saturated.observe(1.0))
        val negative = normal.copy(count = -1)
        assertSame(negative, negative.observe(1.0))
        val huge = BenchmarkBookkeepingPhase().observe(Double.MAX_VALUE)
        assertEquals(1L, huge.count)
        assertSame(huge, huge.observe(Double.MAX_VALUE))
        val zero = BenchmarkBookkeepingPhase().observe(0.0)
        assertSame(zero, zero.observe(Double.MAX_VALUE))
        val invalid = normal.copy(squaredDeviation = Double.POSITIVE_INFINITY)
        assertNull(invalid.standardDeviationMs)
        assertSame(invalid, invalid.observe(1.0))
        assertEquals(3.0, requireNotNull(normal.meanMs), 0.0)
    }

    @Test fun historyKeepsStableTiesAndSortsOnlyWhenOrderChanges() {
        val first = BenchmarkRun("first", "p", "p", "OPENAI", "m", "k", false, BenchmarkMode.STANDARD, 10)
        val second = first.copy(id = "second", startedAt = 8)
        val third = second.copy(id = "third")
        val history = listOf(first, second, third)
        val updated = second.copy(finished = true)
        assertEquals(listOf(first, updated, third), benchmarkUpdatedHistory(history, listOf(updated)))
        val moved = second.copy(startedAt = 12)
        assertEquals(listOf(moved, first, third), benchmarkUpdatedHistory(history, listOf(moved)))
        val added = first.copy(id = "added", startedAt = 11)
        assertEquals(listOf(added, first, second, third), benchmarkUpdatedHistory(history, listOf(added)))
        assertEquals(listOf(first, third, updated), benchmarkUpdatedHistory(listOf(third, first, second), listOf(updated)))
        assertSame(history, benchmarkUpdatedHistory(history, emptyList()))
    }
}
