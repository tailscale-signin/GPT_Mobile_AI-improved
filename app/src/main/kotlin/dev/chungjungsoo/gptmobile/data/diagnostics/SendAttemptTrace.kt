package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Submission receipt only; durable run IDs own subsequent execution and completion. */
internal class SendAttemptTrace(
    val requestId: String = UUID.randomUUID().toString(),
    private val record: ((String) -> Unit)? = null,
    private val onOutcome: (String) -> Unit = {},
    private val onAccepted: (List<String>, Int, Int) -> Unit = { _, _, _ -> },
    val voiceResponsePolicy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy? = null,
    private val stopRequested: AtomicBoolean = AtomicBoolean(),
    val voicePortuguesePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback? = null,
    private val nowNanos: () -> Long = System::nanoTime,
    originalTap: Long? = null,
    private val captureEpoch: Long? = if (record == null) AppLogRecorder.diagnosticCaptureEpoch() else null,
    private val debugOrigin: ReportDiagnosticSnapshotCache.Origin? = if (captureEpoch != null && !AppLogRecorder.operationCaptureCurrent(captureEpoch)) {
        ReportDiagnosticSnapshots.captureOrigin()
    } else {
        null
    }
) {
    enum class Stage { ROUTING, MODEL_CHECK, MODEL_LOAD, CONVERSATION_CHECK, READY_TO_SUBMIT }

    private val closed = AtomicBoolean()
    private val tappedAt = originalTap ?: nowNanos()

    private fun elapsedMs(): Long = (nowNanos() - tappedAt).coerceAtLeast(0L) / 1_000_000L

    private fun event(name: String, vararg details: Pair<String, Any>) {
        if (record != null) {
            record(
                buildString {
                    append(name)
                    append(" · requestId=$requestId")
                    details.forEach { (key, value) -> append(" · $key=$value") }
                }
            )
        } else if (captureEpoch != null) {
            // Debug-only observations have their own lifetime even when file tracking remains off.
            if (!AppLogRecorder.operationCaptureCurrent(captureEpoch) && debugOrigin?.let(ReportDiagnosticSnapshots::isCurrent) != true) return
            AppLogRecorder.recordCapturedEvent(captureEpoch, "Send", name, mapOf("requestId" to requestId, *details))
        }
    }

    fun stage(stage: Stage) {
        if (closed.get() || stopped) return
        event("SEND_PREFLIGHT", "stage" to stage, "elapsedMs" to elapsedMs())
    }

    init {
        if (originalTap == null) event("SEND_TAPPED") else event("SEND_QUEUE_RESUMED", "elapsedMs" to elapsedMs())
    }

    fun finish(reason: String) {
        if (closed.compareAndSet(false, true)) {
            event("SEND_SUBMISSION_OUTCOME", "elapsedMs" to elapsedMs(), "reason" to reason)
            onOutcome(reason)
        }
    }

    val stopped: Boolean get() = stopRequested.get()

    fun stop() = stopRequested.set(true)

    // Resume admission with a fresh terminal guard, but keep the original tap, privacy and tracking boundary.
    fun queuedContinuation() = SendAttemptTrace(
        requestId = requestId,
        record = record,
        onOutcome = onOutcome,
        onAccepted = onAccepted,
        voiceResponsePolicy = voiceResponsePolicy,
        stopRequested = stopRequested,
        voicePortuguesePlayback = voicePortuguesePlayback,
        nowNanos = nowNanos,
        originalTap = tappedAt,
        captureEpoch = captureEpoch,
        debugOrigin = debugOrigin
    )

    fun accepted(runIds: List<String>, chatId: Int, messageId: Int) {
        if (!closed.compareAndSet(false, true)) return
        val elapsed = elapsedMs()
        onAccepted(runIds, chatId, messageId)
        runIds.forEach { runId ->
            event("SEND_DURABLY_ACCEPTED", "runId" to runId, "chatId" to chatId, "messageId" to messageId, "elapsedMs" to elapsed, "dispatched" to false)
        }
        event("SEND_SUBMISSION_OUTCOME", "elapsedMs" to elapsed, "reason" to "DURABLY_ACCEPTED")
    }
}
