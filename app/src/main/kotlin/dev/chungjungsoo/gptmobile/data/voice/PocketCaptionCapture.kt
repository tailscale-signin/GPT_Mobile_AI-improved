package dev.chungjungsoo.gptmobile.data.voice

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A rolling analysis copy follows emitted PCM; its eight-second limit never holds playback. */
internal class PocketCaptionCapture(
    private val sourceWordTiming: Boolean,
    private val submit: (String, Int, Long, FloatArray, Int, Int) -> Unit,
    private val unavailable: (PocketCaptionStatus) -> Unit,
    private val acousticContextFrames: Int = 0,
    private val sealedPhrase: Boolean = false,
    private val submitNeighborhood: ((PocketCaptionWindow) -> Unit)? = null,
    private val submitCompleteSource: ((PocketCaptionWindow) -> Unit)? = null
) : AutoCloseable {
    private val source = CaptionSource()
    private var samples = FloatArray(0)
    private val words = TreeMap<Int, VoiceWordCue>()
    private var frames = 0L
    private var sourceTruncated = false

    @Volatile private var finished = false

    internal val sourceFinished: Boolean get() = finished

    @Volatile private var closed = false
    private var completeMandatoryWindow: Pair<Int, Long>? = null

    @Volatile private var submittedByte = 0

    @Volatile private var submittedFrame = 0L
    private val accepted = AtomicReference<PocketCaptionAnchor?>()
    private val recovering = AtomicBoolean()

    /** Feedback does not acquire the PCM producer's monitor or touch its retained audio. */
    fun aligned(window: PocketCaptionWindow, cues: List<VoiceWordCue>) {
        val last = cues.lastOrNull { it.finalEnd && it.provenance == VoiceWordCueProvenance.FORCED_ALIGNMENT } ?: return
        if (last.startByte < window.targetStartByte ||
            last.endByte <= window.targetStartByte ||
            last.endByte > window.targetEndByte ||
            last.startFrame < window.startFrame ||
            last.endFrame > window.endFrame ||
            last.endFrame <= last.startFrame
        ) {
            return
        }
        val anchor = PocketCaptionAnchor(last.endByte, last.endFrame, window.estimatedTargetEndFrame)
        while (true) {
            val previous = accepted.get()
            if (previous != null && (anchor.sourceEndByte <= previous.sourceEndByte || anchor.frame < previous.frame)) return
            if (accepted.compareAndSet(previous, anchor)) {
                recovering.set(false)
                return
            }
        }
    }

    fun rejected(status: PocketCaptionStatus) {
        if (status in setOf(PocketCaptionStatus.DISABLED, PocketCaptionStatus.PACK_UNAVAILABLE, PocketCaptionStatus.UNSUPPORTED_LANGUAGE)) return
        recovering.set(true)
    }

    init {
        require(acousticContextFrames in 0..VOICE_PCM_SAMPLE_RATE / 2)
    }

    @Synchronized fun appendText(text: String) {
        if (sourceTruncated || finished || closed) return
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
        if (finished || closed) return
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
            // Four central words leave two known neighbors on each side for bounded
            // reacquisition. The native request, including neighbors, still fits eight.
            val centralLimit = if (submitNeighborhood != null && acousticContextFrames > 0) 4 else PocketCaptionPolicy.MAX_PHRASE_WORDS
            val group = available.take(centralLimit)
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
            val enough = group.size == centralLimit || punctuationEnd != null || earlyEnd != null || selected !== group.last()
            if (!enough && !final) break
            // Streaming SDK metadata can skip a source word entirely. Give the aligner
            // that text and its audio, including when the only cue belongs to a later word.
            val missingPrefix = first.startByte > submittedByte && text(submittedByte, first.startByte)?.isNotBlank() == true
            val correction = acousticCorrection()
            val coreStart = ((if (missingPrefix) submittedFrame else maxOf(submittedFrame, first.startFrame)) + correction).coerceAtLeast(0)
            val coreEnd = (selected.endFrame + correction).coerceAtLeast(coreStart + 1)
            val context = if (submitNeighborhood != null && acousticContextFrames > 0 && recovering.get()) VOICE_PCM_SAMPLE_RATE / 2 else acousticContextFrames
            // The SDK's end is an estimate, not an acoustic cut. Wait only on the
            // copied analysis path for real trailing PCM, never on the speech path.
            val contextEnd = coreEnd + context
            if (!final && contextEnd > frames) break
            val start = if (acousticContextFrames > 0 && submittedByte == 0) {
                // Keep the true beginning of the stream, even if the first SDK cue is late.
                0L
            } else {
                (coreStart - context).coerceAtLeast(0)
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
                leadingContextFrames = if (submittedByte == 0) 0 else (coreStart - start).coerceIn(0, context.toLong()).toInt(),
                trailingContextFrames = (end - coreEnd).coerceIn(0, context.toLong()).toInt(),
                estimatedTargetEndFrame = selected.endFrame
            )
            submittedByte = selected.endByte
            submittedFrame = selected.endFrame
            words.headMap(submittedByte).clear()
        }
    }

    private fun acousticCorrection(): Long {
        if (submitNeighborhood == null || acousticContextFrames == 0) return 0
        val anchor = accepted.get() ?: return 0
        if (anchor.frame < (frames - samples.size).coerceAtLeast(0)) {
            // Keep the accepted evidence, but reacquire near fresh source/audio instead
            // of repeatedly searching an anchor whose PCM is no longer retained.
            recovering.set(true)
            return 0
        }
        return anchor.estimatedFrame?.let { (anchor.frame - it).coerceIn(-VOICE_PCM_SAMPLE_RATE.toLong(), VOICE_PCM_SAMPLE_RATE.toLong()) } ?: 0
    }

    fun finish(sourceComplete: Boolean = false) {
        synchronized(this) {
            if (finished || closed) return
            finished = true
        }
        finishPending()
        if (sourceComplete) reconcileCompleteSource()
    }

    private fun finishPending() {
        val size = synchronized(this) { if (sourceTruncated && words.isEmpty()) return else source.size() }
        if (size <= submittedByte || frames <= submittedFrame) return
        if (sealedPhrase) {
            val phrase = text(submittedByte, size) ?: return
            if (phrase.isBlank()) return
            val coreStart = (submittedFrame + acousticCorrection()).coerceIn(0, frames)
            val context = if (submitNeighborhood != null && acousticContextFrames > 0 && recovering.get()) VOICE_PCM_SAMPLE_RATE / 2 else acousticContextFrames
            val start = (coreStart - context).coerceAtLeast(0)
            if (frames - start > PocketCaptionPolicy.MAX_PHRASE_FRAMES || phrase.length > PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
                finishLongPhrase(phrase, submittedByte, start, coreStart)
            } else {
                flush(submittedByte, size, start, frames, leadingContextFrames = (coreStart - start).toInt())
            }
        } else {
            if (sourceWordTiming) drainReady(final = true)
            if (submittedByte < size && submittedFrame < frames && text(submittedByte, size)?.isNotBlank() == true) {
                val coreStart = (submittedFrame + acousticCorrection()).coerceIn(0, frames)
                val context = if (submitNeighborhood != null && acousticContextFrames > 0 && recovering.get()) VOICE_PCM_SAMPLE_RATE / 2 else acousticContextFrames
                val start = (coreStart - context).coerceAtLeast(0)
                flush(submittedByte, size, start, frames, leadingContextFrames = (coreStart - start).toInt())
            }
        }
    }

    /** Only a sealed, fully retained source can own one final mandatory alignment. */
    private fun reconcileCompleteSource() {
        if (submitCompleteSource == null || acousticContextFrames == 0) return
        val size = synchronized(this) { if (sourceTruncated) return else source.size() }
        if (size > PocketCaptionPolicy.MAX_PHRASE_CHARACTERS * 4) return
        val text = text(0, size) ?: return
        if (text.length > PocketCaptionPolicy.MAX_PHRASE_CHARACTERS ||
            SOURCE_WORD.findAll(text).take(PocketCaptionPolicy.MAX_PHRASE_WORDS + 1).count() !in 1..PocketCaptionPolicy.MAX_PHRASE_WORDS ||
            frames !in 1..PocketCaptionPolicy.MAX_PHRASE_FRAMES.toLong() ||
            frames > samples.size ||
            completeMandatoryWindow == (size to frames)
        ) {
            return
        }
        // This is the stream's true beginning/end, not an SDK/model estimate. The
        // native source preparer retains its independent 512-target-token guard.
        flush(0, size, 0, frames, completeSource = true)
    }

    // Estimate only where to search the remaining PCM. The aligner supplies every word bound.
    private fun finishLongPhrase(phrase: String, startByte: Int, startFrame: Long, coreStartFrame: Long) {
        val parts = PocketCaptionPolicy.parts(phrase, if (submitNeighborhood != null && acousticContextFrames > 0) 4 else PocketCaptionPolicy.MAX_PHRASE_WORDS)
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
        trailingContextFrames: Int = 0,
        estimatedTargetEndFrame: Long = endFrame - trailingContextFrames,
        completeSource: Boolean = false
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
        val neighborhood = if (!completeSource && submitNeighborhood != null && acousticContextFrames > 0) neighborhood(startByte, endByte) else null
        if (startByte == 0 && startFrame == 0L && leadingContextFrames == 0 && trailingContextFrames == 0 && neighborhood == null) {
            completeMandatoryWindow = endByte to endFrame
        }
        val submitWindow = if (completeSource) submitCompleteSource else submitNeighborhood
        if (submitWindow != null) {
            submitWindow.invoke(
                PocketCaptionWindow(
                    neighborhood?.second ?: text,
                    neighborhood?.first ?: startByte,
                    startFrame,
                    owned,
                    leadingContextFrames,
                    trailingContextFrames,
                    neighborhood?.let { PocketCaptionNeighborhood(startByte - it.first, endByte - it.first) },
                    estimatedTargetEndFrame
                )
            )
        } else {
            submit(text, startByte, startFrame, owned, leadingContextFrames, trailingContextFrames)
        }
    }

    /** Decode only a bounded neighborhood, preserving native UTF-8 source offsets. */
    @Synchronized private fun neighborhood(targetStart: Int, targetEnd: Int): Pair<Int, String>? {
        var lower = (targetStart - SOURCE_CONTEXT_BYTES).coerceAtLeast(0)
        var upper = (targetEnd + SOURCE_CONTEXT_BYTES).coerceAtMost(source.size())
        while (lower < targetStart && source.isContinuation(lower)) lower++
        while (upper < source.size() && upper > targetEnd && source.isContinuation(upper)) upper--
        val nearby = text(lower, upper) ?: return null
        var bytes = lower
        var character = 0
        val spans = SOURCE_WORD.findAll(nearby).map { match ->
            bytes += nearby.substring(character, match.range.first).toByteArray(Charsets.UTF_8).size
            val first = bytes
            bytes += match.value.toByteArray(Charsets.UTF_8).size
            character = match.range.last + 1
            first to bytes
        }.filter { span ->
            // The bounded byte read can begin/end inside a long word. Such a
            // fragment is not a known neighbor and must not enter the CTC path.
            (lower == 0 || span.first > lower) && (upper == source.size() || span.second < upper)
        }.toList()
        val central = spans.count { it.second > targetStart && it.first < targetEnd }
        if (central == 0 || central > PocketCaptionPolicy.MAX_PHRASE_WORDS) return null
        val limit = if (recovering.get()) 2 else 1
        val before = spans.filter { it.second <= targetStart }.takeLast(limit).toMutableList()
        val after = spans.filter { it.first >= targetEnd }.take(limit).toMutableList()
        while (true) {
            val start = before.firstOrNull()?.first ?: targetStart
            val end = after.lastOrNull()?.second ?: targetEnd
            val candidate = text(start, end) ?: return null
            if (central + before.size + after.size <= PocketCaptionPolicy.MAX_PHRASE_WORDS && candidate.length <= PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) {
                if (start == targetStart && end == targetEnd) return null
                return start to candidate
            }
            when {
                after.size > before.size -> after.removeAt(after.lastIndex)
                before.isNotEmpty() -> before.removeAt(0)
                after.isNotEmpty() -> after.removeAt(after.lastIndex)
                else -> return null
            }
        }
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
        synchronized(this) {
            closed = true
            source.clear()
        }
        samples.fill(0f)
        words.clear()
    }

    /** All accesses use the capture's monitor, including the SDK input feeder. */
    private class CaptionSource : ByteArrayOutputStream() {
        fun range(start: Int, end: Int): ByteArray = buf.copyOfRange(start, end)
        fun isContinuation(index: Int): Boolean = buf[index].toInt() and 0xc0 == 0x80
        fun clear() {
            buf.fill(0)
            reset()
        }
    }

    /** Only complete acoustic success advances this anchor; queue/drop estimates never do. */
    private data class PocketCaptionAnchor(val sourceEndByte: Int, val frame: Long, val estimatedFrame: Long?)

    private companion object {
        const val SOURCE_CONTEXT_BYTES = 512
        val SOURCE_WORD = Regex("\\S+")
    }
}
