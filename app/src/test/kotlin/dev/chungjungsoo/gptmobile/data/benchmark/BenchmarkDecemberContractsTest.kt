package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkDecemberContractsTest {
    @Test fun rotationsRetainAllQuestionsAndProvideIndependentCanaries() {
        for (seed in 0L..2L) {
            val old = BenchmarkIntelligenceFixtures.batches(seed)
            val revised = old.map { it.withTypedIntelligenceFields() }
            assertEquals(48, revised.flatMap { it.intelligenceQuestions }.map { it.id }.distinct().size)
            for ((original, current) in old.zip(revised)) {
                assertEquals(4, original.fixtureSetVersion)
                assertEquals(5, current.fixtureSetVersion)
                val schema = requireNotNull(current.responseSchemaJson)
                for (index in 0..2) {
                    val canary = benchmarkSchemaCanary(schema, index)
                    assertNotEquals(current.expected, canary)
                    assertTrue(benchmarkJsonMatchesSchema(canary, schema))
                }
                assertNull(benchmarkFixtureSchemaIssue(current))
                val grade = IntelligenceBenchmark.evaluateBatch(current, requireNotNull(current.expected), 5)
                assertTrue(grade.formatCompliant && grade.answers.values.all { it })
            }
        }
    }

    @Test fun wrongJsonTypeAndUnexpectedUnitRemainDistinctFromValue() {
        val test = BenchmarkIntelligenceFixtures.batches(0).first().withTypedIntelligenceFields()
        val expected = Json.parseToJsonElement(requireNotNull(test.expected)) as JsonObject
        val value = (expected.getValue("Math") as JsonPrimitive).content
        val wrongType = JsonObject(expected + ("Math" to JsonPrimitive(value))).toString()
        val grade = IntelligenceBenchmark.evaluateBatch(test, wrongType, 5)
        assertTrue(grade.answers.getValue("Math"))
        assertFalse(grade.formatCompliant)
        val withUnit = JsonObject(expected + ("Math" to JsonPrimitive("$value credits"))).toString()
        val observed = requireNotNull(benchmarkIntelligenceEvidence(test, withUnit, true))
        val id = test.intelligenceQuestions.single { it.domain == "Math" }.id
        assertEquals(false, observed.perQuestion[id])
        assertEquals(true, observed.answerObservations[id]?.semanticValueMatch)
        assertEquals("UNEXPECTED_UNIT", observed.answerObservations[id]?.reason)
    }

    @Test fun measuredSpreadIsBoundedByTheOriginalOutputCeiling() {
        assertEquals(572, benchmarkCalibratedReasoningReserve(286, 286, 2000))
        assertEquals(1328, benchmarkCalibratedReasoningReserve(86, 500, 2000))
        assertEquals(1000, benchmarkCalibratedReasoningReserve(86, 500, 1000))
        assertNull(benchmarkCalibratedReasoningReserve(86, 500, 499))
        assertEquals(Int.MAX_VALUE, benchmarkCalibratedReasoningReserve(1, Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
