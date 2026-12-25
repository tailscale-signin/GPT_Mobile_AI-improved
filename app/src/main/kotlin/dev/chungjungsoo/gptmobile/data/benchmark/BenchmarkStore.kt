package dev.chungjungsoo.gptmobile.data.benchmark

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.audit.interrupted
import dev.chungjungsoo.gptmobile.data.audit.recoverAppAuditBatch
import dev.chungjungsoo.gptmobile.data.localruntime.QualificationStatus
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimePlanDecisionRecord
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeQualificationResult
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeTrial
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

@Serializable
internal data class BenchmarkBackupPayload(
    val schemaVersion: Int = 3,
    val exportedAt: Long = System.currentTimeMillis(),
    val runs: List<BenchmarkRun> = emptyList(),
    val scoreTable: BenchmarkScoreSnapshot? = null,
    val scoreHistory: List<BenchmarkScoreSnapshot> = emptyList(),
    val enrollment: Map<String, String>? = null,
    val runtimeTrials: List<RuntimeTrial> = emptyList(),
    val runtimeQualifications: List<RuntimeQualificationResult> = emptyList(),
    val runtimeDecisions: List<RuntimePlanDecisionRecord> = emptyList(),
    val batches: List<BenchmarkBatch> = emptyList(),
    val attempts: List<BenchmarkAttempt> = emptyList(),
    val batchEvents: List<BenchmarkBatchEvent> = emptyList()
)

private enum class BenchmarkExportTable(val table: String, val order: String) {
    RUNS("benchmark_runs", "startedAt DESC"),
    SCORES("benchmark_snapshots", "generation DESC"),
    TRIALS("runtime_trials", "timestamp DESC, id"),
    QUALIFICATIONS("runtime_qualifications", "rowid"),
    DECISIONS("runtime_decisions", "timestamp DESC"),
    BATCHES("benchmark_batches", "createdAt DESC"),
    ATTEMPTS("benchmark_attempts", "batchId, ordinal, rowid"),
    EVENTS("benchmark_batch_events", "batchId, sequence")
}

internal class BenchmarkStorageFailure(cause: Throwable) : Exception("Canonical benchmark storage is unavailable; the queue is paused.", cause)

internal enum class BenchmarkBackupImportOutcome { REPLACED, RETAINED_PENDING_OWNERSHIP }

internal const val BENCHMARK_BACKUP_RETAINED_NOTICE = "Benchmark results were not restored because remote work still needs reconciliation. Current benchmark history and cleanup records were retained."

private enum class BenchmarkBackupImportMode { DIRECT, COMMITTED_RESTORE }

@Singleton
class BenchmarkStore @Inject constructor(@param:ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
    private val database = Room.databaseBuilder(context.applicationContext, BenchmarkDatabase::class.java, "benchmark_v2.db").addMigrations(BenchmarkDatabase.MIGRATION_1_2, BenchmarkDatabase.MIGRATION_2_3).build()
    private val dao = database.dao()
    private val mutableRuntimeTrials = MutableStateFlow<List<RuntimeTrial>>(emptyList())
    val runtimeTrials = mutableRuntimeTrials.asStateFlow()
    private val mutableQualifications = MutableStateFlow<List<RuntimeQualificationResult>>(emptyList())
    val runtimeQualifications = mutableQualifications.asStateFlow()
    private val mutableSnapshot = MutableStateFlow<BenchmarkScoreSnapshot?>(null)
    internal val snapshot = mutableSnapshot.asStateFlow()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val mutableBatches = MutableStateFlow<List<BenchmarkBatch>>(emptyList())
    val batches = mutableBatches.asStateFlow()
    private var mirrorJob: kotlinx.coroutines.Job? = null
    private var scoreJob: kotlinx.coroutines.Job? = null
    private val bookkeeping = linkedMapOf<String, BenchmarkBookkeepingSummary>()
    private val mutex = Mutex()
    private var activeRevisions: Map<String, String>? = null
    private var enrollmentLoaded = false
    private val mutableHistory = MutableStateFlow<List<BenchmarkRun>>(emptyList())
    val history = mutableHistory.asStateFlow()
    private val mutableWarning = MutableStateFlow<String?>(null)
    val warning = mutableWarning.asStateFlow()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, failure ->
            if (failure !is Exception) throw failure
            if (failure !is kotlinx.coroutines.CancellationException) {
                loadWarning = "Benchmark background maintenance failed. Saved results were not replaced."
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Benchmark", dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(failure.message.orEmpty()).take(300), "W")
            }
        }
    )

    @Volatile private var writingMirror = false

    @Volatile private var restoreRequested = false
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!writingMirror && (key == "history" || key == null)) {
            restoreRequested = true
            scope.launch {
                mutex.withLock {
                    loaded = false
                    loadLocked()
                }
            }
        }
    }
    private var loaded = false
    private var mirrorRecoveryBlocked = false
    var loadWarning: String?
        get() = mutableWarning.value
        private set(value) {
            mutableWarning.value = value
        }

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        scope.launch {
            while (true) {
                delay(60_000)
                mutex.withLock {
                    if (loaded) {
                        val current = mutableSnapshot.value
                        val recalculated = withContext(Dispatchers.Default) { DynamicScoreEngine.snapshot(mutableHistory.value, (current?.generation ?: 0) + 1, System.currentTimeMillis(), activeRevisions) }
                        if (recalculated.rows != current?.rows) publishBestEffort(mutableHistory.value, recalculated)
                    }
                }
            }
        }
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked() }
    }

    /** Keep the small metadata read on an existing mutex/IO path, not ViewModel construction. */
    private fun loadEnrollmentLocked() {
        if (enrollmentLoaded) return
        activeRevisions = preferences.getString("active_revisions", null)?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }
        enrollmentLoaded = true
    }

    private data class LoadedBenchmarkState(
        val runs: List<BenchmarkRun>,
        val snapshot: BenchmarkScoreSnapshot?,
        val batches: List<BenchmarkBatch>,
        val trials: List<RuntimeTrial>,
        val qualifications: List<RuntimeQualificationResult>
    )

    private suspend fun loadLocked(refreshScores: Boolean = true) {
        if (loaded) return
        loadEnrollmentLocked()
        // Every caller, including ordinary loading and preference notifications, must
        // serialize the canonical read with legacy migration before publishing state.
        val state = database.withTransaction {
            // Canonical rows are read independently of optional preferences recovery.
            val records = dao.runs()
            val stored = records.mapNotNull { runCatching { json.decodeFromString<BenchmarkRun>(it.payload) }.getOrNull() }
            val existing = dao.current()
            val initialized = records.isNotEmpty() || dao.canonicalInitialized()
            val saved = try {
                preferences.getString("history", null)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                loadWarning = "The optional backup mirror could not be read. Canonical results remain available."
                null
            }
            val recovered = saved?.let { raw ->
                val entries = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
                val valid = entries.orEmpty().mapNotNull { entry -> runCatching { json.decodeFromJsonElement<BenchmarkRun>(entry) }.getOrNull() }
                if (entries == null || valid.size != entries.size) {
                    // Keep the original for recovery instead of letting a later save destroy it.
                    val preserved = try {
                        preferences.edit().putString("recovery_history", raw).commit()
                    } catch (failure: Exception) {
                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                        false
                    }
                    mirrorRecoveryBlocked = !preserved
                    loadWarning = if (preserved) "Some backup records could not be read. Canonical results and recovered valid records remain available." else "The optional backup mirror is damaged and its recovery copy could not be saved. Canonical results remain available; the original mirror is retained."
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Benchmark", "Recovered benchmark history with invalid records", "W")
                }
                valid
            }.orEmpty()
            // Room is authoritative after a crash between the transaction and backup mirror write.
            val source = if (!initialized) recovered else stored
            if (source != stored) dao.insertRuns(source.map { BenchmarkRunRecord(it.id, it.startedAt, json.encodeToString(it)) })
            // Initialization is canonical even if the optional first score snapshot fails.
            // Otherwise deleting the last row could later resurrect an obsolete mirror.
            if (!initialized) dao.pointTo(BenchmarkCurrentRecord(generation = 0))
            LoadedBenchmarkState(
                runs = source,
                snapshot = existing?.let { runCatching { json.decodeFromString<BenchmarkScoreSnapshot>(it.payload) }.getOrNull() },
                batches = dao.batches().map { json.decodeFromString<BenchmarkBatch>(it.payload) },
                trials = dao.runtimeTrials().map { json.decodeFromString<RuntimeTrial>(it.payload) },
                qualifications = dao.runtimeQualifications().map { json.decodeFromString<RuntimeQualificationResult>(it.payload) }
            )
        }
        restoreRequested = false
        mutableSnapshot.value = state.snapshot
        mutableHistory.value = state.runs
        mutableBatches.value = state.batches
        mutableRuntimeTrials.value = state.trials
        mutableQualifications.value = state.qualifications
        loaded = true
        if (refreshScores) {
            try {
                // A failed optional snapshot must not roll back canonical initialization.
                // Re-read under this transaction so publication cannot overwrite a newer owner.
                val current = database.withTransaction {
                    val runs = dao.runs().mapNotNull { runCatching { json.decodeFromString<BenchmarkRun>(it.payload) }.getOrNull() }
                    publish(runs)
                    runs
                }
                mutableHistory.value = current
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                loadWarning = "Measurements are saved. Derived scores could not refresh and will be rebuilt from saved results."
            }
        }
    }

    internal suspend fun updateEnrollment(revisions: Map<String, String>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadEnrollmentLocked()
            if (revisions == activeRevisions) return@withLock
            activeRevisions = revisions.toMap()
            check(preferences.edit().putString("active_revisions", json.encodeToString(revisions)).commit()) { "Could not save benchmark enrollment." }
            loadLocked()
            publishBestEffort(mutableHistory.value)
        }
    }

    suspend fun save(run: BenchmarkRun) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            val retained = withBookkeeping(run)
            val persistenceStarted = System.nanoTime()
            val revoked = database.withTransaction {
                val revoked = revokeRetainedSetupLocked(retained)
                dao.insertRuns(listOf(BenchmarkRunRecord(retained.id, retained.startedAt, json.encodeToString(retained))))
                revoked
            }
            observeBookkeeping(retained.id, "canonical_persistence", persistenceStarted)
            // Publish canonical state before any optional mirror or score work.
            val publicationStarted = System.nanoTime()
            mutableHistory.value = benchmarkUpdatedHistory(mutableHistory.value, revoked + withBookkeeping(retained))
            observeBookkeeping(retained.id, "state_publication", publicationStarted)
            if (retained.finished) {
                publishBestEffort(mutableHistory.value)
                flushBookkeepingLocked(retained.id)
            }
            scheduleMirror()
        }
    }

    /** Must share the transaction that records the invalidating canary or schema result. */
    private suspend fun revokeRetainedSetupLocked(run: BenchmarkRun): List<BenchmarkRun> {
        if (!run.invalidatesRetainedSetup()) return emptyList()
        val bindings = setOfNotNull(run.readinessBinding, run.readiness?.reuse?.bindingDigest)
        if (bindings.isEmpty()) return emptyList()
        // Avoid decoding unrelated full run/sample ledgers at every failure checkpoint.
        // The database prefilter is not authority: exact profile/binding checks follow.
        val revoked = bindings.flatMap { dao.possibleSetupBindings(it, run.startedAt, run.id) }.distinctBy { it.id }.map { json.decodeFromString<BenchmarkRun>(it.payload) }
            .filter { it.id != run.id && it.profileUid == run.profileUid && it.startedAt <= run.startedAt && it.readinessBinding in bindings }
            .map { it.copy(readinessBinding = null) }
        dao.insertRuns(revoked.map { BenchmarkRunRecord(it.id, it.startedAt, json.encodeToString(it)) })
        return revoked
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            database.withTransaction {
                // The canonical receipt may be newer than this instance's published history.
                // Deleting it would also erase the original request's reconciliation owner.
                val run = dao.runs().firstOrNull { it.id == id }?.let { json.decodeFromString<BenchmarkRun>(it.payload) }
                check(run?.samples?.any { it.engineeringCleanupPending() } != true) {
                    "Remote benchmark work must be reconciled before this saved result can be deleted."
                }
                if (run != null) revokeRetainedSetupLocked(if (run.finished) run else run.copy(stoppedReason = "An unfinished setup-reuse owner was deleted."))
                dao.deleteRun(id)
            }
            mutableHistory.value = dao.runs().map { json.decodeFromString<BenchmarkRun>(it.payload) }
            publishBestEffort(mutableHistory.value)
            scheduleMirror()
        }
    }

    /** Selection, current attempt and case result advance in one canonical transaction. */
    internal suspend fun checkpoint(batch: BenchmarkBatch, run: BenchmarkRun? = null, attempts: List<BenchmarkAttempt> = emptyList(), event: String = "CHECKPOINT") = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                loadLocked()
                val saved = dao.batches().firstOrNull { it.id == batch.id }?.let { json.decodeFromString<BenchmarkBatch>(it.payload) }
                // A concurrent Stop action cannot be overwritten by a case checkpoint.
                val accepted = if (saved == null && event == "MANIFEST_SAVED" && batch.suiteVersion >= 9 && batch.mode != BenchmarkMode.APP_AUDIT) {
                    val current = batch.copy(measurementVersion = 4, scoringVersion = 4, recoveryPolicy = "INDEPENDENT_CASES_AFTER_CONFIRMED_CLEANUP_V1")
                    if (batch.suiteVersion >= 10) {
                        val policy = batch.executionPolicy ?: BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
                        val seed = batch.fixtureRotationSeed ?: benchmarkHash(batch.id).take(12).toLong(16)
                        current.copy(
                            executionPolicy = policy,
                            fixtureRotationSeed = seed,
                            caseManifest = batch.caseManifest ?: when (batch.mode) {
                                BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.DELEGATION -> null
                                else -> benchmarkSuiteForVersion(batch.suiteVersion, batch.mode, seed)
                            },
                            items = batch.items.map { it.copy(configKey = benchmarkConfigKey(it.profile, batch.localEnvironment, policy)) }
                        )
                    } else {
                        current
                    }
                } else {
                    batch
                }
                benchmarkEffortComparisonIssue(accepted)?.let { error(it) }
                if (saved != null && (saved.effortComparisonPlan != null || accepted.effortComparisonPlan != null)) {
                    require(saved.effortComparisonPlan == accepted.effortComparisonPlan && saved.caseManifest == accepted.caseManifest && saved.fixtureRotationSeed == accepted.fixtureRotationSeed && saved.executionPolicy == accepted.executionPolicy) { "The accepted effort comparison permission and repeat corpora cannot change." }
                    require(saved.items.map { listOf(it.ordinal, it.profile, it.runId, it.configKey, it.effortTrial) } == accepted.items.map { listOf(it.ordinal, it.profile, it.runId, it.configKey, it.effortTrial) }) { "The accepted effort comparison membership cannot change." }
                }
                if (saved != null && (saved.targetedRetestOfRunId != null || accepted.targetedRetestOfRunId != null)) {
                    require(
                        saved.targetedRetestOfRunId == accepted.targetedRetestOfRunId &&
                            saved.caseManifest == accepted.caseManifest &&
                            saved.fixtureRotationSeed == accepted.fixtureRotationSeed &&
                            saved.executionPolicy == accepted.executionPolicy
                    ) { "The accepted targeted retest scope cannot change." }
                }
                require(run == null || run.targetedRetestOfRunId == accepted.targetedRetestOfRunId) { "The run must retain its targeted retest lineage." }
                if (saved?.engineeringPlan != null) {
                    val before = saved.engineeringPlan
                    val after = requireNotNull(accepted.engineeringPlan) { "The accepted engineering plan cannot be removed." }
                    val firstPreparation = before.externalFixtureDigests.isEmpty() && event == "ENGINEERING_MANIFEST_VERIFIED"
                    val sameIdentity = if (firstPreparation) {
                        benchmarkPreparedPlanPreservesAcceptedScope(before, after)
                    } else {
                        before.identityDigest() == after.identityDigest()
                    }
                    require(sameIdentity && before.valid() && after.valid() && saved.caseManifest == accepted.caseManifest) { "The accepted engineering cohort and task manifest cannot change." }
                    require(saved.items.map { listOf(it.ordinal, it.profile, it.runId, it.configKey, it.engineeringRepeatIndex, it.engineeringContextVariant) } == accepted.items.map { listOf(it.ordinal, it.profile, it.runId, it.configKey, it.engineeringRepeatIndex, it.engineeringContextVariant) }) { "Accepted engineering profile snapshots, order, repeat and context arm membership cannot change." }
                }
                if (saved?.audit != null) {
                    val before = saved.audit
                    val after = requireNotNull(accepted.audit) { "The accepted app audit manifest cannot be removed." }
                    require(before.id == after.id && before.startedAtEpochMs == after.startedAtEpochMs && before.schemaVersion == after.schemaVersion && before.catalogVersion == after.catalogVersion && before.lineCoverageAvailable == after.lineCoverageAvailable && before.plan == after.plan && before.catalogHash == after.catalogHash && before.options == after.options && before.limits == after.limits && before.sourceInventoryDigest == after.sourceInventoryDigest && before.sourceCommit == after.sourceCommit && before.buildVersion == after.buildVersion && before.buildVariant == after.buildVariant && before.sourceFileCount == after.sourceFileCount && before.sourceLineCount == after.sourceLineCount && before.sourceAreas == after.sourceAreas) { "The accepted app audit manifest cannot change." }
                    require(after.executedProbes >= before.executedProbes && after.networkProbesDispatched >= before.networkProbesDispatched && after.results.take(before.results.size) == before.results) { "Committed app audit evidence and budgets cannot be replaced." }
                }
                val effectiveBatch = if (event.startsWith("AUDIT_") || event.startsWith("PREPARATION_") || event in setOf("CASE_STARTED", "CASE_FINISHED", "CASE_NOT_ADMITTED", "CASE_INTERRUPTED", "CASE_DEPENDENCY_SKIPPED", "CASE_CAPABILITY_SKIPPED", "PREFLIGHT", "PREFLIGHT_CLEANUP", "PREFLIGHT_INTERRUPTED", "READINESS_CHECKPOINT", "READINESS_FINISHED")) accepted.copy(stopOrigin = saved?.stopOrigin ?: accepted.stopOrigin) else accepted
                // A run records one logical result per case. Repeated physical attempts
                // have their own retained attempt receipts; duplicate case rows must not
                // inflate coverage, exports or overwrite one canonical attempt in storage.
                var effectiveRun = run?.copy(
                    samples = run.samples.distinctBy { it.testId }.map { sample ->
                        if (sample.dispositionOnly) sample else sample.copy(attemptId = sample.attemptId ?: "${run.id}:${sample.testId}:0")
                    }
                )
                val existing = dao.attempts(batch.id).map { json.decodeFromString<BenchmarkAttempt>(it.payload) }.associateBy { it.id }.toMutableMap()
                val changed = attempts.map { it.id }.toMutableSet()
                attempts.forEach { existing[it.id] = it }
                effectiveRun = effectiveRun?.let { retainedRun ->
                    retainedRun.copy(
                        samples = retainedRun.samples.map { sample ->
                            existing[sample.attemptId]?.let { prior -> sample.copy(physicalRequestIds = sample.physicalRequestIds.ifEmpty { prior.physicalRequestIds }, invocationIds = sample.invocationIds.ifEmpty { prior.invocationIds }, logicalRequestId = sample.logicalRequestId ?: prior.logicalRequestId) } ?: sample
                        }
                    )
                }
                val finalizedRun = effectiveRun
                effectiveRun?.samples?.forEachIndexed { index, sample ->
                    if (sample.dispositionOnly) return@forEachIndexed
                    val id = checkNotNull(sample.attemptId)
                    val ownerRun = checkNotNull(finalizedRun)
                    val started = existing[id] ?: BenchmarkAttempt(
                        id, batch.id, ownerRun.queueOrdinal ?: 0, ownerRun.id, sample.testId, index, 0, 0,
                        recordKind = if (sample.outcome == BenchmarkOutcome.SKIPPED && sample.requestDispatched == false) "SYNTHETIC_DISPOSITION" else "RESULT_WITHOUT_START_RECEIPT"
                    )
                    val terminal = started.copy(
                        state = when (sample.outcome) {
                            BenchmarkOutcome.SKIPPED -> "SKIPPED"
                            BenchmarkOutcome.CANCELED -> "INTERRUPTED"
                            else -> "TERMINAL"
                        },
                        requestDispatched = sample.requestDispatched,
                        dispatchUncertain = sample.requestDispatched == null,
                        sample = sample,
                        physicalRequestIds = sample.physicalRequestIds,
                        logicalRequestId = sample.logicalRequestId ?: started.logicalRequestId,
                        invocationIds = sample.invocationIds
                    )
                    if (existing[id] != terminal) changed += id
                    existing[id] = terminal
                }
                if (finalizedRun?.finished == true) {
                    existing.replaceAll { id, attempt ->
                        if (attempt.runId == finalizedRun.id && attempt.state == "STARTED") {
                            changed += id
                            attempt.copy(state = "INTERRUPTED", dispatchUncertain = true)
                        } else {
                            attempt
                        }
                    }
                }
                checkpointLocked(effectiveBatch, effectiveRun, changed.mapNotNull(existing::get), event)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                throw BenchmarkStorageFailure(failure)
            }
        }
    }

    private suspend fun checkpointLocked(batch: BenchmarkBatch, run: BenchmarkRun?, attempts: List<BenchmarkAttempt>, event: String) {
        val retained = run?.let(::withBookkeeping)
        val persistenceStarted = System.nanoTime()
        val sequence = dao.nextSequence(batch.id)
        val revoked = database.withTransaction {
            val revoked = retained?.let { revokeRetainedSetupLocked(it) }.orEmpty()
            dao.checkpoint(
                BenchmarkBatchRecord(batch.id, batch.createdAt, batch.state.name, json.encodeToString(batch)),
                batch.items.map { BenchmarkQueueRecord(batch.id, it.ordinal, it.runId, it.state.name, json.encodeToString(it)) },
                retained?.let { BenchmarkRunRecord(it.id, it.startedAt, json.encodeToString(it)) },
                attempts.map { BenchmarkAttemptRecord(it.id, it.batchId, it.ordinal, it.caseId, json.encodeToString(it)) },
                BenchmarkEventRecord(batch.id, sequence, json.encodeToString(BenchmarkBatchEvent(batch.id, sequence, event, System.currentTimeMillis(), run?.id, attempts.lastOrNull()?.id)))
            )
            revoked
        }
        retained?.let { observeBookkeeping(it.id, "canonical_persistence", persistenceStarted) }
        val publicationStarted = System.nanoTime()
        mutableBatches.value = (listOf(batch) + mutableBatches.value.filterNot { it.id == batch.id }).sortedByDescending { it.createdAt }
        mutableHistory.value = benchmarkUpdatedHistory(mutableHistory.value, revoked + listOfNotNull(retained?.let(::withBookkeeping)))
        retained?.let { observeBookkeeping(it.id, "state_publication", publicationStarted) }
        if (run?.finished == true) {
            flushBookkeepingLocked(run.id)
            scoreJob?.cancel()
            scoreJob = scope.launch {
                delay(100)
                mutex.withLock { publishBestEffort(mutableHistory.value) }
            }
        }
        scheduleMirror()
    }

    /** Startup never admitted execution; retain the latest manifest before releasing its owner. */
    internal suspend fun interruptBeforeExecution(id: String, event: String): BenchmarkBatch? = withContext(Dispatchers.IO) {
        require(event in setOf("PREPARATION_TIMEOUT", "FOREGROUND_READINESS_TIMEOUT"))
        mutex.withLock {
            try {
                loadLocked()
                val batch = dao.batches().firstOrNull { it.id == id }?.let { json.decodeFromString<BenchmarkBatch>(it.payload) } ?: return@withLock null
                if (batch.state != BenchmarkBatchState.QUEUED || batch.activeOrdinal != null || batch.items.any { it.state == BenchmarkQueueState.RUNNING } || batch.audit?.activeProbeId != null) return@withLock null
                val now = System.currentTimeMillis()
                val origin = batch.stopOrigin ?: BenchmarkStopOrigin.SERVICE_INTERRUPTION
                val interrupted = batch.copy(
                    state = if (origin == BenchmarkStopOrigin.USER_STOP) BenchmarkBatchState.STOPPED else BenchmarkBatchState.INTERRUPTED,
                    stopOrigin = origin,
                    endedAt = now,
                    audit = batch.audit?.interrupted(now, origin.name)
                )
                checkpointLocked(interrupted, null, emptyList(), event)
                interrupted
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                throw BenchmarkStorageFailure(failure)
            }
        }
    }

    internal suspend fun recordStop(id: String, origin: BenchmarkStopOrigin, ordinal: Int?): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            val batch = dao.batches().firstOrNull { it.id == id }?.let { json.decodeFromString<BenchmarkBatch>(it.payload) } ?: return@withLock false
            if (origin == BenchmarkStopOrigin.USER_SKIP && (batch.activeOrdinal != ordinal || ordinal == null)) return@withLock false
            checkpointLocked(batch.copy(stopOrigin = origin), null, emptyList(), origin.name)
            true
        }
    }

    internal suspend fun batch(id: String): BenchmarkBatch? = withContext(Dispatchers.IO) {
        try {
            mutex.withLock {
                loadLocked()
                dao.batches().firstOrNull { it.id == id }?.let { json.decodeFromString<BenchmarkBatch>(it.payload) }
            }
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            throw BenchmarkStorageFailure(failure)
        }
    }

    internal suspend fun attemptsForBatch(id: String): List<BenchmarkAttempt> = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            dao.attempts(id).map { json.decodeFromString<BenchmarkAttempt>(it.payload) }
        }
    }

    internal suspend fun recoverBatches() {
        load()
        batches.value.filter { it.state in setOf(BenchmarkBatchState.RUNNING, BenchmarkBatchState.QUEUED) || it.audit?.activeProbeId != null || it.items.any { item -> item.state == BenchmarkQueueState.RUNNING } }.forEach { old ->
            if (old.mode == BenchmarkMode.APP_AUDIT || old.audit != null) {
                checkpoint(recoverAppAuditBatch(old, System.currentTimeMillis()), event = "AUDIT_RECOVERED")
                return@forEach
            }
            val savedAttempts = dao.attempts(old.id).map { json.decodeFromString<BenchmarkAttempt>(it.payload) }
            val active = old.items.firstOrNull { it.state == BenchmarkQueueState.RUNNING }
            val savedRun = active?.let { item -> history.value.firstOrNull { it.id == item.runId } }?.let { it.withInterruptedPreparation(old.stopOrigin ?: it.cancellationOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION) }
            if (old.engineeringPlan != null) {
                val retained = savedRun?.let { benchmarkEngineeringInterruptedRun(it, savedAttempts) }
                val reason = if (retained?.samples?.any { it.engineeringCleanupPending() } == true) ENGINEERING_RECONCILIATION_MESSAGE else "Execution was interrupted. Committed candidates are retained; only unattempted tasks may resume."
                val recovered = benchmarkEngineeringPausedBatch(old, retained, reason).copy(
                    stopOrigin = old.stopOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION,
                    items = old.items.map { item ->
                        if (item.state == BenchmarkQueueState.RUNNING) item.copy(state = BenchmarkQueueState.QUEUED, endedAt = null, activeCaseId = null) else item
                    }
                )
                checkpoint(recovered, retained, savedAttempts.filter { it.state == "STARTED" }.map { it.copy(state = "INTERRUPTED", dispatchUncertain = true) }, "ENGINEERING_RECOVERED")
                return@forEach
            }
            if (active != null && savedRun != null && benchmarkCanResumeCommittedCases(old, active, savedRun, savedAttempts, dev.chungjungsoo.gptmobile.BuildConfig.APP_COMMIT)) {
                val now = System.currentTimeMillis()
                val retained = savedRun.copy(
                    finished = true,
                    state = "INTERRUPTED",
                    cancellationOrigin = BenchmarkStopOrigin.PROCESS_INTERRUPTION,
                    endedAt = now,
                    stoppedReason = "Committed case checkpoint retained. Resume remaining cases explicitly."
                )
                val paused = old.copy(
                    state = BenchmarkBatchState.INTERRUPTED,
                    activeOrdinal = null,
                    stopOrigin = BenchmarkStopOrigin.PROCESS_INTERRUPTION,
                    endedAt = now,
                    items = old.items.map {
                        if (it.ordinal == active.ordinal) {
                            it.copy(state = BenchmarkQueueState.QUEUED, endedAt = null, activeCaseId = null, resumeCommittedCases = true)
                        } else {
                            it
                        }
                    }
                )
                checkpoint(paused, retained, event = "FIXTURE_CHECKPOINT_RECOVERED")
                return@forEach
            }
            // A crash after the final case transaction must not turn a fully recorded profile into a replay.
            val allCasesCommitted = savedRun != null &&
                savedRun.plannedTrials > 0 &&
                savedRun.samples.size == savedRun.plannedTrials &&
                savedRun.samples.map { it.testId }.toSet() == benchmarkSuiteForRun(savedRun).map { it.id }.toSet() &&
                savedAttempts.none { it.runId == savedRun.id && it.state == "STARTED" } &&
                savedRun.samples.none { it.outcome == BenchmarkOutcome.CANCELED }
            val terminal = when {
                savedRun?.preparation?.failure?.code in setOf("USER_STOP", "SERVICE_INTERRUPTION", "PROCESS_INTERRUPTION") -> BenchmarkQueueState.INTERRUPTED
                savedRun?.preparation?.failure != null -> if (old.stopOrigin == BenchmarkStopOrigin.USER_SKIP) BenchmarkQueueState.SKIPPED else BenchmarkQueueState.BLOCKED
                !allCasesCommitted -> BenchmarkQueueState.INTERRUPTED
                old.stopOrigin == BenchmarkStopOrigin.USER_SKIP -> BenchmarkQueueState.SKIPPED
                savedRun!!.samples.any { it.recoveryAction(old.recoveryPolicy == "INDEPENDENT_CASES_AFTER_CONFIRMED_CLEANUP_V1") !in setOf(BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES, BenchmarkRecoveryAction.SKIP_DEPENDENTS) } -> BenchmarkQueueState.FAILED
                else -> BenchmarkQueueState.COMPLETED
            }
            val now = System.currentTimeMillis()
            val retainedFailure = savedRun?.samples?.firstOrNull { it.outcome in setOf(BenchmarkOutcome.FAILED, BenchmarkOutcome.PARTIAL) || it.executionFailure() || it.runtimeCleanup?.safeForSuccessor == false }
            val recoveredRun = savedRun?.copy(finished = true, state = if (terminal == BenchmarkQueueState.COMPLETED && retainedFailure != null) "COMPLETED_WITH_FAILURES" else terminal.name, canceled = savedRun.canceled || old.stopOrigin == BenchmarkStopOrigin.USER_STOP, cancellationOrigin = old.stopOrigin ?: savedRun.cancellationOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION.takeUnless { allCasesCommitted }, endedAt = now, stoppedReason = if (terminal == BenchmarkQueueState.COMPLETED) null else savedRun.preparation?.failure?.message ?: savedRun.samples.lastOrNull { it.executionFailure() }?.error ?: "Benchmark interrupted when Android stopped the app.")
            val recovered = old.copy(
                state = if (old.state == BenchmarkBatchState.STORAGE_PAUSED) {
                    old.state
                } else if (old.stopOrigin == BenchmarkStopOrigin.USER_STOP) {
                    BenchmarkBatchState.STOPPED
                } else {
                    BenchmarkBatchState.INTERRUPTED
                },
                activeOrdinal = null,
                endedAt = now,
                stopOrigin = old.stopOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION,
                items = old.items.map { if (it.state == BenchmarkQueueState.RUNNING) it.copy(state = terminal, endedAt = now, activeCaseId = null, completedCases = savedRun?.let { benchmarkCoverage(it).executed } ?: it.completedCases, failure = savedRun?.preparation?.failure ?: if (allCasesCommitted) retainedFailure?.let { sample -> sample.failure ?: BenchmarkFailure(sample.failureCategory ?: "MODEL_QUALITY", sample.runtimeStage ?: "validation", sample.error ?: "A case did not meet its fixture requirements.", scope = "request", failureScope = BenchmarkFailureScope.REQUEST) } else BenchmarkFailure("PROCESS_INTERRUPTION", "unknown", "Android interrupted this profile; an in-flight request may have reached its provider.")) else it }
            )
            val interrupted = savedAttempts.filter { it.state == "STARTED" }.map { it.copy(state = "INTERRUPTED", dispatchUncertain = true) }
            checkpoint(recovered.copy(state = recovered.completionState()), recoveredRun, interrupted, "RECOVERED")
        }
    }

    internal suspend fun markInterruptedRuns() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            val recovered = mutableHistory.value.mapNotNull { run ->
                val origin = mutableBatches.value.firstOrNull { it.id == run.batchId }?.stopOrigin ?: run.cancellationOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION
                val next = if (run.engineeringPlan != null) {
                    run
                } else if (run.finished) {
                    run.withInterruptedPreparation(origin)
                } else {
                    run.copy(
                        finished = true,
                        canceled = origin == BenchmarkStopOrigin.USER_STOP,
                        state = "INTERRUPTED",
                        cancellationOrigin = origin,
                        endedAt = System.currentTimeMillis(),
                        stoppedReason = run.stoppedReason ?: "Benchmark interrupted when Android stopped the app."
                    ).withInterruptedPreparation(origin)
                }
                next.takeUnless { it == run }
            }
            if (recovered.isNotEmpty()) persist(recovered)
            val interrupted = mutableRuntimeTrials.value.filterNot { it.finished }.map { it.copy(finished = true, completed = false, failure = "Benchmark interrupted before its completion record was saved") }
            if (interrupted.isNotEmpty()) {
                dao.insertRuntimeTrials(interrupted.map { RuntimeTrialRecord(it.id, it.timestamp, json.encodeToString(it)) })
                val byId = interrupted.associateBy { it.id }
                mutableRuntimeTrials.value = mutableRuntimeTrials.value.map { byId[it.id] ?: it }
            }
        }
    }

    private suspend fun publishBestEffort(runs: List<BenchmarkRun>, prepared: BenchmarkScoreSnapshot? = null) {
        try {
            publish(runs, prepared)
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            loadWarning = "Measurements are saved. Derived scores could not refresh and will be rebuilt from saved results."
        }
    }

    private suspend fun publish(runs: List<BenchmarkRun>, prepared: BenchmarkScoreSnapshot? = null) {
        val previous = dao.current()?.generation ?: 0L
        val aggregationStarted = System.nanoTime()
        val next = prepared?.copy(generation = previous + 1) ?: withContext(Dispatchers.Default) {
            DynamicScoreEngine.snapshot(runs, previous + 1, System.currentTimeMillis(), activeRevisions)
        }
        val latest = runs.maxByOrNull { it.startedAt }
        if (prepared == null) latest?.let { observeBookkeeping(it.id, "score_aggregation", aggregationStarted) }
        if (next.rows == mutableSnapshot.value?.rows && next.policy == mutableSnapshot.value?.policy && next.enrollment == mutableSnapshot.value?.enrollment) return
        // Canonical run mutations have already committed; score publication never rewrites history.
        val persistenceStarted = System.nanoTime()
        dao.publish(emptyList(), BenchmarkSnapshotRecord(next.generation, next.createdAt, json.encodeToString(next)))
        latest?.let { observeBookkeeping(it.id, "canonical_persistence", persistenceStarted) }
        val publicationStarted = System.nanoTime()
        mutableSnapshot.value = next
        latest?.let {
            observeBookkeeping(it.id, "state_publication", publicationStarted)
            if (it.finished) flushBookkeepingLocked(it.id)
        }
    }

    private fun withBookkeeping(run: BenchmarkRun): BenchmarkRun {
        if (run.suiteVersion >= 16) bookkeeping.putIfAbsent(run.id, run.bookkeeping ?: mutableHistory.value.firstOrNull { it.id == run.id }?.bookkeeping ?: BenchmarkBookkeepingSummary())
        return run.copy(bookkeeping = bookkeeping[run.id] ?: mutableHistory.value.firstOrNull { it.id == run.id }?.bookkeeping ?: run.bookkeeping)
    }

    private fun observeBookkeeping(runId: String, phase: String, startedNanos: Long) {
        if (runId !in bookkeeping && mutableHistory.value.firstOrNull { it.id == runId }?.suiteVersion?.let { it >= 16 } != true) return
        val current = bookkeeping.remove(runId) ?: mutableHistory.value.firstOrNull { it.id == runId }?.bookkeeping ?: BenchmarkBookkeepingSummary()
        bookkeeping[runId] = current.observe(phase, (System.nanoTime() - startedNanos).coerceAtLeast(0) / 1_000_000.0)
        while (bookkeeping.size > 32) bookkeeping.remove(bookkeeping.keys.first())
    }

    private suspend fun flushBookkeepingLocked(runId: String) {
        val run = mutableHistory.value.firstOrNull { it.id == runId } ?: return
        val measured = withBookkeeping(run)
        if (measured.bookkeeping == run.bookkeeping) return
        try {
            dao.insertRuns(listOf(BenchmarkRunRecord(measured.id, measured.startedAt, json.encodeToString(measured))))
            // Receipt persistence is not recursively measured; UI timing never emits another state.
            mutableHistory.value = benchmarkUpdatedHistory(mutableHistory.value, listOf(measured))
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            loadWarning = "Results are saved. Some bookkeeping timing observations could not be retained."
        }
    }

    internal suspend fun recordResultPresentation(runId: String?, elapsedMs: Double) = withContext(Dispatchers.IO) {
        if (runId == null) return@withContext
        mutex.withLock {
            val run = mutableHistory.value.firstOrNull { it.id == runId } ?: return@withLock
            if (run.suiteVersion < 16) return@withLock
            val current = bookkeeping.remove(runId) ?: run.bookkeeping ?: BenchmarkBookkeepingSummary()
            bookkeeping[runId] = current.observe("result_presentation", elapsedMs)
            while (bookkeeping.size > 32) bookkeeping.remove(bookkeeping.keys.first())
            if (run.finished) {
                // No StateFlow emission here: recording the UI's own work must not trigger it again.
                val measured = run.copy(bookkeeping = bookkeeping[runId])
                try {
                    dao.insertRuns(listOf(BenchmarkRunRecord(measured.id, measured.startedAt, json.encodeToString(measured))))
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    loadWarning = "Results are saved. Presentation timing could not be retained."
                }
            }
        }
    }

    fun close() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        scope.cancel()
        database.close()
    }

    suspend fun exportJson(includeScoreHistory: Boolean = false): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            json.encodeToString(
                BenchmarkBackupPayload(
                    runs = mutableHistory.value,
                    scoreTable = mutableSnapshot.value,
                    scoreHistory = if (includeScoreHistory) dao.snapshots().map { json.decodeFromString<BenchmarkScoreSnapshot>(it.payload) } else emptyList(),
                    enrollment = activeRevisions ?: mutableSnapshot.value?.enrollment ?: mutableSnapshot.value?.rows?.takeIf { it.isNotEmpty() }?.associate { it.profileUid to it.revision },
                    runtimeTrials = mutableRuntimeTrials.value,
                    runtimeQualifications = mutableQualifications.value,
                    runtimeDecisions = dao.runtimeDecisions().map { json.decodeFromString<RuntimePlanDecisionRecord>(it.payload) },
                    batches = mutableBatches.value,
                    attempts = mutableBatches.value.flatMap { batch -> dao.attempts(batch.id).map { json.decodeFromString<BenchmarkAttempt>(it.payload) } },
                    batchEvents = if (includeScoreHistory) mutableBatches.value.flatMap { batch -> dao.events(batch.id).map { json.decodeFromString<BenchmarkBatchEvent>(it.payload) } } else emptyList()
                )
            )
        }
    }

    /** Export never hydrates/re-publishes history or parses an obsolete canonical backup mirror. */
    suspend fun writeExport(
        output: OutputStream,
        detailed: Boolean = false,
        includePrivateProfileDetails: Boolean = false
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadEnrollmentLocked()
            val cancellation = kotlin.coroutines.coroutineContext
            val canonical =
                dao.canonicalInitialized() ||
                    database.openHelper.readableDatabase.query("SELECT EXISTS(SELECT 1 FROM benchmark_runs)").use { cursor ->
                        cursor.moveToFirst() && cursor.getInt(0) != 0
                    }
            // SharedPreferences already owns its backing String. Only an uninitialized legacy
            // store needs its JSON; export neither migrates it nor creates another history tree.
            val legacyHistory = if (canonical) null else preferences.getString("history", null)

            fun records(table: BenchmarkExportTable): Sequence<JsonElement> =
                sequence {
                    val rows =
                        when (table) {
                            BenchmarkExportTable.ATTEMPTS -> "SELECT records.rowid FROM benchmark_attempts records LEFT JOIN benchmark_batches batches ON records.batchId = batches.id ORDER BY batches.createdAt DESC, records.ordinal, records.rowid"
                            BenchmarkExportTable.EVENTS -> "SELECT records.rowid FROM benchmark_batch_events records LEFT JOIN benchmark_batches batches ON records.batchId = batches.id ORDER BY batches.createdAt DESC, records.sequence"
                            else -> "SELECT rowid FROM ${table.table} ORDER BY ${table.order}"
                        }
                    // Only row identifiers are retained. Do not suspend a live cursor across
                    // yield: a destination failure can abandon a Sequence before its finally runs.
                    val ids =
                        database.openHelper.readableDatabase.query(rows).use { cursor ->
                            buildList {
                                while (cursor.moveToNext()) {
                                    cancellation.ensureActive()
                                    add(cursor.getLong(0))
                                }
                            }
                        }
                    ids.forEach { rowId ->
                        cancellation.ensureActive()
                        yield(readExportRecord(table, rowId, cancellation))
                    }
                }

            fun originalRuns(): Sequence<JsonElement> =
                if (legacyHistory ==
                    null
                ) {
                    records(BenchmarkExportTable.RUNS)
                } else {
                    benchmarkLegacyExportRecords(legacyHistory) { cancellation.ensureActive() }
                }

            fun completeRuns(): Sequence<BenchmarkRun> =
                originalRuns().map { benchmarkExportJson.decodeFromJsonElement(BenchmarkRun.serializer(), it) }
            val comparisons = completeRuns().map(::benchmarkExportComparisonRun).toList()
            val batches =
                records(BenchmarkExportTable.BATCHES)
                    .map {
                        benchmarkExportJson
                            .decodeFromJsonElement(
                                BenchmarkBatch.serializer(),
                                it
                            ).copy(
                                items = emptyList(),
                                delegationPrimary = null,
                                delegationReviewer = null,
                                delegationSettings = null,
                                caseManifest = null
                            )
                    }.toList()
            val rawScore =
                database.openHelper.readableDatabase
                    .query(
                        "SELECT rowid FROM benchmark_snapshots WHERE generation = (SELECT generation FROM benchmark_current WHERE id = 1)"
                    ).use { cursor ->
                        if (cursor.moveToFirst()) {
                            readExportRecord(
                                BenchmarkExportTable.SCORES,
                                cursor.getLong(0),
                                cancellation
                            )
                        } else {
                            JsonNull
                        }
                    }
            val snapshot =
                rawScore
                    .takeUnless {
                        it == JsonNull
                    }?.let { benchmarkExportJson.decodeFromJsonElement(BenchmarkScoreSnapshot.serializer(), it) }
            val enrollment =
                activeRevisions ?: snapshot?.enrollment
                    ?: snapshot?.rows?.takeIf { it.isNotEmpty() }?.associate { it.profileUid to it.revision }
            val source = BenchmarkExportSource(comparisons, batches, snapshot, enrollment, rawScore, readCompleteRuns = ::completeRuns)

            fun storedRecords(table: BenchmarkExportTable): BenchmarkExportRecords =
                benchmarkExportRecords {
                    val originals = if (table == BenchmarkExportTable.RUNS) originalRuns() else records(table)
                    originals.forEach { original ->
                        cancellation.ensureActive()
                        // Never normalize a raw record with its body-free comparison projection.
                        val normalized =
                            when (table) {
                                BenchmarkExportTable.RUNS ->
                                    benchmarkExportJson.encodeToJsonElement(
                                        BenchmarkRun.serializer(),
                                        benchmarkExportJson.decodeFromJsonElement(BenchmarkRun.serializer(), original)
                                    )
                                BenchmarkExportTable.BATCHES ->
                                    benchmarkExportJson.encodeToJsonElement(
                                        BenchmarkBatch.serializer(),
                                        benchmarkExportJson.decodeFromJsonElement(BenchmarkBatch.serializer(), original)
                                    )
                                BenchmarkExportTable.ATTEMPTS -> normalizeBenchmarkExportAttempt(original)
                                else -> null
                            }
                        add(if (normalized == null) original else preserveBenchmarkExportUnknown(original, normalized))
                    }
                }
            val writer = BenchmarkStreamingExport(output, includePrivateProfileDetails)
            writeBenchmarkExport(writer, source, detailed) { fields ->
                fields.put("runs", storedRecords(BenchmarkExportTable.RUNS))
                fields.put("scoreTable", rawScore)
                if (detailed) fields.put("scoreHistory", storedRecords(BenchmarkExportTable.SCORES))
                fields.put(
                    "enrollment",
                    enrollment?.let {
                        JsonObject(
                            it.mapValues { (_, value) ->
                                JsonPrimitive(value)
                            }
                        )
                    } ?: JsonNull
                )
                fields.put("runtimeTrials", storedRecords(BenchmarkExportTable.TRIALS))
                fields.put("runtimeQualifications", storedRecords(BenchmarkExportTable.QUALIFICATIONS))
                fields.put("runtimeDecisions", storedRecords(BenchmarkExportTable.DECISIONS))
                fields.put("batches", storedRecords(BenchmarkExportTable.BATCHES))
                fields.put("attempts", storedRecords(BenchmarkExportTable.ATTEMPTS))
                if (detailed) fields.put("batchEvents", storedRecords(BenchmarkExportTable.EVENTS))
            }
            cancellation.ensureActive()
            writer.finish()
        }
    }

    /** SQLite substr offsets count code points; no full payload enters a CursorWindow. */
    private fun readExportRecord(table: BenchmarkExportTable, rowId: Long, cancellation: kotlin.coroutines.CoroutineContext): JsonElement {
        val payload = StringBuilder()
        var offset = 1L
        val chunkCharacters = 64 * 1024
        while (true) {
            cancellation.ensureActive()
            val chunk = database.openHelper.readableDatabase.query(
                "SELECT substr(payload, ?, ?) FROM ${table.table} WHERE rowid = ?",
                arrayOf<Any>(offset, chunkCharacters, rowId)
            ).use { cursor ->
                check(cursor.moveToFirst()) { "Benchmark export record disappeared from its snapshot." }
                cursor.getString(0)
            }
            payload.append(chunk)
            val characters = chunk.codePointCount(0, chunk.length)
            if (characters < chunkCharacters) break
            offset += characters
        }
        return benchmarkExportJson.parseToJsonElement(payload.toString())
    }

    /** Early admission for wider restores; the committed import checks again. */
    suspend fun ensureBackupReplacementAllowed() = withContext(Dispatchers.IO) {
        mutex.withLock {
            database.withTransaction {
                check(canonicalBackupRuns().none { run -> run.samples.any { it.engineeringCleanupPending() } }) {
                    "Remote benchmark work must be reconciled before saved results can be replaced."
                }
            }
        }
    }

    private inline fun <reified T> decodeCanonicalBackupRecord(payload: String): T = try {
        json.decodeFromString<T>(payload)
    } catch (_: SerializationException) {
        throw IllegalStateException("Saved benchmark ownership could not be read. Recover the saved results before replacing them.")
    }

    private suspend fun canonicalBackupRuns(): List<BenchmarkRun> = dao.runs().map { decodeCanonicalBackupRecord(it.payload) }

    private sealed interface BackupImportCommit

    private data class BackupRetention(val optionalDisplayUnavailable: Boolean) : BackupImportCommit {
        val notice: String get() = BENCHMARK_BACKUP_RETAINED_NOTICE + if (optionalDisplayUnavailable) " Some saved runtime or score display data is unavailable." else ""
    }

    private data class BackupReplacement(val runs: List<BenchmarkRun>, val batches: List<BenchmarkBatch>, val snapshot: BenchmarkScoreSnapshot) : BackupImportCommit

    /** Called only inside the authoritative transaction; retaining a section performs no writes. */
    private suspend fun retainPendingBackupOwnership(): BackupRetention? {
        val runs = canonicalBackupRuns()
        if (runs.none { run -> run.samples.any { it.engineeringCleanupPending() } }) return null
        val batches = dao.batches().map { decodeCanonicalBackupRecord<BenchmarkBatch>(it.payload) }
        var optionalDisplayUnavailable = false
        fun <T> optionalDisplay(decode: () -> T): T? = try {
            decode()
        } catch (_: SerializationException) {
            optionalDisplayUnavailable = true
            null
        }
        val trials = dao.runtimeTrials().mapNotNull { optionalDisplay { json.decodeFromString<RuntimeTrial>(it.payload) } }
        val qualifications = dao.runtimeQualifications().mapNotNull { optionalDisplay { json.decodeFromString<RuntimeQualificationResult>(it.payload) } }
        val snapshot = dao.current()?.let { optionalDisplay { json.decodeFromString<BenchmarkScoreSnapshot>(it.payload) } }
        loadEnrollmentLocked()
        mutableHistory.value = runs
        mutableBatches.value = batches
        mutableRuntimeTrials.value = trials
        mutableQualifications.value = qualifications
        mutableSnapshot.value = snapshot
        loaded = true
        return BackupRetention(optionalDisplayUnavailable)
    }

    /** Direct history import keeps the original owners while restoring unrelated results. */
    suspend fun importBackupJson(payload: String) {
        importBackup(payload, BenchmarkBackupImportMode.DIRECT)
    }

    /** Only a wider restore whose main transaction committed may retain this entire section. */
    internal suspend fun importCommittedBackupJson(payload: String): BenchmarkBackupImportOutcome =
        importBackup(payload, BenchmarkBackupImportMode.COMMITTED_RESTORE)

    private suspend fun importBackup(payload: String, mode: BenchmarkBackupImportMode): BenchmarkBackupImportOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val bundle = decodeBackup(payload)
            // Import publishes one merged score snapshot below; loading must not rewrite
            // canonical receipt payloads through a derived-score refresh before preserving them.
            // Serialize legacy initialization too, so a concurrent owner cannot be replaced by its mirror.
            val retainedBeforeLoad = database.withTransaction {
                val retention = if (mode == BenchmarkBackupImportMode.COMMITTED_RESTORE) retainPendingBackupOwnership() else null
                if (retention == null) {
                    canonicalBackupRuns()
                    dao.batches().forEach { decodeCanonicalBackupRecord<BenchmarkBatch>(it.payload) }
                    loadLocked(refreshScores = false)
                }
                retention
            }
            if (retainedBeforeLoad != null) {
                loadWarning = retainedBeforeLoad.notice
                return@withLock BenchmarkBackupImportOutcome.RETAINED_PENDING_OWNERSHIP
            }
            val restoredRuns = bundle.runs.distinctBy { it.id }.map { imported ->
                // Imported measurements remain historical; they cannot grant setup-cache reuse.
                val run = imported.copy(readinessBinding = null)
                val origin = bundle.batches.firstOrNull { it.id == run.batchId }?.stopOrigin ?: run.cancellationOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION
                if (run.finished) run.withInterruptedPreparation(origin) else run.copy(finished = true, canceled = origin == BenchmarkStopOrigin.USER_STOP, state = "INTERRUPTED", cancellationOrigin = origin, stoppedReason = run.stoppedReason ?: "Benchmark was in progress at export; restored without replaying requests.").withInterruptedPreparation(origin)
            }.sortedByDescending { it.startedAt }
            val trials = bundle.runtimeTrials.map { it.copy(historical = true, finished = true, completed = it.finished && it.completed, failure = if (it.finished) it.failure else "Benchmark interrupted at backup time") }
            val qualifications = bundle.runtimeQualifications.map { it.copy(status = QualificationStatus.HISTORICAL, actualBackendConfirmed = false, reason = "Restored evidence requires local verification") }
            val restoredBatches = bundle.batches.map { batch ->
                if (batch.state in setOf(BenchmarkBatchState.RUNNING, BenchmarkBatchState.QUEUED) || batch.items.any { it.state == BenchmarkQueueState.RUNNING }) {
                    batch.copy(
                        state = if (batch.stopOrigin == BenchmarkStopOrigin.USER_STOP) BenchmarkBatchState.STOPPED else BenchmarkBatchState.INTERRUPTED,
                        activeOrdinal = null,
                        endedAt = System.currentTimeMillis(),
                        stopOrigin = batch.stopOrigin ?: BenchmarkStopOrigin.PROCESS_INTERRUPTION,
                        items = batch.items.map { if (it.state == BenchmarkQueueState.RUNNING) it.copy(state = BenchmarkQueueState.INTERRUPTED, endedAt = System.currentTimeMillis()) else it }
                    )
                } else {
                    batch
                }
            }
            val restoredAttempts = bundle.attempts.map { if (it.state == "STARTED") it.copy(state = "INTERRUPTED", dispatchUncertain = true) else it }
            val committed = database.withTransaction<BackupImportCommit> {
                if (mode == BenchmarkBackupImportMode.COMMITTED_RESTORE) retainPendingBackupOwnership()?.let { return@withTransaction it }
                // These records may be newer than the published flows or a backup's saved history.
                // Read and preserve original owners atomically with replacement, including rollback replay.
                val localRuns = dao.runs()
                val localBatches = dao.batches()
                val canonical = BenchmarkRestoreState(
                    runs = localRuns.map { decodeCanonicalBackupRecord<BenchmarkRun>(it.payload) },
                    batches = localBatches.map { decodeCanonicalBackupRecord<BenchmarkBatch>(it.payload) }
                )
                val ownership = benchmarkRestoreOwnership(canonical)
                val localAttempts = ownership.batchIds.flatMap { dao.attempts(it) }
                val localEvents = ownership.batchIds.flatMap { dao.events(it) }
                val localQueue = ownership.batchIds.flatMap { batchId ->
                    database.openHelper.readableDatabase.query(
                        "SELECT batchId, ordinal, runId, state, payload FROM benchmark_queue WHERE batchId = ? ORDER BY ordinal",
                        arrayOf<Any>(batchId)
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) add(BenchmarkQueueRecord(cursor.getString(0), cursor.getInt(1), cursor.getString(2), cursor.getString(3), cursor.getString(4)))
                        }
                    }
                }
                val merged = benchmarkMergeRestoreOwnership(
                    canonical.copy(
                        attempts = localAttempts.map { decodeCanonicalBackupRecord<BenchmarkAttempt>(it.payload) },
                        events = localEvents.map { decodeCanonicalBackupRecord<BenchmarkBatchEvent>(it.payload) }
                    ),
                    BenchmarkRestoreState(restoredRuns, restoredBatches, restoredAttempts, bundle.batchEvents),
                    ownership
                )
                val retainedRuns = localRuns.filter { it.id in ownership.runIds }.associateBy { it.id }
                val retainedBatches = localBatches.filter { it.id in ownership.batchIds }.associateBy { it.id }
                val retainedAttempts = localAttempts.associateBy { it.id }
                val retainedEvents = localEvents.associateBy { it.batchId to it.sequence }
                val snapshot = DynamicScoreEngine.snapshot(merged.runs, (dao.current()?.generation ?: 0) + 1, System.currentTimeMillis(), activeRevisions)
                dao.restoreAll(
                    merged.runs.map { retainedRuns[it.id] ?: BenchmarkRunRecord(it.id, it.startedAt, json.encodeToString(it)) },
                    BenchmarkSnapshotRecord(snapshot.generation, snapshot.createdAt, json.encodeToString(snapshot)),
                    trials.map { RuntimeTrialRecord(it.id, it.timestamp, json.encodeToString(it)) },
                    qualifications.map { RuntimeQualificationRecord(it.plan.id, json.encodeToString(it)) },
                    bundle.runtimeDecisions.take(500).map { RuntimeDecisionRecord(it.id, it.timestamp, json.encodeToString(it.copy(historical = true))) },
                    merged.batches.map { retainedBatches[it.id] ?: BenchmarkBatchRecord(it.id, it.createdAt, it.state.name, json.encodeToString(it)) },
                    merged.batches.filterNot { it.id in ownership.batchIds }.flatMap { batch -> batch.items.map { BenchmarkQueueRecord(batch.id, it.ordinal, it.runId, it.state.name, json.encodeToString(it)) } } + localQueue,
                    merged.attempts.map { retainedAttempts[it.id] ?: BenchmarkAttemptRecord(it.id, it.batchId, it.ordinal, it.caseId, json.encodeToString(it)) },
                    merged.events.map { retainedEvents[it.batchId to it.sequence] ?: BenchmarkEventRecord(it.batchId, it.sequence, json.encodeToString(it)) }
                )
                // Publish precisely what committed, not the incoming list or a stale pre-transaction flow.
                BackupReplacement(canonicalBackupRuns(), dao.batches().map { decodeCanonicalBackupRecord<BenchmarkBatch>(it.payload) }, snapshot)
            }
            if (committed is BackupRetention) {
                loadWarning = committed.notice
                return@withLock BenchmarkBackupImportOutcome.RETAINED_PENDING_OWNERSHIP
            }
            check(committed is BackupReplacement)
            mutableRuntimeTrials.value = trials
            mutableQualifications.value = qualifications
            mutableHistory.value = committed.runs
            mutableSnapshot.value = committed.snapshot
            mutableBatches.value = committed.batches
            scheduleMirror()
            if (loadWarning?.startsWith(BENCHMARK_BACKUP_RETAINED_NOTICE) == true) loadWarning = null
            BenchmarkBackupImportOutcome.REPLACED
        }
    }

    fun validateBackupJson(payload: String) {
        decodeBackup(payload)
    }

    private fun decodeBackup(payload: String): BenchmarkBackupPayload = try {
        val parsed = json.parseToJsonElement(payload)
        val decoded = try {
            if (parsed is JsonObject) benchmarkDeduplicateBackupRecords(restoreBenchmarkNormalizedExport(parsed)) else parsed
        } catch (_: IllegalArgumentException) {
            // Reference/identity validation is part of decoding. Give malformed
            // normalized exports the same sanitized boundary as serializer errors.
            throw SerializationException("Invalid benchmark backup structure.")
        }
        val bundle = if (decoded is JsonObject) {
            // Shareable exports represent a redacted endpoint as null. The frozen
            // profile has a non-null URL and its default represents an absent URL.
            val batches = decoded["batches"]
            val normalized = if (batches is JsonArray) {
                val diagnosticExport = decoded["format"] in setOf(JsonPrimitive("gptmobile.benchmarks.v2"), JsonPrimitive("gptmobile.benchmarks.v3"))
                JsonObject(decoded + ("batches" to JsonArray(batches.map { restoreRedactedBatch(it, diagnosticExport) })))
            } else {
                decoded
            }
            json.decodeFromJsonElement<BenchmarkBackupPayload>(normalized).also {
                val storageField = decoded["storageSchemaVersion"]
                val storageVersion = if (storageField == null) it.schemaVersion else requireNotNull((storageField as? JsonPrimitive)?.intOrNull) { "Invalid benchmark storage schema version." }
                require(it.schemaVersion in 1..3 && storageVersion in 1..3) { "This benchmark backup requires a newer app version." }
            }
        } else {
            BenchmarkBackupPayload(runs = json.decodeFromJsonElement<List<BenchmarkRun>>(decoded))
        }
        val runs = bundle.runs
        require(runs.size <= MAX_BACKUP_RUNS) { "Benchmark backup contains too many runs." }
        require(runs.all { it.id.isNotBlank() && it.profileUid.isNotBlank() }) { "Benchmark backup contains invalid records." }
        require(bundle.batches.size <= MAX_BACKUP_RUNS && bundle.attempts.size <= MAX_BACKUP_RUNS * 100) { "Benchmark queue backup is too large" }
        require(bundle.batches.all { batch -> batch.id.isNotBlank() && batch.items.map { it.ordinal }.distinct().size == batch.items.size && batch.items.all { it.runId.isNotBlank() && it.profile.uid.isNotBlank() } }) { "Invalid benchmark queue" }
        require(bundle.runtimeTrials.size <= MAX_BACKUP_RUNS && bundle.runtimeQualifications.size <= MAX_BACKUP_RUNS) { "Runtime evidence backup is too large" }
        require(bundle.runtimeTrials.all { it.id.isNotBlank() && it.durationMs >= 0 }) { "Invalid runtime trial" }
        bundle
    } catch (_: SerializationException) {
        // Serializer exceptions can contain profile/backup JSON. Do not attach them.
        throw IllegalArgumentException("Invalid benchmark backup data. The JSON structure does not match a supported benchmark backup.")
    }

    private fun restoreRedactedBatch(element: JsonElement, diagnosticExport: Boolean): JsonElement {
        val batch = element as? JsonObject ?: return element
        val restored = batch.toMutableMap()
        val redactedUids = mutableSetOf<String>()
        for (key in listOf("delegationPrimary", "delegationReviewer")) {
            batch[key]?.let { restored[key] = restoreRedactedProfile(it, diagnosticExport, redactedUids) }
        }
        val items = batch["items"] as? JsonArray
        if (items != null) {
            restored["items"] = JsonArray(
                items.map { item ->
                    val entry = item as? JsonObject
                    val profile = entry?.get("profile")
                    if (entry != null && profile != null) JsonObject(entry + ("profile" to restoreRedactedProfile(profile, diagnosticExport, redactedUids))) else item
                }
            )
        }
        val existing = batch["redactedEndpointProfileUids"]
        if (redactedUids.isNotEmpty() && (existing == null || existing is JsonArray)) {
            restored["redactedEndpointProfileUids"] = JsonArray(existing.orEmpty() + redactedUids.map(::JsonPrimitive))
        }
        return JsonObject(restored)
    }

    private fun restoreRedactedProfile(element: JsonElement, diagnosticExport: Boolean, redactedUids: MutableSet<String>): JsonElement {
        val profile = element as? JsonObject ?: return element
        // A nullable batch URL is also a legitimate default in complete backups.
        // Only diagnostic exports make its absence evidence of redaction.
        val batchEndpointRedacted = diagnosticExport && (profile["batchMode"] as? JsonPrimitive)?.booleanOrNull == true && profile["batchApiUrl"] == JsonNull
        if (profile["apiUrl"] == JsonNull || batchEndpointRedacted) {
            (profile["uid"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }?.let(redactedUids::add)
        }
        return if (profile["apiUrl"] == JsonNull) JsonObject(profile - "apiUrl") else profile
    }

    suspend fun saveRuntimeTrial(trial: RuntimeTrial) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            val next = (listOf(trial) + mutableRuntimeTrials.value.filterNot { it.id == trial.id }).sortedWith(compareByDescending<RuntimeTrial> { it.timestamp }.thenBy { it.id }).take(MAX_BACKUP_RUNS)
            val retainedIds = next.map { it.id }.toSet()
            val results = mutableQualifications.value.filter { previous ->
                // A failed, interrupted or newly unverified NPU comparison supersedes an older pass.
                val lostNativeProof = trial.key.backend == "npu" &&
                    trial.key == previous.key &&
                    previous.status == QualificationStatus.QUALIFIED &&
                    (!trial.finished || !trial.completed || trial.npuDriverDigest == null || trial.npuDriverDigest != previous.npuDriverDigest)
                !lostNativeProof && retainedIds.containsAll(previous.sourceRunIds) && trial.id !in previous.sourceRunIds
            }
            val invalidated = mutableQualifications.value.filterNot { it in results }.map { it.plan.id }
            dao.appendRuntimeTrial(RuntimeTrialRecord(trial.id, trial.timestamp, json.encodeToString(trial)), MAX_BACKUP_RUNS, invalidated)
            mutableRuntimeTrials.value = next
            mutableQualifications.value = results
        }
    }

    internal suspend fun qualifyRuntime(result: RuntimeQualificationResult, release: RuntimeReleaseEvidence) {
        val failures = RuntimeReleaseGates.failures(release, result.plan.mode)
        require(failures.isEmpty()) { failures.joinToString("; ") }
        require(result.completedRuns >= 500 && result.failedRuns <= result.completedRuns / 99) { "Insufficient controlled runtime evidence" }
        val driver = if (result.key.backend == "npu") {
            load()
            runtimeTrials.value.filter { it.id in result.sourceRunIds && it.completed }.map { it.npuDriverDigest }.distinct().singleOrNull()
        } else {
            null
        }
        saveQualification(result.copy(status = QualificationStatus.QUALIFIED, actualBackendConfirmed = true, qualityEquivalent = true, npuDriverDigest = driver))
    }

    internal suspend fun saveQualification(result: RuntimeQualificationResult) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            require(result.sourceRunIds.isNotEmpty()) { "Qualification needs source runs" }
            val source = mutableRuntimeTrials.value.filter { it.id in result.sourceRunIds }
            require(source.size == result.sourceRunIds.size && source.all { it.finished && !it.historical && it.key == result.key }) { "Qualification evidence is missing, historical or mismatched" }
            if (result.status == QualificationStatus.QUALIFIED) {
                require(result.hasBackendEvidence && result.qualityEquivalent) { "Native backend and quality evidence required" }
                if (result.key.backend == "npu") {
                    require(source.filter { it.completed }.all { it.npuDriverDigest == result.npuDriverDigest }) { "Native NPU generation or matching driver identity missing" }
                }
                require(source.size >= 500 && source.count { it.completed } == result.completedRuns && source.count { !it.completed } == result.failedRuns) { "Qualification counts must match the retained raw trials" }
                require(source.filter { it.completed }.all { it.nativeMetrics?.isValid == true && it.outputCharacters > 0 && it.plan == result.plan }) { "Completed qualification trials need real native counters and output" }
            }
            dao.insertQualifications(listOf(RuntimeQualificationRecord(result.plan.id, json.encodeToString(result))))
            mutableQualifications.value = listOf(result) + mutableQualifications.value.filterNot { it.plan.id == result.plan.id }
        }
    }

    suspend fun saveRuntimeDecision(record: RuntimePlanDecisionRecord) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = listOf(RuntimeDecisionRecord(record.id, record.timestamp, json.encodeToString(record))) + dao.runtimeDecisions().filterNot { it.id == record.id }
            dao.replaceDecisions(next.take(500))
        }
    }

    suspend fun clearRuntimeEvidence() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            dao.clearDecisions()
            dao.replaceRuntime(emptyList(), emptyList())
            mutableRuntimeTrials.value = emptyList()
            mutableQualifications.value = emptyList()
        }
    }

    private suspend fun persist(recovered: List<BenchmarkRun>) {
        database.withTransaction {
            dao.insertRuns(recovered.map { BenchmarkRunRecord(it.id, it.startedAt, json.encodeToString(it)) })
            // Recovery may precede the first readiness receipt. Revoke after writing
            // every recovered record so an older in-memory copy cannot restore proof.
            // Unchanged history is already canonical; replaying its invalidators would
            // repeatedly decode revoked audit ledgers that retain the binding digest.
            recovered.forEach { revokeRetainedSetupLocked(it) }
        }
        mutableHistory.value = dao.runs().map { json.decodeFromString<BenchmarkRun>(it.payload) }
        publishBestEffort(mutableHistory.value)
        scheduleMirror()
    }

    private fun scheduleMirror() {
        // Do not overwrite the damaged source when its independent recovery copy failed.
        if (mirrorRecoveryBlocked) return
        mirrorJob?.cancel()
        if (!benchmarkMirrorMayRun(mutableBatches.value)) return
        mirrorJob = scope.launch {
            delay(750)
            mutex.withLock {
                if (!benchmarkMirrorMayRun(mutableBatches.value)) return@withLock
                val mirrorStarted = System.nanoTime()
                writingMirror = true
                try {
                    if (!preferences.edit().putString("history", json.encodeToString(mutableHistory.value)).putLong("snapshot_generation", mutableSnapshot.value?.generation ?: 0).commit()) {
                        loadWarning = "Results are saved. The optional backup mirror could not be updated."
                    }
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    loadWarning = "Results are saved. The optional backup mirror could not be updated."
                } finally {
                    writingMirror = false
                    mutableHistory.value.maxByOrNull { it.startedAt }?.let {
                        observeBookkeeping(it.id, "backup_mirror", mirrorStarted)
                        flushBookkeepingLocked(it.id)
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_BACKUP_RUNS = 10_000
    }
}
