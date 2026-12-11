package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkRainConceptsTest {
    @Test fun recognizesInflectionsAndPluralClouds() {
        assertTrue(benchmarkRainConceptWordForms("Water evaporates, vapor condensed, clouds formed, and droplets precipitated.").values.all { it })
    }

    @Test fun wordFormsDoNotMatchFragmentsOfUnrelatedWords() {
        val terms = benchmarkRainConceptWordForms("Cloudscape, precondensation, evaporative and precipitating.")
        assertEquals(mapOf("evaporation" to false, "condensation" to false, "cloud" to false, "precipitation" to true), terms)
    }
}
