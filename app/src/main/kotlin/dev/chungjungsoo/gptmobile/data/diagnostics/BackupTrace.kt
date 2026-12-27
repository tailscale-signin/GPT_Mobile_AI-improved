package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.backup.BackupFailure
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException

internal enum class BackupAction(val label: String) {
    OPEN("Load backup settings"),
    HEADER("Read header"),
    PREVIEW("Preview"),
    EXPORT("Backup"),
    RESTORE("Restore"),
    RECOVERY("Startup recovery"),
    PROFILES("Load profiles")
}

internal enum class BackupSignal { STARTED, PHASE, PROGRESS, QUIET, SUCCEEDED, FAILED, CANCELLED, TIMED_OUT }

/** Closed fields only. Neither the archive nor the provider's result or exception reaches this type. */
internal data class BackupObservation(
    val sequence: Long,
    val action: BackupAction,
    val signal: BackupSignal,
    val phase: RestorePhase?,
    val elapsedMs: Long,
    val phaseMs: Long,
    val bytes: Long,
    val rows: Long,
    val checkpoints: Long,
    val failure: BackupFailure?
) {
    val stage: String get() = phase?.name ?: if (action == BackupAction.EXPORT) {
        if (bytes < 0) "PREPARING" else "WRITING"
    } else {
        action.name
    }

    fun fields(): Map<String, Any> = buildMap {
        put("operation_id", "backup-$sequence")
        put("operation", action.name)
        put("phase", stage)
        put("status", signal.name)
        put("elapsed_ms", elapsedMs)
        put("phase_ms", phaseMs)
        if (bytes >= 0) put("completed_bytes", bytes)
        if (rows > 0) put("rows_copied", rows)
        if (checkpoints > 0) put("database_checkpoints", checkpoints)
        if (failure != null) put("failure_kind", failure.name)
    }
}

/** Two independent permissions, both fixed at the beginning of the operation. */
internal class BackupTrace internal constructor(
    private val action: BackupAction,
    private val clock: () -> Long,
    private val publish: (BackupObservation) -> Unit
) {
    private val sequence = ids.incrementAndGet()
    private val started = clock()
    private var phaseStart = started
    private var lastEvent = started
    private var progress = RestoreProgress(RestorePhase.READING)
    private var phase: RestorePhase? = null
    private var bytes = -1L
    private var rows = 0L
    private var checkpoints = 0L
    private var finished = false

    init {
        emit(BackupSignal.STARTED, started)
    }

    @Synchronized fun progress(value: RestoreProgress) {
        if (finished || phase != null && value == progress) return
        val changed = phase != value.phase
        progress = value
        phase = value.phase
        if (changed || value.completedBytes > 0) bytes = value.completedBytes
        rows = maxOf(rows, value.rowsCopied)
        checkpoints = maxOf(checkpoints, value.databaseCheckpoint)
        sample(changed)
    }

    @Synchronized fun written(count: Long) {
        if (finished || count <= bytes) return
        val first = bytes < 0
        bytes = count
        sample(first)
    }

    private fun sample(changed: Boolean) {
        val now = clock()
        if (changed) phaseStart = now
        if (changed || now - lastEvent >= 15_000L) emit(if (changed) BackupSignal.PHASE else BackupSignal.PROGRESS, now)
    }

    /** A gap in progress is evidence of a wait, never proof of a failed transaction. */
    @Synchronized fun quiet() {
        if (!finished) emit(BackupSignal.QUIET, clock())
    }

    @Synchronized fun finish(signal: BackupSignal, failure: BackupFailure? = null) {
        if (finished) return
        finished = true
        emit(signal, clock(), failure)
    }

    private fun emit(signal: BackupSignal, now: Long, failure: BackupFailure? = null) {
        lastEvent = now
        try {
            publish(BackupObservation(sequence, action, signal, phase, now - started, now - phaseStart, bytes, rows, checkpoints, failure))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A diagnostic sink failure must not change backup, commit or rollback.
        }
    }

    companion object {
        private val ids = AtomicLong()

        fun begin(action: BackupAction): BackupTrace? {
            if (!LocalDiagnosticsPolicy.enabled && !AppLogRecorder.enabled.value) return null
            if (ConversationPrivacyContext.capture()?.enabled == true || IssueReportIncidents.privateSession.value) return null
            val epoch = AppLogRecorder.operationCaptureEpoch()
            val session = DebugSession.capture()
            if (epoch == null && session == null) return null
            return BackupTrace(action, { System.nanoTime() / 1_000_000L }) { observation ->
                if (ConversationPrivacyContext.capture()?.enabled != true && !IssueReportIncidents.privateSession.value) {
                    if (session != null) DebugSession.add(session, observation)
                    if (epoch != null && AppLogRecorder.operationCaptureCurrent(epoch)) {
                        val level = when (observation.signal) {
                            BackupSignal.FAILED, BackupSignal.TIMED_OUT -> "E"
                            BackupSignal.QUIET -> "W"
                            else -> "I"
                        }
                        AppLogRecorder.recordCapturedEvent(epoch, "BackupRestore", "BACKUP_" + observation.signal.name, observation.fields(), level)
                    }
                }
            }
        }
    }
}

/** Startup and onboarding run outside the settings screen and can outlive its host. */
internal suspend inline fun <T> traceBackupStep(action: BackupAction, block: (BackupTrace?) -> T): T {
    val trace = BackupTrace.begin(action)
    try {
        return block(trace).also { trace?.finish(BackupSignal.SUCCEEDED) }
    } catch (cancelled: CancellationException) {
        trace?.finish(BackupSignal.CANCELLED)
        throw cancelled
    } catch (error: Exception) {
        trace?.finish(BackupSignal.FAILED, dev.chungjungsoo.gptmobile.data.backup.backupFailureKind(error))
        throw error
    }
}
