package dev.chungjungsoo.gptmobile.data.voice

internal typealias SpokenRangeObserver = (Int, String, IntRange) -> Unit

internal data class VoicePcmCue(
    val frame: Long,
    val segment: Int,
    val text: String,
    val range: IntRange,
    val endFrame: Long = frame,
    val provenance: VoiceWordCueProvenance = VoiceWordCueProvenance.NATIVE_DURATION,
    val streamStart: Long = -1,
    val startByte: Int = -1,
    val endByte: Int = -1,
    val revision: Int = 0,
    val deferredOnset: Boolean = false,
    val reconcilesEstimate: Boolean = false,
    val completedWordRange: IntRange? = null,
    val retractsWord: Boolean = false
)

/** Metadata-only choice for the live Pocket renderer; never upgrades estimate provenance. */
internal data class VoicePcmPresentation(val cue: VoicePcmCue, val estimatedFallback: Boolean = false)

/** The pinned pack produces 600 PCM samples per predicted duration unit, at the requested speed. */
internal fun kokoroWordFrames(durations: LongArray, wordTokens: IntArray, wordCount: Int, samples: Int): IntArray {
    require(wordTokens.size == wordCount * 2)
    val prefix = IntArray(durations.size + 1)
    for ((index, units) in durations.withIndex()) {
        require(units in 1L..((samples - prefix[index]) / 600).toLong())
        prefix[index + 1] = prefix[index] + units.toInt() * 600
    }
    require(prefix.last() == samples)
    return IntArray(wordTokens.size) { i ->
        val token = wordTokens[i]
        require(token in 1 until durations.size && (i == 0 || token >= wordTokens[i - 1]))
        prefix[token]
    }
}

/** Queue-local evidence, not a measurement of actual acoustic boundary accuracy. */
internal data class VoiceCaptionReplacementObservation(
    val captionFrame: Long,
    val measuredWords: Int,
    val queuedWords: Int,
    val expiredWords: Int,
    val sourceBlockedWords: Int,
    val recoveredWords: Int,
    val comparedEstimates: Int,
    val minimumOnsetShiftFrames: Long?,
    val maximumOnsetShiftFrames: Long?
)

/** PCM owns the clock. Synthesis cues and asynchronous acoustic corrections only observe it. */
internal class VoicePcmCaptions(
    private val preferAcousticCorrections: Boolean = false,
    private val observeCorrections: Boolean = false
) {
    private val pending = ArrayDeque<VoicePcmCue>()
    private var produced = 0L
    private var current: VoicePcmCue? = null
    private var verifiedPresentation: VoicePcmCue? = null
    private var fallbackPresentation: VoicePcmPresentation? = null
    private var lastConsumed = 0L
    private var openStreamCue: Pair<Long, VoicePcmCue>? = null
    private var lastStreamEnd = 0L
    private var lastStreamIdentity: Pair<Long, Int>? = null
    private var currentRevised = false
    private data class AcousticWindow(val streamStart: Long, val startByte: Int, val endByte: Int, val replayed: Boolean)
    private val acousticWindows = ArrayDeque<AcousticWindow>()
    private val presentedSource = mutableMapOf<Long, Int>()
    private val presentedAcousticSource = mutableMapOf<Long, Int>()
    private data class EstimatedBoundary(val endByte: Int, val frame: Long)
    private val presentedEstimates = linkedMapOf<Pair<Long, Int>, EstimatedBoundary>()

    @Synchronized fun streamStart(): Long = produced

    /** Register cue metadata before accepting each PCM chunk, without buffering an entire utterance. */
    @Synchronized fun appendStream(segment: Int, text: String, streamStart: Long, cues: List<VoiceStreamCue>, frames: Int) {
        require(streamStart in 0..produced && frames >= 0)
        for (cue in cues) {
            require(cue.range.isEmpty() || cue.range.first >= 0 && cue.range.last < text.length)
            require(cue.startFrame >= 0 && cue.endFrame > cue.startFrame)
            if (!cue.range.isEmpty()) {
                val mapped = VoicePcmCue(streamStart + cue.startFrame, segment, text, cue.range, streamStart + cue.endFrame, cue.provenance, streamStart, cue.startByte, cue.endByte, cue.revision)
                if (acousticWindows.any { it.streamStart == streamStart && cue.startByte < it.endByte && cue.endByte > it.startByte }) {
                    // A later SDK estimate cannot overwrite a validated acoustic window.
                    // Still retire the raw producer's open-prefix identity normally.
                    if (cue.revision == 0) {
                        if (cue.finalEnd && openStreamCue?.second?.startByte == cue.startByte) openStreamCue = null
                        lastStreamEnd = mapped.endFrame
                        lastStreamIdentity = streamStart to cue.startByte
                    } else if (lastStreamIdentity == streamStart to cue.startByte) {
                        lastStreamEnd = mapped.endFrame
                    }
                    continue
                }
                if (cue.revision > 0) {
                    require(cue.finalEnd && cue.startByte >= 0 && cue.endByte > cue.startByte && mapped.endFrame <= produced + frames) { "STREAM_CUE_REVISION" }
                    reviseEstimated(mapped)
                    continue
                }
                val open = openStreamCue
                if (!cue.finalEnd || open != null) require(mapped.endFrame <= produced + frames) { "STREAM_CUE_UNOBSERVED" }
                val retained = if (open == null) {
                    require(mapped.frame >= lastStreamEnd) { "STREAM_CUE_OVERLAP" }
                    enqueueStreamCue(mapped)
                    mapped
                } else {
                    val previous = open.second
                    require(
                        open.first == streamStart &&
                            previous.frame == mapped.frame &&
                            previous.segment == mapped.segment &&
                            previous.text == mapped.text &&
                            previous.range == mapped.range &&
                            previous.startByte == mapped.startByte &&
                            previous.endByte == mapped.endByte &&
                            previous.provenance == mapped.provenance &&
                            mapped.endFrame >= previous.endFrame
                    ) { "STREAM_CUE_REVISION" }
                    if (mapped == previous) {
                        previous
                    } else {
                        // Acoustic replacement may reorder the queue or suppress an
                        // overlapping estimate before the SDK finishes its prefix.
                        // Preserve producer identity without reviving a discarded word.
                        val index = pending.indexOfFirst { it === previous }
                        when {
                            index >= 0 -> pending[index] = mapped
                            current === previous -> {
                                current = mapped
                                currentRevised = true
                            }
                            else -> check(previous.provenance == VoiceWordCueProvenance.ESTIMATED) { "STREAM_CUE_STATE" }
                        }
                        mapped
                    }
                }
                openStreamCue = if (cue.finalEnd) null else streamStart to retained
                lastStreamEnd = retained.endFrame
                lastStreamIdentity = streamStart to cue.startByte
                if (cue.finalEnd && (current === retained || pending.any { it === retained })) {
                    enqueueStreamCue(retained.copy(frame = retained.endFrame, range = IntRange.EMPTY))
                }
            }
        }
        produced += frames
    }

    /** Preserve frame order when an acoustic cue extends beyond a raw SDK interval. */
    private fun enqueueStreamCue(cue: VoicePcmCue) {
        val tail = pending.lastOrNull()
        if (tail == null ||
            tail.frame < cue.frame ||
            tail.frame == cue.frame &&
            (!cue.range.isEmpty() || tail.range.isEmpty())
        ) {
            pending.addLast(cue)
            return
        }
        val index = pending.indexOfFirst {
            it.frame > cue.frame || it.frame == cue.frame && cue.range.isEmpty() && !it.range.isEmpty()
        }
        if (index < 0) pending.addLast(cue) else pending.add(index, cue)
    }

    /**
     * Replace only caption events in a validated acoustic window. The update cannot change
     * produced PCM, the presentation watermark, AudioTrack state, or a native-duration cue.
     * Late completed words are omitted. A corrected onset still ahead of presentation
     * must not keep an estimated word highlighted before its actual speech.
     */
    fun replaceStream(streamStart: Long, startByte: Int, endByte: Int, cues: List<VoicePcmCue>): Boolean =
        replaceStreamObserved(streamStart, startByte, endByte, cues) != null

    @Synchronized fun replaceStreamObserved(
        streamStart: Long,
        startByte: Int,
        endByte: Int,
        cues: List<VoicePcmCue>,
        replayed: Boolean = false
    ): VoiceCaptionReplacementObservation? {
        if (streamStart !in 0..produced || startByte < 0 || endByte <= startByte || cues.isEmpty() || cues.size > VoiceStreamFrames.MAX_CUES) return null
        var previousByte = startByte
        var previousFrame = streamStart
        for (cue in cues) {
            if (cue.streamStart != streamStart ||
                cue.startByte < previousByte ||
                cue.endByte <= cue.startByte ||
                cue.endByte > endByte ||
                cue.frame < previousFrame ||
                cue.endFrame <= cue.frame ||
                cue.endFrame > produced ||
                cue.range.isEmpty() ||
                cue.range.first < 0 ||
                cue.range.last >= cue.text.length ||
                cue.provenance !in ACOUSTIC_PROVENANCE
            ) {
                return null
            }
            previousByte = cue.endByte
            previousFrame = cue.endFrame
        }
        fun affected(cue: VoicePcmCue): Boolean =
            cue.streamStart == streamStart && cue.startByte < endByte && cue.endByte > startByte
        val active = current
        if (active?.let { affected(it) && it.provenance == VoiceWordCueProvenance.NATIVE_DURATION } == true ||
            pending.any { affected(it) && it.provenance == VoiceWordCueProvenance.NATIVE_DURATION }
        ) {
            return null
        }
        // A cache verifier and the live aligner run independently. A late replay
        // must never overwrite an acoustic measurement from the current synthesis.
        if (replayed &&
            acousticWindows.any {
                !it.replayed && it.streamStart == streamStart && it.startByte < endByte && it.endByte > startByte
            }
        ) {
            return null
        }
        // The bounded set also suppresses future provisional SDK updates in corrected windows.
        if (acousticWindows.size >= VoiceIncrementalStreamLimits.MAX_CUES) return null
        acousticWindows.removeAll { it.streamStart == streamStart && it.startByte >= startByte && it.endByte <= endByte }
        acousticWindows.addLast(AcousticWindow(streamStart, startByte, endByte, replayed))
        val provisionalWatermark = presentedSource[streamStart] ?: 0
        val sourceWatermark = if (preferAcousticCorrections) presentedAcousticSource[streamStart] ?: 0 else provisionalWatermark
        fun sameActiveWord(cue: VoicePcmCue): Boolean = active != null &&
            !active.range.isEmpty() &&
            affected(active) &&
            active.startByte == cue.startByte &&
            active.endByte == cue.endByte &&
            active.segment == cue.segment &&
            active.range == cue.range

        // The latest SDK-estimated end can have been committed before acoustic
        // evidence arrives. Admit only that exact word if its corrected audio is
        // not finished, without rewinding the source watermark or replaying older words.
        fun latestUnfinishedWord(cue: VoicePcmCue): Boolean = active != null &&
            affected(active) &&
            active.startByte == cue.startByte &&
            active.endByte == cue.endByte &&
            active.segment == cue.segment &&
            active.text == cue.text &&
            active.endByte == sourceWatermark &&
            (active.provenance == VoiceWordCueProvenance.ESTIMATED || !active.range.isEmpty())
        val future = cues.filter {
            it.endFrame > lastConsumed && (it.startByte >= sourceWatermark || !preferAcousticCorrections && latestUnfinishedWord(it))
        }.map { cue ->
            if (preferAcousticCorrections) {
                // Estimated source progress is not evidence that these words were heard.
                // Use the actual acoustic onset and allow a bounded source correction.
                cue.copy(reconcilesEstimate = cue.startByte < provisionalWatermark)
            } else if (active != null &&
                sameActiveWord(cue) &&
                active.frame <= lastConsumed &&
                cue.frame <= lastConsumed &&
                cue.endFrame > active.frame
            ) {
                cue.copy(frame = active.frame)
            } else {
                cue
            }
        }
        // Compare only exact source identities. Prefer a cue the clock actually
        // crossed to an estimate still waiting in the queue. Retain no source text.
        val shifts = if (observeCorrections) {
            cues.mapNotNull { cue ->
                val estimated = presentedEstimates[streamStart to cue.startByte]?.takeIf { it.endByte == cue.endByte }?.frame
                    ?: pending.firstOrNull {
                        !it.range.isEmpty() &&
                            it.provenance == VoiceWordCueProvenance.ESTIMATED &&
                            it.streamStart == streamStart &&
                            it.startByte == cue.startByte &&
                            it.endByte == cue.endByte
                    }?.frame
                estimated?.let { cue.frame - it }
            }
        } else {
            emptyList()
        }
        val expired = cues.count { it.endFrame <= lastConsumed }
        val observation = VoiceCaptionReplacementObservation(
            lastConsumed,
            cues.size,
            future.size,
            expired,
            cues.size - expired - future.size,
            future.count { it.reconcilesEstimate },
            shifts.size,
            shifts.minOrNull(),
            shifts.maxOrNull()
        )
        pending.removeAll(::affected)
        if (active != null && !active.range.isEmpty() && affected(active) && future.none { it.frame <= lastConsumed && it.endFrame > lastConsumed }) {
            // Clear premature emphasis on the next advancing presentation. A deferred
            // onset is not a completed word, so its source end must stay uncommitted.
            val deferred = future.any { sameActiveWord(it) && it.frame > lastConsumed }
            pending.addLast(active.copy(frame = minOf(active.endFrame, lastConsumed), range = IntRange.EMPTY, deferredOnset = deferred))
        }
        if (preferAcousticCorrections &&
            active != null &&
            active.range.isEmpty() &&
            active.completedWordRange != null &&
            active.provenance == VoiceWordCueProvenance.ESTIMATED &&
            affected(active) &&
            future.none { it.frame <= lastConsumed && it.endFrame > lastConsumed } &&
            future.any {
                it.segment == active.segment &&
                    it.text == active.text &&
                    it.startByte == active.startByte &&
                    it.endByte == active.endByte &&
                    it.frame > lastConsumed
            }
        ) {
            // The renderer holds completed words until the next onset. If an SDK
            // estimate finished before the actual acoustic onset, withdraw that
            // held highlight as well as a still-active estimate. Do not rewind
            // either presentation clock or the committed source watermark.
            pending.addLast(
                active.copy(
                    frame = lastConsumed,
                    endFrame = lastConsumed,
                    deferredOnset = true,
                    completedWordRange = null,
                    retractsWord = true
                )
            )
        }
        for (cue in future) {
            pending.addLast(cue)
            pending.addLast(cue.copy(frame = cue.endFrame, range = IntRange.EMPTY))
        }
        val ordered = pending.sortedWith(compareBy<VoicePcmCue> { it.frame }.thenBy { if (it.range.isEmpty()) 0 else 1 })
        pending.clear()
        pending.addAll(ordered)
        return observation
    }

    /**
     * The presented-frame watermark commits a word's identity and onset. Delayed
     * SDK estimates can repair queued words and an active word's end, or defer a
     * premature onset that now lies ahead of presentation. They cannot replay
     * completed words. Native duration cues remain
     * authoritative for their stream.
     */
    private fun reviseEstimated(mapped: VoicePcmCue) {
        val index = pending.indexOfFirst {
            !it.range.isEmpty() && it.streamStart == mapped.streamStart && it.startByte == mapped.startByte
        }
        if (index < 0) {
            val previous = current?.takeIf { it.streamStart == mapped.streamStart && it.startByte == mapped.startByte }
            if (previous == null) {
                reviseOmittedEnd(mapped)
                return
            }
            require(
                previous.segment == mapped.segment &&
                    previous.text == mapped.text &&
                    (previous.range.isEmpty() || previous.range == mapped.range) &&
                    previous.endByte == mapped.endByte &&
                    previous.provenance == mapped.provenance &&
                    mapped.revision > previous.revision
            ) { "STREAM_CUE_REVISION" }
            if (previous.provenance == VoiceWordCueProvenance.NATIVE_DURATION) return
            if (previous.range.isEmpty()) {
                // A final estimate can arrive after its old end was presented. Keep
                // the completed state, but release its revised bound for later cues.
                if (pending.isEmpty() && openStreamCue == null) {
                    lastStreamEnd = mapped.endFrame
                    val shown = fallbackPresentation?.takeIf { it.estimatedFallback && previous.sameSource(it.cue) }
                    if (shown != null && previous.completedWordRange != null && mapped.frame > lastConsumed) {
                        // A revised SDK onset can also invalidate a completed visual
                        // fallback. Withdraw it and wait for the corrected onset.
                        pending.addLast(
                            previous.copy(
                                frame = lastConsumed,
                                endFrame = lastConsumed,
                                revision = mapped.revision,
                                deferredOnset = true,
                                completedWordRange = null,
                                retractsWord = true
                            )
                        )
                        pending.addLast(mapped)
                        pending.addLast(mapped.copy(frame = mapped.endFrame, range = IntRange.EMPTY))
                    } else if (shown != null && previous.completedWordRange != null) {
                        // Retain the already observed completion rather than silently
                        // losing the held word when the SDK changes its tail.
                        current = previous.copy(revision = mapped.revision)
                        currentRevised = true
                    } else {
                        current = mapped.copy(frame = mapped.endFrame, range = IntRange.EMPTY)
                    }
                }
                return
            }
            val marker = pending.firstOrNull() ?: return
            if (!marker.range.isEmpty() || marker.startByte != previous.startByte || marker.streamStart != previous.streamStart) return
            val following = pending.getOrNull(1)?.frame ?: Long.MAX_VALUE
            if (mapped.endFrame > following) return
            if (mapped.frame > lastConsumed) {
                // A revised estimate can prove that the displayed word has not yet
                // started. Withdraw its emphasis on the next advancing poll, then
                // queue the new onset without declaring the source word completed.
                val wasTail = pending.size == 1 && openStreamCue == null
                pending[0] = previous.copy(frame = lastConsumed, endFrame = lastConsumed, range = IntRange.EMPTY, deferredOnset = true)
                pending.add(1, mapped)
                pending.add(2, mapped.copy(frame = mapped.endFrame, range = IntRange.EMPTY))
                if (wasTail) lastStreamEnd = mapped.endFrame
                return
            }
            if (mapped.endFrame <= previous.frame || marker.frame <= previous.frame) {
                // The revised interval ended before this word's committed onset. Do
                // not invent a replacement interval or revive it on a later revision.
                // Queue only its observed end; the next advancing presentation clears
                // the old highlight, while an explicitly paused caption stays frozen.
                pending[0] = mapped.copy(frame = mapped.endFrame, range = IntRange.EMPTY)
                if (pending.size == 1 && openStreamCue == null) lastStreamEnd = mapped.endFrame
                return
            }
            val corrected = previous.copy(endFrame = mapped.endFrame, revision = mapped.revision)
            current = corrected
            currentRevised = true
            pending[0] = corrected.copy(frame = corrected.endFrame, range = IntRange.EMPTY)
            if (pending.size == 1 && openStreamCue == null) lastStreamEnd = corrected.endFrame
            return
        }
        val previous = pending[index]
        require(
            previous.segment == mapped.segment &&
                previous.text == mapped.text &&
                previous.range == mapped.range &&
                previous.endByte == mapped.endByte &&
                previous.provenance == mapped.provenance &&
                mapped.revision > previous.revision
        ) { "STREAM_CUE_REVISION" }
        if (previous.provenance == VoiceWordCueProvenance.NATIVE_DURATION) return
        // A late onset cannot move a queued word behind the presentation watermark.
        // Retain its previously accepted onset while applying the observed end, so
        // a shortened tail can release the following word without stopping its PCM.
        val corrected = if (lastConsumed > 0 && (previous.frame <= lastConsumed || mapped.frame <= lastConsumed)) {
            mapped.copy(frame = previous.frame)
        } else {
            mapped
        }
        val marker = pending.getOrNull(index + 1) ?: return
        if (!marker.range.isEmpty() || marker.frame != previous.endFrame || marker.startByte != previous.startByte || marker.streamStart != previous.streamStart) return
        val before = if (index == 0) current?.endFrame ?: 0L else pending[index - 1].endFrame
        val after = pending.getOrNull(index + 2)?.frame ?: Long.MAX_VALUE
        if (corrected.endFrame <= corrected.frame) {
            // The entire revised interval precedes the retained onset. This word
            // has not been presented, so omit its caption instead of inventing a
            // new interval. Keep its observed end marker to validate later cues.
            if (mapped.frame < before || mapped.endFrame > after) return
            val wasTail = index + 2 == pending.size && openStreamCue == null
            pending[index] = mapped.copy(frame = mapped.endFrame, range = IntRange.EMPTY)
            pending.removeAt(index + 1)
            if (wasTail) lastStreamEnd = mapped.endFrame
            return
        }
        // A neighbour may have crossed the watermark since the SDK made its
        // correction. Preserve that committed interval instead of overlapping it.
        if (corrected.frame < before || corrected.endFrame > after) return
        pending[index] = corrected
        pending[index + 1] = corrected.copy(frame = corrected.endFrame, range = IntRange.EMPTY)
        if (index + 2 == pending.size && openStreamCue == null) lastStreamEnd = corrected.endFrame
    }

    /** An omitted word keeps only its observed end; later estimates must not revive it. */
    private fun reviseOmittedEnd(mapped: VoicePcmCue) {
        val index = pending.indexOfFirst {
            it.range.isEmpty() && it.streamStart == mapped.streamStart && it.startByte == mapped.startByte
        }
        if (index < 0) return
        val previous = pending[index]
        require(
            previous.segment == mapped.segment &&
                previous.text == mapped.text &&
                previous.endByte == mapped.endByte &&
                previous.provenance == mapped.provenance &&
                mapped.revision > previous.revision
        ) { "STREAM_CUE_REVISION" }
        if (previous.provenance == VoiceWordCueProvenance.NATIVE_DURATION) return
        val before = if (index == 0) current?.endFrame ?: 0L else pending[index - 1].endFrame
        val after = pending.getOrNull(index + 1)?.frame ?: Long.MAX_VALUE
        if (mapped.frame < before || mapped.endFrame > after) return
        pending[index] = mapped.copy(frame = mapped.endFrame, range = IntRange.EMPTY)
        if (index + 1 == pending.size && openStreamCue == null) lastStreamEnd = mapped.endFrame
    }

    @Synchronized fun append(segment: Int, text: String, ranges: List<IntRange>, boundaries: IntArray, frames: Int) {
        require(openStreamCue == null)
        require(boundaries.size == ranges.size * 2)
        require(frames >= 0 && boundaries.all { it in 0..frames } && boundaries.asSequence().zipWithNext().all { (a, b) -> a <= b })
        var word = 0
        while (word < ranges.size) {
            val range = ranges[word]
            val start = boundaries[word * 2]
            // Keep the displayed source highlighted across all words of an expansion.
            do {
                word++
            } while (word < ranges.size && ranges[word] == range)
            val end = boundaries[word * 2 - 1]
            if (!range.isEmpty() && start < end) {
                pending.addLast(VoicePcmCue(produced + start, segment, text, range, produced + end))
                pending.addLast(VoicePcmCue(produced + end, segment, text, IntRange.EMPTY))
            }
        }
        produced += frames
        lastStreamEnd = produced
        lastStreamIdentity = null
    }

    @Synchronized fun consumed(frames: Long, advancing: Boolean = true, completedThrough: Long? = null, onWordCrossed: ((VoicePcmCue) -> Unit)? = null): VoicePcmCue? {
        if (frames <= 0) return null
        if (!advancing) {
            if (completedThrough == null) return null
            val active = current?.takeUnless { it.range.isEmpty() } ?: return null
            val end = pending.firstOrNull()?.takeIf {
                it.range.isEmpty() &&
                    (it.frame == active.endFrame || it.frame <= active.frame) &&
                    it.frame <= minOf(frames, lastConsumed, completedThrough) &&
                    it.streamStart == active.streamStart &&
                    it.startByte == active.startByte &&
                    it.segment == active.segment &&
                    it.text == active.text &&
                    it.provenance == active.provenance
            } ?: return null
            // A zero-output tail can finalize the already-presented word during refill.
            // Clear only that word; neither the clock nor a following word may advance.
            pending.removeFirst()
            val completed = end.withVisualCompletion(active)
            current = completed
            rememberVerifiedPresentation(completed)
            commitSource(completed)
            currentRevised = false
            return completed
        }
        return consumeAdvancing(frames, onWordCrossed)
    }

    /** Reconcile metadata at an existing watermark without starting audio at its unplayed edge. */
    @Synchronized fun reconcilePresented(frames: Long, presented: Long, onWordCrossed: ((VoicePcmCue) -> Unit)? = null): VoicePcmCue? {
        if (frames != lastConsumed || frames !in 1L..presented) return null
        return consumeAdvancing(frames, onWordCrossed, reconcileBefore = presented)
    }

    private fun consumeAdvancing(frames: Long, onWordCrossed: ((VoicePcmCue) -> Unit)?, reconcileBefore: Long? = null): VoicePcmCue? {
        lastConsumed = maxOf(lastConsumed, frames)
        var cue: VoicePcmCue? = current.takeIf { currentRevised }
        cue?.let(::rememberVerifiedPresentation)
        currentRevised = false
        while (pending.isNotEmpty() && pending.first().frame <= lastConsumed) {
            val first = pending.first()
            if (reconcileBefore != null && !first.range.isEmpty() && first.frame >= reconcileBefore) break
            val next = pending.removeFirst()
            val visible = cue ?: current
            if (next.range.isEmpty() &&
                visible != null &&
                !visible.range.isEmpty() &&
                (next.streamStart != visible.streamStart || next.startByte != visible.startByte || next.segment != visible.segment || next.text != visible.text)
            ) {
                continue
            }
            // An estimate outside a corrected source window can still run ahead
            // during a gap before the next measured word. Never let that estimate
            // overtake an earlier acoustic word already waiting for presentation.
            // Discard its end marker too: it must not commit an unseen word later.
            if (preferAcousticCorrections &&
                !next.range.isEmpty() &&
                next.provenance == VoiceWordCueProvenance.ESTIMATED &&
                next.streamStart >= 0 &&
                next.startByte >= 0 &&
                pending.any {
                    it.streamStart == next.streamStart &&
                        !it.range.isEmpty() &&
                        it.provenance in ACOUSTIC_PROVENANCE &&
                        it.startByte < next.startByte &&
                        it.endFrame > next.frame
                }
            ) {
                pending.removeAll {
                    it.range.isEmpty() &&
                        it.provenance == VoiceWordCueProvenance.ESTIMATED &&
                        it.streamStart == next.streamStart &&
                        it.startByte == next.startByte &&
                        it.endByte == next.endByte &&
                        it.segment == next.segment
                }
                continue
            }
            // A neighbouring SDK estimate may still overlap a newer acoustic interval.
            // Its stale marker/word cannot erase the validated word before that word ends.
            if (!next.range.isEmpty() &&
                visible != null &&
                !visible.range.isEmpty() &&
                visible.provenance in ACOUSTIC_PROVENANCE &&
                next.provenance == VoiceWordCueProvenance.ESTIMATED &&
                next.frame < visible.endFrame
            ) {
                continue
            }
            if (preferAcousticCorrections &&
                next.provenance == VoiceWordCueProvenance.ESTIMATED &&
                next.streamStart >= 0 &&
                next.startByte >= 0 &&
                next.startByte < (presentedAcousticSource[next.streamStart] ?: 0)
            ) {
                continue
            }
            if (!next.range.isEmpty()) {
                if (observeCorrections && next.provenance == VoiceWordCueProvenance.ESTIMATED && next.streamStart >= 0 && next.startByte >= 0) {
                    val identity = next.streamStart to next.startByte
                    presentedEstimates.remove(identity)
                    presentedEstimates[identity] = EstimatedBoundary(next.endByte, next.frame)
                    while (presentedEstimates.size > 128) presentedEstimates.remove(presentedEstimates.keys.first())
                }
                onWordCrossed?.invoke(next)
            }
            val observed = if (next.range.isEmpty()) next.withVisualCompletion(visible) else next
            commitSource(observed)
            rememberVerifiedPresentation(observed)
            cue = observed
        }
        if (cue != null) current = cue
        return cue
    }

    /** Keep visual completion separate from the raw empty range and its source watermark. */
    private fun VoicePcmCue.withVisualCompletion(previous: VoicePcmCue?): VoicePcmCue {
        val word = previous?.takeUnless { it.range.isEmpty() || it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT }
            ?: return this
        if (word.segment != segment || word.text != text || word.streamStart != streamStart || word.startByte != startByte) return this
        return if (!deferredOnset && frame >= word.endFrame) {
            copy(completedWordRange = word.range)
        } else {
            copy(retractsWord = true)
        }
    }

    private fun commitSource(cue: VoicePcmCue) {
        if (cue.streamStart < 0 || cue.startByte < 0) return
        val boundary = if (cue.range.isEmpty() && !cue.deferredOnset) cue.endByte else cue.startByte
        presentedSource[cue.streamStart] = maxOf(presentedSource[cue.streamStart] ?: 0, boundary)
        if (preferAcousticCorrections && (cue.provenance in ACOUSTIC_PROVENANCE || cue.provenance == VoiceWordCueProvenance.NATIVE_DURATION)) {
            presentedAcousticSource[cue.streamStart] = maxOf(presentedAcousticSource[cue.streamStart] ?: 0, boundary)
        }
    }

    private companion object {
        val ACOUSTIC_PROVENANCE = setOf(VoiceWordCueProvenance.ASR_ALIGNMENT, VoiceWordCueProvenance.FORCED_ALIGNMENT)
    }

    private fun rememberVerifiedPresentation(cue: VoicePcmCue) {
        if ((cue.provenance == VoiceWordCueProvenance.NATIVE_DURATION || cue.provenance in ACOUSTIC_PROVENANCE) &&
            (!cue.range.isEmpty() || cue.completedWordRange != null || cue.retractsWord)
        ) {
            verifiedPresentation = cue
            fallbackPresentation = null
        }
    }

    /**
     * A poll or main-thread mailbox can cross a complete measured word and a later estimate.
     * Keep the last verified presentation independently of the raw scheduling cursor, including
     * the word's completion or retraction and its original segment identity.
     */
    @Synchronized fun presentationCue(requireVerifiedWordTiming: Boolean): VoicePcmCue? =
        if (requireVerifiedWordTiming) verifiedPresentation ?: current else current

    /**
     * Prefer measured words, including coalesced completions. An unavailable or
     * late optional aligner must not freeze the live captions for the whole reply.
     * Only the existing queue and actually presented PCM can authorize fallback;
     * no wall-clock timer, text prediction, audio wait, or new source watermark.
     */
    @Synchronized fun pocketPresentation(rawPresentedFrame: Long, alignmentExpected: Boolean, terminal: Boolean = false): VoicePcmPresentation? {
        val raw = current
        val verified = verifiedPresentation
        val observed = minOf(lastConsumed, rawPresentedFrame)
        val previous = fallbackPresentation
        val grace = if (alignmentExpected && !terminal) VOICE_PCM_SAMPLE_RATE / 4L else 0L
        val verifiedIsRecent = observed - (verified?.endFrame ?: 0L) < grace
        if (raw != null && raw.frame <= observed && observed > 0) {
            val sameFallback = previous?.cue?.let { raw.sameSource(it) } == true
            val followsFallback = previous == null || sameFallback || raw.follows(previous.cue)
            val followsVerified = verified == null || raw.follows(verified)
            if (raw.provenance == VoiceWordCueProvenance.ESTIMATED) {
                if (raw.retractsWord && sameFallback && previous?.estimatedFallback == true) {
                    return VoicePcmPresentation(raw, estimatedFallback = true).also { fallbackPresentation = it }
                }
                val hasWord = !raw.range.isEmpty() || raw.completedWordRange != null
                if (!raw.retractsWord && hasWord && followsVerified && followsFallback && (!verifiedIsRecent || sameFallback)) {
                    return VoicePcmPresentation(raw, estimatedFallback = true).also { fallbackPresentation = it }
                }
            }
            if (raw.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT &&
                !raw.range.isEmpty() &&
                followsFallback &&
                followsVerified &&
                (verified == null || !verifiedIsRecent)
            ) {
                // A newer phrase can still scroll when a preceding estimate was held.
                // It never fabricates a word boundary or verified speech receipt.
                return VoicePcmPresentation(raw).also { fallbackPresentation = it }
            }
        }
        // Retain the last authorized presentation through gaps, pauses and phrase
        // completion, not an older estimate or a cue from unplayed PCM.
        return previous ?: verified?.let { VoicePcmPresentation(it) }
    }

    private fun VoicePcmCue.sameSource(other: VoicePcmCue): Boolean =
        streamStart == other.streamStart &&
            segment == other.segment &&
            startByte == other.startByte &&
            endByte == other.endByte &&
            text == other.text

    private fun VoicePcmCue.follows(other: VoicePcmCue): Boolean =
        frame >= other.endFrame &&
            (
                streamStart > other.streamStart ||
                    streamStart == other.streamStart &&
                    (segment > other.segment || segment == other.segment && startByte >= other.endByte)
                )

    /** Retain the active cue during a pause/refill so the renderer can freeze the same word. */
    @Synchronized fun active(): VoicePcmCue? = current
}
