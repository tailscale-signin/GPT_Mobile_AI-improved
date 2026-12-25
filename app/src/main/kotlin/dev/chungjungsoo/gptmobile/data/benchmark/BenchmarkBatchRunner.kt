package dev.chungjungsoo.gptmobile.data.benchmark

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.audit.AppAuditModelQualificationException
import dev.chungjungsoo.gptmobile.data.audit.AppAuditRunner
import dev.chungjungsoo.gptmobile.data.audit.AppAuditSelectedModelServices
import dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory
import dev.chungjungsoo.gptmobile.data.audit.appAuditModelBenchmarkIssue
import dev.chungjungsoo.gptmobile.data.audit.interrupted
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localruntime.AdmissionOutcome
import dev.chungjungsoo.gptmobile.data.localruntime.InferenceAdmission
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntime
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.pricing.ProviderPricingRepository
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Await a supervised child in the healthy queue parent. A child abort cannot cancel siblings. */
internal suspend fun <T> benchmarkProfileIsolated(block: suspend () -> T, failed: suspend (Exception) -> T, onChild: (Deferred<T>?) -> Unit = {}): T = supervisorScope {
    val child = async { block() }
    onChild(child)
    try {
        child.await()
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        if (failure is BenchmarkStorageFailure) throw failure
        failed(failure)
    } finally {
        onChild(null)
    }
}

/** Application-owned durable traversal, shared by single, standard batch and delegation. */
@Singleton
class BenchmarkBatchRunner @Inject constructor(
    private val store: BenchmarkStore,
    private val chats: ChatRepository,
    private val settings: SettingRepository,
    private val runtime: LocalRuntime,
    @param:ApplicationContext private val context: Context,
    private val appAuditRunner: AppAuditRunner? = null,
    private val auditModels: AppAuditSelectedModelServices? = null,
    private val pricing: ProviderPricingRepository? = null,
    private val engineeringExecutor: BenchmarkEngineeringExternalExecutor? = null,
    private val secretVault: dev.chungjungsoo.gptmobile.data.security.SecretVault? = null,
    private val environmentCollector: dev.chungjungsoo.gptmobile.data.audit.AppAuditEnvironmentCollector = dev.chungjungsoo.gptmobile.data.audit.AppAuditEnvironmentCollector(context)
) {
    @Volatile private var child: Deferred<BenchmarkRun>? = null

    @Volatile private var activeId: String? = null

    @Volatile private var activeOrdinal: Int? = null

    @Volatile private var requestedStop: BenchmarkStopOrigin? = null

    @Volatile private var localCleanupBlocked = false

    private suspend fun terminationFailure(error: Throwable, stage: String, eventId: String): BenchmarkFailure {
        val origin = requestedStop ?: BenchmarkStopOrigin.SERVICE_INTERRUPTION.takeIf { error is CancellationException && !currentCoroutineContext().isActive }
        return benchmarkTerminationFailure(error, stage, origin, eventId)
    }

    internal suspend fun requestStop(id: String, origin: BenchmarkStopOrigin): Boolean {
        if (activeId != id) return false
        val ordinal = activeOrdinal
        if (origin == BenchmarkStopOrigin.USER_SKIP && ordinal == null) return false
        // Keep the origin even if storage times out, then persist before signaling cancellation.
        requestedStop = origin
        if (!store.recordStop(id, origin, ordinal)) {
            if (requestedStop == origin) requestedStop = null
            return false
        }
        if (activeId != id || origin == BenchmarkStopOrigin.USER_SKIP && activeOrdinal != ordinal) return false
        if (origin == BenchmarkStopOrigin.USER_SKIP) child?.cancel(CancellationException("USER_SKIP"))
        return true
    }

    private suspend fun checkpoint(batch: BenchmarkBatch, run: BenchmarkRun? = null, attempts: List<BenchmarkAttempt> = emptyList(), event: String = "CHECKPOINT") {
        benchmarkCheckpointWithinDeadline { store.checkpoint(batch, run, attempts, event) }
    }

    private suspend fun checkpointAfterCleanup(batchId: String, run: BenchmarkRun, attempts: List<BenchmarkAttempt> = emptyList(), event: String) = withContext(NonCancellable) {
        benchmarkCheckpointWithinDeadline {
            // The read belongs to the same bound as its write, including on Stop.
            val current = checkNotNull(store.batch(batchId))
            store.checkpoint(current, run, attempts, event)
        }
    }

    internal suspend fun run(id: String, progress: (BenchmarkProgress) -> Unit) {
        var batch = checkNotNull(store.batch(id))
        activeId = id
        requestedStop = null
        localCleanupBlocked = false
        try {
            if (batch.mode == BenchmarkMode.APP_AUDIT || batch.audit != null) {
                val runner = appAuditRunner
                if (runner == null) {
                    checkpoint(batch.copy(state = BenchmarkBatchState.COMPLETED_WITH_FAILURES, endedAt = System.currentTimeMillis(), storageWarning = "App audit execution is unavailable."), event = "AUDIT_RUNNER_UNAVAILABLE")
                } else {
                    runner.run(id, progress)
                }
                return
            }
            if (batch.engineeringPlan != null) {
                batch = reconcileEngineeringBatch(batch, progress) ?: return
                val prepared = prepareEngineeringBatch(batch, progress) ?: return
                batch = prepared
            }
            while (true) {
                currentCoroutineContext().ensureActive()
                batch = checkNotNull(store.batch(id))
                if (requestedStop in setOf(BenchmarkStopOrigin.USER_STOP, BenchmarkStopOrigin.SERVICE_INTERRUPTION)) {
                    interrupt(id, checkNotNull(requestedStop))
                    return
                }
                val item = batch.pending.firstOrNull() ?: break
                activeOrdinal = item.ordinal
                val running = item.copy(state = BenchmarkQueueState.RUNNING, startedAt = if (item.resumeCommittedCases) item.startedAt ?: System.currentTimeMillis() else System.currentTimeMillis())
                batch = batch.copy(state = BenchmarkBatchState.RUNNING, activeOrdinal = item.ordinal, stopOrigin = null, items = batch.items.map { if (it.ordinal == item.ordinal) running else it })
                checkpoint(batch, event = "PROFILE_STARTED")
                val result = benchmarkProfileIsolated(
                    block = { executeProfile(batch, running, progress) },
                    failed = { failure -> failedProfile(batch, running, failure, requestedStop == BenchmarkStopOrigin.USER_SKIP) },
                    onChild = { child = it }
                )
                val latest = checkNotNull(store.batch(id))
                if (result.samples.any { it.engineeringCleanupPending() }) {
                    checkpoint(benchmarkEngineeringPausedBatch(latest, result), result.awaitingEngineeringReconciliation(), event = "ENGINEERING_RECONCILIATION_REQUIRED")
                    return
                }
                val skipped = requestedStop == BenchmarkStopOrigin.USER_SKIP
                val failure = result.primaryFailure()
                val state = when {
                    skipped -> BenchmarkQueueState.SKIPPED
                    result.stoppedReason != null &&
                        result.samples.none { it.knownExecuted() || it.providerHttpStatus != null } &&
                        result.readiness?.probes.orEmpty().none { it.sample?.let { sample -> sample.knownExecuted() || sample.providerHttpStatus != null } == true } -> BenchmarkQueueState.BLOCKED
                    result.stoppedReason != null -> BenchmarkQueueState.FAILED
                    else -> BenchmarkQueueState.COMPLETED
                }
                val terminal = running.copy(state = state, endedAt = System.currentTimeMillis(), completedCases = benchmarkCoverage(result).executed, activeCaseId = null, failure = failure)
                batch = latest.copy(activeOrdinal = null, stopOrigin = if (skipped) null else latest.stopOrigin, items = latest.items.map { if (it.ordinal == item.ordinal) terminal else it })
                val runState = if (state == BenchmarkQueueState.COMPLETED && failure != null) "COMPLETED_WITH_FAILURES" else state.name
                checkpoint(batch, result.copy(finished = true, endedAt = terminal.endedAt, state = runState, thermalAfter = thermal(), batteryAfter = battery()), event = "PROFILE_$runState")
                activeOrdinal = null
                if (skipped) requestedStop = null
            }
            batch = checkNotNull(store.batch(id))
            val completion = batch.completionState()
            checkpoint(batch.copy(state = completion, activeOrdinal = null, endedAt = System.currentTimeMillis()), event = completion.name)
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                withTimeoutOrNull(10_000) { interrupt(id, requestedStop ?: BenchmarkStopOrigin.SERVICE_INTERRUPTION) }
            }
            throw cancel
        } catch (failure: Exception) {
            // Never dispatch the next profile after uncertain canonical persistence.
            withContext(NonCancellable) {
                withTimeoutOrNull(10_000) {
                    val latest = store.batch(id) ?: batch
                    val message = "Results could not be checkpointed. Queue paused; pending profiles are retained."
                    val now = System.currentTimeMillis()
                    val failedRun = latest.items.firstOrNull { it.state == BenchmarkQueueState.RUNNING }?.let { item -> store.history.value.firstOrNull { it.id == item.runId } }?.copy(finished = true, endedAt = now, state = "INTERRUPTED", stoppedReason = message)
                    store.checkpoint(latest.copy(state = BenchmarkBatchState.STORAGE_PAUSED, activeOrdinal = null, endedAt = now, storageWarning = message, audit = latest.audit?.interrupted(now, "STORAGE_CHECKPOINT_FAILED"), items = latest.items.map { if (it.state == BenchmarkQueueState.RUNNING) it.copy(state = BenchmarkQueueState.INTERRUPTED, endedAt = now, failure = BenchmarkFailure("STORAGE_CHECKPOINT_FAILED", "checkpoint", message, owner = "storage", scope = "batch")) else it }), failedRun, event = "STORAGE_PAUSED")
                }
            }
            throw failure
        } finally {
            activeId = null
            activeOrdinal = null
            child = null
        }
    }

    private suspend fun reconcileEngineeringBatch(batch: BenchmarkBatch, progress: (BenchmarkProgress) -> Unit): BenchmarkBatch? {
        var selectedBatch = batch
        val unresolved = store.history.value.filter { run -> run.engineeringPlan != null && run.samples.any { it.engineeringCleanupPending() } }
        for (saved in unresolved) {
            val owner = store.batch(saved.batchId ?: "")
            val item = owner?.items?.singleOrNull { it.runId == saved.id }
            val plan = saved.engineeringPlan
            if (owner == null || item == null || plan == null) {
                checkpoint(benchmarkEngineeringPausedBatch(selectedBatch, null, "An earlier request has no recoverable frozen owner. Its remote outcome must be resolved before another engineering task."), event = "ENGINEERING_RECONCILIATION_REQUIRED")
                return null
            }
            var retained = saved
            for (original in saved.samples.filter { it.engineeringCleanupPending() }) {
                val test = saved.caseManifest?.singleOrNull { it.id == original.testId }
                progress(BenchmarkProgress(saved.profileName, "Reconciling the original remote request", 0, 1))
                val updated = if (test == null || engineeringExecutor == null) {
                    original
                } else {
                    try {
                        withTimeoutOrNull(20_000) { engineeringExecutor.reconcileCleanup(item.profile, test, plan, original) } ?: original
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: BenchmarkStorageFailure) {
                        throw failure
                    } catch (_: Exception) {
                        original
                    }
                }
                retained = retained.withEngineeringSample(updated.takeIf { benchmarkEngineeringReconciliationBound(original, it) } ?: original)
            }
            if (retained.samples.any { it.engineeringCleanupPending() }) {
                val paused = benchmarkEngineeringPausedBatch(owner, retained)
                checkpoint(paused, retained.awaitingEngineeringReconciliation(), event = "ENGINEERING_RECONCILIATION_REQUIRED")
                if (owner.id != selectedBatch.id) checkpoint(benchmarkEngineeringPausedBatch(selectedBatch, null, "An earlier experiment still has an unconfirmed remote request. No new task has been dispatched."), event = "ENGINEERING_RECONCILIATION_REQUIRED")
                return null
            }
            val skipped = retained.cancellationOrigin == BenchmarkStopOrigin.USER_SKIP
            val reconciled = owner.copy(
                engineeringPauseReason = null,
                activeOrdinal = null,
                endedAt = null,
                items = owner.items.map { if (it.runId == retained.id) it.copy(state = if (skipped) BenchmarkQueueState.SKIPPED else BenchmarkQueueState.QUEUED, activeCaseId = null, failure = null, endedAt = null) else it }
            )
            retained = retained.copy(finished = skipped, state = if (skipped) "SKIPPED" else "READY_TO_RESUME", stoppedReason = if (skipped) "Skipped by user after remote reconciliation." else null)
            checkpoint(reconciled, retained, event = "ENGINEERING_REMOTE_RECONCILED")
            if (owner.id == selectedBatch.id) selectedBatch = reconciled
        }
        return selectedBatch.copy(engineeringPauseReason = null)
    }

    private suspend fun prepareEngineeringBatch(batch: BenchmarkBatch, progress: (BenchmarkProgress) -> Unit): BenchmarkBatch? {
        val plan = requireNotNull(batch.engineeringPlan)
        var observedBatch = batch
        val preparationStartedAt = System.currentTimeMillis()
        try {
            val cases = requireNotNull(batch.caseManifest) { "Frozen engineering task manifest is missing." }
            check(plan.sourceCommit == dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT && plan.matches(cases)) { "ENGINEERING_PLAN_INVALID: Frozen task identity does not match its accepted plan." }
            check(benchmarkEngineeringQueueMatches(batch, plan)) { "ENGINEERING_PLAN_INVALID: Queue profile or repeat differs from the accepted plan." }
            val external = plan.lane in setOf(BenchmarkEngineeringLane.EXECUTABLE_CODING, BenchmarkEngineeringLane.LIVE_GITHUB)
            val prepared = if (external) {
                val setupDeadlineMs = benchmarkEngineeringPreparationDeadlineMs(plan, cases.size)
                progress(BenchmarkProgress(plan.lane.label, "Verifying frozen fixtures (up to ${(setupDeadlineMs + 59_999) / 60_000} min)", 0, cases.size * batch.items.size))
                withTimeoutOrNull(setupDeadlineMs) {
                    requireNotNull(engineeringExecutor) { "ENGINEERING_EXECUTOR_UNAVAILABLE: The executable benchmark service is unavailable." }.preparePlan(plan, cases) { observed ->
                        benchmarkCheckpointWithinDeadline {
                            observedBatch = checkNotNull(store.batch(batch.id)).withEngineeringSetupObservation(observed)
                            store.checkpoint(observedBatch, event = "ENGINEERING_SETUP_ACCOUNTED")
                        }
                    }
                }
                    ?: error("ENGINEERING_PREPARATION_TIMEOUT: The execution host did not verify the frozen fixtures within the ${setupDeadlineMs / 1000}-second shared preparation limit.")
            } else {
                plan
            }
            check(prepared.matches(cases, requireExternalReceipts = true) && benchmarkPreparedPlanPreservesAcceptedScope(plan, prepared)) {
                "ENGINEERING_PLAN_CHANGED: Fixture preparation changed accepted profiles, budgets, permissions or source identity."
            }
            check(batch.items.none { it.state != BenchmarkQueueState.QUEUED } || prepared.identityDigest() == plan.identityDigest()) {
                "ENGINEERING_PLAN_CHANGED: A resumed comparison cannot change its frozen grader or fixtures."
            }
            return observedBatch.copy(engineeringPlan = prepared).also { checkpoint(it, event = "ENGINEERING_MANIFEST_VERIFIED") }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BenchmarkStorageFailure) {
            throw failure
        } catch (failure: Exception) {
            val message = dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(failure.message ?: "Engineering benchmark prerequisites are unavailable.").take(500)
            val reason = BenchmarkFailure("ENGINEERING_PREREQUISITE_UNAVAILABLE", "engineering_prerequisites", message, owner = "configuration", scope = "batch", failureScope = BenchmarkFailureScope.BATCH, eventId = "${batch.id}:engineering-preparation")
            var retained = observedBatch
            val cases = batch.caseManifest.orEmpty()
            for (item in observedBatch.pending) {
                val now = System.currentTimeMillis()
                val existing = store.history.value.firstOrNull { it.id == item.runId } ?: newRun(retained, item, item.profile, cases.size)
                val run = appendDependentSkips(
                    existing.copy(
                        caseManifest = cases,
                        fixtureManifestHash = plan.fixtureManifestHash,
                        finished = true,
                        endedAt = now,
                        state = "BLOCKED",
                        stoppedReason = message,
                        preparation = BenchmarkPreparationReceipt(requireNotNull(reason.eventId), reason.stage, "FAILED", preparationStartedAt, endedAt = now, failure = reason)
                    ),
                    cases,
                    reason
                )
                retained = retained.copy(items = retained.items.map { if (it.ordinal == item.ordinal) it.copy(state = BenchmarkQueueState.BLOCKED, endedAt = now, failure = reason) else it })
                checkpoint(retained, run, event = "ENGINEERING_PREREQUISITE_BLOCKED")
            }
            checkpoint(retained.copy(state = BenchmarkBatchState.COMPLETED_WITH_BLOCKERS, endedAt = System.currentTimeMillis(), activeOrdinal = null), event = "ENGINEERING_BLOCKED")
            return null
        }
    }

    private suspend fun executeProfile(batch: BenchmarkBatch, item: BenchmarkQueueItem, progress: (BenchmarkProgress) -> Unit): BenchmarkRun {
        verifyAuditModelBinding(item)
        check(item.auditModelBinding == null || batch.mode !in setOf(BenchmarkMode.DELEGATION, BenchmarkMode.APP_AUDIT)) { "An audit model benchmark requires an independent selected-profile suite." }
        val savedProfiles = settings.fetchPlatformV2s()
        fun authenticate(frozen: PlatformV2): PlatformV2 {
            if (frozen.compatibleType != ClientType.LITERT_LM && frozen.uid in batch.redactedEndpointProfileUids) {
                throw BenchmarkProviderFailureException(
                    "Start a new benchmark for ${frozen.name} to use its current endpoint.",
                    "BENCHMARK_ENDPOINT_REDACTED"
                )
            }
            val current = savedProfiles.firstOrNull { it.uid == frozen.uid } ?: error("PROFILE_UNAVAILABLE: ${frozen.name} was deleted.")
            return frozen.copy(token = current.token, secretRef = frozen.secretRef ?: current.secretRef)
        }
        val target = authenticate(item.profile)
        val primary = batch.delegationPrimary?.let(::authenticate) ?: target
        val reviewer = batch.delegationReviewer?.let(::authenticate)
        val usesLocal = listOfNotNull(primary, target, reviewer).any { it.compatibleType == ClientType.LITERT_LM }
        val policy = batch.executionPolicy ?: BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
        val engineering = batch.engineeringPlan
        val externalEngineering = engineering?.lane in setOf(BenchmarkEngineeringLane.EXECUTABLE_CODING, BenchmarkEngineeringLane.LIVE_GITHUB)
        val plan = benchmarkEffortCaseManifest(batch, item) ?: when (batch.mode) {
            BenchmarkMode.CPU_EXPERIMENT -> BenchmarkCpuExperiment.cases(item.runId)
            BenchmarkMode.DELEGATION -> delegationBenchmarkSuite(batch.delegationPlan ?: BenchmarkMode.QUICK, batch.paired)
            else -> benchmarkSuiteForVersion(batch.suiteVersion, batch.mode, batch.fixtureRotationSeed ?: 0)
        }
        val retestSource = batch.targetedRetestOfRunId?.let { sourceId ->
            val source = store.history.value.singleOrNull { it.id == sourceId }
            check(benchmarkTargetedRetestMatches(batch, source, target)) { "TARGETED_RETEST_SCOPE_UNVERIFIED: Start again from the original Standard result." }
            source
        }
        require(plan.isNotEmpty()) { "FIXTURE_INVALID: Unknown suite ${batch.suiteVersion}" }
        benchmarkManifestIssue(plan)?.let { throw BenchmarkProviderFailureException(it, "FIXTURE_INVALID") }
        val outputPolicy = benchmarkOutputBudgetPolicy(batch.suiteVersion)
        val preflightContext = BenchmarkRequestContext(policy, plannedRequestCategories = plan.map { it.requestCategoryFor(policy) }.toSet(), outputBudgetPolicy = outputPolicy).withEffortTrial(item.effortTrial)
        // Persist the exact accepted suite before admission. A canceled 14-case smoke
        // audit must never be reconstructed as the default 114-action full audit.
        val previous = if (engineering != null || item.resumeCommittedCases) store.history.value.firstOrNull { it.id == item.runId } else null
        if (item.resumeCommittedCases) {
            val retained = checkNotNull(previous) { "FIXTURE_RESUME_CHECKPOINT_MISSING" }
            check(savedProfiles.singleOrNull { it.uid == item.profile.uid }?.benchmarkSnapshot() == item.profile) { "FIXTURE_RESUME_PROFILE_CHANGED" }
            check(benchmarkCanResumeCommittedCases(batch, item, retained, store.attemptsForBatch(batch.id), dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT)) { "FIXTURE_RESUME_IDENTITY_OR_RETIREMENT_UNVERIFIED" }
        } else if (previous != null) {
            check(previous.engineeringPlan?.identityDigest() == engineering?.identityDigest() && previous.caseManifest == plan && previous.configKey == item.configKey && previous.engineeringContextVariant == item.engineeringContextVariant) { "ENGINEERING_RESUME_IDENTITY_CHANGED" }
        }
        var run = (previous ?: newRun(batch, item, primary, plan.size)).copy(
            caseManifest = plan,
            finished = false,
            endedAt = null,
            stoppedReason = null,
            state = "RUNNING",
            canceled = false,
            cancellationOrigin = if (item.resumeCommittedCases) null else previous?.cancellationOrigin,
            resumedFromCheckpoint = item.resumeCommittedCases || previous?.resumedFromCheckpoint == true,
            engineeringPlan = engineering,
            fixtureExecutionPolicy = if (previous != null && previous.samples.isNotEmpty() && previous.fixtureExecutionPolicy != benchmarkFixtureExecutionPolicy(batch.suiteVersion)) "mixed-legacy-fixture-execution" else benchmarkFixtureExecutionPolicy(batch.suiteVersion),
            fixtureManifestHash = engineering?.fixtureManifestHash ?: benchmarkHash(plan.joinToString("\n") { it.id + it.prompt + it.expected })
        )
        var stage = "preflight"
        var currentCaseFailureEventId: String? = null
        val preflightStarted = android.os.SystemClock.elapsedRealtime()
        val previousPreparationMs = previous?.let { it.preparation?.elapsedMs ?: it.preflightDurationMs }
        fun preparationElapsedMs(): Long? {
            val current = (android.os.SystemClock.elapsedRealtime() - preflightStarted).coerceAtLeast(0)
            return if (previous == null) current else previousPreparationMs?.plus(current)
        }
        var preparationQueueStarted: Long? = null
        run = run.copy(preparation = BenchmarkPreparationReceipt("${run.id}:preparation", "configuration", "RUNNING", previous?.preparation?.startedAt ?: System.currentTimeMillis(), elapsedMs = preparationElapsedMs()))
        checkpoint(batch, run, event = "PREFLIGHT")
        try {
            listOfNotNull(primary, target, reviewer).distinctBy { it.uid }.forEach { profile ->
                benchmarkProfileConfigurationIssue(profile, checkCredentials = true)?.let { throw BenchmarkProviderFailureException(it, "PROFILE_CONFIGURATION_INVALID") }
            }
            run = run.copy(preparation = requireNotNull(run.preparation).copy(stage = "admission", status = "WAITING", elapsedMs = preparationElapsedMs(), queueWaitMs = 0, queueDeadlineMs = BENCHMARK_ADMISSION_QUEUE_TIMEOUT_MS))
            checkpointAfterCleanup(batch.id, run, event = "PREPARATION_WAITING")
            progress(BenchmarkProgress(item.profile.name, "Waiting for resources", item.ordinal * plan.size, batch.items.size * plan.size))
            preparationQueueStarted = android.os.SystemClock.elapsedRealtime()
            val contextTokens = InferenceAdmission.benchmark(
                ownerId = "benchmark:${run.id}:preparation",
                queueTimeoutMillis = BENCHMARK_ADMISSION_QUEUE_TIMEOUT_MS,
                onState = { observation ->
                    val receipt = requireNotNull(run.preparation)
                    val updated = when (observation) {
                        is AdmissionOutcome.Waiting -> receipt.copy(stage = "admission", status = "WAITING", elapsedMs = preparationElapsedMs(), queueWaitMs = observation.queueMillis, blockerLabels = benchmarkAdmissionBlockerLabels(observation.blockingOwners, observation.benchmarkBlocker))
                        is AdmissionOutcome.Acquired -> receipt.copy(stage = "preflight", status = "RUNNING", elapsedMs = preparationElapsedMs(), queueWaitMs = observation.lease.queueMillis)
                        is AdmissionOutcome.Released -> null
                    }
                    if (updated != null) {
                        run = run.copy(preparation = updated)
                        checkpointAfterCleanup(batch.id, run, event = "PREPARATION_PHASE")
                    }
                }
            ) {
                try {
                    benchmarkWithinDeadline("preflight", 60_000) {
                        verifyAuditModelBinding(item)
                        check(batch.mode !in setOf(BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.PERFORMANCE) || target.compatibleType == ClientType.LITERT_LM) { "UNSUPPORTED_CAPABILITY: Native performance diagnostics require an on-device profile." }
                        if (usesLocal) {
                            checkLocalConditions()
                            validateEnvironment(batch)
                        }
                        check(!usesLocal || !localCleanupBlocked) { "NATIVE_QUARANTINED: Previous native cleanup was not acknowledged." }
                        withContext(preflightContext) { chats.validateBenchmarkProfile(primary) }
                        if (batch.mode == BenchmarkMode.DELEGATION) withContext(preflightContext) { chats.validateBenchmarkProfile(target) }
                        reviewer?.let { withContext(preflightContext) { chats.validateBenchmarkProfile(it) } }
                        if (batch.mode == BenchmarkMode.DELEGATION) null else withContext(preflightContext) { chats.benchmarkContextTokens(primary) }
                    }
                } finally {
                    val cleanup = cleanupLocal(usesLocal, "benchmark:${run.id}:preflight")
                    run = run.copy(cleanupReceipt = benchmarkCleanupLabel(cleanup), runtimeCleanup = cleanup, preflightDurationMs = preparationElapsedMs(), runtimeSnapshot = if (usesLocal) runtime.state.value else null)
                    checkpointAfterCleanup(batch.id, run, event = "PREFLIGHT_CLEANUP")
                }
            }
            val preparationElapsed = preparationElapsedMs()
            run = run.copy(preflightDurationMs = preparationElapsed, preparation = requireNotNull(run.preparation).copy(status = "COMPLETED", endedAt = System.currentTimeMillis(), elapsedMs = preparationElapsed))
            checkpointAfterCleanup(batch.id, run, event = "PREPARATION_FINISHED")
            val suite = if (engineering != null || item.effortTrial != null) {
                plan
            } else {
                when (batch.mode) {
                    BenchmarkMode.DELEGATION -> plan
                    BenchmarkMode.PERFORMANCE -> BenchmarkPerformanceSuite.adapt(plan, contextTokens)
                    else -> BenchmarkWorkloadPlanner.adapt(plan, contextTokens, if (batch.suiteVersion >= 8) 1280 else 1024)
                }
            }
            val supportsTools = chats.supportsBenchmarkTools(primary)
            if (item.resumeCommittedCases) {
                val retained = checkNotNull(previous)
                val capabilities = setOf("text", "structured", "reasoning") + if (supportsTools) setOf("tools") else emptySet()
                check(contextTokens == null && suite == retained.caseManifest && retained.capabilityManifest == capabilities) { "FIXTURE_RESUME_CAPABILITY_CHANGED" }
            }
            run = run.copy(fixtureContextTokens = contextTokens, caseManifest = suite, capabilityManifest = setOf("text", "structured", "reasoning") + if (supportsTools) setOf("tools") else emptySet(), fixtureManifestHash = engineering?.fixtureManifestHash ?: benchmarkHash(suite.joinToString("\n") { it.id + it.prompt + it.expected }))
            if (externalEngineering) {
                val now = System.currentTimeMillis()
                run = run.copy(
                    readiness = BenchmarkReadinessReceipt(
                        now,
                        now,
                        listOf(BenchmarkReadinessCheck("frozen_fixture", BenchmarkReadinessStatus.PASSED, "Fixture and grader identities verified; model execution is measured by each task.")),
                        setOf("frozen_fixture"),
                        executionPolicy = policy
                    )
                )
                checkpointAfterCleanup(batch.id, run, event = "ENGINEERING_READINESS_FINISHED")
            }
            if (!item.resumeCommittedCases && !externalEngineering && batch.suiteVersion >= 10 && batch.mode !in setOf(BenchmarkMode.QUICK, BenchmarkMode.DELEGATION)) {
                stage = "readiness"
                progress(BenchmarkProgress(item.profile.name, "Checking benchmark readiness", item.ordinal * suite.size, batch.items.size * suite.size))
                run = run.copy(readinessBinding = currentSetupBinding(batch, primary, requireNotNull(run.fixtureManifestHash)))
                val quick = if (batch.setupMode == BenchmarkSetupMode.QUICK_RETEST) benchmarkQuickRetestSource(store.history.value, run, suite, System.currentTimeMillis()) else null
                checkpointAfterCleanup(batch.id, run, event = "READINESS_BINDING")
                val readiness = BenchmarkReadinessRunner(
                    metadata = { tools, schema -> withContext(BenchmarkRequestContext(policy, schema, readinessProbe = true, outputBudgetPolicy = outputPolicy).withEffortTrial(item.effortTrial)) { chats.benchmarkReadiness(primary, tools, schema) } },
                    execute = { test, request, retained ->
                        progress(BenchmarkProgress(item.profile.name, test.label, item.ordinal * suite.size, batch.items.size * suite.size))
                        executeReadinessProbe(batch, item, run.id, primary, test, request.withEffortTrial(item.effortTrial), supportsTools, usesLocal, retained)
                    },
                    persist = { receipt ->
                        run = run.copy(readiness = receipt, structuredOutputMode = receipt.structuredOutputMode, structuredSchemaModes = receipt.schemaModes, verifiedStructuredCompatibilityKeys = receipt.verifiedStructuredCompatibilityKeys)
                        checkpointAfterCleanup(batch.id, run, event = "READINESS_CHECKPOINT")
                    },
                    failureEventId = "${run.id}:readiness:failure"
                ).run(
                    suite,
                    policy,
                    usesLocal,
                    supportsTools,
                    scopedCapabilities = batch.mode == BenchmarkMode.STANDARD && item.auditModelBinding == null && primary.compatibleType in setOf(ClientType.OPENAI, ClientType.OPENROUTER, ClientType.ANTHROPIC, ClientType.GOOGLE, ClientType.GROQ, ClientType.NVIDIA),
                    quickRetest = quick,
                    setupRefreshReason = if (batch.setupMode == BenchmarkSetupMode.QUICK_RETEST && quick == null) "No recent compatible setup record. Full readiness refresh is required." else null,
                    revalidateReuse = { run.readinessBinding != null && currentSetupBinding(batch, primary, requireNotNull(run.fixtureManifestHash)) == run.readinessBinding },
                    outputBudgetPolicy = outputPolicy,
                    initialOutputBudgets = if (policy == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1) {
                        emptyMap()
                    } else {
                        suite.map { it.requestCategoryFor(policy) }.distinct().mapNotNull { category ->
                            benchmarkOutputBudget(primary, category, outputPolicy)?.let { base -> category to benchmarkWarmupRetestBudget(retestSource, run, base) }
                        }.toMap()
                    }
                )
                if (!readiness.independentCasesReady) {
                    val cause = readiness.primaryFailure("${run.id}:readiness:failure")
                        ?: BenchmarkFailure("READINESS_NOT_VERIFIED", "readiness", "Required readiness checks were not positively verified.", owner = "benchmark", scope = "profile", failureScope = BenchmarkFailureScope.PROFILE, eventId = "${run.id}:readiness:failure")
                    return appendDependentSkips(run.copy(stoppedReason = cause.message), suite, cause)
                }
                checkpointAfterCleanup(batch.id, run, event = "READINESS_FINISHED")
            }
            val unsupportedBands = run.samples.filter { it.failureCategory == "UNSUPPORTED_INPUT_BAND" }.mapTo(mutableSetOf()) { it.workload }
            val updateCaseRun: (BenchmarkRun) -> Unit = { run = it }
            for ((index, test) in suite.withIndex()) {
                currentCoroutineContext().ensureActive()
                if ((engineering != null || item.resumeCommittedCases) && run.samples.any { it.testId == test.id }) continue
                // No admission lease, attempt identity or generation receipt for an unmet dependency.
                val capability = benchmarkReadinessDisposition(test, run.readiness)
                if (capability != null) {
                    run = run.copy(samples = run.samples + capability)
                    checkpointAfterCleanup(batch.id, run, event = "CASE_CAPABILITY_SKIPPED")
                    continue
                }
                val dependency = benchmarkUnmetDependency(test, run.samples)
                if (dependency != null) {
                    run = run.copy(samples = run.samples + dependency)
                    checkpointAfterCleanup(batch.id, run, event = "CASE_DEPENDENCY_SKIPPED")
                    continue
                }
                stage = "request"
                val attemptId = "${run.id}:${test.id}:0"
                currentCaseFailureEventId = "$attemptId:failure"
                executeProfileCase(
                    batch = batch,
                    item = item,
                    initialRun = run,
                    test = test,
                    index = index,
                    suiteSize = suite.size,
                    attemptId = attemptId,
                    primary = primary,
                    target = target,
                    reviewer = reviewer,
                    policy = policy,
                    supportsTools = supportsTools,
                    usesLocal = usesLocal,
                    engineering = engineering,
                    externalEngineering = externalEngineering,
                    unsupportedBands = unsupportedBands,
                    progress = progress,
                    updateRun = updateCaseRun
                )
                val last = run.samples.last()
                if (last.engineeringCleanupPending()) return run.awaitingEngineeringReconciliation()
                if (last.recoveryAction(batch.recoveryPolicy == "INDEPENDENT_CASES_AFTER_CONFIRMED_CLEANUP_V1") !in setOf(BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES, BenchmarkRecoveryAction.SKIP_DEPENDENTS)) {
                    val failure = last.failure ?: BenchmarkFailure(last.failureCategory ?: "EXECUTION_FAILED", "request", last.error ?: "The profile did not finish this request.")
                    return appendDependentSkips(run.copy(stoppedReason = failure.message), suite, failure)
                }
            }
            return run
        } catch (error: Exception) {
            return retainProfileFailure(
                batch, run, stage, currentCaseFailureEventId, error, primary, policy, plan,
                preparationQueueStarted, ::preparationElapsedMs
            )
        }
    }

    private suspend fun retainProfileFailure(
        batch: BenchmarkBatch,
        current: BenchmarkRun,
        stage: String,
        currentCaseFailureEventId: String?,
        error: Exception,
        primary: PlatformV2,
        policy: BenchmarkExecutionPolicy,
        plan: List<BenchmarkCase>,
        preparationQueueStarted: Long?,
        preparationElapsedMs: () -> Long?
    ): BenchmarkRun {
        var run = current
        if (error is BenchmarkStorageFailure) throw error
        if (run.samples.any { it.engineeringCleanupPending() }) {
            if (error is CancellationException) throw error
            return run.awaitingEngineeringReconciliation()
        }
        val failureStage = if (stage == "preflight") run.preparation?.stage ?: "preflight" else stage
        val eventId = when (stage) {
            "preflight" -> requireNotNull(run.preparation).eventId
            "readiness" -> run.readiness?.probes?.lastOrNull()?.sample?.failure?.eventId ?: "${run.id}:readiness:failure"
            else -> currentCaseFailureEventId ?: "${run.id}:profile-failure"
        }
        val failure = terminationFailure(error, failureStage, eventId)
        if (stage == "readiness") run = run.copy(readiness = run.readiness?.terminalReadiness(System.currentTimeMillis(), eventId, failure))
        if (stage == "preflight" && failure.stage == "admission" && primary.compatibleType == ClientType.LLAMA) {
            val checkId = if (failure.code.startsWith("SELECTED_MODEL_")) "initialization" else "reasoning_control"
            val finishedAt = System.currentTimeMillis()
            run = run.copy(
                readiness = BenchmarkReadinessReceipt(
                    run.startedAt,
                    finishedAt,
                    listOf(BenchmarkReadinessCheck(checkId, BenchmarkReadinessStatus.FAILED, failure.message)),
                    setOf(checkId),
                    executionPolicy = policy
                )
            )
        }
        val retained = if (stage == "preflight") {
            val elapsed = preparationElapsedMs()
            val preparation = requireNotNull(run.preparation).let { receipt ->
                receipt.copy(
                    status = benchmarkPreparationStatus(failure),
                    endedAt = System.currentTimeMillis(),
                    elapsedMs = elapsed,
                    queueWaitMs = if (receipt.stage == "admission") preparationQueueStarted?.let { (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0) } else receipt.queueWaitMs,
                    failure = failure
                )
            }
            appendDependentSkips(run.copy(preflightDurationMs = elapsed, preparation = preparation, stoppedReason = failure.message), plan, failure)
        } else {
            if (stage == "readiness" || run.samples.lastOrNull()?.executionFailure() == true) appendDependentSkips(run.copy(stoppedReason = failure.message), benchmarkSuiteForRun(run), failure) else appendFailure(run, benchmarkSuiteForRun(run), failure)
        }
        if (error is CancellationException) {
            checkpointAfterCleanup(batch.id, retained, event = if (stage == "request") "CASE_INTERRUPTED" else "PREPARATION_INTERRUPTED")
            throw error
        }
        return retained
    }

    private suspend fun executeProfileCase(
        batch: BenchmarkBatch,
        item: BenchmarkQueueItem,
        initialRun: BenchmarkRun,
        test: BenchmarkCase,
        index: Int,
        suiteSize: Int,
        attemptId: String,
        primary: PlatformV2,
        target: PlatformV2,
        reviewer: PlatformV2?,
        policy: BenchmarkExecutionPolicy,
        supportsTools: Boolean,
        usesLocal: Boolean,
        engineering: BenchmarkEngineeringPlan?,
        externalEngineering: Boolean,
        unsupportedBands: MutableSet<String>,
        progress: (BenchmarkProgress) -> Unit,
        updateRun: (BenchmarkRun) -> Unit
    ) {
        var run = initialRun
        try {
            val requestId = "benchmark-${run.id}-${test.id}"
            val invocations = java.util.concurrent.CopyOnWriteArrayList<String>()
            val physicalRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
            var interruptedSample: BenchmarkSample? = null
            progress(BenchmarkProgress(item.profile.name, "Waiting for resources · ${test.label}", item.ordinal * suiteSize + index, batch.items.size * suiteSize))
            val admissionStarted = android.os.SystemClock.elapsedRealtime()
            val enclosingTimeline = BenchmarkPhaseTimeline(admissionStarted, android.os.SystemClock::elapsedRealtime)
            enclosingTimeline.transition("admission_wait")
            val queuedAt = System.currentTimeMillis()
            var enteredAdmission = false
            try {
                InferenceAdmission.benchmark(ownerId = requestId, queueTimeoutMillis = BENCHMARK_ADMISSION_QUEUE_TIMEOUT_MS) {
                    enteredAdmission = true
                    val admissionWaitMs = (android.os.SystemClock.elapsedRealtime() - admissionStarted).coerceAtLeast(0)
                    enclosingTimeline.transition("case_start_checkpoint")
                    val measurementLease = InferenceAdmission.currentLease()
                    val attemptStartedAt = System.currentTimeMillis()
                    if (!test.warmup && run.firstCaseStartedAt == null) run = run.copy(firstCaseStartedAt = attemptStartedAt)
                    val attemptStartedElapsed = android.os.SystemClock.elapsedRealtime()
                    val attemptDeadlineAt = attemptStartedAt + benchmarkCaseDeadlineMs(batch.mode, test, batch.suiteVersion)
                    val attempt = BenchmarkAttempt(attemptId, batch.id, item.ordinal, run.id, test.id, index, attemptStartedAt, attemptDeadlineAt, logicalRequestId = requestId, queuedAt = queuedAt, recordKind = "EXECUTION", observedStartedAt = attemptStartedAt, observedDeadlineAt = attemptDeadlineAt)
                    val currentBatch = checkNotNull(store.batch(batch.id))
                    val caseCheckpoint = currentBatch.copy(items = currentBatch.items.map { if (it.ordinal == item.ordinal) it.copy(activeCaseId = test.id, completedCases = benchmarkCoverage(run).executed) else it })
                    checkpoint(caseCheckpoint, run, listOf(attempt), "CASE_STARTED")
                    enclosingTimeline.transition("client_preparation")
                    var cleanup = "not_required"
                    var cleanupDurationMs: Long? = null
                    var nativeIdentity: BenchmarkNativeIdentity? = null
                    var cleanupDetails: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt? = null
                    var before = if (usesLocal) observeBenchmarkRuntime(runtime) else null
                    val beforeInspectionId = if (usesLocal) runtime.latestInspectionReceipt?.inspectionId else null
                    var latestInspection: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeInspectionReceipt? = null
                    var after: BenchmarkRuntimeObservation? = null
                    var executionReceipt: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt? = null
                    val auditSession = item.auditModelBinding?.let { BenchmarkAuditModelSession(it.configurationRevision, { verifyAuditModelBinding(item) }) }
                    val resources = BenchmarkResourceRecorder { scope ->
                        BenchmarkResourceSample(
                            test.id,
                            System.currentTimeMillis(),
                            Debug.getPss(),
                            Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(),
                            battery(),
                            thermal(),
                            if (usesLocal) runtime.processPssBytes else null,
                            scope,
                            android.os.SystemClock.elapsedRealtime(),
                            clientNativeHeapAllocatedBytes = runCatching { Debug.getNativeHeapAllocatedSize().takeIf { it >= 0 } }.getOrNull()
                        )
                    }
                    runCatching { resources.observe("before_execution") }
                    val sampler = kotlinx.coroutines.CoroutineScope(currentCoroutineContext()).launch(Dispatchers.IO) {
                        while (isActive) {
                            delay(1000)
                            runCatching { resources.observe("execution") }
                        }
                    }
                    try {
                        val sample = try {
                            check(!usesLocal || !localCleanupBlocked) { "NATIVE_QUARANTINED: Previous native cleanup was not acknowledged." }
                            if (usesLocal) {
                                checkLocalConditions()
                                validateEnvironment(batch)
                            }
                            if (usesLocal && test.performanceTrial?.requestedLoadRegime == "cold") {
                                benchmarkWithinDeadline("cold_reset", 30_000) { runtime.unloadEngine() }
                                check(runtime.loadedEngineSpec() == null) { "COLD_ENGINE_RESET_UNCONFIRMED: The previous engine is still resident." }
                                before = observeBenchmarkRuntime(runtime)
                            }
                            progress(BenchmarkProgress(item.profile.name, test.label, item.ordinal * suiteSize + index, batch.items.size * suiteSize))
                            if (test.workload in unsupportedBands) {
                                BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.UNSUPPORTED, error = "Unsupported input band established by an earlier case; no request sent.", workload = test.workload, warmup = test.warmup, requestDispatched = false, failureCategory = "UNSUPPORTED_INPUT_BAND")
                            } else if (externalEngineering) {
                                enclosingTimeline.transition("fixture_orchestration")
                                benchmarkWithinDeadline("request", benchmarkCaseDeadlineMs(batch.mode, test, batch.suiteVersion)) {
                                    requireNotNull(engineeringExecutor).execute(
                                        primary,
                                        test,
                                        requireNotNull(engineering),
                                        requestId,
                                        contextVariant = item.engineeringContextVariant,
                                        onInterrupted = { interruptedSample = it },
                                        onCheckpoint = { observed ->
                                            val durable = observed.copy(
                                                attemptId = attemptId,
                                                logicalRequestId = requestId,
                                                endToEndDurationMs = (android.os.SystemClock.elapsedRealtime() - admissionStarted).coerceAtLeast(0)
                                            )
                                            run = run.withEngineeringSample(durable)
                                            checkpointAfterCleanup(
                                                batch.id,
                                                run,
                                                listOf(
                                                    attempt.copy(
                                                        state = "STARTED",
                                                        sample = durable,
                                                        requestDispatched = durable.requestDispatched,
                                                        dispatchUncertain = durable.engineeringCleanupPending(),
                                                        physicalRequestIds = durable.physicalRequestIds,
                                                        invocationIds = durable.invocationIds
                                                    )
                                                ),
                                                "ENGINEERING_CANDIDATE_CHECKPOINT"
                                            )
                                        }
                                    )
                                }
                            } else if (batch.mode == BenchmarkMode.DELEGATION) {
                                enclosingTimeline.transition("fixture_orchestration")
                                chats.runDelegationBenchmark(primary, test, requestId, checkNotNull(batch.delegationSettings).copy(targetProfileUid = target.uid, fallbackToAnotherProfile = false), frozenProfiles = listOfNotNull(primary, target, reviewer).associateBy { it.uid })
                            } else {
                                val requestContext = requestContext(run, test, policy)
                                val runner = BenchmarkRunner(
                                    timeoutMs = benchmarkCaseDeadlineMs(batch.mode, test, batch.suiteVersion),
                                    openSession = { turns, tools ->
                                        val create: suspend () -> dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession = {
                                            chats.openBenchmarkSession(primary, turns, tools, requestId, test.requestCategoryFor(policy), onInvocation = { invocations.addIfAbsent(it) }, onPhysicalRequest = { physicalRequests.addIfAbsent(it) })
                                        }
                                        auditSession?.open(create) ?: create()
                                    },
                                    now = android.os.SystemClock::elapsedRealtime,
                                    onInterrupted = { interruptedSample = it },
                                    allowAssistedFinalRepair = !usesLocal,
                                    observeRuntime = { if (usesLocal) runtime.latestExecutionReceipt else null },
                                    onProgress = { notice -> progress(BenchmarkProgress(item.profile.name, "${test.label} · $notice", item.ordinal * suiteSize + index, batch.items.size * suiteSize)) }
                                )
                                val prepared = prepareTest(test)
                                enclosingTimeline.transition("fixture_orchestration")
                                withContext(requestContext) {
                                    if (test.cpuExperiment != null) withContext(dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntimeTrialContext(test.cpuExperiment)) { runner.run(prepared, supportsTools) } else runner.run(prepared, supportsTools)
                                }
                            }
                        } finally {
                            enclosingTimeline.transition("execution_observation")
                            withContext(NonCancellable) { sampler.cancelAndJoin() }
                            runCatching { resources.observe("before_cleanup") }
                            if (usesLocal) {
                                runCatching {
                                    after = observeBenchmarkRuntime(runtime)
                                    executionReceipt = runtime.latestExecutionReceipt
                                    latestInspection = runtime.latestInspectionReceipt
                                    nativeIdentity = benchmarkNativeIdentity(runtime, run.id, attemptId, measurementLease, after!!.identity)
                                }
                            }
                            val cleanupStarted = android.os.SystemClock.elapsedRealtime()
                            enclosingTimeline.transition("cleanup")
                            try {
                                cleanupDetails = cleanupLocal(usesLocal, "benchmark:${run.id}:${test.id}")
                                cleanup = benchmarkCleanupLabel(cleanupDetails)
                            } finally {
                                cleanupDurationMs = (android.os.SystemClock.elapsedRealtime() - cleanupStarted).coerceAtLeast(0)
                                runCatching { resources.observe("after_cleanup") }
                                enclosingTimeline.transition("result_preparation")
                            }
                        }
                        if (sample.failureCategory == "UNSUPPORTED_INPUT_BAND") unsupportedBands += test.workload
                        val actual = after?.state
                        val runtimeVersion = actual?.backend?.let(::actualRuntimeVersion)
                        sample.physicalRequestIds.forEach { physicalRequests.addIfAbsent(it) }
                        sample.invocationIds.forEach { invocations.addIfAbsent(it) }
                        val executions = benchmarkExecutionReceipts(sample, executionReceipt, physicalRequests.toSet())
                        val resident = if (before != null && after != null) benchmarkResidentMatch(requireNotNull(before), after!!, executions.lastOrNull()) else null
                        var retained = sample.copy(
                            attemptId = attemptId, runtimeSnapshot = actual, actualRuntimeVersion = runtimeVersion, workerPssBytes = resources.snapshots().lastOrNull { it.scope == "before_cleanup" }?.workerPssBytes, workerPssScope = "before_cleanup", cleanupReceipt = benchmarkEngineeringCleanupReceipt(externalEngineering, sample, cleanup), runtimeCleanup = cleanupDetails, cleanupDurationMs = cleanupDurationMs, admissionWaitMs = admissionWaitMs, nativeIdentity = nativeIdentity, failure = if (cleanup == "cleanup_unconfirmed_local_blocked") BenchmarkFailure("NATIVE_CLEANUP_UNCONFIRMED", "cleanup", "Native cleanup was not acknowledged; later local work is blocked.", owner = "runtime", scope = "local_runtime") else sample.failure, physicalRequestIds = physicalRequests.toList(), logicalRequestId = requestId, invocationIds = invocations.toList(),
                            runtimeExecutions = executions,
                            auditModelConfiguration = auditSession?.receipt,
                            requestDispatched = if (executions.any { it.knownDispatched }) true else sample.requestDispatched,
                            requestAdmitted = if (sample.knownExecuted()) true else sample.requestAdmitted,
                            loadRegime = resident?.regime ?: "remote_unknown", residentMatch = resident, cacheConfigured = after?.loaded?.cacheEnabled,
                            endToEndDurationMs = (android.os.SystemClock.elapsedRealtime() - admissionStarted).coerceAtLeast(0),
                            generationDurationMs = benchmarkNativeGenerationDuration(executions),
                            peakExecutionWorkerPssBytes = resources.peakExecutionWorkerPssBytes, peakExecutionClientPssKb = resources.peakExecutionClientPssKb
                        )
                        if (!externalEngineering) retained = retained.withVerifiedRoundSettings()
                        retained = retained.withPreparationEvidence(beforeInspectionId, latestInspection, attemptStartedElapsed, android.os.SystemClock.elapsedRealtime(), before)
                        retained = retained.copy(cacheRegime = benchmarkObservedCache(retained))
                        retained = retained.copy(deadlineReceipt = benchmarkDeadlineReceipt(batch.mode, test, batch.suiteVersion), settingsReceipt = benchmarkSettingsReceipt(primary, test, policy, retained, requestContext(run, test, policy))).withFailureScope(batch.recoveryPolicy == "INDEPENDENT_CASES_AFTER_CONFIRMED_CLEANUP_V1")
                        if (test.cpuExperiment?.cacheRegime == "cache_hot" && retained.cacheRegime != "observed_cached_prefix") retained = retained.copy(timingEligible = false, throughputExclusion = "REQUESTED_CACHE_HOT_REUSE_NOT_OBSERVED")
                        retained = retained.withEnclosingTiming(admissionStarted, android.os.SystemClock.elapsedRealtime(), enclosingTimeline, "admission_to_before_terminal_checkpoint")
                        val allSamples = run.samples.filterNot { it.testId == retained.testId } + retained
                        val observedTimingCache = allSamples.filter { it.category == "speed" && !it.warmup && it.knownExecuted() }.map { it.cacheRegime }.distinct()
                        run = run.copy(
                            samples = allSamples, runtimeSnapshot = actual, runtimeVersion = if (retained.knownExecuted()) runtimeVersion ?: run.runtimeVersion else run.runtimeVersion, backend = if (retained.knownExecuted()) actual?.backend?.displayName ?: run.backend else run.backend, accelerator = if (retained.knownExecuted()) actual?.engineSpec?.accelerator ?: run.accelerator else run.accelerator, peakClientPssKb = listOfNotNull(run.peakClientPssKb, resources.peakClientPssKb).maxOrNull(), cleanupReceipt = cleanup, runtimeCleanup = cleanupDetails, resources = run.resources + resources.snapshots(),
                            engineWasLoaded = if (index == 0) resident?.exactMatch == true else run.engineWasLoaded,
                            loadRegime = if (index == 0) retained.loadRegime else run.loadRegime,
                            cacheRegime = observedTimingCache.singleOrNull() ?: if (observedTimingCache.isEmpty()) "unknown" else "mixed_observed_reuse",
                            peakExecutionWorkerPssBytes = listOfNotNull(run.peakExecutionWorkerPssBytes, resources.peakExecutionWorkerPssBytes).maxOrNull(), peakExecutionClientPssKb = listOfNotNull(run.peakExecutionClientPssKb, resources.peakExecutionClientPssKb).maxOrNull()
                        )
                        enclosingTimeline.transition("terminal_checkpoint")
                        checkpoint(caseCheckpoint.copy(items = caseCheckpoint.items.map { if (it.ordinal == item.ordinal) it.copy(completedCases = benchmarkCoverage(run).executed, activeCaseId = null) else it }), run, listOf(attempt.copy(state = "TERMINAL", requestDispatched = retained.requestDispatched, dispatchUncertain = retained.requestDispatched == null, sample = retained, physicalRequestIds = retained.physicalRequestIds, logicalRequestId = requestId, invocationIds = retained.invocationIds)), "CASE_FINISHED")
                        retained = retained.withEnclosingTiming(admissionStarted, android.os.SystemClock.elapsedRealtime(), enclosingTimeline, "admission_to_terminal_checkpoint_return")
                        // The following profile checkpoint persists the observed duration of this write.
                        run = run.copy(samples = run.samples.map { if (it.testId == retained.testId) retained else it })
                    } catch (failure: Exception) {
                        if (failure is BenchmarkStorageFailure) throw failure
                        val reason = terminationFailure(failure, "request", "$attemptId:failure")
                        val childAborted = reason.code == "CHILD_OPERATION_ABORTED" && currentCoroutineContext().isActive && requestedStop == null
                        interruptedSample?.physicalRequestIds?.forEach { physicalRequests.addIfAbsent(it) }
                        interruptedSample?.invocationIds?.forEach { invocations.addIfAbsent(it) }
                        val executions = benchmarkExecutionReceipts(interruptedSample, executionReceipt, physicalRequests.toSet())
                        var retained = (interruptedSample ?: BenchmarkSample(test.id, test.label, test.category, reason.outcome(), workload = test.workload, warmup = test.warmup)).copy(
                            outcome = reason.outcome(),
                            failure = reason, failureCategory = reason.code, runtimeStage = reason.stage, error = reason.message,
                            attemptId = attemptId, cleanupReceipt = benchmarkEngineeringCleanupReceipt(externalEngineering, interruptedSample, cleanup), runtimeCleanup = cleanupDetails, cleanupDurationMs = cleanupDurationMs, admissionWaitMs = admissionWaitMs, nativeIdentity = nativeIdentity, physicalRequestIds = physicalRequests.toList(), logicalRequestId = requestId, invocationIds = invocations.toList(),
                            runtimeExecutions = executions,
                            auditModelConfiguration = auditSession?.receipt,
                            requestDispatched = if (executions.any { it.knownDispatched }) true else interruptedSample?.requestDispatched,
                            requestAdmitted = if (executions.any { it.knownDispatched }) true else interruptedSample?.requestAdmitted,
                            runtimeSnapshot = after?.state, actualRuntimeVersion = after?.state?.backend?.let(::actualRuntimeVersion),
                            workerPssBytes = resources.snapshots().lastOrNull { it.scope == "before_cleanup" }?.workerPssBytes, workerPssScope = "before_cleanup",
                            endToEndDurationMs = (android.os.SystemClock.elapsedRealtime() - admissionStarted).coerceAtLeast(0),
                            generationDurationMs = benchmarkNativeGenerationDuration(executions),
                            peakExecutionWorkerPssBytes = resources.peakExecutionWorkerPssBytes, peakExecutionClientPssKb = resources.peakExecutionClientPssKb
                        )
                        if (!externalEngineering) retained = retained.withVerifiedRoundSettings()
                        retained = retained.withPreparationEvidence(beforeInspectionId, latestInspection, attemptStartedElapsed, android.os.SystemClock.elapsedRealtime(), before)
                        retained = retained.copy(cacheRegime = benchmarkObservedCache(retained))
                        retained = retained.copy(deadlineReceipt = benchmarkDeadlineReceipt(batch.mode, test, batch.suiteVersion), settingsReceipt = benchmarkSettingsReceipt(primary, test, policy, retained, requestContext(run, test, policy)))
                        retained = retained.withEnclosingTiming(admissionStarted, android.os.SystemClock.elapsedRealtime(), enclosingTimeline, "admission_to_before_terminal_checkpoint")
                        run = run.copy(samples = run.samples.filterNot { it.testId == retained.testId } + retained, resources = run.resources + resources.snapshots(), peakClientPssKb = listOfNotNull(run.peakClientPssKb, resources.peakClientPssKb).maxOrNull(), peakExecutionWorkerPssBytes = listOfNotNull(run.peakExecutionWorkerPssBytes, resources.peakExecutionWorkerPssBytes).maxOrNull(), peakExecutionClientPssKb = listOfNotNull(run.peakExecutionClientPssKb, resources.peakExecutionClientPssKb).maxOrNull(), runtimeCleanup = cleanupDetails, cleanupReceipt = cleanup)
                        // The receipt is committed before releasing measurement/native ownership.
                        enclosingTimeline.transition("terminal_checkpoint")
                        checkpointAfterCleanup(batch.id, run, listOf(attempt.copy(state = if (reason.outcome() == BenchmarkOutcome.CANCELED) "INTERRUPTED" else "TERMINAL", dispatchUncertain = retained.requestDispatched == null, requestDispatched = retained.requestDispatched, physicalRequestIds = retained.physicalRequestIds, logicalRequestId = requestId, invocationIds = retained.invocationIds, sample = retained)), "CASE_INTERRUPTED")
                        retained = retained.withEnclosingTiming(admissionStarted, android.os.SystemClock.elapsedRealtime(), enclosingTimeline, "admission_to_terminal_checkpoint_return")
                        run = run.copy(samples = run.samples.map { if (it.testId == retained.testId) retained else it })
                        if (!childAborted || retained.recoveryAction(batch.recoveryPolicy == "INDEPENDENT_CASES_AFTER_CONFIRMED_CLEANUP_V1") != BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES) throw failure
                    }
                }
            } catch (failure: Exception) {
                if (!enteredAdmission && failure !is BenchmarkStorageFailure) {
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - admissionStarted).coerceAtLeast(0)
                    val reason = terminationFailure(failure, "admission", "$attemptId:failure")
                    val waiting = benchmarkAdmissionOnlySample(test, reason, elapsed).copy(attemptId = attemptId, logicalRequestId = requestId)
                        .withEnclosingTiming(admissionStarted, android.os.SystemClock.elapsedRealtime(), enclosingTimeline, "admission_only")
                    run = run.copy(samples = run.samples + waiting)
                    val receipt = BenchmarkAttempt(attemptId, batch.id, item.ordinal, run.id, test.id, index, queuedAt, queuedAt + BENCHMARK_ADMISSION_QUEUE_TIMEOUT_MS, state = "NOT_ADMITTED", requestDispatched = false, sample = waiting, logicalRequestId = requestId, queuedAt = queuedAt, recordKind = "ADMISSION")
                    checkpointAfterCleanup(batch.id, run, listOf(receipt), "CASE_NOT_ADMITTED")
                }
                throw failure
            }
        } finally {
            // Publish retained progress before the profile-level failure handler runs.
            // The callback is the same nonthrowing assignment for every case in this profile.
            updateRun(run)
        }
    }

    private fun requestContext(run: BenchmarkRun, test: BenchmarkCase, policy: BenchmarkExecutionPolicy): BenchmarkRequestContext {
        val digest = test.responseSchemaJson?.let(::benchmarkHash)
        return BenchmarkRequestContext(
            policy,
            test.responseSchemaJson,
            benchmarkCaseDeadlineMs(run.mode, test, run.suiteVersion),
            structuredOutputMode = digest?.let(run.structuredSchemaModes::get) ?: BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1,
            verifiedStructuredCompatibilityKey = digest?.let(run.verifiedStructuredCompatibilityKeys::get),
            outputBudgetPolicy = run.outputBudgetPolicy ?: BENCHMARK_OUTPUT_FIXED_POLICY,
            outputBudget = run.readiness?.outputBudgets?.get(test.requestCategoryFor(policy))
        ).withEffortTrial(run.effortTrial)
    }

    /** Probe evidence commits before admission is released, including cancellation and cleanup failure. */
    private suspend fun executeReadinessProbe(
        batch: BenchmarkBatch,
        item: BenchmarkQueueItem,
        runId: String,
        profile: PlatformV2,
        test: BenchmarkCase,
        request: BenchmarkRequestContext,
        supportsTools: Boolean,
        usesLocal: Boolean,
        retained: suspend (BenchmarkSample) -> Unit
    ): BenchmarkSample {
        val queued = android.os.SystemClock.elapsedRealtime()
        var admitted = false
        try {
            return InferenceAdmission.benchmark(ownerId = "benchmark:$runId:${test.id}", queueTimeoutMillis = BENCHMARK_ADMISSION_QUEUE_TIMEOUT_MS) {
                admitted = true
                executeAdmittedReadinessProbe(batch, item, runId, profile, test, request, supportsTools, usesLocal, retained)
            }
        } catch (error: Exception) {
            if (admitted || error is BenchmarkStorageFailure) throw error
            val reason = terminationFailure(error, "readiness_admission", "$runId:${test.id}:failure")
            val sample = benchmarkAdmissionOnlySample(test, reason, (android.os.SystemClock.elapsedRealtime() - queued).coerceAtLeast(0))
            withContext(NonCancellable) { retained(sample) }
            if (error is CancellationException) throw error
            return sample
        }
    }

    private suspend fun executeAdmittedReadinessProbe(
        batch: BenchmarkBatch,
        item: BenchmarkQueueItem,
        runId: String,
        profile: PlatformV2,
        test: BenchmarkCase,
        request: BenchmarkRequestContext,
        supportsTools: Boolean,
        usesLocal: Boolean,
        retained: suspend (BenchmarkSample) -> Unit
    ): BenchmarkSample {
        val started = android.os.SystemClock.elapsedRealtime()
        val physical = java.util.concurrent.CopyOnWriteArrayList<String>()
        val invocations = java.util.concurrent.CopyOnWriteArrayList<String>()
        val logical = "benchmark-$runId-${test.id}"
        val before = if (usesLocal) observeBenchmarkRuntime(runtime) else null
        val beforeInspection = if (usesLocal) runtime.latestInspectionReceipt?.inspectionId else null
        var after: BenchmarkRuntimeObservation? = null
        var latestExecution: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt? = null
        var latestInspection: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeInspectionReceipt? = null
        var interrupted: BenchmarkSample? = null
        var failure: Exception? = null
        var sample: BenchmarkSample? = null
        var cleanup: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt? = null
        var cleanupMs: Long? = null
        val auditSession = item.auditModelBinding?.let { BenchmarkAuditModelSession(it.configurationRevision, { verifyAuditModelBinding(item) }) }
        val resources = BenchmarkResourceRecorder { scope ->
            BenchmarkResourceSample(
                test.id,
                System.currentTimeMillis(),
                Debug.getPss(),
                Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(),
                battery(),
                thermal(),
                if (usesLocal) runtime.processPssBytes else null,
                scope,
                android.os.SystemClock.elapsedRealtime(),
                clientNativeHeapAllocatedBytes = runCatching { Debug.getNativeHeapAllocatedSize().takeIf { it >= 0 } }.getOrNull()
            )
        }
        runCatching { resources.observe("before_execution") }
        val sampler = kotlinx.coroutines.CoroutineScope(currentCoroutineContext()).launch(Dispatchers.IO) {
            while (isActive) {
                delay(1000)
                runCatching { resources.observe("execution") }
            }
        }
        try {
            check(!usesLocal || !localCleanupBlocked) { "NATIVE_QUARANTINED: Previous native cleanup was not acknowledged." }
            if (usesLocal) {
                checkLocalConditions()
                validateEnvironment(batch)
            }
            val runner = BenchmarkRunner(
                timeoutMs = request.requestDeadlineMs ?: BenchmarkReadinessRunner.PROBE_DEADLINE_MS,
                openSession = { turns, tools ->
                    val create: suspend () -> dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession = {
                        chats.openBenchmarkSession(profile, turns, tools, logical, test.requestCategoryFor(request.executionPolicy), onInvocation = { invocations.addIfAbsent(it) }, onPhysicalRequest = { physical.addIfAbsent(it) })
                    }
                    auditSession?.open(create) ?: create()
                },
                now = android.os.SystemClock::elapsedRealtime,
                onInterrupted = { interrupted = it },
                observeRuntime = { if (usesLocal) runtime.latestExecutionReceipt else null }
            )
            sample = withContext(request) { runner.run(test, supportsTools) }
        } catch (error: Exception) {
            if (error is BenchmarkStorageFailure) throw error
            failure = error
        } finally {
            withContext(NonCancellable) { sampler.cancelAndJoin() }
            runCatching { resources.observe("before_cleanup") }
            if (usesLocal) {
                runCatching {
                    after = observeBenchmarkRuntime(runtime)
                    latestExecution = runtime.latestExecutionReceipt
                    latestInspection = runtime.latestInspectionReceipt
                }
            }
            val cleanupStarted = android.os.SystemClock.elapsedRealtime()
            cleanup = cleanupLocal(usesLocal, "benchmark:$runId:${test.id}")
            cleanupMs = (android.os.SystemClock.elapsedRealtime() - cleanupStarted).coerceAtLeast(0)
            runCatching { resources.observe("after_cleanup") }
        }
        val reason = failure?.let { terminationFailure(it, "readiness", "$runId:${test.id}:failure") }
        var result = sample ?: interrupted ?: BenchmarkSample(test.id, test.label, test.category, reason?.outcome() ?: BenchmarkOutcome.ERROR, requestDispatched = if (physical.isEmpty()) false else null)
        if (reason != null) result = result.copy(outcome = reason.outcome(), error = reason.message, failure = reason, failureCategory = reason.code, runtimeStage = reason.stage)
        val executions = benchmarkExecutionReceipts(result, latestExecution, physical.toSet())
        val resident = if (before != null && after != null) benchmarkResidentMatch(before, requireNotNull(after), executions.lastOrNull()) else null
        result = result.copy(
            attemptId = "$runId:${test.id}:0", logicalRequestId = logical, physicalRequestIds = physical.toList(), invocationIds = invocations.toList(),
            runtimeExecutions = executions, requestDispatched = if (executions.any { it.knownDispatched }) true else result.requestDispatched,
            auditModelConfiguration = auditSession?.receipt,
            requestAdmitted = if (executions.any { it.knownDispatched }) true else result.requestAdmitted,
            runtimeSnapshot = after?.state, actualRuntimeVersion = after?.state?.backend?.let(::actualRuntimeVersion),
            cleanupReceipt = benchmarkCleanupLabel(cleanup), runtimeCleanup = cleanup, cleanupDurationMs = cleanupMs,
            endToEndDurationMs = (android.os.SystemClock.elapsedRealtime() - started).coerceAtLeast(0), generationDurationMs = benchmarkNativeGenerationDuration(executions),
            workerPssBytes = resources.snapshots().lastOrNull { it.scope == "before_cleanup" }?.workerPssBytes, workerPssScope = "before_cleanup",
            peakExecutionWorkerPssBytes = resources.peakExecutionWorkerPssBytes, peakExecutionClientPssKb = resources.peakExecutionClientPssKb,
            loadRegime = resident?.regime ?: "remote_unknown", residentMatch = resident, cacheConfigured = after?.loaded?.cacheEnabled
        )
        result = result.withVerifiedRoundSettings()
        result = result.withPreparationEvidence(beforeInspection, latestInspection, started, android.os.SystemClock.elapsedRealtime(), before)
        result = result.copy(cacheRegime = benchmarkObservedCache(result))
        result = result.copy(deadlineReceipt = benchmarkDeadlineReceipt(batch.mode, test, batch.suiteVersion, readiness = true), settingsReceipt = benchmarkSettingsReceipt(profile, test, request.executionPolicy, result, request)).withFailureScope(true)
        withContext(NonCancellable) { retained(result) }
        failure?.takeIf { it is CancellationException }?.let { throw it }
        return result
    }

    private suspend fun verifyAuditModelBinding(item: BenchmarkQueueItem) {
        val binding = item.auditModelBinding ?: return
        benchmarkAuditBindingWithinDeadline {
            val audit = store.batch(binding.auditRunId)?.audit
            val current = auditModels?.target(binding.profileUid)
            appAuditModelBenchmarkIssue(
                binding,
                item.profile,
                audit,
                current,
                dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT,
                dev.chungjungsoo.gptmobile.BuildConfig.VERSION_NAME,
                dev.chungjungsoo.gptmobile.BuildConfig.BUILD_TYPE,
                AppAuditSourceInventory.sourceDigest
            )?.let { throw AppAuditModelQualificationException(it) }
        }
    }

    private suspend fun failedProfile(batch: BenchmarkBatch, item: BenchmarkQueueItem, error: Exception, skip: Boolean): BenchmarkRun {
        // A preflight exception can occur before the first run checkpoint; retain
        // the batch's immutable selection rather than defaulting to a full suite.
        val acceptedPlan = benchmarkEffortCaseManifest(batch, item) ?: when (batch.mode) {
            BenchmarkMode.CPU_EXPERIMENT -> BenchmarkCpuExperiment.cases(item.runId)
            BenchmarkMode.DELEGATION -> delegationBenchmarkSuite(batch.delegationPlan ?: BenchmarkMode.QUICK, batch.paired)
            else -> benchmarkSuiteForVersion(batch.suiteVersion, batch.mode, batch.fixtureRotationSeed ?: 0)
        }
        val run = store.history.value.firstOrNull { it.id == item.runId } ?: newRun(
            batch,
            item,
            batch.delegationPrimary ?: item.profile,
            acceptedPlan.size
        ).copy(
            caseManifest = acceptedPlan,
            fixtureManifestHash = benchmarkHash(acceptedPlan.joinToString("\n") { it.id + it.prompt + it.expected })
        )
        if (run.samples.any { it.engineeringCleanupPending() }) return run.awaitingEngineeringReconciliation().copy(cancellationOrigin = if (skip) BenchmarkStopOrigin.USER_SKIP else run.cancellationOrigin)
        val recorded = run.preparation?.failure ?: run.samples.lastOrNull { it.executionFailure() && it.failure?.message == run.stoppedReason }?.failure
        val failure = benchmarkTerminationFailure(error, recorded?.stage ?: if (run.samples.isEmpty()) "configuration" else "request", if (skip) BenchmarkStopOrigin.USER_SKIP else requestedStop, recorded?.eventId ?: "${run.id}:profile-failure")
        val childAborted = failure.code == "CHILD_OPERATION_ABORTED"
        val retained = run.copy(
            samples = when {
                skip -> run.samples.map { sample ->
                    if (sample.outcome == BenchmarkOutcome.CANCELED) {
                        sample.copy(
                            outcome = BenchmarkOutcome.SKIPPED,
                            failure = failure,
                            failureCategory = "USER_SKIP",
                            error = failure.message
                        )
                    } else {
                        sample
                    }
                }
                childAborted -> run.samples.map { sample ->
                    if (sample.outcome == BenchmarkOutcome.CANCELED) {
                        sample.copy(
                            outcome = BenchmarkOutcome.ERROR,
                            failure = failure,
                            failureCategory = "CHILD_OPERATION_ABORTED"
                        )
                    } else {
                        sample
                    }
                }
                else -> run.samples
            },
            cancellationOrigin = if (skip) {
                BenchmarkStopOrigin.USER_SKIP
            } else if (childAborted) {
                BenchmarkStopOrigin.CHILD_OPERATION_ABORTED
            } else {
                requestedStop
            },
            stoppedReason = failure.message,
            preparation = run.preparation ?: if (run.samples.isEmpty()) BenchmarkPreparationReceipt(failure.eventId ?: "${run.id}:preparation", failure.stage, benchmarkPreparationStatus(failure), run.startedAt, endedAt = System.currentTimeMillis(), failure = failure) else null
        )
        if (retained.preparation?.failure != null && retained.samples.all { it.dispositionOnly }) return appendDependentSkips(retained, benchmarkSuiteForRun(run), failure)
        return if (run.readiness != null && run.samples.isEmpty() || run.samples.lastOrNull()?.let { it.executionFailure() || it.failure?.code == "USER_SKIP" } == true) appendDependentSkips(retained, benchmarkSuiteForRun(run), failure) else appendFailure(retained, benchmarkSuiteForRun(run), failure)
    }

    private fun appendFailure(run: BenchmarkRun, suite: List<BenchmarkCase>, failure: BenchmarkFailure): BenchmarkRun {
        val pending = suite.filter { test -> run.samples.none { it.testId == test.id } }
        val first = pending.firstOrNull()
        val failed = if (first == null) run else run.copy(samples = run.samples + BenchmarkSample(first.id, first.label, first.category, if (failure.code == "USER_SKIP") BenchmarkOutcome.SKIPPED else failure.outcome(), error = failure.message, workload = first.workload, warmup = first.warmup, failureCategory = failure.code, failure = failure, runtimeStage = failure.stage, requestDispatched = if (failure.stage == "preflight" || failure.code.startsWith("AUDIT_MODEL_") && failure.stage == "admission") false else null))
        return appendDependentSkips(failed.copy(stoppedReason = failure.message), suite, failure)
    }

    private fun appendDependentSkips(run: BenchmarkRun, suite: List<BenchmarkCase>, failure: BenchmarkFailure): BenchmarkRun = run.copy(samples = run.samples + suite.filter { test -> run.samples.none { it.testId == test.id } }.map { test -> benchmarkUnattemptedDisposition(test, failure) })

    private suspend fun newRun(batch: BenchmarkBatch, item: BenchmarkQueueItem, profile: PlatformV2, planned: Int): BenchmarkRun {
        val startedAt = System.currentTimeMillis()
        val priceSnapshot = try {
            val features = settings.getFeatureSettings()
            pricing?.hydrate()
            benchmarkPricingSnapshot(profile, features.manualPrices, pricing?.state?.value?.entries.orEmpty(), startedAt, item.configKey, batch.executionPolicy ?: BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1)
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            null
        }
        return BenchmarkRun(
            item.runId, profile.uid, profile.name, profile.compatibleType.name, profile.model, item.configKey,
            profile.compatibleType == ClientType.LITERT_LM, batch.mode, startedAt, finished = false,
            suiteVersion = batch.suiteVersion, measurementVersion = batch.measurementVersion, scoringVersion = batch.scoringVersion,
            matchedProfileKey = if (batch.suiteVersion >= 17 && batch.mode == BenchmarkMode.STANDARD) {
                benchmarkConfigKey(profile, batch.localEnvironment, BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1)
            } else {
                null
            },
            reasoningComparisonKey = if (batch.suiteVersion >= 17 && batch.mode == BenchmarkMode.STANDARD) benchmarkReasoningComparisonKey(profile, batch.localEnvironment) else null,
            savedReasoningSetting = profile.reasoning,
            effortTrial = item.effortTrial,
            installedApkSetSha256 = if (batch.suiteVersion >= 17) environmentCollector.capture().apkSetSha256 else null,
            plannedTrials = planned, appCommit = dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT,
            fixtureExecutionPolicy = benchmarkFixtureExecutionPolicy(batch.suiteVersion),
            outputBudgetPolicy = benchmarkOutputBudgetPolicy(batch.suiteVersion),
            runtimeVersion = "unreported", device = "${Build.MANUFACTURER} ${Build.MODEL}",
            thermalBefore = thermal(), batteryBefore = battery(), engineWasLoaded = false,
            batchId = batch.id, queueOrdinal = item.ordinal, state = "RUNNING", requestedAccelerator = if (batch.mode == BenchmarkMode.CPU_EXPERIMENT) "cpu" else profile.accelerator,
            loadRegime = if (profile.compatibleType != ClientType.LITERT_LM) {
                "remote_unknown"
            } else {
                "unverified_residency"
            },
            cacheRegime = if (profile.compatibleType == ClientType.LITERT_LM && runtime.loadedEngineSpec()?.cacheEnabled == true) "enabled_unknown_reuse" else "unknown",
            delegationSettings = batch.delegationSettings?.copy(targetProfileUid = item.profile.uid), delegationPlan = batch.delegationPlan,
            delegationSuiteVersion = if (batch.mode == BenchmarkMode.DELEGATION) if (batch.paired) 2 else 1 else 0,
            reviewerProvider = batch.delegationReviewer?.compatibleType?.name, reviewerModel = batch.delegationReviewer?.model,
            diagnosticMode = batch.diagnosticMode || batch.mode in setOf(BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.PERFORMANCE),
            deadlinePolicy = if (batch.suiteVersion >= 10) "benchmark-workload-deadlines-v2" else "benchmark-request-deadline-v1",
            executionPolicy = batch.executionPolicy, fixtureRotationSeed = item.effortTrial?.fixtureRotationSeed ?: batch.fixtureRotationSeed, setupMode = batch.setupMode,
            targetedRetestOfRunId = batch.targetedRetestOfRunId,
            fixtureSetVersion = when (batch.suiteVersion) {
                in 10..16 -> BenchmarkIntelligenceFixtures.VERSION
                BenchmarkSuiteRegistry.VERSION -> BenchmarkAnswerContract.VERSION
                in 17 until BenchmarkSuiteRegistry.VERSION -> 5
                else -> null
            },
            deviceBuild = Build.FINGERPRINT.takeIf { it.isNotBlank() },
            measurementPolicy = "benchmark-measurement-v${batch.measurementVersion}", aggregatePolicy = if (batch.suiteVersion >= 10) DynamicScoreEngine.POLICY else "benchmark-score-v5",
            pricingSnapshot = priceSnapshot,
            engineeringPlan = batch.engineeringPlan, engineeringRepeatIndex = item.engineeringRepeatIndex, engineeringContextVariant = item.engineeringContextVariant
        )
    }

    /** Re-read current authority. Vault ciphertext revisions detect replacement without hashing a credential. */
    private suspend fun currentSetupBinding(batch: BenchmarkBatch, frozen: PlatformV2, manifest: String): String? {
        val current = settings.fetchPlatformV2s().singleOrNull { it.uid == frozen.uid } ?: return null
        if (current.benchmarkSnapshot() != frozen.benchmarkSnapshot()) return null
        val local = current.compatibleType == ClientType.LITERT_LM
        val connection = current.providerConnectionUid?.let { settings.getProviderConnection(it) }
        if (current.providerConnectionUid != null && connection == null) return null
        val reference = connection?.secretRef ?: current.secretRef
        val generation = when {
            local -> "local"
            reference != null -> secretVault?.recordRevision(reference)?.let { revision -> benchmarkHash(listOf(reference, revision, connection?.uid, connection?.apiUrl, connection?.updatedAt).joinToString("\u0000")) }
            !current.token.isNullOrBlank() -> null
            else -> "no-credential"
        }
        val configuration = benchmarkHash(kotlinx.serialization.json.Json.encodeToString(PlatformV2.serializer(), current.copy(id = 0, name = "", token = null)))
        return benchmarkSetupBinding(configuration, generation, dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT, manifest, if (local) batch.localEnvironment + "\u0000" + Build.FINGERPRINT else null, local)
    }

    private suspend fun interrupt(id: String, origin: BenchmarkStopOrigin) {
        val batch = store.batch(id) ?: return
        if (batch.mode == BenchmarkMode.APP_AUDIT || batch.audit != null) {
            val now = System.currentTimeMillis()
            store.checkpoint(batch.copy(state = if (origin == BenchmarkStopOrigin.USER_STOP) BenchmarkBatchState.STOPPED else BenchmarkBatchState.INTERRUPTED, stopOrigin = origin, activeOrdinal = null, endedAt = now, audit = batch.audit?.interrupted(now, origin.name)), event = "AUDIT_INTERRUPTED")
            return
        }
        val ordinal = activeOrdinal
        val active = batch.items.firstOrNull { it.ordinal == ordinal }
        val run = active?.let { item -> store.history.value.firstOrNull { it.id == item.runId } }?.copy(finished = true, canceled = origin == BenchmarkStopOrigin.USER_STOP, state = "INTERRUPTED", cancellationOrigin = origin, endedAt = System.currentTimeMillis(), stoppedReason = if (origin == BenchmarkStopOrigin.USER_STOP) "Stopped by user." else "Benchmark interrupted; committed measurements are retained.")
        if (run?.samples?.any { it.engineeringCleanupPending() } == true) {
            store.checkpoint(benchmarkEngineeringPausedBatch(batch, run).copy(stopOrigin = origin), run.awaitingEngineeringReconciliation(), event = "ENGINEERING_RECONCILIATION_REQUIRED")
            return
        }
        store.checkpoint(batch.copy(state = if (origin == BenchmarkStopOrigin.USER_STOP) BenchmarkBatchState.STOPPED else BenchmarkBatchState.INTERRUPTED, stopOrigin = origin, activeOrdinal = null, endedAt = System.currentTimeMillis(), items = batch.items.map { if (it.ordinal == ordinal && it.state == BenchmarkQueueState.RUNNING) it.copy(state = BenchmarkQueueState.INTERRUPTED, endedAt = System.currentTimeMillis()) else it }), run, event = origin.name)
    }

    private suspend fun prepareTest(test: BenchmarkCase): BenchmarkCase {
        val code = test.imageCode ?: return test
        return withContext(kotlinx.coroutines.Dispatchers.IO) {
            val bitmap = android.graphics.Bitmap.createBitmap(512, 256, android.graphics.Bitmap.Config.ARGB_8888)
            val file = java.io.File(context.cacheDir, "benchmark-${UUID.randomUUID()}.png")
            try {
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(android.graphics.Color.WHITE)
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.BLACK
                    textSize = 110f
                    typeface = android.graphics.Typeface.MONOSPACE
                }
                canvas.drawText(code, 100f, 165f, paint)
                file.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            test.copy(attachments = listOf(dev.chungjungsoo.gptmobile.data.model.ChatAttachment(file.path, file.path, "benchmark-image.png", "image/png", file.length(), width = 512, height = 256)))
        }
    }

    private fun battery(): Int? = context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    private fun thermal(): Int? = context.getSystemService(PowerManager::class.java)?.currentThermalStatus
    private fun actualRuntimeVersion(backend: dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend): String = when (backend) {
        dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend.LLAMA_CPP -> dev.melo.gguf.GgufNative.REVISION
        dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend.LITERT_LM -> dev.chungjungsoo.gptmobile.BuildConfig.LITERT_LM_VERSION
        dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend.QUALCOMM_QNN -> dev.chungjungsoo.gptmobile.BuildConfig.QAIRT_VERSION
        else -> "unreported"
    }

    private suspend fun cleanupLocal(usesLocal: Boolean, origin: String): dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt? {
        if (!usesLocal) return null
        val receipt = cleanupBenchmarkLocalRuntimeReceipt(runtime, origin)
        if (!receipt.safeForSuccessor) localCleanupBlocked = true
        return receipt
    }

    private suspend fun validateEnvironment(batch: BenchmarkBatch) {
        if (batch.localEnvironment.isBlank()) return
        val features = settings.getFeatureSettings()
        val backend = settings.getLocalRuntimeBackend()
        val actual = "$backend|${features.localCpuThreads}|${features.localModelCache}|${features.qnnAutomaticFallback}|${features.localSpeculativeDecoding}|${features.localNativeMetrics}|${features.localExecutionPolicy}|${dev.chungjungsoo.gptmobile.BuildConfig.LITERT_LM_VERSION}|${dev.chungjungsoo.gptmobile.BuildConfig.QAIRT_VERSION}"
        check(actual == batch.localEnvironment) { "BINDING_EXPIRED: Local runtime settings changed after this selection was frozen. Start a new batch with the current settings." }
    }

    private fun checkLocalConditions() {
        check((battery() ?: 100) >= 15) { "ENVIRONMENT_BLOCKED: Battery is below 15%." }
        check((thermal() ?: 0) < PowerManager.THERMAL_STATUS_SEVERE) { "ENVIRONMENT_BLOCKED: Severe thermal pressure." }
    }
}

/** Bounds the complete canonical operation, including reads before its transactional write. */
internal suspend fun <T> benchmarkCheckpointWithinDeadline(timeoutMs: Long = 10_000, block: suspend () -> T): T = try {
    withTimeout(timeoutMs) { block() }
} catch (failure: Exception) {
    currentCoroutineContext().ensureActive()
    if (failure is BenchmarkStorageFailure) throw failure
    throw BenchmarkStorageFailure(failure)
}

/** Called while the trial still owns admission; its receipt is checkpointed before release. */
internal suspend fun cleanupBenchmarkLocalRuntime(runtime: LocalRuntime): String = benchmarkCleanupLabel(cleanupBenchmarkLocalRuntimeReceipt(runtime, "benchmark"))

internal fun benchmarkCleanupLabel(receipt: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt?): String = when {
    receipt == null -> "not_required"
    !receipt.safeForSuccessor -> "cleanup_unconfirmed_local_blocked"
    receipt.notRequiredReason != null -> "not_required"
    else -> "conversation_closed"
}

internal suspend fun cleanupBenchmarkLocalRuntimeReceipt(runtime: LocalRuntime, origin: String): dev.chungjungsoo.gptmobile.data.localruntime.RuntimeCleanupReceipt = withContext(NonCancellable) {
    val receipt = try {
        withTimeoutOrNull(15_000) { runtime.cleanupAfterRequest(origin) }
    } catch (_: Exception) {
        null
    }
    if (receipt == null || !receipt.safeForSuccessor && !receipt.quarantined) runtime.quarantineAfterUnconfirmedCleanup("Benchmark cleanup was not positively acknowledged before lease release.") else receipt
}
