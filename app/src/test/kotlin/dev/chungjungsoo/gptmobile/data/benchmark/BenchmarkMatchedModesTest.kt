package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkMatchedModesTest {
    private val native = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val assisted = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
    private fun trial(policy: BenchmarkExecutionPolicy, index: Int): BenchmarkModeTrial {
        val id = "${policy.name}-$index"
        return BenchmarkModeTrial(id, "same-fixture", policy, "same-serving-conditions", setOf("request" to id), 100L * index, 2)
    }

    @Test fun matchedRepeatsReportMedianAndP95OnlyFromIndependentObservations() {
        val both = listOf(native, assisted).flatMap { mode -> (1..3).map { trial(mode, it) } }
        val summary = benchmarkMatchedModes(both).single().jsonObject
        val strata = summary.getValue("strata").jsonArray.single().jsonObject
        for (mode in listOf(native, assisted)) {
            val row = strata.getValue(mode.name).jsonObject
            assertEquals(JsonPrimitive(200.0), row["medianMs"])
            assertEquals(JsonPrimitive(300.0), row["p95Ms"])
        }
        val shared = both.last().copy(physicalOwners = both.first().physicalOwners)
        val disputed = benchmarkMatchedModes(both.dropLast(1) + shared).single().jsonObject
        assertEquals(2, disputed.getValue("excludedRuns").jsonArray.size)
        assertEquals(JsonNull, disputed.getValue("strata").jsonArray.single().jsonObject.getValue(native.name).jsonObject["medianMs"])
    }

    @Test fun missingRoutesDuplicateRunsAndDifferentFixturesCannotEstablishComparability() {
        val a = trial(native, 1)
        val b = trial(assisted, 1)
        assertTrue(benchmarkMatchedModes(listOf(a, b.copy(population = "other"))).isEmpty())
        for (values in listOf(listOf(a, b.copy(observedConditions = null)), listOf(a, b.copy(observedConditions = "other")), listOf(a, a, b))) {
            val result = benchmarkMatchedModes(values).single().jsonObject
            assertTrue(result.getValue("strata").jsonArray.isEmpty())
        }
    }
}
