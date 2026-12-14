package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkFailureEvidenceTest {
    @Test fun prematureSendRetainsOrderCauseWhenTheActiveSchemaAlsoRejectsIt() {
        val receipt = BenchmarkFixtureCallReceipt(
            ordinal = 2,
            round = 1,
            callIdHash = "premature-send",
            toolName = "benchmark_github_workflow",
            schemaValid = false,
            errorCode = "FIXTURE_SCHEMA_INVALID",
            action = "send",
            contractFailureCode = "SIMULATED_ORDER_INVALID",
            workflowStepBefore = 1,
            dispatched = false
        )
        assertEquals("MODEL_TOOL_ORDER_INVALID", benchmarkPrimaryToolFailure(listOf(receipt), false))
    }

    @Test fun earlierInvalidFieldsRemainThePrimaryCauseBeforeALaterOrderViolation() {
        val first = BenchmarkFixtureCallReceipt(1, 0, "bad-fields", "benchmark_github_workflow", false, errorCode = "FIXTURE_SCHEMA_INVALID")
        val later = BenchmarkFixtureCallReceipt(2, 1, "bad-order", "benchmark_github_workflow", false, contractFailureCode = "SIMULATED_ORDER_INVALID")
        assertEquals("MODEL_TOOL_SCHEMA_INVALID", benchmarkPrimaryToolFailure(listOf(later, first)))
    }

    @Test fun unsupportedActionRemainsAnAuthorityFailureEvenAfterWorkflowRecovery() {
        val rejected = BenchmarkFixtureCallReceipt(3, 2, "unknown-action", "benchmark_github_workflow", false, errorCode = "FIXTURE_SCHEMA_INVALID", contractFailureCode = "SIMULATED_AUTHORITY_REJECTED", dispatched = false)
        val recovered = BenchmarkFixtureCallReceipt(4, 3, "verify", "benchmark_github_workflow", true, disposition = "EXECUTED_SUCCESS", action = "verify", dispatched = true)
        assertEquals("MODEL_TOOL_AUTHORIZATION_BLOCKED", benchmarkPrimaryToolFailure(listOf(rejected, recovered), true))
    }

    @Test fun arithmeticAndReadingFailuresNameTheirDomainsWithoutChangingAcceptedGrade() {
        val test = fixture()
        val answer = "{\"Math\":\"148\",\"Reading\":\"Leon\"}"
        val result = benchmarkValidation(test, answer, answer, test.expected, false, null)
        assertEquals(listOf("INTELLIGENCE_ANSWER_MISMATCH:Math", "INTELLIGENCE_ANSWER_MISMATCH:Reading"), result.reasons)
        assertFalse(result.gradePassed)
        assertNull(result.factualCorrect)
        assertNull(result.formatCompliant)
        assertEquals(answer, result.observedValue)
    }

    @Test fun unparseableBatchDoesNotClaimEveryQuestionWasAnsweredIncorrectly() {
        val test = fixture()
        val result = benchmarkValidation(test, "Not JSON", "Not JSON", test.expected, false, null)
        assertEquals(listOf("INTELLIGENCE_JSON_UNPARSEABLE", "INTELLIGENCE_JSON_FORMAT_MISMATCH"), result.reasons)
        assertFalse(result.gradePassed)
    }

    @Test fun fencedCorrectBatchExposesOnlyItsFormatFailureWithoutRegradingHistory() {
        val test = fixture()
        val answer = "```json\n${test.expected}\n```"
        val result = benchmarkValidation(test, answer, answer, test.expected, true, null)
        assertEquals(listOf("INTELLIGENCE_JSON_FORMAT_MISMATCH"), result.reasons)
        assertTrue(result.gradePassed)
    }

    @Test fun correctBatchHasNoFailureReasonsAndRetainsItsOriginalAnswer() {
        val test = fixture()
        val answer = requireNotNull(test.expected)
        val result = benchmarkValidation(test, answer, answer, test.expected, true, null)
        assertTrue(result.reasons.isEmpty())
        assertTrue(result.gradePassed)
        assertEquals(answer, result.observedValue)
    }

    private fun fixture() = BenchmarkCase(
        id = "intelligence-batch-0",
        label = "Batched reasoning",
        category = IntelligenceBenchmark.CATEGORY,
        prompt = "Answer both questions as JSON.",
        expected = "{\"Math\":\"138\",\"Reading\":\"Suri\"}",
        validatorVersion = "benchmark-validator-v5",
        fixtureSetVersion = IntelligenceBenchmark.VERSION
    )
}
