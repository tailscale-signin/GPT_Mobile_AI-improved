package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Reference-conditioned Sopro host boundary. The runtime owns the selected, authorized
 * reference, exact tokenizer limits, segmentation and vocoder state. Calls and callbacks
 * are synchronous on the synthesis owner. It must check cancellation between graph calls.
 * An individual LiteRT invocation is not assumed interruptible.
 */
internal interface SoproCandidateSession : AutoCloseable {
    fun synthesize(text: String, language: String, checkActive: () -> Unit, emit: (FloatArray) -> Unit)
}

/**
 * Experimental app playback adapter, not a registered backend or a hardware qualification.
 * Buffer one bounded phrase at native 1x so corrupt or incomplete candidate audio never
 * reaches playback. Keep the same PCM queue and tempo transform as the shipped engines.
 * This is phrase-buffered delivery, not a claim of native low-latency streaming.
 */
internal class SoproCandidatePhraseEngine(
    private val session: SoproCandidateSession,
    private val modelLease: AutoCloseable,
    private val onCleanupFailure: (Any) -> Unit,
    private val externalCheckActive: () -> Unit = {}
) : VoicePhraseEngine {
    private val operationLock = Any()
    private val cancelled = AtomicBoolean()
    private val closing = AtomicBoolean()
    private var closed = false
    private var retirementFailed = false

    @Volatile private var owner: Thread? = null

    override val supportsStreaming = true
    override val synthesisLanguageTag = "pt-PT"
    override val executionProvider = "sopro-litert-cpu-candidate"

    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) = synchronized(operationLock) {
        check(!closed && !closing.get() && !retirementFailed && owner == null) { "SOPRO_UNAVAILABLE" }
        require(text.isNotBlank()) { "SOPRO_INPUT_EMPTY" }
        require(text.toByteArray(Charsets.UTF_8).size <= 16_384) { "SOPRO_INPUT_LIMIT" }
        val textBytes = VoiceStreamFrames.utf8Boundaries(text).lastIndex
        require(speed.isFinite() && speed in .5f..2f) { "SOPRO_SPEED" }
        checkActive()
        owner = Thread.currentThread()
        try {
            val limit = minOf(VoiceStreamFrames.MAX_STREAM_FRAMES, VoiceTempoProcessor.inputFrameLimit(speed, VoiceStreamFrames.MAX_STREAM_FRAMES)).toInt()
            val buffer = FloatArray(limit)
            var frames = 0
            var chunks = 0
            var sum = 0.0
            var squares = 0.0
            var peak = 0f
            session.synthesize(text, "pt", ::checkActive) { samples ->
                check(Thread.currentThread() === owner) { "SOPRO_CALLBACK_OWNER" }
                checkActive()
                require(++chunks <= 2_048 && samples.isNotEmpty() && samples.size <= limit - frames) { "SOPRO_FRAME_LIMIT" }
                for (sample in samples) {
                    require(sample.isFinite() && abs(sample) < 1f) { "SOPRO_PCM_INVALID" }
                    peak = maxOf(peak, abs(sample))
                    sum += sample
                    squares += sample.toDouble() * sample
                }
                samples.copyInto(buffer, frames)
                frames += samples.size
            }
            checkActive()
            require(frames > 0) { "SOPRO_PCM_EMPTY" }
            val mean = sum / frames
            val acRms = sqrt((squares / frames - mean * mean).coerceAtLeast(0.0))
            require(acRms >= 1e-5) { "SOPRO_PCM_CONSTANT_OR_SILENT" }

            // A legal float immediately above -1 can round to the forbidden PCM16 rail.
            // Preserve the publisher DSP and strict raw/quantized validators; reserve one
            // code of headroom with a uniform phrase gain, never per-sample clipping.
            if (peak > PCM16_SAFE_PEAK) {
                val gain = PCM16_SAFE_PEAK / peak
                for (index in 0 until frames) {
                    if (index % 4_096 == 0) checkActive()
                    buffer[index] *= gain
                }
            }

            // The runtime has not established word boundaries. A synthesis segment times
            // the original complete phrase, never invented per-word durations.
            val cue = VoiceWordCue(0, textBytes, 0L, frames.toLong(), VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
            val tempo = VoiceTempoProcessor(speed, VoiceStreamFrames.MAX_STREAM_FRAMES, VoiceStreamFrames.MAX_CUES)
            fun forward(chunk: VoicePcmChunk) {
                checkActive()
                if (!emit(chunk)) {
                    cancel()
                    throw CancellationException("Sopro playback cancelled")
                }
                checkActive()
            }
            var offset = 0
            while (offset < frames) {
                checkActive()
                val end = minOf(offset + 4_800, frames)
                tempo.accept(VoicePcmChunk(buffer.copyOfRange(offset, end), wordCues = if (offset == 0) listOf(cue) else emptyList()), ::forward)
                offset = end
            }
            tempo.finish(::forward)
            checkActive()
        } finally {
            owner = null
        }
    }

    private fun checkActive() {
        if (cancelled.get() || closing.get() || Thread.currentThread().isInterrupted) throw CancellationException("Sopro speech cancelled")
        externalCheckActive()
    }

    private companion object {
        const val PCM16_SAFE_PEAK = 32_767f / 32_768f
    }

    override fun cancel() {
        cancelled.set(true)
    }

    override fun resetCancellation() = synchronized(operationLock) {
        check(!closed && !closing.get() && !retirementFailed && owner == null) { "SOPRO_UNAVAILABLE" }
        cancelled.set(false)
    }

    override fun close() {
        // A playback callback must not close a producer that still owns native buffers.
        check(Thread.currentThread() !== owner) { "SOPRO_CLOSE_FROM_OWNER" }
        closing.set(true)
        cancel()
        synchronized(operationLock) {
            if (closed) return
            check(!retirementFailed) { "SOPRO_RETIREMENT_UNCONFIRMED" }
            try {
                session.close()
                modelLease.close()
                closed = true
            } catch (error: Throwable) {
                retirementFailed = true
                onCleanupFailure(listOf(session, modelLease, error))
                throw error
            }
        }
    }
}
