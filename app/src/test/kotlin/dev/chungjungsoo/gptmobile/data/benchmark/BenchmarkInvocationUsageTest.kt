package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase
import dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkInvocationUsageTest {
    @Test fun independentPrivateAndPublicUsageKeepsEveryPhysicalRequest() {
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(usage("plan", "plan-http", "intelligence-plan", 30, 12))
        collector.accept(usage("answer", "answer-http", null, 100, 40, ProviderUsagePhase.INTERIM))
        collector.accept(usage("review", "review-http", "intelligence-review", 80, 10))
        collector.accept(usage("answer", "answer-http", null, 95, 35))
        collector.accept(usage("answer", "answer-http", null, 95, 35))
        val sample = sample(collector, listOf("plan-http", "answer-http", "review-http"))
        assertEquals(205L, benchmarkInvocationTokenTotal(sample, input = true))
        assertEquals(57L, benchmarkInvocationTokenTotal(sample, input = false))
        assertEquals(3, collector.snapshot().size)
        assertFalse(collector.truncated)
        assertFalse(collector.snapshot().toString().contains("answer-http"))
    }

    @Test fun metadataBindsUsageOnlyFramesAndRetriesStaySeparate() {
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(usage("answer", "first", null, null, null, ProviderUsagePhase.INITIAL))
        collector.accept(usage("answer", null, null, 100, 4))
        collector.accept(usage("answer", "retry", null, null, null, ProviderUsagePhase.INITIAL))
        collector.accept(usage("answer", null, null, 110, 15))
        collector.accept(ProviderEvent.Usage(invocationId = "answer", finishReason = "stop"))
        val sample = sample(collector, listOf("first", "retry"))
        assertEquals(210L, benchmarkInvocationTokenTotal(sample, input = true))
        assertEquals(19L, benchmarkInvocationTokenTotal(sample, input = false))
        assertEquals(2, collector.snapshot().size)
    }

    @Test fun laterTransportIdentityPromotesAnUnboundInvocationOnce() {
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(usage("answer", null, null, 42, 7))
        collector.accept(usage("answer", "physical", null, null, null, ProviderUsagePhase.INITIAL))
        val sample = sample(collector, listOf("physical"))
        assertEquals(42L, benchmarkInvocationTokenTotal(sample, input = true))
        assertEquals(7L, benchmarkInvocationTokenTotal(sample, input = false))
        assertEquals(1, collector.snapshot().size)
    }

    @Test fun unmeasuredOrEstimatedPrivateWorkCannotBecomeCompleteCost() {
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(usage("answer", "primary", null, 100, 40))
        assertNull(benchmarkInvocationTokenTotal(sample(collector, listOf("primary", "unmeasured-review")), input = true))
        collector.accept(usage("review", "unmeasured-review", "intelligence-review", 20, 5).copy(outputSource = "estimated"))
        val sample = sample(collector, listOf("primary", "unmeasured-review"))
        assertEquals(120L, benchmarkInvocationTokenTotal(sample, input = true))
        assertNull(benchmarkInvocationTokenTotal(sample, input = false))
        assertNull(benchmarkInvocationTokenTotal(sample.copy(physicalRequestIds = emptyList()), input = true))
    }

    @Test fun privateFinishCannotChangeThePrimaryCompletionStatus() {
        val primary = ProviderEvent.Usage(finishReason = "stop")
        val review = ProviderEvent.Usage(finishReason = "length", advisoryRole = "intelligence-review")
        assertEquals("stop", benchmarkPrimaryFinishReason(benchmarkPrimaryFinishReason(null, primary), review))
        assertNull(benchmarkPrimaryFinishReason(null, review))
        assertEquals("length", benchmarkPrimaryFinishReason("stop", primary.copy(finishReason = "length")))
    }

    @Test fun repairedAnswersIncludeTheirPrivateRequestsAndRejectMissingRepairUsage() {
        val primary = BenchmarkInvocationUsageCollector().apply { accept(usage("answer", "primary", null, 100, 40)) }
        val repair = BenchmarkInvocationUsageCollector().apply {
            accept(usage("repair-review", "repair-private", "intelligence-review", 20, 5))
            accept(usage("repair", "repair-answer", null, 50, 22))
        }
        val receipt = BenchmarkFinalRepairReceipt(
            kind = "FORMAT", outcome = "PASSED", sourceAnswerHash = "a".repeat(64), answer = "corrected", answerHash = "b".repeat(64),
            durationMs = 500, inputTokens = 50, outputTokens = 22, reasoningTokens = null, terminalReceived = true, finishReason = "stop",
            validation = null, requestDispatched = true, invocationUsageTracked = true, invocationUsage = repair.snapshot()
        )
        val sample = sample(primary, listOf("primary", "repair-private", "repair-answer")).copy(
            assistedOutcome = BenchmarkAssistedOutcome(true, true, true, repair = receipt)
        )
        assertEquals(170L, benchmarkInvocationTokenTotal(sample, input = true))
        assertEquals(67L, benchmarkInvocationTokenTotal(sample, input = false))
        assertNull(benchmarkInvocationTokenTotal(sample.copy(assistedOutcome = sample.assistedOutcome?.copy(repair = receipt.copy(invocationUsageTracked = false))), input = true))
    }

    @Test fun changedOwnershipOrBoundedOverflowMakesTotalsUnknown() {
        val collector = BenchmarkInvocationUsageCollector()
        collector.accept(usage("answer", "primary", null, 100, 40))
        collector.accept(usage("answer", "primary", "intelligence-review", 20, 5))
        assertTrue(collector.truncated)
        assertNull(benchmarkInvocationTokenTotal(sample(collector, listOf("primary")), input = true))
        val bounded = BenchmarkInvocationUsageCollector()
        repeat(65) { bounded.accept(usage("call-$it", "physical-$it", null, 1, 1)) }
        assertEquals(64, bounded.snapshot().size)
        assertTrue(bounded.truncated)
    }

    private fun usage(
        invocation: String,
        physical: String?,
        role: String?,
        input: Int?,
        output: Int?,
        phase: ProviderUsagePhase = ProviderUsagePhase.FINAL
    ) = ProviderEvent.Usage(
        inputTokens = input,
        outputTokens = output,
        invocationId = invocation,
        advisoryRole = role,
        phase = phase,
        providerResponseTiming = physical?.let { ProviderResponseTiming(physicalAttemptIdHash = benchmarkHash(it)) }
    )

    private fun sample(collector: BenchmarkInvocationUsageCollector, physical: List<String>) = BenchmarkSample(
        "matched", "Matched task", "reasoning", BenchmarkOutcome.PASSED,
        requestDispatched = true, terminalReceived = true, physicalRequestIds = physical, invocationUsageTracked = true,
        rounds = listOf(BenchmarkRoundMetrics(0, 100, 40, false, "stop", true, invocationUsage = collector.snapshot(), invocationUsageTruncated = collector.truncated))
    )
}
