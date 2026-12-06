package dev.chungjungsoo.gptmobile.data.benchmark

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.audit.AppAuditCatalog
import dev.chungjungsoo.gptmobile.data.audit.AppAuditOptions
import dev.chungjungsoo.gptmobile.data.audit.interrupted
import dev.chungjungsoo.gptmobile.presentation.service.BenchmarkForegroundService
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Owns a benchmark independently of the screen that started it. */
@Singleton
class BenchmarkExecutionCoordinator @Inject constructor(
    @param:ApplicationContext context: Context,
    private val benchmarkStore: BenchmarkStore,
    private val batchRunner: BenchmarkBatchRunner? = null,
    private val auditCatalog: AppAuditCatalog? = null
) {
    private val appContext = context.applicationContext

    // Completion publishes the durable disposition. A root launch still needs a handler:
    // SupervisorJob alone otherwise forwards a storage exception to Android's crash handler.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, failure ->
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Benchmark", dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(failure.message ?: "Benchmark worker failed."), "E")
        }
    )
    private val preferences by lazy { appContext.getSharedPreferences("benchmark_execution_v1", Context.MODE_PRIVATE) }

    internal val progressMutable = kotlinx.coroutines.flow.MutableStateFlow<BenchmarkProgress?>(null)
    internal val errorMutable = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    private val sessionMutable = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val sessionId = sessionMutable.asStateFlow()

    @Volatile
    private var active: Job? = null

    // Control writes remain independent of worker cancellation, but their original
    // execution retains ownership until every admitted receipt has settled.
    private val pendingControls = mutableMapOf<Job, MutableList<Job>>()

    @Volatile
    var stopReason: String? = null
        private set

    private var recovery: Job? = null

    @Volatile private var recoveryFailure: Throwable? = null
    private var foregroundReady: CompletableDeferred<Unit>? = null

    @Volatile private var foregroundExecutionId: String? = null

    init {
        recovery = scope.launch(Dispatchers.IO) {
            try {
                if (preferences.getBoolean(KEY_RUNNING, false)) {
                    check(preferences.edit().putBoolean(KEY_RUNNING, false).putString("status", "INTERRUPTED").commit()) {
                        "Could not retain the interrupted benchmark disposition."
                    }
                    errorMutable.value = "The previous benchmark was interrupted when Android stopped the app. Its completed runs remain saved."
                }
                benchmarkStore.markInterruptedRuns()
                benchmarkStore.recoverBatches()
            } catch (failure: Exception) {
                if (failure !is kotlinx.coroutines.CancellationException) {
                    recoveryFailure = failure
                    publishFailure(failure)
                }
                throw failure
            }
        }
    }

    // Job completion can be observed before its completion handler finishes.
    // Keep ownership until status persistence and foreground-service cleanup finish.
    val isRunning: Boolean get() = active != null

    @Synchronized
    fun launch(session: String = java.util.UUID.randomUUID().toString(), prepare: suspend () -> Unit = {}, block: suspend () -> Unit): Job? {
        if (isRunning) return null
        stopReason = null
        val id = session
        sessionMutable.value = id
        // A resumed batch keeps its durable id, but Android deliveries must belong
        // to this execution rather than an earlier run of that same batch.
        val executionId = java.util.UUID.randomUUID().toString()
        foregroundExecutionId = executionId
        val ready = CompletableDeferred<Unit>()
        foregroundReady = ready
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // Starting the service is asynchronous. Fast failures/cancellation must
                // not stop it before Android receives the foreground notification.
                awaitRecovery()
                prepareAndAwaitForeground(id, ready, prepare)
                withContext(Dispatchers.IO) {
                    check(preferences.edit().putBoolean(KEY_RUNNING, true).putString("session_id", id).putString("status", "RUNNING").commit()) {
                        "Could not save benchmark execution ownership."
                    }
                }
                block()
            } catch (failure: BenchmarkStorageFailure) {
                currentCoroutineContext().ensureActive()
                pauseAfterStorageFailure(id, failure)
                throw failure
            }
        }
        // Reserve ownership before Android can deliver a service cancellation.
        active = job
        job.invokeOnCompletion { failure ->
            scope.launch(Dispatchers.IO) {
                val controls = synchronized(this@BenchmarkExecutionCoordinator) {
                    pendingControls.remove(job)?.toList().orEmpty()
                }
                controls.forEach { it.join() }
                synchronized(this@BenchmarkExecutionCoordinator) {
                    if (active === job) {
                        val durable = benchmarkStore.batches.value.firstOrNull { it.id == id }?.state
                        val outcome = when {
                            durable == BenchmarkBatchState.STORAGE_PAUSED -> durable.name
                            durable == BenchmarkBatchState.STOPPED || durable == BenchmarkBatchState.INTERRUPTED -> durable.name
                            stopReason != null -> "STOPPED"
                            failure is kotlinx.coroutines.CancellationException -> "INTERRUPTED"
                            failure is BenchmarkStorageFailure -> "STORAGE_PAUSED"
                            failure != null -> "FAILED"
                            else -> durable?.name ?: "FINISHED"
                        }
                        preferences.edit().putBoolean(KEY_RUNNING, false).putString("status", outcome).apply()
                        if (failure != null && failure !is kotlinx.coroutines.CancellationException) publishFailure(failure)
                        if (ready.isCompleted) appContext.stopService(Intent(appContext, BenchmarkForegroundService::class.java))
                        foregroundReady = null
                        foregroundExecutionId = null
                        active = null
                        progressMutable.value = null
                        // Publish idle last so observers can read the final outcome.
                        sessionMutable.value = null
                    }
                }
            }
        }
        try {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, BenchmarkForegroundService::class.java)
                    .putExtra(BenchmarkForegroundService.EXTRA_SESSION_ID, id)
                    .putExtra(BenchmarkForegroundService.EXTRA_EXECUTION_ID, executionId)
            )
        } catch (error: Exception) {
            // No service accepted this reservation and the lazy body has not run.
            // Clear the owned reservation synchronously; its later completion cannot clear a successor.
            if (active === job) {
                active = null
                foregroundReady = null
                foregroundExecutionId = null
                progressMutable.value = null
            }
            job.cancel()
            sessionMutable.value = null
            errorMutable.value = "Android could not start background benchmark tracking: ${dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(error.message ?: "service unavailable").take(300)}"
            return null
        }
        errorMutable.value = null
        job.start()
        return job
    }

    private suspend fun awaitRecovery() {
        // Recovery owns saved-state reconciliation independently of this launch.
        // Bound the wait without cancelling it or starting a competing writer.
        val recovered = withTimeoutOrNull(10_000) {
            recovery?.join()
            true
        } == true
        check(recovered) { "Benchmark startup could not recover saved results within 10 seconds. Wait for recovery to finish, then retry." }
        recoveryFailure?.let { throw it }
    }

    private suspend fun prepareAndAwaitForeground(id: String, ready: CompletableDeferred<Unit>, prepare: suspend () -> Unit) {
        var event = "PREPARATION_TIMEOUT"
        try {
            withTimeout(10_000) { prepare() }
            event = "FOREGROUND_READINESS_TIMEOUT"
            withTimeout(10_000) { ready.await() }
        } catch (failure: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            val interrupted = withContext(NonCancellable) {
                benchmarkCheckpointWithinDeadline(5_000) { benchmarkStore.interruptBeforeExecution(id, event) }
            }
            if (stopReason == null) {
                val cause = if (event == "PREPARATION_TIMEOUT") "Benchmark preparation exceeded its time limit." else "Android did not acknowledge background benchmark tracking."
                val retained = interrupted ?: benchmarkStore.batches.value.firstOrNull { it.id == id }
                errorMutable.value = if (retained?.canResume == true) "$cause Recorded results are retained; remaining work can be resumed." else cause
            }
            throw failure
        }
    }

    private fun publishFailure(failure: Throwable) {
        errorMutable.value = if (failure is BenchmarkStorageFailure) "Benchmark storage is unavailable. The queue is paused; saved results and pending profiles are retained." else dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(failure.message ?: "Benchmark execution failed.").take(500)
    }

    private suspend fun pauseAfterStorageFailure(id: String, failure: BenchmarkStorageFailure) = withContext(NonCancellable) {
        try {
            withTimeoutOrNull(5_000) {
                val batch = benchmarkStore.batch(id) ?: return@withTimeoutOrNull
                if (batch.state == BenchmarkBatchState.STORAGE_PAUSED) return@withTimeoutOrNull
                val now = System.currentTimeMillis()
                val reason = BenchmarkFailure("STORAGE_CHECKPOINT_FAILED", "checkpoint", "Canonical storage is unavailable; the queue is paused.", owner = "storage", scope = "batch")
                val activeItem = batch.items.firstOrNull { it.state == BenchmarkQueueState.RUNNING }
                val run = benchmarkStore.history.value.firstOrNull { it.id == activeItem?.runId }?.copy(finished = true, state = "INTERRUPTED", endedAt = now, stoppedReason = reason.message)
                benchmarkStore.checkpoint(batch.copy(state = BenchmarkBatchState.STORAGE_PAUSED, activeOrdinal = null, endedAt = now, storageWarning = reason.message, audit = batch.audit?.interrupted(now, "STORAGE_CHECKPOINT_FAILED"), items = batch.items.map { if (it.state == BenchmarkQueueState.RUNNING) it.copy(state = BenchmarkQueueState.INTERRUPTED, endedAt = now, failure = reason) else it }), run, event = "STORAGE_PAUSED")
            }
        } catch (checkpointFailure: Exception) {
            // Preserve the original error; recovery will reconcile the last committed cursor.
            failure.addSuppressed(checkpointFailure)
        }
    }

    /** Includes a retiring owner so its final service delivery can stop itself. */
    @Synchronized
    internal fun ownsServiceExecution(id: String?, executionId: String?): Boolean =
        id != null && executionId != null && id == sessionMutable.value && executionId == foregroundExecutionId && active != null

    /** Service callbacks always pass the captured execution id, including null. */
    @Synchronized
    fun serviceReady(id: String?, executionId: String? = foregroundExecutionId): Boolean {
        if (!ownsServiceExecution(id, executionId) || active?.isCancelled != false) return false
        return foregroundReady?.let {
            it.complete(Unit)
            true
        } ?: false
    }

    internal fun startBatch(batch: BenchmarkBatch): Job? = launch(batch.id, prepare = { benchmarkStore.checkpoint(batch, event = "MANIFEST_SAVED") }) {
        checkNotNull(batchRunner).run(batch.id) { progressMutable.value = it }
    }

    /** App checks never require or manufacture a model profile. */
    fun startAudit(options: AppAuditOptions = AppAuditOptions()): Boolean {
        val catalog = auditCatalog ?: return false
        val id = java.util.UUID.randomUUID().toString()
        return launch(
            session = id,
            prepare = {
                val audit = catalog.create(options, id = id)
                benchmarkStore.checkpoint(BenchmarkBatch(id, BenchmarkMode.APP_AUDIT, audit.startedAtEpochMs, emptyList(), audit = audit), event = "MANIFEST_SAVED")
            }
        ) {
            checkNotNull(batchRunner).run(id) { progressMutable.value = it }
        } != null
    }

    internal fun resumeBatch(id: String): Job? {
        val saved = benchmarkStore.batches.value.firstOrNull { it.id == id && it.canResume } ?: return null
        return launch(id) {
            benchmarkStore.checkpoint(saved.copy(state = BenchmarkBatchState.QUEUED, stopOrigin = null, endedAt = null, storageWarning = null), event = "RESUMED")
            checkNotNull(batchRunner).run(id) { progressMutable.value = it }
        }
    }

    @Synchronized
    fun skipProfile(id: String? = sessionMutable.value) {
        if (id == null || id != sessionMutable.value) return
        val owner = active?.takeUnless { it.isCompleted } ?: return
        launchControl(owner) {
            try {
                check(
                    withTimeoutOrNull(5_000) {
                        batchRunner?.requestStop(id, BenchmarkStopOrigin.USER_SKIP)
                        true
                    } == true
                ) { "Skip persistence exceeded its time limit." }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                synchronized(this@BenchmarkExecutionCoordinator) {
                    if (sessionMutable.value == id && active === owner) {
                        errorMutable.value = "Could not save Skip. The queue has been paused."
                        owner.cancel()
                    }
                }
            }
        }
    }

    @Synchronized
    fun serviceUnavailable(reason: String, id: String? = sessionMutable.value, executionId: String? = foregroundExecutionId) {
        if (!ownsServiceExecution(id, executionId) || active?.isCompleted != false) return
        errorMutable.value = reason
        cancel(reason, id, BenchmarkStopOrigin.SERVICE_INTERRUPTION)
    }

    @Synchronized
    internal fun skipFromService(id: String?, executionId: String?) {
        if (ownsServiceExecution(id, executionId)) skipProfile(id)
    }

    @Synchronized
    internal fun cancelFromService(id: String?, executionId: String?, reason: String = "Stopped by user.", origin: BenchmarkStopOrigin = BenchmarkStopOrigin.USER_STOP) {
        if (ownsServiceExecution(id, executionId)) cancel(reason, id, origin)
    }

    @Synchronized
    fun cancel(reason: String = "Stopped by user.", id: String? = sessionMutable.value, origin: BenchmarkStopOrigin = BenchmarkStopOrigin.USER_STOP) {
        if (id == null || id != sessionMutable.value) return
        val owner = active?.takeUnless { it.isCompleted } ?: return
        stopReason = reason
        launchControl(owner) {
            try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) {
                    if (batchRunner?.requestStop(id, origin) != true) {
                        benchmarkStore.batch(id)?.let { batch ->
                            benchmarkStore.checkpoint(batch.copy(state = if (origin == BenchmarkStopOrigin.USER_STOP) BenchmarkBatchState.STOPPED else BenchmarkBatchState.INTERRUPTED, stopOrigin = origin, endedAt = System.currentTimeMillis()), event = origin.name)
                        }
                    }
                }
            } finally {
                synchronized(this@BenchmarkExecutionCoordinator) {
                    if (sessionMutable.value == id && active === owner) owner.cancel()
                }
            }
        }
    }

    /** Called only while the coordinator monitor still owns control admission. */
    private fun launchControl(owner: Job, block: suspend () -> Unit) {
        val control = scope.launch(start = CoroutineStart.LAZY) { block() }
        pendingControls.getOrPut(owner) { mutableListOf() }.add(control)
        control.invokeOnCompletion {
            synchronized(this@BenchmarkExecutionCoordinator) {
                pendingControls[owner]?.let { pending ->
                    pending.remove(control)
                    if (pending.isEmpty()) pendingControls.remove(owner)
                }
            }
        }
        control.start()
    }

    companion object {
        private const val KEY_RUNNING = "running"
    }
}
