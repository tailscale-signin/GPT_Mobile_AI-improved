package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.PocketPortugalSpeech
import java.io.File
import java.util.concurrent.CancellationException

internal class PocketPortugalEngine(directory: File, reference: FloatArray, threads: Int, private val release: () -> Unit) : VoicePhraseEngine {
    private val speaker = PocketPortugalSpeech(directory.absolutePath, reference, threads)

    @Volatile private var cancelled = false
    private var closed = false
    override val supportsStreaming = true
    override val synthesisLanguageTag = "pt-PT"
    override fun selectVoice(voiceId: String) = require(voiceId == PocketPortugal.VOICE)
    override fun resetCancellation() {
        cancelled = false
    }
    override fun cancel() {
        cancelled = true
    }

    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
        val tempo = VoiceTempoProcessor(speed)
        fun forward(chunk: VoicePcmChunk) {
            if (cancelled || !emit(chunk)) throw CancellationException("Portuguese speech stopped")
        }
        if (cancelled) throw CancellationException("Portuguese speech stopped")
        this.speaker.stream(text) { samples ->
            if (!cancelled) tempo.accept(VoicePcmChunk(samples), ::forward)
            !cancelled
        }
        if (cancelled) throw CancellationException("Portuguese speech stopped")
        tempo.finish(::forward)
    }

    override fun close() {
        if (!closed) {
            speaker.close()
            closed = true
            release()
        }
    }
}
