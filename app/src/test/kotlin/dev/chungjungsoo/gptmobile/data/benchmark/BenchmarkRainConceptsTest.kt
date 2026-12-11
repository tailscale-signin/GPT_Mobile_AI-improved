package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkRainConceptsTest {
    @Test fun newGraderAndExportAgreeWhileEarlierFixturesRetainTheirGrade() {
        val current = BenchmarkSuiteRegistry.cases(BenchmarkMode.STANDARD, 0).first { it.validatorVersion == BENCHMARK_RAIN_VALIDATOR }
        val old = benchmarkSuiteForVersion(17, BenchmarkMode.STANDARD, 0).single { it.id == current.id }
        val answer = "Water evaporates. Vapour condenses. Clouds develop. Droplets precipitate. " + "water ".repeat(182)
        for ((test, expected) in listOf(current to true, old to false)) {
            val passed = validBenchmarkSpeedAnswer(test, answer)
            assertEquals(expected, passed)
            val evidence = benchmarkValidation(test, answer, answer, null, passed, null)
            assertEquals(expected, evidence.gradePassed)
            assertEquals(expected, evidence.factualCorrect)
        }
        val withHeading = "# Rain\n$answer"
        assertEquals(false, validBenchmarkSpeedAnswer(current, withHeading))
        assertEquals(false, benchmarkValidation(current, withHeading, withHeading, null, false, null).formatCompliant)
        assertEquals(false, validBenchmarkSpeedAnswer(current, answer.replace("condenses", "collects")))
        assertEquals(false, validBenchmarkSpeedAnswer(current, answer.substringBefore(" water ")))
    }

    @Test fun recognizesInflectionsAndPluralClouds() {
        assertTrue(benchmarkRainConceptWordForms("Water evaporates, vapor condensed, clouds formed, and droplets precipitated.").values.all { it })
    }

    @Test fun wordFormsDoNotMatchFragmentsOfUnrelatedWords() {
        val terms = benchmarkRainConceptWordForms("Cloudscape, precondensation, evaporative and precipitating.")
        assertEquals(mapOf("evaporation" to false, "condensation" to false, "cloud" to false, "precipitation" to true), terms)
    }
}
