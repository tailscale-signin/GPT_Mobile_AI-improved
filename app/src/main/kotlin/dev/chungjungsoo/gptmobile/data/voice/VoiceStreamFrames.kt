package dev.chungjungsoo.gptmobile.data.voice

import java.util.TreeMap
import java.util.concurrent.CancellationException

/** A provisional end covers the observed PCM prefix of a word that is still arriving. */
internal data class VoiceStreamCue(
    val range: IntRange,
    val startFrame: Long,
    val endFrame: Long,
    val provenance: VoiceWordCueProvenance,
    val finalEnd: Boolean = true,
    val revision: Int = 0,
    val startByte: Int = -1,
    val endByte: Int = -1
)

/** The source-projected form of an asynchronous acoustic window. */
internal data class VoiceStreamCaptionUpdate(
    val startByte: Int,
    val endByte: Int,
    val startFrame: Long,
    val endFrame: Long,
    val range: IntRange,
    val cues: List<VoiceStreamCue>
)

internal const val VOICE_CUE_PUNCTUATION = ".,;:!?。，、；：！？"

/** A Tasks word timestamp can include the punctuation closing a clause. Keep symbols and internal punctuation. */
internal fun VoiceStreamCue.lexicalRange(source: String): VoiceStreamCue {
    if (range.isEmpty()) return this
    var last = range.last
    while (last > range.first && source[last] in VOICE_CUE_PUNCTUATION) last--
    return if (last == range.last || source.slice(range.first..last).none(Char::isLetterOrDigit)) {
        this
    } else {
        copy(range = range.first..last)
    }
}

/** Never close a producer from a playback callback; its synthesis owner retires it after this returns. */
internal fun consumeVoiceStream(engine: VoicePhraseEngine, text: String, speaker: Int, speed: Float, active: () -> Boolean, onCaptionUpdate: ((VoiceCaptionUpdate) -> Unit)? = null, emit: (VoicePcmChunk) -> Boolean) {
    try {
        if (!active()) throw CancellationException("Speech stream cancelled")
        val sink: (VoicePcmChunk) -> Boolean = { chunk ->
            if (!active() || !emit(chunk)) throw CancellationException("Speech stream cancelled")
            true
        }
        if (onCaptionUpdate == null) {
            engine.stream(text, speaker, speed, sink)
        } else {
            engine.streamCaptioned(text, speaker, speed, { if (active()) onCaptionUpdate(it) }, sink)
        }
        if (!active()) throw CancellationException("Speech stream cancelled")
    } catch (failure: Throwable) {
        runCatching { engine.cancel() }
        throw failure
    }
}

internal fun consumeVoiceInputStream(engine: VoicePhraseEngine, nextText: () -> String?, speaker: Int, speed: Float, active: () -> Boolean, onCaptionUpdate: ((VoiceCaptionUpdate) -> Unit)? = null, emit: (VoicePcmChunk) -> Boolean) {
    try {
        if (!active()) throw CancellationException("Speech stream cancelled")
        val input: () -> String? = {
            if (!active()) throw CancellationException("Speech stream cancelled")
            nextText().also { if (!active()) throw CancellationException("Speech stream cancelled") }
        }
        val sink: (VoicePcmChunk) -> Boolean = { chunk ->
            if (!active() || !emit(chunk)) throw CancellationException("Speech stream cancelled")
            true
        }
        if (onCaptionUpdate == null) {
            engine.streamInput(input, speaker, speed, sink)
        } else {
            engine.streamInputCaptioned(input, speaker, speed, { if (active()) onCaptionUpdate(it) }, sink)
        }
        if (!active()) throw CancellationException("Speech stream cancelled")
    } catch (failure: Throwable) {
        runCatching { engine.cancel() }
        throw failure
    }
}

/** Validates bounded streamed PCM and maps byte-based SDK cues without retaining audio. */
internal class VoiceStreamFrames(
    private val text: String,
    private val sourceRanges: List<IntRange>? = null,
    private val sourceCharacters: List<IntRange>? = null,
    private val incrementalText: VoiceIncrementalTextMap? = null,
    val frameLimit: Long = MAX_STREAM_FRAMES,
    private val cueLimit: Int = MAX_CUES
) {
    private val byteBoundaries = utf8Boundaries(text)
    private val words = Regex("\\S+").findAll(text).map { it.range }.toList()
    private var lastCueFrame = 0L
    private var lastCueByte = 0
    private var openCue: VoiceWordCue? = null
    private val revisionHistory = TreeMap<Int, VoiceWordCue>()
    private var retiredCueEnd = 0L
    private var maximumCueEnd = 0L
    private var cues = 0
    private var nonSilent = false
    var frames = 0L
        private set

    init {
        require(sourceRanges == null || sourceRanges.size == words.size)
        require(sourceCharacters == null || sourceCharacters.size == text.length)
        require(sourceRanges == null || sourceCharacters == null)
        require(incrementalText == null || text.isEmpty() && sourceRanges == null && sourceCharacters == null)
        require(frameLimit in 1..VoiceIncrementalStreamLimits.MAX_FRAMES && cueLimit in 1..VoiceIncrementalStreamLimits.MAX_CUES)
    }

    fun accept(chunk: VoicePcmChunk): List<VoiceStreamCue> {
        require(chunk.sampleRate == VOICE_PCM_SAMPLE_RATE) { "STREAM_SAMPLE_RATE" }
        require(chunk.samples.size <= MAX_CHUNK_FRAMES && frames + chunk.samples.size <= frameLimit) { "STREAM_FRAME_LIMIT" }
        require(chunk.samples.all(Float::isFinite)) { "STREAM_PCM_INVALID" }
        nonSilent = nonSilent || chunk.samples.any { kotlin.math.abs(it) >= 1e-5f }
        require(chunk.wordCues.size <= cueLimit + 1) { "STREAM_CUE_LIMIT" }
        val completedHere = mutableSetOf<Int>()
        val mapped = chunk.wordCues.map { cue ->
            val previous = openCue
            require(cue.revision >= 0) { "STREAM_CUE_REVISION" }
            if (cue.revision > 0) {
                val replaced = revisionHistory[cue.startByte]
                require(
                    replaced != null &&
                        replaced.finalEnd &&
                        (replaced.endFrame <= frames || cue.startByte in completedHere) &&
                        cue.finalEnd &&
                        cue.endByte == replaced.endByte &&
                        cue.provenance == replaced.provenance &&
                        cue.provenance == VoiceWordCueProvenance.ESTIMATED &&
                        cue.revision == replaced.revision + 1
                ) { "STREAM_CUE_REVISION" }
                val before = revisionHistory.lowerEntry(cue.startByte)?.value?.endFrame ?: retiredCueEnd
                val after = revisionHistory.higherEntry(cue.startByte)?.value?.startFrame ?: openCue?.startFrame ?: Long.MAX_VALUE
                require(cue.startFrame >= before && cue.endFrame <= after) { "STREAM_CUE_REVISION_OVERLAP" }
                require(cue.endFrame <= frames + chunk.samples.size) { "STREAM_CUE_UNOBSERVED" }
            } else if (previous == null) {
                require(++cues <= cueLimit) { "STREAM_CUE_LIMIT" }
                require(cue.startByte >= lastCueByte && cue.endByte > cue.startByte) { "STREAM_CUE_ORDER" }
                require(cue.startFrame >= lastCueFrame) { "STREAM_CUE_FRAME_RANGE" }
            } else {
                require(
                    cue.startByte == previous.startByte &&
                        cue.endByte == previous.endByte &&
                        cue.startFrame == previous.startFrame &&
                        cue.endFrame >= previous.endFrame &&
                        cue.provenance == previous.provenance
                ) { "STREAM_CUE_REVISION" }
            }
            require(cue.endFrame > cue.startFrame && cue.endFrame <= frameLimit) { "STREAM_CUE_FRAME_RANGE" }
            if (previous != null || !cue.finalEnd) require(cue.endFrame <= frames + chunk.samples.size) { "STREAM_CUE_UNOBSERVED" }
            val range = sourceRange(cue.startByte, cue.endByte)
            if (cue.revision == 0) {
                lastCueByte = cue.startByte
                lastCueFrame = cue.endFrame
                openCue = cue.takeUnless { it.finalEnd }
            } else if (cue.startByte == lastCueByte && openCue == null) {
                lastCueFrame = cue.endFrame
            }
            maximumCueEnd = maxOf(maximumCueEnd, cue.endFrame)
            if (cue.finalEnd) {
                revisionHistory[cue.startByte] = cue
                if (cue.endFrame <= frames + chunk.samples.size) completedHere += cue.startByte
                while (revisionHistory.size > MAX_REVISION_WORDS) retiredCueEnd = revisionHistory.pollFirstEntry().value.endFrame
            }
            VoiceStreamCue(range, cue.startFrame, cue.endFrame, cue.provenance, cue.finalEnd, cue.revision, cue.startByte, cue.endByte)
        }
        frames += chunk.samples.size
        return mapped
    }

    /**
     * Read-only projection after accepting PCM. Do not feed optional SDK estimates into
     * accept(): a bad offset or a correction must never poison the strict stream cursor.
     */
    fun displayHint(cue: VoiceWordCue): VoiceStreamCue? {
        if (cue.provenance != VoiceWordCueProvenance.ESTIMATED ||
            cue.revision < 0 ||
            cue.startFrame < 0 ||
            cue.endFrame <= cue.startFrame ||
            cue.endFrame > frames ||
            cue.startByte < 0 ||
            cue.endByte <= cue.startByte ||
            cue.endByte - cue.startByte > MAX_HINT_BYTES
        ) {
            return null
        }
        val range = try {
            sourceRange(cue.startByte, cue.endByte)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: IllegalStateException) {
            return null
        }
        if (range.isEmpty()) return null
        return VoiceStreamCue(range, cue.startFrame, cue.endFrame, cue.provenance, cue.finalEnd, cue.revision, cue.startByte, cue.endByte)
    }

    /** Only a fixed-input synthesis call owns its entire stream. */
    fun fixedPhraseRange(): IntRange? {
        if (incrementalText != null || text.isBlank()) return null
        return sourceRange(0, byteBoundaries.lastIndex).takeUnless(IntRange::isEmpty)
    }

    /** Validate a whole acoustic result before it can change caption state. PCM state is untouched. */
    fun captionUpdate(update: VoiceCaptionUpdate): VoiceStreamCaptionUpdate? {
        if (update.startByte < 0 ||
            update.endByte <= update.startByte ||
            update.startFrame < 0 ||
            update.endFrame <= update.startFrame ||
            update.endFrame > frames ||
            update.wordCues.isEmpty() ||
            update.wordCues.size > cueLimit
        ) {
            return null
        }
        return try {
            val range = sourceRange(update.startByte, update.endByte)
            var endByte = update.startByte
            var endFrame = update.startFrame
            val mapped = update.wordCues.map { cue ->
                require(cue.startByte >= endByte && cue.endByte > cue.startByte && cue.endByte <= update.endByte)
                require(cue.startFrame >= endFrame && cue.endFrame > cue.startFrame && cue.endFrame <= update.endFrame)
                require(cue.finalEnd && cue.revision == 0 && cue.provenance in ACOUSTIC_PROVENANCE)
                endByte = cue.endByte
                endFrame = cue.endFrame
                VoiceStreamCue(sourceRange(cue.startByte, cue.endByte), cue.startFrame, cue.endFrame, cue.provenance, startByte = cue.startByte, endByte = cue.endByte)
            }
            VoiceStreamCaptionUpdate(update.startByte, update.endByte, update.startFrame, update.endFrame, range, mapped)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun sourceRange(startByte: Int, endByte: Int): IntRange {
        require(startByte >= 0 && endByte > startByte)
        return if (incrementalText != null) {
            incrementalText.range(startByte, endByte)
        } else {
            val start = byteBoundaries.getOrNull(startByte)?.takeIf { it >= 0 } ?: error("STREAM_CUE_BYTE_BOUNDARY")
            val end = byteBoundaries.getOrNull(endByte)?.takeIf { it >= 0 } ?: error("STREAM_CUE_BYTE_BOUNDARY")
            if (sourceCharacters != null) {
                val selected = sourceCharacters.subList(start, end).filterNot(IntRange::isEmpty)
                if (selected.isEmpty()) IntRange.EMPTY else selected.minOf { it.first }..selected.maxOf { it.last }
            } else if (sourceRanges == null) {
                start until end
            } else {
                val selected = words.indices.filter { words[it].first < end && words[it].last >= start }.map { sourceRanges[it] }.filterNot(IntRange::isEmpty)
                if (selected.isEmpty()) IntRange.EMPTY else selected.minOf { it.first }..selected.maxOf { it.last }
            }
        }
    }

    fun finish() {
        require(frames > 0 && maximumCueEnd <= frames && openCue == null) { "STREAM_INCOMPLETE" }
        require(nonSilent) { "STREAM_SILENT" }
    }

    companion object {
        private val ACOUSTIC_PROVENANCE = setOf(VoiceWordCueProvenance.ASR_ALIGNMENT, VoiceWordCueProvenance.FORCED_ALIGNMENT)

        fun incremental(text: VoiceIncrementalTextMap): VoiceStreamFrames = VoiceStreamFrames(
            "",
            incrementalText = text,
            frameLimit = VoiceIncrementalStreamLimits.MAX_FRAMES,
            cueLimit = VoiceIncrementalStreamLimits.MAX_CUES
        )

        const val MAX_CHUNK_FRAMES = VOICE_PCM_SAMPLE_RATE * 6
        const val MAX_STREAM_FRAMES = VOICE_PCM_SAMPLE_RATE * 30L
        const val MAX_CUES = 2_048
        const val MAX_REVISION_WORDS = 256
        private const val MAX_HINT_BYTES = 1_024

        /** Interior UTF-8 bytes remain -1; surrogate pairs map only at code point boundaries. */
        internal fun utf8Boundaries(text: String): IntArray {
            val result = IntArray(text.toByteArray(Charsets.UTF_8).size + 1) { -1 }
            var utf16 = 0
            var bytes = 0
            result[0] = 0
            while (utf16 < text.length) {
                val codePoint = text.codePointAt(utf16)
                require(codePoint !in 0xD800..0xDFFF) { "STREAM_TEXT_INVALID" }
                bytes += when {
                    codePoint <= 0x7F -> 1
                    codePoint <= 0x7FF -> 2
                    codePoint <= 0xFFFF -> 3
                    else -> 4
                }
                utf16 += Character.charCount(codePoint)
                result[bytes] = utf16
            }
            return result
        }
    }
}
