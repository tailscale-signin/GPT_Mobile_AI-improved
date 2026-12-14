package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge
import dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteEvidence
import dev.chungjungsoo.gptmobile.data.network.ProviderServingRouteStatus
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkProviderChargesTest {
    @Test fun costOnlyFinalFramesKeepExactMoneyAndNeverAddUpstreamComponents() {
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(ProviderEvent.Usage(invocationId = "answer", phase = ProviderUsagePhase.INITIAL, providerResponseTiming = ProviderResponseTiming(physicalAttemptIdHash = benchmarkHash("http"))))
        val charge = charge("http", "0.00000001").copy(upstreamInferenceCost = "0.000000009")
        val event = ProviderEvent.Usage(invocationId = "answer", reportedCharge = charge)
        collector.accept(event)
        collector.accept(event)
        val result = benchmarkProviderCharges(listOf(sample("http", collector.snapshot())))
        assertEquals("COMPLETE", result.status)
        assertEquals("0.00000001", result.completeTotal)
        assertEquals("0.00000001", result.observedSubtotal)
        assertEquals("0.000000009", collector.snapshot().single().reportedCharge?.upstreamInferenceCost)
        assertEquals(1, result.finalReportedRequests)
        assertNull(benchmarkInvocationTokenTotal(sample("http", collector.snapshot()), input = true))
        assertEquals("not_observed", result.invoiceEvidence)
    }

    @Test fun setupPrivateReviewRetryAndRepairAllBelongToTheCoveredTotal() {
        val setup = sample("setup", listOf(record("setup", "0")))
        val records = listOf(record("answer", "0.2"), record("retry", "0.3"), record("review", "0.00000001", "intelligence-review"))
        val repair = BenchmarkFinalRepairReceipt(
            kind = "FORMAT", outcome = "PASSED", sourceAnswerHash = "a".repeat(64), answer = "corrected", answerHash = "b".repeat(64),
            durationMs = 500, inputTokens = null, outputTokens = null, reasoningTokens = null, terminalReceived = true, finishReason = "stop",
            validation = null, requestDispatched = true, invocationUsageTracked = true, invocationUsage = listOf(record("repair", "0.1", "intelligence-repair"))
        )
        val primary = sample("answer", records).copy(
            physicalRequestIds = listOf("answer", "retry", "review", "repair"),
            assistedOutcome = BenchmarkAssistedOutcome(true, true, true, repair = repair)
        )
        val result = benchmarkProviderCharges(listOf(setup, primary), estimateMicros = 600_000, estimateCurrency = "USD")
        assertEquals("0.60000001", result.completeTotal)
        assertEquals("0.00000001", result.reportedMinusEstimate)
        assertEquals(5, result.expectedPhysicalRequests)
        assertEquals(5, result.finalReportedRequests)
        assertTrue(result.exclusions.isEmpty())
    }

    @Test fun observedZeroIsDifferentFromAMissingChargeAndPartialTotalsStayPartial() {
        val observed = sample("free", listOf(record("free", "0")))
        val missing = sample("missing", emptyList())
        val result = benchmarkProviderCharges(listOf(observed, missing), estimateMicros = 0, estimateCurrency = "USD")
        assertEquals("PARTIAL", result.status)
        assertEquals("0", result.observedSubtotal)
        assertNull(result.completeTotal)
        assertNull(result.reportedMinusEstimate)
        assertEquals(1, result.finalReportedRequests)
        assertEquals(2, result.expectedPhysicalRequests)
        assertEquals(1, result.exclusions["final_charge_missing"])
    }

    @Test fun replayedGenerationsAcrossPhysicalAttemptsAreNotDoubleCounted() {
        val original = record("first", "0.4")
        val replay = record("retry", "0.4").copy(reportedCharge = charge("retry", "0.4").copy(generationIdHash = original.reportedCharge?.generationIdHash))
        val result = benchmarkProviderCharges(listOf(sample("first", listOf(original)), sample("retry", listOf(replay))))
        assertEquals("CONFLICTING", result.status)
        assertEquals(0, result.finalReportedRequests)
        assertNull(result.observedSubtotal)
        assertNull(result.completeTotal)
        assertEquals(2, result.exclusions["generation_replayed_across_attempts"])
    }

    @Test fun conflictingFinalAmountsRemainUnresolvedAfterAnIdenticalReplay() {
        val collector = BenchmarkInvocationUsageCollector()
        val original = ProviderEvent.Usage(invocationId = "answer", reportedCharge = charge("http", "0.1"))
        collector.accept(original)
        collector.accept(original.copy(reportedCharge = charge("http", "0.2")))
        collector.accept(original)
        assertTrue(collector.snapshot().single().reportedChargeConflict)
        assertEquals("CONFLICTING", benchmarkProviderCharges(listOf(sample("http", collector.snapshot()))).status)
        assertNull(benchmarkProviderCharges(listOf(sample("http", collector.snapshot()))).completeTotal)
        assertFalse(collector.truncated)
    }

    @Test fun finalPhaseAndPhysicalBindingCannotBeInferredFromAnAmount() {
        val interim = record("http", "0.1").let { it.copy(reportedCharge = it.reportedCharge?.copy(finalObservation = false)) }
        assertNull(benchmarkProviderCharges(listOf(sample("http", listOf(interim)))).observedSubtotal)
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(ProviderEvent.Usage(invocationId = "answer", phase = ProviderUsagePhase.INTERIM, reportedCharge = charge("http", "0.1")))
        assertNull(benchmarkProviderCharges(listOf(sample("http", collector.snapshot()))).completeTotal)
        val unbound = record("http", "0.1").copy(physicalAttemptIdHash = null)
        assertNull(benchmarkProviderCharges(listOf(sample("http", listOf(unbound)))).completeTotal)
        val mismatch = record("http", "0.1").copy(reportedCharge = charge("other-http", "0.1"))
        assertNull(benchmarkProviderCharges(listOf(sample("http", listOf(mismatch)))).completeTotal)
    }

    @Test fun sourceCurrencyRouteModelAndAmountAreRevalidatedOnRestoredReceipts() {
        val original = charge("http", "0.1")
        val invalid = listOf(
            original.copy(source = "unknown-compatible"), original.copy(currency = "EUR"),
            original.copy(servingProvider = null), original.copy(reportedModel = null),
            original.copy(generationIdHash = null), original.copy(issue = "serving_route_conflict"),
            original.copy(amount = "-1"), original.copy(amount = "NaN"), original.copy(amount = "1e999999999"),
            original.copy(amount = "9".repeat(97))
        )
        invalid.forEach { receipt ->
            val result = benchmarkProviderCharges(listOf(sample("http", listOf(record("http", "0.1").copy(reportedCharge = receipt)))))
            assertNull(receipt.toString(), result.completeTotal)
            assertNull(receipt.toString(), result.observedSubtotal)
        }
    }

    @Test fun incompleteCaptureOrRunCannotClaimCompleteCoverageOrDelta() {
        val original = sample("http", listOf(record("http", "0.1")))
        val incomplete = listOf(
            original.copy(invocationUsageTracked = false),
            original.copy(rounds = original.rounds.map { it.copy(invocationUsageTruncated = true) }),
            original.copy(physicalRequestIds = emptyList())
        )
        incomplete.forEach { sample -> assertNull(benchmarkProviderCharges(listOf(sample)).completeTotal) }
        assertNull(benchmarkProviderCharges(listOf(original), 100_000, "USD", completed = false).reportedMinusEstimate)
        assertNull(benchmarkProviderCharges(listOf(original), ambiguousIdentity = true).completeTotal)
    }

    @Test fun restoredChargesCannotContradictTheirPhysicalResponseRouteGenerationOrModel() {
        val receipt = record("http", "0.1")
        val timing = BenchmarkProviderTimingReceipt(
            receipt.invocationIdHash, null, receipt.reportedCharge?.generationIdHash, null, null, null, 200,
            ProviderServingRouteEvidence(ProviderServingRouteStatus.OBSERVED, "Azure", receipt.reportedCharge?.generationIdHash),
            receipt.physicalAttemptIdHash
        )
        val original = sample("http", listOf(receipt))
        fun sample(timing: BenchmarkProviderTimingReceipt, models: List<String>) = original.copy(
            rounds = original.rounds.map { it.copy(providerTimingObservations = listOf(timing), reportedModelIds = models) }
        )
        assertEquals("0.1", benchmarkProviderCharges(listOf(sample(timing, listOf("openai/model")))).completeTotal)
        val mismatches = listOf(
            sample(timing.copy(generationIdHash = benchmarkHash("another-generation")), listOf("openai/model")),
            sample(timing.copy(servingRoute = timing.servingRoute?.copy(servingProvider = "Other")), listOf("openai/model")),
            sample(timing.copy(servingRoute = timing.servingRoute?.copy(responseIdHash = benchmarkHash("another-generation"))), listOf("openai/model")),
            sample(timing, listOf("different/served-model")),
            sample(timing, listOf("openai/model", "different/served-model"))
        )
        mismatches.forEach { changed ->
            val result = benchmarkProviderCharges(listOf(changed))
            assertEquals("CONFLICTING", result.status)
            assertNull(result.completeTotal)
            assertEquals(1, result.exclusions["charge_response_evidence_conflict"])
        }
    }

    @Test fun anEstimateDifferenceRequiresCompleteSameCurrencyEvidence() {
        val samples = listOf(sample("http", listOf(record("http", "0.1"))))
        assertEquals("-0.1", benchmarkProviderCharges(samples, 200_000, "USD").reportedMinusEstimate)
        assertNull(benchmarkProviderCharges(samples, 200_000, "CAD").reportedMinusEstimate)
        assertNull(benchmarkProviderCharges(samples, null, "USD").reportedMinusEstimate)
        assertNull(benchmarkProviderCharges(samples, -1, "USD").reportedMinusEstimate)
        assertEquals("0.1", benchmarkProviderCharges(samples, 200_000, "CAD").completeTotal)
    }

    @Test fun restoredLegacyUsageRetainsUnknownChargeAndIdenticalSamplesDoNotMultiplyMoney() {
        val old = """{"invocationIdHash":null,"physicalAttemptIdHash":null,"advisoryRole":null,"inputTokens":12,"outputTokens":8,"reasoningTokens":null,"inputSource":"provider_reported","outputSource":"provider_reported","inputConfidence":"final_reported","outputConfidence":"final_reported"}"""
        val restored = Json.decodeFromString<BenchmarkInvocationUsage>(old)
        assertNull(restored.reportedCharge)
        assertFalse(restored.reportedChargeConflict)
        val sample = sample("http", listOf(record("http", "0.00000001")))
        assertEquals("0.00000001", benchmarkProviderCharges(listOf(sample, sample)).completeTotal)
        assertNull(benchmarkProviderCharges(emptyList()).completeTotal)
    }

    private fun charge(physical: String, amount: String) = ProviderReportedCharge(
        amount,
        benchmarkHash(physical),
        benchmarkHash("generation-$physical"),
        "Azure",
        "openai/model",
        true
    )

    private fun record(physical: String, amount: String, role: String? = null) = BenchmarkInvocationUsage(
        benchmarkHash("invocation-$physical"), benchmarkHash(physical), role, null, null, null,
        "unknown", "unknown", "unknown", "unknown", reportedCharge = charge(physical, amount)
    )

    private fun sample(physical: String, records: List<BenchmarkInvocationUsage>) = BenchmarkSample(
        physical, "Observed task", "reasoning", BenchmarkOutcome.PASSED,
        requestDispatched = true, terminalReceived = true, physicalRequestIds = listOf(physical), invocationUsageTracked = true,
        rounds = listOf(BenchmarkRoundMetrics(0, 0, 0, false, "stop", true, invocationUsage = records))
    )
}
