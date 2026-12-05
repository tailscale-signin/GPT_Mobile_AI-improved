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
}
