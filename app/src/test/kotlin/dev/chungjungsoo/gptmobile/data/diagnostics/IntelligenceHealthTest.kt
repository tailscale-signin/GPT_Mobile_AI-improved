package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceHealthTest {
    private fun event(sequence: Long, kind: RunDiagnosticKind, run: String = "alpha") = RunDiagnosticEvent(
        eventId = "$run-$sequence",
        processSession = "process",
        runId = run,
        streamId = "stream",
        sequence = sequence,
        capturedAtMillis = sequence,
        kind = kind,
        role = RunDiagnosticRole.REVIEWER
    )

    private fun summary(vararg events: RunDiagnosticEvent) = IntelligenceHealth.from(
        RunJournalSnapshot(events = events.toList(), highWatermarks = emptyMap(), droppedEvents = 0, missingBatches = 0, storageFailed = false)
    )

    @Test
    fun deduplicatesReceiptsAndCountsOnlyMeasuredUsage() {
        val start = event(1, RunDiagnosticKind.INVOCATION_STARTED).copy(invocationId = "one")
        val end = event(2, RunDiagnosticKind.INVOCATION_FINISHED).copy(
            invocationId = "one",
            measured = true,
            inputTokens = 20,
            outputTokens = 2,
            successful = true,
            elapsedMillis = 900
        )
        val unknown = end.copy(eventId = "second", invocationId = "two", measured = false, successful = null)
        val observed = summary(start, start, end, end, unknown, event(3, RunDiagnosticKind.RUN_TERMINAL).copy(successful = true))
        assertEquals(22L, observed.measuredTokens)
        assertEquals(22L, observed.tokensPerCompletedCall)
        assertEquals(1, observed.roles[RunDiagnosticRole.REVIEWER])
        assertEquals(1, observed.modelCalls)
        assertEquals(1, observed.completed)
        assertNull(summary(end, end.copy(eventId = "conflicting", inputTokens = 800)).measuredTokens)
        assertNull(summary(end.copy(inputTokens = Long.MAX_VALUE)).measuredTokens)
    }

    @Test
    fun outputAllowanceAndToolBudgetRemainSeparateWithoutProviderUsage() {
        assertEquals(ExecutionFailureCause.OUTPUT, ExecutionFailureCause.from("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED"))
        assertEquals(ExecutionFailureCause.OUTPUT, ExecutionFailureCause.from("OUTPUT_LENGTH_CONTINUATION_LIMIT"))
        assertEquals(ExecutionFailureCause.BUDGET, ExecutionFailureCause.from("TOOL_BUDGET_EXHAUSTED"))
        assertEquals(ExecutionFailureCause.QUOTA, ExecutionFailureCause.from("OUTPUT_CONTINUATION_BUDGET_EXHAUSTED", 429))
    }

    @Test
    fun recurringToolBudgetFailuresCountRunsAndPreserveUnresolvedCalls() {
        val bad = event(1, RunDiagnosticKind.TOOL_RESULT).copy(
            successful = false,
            toolOutcome = "BUDGET_EXHAUSTED",
            toolCallDigest = "a".repeat(64)
        )
        val observed = summary(
            bad,
            bad.copy(eventId = "another", toolCallDigest = "b".repeat(64)),
            bad.copy(eventId = "third", runId = "beta", toolCallDigest = "c".repeat(64)),
            event(2, RunDiagnosticKind.RUN_TERMINAL).copy(successful = false),
            event(3, RunDiagnosticKind.TOOL_ADMITTED).copy(toolCallDigest = "d".repeat(64)),
            event(4, RunDiagnosticKind.CAPTURE_GAP)
        )
        assertEquals(mapOf(ExecutionFailureCause.BUDGET to 2), observed.failureRuns)
        assertEquals(3, observed.tools.failedResultCalls)
        assertEquals(1, observed.tools.admissionWithoutResult)
        assertEquals(1, observed.settled)
        assertTrue(observed.captureGaps)
        assertEquals(ExecutionFailureCause.QUOTA, ExecutionFailureCause.from("unrelated text", 429))
        assertEquals(ExecutionFailureCause.CONTEXT, ExecutionFailureCause.from("CONTEXT_LENGTH_EXCEEDED"))
    }

    @Test
    fun onlyLatestEvidenceCountsAndMissingConflictReviewStaysUnknown() {
        val evidence = SearchEvidenceReceipt("PARTIAL", 3, 2, 1, 1, 0, 1, 0, emptyList(), "DONE")
        val receipt = SearchEffortReceipt(IntelligenceEffort.DEEP, true, 2, 2, 1, 1, 0, 0, evidence = evidence)
        val old = event(1, RunDiagnosticKind.USEFUL_FINDING).copy(searchEffort = receipt)
        val updated = event(2, RunDiagnosticKind.USEFUL_FINDING).copy(searchEffort = receipt.copy(evidence = evidence.copy(pagesRead = 1)))
        val observed = summary(updated, old)
        assertEquals(1, observed.evidence)
        assertEquals(1, observed.coverageMet)
        assertNull(observed.conflicts)
        val completion = event(3, RunDiagnosticKind.INVOCATION_FINISHED).copy(
            invocationId = "model",
            measured = true,
            inputTokens = 10L,
            outputTokens = 2L
        )
        assertEquals(10L, summary(updated, completion).observations.single().inputTokens)
        assertNull(summary(updated, completion.copy(measured = false)).observations.single().inputTokens)
        assertNull(summary(updated, completion, completion.copy(eventId = "ambiguous")).observations.single().inputTokens)
    }

    @Test
    fun deliveredButDegradedRunsAreNotSilentlyCountedAsVerified() {
        val gaps = event(1, RunDiagnosticKind.RUN_TERMINAL, "gaps").copy(
            successful = true,
            terminalIntelligenceOutcome = RunTerminalIntelligenceOutcome.ANSWER_WITH_GAPS
        )
        val unresolved = event(1, RunDiagnosticKind.RUN_TERMINAL, "unresolved").copy(
            successful = true,
            terminalIntelligenceOutcome = RunTerminalIntelligenceOutcome.RECONCILIATION_REQUIRED
        )
        val legacy = event(1, RunDiagnosticKind.RUN_TERMINAL, "legacy").copy(successful = true)
        val failure = event(1, RunDiagnosticKind.RUN_TERMINAL, "failed").copy(successful = false)
        val observed = summary(gaps, gaps, unresolved, legacy, failure)
        assertEquals(4, observed.settled)
        assertEquals(3, observed.completed)
        assertEquals(1, observed.degradedDeliveries)
        assertEquals(1, observed.reconciliationDeliveries)
        assertEquals(mapOf(ExecutionFailureCause.UNKNOWN to 1), observed.failureRuns)
        val rejected = event(2, RunDiagnosticKind.VERIFICATION_REJECTED, "gaps")
        val toolFailure = event(2, RunDiagnosticKind.TOOL_RESULT, "unresolved").copy(successful = false)
        val withObservedCauses = summary(gaps, unresolved, rejected, toolFailure)
        assertEquals(mapOf(ExecutionFailureCause.VERIFICATION to 1, ExecutionFailureCause.TOOL to 1), withObservedCauses.failureRuns)
    }

    @Test
    fun ambiguousOrLegacyTerminalRecordsDoNotInventIntelligenceClassifications() {
        val legacy = event(1, RunDiagnosticKind.RUN_TERMINAL).copy(successful = true)
        val conflict = legacy.copy(eventId = "conflict", terminalIntelligenceOutcome = RunTerminalIntelligenceOutcome.ANSWER_WITH_GAPS)
        assertEquals(0, summary(legacy).degradedDeliveries)
        assertEquals(0, summary(legacy, conflict).degradedDeliveries)
        assertTrue(summary(legacy, conflict).failureRuns.isEmpty())
        assertEquals(0, summary(conflict, legacy.copy(eventId = "failed", successful = false)).degradedDeliveries)
    }
}
