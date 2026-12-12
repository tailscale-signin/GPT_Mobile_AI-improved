package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkScoreboardHistoryTest {
    @Test fun retainedSuite18SubmissionRoundTripPreservesItsFailuresAndHistoricalContract() {
        val source = retainedRun(18)
        val submission = checkNotNull(BenchmarkScoreboard.fromRun(source))
        val restored = Json.decodeFromString<ScoreboardSubmission>(Json.encodeToString(submission))

        assertEquals(submission, restored)
        assertEquals(18, restored.suiteVersion)
        assertEquals(3, restored.schemaVersion)
        assertEquals(5, restored.fixtureSetVersion)
        assertEquals(source.fixtureManifestHash, restored.fixtureManifestHash)
        assertEquals(source.samples.map { it.outcome }, restored.trials.map { it.outcome })
        assertEquals(source.samples.map { it.intelligenceAnswers }, restored.trials.map { it.intelligence })
        assertEquals(BenchmarkOutcome.FAILED, restored.trials.single { it.id == "instruction" }.outcome)
        assertEquals(63.125, checkNotNull(BenchmarkScoreboard.evaluate(restored)).score, .00001)
        assertNull(BenchmarkScoreboard.evaluate(restored.copy(fixtureSetVersion = BenchmarkAnswerContract.VERSION)))
    }

    @Test fun currentAndHistoricalCohortsStaySeparateAndUnsupportedVersionsRemainRejected() {
        val submissions = listOf(17, 18, BenchmarkSuiteRegistry.VERSION).map { version ->
            checkNotNull(BenchmarkScoreboard.fromRun(retainedRun(version)))
        }
        assertEquals(listOf(5, 5, 6), submissions.map { it.fixtureSetVersion })
        assertEquals(3, BenchmarkScoreboard.best(submissions).size)
        assertNotEquals(submissions[0].key, submissions[1].key)
        assertNotEquals(submissions[1].key, submissions[2].key)
        val source = retainedRun(18)
        for (unsupported in listOf(5, BenchmarkSuiteRegistry.VERSION + 1)) {
            assertNull(BenchmarkScoreboard.fromRun(source.copy(suiteVersion = unsupported)))
            assertNull(BenchmarkScoreboard.evaluate(submissions[1].copy(suiteVersion = unsupported)))
        }
        assertNotNull(BenchmarkScoreboard.fromRun(source))
    }

    private fun retainedRun(version: Int): BenchmarkRun {
        val suite = benchmarkSuiteForVersion(version, BenchmarkMode.QUICK, 2)
        val intelligence = suite.single { it.category == IntelligenceBenchmark.CATEGORY }
        val answers = intelligence.intelligenceQuestions.associate { it.domain to (it.domain != "Math") }
        return BenchmarkRun(
            "retained-$version", "profile", "Profile", "OPENAI", "model", "settings", false, BenchmarkMode.QUICK, 100,
            suiteVersion = version,
            executionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1,
            measurementVersion = 3,
            scoringVersion = 3,
            fixtureRotationSeed = 2,
            fixtureSetVersion = intelligence.fixtureSetVersion,
            fixtureManifestHash = benchmarkHash(suite.joinToString("\n") { it.id + it.prompt + it.expected }),
            caseManifest = suite,
            samples = suite.map { test ->
                BenchmarkSample(
                    test.id, test.label, test.category,
                    if (test.id == "instruction" || test.category == IntelligenceBenchmark.CATEGORY) BenchmarkOutcome.FAILED else BenchmarkOutcome.PASSED,
                    durationMs = 500,
                    workload = test.workload,
                    // Explicitly retained historical grades are not recomputed from a new rubric.
                    intelligenceAnswers = if (test.category == IntelligenceBenchmark.CATEGORY) answers else emptyMap(),
                    intelligenceParseable = true.takeIf { test.category == IntelligenceBenchmark.CATEGORY },
                    intelligenceFormatCompliant = true.takeIf { test.category == IntelligenceBenchmark.CATEGORY }
                )
            }
        )
    }
}
