package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.util.TreeMap

/** A rolling analysis copy follows emitted PCM; its eight-second limit never holds playback. */
internal class PocketCaptionCapture(
    private val sourceWordTiming: Boolean,
    private val submit: (String, Int, Long, FloatArray) -> Unit,
    private val unavailable: (PocketCaptionStatus) -> Unit
) : AutoCloseable {
    private val source = CaptionSource()
    private val samples = FloatArray(PocketCaptionPolicy.MAX_PHRASE_FRAMES)
    private val words = TreeMap<Int, VoiceWordCue>()
    private var frames = 0L
    private var submittedByte = 0
    private var submittedFrame = 0L

    @Synchronized fun appendText(text: String) {
        val encoded = text.toByteArray(Charsets.UTF_8)
        require(encoded.size <= VoiceIncrementalStreamLimits.MAX_INPUT_BYTES - source.size()) { "STREAM_INPUT_LIMIT" }
        source.write(encoded)
    }

    /** Called only after the corresponding PCM has been accepted by the playback timeline. */
    fun accept(chunk: VoicePcmChunk) {
        var offset = 0
        while (offset < chunk.samples.size) {
            val start = (frames % samples.size).toInt()
            val count = minOf(samples.size - start, chunk.samples.size - offset)
            chunk.samples.copyInto(samples, start, offset, offset + count)
            frames += count
            offset += count
        }
        if (!sourceWordTiming) return
        for (cue in chunk.wordCues) {
            if (cue.finalEnd && cue.endByte > submittedByte && cue.startByte >= submittedByte) words[cue.startByte] = cue
        }
        while (words.isNotEmpty()) {
            val available = words.values.takeWhile { it.endFrame <= frames }
            if (available.isEmpty()) break
            val group = available.take(PocketCaptionPolicy.MAX_PHRASE_WORDS)
            val first = group.first()
            var selected = group.last()
            val punctuationEnd = group.firstOrNull { cue -> text(cue.startByte, cue.endByte)?.lastOrNull()?.let { it in ".!?。！？" } == true }
            if (punctuationEnd != null) selected = punctuationEnd
            while (selected !== first && (text(first.startByte, selected.endByte)?.length ?: Int.MAX_VALUE) > PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
                selected = group[group.indexOf(selected) - 1]
            }
            val enough = group.size == PocketCaptionPolicy.MAX_PHRASE_WORDS || punctuationEnd != null || selected !== group.last()
            if (!enough) break
            flush(first.startByte, selected.endByte, maxOf(submittedFrame, first.startFrame), selected.endFrame)
            submittedByte = selected.endByte
            submittedFrame = selected.endFrame
            words.headMap(submittedByte).clear()
        }
        // Corrupt or excessively delayed metadata cannot accumulate an unbounded index.
        while (words.size > PocketCaptionPolicy.MAX_RECOGNIZED_WORDS) {
            val dropped = words.pollFirstEntry().value
            submittedByte = maxOf(submittedByte, dropped.endByte)
            unavailable(PocketCaptionStatus.AUDIO_LIMIT)
        }
    }

    fun finish() {
        val size = synchronized(this) { source.size() }
        if (size <= submittedByte || frames <= submittedFrame) return
        if (sourceWordTiming && words.isNotEmpty()) {
            val first = words.firstEntry().value
            val last = words.lastEntry().value
            flush(first.startByte, last.endByte, maxOf(submittedFrame, first.startFrame), frames)
        } else if (submittedByte == 0) {
            flush(0, size, 0, frames)
        }
    }

    private fun flush(startByte: Int, endByte: Int, startFrame: Long, endFrame: Long) {
        val text = text(startByte, endByte)
        if (text == null || text.length !in 1..PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
            unavailable(PocketCaptionStatus.TEXT_LIMIT)
            return
        }
        val count = endFrame - startFrame
        if (count !in 1..samples.size.toLong() || startFrame < frames - samples.size || endFrame > frames) {
            unavailable(PocketCaptionStatus.AUDIO_LIMIT)
            return
        }
        val owned = FloatArray(count.toInt()) { samples[((startFrame + it) % samples.size).toInt()] }
        submit(text, startByte, startFrame, owned)
    }

    @Synchronized private fun text(start: Int, end: Int): String? {
        if (start < 0 || end <= start || end > source.size()) return null
        // A cue lookup copies only that cue, not every byte of the reply so far.
        val bytes = source.range(start, end)
        return try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        } finally {
            bytes.fill(0)
        }
    }

    override fun close() {
        samples.fill(0f)
        synchronized(this) { source.clear() }
        words.clear()
    }

    /** All accesses use the capture's monitor, including the SDK input feeder. */
    private class CaptionSource : ByteArrayOutputStream() {
        fun range(start: Int, end: Int): ByteArray = buf.copyOfRange(start, end)
        fun clear() {
            buf.fill(0)
            reset()
        }
    }
}
