package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Queue waiting has its own budget; generation deadlines begin only after admission. */
internal const val BENCHMARK_ADMISSION_QUEUE_TIMEOUT_MS = 30_000L

internal class BenchmarkDeadlineExceededException(val stage: String) : IllegalStateException("The benchmark ${stage.replace('_', ' ')} deadline expired.")

private data class BenchmarkDeadlineValue<T>(val value: T)

/** Only this timeout's expiry is translated; a nested child timeout keeps its own identity. */
internal suspend fun <T> benchmarkWithinDeadline(stage: String, timeoutMs: Long, block: suspend () -> T): T {
    val completed = withTimeoutOrNull(timeoutMs) { BenchmarkDeadlineValue(block()) } ?: throw BenchmarkDeadlineExceededException(stage)
    return completed.value
}

internal fun benchmarkPreparationStatus(failure: BenchmarkFailure): String = when (failure.outcome()) {
    BenchmarkOutcome.TIMED_OUT -> "TIMED_OUT"
    BenchmarkOutcome.CANCELED -> if (failure.owner == "user") "CANCELED" else "INTERRUPTED"
    BenchmarkOutcome.SKIPPED -> "SKIPPED"
    else -> "FAILED"
}

internal fun benchmarkAdmissionBlockerLabels(ownerIds: List<String>, benchmarkBlocker: Boolean): List<String> =
    ownerIds.distinct().take(8).map { "${if (benchmarkBlocker) "Measurement" else "Inference"} ${benchmarkHash(it).take(12)}" }
        .ifEmpty { listOf(if (benchmarkBlocker) "Earlier queued measurement" else "Earlier queued inference") }

/** Actual failures outrank pending checks regardless of metadata ordering. Legacy receipts remain readable. */
internal fun BenchmarkReadinessReceipt.primaryFailure(eventId: String? = null): BenchmarkFailure? {
    rootFailure?.let { return it.copy(eventId = it.eventId ?: eventId) }
    if (ready) return null
    val required = checks.filter { it.id in requiredCheckIds }
    if (requiredCheckIds.isNotEmpty() && requiredCheckIds.all { id -> required.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }) return null
    val check = required.firstOrNull { it.status == BenchmarkReadinessStatus.FAILED && it.id !in scopedBlockedCheckIds }
        ?: required.firstOrNull { it.status == BenchmarkReadinessStatus.FAILED }
    fun BenchmarkReadinessProbe.checkId(): String = schemaDigest?.let { "json:$it" } ?: if (id == "readiness-tools") "tools" else "initialization"
    val probeSample = if (check?.sample == null) {
        probes.lastOrNull { probe ->
            !probe.passed &&
                probe.state != "RUNNING" &&
                if (check != null) {
                    check.id == probe.checkId() || check.id == "json" && probe.schemaDigest != null
                } else {
                    checks.none { it.id == probe.checkId() && it.status == BenchmarkReadinessStatus.PASSED }
                }
        }?.sample
    } else {
        null
    }
    val observed = check?.sample?.failure ?: probeSample?.failure
    if (observed != null) return observed.copy(eventId = observed.eventId ?: check?.sample?.attemptId?.let { "$it:failure" } ?: eventId)
    val blocker = check ?: required.firstOrNull { it.status != BenchmarkReadinessStatus.PASSED }
    if (blocker == null && requiredCheckIds.all { id -> required.any { it.id == id } }) return null
    return BenchmarkFailure(
        blocker?.sample?.failureCategory ?: "READINESS_NOT_VERIFIED",
        "readiness",
        blocker?.sample?.error ?: blocker?.detail ?: "Required readiness checks were not positively verified.",
        owner = "benchmark",
        failureScope = BenchmarkFailureScope.PROFILE,
        eventId = blocker?.sample?.attemptId?.let { "$it:failure" } ?: eventId
    )
}

/** Every declared check receives a final disposition, even if an earlier check stopped preparation. */
internal fun BenchmarkReadinessReceipt.terminalReadiness(at: Long, failureEventId: String, failure: BenchmarkFailure? = null): BenchmarkReadinessReceipt {
    val root = (failure ?: rootFailure ?: primaryFailure(failureEventId))?.let { it.copy(eventId = it.eventId ?: failureEventId) }
    val byId = checks.associateBy { it.id }
    val terminal = checks.map { check ->
        if (check.id in requiredCheckIds && check.status in setOf(BenchmarkReadinessStatus.UNKNOWN, BenchmarkReadinessStatus.NOT_REQUIRED)) {
            check.copy(status = BenchmarkReadinessStatus.NOT_STARTED, detail = "Not attempted because an earlier readiness check did not complete successfully.", causedByEventId = root?.eventId)
        } else {
            check
        }
    } + requiredCheckIds.filter { it !in byId }.map { id ->
        BenchmarkReadinessCheck(id, BenchmarkReadinessStatus.NOT_STARTED, "Not attempted because an earlier readiness check did not complete successfully.", causedByEventId = root?.eventId)
    }
    return copy(finishedAt = at, checks = terminal, rootFailure = root)
}

/** Shared result/UI/export cause selection never substitutes an unstarted case for setup failure. */
internal fun BenchmarkRun.primaryFailure(): BenchmarkFailure? =
    preparation?.failure ?: readiness?.takeUnless { it.independentCasesReady }?.primaryFailure("$id:readiness:failure")
        ?: samples.firstOrNull { !it.dispositionOnly && (it.outcome == BenchmarkOutcome.FAILED || it.executionFailure() || it.failure != null || it.failureCategory != null || it.cleanupReceipt == "cleanup_unconfirmed_local_blocked") }?.let { sample ->
            sample.failure ?: BenchmarkFailure(sample.failureCategory ?: "MODEL_QUALITY", sample.runtimeStage ?: "validation", sample.error ?: "A case did not meet its fixture requirements.", scope = "request", failureScope = BenchmarkFailureScope.REQUEST, eventId = sample.attemptId?.let { "$it:failure" })
        } ?: readiness?.primaryFailure("$id:readiness:failure")

/** Recovery observes interruption but cannot invent when the lost process stopped measuring. */
internal fun BenchmarkRun.withInterruptedPreparation(origin: BenchmarkStopOrigin): BenchmarkRun {
    val receipt = preparation?.takeIf { it.status in setOf("WAITING", "RUNNING") } ?: return this
    val failure = benchmarkTerminationFailure(CancellationException(), receipt.stage, origin, receipt.eventId)
    return copy(
        preparation = receipt.copy(
            status = benchmarkPreparationStatus(failure),
            endedAt = null,
            elapsedMs = null,
            lastObservedElapsedMs = receipt.elapsedMs ?: receipt.lastObservedElapsedMs,
            failure = failure
        ),
        preflightDurationMs = null,
        stoppedReason = failure.message
    )
}

/** Manifest accounting points to one root incident without inventing a fixture execution. */
internal fun benchmarkUnattemptedDisposition(test: BenchmarkCase, cause: BenchmarkFailure): BenchmarkSample {
    val code = when (cause.code) {
        "USER_STOP" -> "RUN_STOPPED_BY_USER"
        "USER_SKIP" -> "USER_SKIP"
        "SERVICE_INTERRUPTION", "PROCESS_INTERRUPTION" -> "RUN_INTERRUPTED"
        "SKIPPED_DEPENDENCY" -> "SKIPPED_DEPENDENCY"
        "SKIPPED_CAPABILITY_READINESS" -> "SKIPPED_CAPABILITY_READINESS"
        else -> if (cause.failureScope == BenchmarkFailureScope.DEPENDENCY) "SKIPPED_DEPENDENCY" else "RUN_STOPPED_BY_FAILURE"
    }
    val detail = when (code) {
        "RUN_STOPPED_BY_USER" -> "Not run because the benchmark was stopped by the user."
        "USER_SKIP" -> "Not run because the profile was skipped by the user."
        "RUN_INTERRUPTED" -> "Not run because benchmark execution was interrupted."
        "RUN_STOPPED_BY_FAILURE" -> "Not run because the profile or runtime could not safely continue."
        "SKIPPED_CAPABILITY_READINESS" -> cause.message
        else -> cause.message.takeIf { cause.code == "SKIPPED_DEPENDENCY" } ?: "Not run because a required earlier operation did not finish."
    }
    val disposition = BenchmarkFailure(
        code,
        "not_started",
        detail,
        owner = if (cause.owner == "user") "user" else "benchmark",
        scope = "dependency",
        failureScope = if (cause.owner == "user") BenchmarkFailureScope.USER else BenchmarkFailureScope.DEPENDENCY,
        recoveryAction = if (cause.owner == "user") BenchmarkRecoveryAction.HONOR_USER_STOP else BenchmarkRecoveryAction.SKIP_DEPENDENTS
    )
    return BenchmarkSample(
        test.id, test.label, test.category, BenchmarkOutcome.SKIPPED,
        error = detail, failureCategory = code, failure = disposition,
        runtimeStage = "not_started", requestDispatched = false, requestAdmitted = false,
        workload = test.workload, warmup = test.warmup, tokenBasis = ReferenceTextTokenizer.VERSION,
        validatorVersion = test.validatorVersion, fixtureContentHash = test.contentHash,
        fixtureHash = benchmarkHash(test.id + "\u0000" + test.prompt + "\u0000" + test.expected),
        repeatIndex = test.repeatIndex, dispositionOnly = true, causedByEventId = cause.eventId,
        evidenceScope = "MANIFEST_DISPOSITION_ONLY"
    )
}

/**
 * Ordinary remote Standard benchmarks may resume ONLY between committed cases.
 * An interrupted/in-flight attempt, changed profile/manifest, unknown receipt or
 * nonremote execution keeps the existing interrupted-run behavior.
 */
internal fun benchmarkCanResumeCommittedCases(
    batch: BenchmarkBatch,
    item: BenchmarkQueueItem,
    run: BenchmarkRun,
    attempts: List<BenchmarkAttempt>,
    currentCommit: String
): Boolean {
    if (batch.mode != BenchmarkMode.STANDARD || batch.engineeringPlan != null || batch.audit != null || item.auditModelBinding != null || run.local) return false
    if (batch.stopOrigin !in setOf(null, BenchmarkStopOrigin.PROCESS_INTERRUPTION) || item.activeCaseId != null || run.canceled || run.cancellationOrigin !in setOf(null, BenchmarkStopOrigin.PROCESS_INTERRUPTION)) return false
    if (currentCommit.isBlank() || run.appCommit != currentCommit || run.fixtureExecutionPolicy != BENCHMARK_FIXTURE_EXECUTION_POLICY) return false
    if (run.id != item.runId || run.batchId != batch.id || run.profileUid != item.profile.uid || run.configKey != item.configKey || run.executionPolicy != batch.executionPolicy) return false
    if (item.profile.compatibleType.name != run.provider || item.profile.model != run.model || item.profile.uid in batch.redactedEndpointProfileUids) return false
    if (run.preparation?.status != "COMPLETED" || run.preparation?.failure != null || run.readiness?.ready != true) return false
    val plan = batch.caseManifest ?: return false
    if (run.caseManifest != plan || run.fixtureContextTokens != null || run.plannedTrials != plan.size || plan.map { it.id }.distinct().size != plan.size) return false
    if (run.fixtureManifestHash != benchmarkHash(plan.joinToString("\n") { it.id + it.prompt + it.expected })) return false
    if (run.samples.isEmpty() || run.samples.size >= plan.size || run.samples.map { it.testId } != plan.take(run.samples.size).map { it.id }) return false
    val owned = attempts.filter { it.runId == run.id }
    if (owned.map { it.id }.distinct().size != owned.size || owned.any { it.dispatchUncertain || it.state != "TERMINAL" || it.requestDispatched == null }) return false
    val byId = owned.associateBy { it.id }
    if (owned.size != run.samples.size) return false
    return run.samples.zip(plan).all { (sample, test) ->
        val attempt = sample.attemptId?.let(byId::get) ?: return@all false
        !sample.dispositionOnly &&
            sample.fixtureContentHash == test.contentHash &&
            sample.validatorVersion == test.validatorVersion &&
            sample.terminalReceived == true &&
            sample.requestDispatched == true &&
            sample.cleanupReceipt == "not_required" &&
            sample.runtimeExecutions.isEmpty() &&
            sample.runtimeCleanup == null &&
            sample.recoveryAction() == BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES &&
            attempt.caseId == test.id &&
            attempt.batchId == batch.id &&
            attempt.ordinal == item.ordinal &&
            attempt.requestDispatched == true &&
            attempt.sample == sample
    }
}
