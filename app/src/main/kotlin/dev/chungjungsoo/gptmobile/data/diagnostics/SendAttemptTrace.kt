package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Submission receipt only; durable run IDs own subsequent execution and completion. */
internal class SendAttemptTrace(
    val requestId: String = UUID.randomUUID().toString(),
    private val record: (String) -> Unit = { AppLogRecorder.record("Send", it) },
    private val onOutcome: (String) -> Unit = {},
    private val onAccepted: (List<String>, Int, Int) -> Unit = { _, _, _ -> },
    val voiceResponsePolicy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy? = null,
    private val stopRequested: AtomicBoolean = AtomicBoolean(),
    val voicePortuguesePlayback: dev.chungjungsoo.gptmobile.data.voice.VoicePortuguesePlayback? = null
) {
    enum class Stage { ROUTING, MODEL_CHECK, MODEL_LOAD, CONVERSATION_CHECK, READY_TO_SUBMIT }

    private val closed = AtomicBoolean()
    private val tappedAt = System.nanoTime()

    fun stage(stage: Stage) {
        if (closed.get() || stopped) return
        val elapsedMillis = (System.nanoTime() - tappedAt) / 1_000_000L
        record("SEND_PREFLIGHT · requestId=$requestId · stage=$stage · elapsedMs=$elapsedMillis")
    }

    init {
        record("SEND_TAPPED · requestId=$requestId")
    }

    fun finish(reason: String) {
        if (closed.compareAndSet(false, true)) {
            record("SEND_SUBMISSION_OUTCOME · requestId=$requestId · reason=$reason")
            onOutcome(reason)
        }
    }

    val stopped: Boolean get() = stopRequested.get()

    fun stop() = stopRequested.set(true)

    fun queuedContinuation() = SendAttemptTrace(requestId, record, onOutcome, onAccepted, voiceResponsePolicy, stopRequested, voicePortuguesePlayback)

    fun accepted(runIds: List<String>, chatId: Int, messageId: Int) {
        if (!closed.compareAndSet(false, true)) return
        onAccepted(runIds, chatId, messageId)
        runIds.forEach { runId -> record("SEND_DURABLY_ACCEPTED · requestId=$requestId · runId=$runId · chatId=$chatId · messageId=$messageId · dispatched=false") }
        record("SEND_SUBMISSION_OUTCOME · requestId=$requestId · reason=DURABLY_ACCEPTED")
    }
}
