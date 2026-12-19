package dev.chungjungsoo.gptmobile.data.voice

/** Durations are model frames, not independently measured acoustic boundaries. */
internal object PortugueseSpeechDurations {
    const val HOP = 256
    const val MAX_MODEL_FRAMES = 3_000L

    fun cues(plan: PortugueseSpeechFrontend.Encoded, durations: LongArray, samples: Int, frameOffset: Long = 0): List<VoiceWordCue> {
        require(plan.tokens.size == durations.size && plan.stress.size == durations.size && plan.tokenWords.size == durations.size) { "PORTUGUESE_DURATION_SHAPE" }
        require(frameOffset >= 0 && samples > 0) { "PORTUGUESE_AUDIO_RANGE" }
        var modelFrames = 0L
        val starts = LongArray(plan.words.size) { -1 }
        val ends = LongArray(plan.words.size) { -1 }
        durations.forEachIndexed { index, duration ->
            require(duration in 0..MAX_MODEL_FRAMES && modelFrames + duration <= MAX_MODEL_FRAMES) { "PORTUGUESE_DURATION_RANGE" }
            val word = plan.tokenWords[index]
            require(word == -1 || word in plan.words.indices) { "PORTUGUESE_WORD_MAPPING" }
            if (word >= 0 && duration > 0) {
                if (starts[word] < 0) starts[word] = modelFrames * HOP
                ends[word] = (modelFrames + duration) * HOP
            }
            modelFrames += duration
        }
        require(modelFrames * HOP == samples.toLong()) { "PORTUGUESE_DURATION_AUDIO_MISMATCH" }
        var previousByte = 0
        var previousFrame = frameOffset
        return plan.words.mapIndexed { index, word ->
            require(word.startByte >= previousByte && word.endByte > word.startByte) { "PORTUGUESE_WORD_ORDER" }
            require(starts[index] >= 0 && ends[index] > starts[index]) { "PORTUGUESE_WORD_DURATION_MISSING" }
            val start = frameOffset + starts[index]
            val end = frameOffset + ends[index]
            require(start >= previousFrame && end <= frameOffset + samples) { "PORTUGUESE_WORD_FRAME_ORDER" }
            previousByte = word.endByte
            previousFrame = end
            VoiceWordCue(word.startByte, word.endByte, start, end, VoiceWordCueProvenance.NATIVE_DURATION)
        }
    }
}
