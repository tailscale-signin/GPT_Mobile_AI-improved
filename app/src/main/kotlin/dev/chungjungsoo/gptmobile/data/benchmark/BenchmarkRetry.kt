package dev.chungjungsoo.gptmobile.data.benchmark

import java.util.UUID

/** Dedicated audits and accepted engineering experiments keep their own explicit replay path. */
internal fun BenchmarkBatch.supportsCurrentSuiteRetry(): Boolean = engineeringPlan == null &&
    audit == null &&
    items.none { it.auditModelBinding != null } &&
    mode in setOf(BenchmarkMode.STANDARD, BenchmarkMode.QUICK, BenchmarkMode.FULL, BenchmarkMode.DIAGNOSTIC, BenchmarkMode.PERFORMANCE)

/** A profile-level action cannot widen into retries for every failed profile in a batch. */
internal fun BenchmarkBatch.retryCandidates(now: Long, onlyRunId: String? = null): List<BenchmarkQueueItem> {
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
