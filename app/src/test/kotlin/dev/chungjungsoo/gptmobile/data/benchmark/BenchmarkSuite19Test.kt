package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkSuite19Test {
    @Test fun newRubricRetainsHistoricalPopulationAndHistoricalQuestionContracts() {
        for (mode in listOf(BenchmarkMode.STANDARD, BenchmarkMode.DIAGNOSTIC)) {
            val seventeen = benchmarkSuiteForVersion(17, mode, 2)
            val eighteen = benchmarkSuiteForVersion(18, mode, 2)
            val nineteen = benchmarkSuiteForVersion(19, mode, 2)
            assertEquals(if (mode == BenchmarkMode.STANDARD) 26 else 62, nineteen.size)
            assertEquals(seventeen.map { it.id }, nineteen.map { it.id })
            assertEquals(seventeen.filter { it.category != "speed" }, eighteen.filter { it.category != "speed" })
            assertTrue(seventeen.filter { it.intelligenceQuestions.isNotEmpty() }.all { it.fixtureSetVersion == 5 })
            assertTrue(eighteen.filter { it.intelligenceQuestions.isNotEmpty() }.all { it.fixtureSetVersion == 5 })
            assertTrue(nineteen.filter { it.intelligenceQuestions.isNotEmpty() }.all { it.fixtureSetVersion == 6 })
            assertNotEquals(seventeen.map { it.contentHash }, nineteen.map { it.contentHash })
        }
    }
}
