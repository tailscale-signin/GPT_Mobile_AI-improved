package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.util.UUID

/** Dedicated audits and accepted engineering experiments keep their own explicit replay path. */
internal fun BenchmarkBatch.supportsCurrentSuiteRetry(): Boolean = targetedRetestOfRunId == null &&
    engineeringPlan == null &&
    effortComparisonPlan == null &&
    items.none { it.effortTrial != null } &&
    audit == null &&
    items.none { it.auditModelBinding != null } &&
    mode in setOf(BenchmarkMode.STANDARD, BenchmarkMode.QUICK, BenchmarkMode.FULL, BenchmarkMode.DIAGNOSTIC, BenchmarkMode.PERFORMANCE)

/** A profile-level action cannot widen into retries for every failed profile in a batch. */
internal fun BenchmarkBatch.retryCandidates(now: Long, onlyRunId: String? = null): List<BenchmarkQueueItem> {
    if (effortComparisonPlan != null || items.any { it.effortTrial != null }) return emptyList()
    if (onlyRunId != null && items.count { it.runId == onlyRunId } != 1) return emptyList()
    return items.filter { item ->
        (onlyRunId == null || item.runId == onlyRunId) &&
            item.state in setOf(BenchmarkQueueState.FAILED, BenchmarkQueueState.BLOCKED, BenchmarkQueueState.INTERRUPTED) &&
            (item.failure?.nextEligibleAt?.let { it <= now } ?: true)
    }
}

internal fun BenchmarkBatch.replayManifestIssue(): String? {
    val manifest = caseManifest ?: when (mode) {
        BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.DELEGATION, BenchmarkMode.APP_AUDIT -> return null
        else -> benchmarkSuiteForVersion(suiteVersion, mode, fixtureRotationSeed ?: 0)
    }
    if (manifest.isEmpty()) return "FIXTURE_INVALID: The saved suite has no available cases."
    return benchmarkManifestIssue(manifest)
}

/** A retest gets new request identities. The source batch and its frozen manifest remain evidence. */
internal fun benchmarkRetryBatch(
    previous: BenchmarkBatch,
    eligibleItems: List<BenchmarkQueueItem>,
    now: Long,
    localEnvironment: String,
    policy: BenchmarkExecutionPolicy,
    currentSuite: Boolean = false,
    newId: () -> String = { UUID.randomUUID().toString() }
): BenchmarkBatch {
    require(previous.effortComparisonPlan == null && previous.items.none { it.effortTrial != null }) { "Use Compare Instant–PRO to accept a fresh paired effort experiment. A subset retry cannot replace one side of the saved comparison." }
    require(previous.engineeringPlan == null) { "Engineering comparisons must start a new accepted experiment." }
    require(eligibleItems.isNotEmpty()) { "No eligible profiles were selected for the retest." }
    require(!currentSuite || previous.supportsCurrentSuiteRetry()) { "This audit requires its dedicated start action." }
    val batchId = newId()
    val seed = if (currentSuite) previous.fixtureRotationSeed ?: benchmarkHash(batchId).take(12).toLong(16) else previous.fixtureRotationSeed
    val manifest = if (currentSuite) BenchmarkSuiteRegistry.cases(previous.mode, checkNotNull(seed)) else previous.caseManifest
    val next = previous.copy(
        id = batchId,
        createdAt = now,
        state = BenchmarkBatchState.QUEUED,
        suiteVersion = if (currentSuite) BenchmarkSuiteRegistry.VERSION else previous.suiteVersion,
        activeOrdinal = null,
        endedAt = null,
        stopOrigin = null,
        retryOfBatchId = previous.id,
        storageWarning = null,
        localEnvironment = localEnvironment,
        executionPolicy = policy,
        fixtureRotationSeed = seed,
        caseManifest = manifest,
        redactedEndpointProfileUids = emptySet(),
        engineeringPauseReason = null,
        setupMode = BenchmarkSetupMode.FULL_QUALIFICATION,
        items = eligibleItems.mapIndexed { ordinal, item ->
            item.copy(
                ordinal = ordinal,
                runId = newId(),
                retryOfRunId = item.runId,
                state = BenchmarkQueueState.QUEUED,
                failure = null,
                startedAt = null,
                endedAt = null,
                activeCaseId = null,
                completedCases = 0,
                resumeCommittedCases = false
            )
        }
    )
    require(next.replayManifestIssue() == null) { next.replayManifestIssue().orEmpty() }
    return next
}

/**
 * Select positively unstarted fixtures or a retired speed warmup whose dependent was never dispatched.
 * The operator starts a separate, fully qualified diagnostic experiment.
 */
internal fun benchmarkBlockedWorkloadCases(source: BenchmarkRun): List<BenchmarkCase> {
    if (source.effortTrial != null) return emptyList()
    if (source.mode != BenchmarkMode.STANDARD ||
        source.suiteVersion != BenchmarkSuiteRegistry.VERSION ||
        source.targetedRetestOfRunId != null ||
        source.local ||
        !source.finished ||
        source.canceled ||
        source.resumedFromCheckpoint ||
        source.stoppedReason != null ||
        source.executionPolicy == null
    ) {
        return emptyList()
    }
    val seed = source.fixtureRotationSeed ?: return emptyList()
    val readiness = source.readiness?.takeIf { it.independentCasesReady } ?: return emptyList()
    val canonical = benchmarkSuiteForVersion(source.suiteVersion, source.mode, seed)
    val adapted = BenchmarkWorkloadPlanner.adapt(canonical, source.fixtureContextTokens, 1280)
    if (canonical.isEmpty() || source.caseManifest != adapted) return emptyList()
    val observed = source.samples.groupBy { it.testId }
    if (observed.keys != canonical.map { it.id }.toSet() || observed.values.any { it.size != 1 }) return emptyList()
    val selected = linkedSetOf<String>()
    val cutoff = benchmarkRetiredWarmup(source, adapted)
    if (cutoff != null) {
        val dependents = adapted.filter { !it.warmup && it.category == "speed" && it.dependsOn.size == 1 && cutoff.testId in it.dependsOn }
        dependents.forEach { fixture ->
            val sample = observed.getValue(fixture.id).single()
            val expected = benchmarkUnmetDependency(fixture, listOf(cutoff))
            if (sample.matchesUnstarted(fixture, expected)) {
                selected += cutoff.testId
                selected += fixture.id
            }
        }
    }
    canonical.zip(adapted).forEach { (original, fixture) ->
        val expected = benchmarkReadinessDisposition(fixture, readiness)
        if (observed.getValue(fixture.id).single().matchesUnstarted(fixture, expected) && original.dependsOn.all { it in selected }) {
            selected += original.id
        }
    }
    return canonical.filter { it.id in selected }
}

private fun BenchmarkSample.matchesUnstarted(fixture: BenchmarkCase, expected: BenchmarkSample?): Boolean {
    if (expected == null) return false
    val expectedCause = expected.causedByEventId ?: expected.failure?.eventId ?: return false
    return dispositionOnly &&
        requestDispatched == false &&
        requestAdmitted != true &&
        terminalReceived != true &&
        providerHttpStatus == null &&
        runtimeExecutions.isEmpty() &&
        physicalRequestIds.isEmpty() &&
        invocationIds.isEmpty() &&
        gatewayJobIdHash == null &&
        !knownExecuted() &&
        outcome == expected.outcome &&
        failureCategory == expected.failureCategory &&
        (causedByEventId ?: failure?.eventId) == expectedCause &&
        category == fixture.category &&
        workload == fixture.workload &&
        fixtureContentHash == expected.fixtureContentHash &&
        validatorVersion == fixture.validatorVersion
}

/** A lost acknowledgement, repeated physical identity or ambiguous terminal usage cannot seed another attempt. */
private fun benchmarkRetiredWarmup(source: BenchmarkRun, fixtures: List<BenchmarkCase>): BenchmarkSample? {
    val fixture = fixtures.singleOrNull { it.warmup && it.category == "speed" } ?: return null
    val sample = source.samples.singleOrNull { it.testId == fixture.id } ?: return null
    val round = sample.rounds.singleOrNull() ?: return null
    val physical = sample.physicalRequestIds.singleOrNull()?.takeIf(String::isNotBlank) ?: return null
    val physicalHash = benchmarkRequestIdentityHash(physical) ?: return null
    val ids = sample.readinessPhysicalIdentities()
    val others = source.samples.filter { it.testId != fixture.id } + source.readiness?.probes.orEmpty().mapNotNull { it.sample }
    val match = sample.warmup &&
        sample.category == fixture.category &&
        sample.workload == fixture.workload &&
        sample.fixtureContentHash == fixture.contentHash &&
        sample.validatorVersion == fixture.validatorVersion &&
        sample.failure?.code == BENCHMARK_OUTPUT_BUDGET_EXHAUSTED &&
        !sample.failure.eventId.isNullOrBlank() &&
        !sample.attemptId.isNullOrBlank() &&
        sample.remoteOutputBudgetRetired() &&
        sample.requestAdmitted == true &&
        sample.outputBudgetPolicy == BENCHMARK_VISIBLE_ANSWER_POLICY &&
        sample.outputTokens == sample.effectiveRequestOutputTokens &&
        sample.reasoningTokens != null &&
        sample.reasoningTokens in 1..sample.outputTokens &&
        !sample.estimatedTokens &&
        !round.estimatedOutput &&
        sample.reasoningTokenConfidence == "final_reported" &&
        round.reasoningTokenConfidence == "final_reported" &&
        sample.outputTokenConfidence == "final_reported" &&
        round.outputTokenConfidence == "final_reported" &&
        sample.reasoningTokens == round.reasoningTokens &&
        sample.outputTokens == round.outputTokens &&
        round.finishReason == sample.finishReason &&
        round.reasoningControls.all {
            it.physicalAttemptIdHash == null || it.physicalAttemptIdHash == physicalHash
        } &&
        others.none { it.attemptId == sample.attemptId || it.readinessPhysicalIdentities().any(ids::contains) }
    return sample.takeIf { match }
}

internal fun benchmarkWarmupRetestBudget(source: BenchmarkRun?, current: BenchmarkRun, base: BenchmarkOutputBudgetDecision): BenchmarkOutputBudgetDecision {
    if (source == null ||
        base.category != "speed" ||
        source.id != current.targetedRetestOfRunId ||
        source.configKey != current.configKey ||
        source.appCommit != current.appCommit ||
        !source.appCommit.matches(Regex("[0-9a-f]{40}")) ||
        source.installedApkSetSha256?.matches(Regex("[0-9a-f]{64}")) != true ||
        source.installedApkSetSha256 != current.installedApkSetSha256 ||
        source.executionPolicy != current.executionPolicy
    ) {
        return base
    }
    val retained = source.readiness?.outputBudgets?.get(base.category) ?: return base
    if (retained.binding != base.binding ||
        retained.ceilingTokens != base.ceilingTokens ||
        retained.policy != base.policy ||
        retained.visibleAnswerReserveTokens != base.visibleAnswerReserveTokens ||
        !retained.feasible
    ) {
        return base
    }
    val sample = benchmarkRetiredWarmup(source, source.caseManifest.orEmpty()) ?: return base
    if (current.caseManifest.orEmpty().none { it.id == sample.testId } || sample.effectiveRequestOutputTokens != retained.outputTokens) return base
    val debt = sample.reasoningTokens ?: return base
    val reserve = benchmarkCalibratedReasoningReserve(debt, debt, base.ceilingTokens - base.visibleAnswerReserveTokens) ?: return base
    val tokens = maxOf(base.outputTokens, retained.outputTokens, base.visibleAnswerReserveTokens + reserve)
    return base.copy(
        outputTokens = tokens,
        reasoningReserveTokens = maxOf(reserve, base.reasoningReserveTokens),
        source = "prior-terminal-warmup-requires-fresh-canary",
        sourceProbeId = sample.attemptId,
        minimumObservedReasoning = debt,
        maximumObservedReasoning = debt
    )
}

private fun benchmarkTargetedRemoteProfile(profile: PlatformV2): Boolean = profile.compatibleType in setOf(
    ClientType.OPENAI,
    ClientType.OPENROUTER,
    ClientType.ANTHROPIC,
    ClientType.GOOGLE,
    ClientType.GROQ,
    ClientType.NVIDIA
)

/** Validate the frozen subset again before any provider admission. */
internal fun benchmarkTargetedRetestMatches(batch: BenchmarkBatch, source: BenchmarkRun?, profile: PlatformV2): Boolean {
    val item = batch.items.singleOrNull() ?: return false
    if (source == null ||
        source.id.isBlank() ||
        source.batchId.isNullOrBlank() ||
        batch.id.isBlank() ||
        batch.id == source.batchId ||
        batch.retryOfBatchId != source.batchId ||
        item.runId.isBlank() ||
        item.runId == source.id ||
        item.retryOfRunId != source.id ||
        batch.targetedRetestOfRunId != source.id ||
        batch.mode != BenchmarkMode.STANDARD ||
        batch.suiteVersion != source.suiteVersion ||
        batch.fixtureRotationSeed != source.fixtureRotationSeed ||
        batch.executionPolicy != source.executionPolicy ||
        batch.setupMode != BenchmarkSetupMode.FULL_QUALIFICATION ||
        batch.engineeringPlan != null ||
        batch.audit != null ||
        batch.delegationPrimary != null ||
        batch.delegationReviewer != null ||
        batch.delegationSettings != null ||
        batch.delegationPlan != null ||
        batch.paired ||
        item.profile.uid != profile.uid ||
        item.auditModelBinding != null ||
        profile.uid != source.profileUid ||
        !benchmarkTargetedRemoteProfile(profile)
    ) {
        return false
    }
    val selected = benchmarkBlockedWorkloadCases(source)
    return selected.isNotEmpty() && batch.caseManifest == selected && benchmarkManifestIssue(selected) == null
}

/** New identities and fresh qualification, never a continuation of an uncertain request. */
internal fun benchmarkTargetedRetestBatch(
    source: BenchmarkRun,
    previous: BenchmarkBatch,
    profile: PlatformV2,
    now: Long,
    localEnvironment: String,
    newId: () -> String = { UUID.randomUUID().toString() }
): BenchmarkBatch {
    require(previous.id == source.batchId && previous.mode == source.mode && previous.supportsCurrentSuiteRetry()) { "The original Standard plan is unavailable." }
    require(previous.items.singleOrNull { it.runId == source.id }?.let { it.terminal && it.profile.uid == source.profileUid } == true) { "The source run is not a settled selected-profile experiment." }
    val policy = requireNotNull(source.executionPolicy) { "The original request policy is unavailable." }
    val selected = benchmarkBlockedWorkloadCases(source)
    require(selected.isNotEmpty()) { "No workload qualifies for a fresh targeted retest." }
    val next = BenchmarkBatch(
        id = newId(),
        mode = BenchmarkMode.STANDARD,
        createdAt = now,
        items = listOf(BenchmarkQueueItem(0, profile.benchmarkSnapshot(), newId(), benchmarkConfigKey(profile, localEnvironment, policy), retryOfRunId = source.id)),
        suiteVersion = source.suiteVersion,
        orderPolicy = "targeted-blocked-workloads-v1",
        retryOfBatchId = previous.id,
        localEnvironment = localEnvironment,
        executionPolicy = policy,
        fixtureRotationSeed = source.fixtureRotationSeed,
        caseManifest = selected,
        targetedRetestOfRunId = source.id
    )
    require(benchmarkTargetedRetestMatches(next, source, profile)) { "The selected profile or targeted plan is incompatible." }
    return next
}
