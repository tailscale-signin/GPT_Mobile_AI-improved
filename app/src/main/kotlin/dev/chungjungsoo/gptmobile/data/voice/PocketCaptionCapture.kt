package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.util.TreeMap

/** A rolling analysis copy follows emitted PCM; its eight-second limit never holds playback. */
internal class PocketCaptionCapture(
    private val sourceWordTiming: Boolean,
    private val submit: (String, Int, Long, FloatArray, Int, Int) -> Unit,
    private val unavailable: (PocketCaptionStatus) -> Unit,
    private val acousticContextFrames: Int = 0,
    private val sealedPhrase: Boolean = false
) : AutoCloseable {
    private val source = CaptionSource()
    private var samples = FloatArray(0)
    private val words = TreeMap<Int, VoiceWordCue>()
    private var frames = 0L
    private var sourceTruncated = false
    private var submittedByte = 0
    private var submittedFrame = 0L

    init {
        require(acousticContextFrames in 0..VOICE_PCM_SAMPLE_RATE / 2)
    }

    @Synchronized fun appendText(text: String) {
        if (sourceTruncated) return
        val remaining = VoiceIncrementalStreamLimits.MAX_INPUT_BYTES - source.size()
        val encoded = if (text.length <= remaining) text.toByteArray(Charsets.UTF_8) else null
        if (encoded == null || encoded.size > remaining) {
            sourceTruncated = true
            unavailable(PocketCaptionStatus.TEXT_LIMIT)
        } else {
            source.write(encoded)
        }
    }

    /** Called only after the corresponding PCM has been accepted by the playback timeline. */
    fun accept(chunk: VoicePcmChunk) {
        if (chunk.samples.isNotEmpty()) {
            val window = PocketCaptionPolicy.MAX_PHRASE_FRAMES
            val limit = if (sealedPhrase) 4 * window else window
            val needed = (frames + chunk.samples.size).coerceAtMost(limit.toLong()).toInt()
            if (samples.size < needed) {
                val old = samples
                samples = old.copyOf(maxOf(window, needed, old.size * 2).coerceAtMost(limit))
                old.fill(0f)
            }
        }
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
        drainReady(final = false)
        // Corrupt or excessively delayed metadata cannot accumulate an unbounded index.
        while (words.size > PocketCaptionPolicy.MAX_RECOGNIZED_WORDS) {
            val dropped = words.pollFirstEntry().value
            submittedByte = maxOf(submittedByte, dropped.endByte)
            unavailable(PocketCaptionStatus.AUDIO_LIMIT)
        }
    }

    private fun drainReady(final: Boolean) {
        while (words.isNotEmpty()) {
            val available = words.values.takeWhile { it.endFrame <= frames }
            if (available.isEmpty()) break
            val group = available.take(PocketCaptionPolicy.MAX_PHRASE_WORDS)
            val first = group.first()
            var selected = group.last()
            val punctuationEnd = group.firstOrNull { cue -> text(cue.startByte, cue.endByte)?.lastOrNull()?.let { it in ".!?。！？" } == true }
            if (punctuationEnd != null) selected = punctuationEnd
            // With multilingual acoustic context, do not hold a long clause until
            // eight SDK words arrive. Submit the first complete, useful prefix
            // once its real surrounding PCM exists. Never split a source word.
            val earlyEnd = if (acousticContextFrames > 0) {
                group.drop(2).firstOrNull { cue ->
                    cue.endFrame - first.startFrame >= VOICE_PCM_SAMPLE_RATE &&
                        cue.endFrame + acousticContextFrames <= frames
                }
            } else {
                null
            }
            if (earlyEnd != null && earlyEnd.endByte < selected.endByte) selected = earlyEnd
            while (selected !== first && (text(first.startByte, selected.endByte)?.length ?: Int.MAX_VALUE) > PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
                selected = group[group.indexOf(selected) - 1]
            }
            val enough = group.size == PocketCaptionPolicy.MAX_PHRASE_WORDS || punctuationEnd != null || earlyEnd != null || selected !== group.last()
            if (!enough && !final) break
            // Streaming SDK metadata can skip a source word entirely. Give the aligner
            // that text and its audio, including when the only cue belongs to a later word.
            val missingPrefix = first.startByte > submittedByte && text(submittedByte, first.startByte)?.isNotBlank() == true
            val coreStart = if (missingPrefix) submittedFrame else maxOf(submittedFrame, first.startFrame)
            // The SDK's end is an estimate, not an acoustic cut. Wait only on the
            // copied analysis path for real trailing PCM, never on the speech path.
            val contextEnd = selected.endFrame + acousticContextFrames
            if (!final && contextEnd > frames) break
            val start = if (acousticContextFrames > 0 && submittedByte == 0) {
                // Keep the true beginning of the stream, even if the first SDK cue is late.
                0L
            } else {
                (coreStart - acousticContextFrames).coerceAtLeast(0)
            }
            val lastGroup = final && selected == words.lastEntry().value
            val sourceSize = synchronized(this) { source.size() }
            val hasTail = lastGroup && selected.endByte < sourceSize && text(selected.endByte, sourceSize)?.isNotBlank() == true
            val end = if (lastGroup && !hasTail) frames else minOf(frames, contextEnd)
            // The SDK can omit words. For known input, include the entire source prefix
            // and let the acoustic model decide whether it matches this PCM window.
            flush(
                if (sealedPhrase || missingPrefix) submittedByte else first.startByte,
                selected.endByte,
                start,
                end,
                leadingContextFrames = if (submittedByte == 0) 0 else (coreStart - start).coerceIn(0, acousticContextFrames.toLong()).toInt(),
                trailingContextFrames = (end - selected.endFrame).coerceIn(0, acousticContextFrames.toLong()).toInt()
            )
            submittedByte = selected.endByte
            submittedFrame = selected.endFrame
            words.headMap(submittedByte).clear()
        }
    }

    fun finish() {
        val size = synchronized(this) { if (sourceTruncated && words.isEmpty()) return else source.size() }
        if (size <= submittedByte || frames <= submittedFrame) return
        if (sealedPhrase) {
            val phrase = text(submittedByte, size) ?: return
            if (phrase.isBlank()) return
            val start = (submittedFrame - acousticContextFrames).coerceAtLeast(0)
            if (frames - start > PocketCaptionPolicy.MAX_PHRASE_FRAMES || phrase.length > PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
                finishLongPhrase(phrase, submittedByte, start, submittedFrame)
            } else {
                flush(submittedByte, size, start, frames, leadingContextFrames = (submittedFrame - start).toInt())
            }
        } else {
            if (sourceWordTiming) drainReady(final = true)
            if (submittedByte < size && submittedFrame < frames && text(submittedByte, size)?.isNotBlank() == true) {
                val start = (submittedFrame - acousticContextFrames).coerceAtLeast(0)
                flush(submittedByte, size, start, frames, leadingContextFrames = (submittedFrame - start).toInt())
            }
        }
    }

    // Estimate only where to search the remaining PCM. The aligner supplies every word bound.
    private fun finishLongPhrase(phrase: String, startByte: Int, startFrame: Long, coreStartFrame: Long) {
        val parts = PocketCaptionPolicy.parts(phrase)
        if (parts.isNullOrEmpty() || startFrame < frames - samples.size) {
            unavailable(if (parts.isNullOrEmpty()) PocketCaptionStatus.TEXT_LIMIT else PocketCaptionStatus.AUDIO_LIMIT)
            return
        }
        val duration = frames - coreStartFrame
        val weights = parts.map { part -> part.text.count { !it.isWhitespace() }.coerceAtLeast(1) }
        val total = weights.sum()
        var consumed = 0
        for ((index, part) in parts.withIndex()) {
            val coreStart = coreStartFrame + duration * consumed / total
            val start = (coreStart - VOICE_PCM_SAMPLE_RATE / 2).coerceAtLeast(startFrame)
            consumed += weights[index]
            val coreEnd = coreStartFrame + duration * consumed / total
            val end = (coreEnd + VOICE_PCM_SAMPLE_RATE / 2).coerceAtMost(frames)
            val offset = startByte + part.startByte
            flush(offset, offset + part.text.toByteArray(Charsets.UTF_8).size, start, end, (coreStart - start).toInt(), (end - coreEnd).toInt())
        }
    }

    private fun flush(
        startByte: Int,
        endByte: Int,
        startFrame: Long,
        endFrame: Long,
        leadingContextFrames: Int = 0,
        trailingContextFrames: Int = 0
    ) {
        val text = text(startByte, endByte)
        if (text == null || text.length !in 1..PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
            unavailable(PocketCaptionStatus.TEXT_LIMIT)
            return
        }
        val count = endFrame - startFrame
        if (count !in 1..PocketCaptionPolicy.MAX_PHRASE_FRAMES.toLong() || startFrame < frames - samples.size || endFrame > frames) {
            unavailable(PocketCaptionStatus.AUDIO_LIMIT)
            return
        }
        val owned = FloatArray(count.toInt())
        val offset = (startFrame % samples.size).toInt()
        val first = minOf(owned.size, samples.size - offset)
        samples.copyInto(owned, 0, offset, offset + first)
        if (first < owned.size) samples.copyInto(owned, first, 0, owned.size - first)
        submit(text, startByte, startFrame, owned, leadingContextFrames, trailingContextFrames)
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
