package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkOutcomePresentationTest {
    private fun run() = BenchmarkRun(
        "run", "p", "p", "OPENROUTER", "alias", "key", false, BenchmarkMode.STANDARD, 1,
        samples = listOf(BenchmarkSample("speed", "Speed", "speed", BenchmarkOutcome.ERROR, 100, outputTokens = 768, reasoningTokens = 768, outputCharacters = 0, finishReason = "length", failureCategory = "NO_VISIBLE_ANSWER", terminalReceived = true, requestDispatched = true)),
        plannedTrials = 1, suiteVersion = 15, measurementVersion = 4, stoppedReason = "Output limit"
    )

    @Test fun starvedRunShowsPlannedCountsUnknownsAndAnActionWithoutInventingContinuation() {
        val lines = benchmarkOutcomeLines(run()).joinToString("\n")
        assertTrue(lines.contains("Strict planned task success: 0/1"))
        assertTrue(lines.contains("percentage unavailable"))
        assertTrue(lines.contains("All-in cost: unknown"))
        assertTrue(lines.contains("1 unconfirmed"))
        assertTrue(lines.contains("Observed model: unknown"))
        assertTrue(lines.contains("visible-answer budget policy"))
        assertFalse(lines.contains("will resume"))
    }

    @Test fun presentationCacheReusesStableEvidenceButInvalidatesChangedAttemptAndBoundsHistory() {
        val cache = BenchmarkPresentationCache(capacity = 2)
        val original = run()
        cache.metrics(original)
        cache.score(original)
        assertEquals(1L, cache.computations)
        val changed = original.copy(stoppedReason = null, samples = original.samples.map { it.copy(outcome = BenchmarkOutcome.PASSED) })
        assertEquals(1, cache.metrics(changed).first { it.id == "planned_task_success" }.numerator)
        assertEquals(2L, cache.computations)
        cache.metrics(original.copy(id = "second"))
        cache.metrics(original.copy(id = "third"))
        assertEquals(2, cache.retainedRuns)
        cache.metrics(changed)
        assertEquals(5L, cache.computations)
    }
}
