package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkStructuredVerificationTest {
    private val request = "renamed_result: What is 7 + 9? Return only the integer.\nsecond_value: Calculate 11 * 3. Return only the number.\nReturn only a raw JSON object. Use exactly the named fields, JSON numbers for whole numbers, JSON booleans for true/false, and strings for all other answers."
    private val schema = "{\"type\":\"object\",\"properties\":{\"renamed_result\":{\"type\":\"integer\"},\"second_value\":{\"type\":\"integer\"}},\"required\":[\"renamed_result\",\"second_value\"],\"additionalProperties\":false}"
    private val raw = "{\"renamed_result\":19,\"second_value\":31}"
    private val expected = "{\"renamed_result\":16,\"second_value\":33}"
    private fun test(expectedAnswer: String = expected) = BenchmarkCase("arbitrary-structured-task", "Arbitrary structured task", IntelligenceBenchmark.CATEGORY, request, expectedAnswer, fixtureSetVersion = 6, responseSchemaJson = schema)

    @Test fun sourceDerivedProjectionDoesNotReplaceTheOriginalGradeOrAnswer() {
        val fixture = test()
        val before = IntelligenceBenchmark.evaluateBatch(fixture, raw, 6)
        var clock = 10L
        val receipt = requireNotNull(benchmarkStructuredVerification(request, raw, schema, true) { clock.also { clock += 4 } })
        val projected = IntelligenceBenchmark.evaluateBatch(fixture, requireNotNull(receipt.projectedAnswer), 6)
        val after = IntelligenceBenchmark.evaluateBatch(fixture, raw, 6)
        assertEquals(before, after)
        assertTrue(before.answers.values.all { !it })
        assertTrue(projected.answers.values.all { it })
        assertEquals(expected, fixture.expected)
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(receipt.projectedAnswer))
        assertEquals(2, receipt.correctedFields)
        assertEquals(4L, receipt.localDurationMs)
        assertEquals(0, receipt.providerRequests)
        assertTrue(receipt.rawGradeRetained)
        assertEquals("structured-task-verification-v1", receipt.policy)
        assertEquals("benchmark-structured-companion-v1", receipt.schema)
    }

    @Test fun graderAnswerKeysNeverEnterTheCompanionSolver() {
        val misleading = test("{\"renamed_result\":999,\"second_value\":888}")
        val receipt = requireNotNull(benchmarkStructuredVerification(misleading.prompt, raw, misleading.responseSchemaJson, true) { 0 })
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(requireNotNull(receipt.projectedAnswer)))
        assertTrue(IntelligenceBenchmark.evaluateBatch(misleading, requireNotNull(receipt.projectedAnswer), 6).answers.values.all { !it })
        assertEquals("{\"renamed_result\":999,\"second_value\":888}", misleading.expected)
    }

    @Test fun incompleteAnswersRecordCoverageWithoutAnAssistedProjection() {
        val receipt = requireNotNull(benchmarkStructuredVerification(request, raw, schema, false) { 0 })
        assertNull(receipt.projectedAnswer)
        assertNull(receipt.projectedAnswerDigest)
        assertNull(receipt.projectedPassed)
        assertTrue(receipt.projectedAnswers.isEmpty())
        assertEquals(0, receipt.correctedFields)
        assertEquals(JsonPrimitive(2), receipt.coverage["checkedFields"])
        assertEquals(0, receipt.providerRequests)
    }

    @Test fun partialCoveragePreservesUnverifiedFieldsWithoutPromotingTheirStatus() {
        val question = "count: What is 6 + 8?\njudgment: What is the best poem?\nReturn only a JSON object. Use exactly the named fields."
        val receipt = requireNotNull(benchmarkStructuredVerification(question, "{\"count\":12,\"judgment\":\"An unverified choice\"}", null, true) { 0 })
        assertEquals(JsonPrimitive(1), receipt.coverage["checkedFields"])
        assertEquals(JsonPrimitive(1), receipt.coverage["unsupportedFields"])
        assertEquals(JsonPrimitive(false), receipt.coverage["allFieldsChecked"])
        val output = Json.parseToJsonElement(requireNotNull(receipt.projectedAnswer)) as JsonObject
        assertEquals(JsonPrimitive(14), output["count"])
        assertEquals(JsonPrimitive("An unverified choice"), output["judgment"])
        assertFalse(receipt.projectedPassed == true)
    }

    @Test fun alreadyCorrectAnswersHaveCoverageButNoManufacturedRecovery() {
        val receipt = requireNotNull(benchmarkStructuredVerification(request, expected, schema, true) { 0 })
        assertEquals(JsonPrimitive(2), receipt.coverage["checkedFields"])
        assertEquals(0, receipt.correctedFields)
        assertNull(receipt.projectedAnswer)
        assertNull(receipt.projectedPassed)
        assertNotNull(receipt.coverage["originalAnswerDigest"])
    }

    @Test fun unrelatedProseAndUnparseableSchemasCannotCreateCompanionSuccess() {
        assertNull(benchmarkStructuredVerification("Explain the design.", "A design.", null, true) { 0 })
        assertNull(benchmarkStructuredVerification(request, raw, "not a schema", true) { 0 })
        val malformed = requireNotNull(benchmarkStructuredVerification(request, "{\"renamed_result\":12}", schema, true) { 0 })
        assertNull(malformed.projectedAnswer)
        assertNull(malformed.projectedPassed)
    }
}
