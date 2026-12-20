package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

/** Axes overlap deliberately: a recovered workflow can still fail its original strict contract. */
@Serializable
data class BenchmarkOutcomeSummary(
    val planned: Int?,
    val supportedPlanned: Int?,
    val recorded: Int,
    val executed: Int,
    val terminalObserved: Int,
    val strictPassed: Int,
    val evaluableAnswers: Int,
    val evaluablePassed: Int,
    val plannedSuccessPercent: Double?,
    val conditionalQualityPercent: Double?,
    val workflowObserved: Int,
    val workflowCompleted: Int,
    val workflowUnknown: Int,
    val firstPassWorkflowObserved: Int,
    val firstPassWorkflowCompleted: Int,
    val recoveredWorkflowObserved: Int,
    val recoveredWorkflowCompleted: Int,
    val assistedDelivered: Int,
    val recoveryAdditionalRounds: Int?,
    val recoveryInputTokens: Long?,
    val recoveryOutputTokens: Long?,
    val recoveryElapsedMs: Long?,
    val settingsConfirmed: Int,
    val settingsUnconfirmed: Int,
    val completePopulation: Boolean,
    val policy: String = "benchmark-outcome-axes-v1",
    val recoveryCostScope: String = "subsequent model rounds after the first rejected or unhelpful call; includes necessary remaining work, not causal overhead; assisted final repair is separate",
    /** Additional observations, not inputs to the historical strict score. */
    val independentEvidence: BenchmarkIndependentOutcomeEvidence? = null
)

@Serializable
data class BenchmarkIndependentOutcomeEvidence(
    val terminalCases: Int,
    val factualValueObserved: Int,
    val factualValueMatched: Int,
    val factualValueUnknown: Int,
    val verifiedWorkflowAnswerDelivered: Int,
    val verifiedWorkflowAnswerObserved: Int,
    val correctedFormatDeliveries: Int,
    val successfulFinalRepairs: Int,
    val nonProgressSuccessfulCalls: Int,
    val exclusivelyNonProgressRounds: Int,
    val publicProgressObserved: Int,
    val duplicateCaseIdentities: Int,
    val policy: String = "benchmark-independent-outcome-evidence-v1",
    /** Null for historical exports without this projection. */
    val workloadEvidence: List<BenchmarkWorkloadOutcomeEvidence>? = null,
    /** Scored case IDs excluded because another case claimed their execution identity. */
    val overlappingExecutionCases: Int? = null
)

/** Recorded workload and evidence scope are retained; a fixture is not live engineering proof. */
@Serializable
data class BenchmarkWorkloadOutcomeEvidence(
    val category: String,
    val workload: String,
    val evidenceScope: String,
    val terminalCases: Int,
    val strictPassed: Int,
    val factualValueObserved: Int,
    val factualValueMatched: Int,
    val workflowAnswerObserved: Int,
    val workflowAnswerDelivered: Int,
    val verifiedEfficiency: BenchmarkVerifiedWorkflowEfficiency? = null
)

/** Only original verified workflow deliveries qualify; these are observations, not scores. */
@Serializable
data class BenchmarkVerifiedWorkflowEfficiency(
    val verifiedCases: Int,
    val timedCases: Int,
    val medianEndToEndMs: Double?,
    val p95EndToEndMs: Double?,
    val casesWithTerminalRounds: Int,
    val medianRecordedRounds: Double?,
    val casesWithCompleteCallEvidence: Int,
    val relevantSuccessfulCalls: Long,
    val observedSuccessfulCalls: Long,
    val policy: String = "benchmark-verified-workflow-efficiency-v1"
)

/** A receipt identity and its ordinal must both be unambiguous within the case. */
private fun benchmarkUniqueCallEvidence(sample: BenchmarkSample): List<BenchmarkFixtureCallReceipt> {
    val groups = sample.fixtureCallReceipts.groupBy { it.callIdHash }
    val ordinalOwners = sample.fixtureCallReceipts.groupBy { it.ordinal }
    return groups.values.mapNotNull { copies ->
        copies.distinct().singleOrNull()?.takeIf { receipt ->
            receipt.callIdHash.isNotBlank() &&
                receipt.ordinal > 0 &&
                receipt.round >= 0 &&
                ordinalOwners[receipt.ordinal]?.map { it.callIdHash }?.distinct()?.size == 1
        }
    }
}

private fun benchmarkSettledCallEvidence(receipt: BenchmarkFixtureCallReceipt): Boolean = when (receipt.disposition) {
    "EXECUTED_SUCCESS" -> receipt.dispatched == true && receipt.schemaValid == true && receipt.relevantProgress != null
    "EXECUTED_EXPECTED_ERROR", "EXECUTED_ERROR" -> receipt.dispatched == true
    "REJECTED_BUDGET", "REJECTED_BEFORE_DISPATCH" -> receipt.dispatched == false
    else -> false
}

private fun benchmarkCompleteCallInventory(sample: BenchmarkSample, unique: List<BenchmarkFixtureCallReceipt>): Boolean {
    val assessment = sample.toolAssessment ?: return false
    return unique.isNotEmpty() &&
        unique.size == assessment.attemptedCalls &&
        unique.size == sample.fixtureCallReceipts.map { it.callIdHash }.distinct().size &&
        unique.map { it.ordinal }.sorted().withIndex().all { (index, ordinal) -> ordinal == index + 1 } &&
        unique.sortedBy { it.ordinal }.zipWithNext().all { (left, right) -> left.round <= right.round } &&
        unique.count { it.disposition == "EXECUTED_SUCCESS" } == assessment.successfulCalls &&
        unique.all(::benchmarkSettledCallEvidence)
}

private fun benchmarkVerifiedWorkflowEfficiency(samples: List<BenchmarkSample>): BenchmarkVerifiedWorkflowEfficiency {
    val verified = samples.filter { benchmarkVerifiedWorkflowAnswer(it) == true }
    val times = benchmarkDistribution(verified.mapNotNull { it.endToEndDurationMs?.takeIf { ms -> ms > 0 }?.toDouble() })
    val rounds = verified.mapNotNull { sample ->
        val recorded = sample.rounds
        recorded.size.toDouble().takeIf {
            recorded.isNotEmpty() &&
                recorded.all { round -> round.terminalReceived && round.round >= 0 } &&
                recorded.map { round -> round.round }.distinct().size == recorded.size
        }
    }
    val calls = verified.mapNotNull { sample ->
        val assessment = sample.toolAssessment ?: return@mapNotNull null
        val unique = benchmarkUniqueCallEvidence(sample)
        if (!benchmarkCompleteCallInventory(sample, unique)) return@mapNotNull null
        val successful = unique.filter { it.disposition == "EXECUTED_SUCCESS" }
        val invalidSuccessfulReceipt = successful.any {
            it.dispatched != true || it.schemaValid != true || it.relevantProgress == null
        }
        if (successful.size != assessment.successfulCalls || invalidSuccessfulReceipt) return@mapNotNull null
        successful
    }
    return BenchmarkVerifiedWorkflowEfficiency(
        verified.size, times.count, times.median, times.p95,
        rounds.size, DynamicScoreEngine.median(rounds), calls.size,
        calls.sumOf { receipts -> receipts.count { it.relevantProgress == true }.toLong() },
        calls.sumOf { it.size.toLong() },
        policy = "benchmark-verified-workflow-efficiency-v5"
    )
}

internal fun benchmarkWorkloadOutcomeEvidence(terminal: List<BenchmarkSample>): List<BenchmarkWorkloadOutcomeEvidence> =
    terminal.filter { it.category !in setOf("speed", "performance", IntelligenceBenchmark.CATEGORY) }
        .groupBy { Triple(it.category, it.workload, it.evidenceScope) }
        .map { (identity, samples) ->
            val factual = samples.map { it.validation?.factualCorrect }
            val workflow = samples.filter { it.category == "tools" }.map(::benchmarkVerifiedWorkflowAnswer)
            BenchmarkWorkloadOutcomeEvidence(
                identity.first, identity.second, identity.third, samples.size,
                samples.count { it.outcome == BenchmarkOutcome.PASSED },
                factual.count { it != null }, factual.count { it == true },
                workflow.count { it != null }, workflow.count { it == true },
                verifiedEfficiency = if (identity.first == "tools") benchmarkVerifiedWorkflowEfficiency(samples) else null
            )
        }.sortedWith(compareBy({ it.category }, { it.workload }, { it.evidenceScope }))

/**
 * Keep raw strict grades intact. Count only unique, executed, terminal observations.
 * A factual-value match is the validator's observation, not proof of a complete
 * correct answer; in particular, a tool result may contain a matching value without
 * meeting the workflow or output contract. A non-progress round is observational,
 * not a causal latency or token-saving estimate.
 */
private fun benchmarkOverlappingExecutionCaseIds(samples: List<BenchmarkSample>): Set<String> {
    val owners = mutableMapOf<Pair<String, String>, String>()
    val conflicts = mutableSetOf<String>()
    for (sample in samples) {
        if (sample.dispositionOnly) continue
        fun record(kind: String, identity: String?) {
            if (identity.isNullOrBlank()) return
            val previous = owners.putIfAbsent(kind to identity, sample.testId)
            if (previous != null && previous != sample.testId) {
                conflicts += previous
                conflicts += sample.testId
            }
        }
        record("attempt", sample.attemptId)
        record("logical", sample.logicalRequestId)
        sample.physicalRequestIds.forEach { record("physical", it) }
    }
    return conflicts
}

internal fun benchmarkIndependentTerminalCases(samples: List<BenchmarkSample>): List<BenchmarkSample> =
    benchmarkIndependentTerminalCases(samples, benchmarkOverlappingExecutionCaseIds(samples))

private fun benchmarkIndependentTerminalCases(
    samples: List<BenchmarkSample>,
    conflictingCaseIds: Set<String>
): List<BenchmarkSample> =
    samples.filterNot { it.warmup || it.dispositionOnly || it.testId in conflictingCaseIds }.groupBy { it.testId }.values.mapNotNull { it.singleOrNull() }.filter {
        it.terminalReceived == true && it.knownExecuted() && it.outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)
    }

internal fun benchmarkVerifiedWorkflowAnswer(sample: BenchmarkSample): Boolean? {
    val workflow = sample.toolAssessment?.workflowCompleted
    val validation = sample.validation
    return when {
        workflow == false -> false
        workflow != true || validation == null -> null
        !benchmarkAcceptanceSuccessfulTransport(sample) || benchmarkAcceptanceOutputCutoff(sample) != false -> null
        !benchmarkRepairFinishAllowed(sample.finishReason) -> null
        validation.factualCorrect == false || validation.formatCompliant == false || validation.protocolCompliant == false -> false
        validation.factualCorrect == true && validation.formatCompliant == true && validation.protocolCompliant == true -> true
        else -> null
    }
}

internal fun benchmarkIndependentOutcomeEvidence(samples: List<BenchmarkSample>): BenchmarkIndependentOutcomeEvidence {
    val groups = samples.filterNot { it.warmup || it.dispositionOnly }.groupBy { it.testId }
    val conflictingCaseIds = benchmarkOverlappingExecutionCaseIds(samples)
    val terminal = benchmarkIndependentTerminalCases(samples, conflictingCaseIds)
    val answers = terminal.filter { it.category !in setOf("speed", "performance", IntelligenceBenchmark.CATEGORY) }
    val factual = answers.map { it.validation?.factualCorrect }
    val workflows = terminal.filter { it.category == "tools" }.map(::benchmarkVerifiedWorkflowAnswer)
    fun nonProgress(call: BenchmarkFixtureCallReceipt) =
        call.dispatched == true && call.schemaValid == true && call.disposition == "EXECUTED_SUCCESS" && call.relevantProgress == false
    // Individual valid observations can survive an incomplete inventory. A whole
    // non-progress round cannot be established if other calls may be missing.
    var nonProgressCalls = 0
    var nonProgressRounds = 0
    terminal.forEach { sample ->
        val unique = benchmarkUniqueCallEvidence(sample)
        nonProgressCalls += unique.count(::nonProgress)
        if (benchmarkCompleteCallInventory(sample, unique)) {
            nonProgressRounds += unique.groupBy { it.round }.values.count { calls -> calls.all(::nonProgress) }
        }
    }
    return BenchmarkIndependentOutcomeEvidence(
        terminalCases = terminal.size,
        factualValueObserved = factual.count { it != null },
        factualValueMatched = factual.count { it == true },
        factualValueUnknown = factual.count { it == null },
        verifiedWorkflowAnswerDelivered = workflows.count { it == true },
        verifiedWorkflowAnswerObserved = workflows.count { it != null },
        correctedFormatDeliveries = terminal.count { it.assistedOutcome?.let { outcome -> outcome.correctedFormat && outcome.verifiedWorkflow && outcome.deliveredAnswerMatches } == true },
        successfulFinalRepairs = terminal.count { sample ->
            sample.assistedOutcome?.let { outcome ->
                outcome.verifiedFinalRepairDelivery() && outcome.repair?.validation?.gradePassed == true
            } == true
        },
        nonProgressSuccessfulCalls = nonProgressCalls,
        exclusivelyNonProgressRounds = nonProgressRounds,
        publicProgressObserved = terminal.count { (it.firstPublicProgressMs ?: -1L) >= 0L },
        duplicateCaseIdentities = groups.count { (_, entries) -> entries.size > 1 },
        policy = "benchmark-independent-outcome-evidence-v7",
        workloadEvidence = benchmarkWorkloadOutcomeEvidence(terminal),
        overlappingExecutionCases = groups.keys.count { it in conflictingCaseIds }
    )
}

/** Legacy assisted receipts may have task validation but no detailed validation object. */
private fun BenchmarkAssistedOutcome.verifiedFinalRepairDelivery(): Boolean =
    repair?.let {
        it.requestDispatched == true &&
            it.terminalReceived &&
            it.outcome == "PASSED" &&
            it.validation?.gradePassed != false &&
            taskValidationPassed == true
    } == true

/** A recorded original match alone is not an assisted delivery. */
private fun BenchmarkAssistedOutcome.verifiedAssistedDelivery(): Boolean {
    val corrected = correctedFormat && verifiedWorkflow && deliveredAnswerMatches
    return corrected || verifiedFinalRepairDelivery()
}

internal fun benchmarkOutcomeSummary(run: BenchmarkRun): BenchmarkOutcomeSummary {
    val samples = run.samples.filterNot { it.warmup }.distinctBy { it.testId }
    val planned = benchmarkPlannedMeasuredTrials(run)
    val supported = planned?.let { (it - samples.count { sample -> sample.outcome == BenchmarkOutcome.UNSUPPORTED }).coerceAtLeast(0) }
    val passed = samples.count { it.outcome == BenchmarkOutcome.PASSED }
    val evaluable = samples.filter {
        it.completed &&
            it.category !in setOf("speed", "performance", IntelligenceBenchmark.CATEGORY) &&
            (it.outputCharacters > 0 || it.preview.isNotBlank()) &&
            it.failureCategory != "FIXTURE_INVALID"
    }
    val workflow = samples.filter { it.category == "tools" }.map { it.toolAssessment }
    fun BenchmarkToolAssessment.hasRecoveryEvidence(): Boolean =
        recoveredWorkflowCompleted == true ||
            recoveryAdditionalRounds != null ||
            recoveryInputTokens != null ||
            recoveryOutputTokens != null ||
            recoveryElapsedMs != null

    // Keep historical strict case handling, but do not select conflicting recovery receipts.
    val recoveryCases = run.samples.filter { !it.warmup && it.category == "tools" }.groupBy { it.testId }
    val recoverySamples = recoveryCases.values.flatten().distinct().filter {
        it.toolAssessment?.hasRecoveryEvidence() == true
    }
    val conflictingRecoveryCases = recoveryCases.values.any { copies ->
        copies.distinct().size > 1 && copies.any { it.toolAssessment?.hasRecoveryEvidence() == true }
    }
    val ambiguousRecovery = conflictingRecoveryCases || benchmarkAmbiguousEffortIdentity(recoverySamples)
    val recovery = workflow.filterNotNull().filter { it.hasRecoveryEvidence() }
    fun sumKnownLong(values: List<Long?>): Long? {
        if (ambiguousRecovery || values.isEmpty()) return null
        var total = 0L
        for (value in values) {
            if (value == null || value < 0 || Long.MAX_VALUE - total < value) return null
            total += value
        }
        return total
    }
    fun sumKnownInt(values: List<Int?>): Int? =
        sumKnownLong(values.map { it?.toLong() })?.takeIf { it <= Int.MAX_VALUE }?.toInt()
    val complete = planned != null && run.finished && !run.canceled && run.stoppedReason == null && samples.size == planned
    return BenchmarkOutcomeSummary(
        planned, supported, samples.size, samples.count { it.knownExecuted() }, samples.count { it.terminalReceived == true },
        passed, evaluable.size, evaluable.count { it.outcome == BenchmarkOutcome.PASSED },
        if (complete && supported != null && supported > 0) 100.0 * passed / supported else null,
        evaluable.takeIf { it.isNotEmpty() }?.let { 100.0 * it.count { sample -> sample.outcome == BenchmarkOutcome.PASSED } / it.size },
        workflow.count { it?.workflowCompleted != null }, workflow.count { it?.workflowCompleted == true }, workflow.count { it?.workflowCompleted == null },
        workflow.count { it?.firstPassWorkflowCompleted != null }, workflow.count { it?.firstPassWorkflowCompleted == true },
        workflow.count { it?.recoveredWorkflowCompleted != null }, workflow.count { it?.recoveredWorkflowCompleted == true },
        benchmarkIndependentTerminalCases(run.samples).count { it.assistedOutcome?.verifiedAssistedDelivery() == true },
        sumKnownInt(recovery.map { it.recoveryAdditionalRounds }),
        sumKnownLong(recovery.map { it.recoveryInputTokens?.toLong() }),
        sumKnownLong(recovery.map { it.recoveryOutputTokens?.toLong() }),
        sumKnownLong(recovery.map { it.recoveryElapsedMs }),
        samples.count { it.effectiveSettingsConfirmed == true }, samples.count { it.effectiveSettingsConfirmed != true }, complete,
        policy = "benchmark-outcome-axes-v3",
        independentEvidence = benchmarkIndependentOutcomeEvidence(run.samples)
    )
}
