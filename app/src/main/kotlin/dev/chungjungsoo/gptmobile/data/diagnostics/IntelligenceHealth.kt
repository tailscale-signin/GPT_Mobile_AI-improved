package dev.chungjungsoo.gptmobile.data.diagnostics

/** A cause is a stable category. Never use provider text, identifiers or task content as a group key. */
internal enum class ExecutionFailureCause(val label: String) {
    CONTEXT("Context capacity"),
    AUTHORIZATION("Authorization"),
    QUOTA("Rate limit"),
    TRANSPORT("Provider transport"),
    STORAGE("Storage"),
    OUTPUT("Output limit"),
    VERIFICATION("Verification"),
    BUDGET("Tool budget"),
    TOOL("Tool execution"),
    TIMEOUT("Deadline"),
    PROVIDER("Provider"),
    UNKNOWN("Unclassified");

    companion object {
        fun from(code: String?, status: Int? = null, limited: Boolean = false): ExecutionFailureCause {
            val key = code?.take(96)?.uppercase().orEmpty()
            return when {
                status == 429 || "RATE_LIMIT" in key || "QUOTA" in key -> QUOTA
                status == 401 || status == 403 || "AUTH" in key || "PERMISSION" in key -> AUTHORIZATION
                status == 413 || "CONTEXT" in key || "PROMPT_TOO_LONG" in key -> CONTEXT
                "STORAGE" in key || "DATABASE" in key || "SQLITE" in key -> STORAGE
                limited || "OUTPUT_LIMIT" in key || key == OutputContinuationDiagnosis.FAILURE || key == OutputContinuationDiagnosis.STOP -> OUTPUT
                "BUDGET" in key -> BUDGET
                status == 408 || status == 504 || "TIMEOUT" in key || "DEADLINE" in key -> TIMEOUT
                "STREAM" in key || "TRANSPORT" in key || "NETWORK" in key -> TRANSPORT
                "VERIFICATION" in key || "EVIDENCE" in key -> VERIFICATION
                "TOOL" in key -> TOOL
                status != null && status in 500..599 || "PROVIDER" in key -> PROVIDER
                else -> UNKNOWN
            }
        }
    }
}

internal data class IntelligenceObservation(
    val receipt: SearchEffortReceipt,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val elapsedMillis: Long?
)

/** Use the same measured, final receipts for totals and individual run details. */
private fun observation(group: List<RunDiagnosticEvent>): IntelligenceObservation? {
    val receipt = group.filter { it.searchEffort != null }
        .maxWithOrNull(compareBy({ it.capturedAtMillis }, { it.sequence }))?.searchEffort ?: return null
    val invocations = group.filter { !it.invocationId.isNullOrBlank() }.groupBy { it.invocationId }
    val finished = invocations.values.map { events ->
        events.singleOrNull { it.kind == RunDiagnosticKind.INVOCATION_FINISHED }?.takeIf { it.measured == true }
    }
    fun tokens(input: Boolean): Long? {
        if (finished.isEmpty()) return null
        var total = 0L
        for (call in finished) {
            val count = (if (input) call?.inputTokens else call?.outputTokens) ?: return null
            if (count < 0 || count > Long.MAX_VALUE - total) return null
            total += count
        }
        return total
    }
    val end = group.singleOrNull { it.kind == RunDiagnosticKind.RUN_TERMINAL }
    val elapsed = end?.monotonicNanos?.let { last ->
        val start = group.filter { it.kind == RunDiagnosticKind.INPUT_PERSISTED && it.processSession == end.processSession }
            .mapNotNull { it.monotonicNanos }.minOrNull()
        start?.takeIf { it >= 0L && it <= last }?.let { (last - it) / 1_000_000L }
    }
    return IntelligenceObservation(receipt, tokens(true), tokens(false), elapsed)
}

/** Data for the bounded journal window only. Never infer success from a missing final receipt. */
internal data class IntelligenceHealth(
    val runs: Int,
    val settled: Int,
    val completed: Int,
    val measuredCalls: Int,
    val measuredTokens: Long?,
    val tokensPerCompletedCall: Long?,
    val modelCalls: Int,
    val modelCompletions: Int,
    val modelMedianMillis: Long?,
    val roles: Map<RunDiagnosticRole, Int>,
    val evidence: Int,
    val coverageMet: Int,
    val conflicts: Int?,
    val tools: RunJournalToolCoverageSnapshot,
    val failureRuns: Map<ExecutionFailureCause, Int>,
    val observations: List<IntelligenceObservation>,
    val captureGaps: Boolean,
    val degradedDeliveries: Int = 0,
    val reconciliationDeliveries: Int = 0
) {
    companion object {
        fun from(snapshot: RunJournalSnapshot): IntelligenceHealth {
            val events = snapshot.events.distinctBy { it.eventId }
            val runs = events.groupBy { it.runId }.values
            val tools = RunJournalToolCoverage()
            events.forEach { tools.observe(it.kind.name, it.toolCallDigest, it.successful) }
            val terminals = runs.mapNotNull { group ->
                group.filter { it.kind == RunDiagnosticKind.RUN_TERMINAL }.map { it.successful }.distinct().singleOrNull()
            }
            // Legacy terminal success measures delivery only. New content-free
            // terminal classifications identify a degraded subset without claiming
            // that the remaining deliveries were factually verified.
            val intelligenceOutcomes = runs.mapNotNull { group ->
                val terminal = group.filter { it.kind == RunDiagnosticKind.RUN_TERMINAL }
                if (terminal.isNotEmpty() && terminal.all { it.successful == true }) {
                    terminal.map { it.terminalIntelligenceOutcome }.distinct().singleOrNull()
                } else {
                    null
                }
            }
            val observations = runs.mapNotNull(::observation)
            val acquired = observations.mapNotNull { it.receipt.evidence }
            val conflicts = acquired.mapNotNull { it.claimCoverage?.potentiallyConflictingClusters }
            val calls = events.filter { it.kind == RunDiagnosticKind.INVOCATION_FINISHED && !it.invocationId.isNullOrBlank() }
                .groupBy { it.runId to it.invocationId }.values.mapNotNull { it.singleOrNull() }
            val durations = calls.mapNotNull { it.elapsedMillis?.takeIf { value -> value >= 0 } }.sorted()
            var measured = 0
            var tokens = 0L
            var successfulTokens = 0L
            var successfulMeasured = 0
            for (call in calls) {
                val input = call.inputTokens ?: continue
                val output = call.outputTokens ?: continue
                if (call.measured != true ||
                    input < 0 ||
                    output < 0 ||
                    input > Long.MAX_VALUE - output ||
                    tokens > Long.MAX_VALUE - input - output
                ) {
                    continue
                }
                measured++
                tokens += input + output
                if (call.successful == true) {
                    successfulTokens += input + output
                    successfulMeasured++
                }
            }
            val activity = events.filter {
                it.kind == RunDiagnosticKind.INVOCATION_STARTED && !it.invocationId.isNullOrBlank()
            }.distinctBy { it.runId to it.invocationId }.groupingBy { it.role }.eachCount()
            val failures = runs.flatMap { group ->
                val causes = mutableSetOf<ExecutionFailureCause>()
                group.forEach { event ->
                    event.providerFailure?.let { failure ->
                        causes += ExecutionFailureCause.from(failure.errorCode, failure.httpStatus, failure.outputLimitReached)
                    }
                    event.searchEffort?.recovery?.failureCode?.let { causes += ExecutionFailureCause.from(it) }
                    when (event.kind) {
                        RunDiagnosticKind.PROGRESS_DEADLINE -> causes += ExecutionFailureCause.TIMEOUT
                        RunDiagnosticKind.VERIFICATION_REJECTED -> causes += ExecutionFailureCause.VERIFICATION
                        RunDiagnosticKind.TOOL_RESULT -> if (event.successful == false) {
                            causes += if (event.toolOutcome == "BUDGET_EXHAUSTED") ExecutionFailureCause.BUDGET else ExecutionFailureCause.TOOL
                        }
                        RunDiagnosticKind.RUN_TERMINAL -> {
                            if (event.successful == false) causes += ExecutionFailureCause.UNKNOWN
                            if (event.terminalIntelligenceOutcome == RunTerminalIntelligenceOutcome.ANSWER_WITH_GAPS) causes += ExecutionFailureCause.VERIFICATION
                            if (event.terminalIntelligenceOutcome == RunTerminalIntelligenceOutcome.RECONCILIATION_REQUIRED) causes += ExecutionFailureCause.TOOL
                        }
                        else -> Unit
                    }
                }
                if (causes.size > 1) causes.remove(ExecutionFailureCause.UNKNOWN)
                causes
            }.groupingBy { it }.eachCount()
            return IntelligenceHealth(
                runs.size,
                terminals.size,
                terminals.count { it },
                measured,
                tokens.takeIf { measured > 0 },
                if (successfulMeasured > 0) successfulTokens / successfulMeasured else null,
                calls.count { it.successful != null },
                calls.count { it.successful == true },
                durations.getOrNull((durations.size - 1) / 2),
                activity,
                acquired.size,
                acquired.count { it.pagesRead > 0 && it.pagesRead >= it.requiredPageReads && it.unresolvedReasons.isEmpty() },
                conflicts.takeIf { it.isNotEmpty() && it.size == acquired.size }?.sum(),
                tools.snapshot(),
                failures,
                observations.take(50),
                snapshot.storageFailed ||
                    snapshot.missingBatches > 0 ||
                    snapshot.missingSequences > 0 ||
                    snapshot.droppedEvents > 0 ||
                    snapshot.intentionallyOmittedBatches > 0 ||
                    events.any { it.kind == RunDiagnosticKind.CAPTURE_GAP },
                degradedDeliveries = intelligenceOutcomes.count { it == RunTerminalIntelligenceOutcome.ANSWER_WITH_GAPS },
                reconciliationDeliveries = intelligenceOutcomes.count { it == RunTerminalIntelligenceOutcome.RECONCILIATION_REQUIRED }
            )
        }
    }
}
