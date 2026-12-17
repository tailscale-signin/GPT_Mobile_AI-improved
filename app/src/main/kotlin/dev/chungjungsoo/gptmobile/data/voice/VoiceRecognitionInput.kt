package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Recognition has a separate lifecycle from reply playback and the selected chat model. */
internal interface VoiceRecognitionInput {
    var languageTag: String
    fun listen(listener: VoiceAudio.Listener)
    fun listenWithFeedback(listener: VoiceAudio.Listener, feedback: (() -> Boolean)?) = listen(listener.withCaptureFeedback(feedback))
    fun bindDiagnostics(probe: VoiceDiagnosticTrace.Probe?) = Unit
    fun finishListening() = Unit
    fun configureVocabulary(words: List<String>) = Unit
    fun stop()

    /** Asynchronous recorders must confirm microphone release, or finish false after a bounded wait. */
    fun stopCapture(released: (Boolean) -> Unit) {
        stop()
        released(true)
    }

    /** Share the caller's remaining handoff budget with any earlier interruption recorder. */
    fun stopCapture(timeoutMs: Long, released: (Boolean) -> Unit) = stopCapture(released)
    fun close()
}

/** Observe existing cleanup only; a deadline never returns or steals microphone ownership. */
internal object VoiceCaptureHandoff {
    const val TIMEOUT_MILLIS = 8000L

    fun awaitRelease(
        timeoutMs: Long,
        state: () -> Boolean?,
        schedule: (Long, () -> Unit) -> Unit,
        released: (Boolean) -> Unit,
        nowNanos: () -> Long = System::nanoTime
    ) {
        val budget = timeoutMs.coerceIn(0, TIMEOUT_MILLIS)
        val started = nowNanos()
        val completed = AtomicBoolean()
        fun check(scheduledRemaining: Long, initial: Boolean = false) {
            if (completed.get()) return
            val observed = state()
            val elapsedNanos = (nowNanos() - started).coerceAtLeast(0)
            val remaining = minOf(scheduledRemaining, (budget - TimeUnit.NANOSECONDS.toMillis(elapsedNanos)).coerceAtLeast(0))
            if (observed != null || remaining == 0L) {
                // An already released input needs no wait, including with zero
                // budget. A later observation cannot backdate release across expiry.
                val confirmed = observed == true && (initial || elapsedNanos <= TimeUnit.MILLISECONDS.toNanos(budget))
                if (completed.compareAndSet(false, true)) released(confirmed)
            } else {
                val delay = minOf(100, remaining)
                schedule(delay) { check(remaining - delay) }
            }
        }
        check(budget, initial = true)
    }
}

/** Shared capture controls for every local decoder; Android keeps its service-owned policy. */
internal interface LocalVoiceRecognitionInput : VoiceRecognitionInput {
    var listeningStyle: VoiceListeningStyle
    var captureBatchMs: Int
    var translationSensitivity: Boolean
        get() = false
        set(value) {
            // Platform-owned recognizers do not expose PCM processing.
        }
    var automaticLanguages: List<String>
        get() = emptyList()
        set(value) {
            require(value.isEmpty()) { "This recognizer cannot automatically recognize both translation languages." }
        }
    fun releaseWarmModel(completed: (() -> Unit)? = null)
    fun prewarm() = Unit
}
