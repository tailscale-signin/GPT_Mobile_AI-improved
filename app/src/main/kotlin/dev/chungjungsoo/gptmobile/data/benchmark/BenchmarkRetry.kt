package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.util.UUID

/** Dedicated audits and accepted engineering experiments keep their own explicit replay path. */
internal fun BenchmarkBatch.supportsCurrentSuiteRetry(): Boolean = targetedRetestOfRunId == null &&
    engineeringPlan == null &&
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

/**
 * Select canonical Standard fixtures positively prevented from dispatch by readiness.
 * Failed or uncertain attempts are not replayed. Dependencies must also be selected.
 */
internal fun benchmarkBlockedWorkloadCases(source: BenchmarkRun): List<BenchmarkCase> {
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
    val readiness = source.readiness?.takeIf { it.independentCasesReady && it.scopedBlockedCheckIds.isNotEmpty() } ?: return emptyList()
    val canonical = benchmarkSuiteForVersion(source.suiteVersion, source.mode, seed)
    val adapted = BenchmarkWorkloadPlanner.adapt(canonical, source.fixtureContextTokens, 1280)
    if (canonical.isEmpty() || source.caseManifest != adapted) return emptyList()
    val observed = source.samples.groupBy { it.testId }
    if (observed.keys != canonical.map { it.id }.toSet() || observed.values.any { it.size != 1 }) return emptyList()
    val selected = linkedSetOf<String>()
    return canonical.zip(adapted).mapNotNull { (original, fixture) ->
        val expected = benchmarkReadinessDisposition(fixture, readiness) ?: return@mapNotNull null
        val sample = observed.getValue(fixture.id).single()
        val expectedCause = expected.causedByEventId ?: expected.failure?.eventId
        val actualCause = sample.causedByEventId ?: sample.failure?.eventId
        val unstarted = sample.dispositionOnly &&
            sample.requestDispatched == false &&
            sample.requestAdmitted != true &&
            sample.terminalReceived != true &&
            sample.providerHttpStatus == null &&
            sample.runtimeExecutions.isEmpty() &&
            sample.physicalRequestIds.isEmpty() &&
            sample.invocationIds.isEmpty() &&
            sample.gatewayJobIdHash == null &&
            !sample.knownExecuted()
        if (unstarted &&
            sample.outcome == expected.outcome &&
            sample.failureCategory == "SKIPPED_CAPABILITY_READINESS" &&
            expectedCause != null &&
            actualCause == expectedCause &&
            sample.category == fixture.category &&
            sample.workload == fixture.workload &&
            sample.fixtureContentHash == expected.fixtureContentHash &&
            original.dependsOn.all { it in selected }
        ) {
            selected += original.id
            original
        } else {
            null
        }
    }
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
    require(selected.isNotEmpty()) { "No positively unstarted readiness-blocked workload can be retested." }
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
