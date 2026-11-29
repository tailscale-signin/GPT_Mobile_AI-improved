package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.TinyVocaPortuguese

internal data class PortugueseSpeechAudio(
    val samples: FloatArray,
    val durations: LongArray,
    val appliedGain: Float = 1f,
    val inferenceMicros: Long = 0
)

/** The production implementation always invokes the actual pinned ONNX graph through JNI. */
internal interface PortugueseSpeechSession : AutoCloseable {
    fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio
    fun cancel()
    fun resetCancellation()
}

internal class NativePortugueseSpeechSession(private val native: TinyVocaPortuguese) : PortugueseSpeechSession {
    override fun generate(tokens: LongArray, stress: LongArray, voice: Int): PortugueseSpeechAudio =
        native.generate(tokens, stress, voice).let { PortugueseSpeechAudio(it.samples, it.durations, it.appliedGain, it.inferenceMicros) }
    override fun cancel() = native.cancel()
    override fun resetCancellation() = native.resetCancellation()
    override fun close() = native.close()
}
