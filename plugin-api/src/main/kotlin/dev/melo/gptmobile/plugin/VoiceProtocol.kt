package dev.melo.gptmobile.plugin

/** Voice wire v1. A session owns exactly one native model and at most one active stream. */
object VoiceProtocol {
    const val DESCRIPTOR = "dev.melo.gptmobile.plugin.voice.Session"
    const val OPEN_SPEECH = 1
    const val OPEN_LISTENING = 2
    const val OPEN_FRONTEND = 3
    const val SYNTHESIZE = 4
    const val ENCODE = 5
    const val CANCEL = 6
    const val RESET = 7
    const val KEYTERMS = 8
    const val CREATE_STREAM = 9
    const val START_STREAM = 10
    const val ADD_AUDIO = 11
    const val TRANSCRIBE = 12
    const val STOP_STREAM = 13
    const val FREE_STREAM = 14
    const val CLOSE = 15

    const val MAX_MODEL_BYTES = 512L * 1024 * 1024
    const val MAX_SAMPLES = 24_000 * 60
    const val MAX_PACKET = 16_000
    const val MAX_TRANSCRIPT_BYTES = 256 * 1024
    const val MAX_LINES = 1_024
    const val MAX_WORDS = 8_192
    const val MAX_TERMS = 16_384

    // Paths are never sent by the host. File descriptor order is part of v1.
    val frontendFiles = listOf("tokens.txt", "lexicon.txt")
    val speechFiles = listOf("model.onnx", "voices.bin") + frontendFiles
    private val listening = listOf(
        "adapter.ort",
        "cross_kv.ort",
        "decoder_kv.ort",
        "encoder.ort",
        "frontend.model.ort",
        "frontend.weights.ort",
        "streaming_config.json",
        "tokenizer.bin"
    )
    fun listeningFiles(wordTimings: Boolean) =
        if (wordTimings) listening + "decoder_kv_with_attention.ort" else listening

    fun validatePhrase(text: String) {
        require(text.isNotBlank() && '\u0000' !in text && text.toByteArray().size <= 128)
    }

    fun validateSynthesis(text: String, speaker: Int, speed: Float) {
        validatePhrase(text)
        require(speaker in 0..53 && speed in .5f..2f)
    }

    fun validateCapture(samples: FloatArray) {
        require(samples.size in 1..MAX_PACKET && samples.all(Float::isFinite))
    }

    fun validateSize(bytes: Long, remaining: Long): Long {
        require(remaining in 1..MAX_MODEL_BYTES && bytes in 1..remaining)
        return remaining - bytes
    }
}
