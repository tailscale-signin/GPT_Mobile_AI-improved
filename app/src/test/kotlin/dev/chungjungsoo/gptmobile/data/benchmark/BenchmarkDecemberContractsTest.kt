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

    @Test fun acceptanceSpeedRequiresExplicitTerminalDispatchAndConsistentMeasurements() {
        val sample = BenchmarkSample(
            "speed", "Speed", "speed", BenchmarkOutcome.PASSED,
            firstTextMs = 0, lastTextMs = 1_000, chunks = 2,
            referenceTokens = 150, referenceDecodeTokens = 100,
            timingEligible = true, requestDispatched = true, terminalReceived = true
        )
        assertTrue(benchmarkAcceptanceSpeedMeasured(sample))
        val invalid = listOf(
            sample.copy(requestDispatched = null),
            sample.copy(requestAdmitted = false),
            sample.copy(terminalReceived = null),
            sample.copy(dispositionOnly = true),
            sample.copy(firstTextMs = -1),
            sample.copy(lastTextMs = null),
            sample.copy(chunks = 1),
            sample.copy(referenceTokens = 99),
            sample.copy(referenceDecodeTokens = 0),
            sample.copy(throughputExclusion = "Unqualified timing"),
            sample.copy(validation = BenchmarkValidationResult("test", false))
        )
        invalid.forEach { assertFalse(benchmarkAcceptanceSpeedMeasured(it)) }
    }

    @Test fun acceptanceSpeedRequiresConsistentFinalTransportStatus() {
        val sample = BenchmarkSample(
            "speed", "Speed", "speed", BenchmarkOutcome.PASSED,
            firstTextMs = 0, lastTextMs = 1_000, chunks = 2,
            referenceTokens = 150, referenceDecodeTokens = 100,
            timingEligible = true, requestDispatched = true, terminalReceived = true
        )
        for (status in listOf(null, 200, 201, 299)) {
            assertTrue(benchmarkAcceptanceSpeedMeasured(sample.copy(providerHttpStatus = status)))
        }
        for (status in listOf(Int.MIN_VALUE, 0, 100, 199, 300, 401, 429, 503, 600, Int.MAX_VALUE)) {
            val invalid = sample.copy(providerHttpStatus = status)
            assertFalse(benchmarkAcceptanceSpeedMeasured(invalid))
            assertEquals(BenchmarkOutcome.PASSED, invalid.outcome)
        }
    }

    @Test fun acceptanceSpeedRejectsExplicitFinalNoAnswerTermination() {
        val sample = BenchmarkSample(
            "speed", "Speed", "speed", BenchmarkOutcome.PASSED,
            firstTextMs = 0, lastTextMs = 1_000, chunks = 2,
            referenceTokens = 150, referenceDecodeTokens = 100,
            timingEligible = true, requestDispatched = true, terminalReceived = true
        )
        val markers = listOf(
            "content_filter", "refusal", "blocked", "safety", "error", "failed",
            "incomplete", "canceled", "cancelled", "tool_calls", "function_call", "tool_use"
        )
        for (marker in markers) {
            val invalid = sample.copy(finishReason = marker)
            assertFalse(benchmarkAcceptanceSpeedMeasured(invalid))
            assertEquals(BenchmarkOutcome.PASSED, invalid.outcome)
        }
        for (marker in listOf(null, "stop", "response.completed")) {
            assertTrue(benchmarkAcceptanceSpeedMeasured(sample.copy(finishReason = marker)))
        }
    }

    @Test fun acceptanceBudgetObservesBothFailureFieldsAndWithholdsUncertainZero() {
        val sample = BenchmarkSample(
            "case",
            "Case",
            "text",
            BenchmarkOutcome.PASSED,
            requestDispatched = true,
            terminalReceived = true
        )
        assertEquals(BenchmarkAcceptanceBudgetEvidence(0, 0), benchmarkAcceptanceBudgetEvidence(listOf(sample)))
        assertEquals(BenchmarkAcceptanceBudgetEvidence(0, null), benchmarkAcceptanceBudgetEvidence(listOf(sample.copy(answerTruncated = true))))
        assertEquals(BenchmarkAcceptanceBudgetEvidence(0, null), benchmarkAcceptanceBudgetEvidence(listOf(sample.copy(requestDispatched = null))))
        val observed = sample.copy(
            failure = BenchmarkFailure("OTHER", "generation", "Other failure"),
            failureCategory = BENCHMARK_OUTPUT_BUDGET_EXHAUSTED
        )
        assertEquals(BenchmarkAcceptanceBudgetEvidence(1, 1), benchmarkAcceptanceBudgetEvidence(listOf(observed)))
        val dual = observed.copy(failure = BenchmarkFailure(BENCHMARK_OUTPUT_BUDGET_EXHAUSTED, "generation", "Exhausted"))
        assertEquals(BenchmarkAcceptanceBudgetEvidence(1, 1), benchmarkAcceptanceBudgetEvidence(listOf(dual, sample.copy(answerTruncated = true))))
    }

    @Test fun acceptanceRetainsOutputCutoffsAcrossSuccessfulRecoveryRounds() {
        val sample = BenchmarkSample(
            "speed", "Speed", "speed", BenchmarkOutcome.PASSED,
            firstTextMs = 0, lastTextMs = 1_000, chunks = 2,
            referenceTokens = 150, referenceDecodeTokens = 100,
            timingEligible = true, requestDispatched = true, terminalReceived = true,
            finishReason = "stop"
        )
        assertTrue(benchmarkAcceptanceSpeedMeasured(sample))
        assertEquals(BenchmarkAcceptanceBudgetEvidence(0, 0), benchmarkAcceptanceBudgetEvidence(listOf(sample)))
        val first = BenchmarkRoundMetrics(0, 10, 768, false, "output_limit", true)
        val second = BenchmarkRoundMetrics(1, 10, 768, false, "stop", true)
        val invalid = listOf(
            sample.copy(finishReason = "length"),
            sample.copy(finishReason = " MAX_TOKENS "),
            sample.copy(rounds = listOf(first, second)),
            sample.copy(rounds = listOf(first), failureCategory = BENCHMARK_OUTPUT_BUDGET_EXHAUSTED),
            sample.copy(finishReason = "length", answerTruncated = true)
        )
        invalid.forEach {
            assertFalse(benchmarkAcceptanceSpeedMeasured(it))
            assertEquals(BenchmarkAcceptanceBudgetEvidence(1, 1), benchmarkAcceptanceBudgetEvidence(listOf(it)))
            assertEquals(BenchmarkOutcome.PASSED, it.outcome)
        }
        val truncated = sample.copy(answerTruncated = true)
        assertFalse(benchmarkAcceptanceSpeedMeasured(truncated))
        assertEquals(BenchmarkAcceptanceBudgetEvidence(0, null), benchmarkAcceptanceBudgetEvidence(listOf(truncated)))
        assertEquals(BenchmarkAcceptanceBudgetEvidence(1, 1), benchmarkAcceptanceBudgetEvidence(listOf(invalid.first(), truncated)))
        assertTrue(benchmarkAcceptanceSpeedMeasured(sample.copy(rounds = listOf(first.copy(finishReason = "tool_calls"), second))))
    }

    @Test fun acceptanceUnitTargetRequiresSettledConsistentOriginalGradeAndReason() {
        val fixture = BenchmarkIntelligenceFixtures.batches(0).first().withTypedIntelligenceFields()
        val evidence = requireNotNull(benchmarkIntelligenceEvidence(fixture, requireNotNull(fixture.expected), true))
        val sample = BenchmarkSample(
            fixture.id,
            "Semantic",
            fixture.category,
            BenchmarkOutcome.PASSED,
            requestDispatched = true,
            terminalReceived = true,
            intelligenceSemantics = evidence
        )
        assertEquals(0, benchmarkAcceptanceUnexpectedUnits(fixture, sample))
        val id = fixture.intelligenceQuestions.first().id
        fun withObservation(observation: BenchmarkQuestionAnswerObservation) = sample.copy(
            intelligenceSemantics = evidence.copy(answerObservations = evidence.answerObservations + (id to observation))
        )
        assertEquals(1, benchmarkAcceptanceUnexpectedUnits(fixture, withObservation(BenchmarkQuestionAnswerObservation(true, false, "UNEXPECTED_UNIT"))))
        assertEquals(0, benchmarkAcceptanceUnexpectedUnits(fixture, withObservation(BenchmarkQuestionAnswerObservation(false, false, "INCORRECT_VALUE"))))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, withObservation(BenchmarkQuestionAnswerObservation(false, false, null))))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, withObservation(BenchmarkQuestionAnswerObservation(true, true, "UNEXPECTED_UNIT"))))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, withObservation(BenchmarkQuestionAnswerObservation(true, null, null))))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(answerTruncated = true)))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(terminalReceived = false)))
        for (status in listOf(null, 200, 201, 299)) {
            assertEquals(0, benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(providerHttpStatus = status)))
        }
        for (status in listOf(0, 199, 300, 401, 429, 503, 600)) {
            assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(providerHttpStatus = status)))
        }
        for (marker in listOf("length", " MAX_TOKENS ", "output_limit", "", " ")) {
            assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(finishReason = marker)))
            val first = BenchmarkRoundMetrics(0, 10, 768, false, marker, true)
            val second = BenchmarkRoundMetrics(1, 10, 768, false, "stop", true)
            assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(rounds = listOf(first, second))))
        }
        for (marker in listOf("blocked", "refusal", "error", "incomplete", "tool_calls", "function_call", "tool_use")) {
            for (outcome in listOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)) {
                assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(finishReason = marker, outcome = outcome)))
            }
        }
        assertEquals(0, benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(finishReason = "response.completed")))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(failureCategory = BENCHMARK_OUTPUT_BUDGET_EXHAUSTED)))
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(failureCategory = " OTHER ")))
        assertEquals(
            0,
            benchmarkAcceptanceUnexpectedUnits(
                fixture,
                withObservation(BenchmarkQuestionAnswerObservation(false, false, "INCORRECT_VALUE")).copy(outcome = BenchmarkOutcome.FAILED)
            )
        )
        assertNull(benchmarkAcceptanceUnexpectedUnits(fixture, sample.copy(intelligenceSemantics = evidence.copy(answerObservations = emptyMap()))))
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

    @Test fun typedFractionsDistinguishEquivalentRepresentationFromInvalidAndWrongValues() {
        val test = BenchmarkIntelligenceFixtures.batches(0)
            .single { batch -> batch.intelligenceQuestions.any { it.familyId == "math-2" } }
            .withTypedIntelligenceFields()
        val question = test.intelligenceQuestions.single { it.familyId == "math-2" }
        val expected = Json.parseToJsonElement(requireNotNull(test.expected)) as JsonObject
        assertEquals("2/15", question.expected)
        val variants = listOf(
            Triple("4/30", true, "FRACTION_REPRESENTATION_MISMATCH"),
            Triple("-4/-30", true, "FRACTION_REPRESENTATION_MISMATCH"),
            Triple("4 / 30", true, "FRACTION_REPRESENTATION_MISMATCH"),
            Triple("4/31", false, "INCORRECT_VALUE"),
            Triple("2/0", false, "INVALID_FRACTION"),
            Triple("The fraction is 4/30", false, "VALUE_OR_FORMAT_MISMATCH"),
            Triple("1".repeat(33) + "/2", false, "VALUE_OR_FORMAT_MISMATCH")
        )
        for ((answer, match, reason) in variants) {
            val raw = JsonObject(expected + (question.domain to JsonPrimitive(answer))).toString()
            val evidence = requireNotNull(benchmarkIntelligenceEvidence(test, raw, true))
            val observation = requireNotNull(evidence.answerObservations[question.id])
            assertEquals(false, evidence.perQuestion[question.id])
            assertEquals(false, observation.originalValueGrade)
            assertEquals(match, observation.semanticValueMatch)
            assertEquals(reason, observation.reason)
            assertEquals("intelligence-answer-observation-v3", observation.policy)
        }
        val original = requireNotNull(benchmarkIntelligenceEvidence(test, test.expected, true))
        assertEquals(true, original.perQuestion[question.id])
        assertEquals(true, original.answerObservations[question.id]?.semanticValueMatch)
        val historical = benchmarkQuestionAnswerObservation(question, "4/30", false, 4, true)
        assertEquals(false, historical.semanticValueMatch)
        assertEquals("intelligence-answer-observation-v2", historical.policy)
    }

    @Test fun typedRequiredMassUnitDoesNotInventUnqualifiedQuantityEquivalence() {
        val test = BenchmarkIntelligenceFixtures.batches(0)
            .single { batch -> batch.intelligenceQuestions.any { it.familyId == "grounded-reasoning-1" } }
            .withTypedIntelligenceFields()
        val question = test.intelligenceQuestions.single { it.familyId == "grounded-reasoning-1" }
        val expected = Json.parseToJsonElement(requireNotNull(test.expected)) as JsonObject
        assertEquals("12 kg", question.expected)
        val variants = listOf(
            Triple("12.00 kg", true, "QUANTITY_REPRESENTATION_MISMATCH"),
            Triple("12kg", true, "QUANTITY_REPRESENTATION_MISMATCH"),
            Triple("13 kg", false, "INCORRECT_VALUE"),
            Triple("12", null, "MISSING_REQUIRED_UNIT"),
            Triple("12000 g", null, "UNQUALIFIED_UNIT"),
            Triple("The parcel is 12 kg", false, "VALUE_OR_FORMAT_MISMATCH")
        )
        for ((answer, match, reason) in variants) {
            val raw = JsonObject(expected + (question.domain to JsonPrimitive(answer))).toString()
            val evidence = requireNotNull(benchmarkIntelligenceEvidence(test, raw, true))
            val observation = requireNotNull(evidence.answerObservations[question.id])
            assertEquals(false, evidence.perQuestion[question.id])
            assertEquals(false, observation.originalValueGrade)
            assertEquals(match, observation.semanticValueMatch)
            assertEquals(reason, observation.reason)
            assertEquals("intelligence-answer-observation-v3", observation.policy)
        }
        val original = requireNotNull(benchmarkIntelligenceEvidence(test, test.expected, true))
        assertEquals(true, original.perQuestion[question.id])
        assertEquals(true, original.answerObservations[question.id]?.semanticValueMatch)
    }

    @Test fun measuredSpreadIsBoundedByTheOriginalOutputCeiling() {
        assertEquals(572, benchmarkCalibratedReasoningReserve(286, 286, 2000))
        assertEquals(1328, benchmarkCalibratedReasoningReserve(86, 500, 2000))
        assertEquals(1000, benchmarkCalibratedReasoningReserve(86, 500, 1000))
        assertNull(benchmarkCalibratedReasoningReserve(86, 500, 499))
        assertEquals(Int.MAX_VALUE, benchmarkCalibratedReasoningReserve(1, Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
