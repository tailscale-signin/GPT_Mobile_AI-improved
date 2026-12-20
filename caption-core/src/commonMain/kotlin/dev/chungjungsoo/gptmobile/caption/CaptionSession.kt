package dev.chungjungsoo.gptmobile.caption

/**
 * Single deterministic caption owner. The host serializes calls; this core creates no threads,
 * audio, timers or playback requests. Only present() can select a different live word.
 */
class CaptionSession(
    val identity: CaptionIdentity,
    val sampleRate: Int,
    private val maxCues: Int = 4_096,
    private val maxSourceCharacters: Int = 65_536,
    private val maxSegments: Int = 128,
    private val maximumClockUncertaintyMs: Int = 40,
    allowDisplayHints: Boolean = false
) {
    private data class Source(val text: String, val revision: Long, val lengths: Map<Long, Int>)
    private data class Committed(val cue: CaptionCue, val timely: Boolean, val late: Boolean)

    private val sources = linkedMapOf<Int, Source>()
    private val words = mutableListOf<Committed>()
    private val phrases = mutableListOf<CaptionCue>()
    private val candidates = linkedMapOf<String, CaptionCue>()
    private val replayOnly = linkedMapOf<String, CaptionCue>()
    private val invalidated = linkedSetOf<String>()
    private val displayed = mutableSetOf<String>()
    private val hints = if (allowDisplayHints) CaptionDisplayHints(maxCues, sampleRate) else null
    private var lastEstimated: CaptionCue? = null
    private var previousPhraseHead = 0L
    private var finalized = 0L
    private var sourceEndedAt: Long? = null
    private var retired = false
    private var playbackFinished = false
    private var retiredSegmentThrough = -1
    private var clock: CaptionClockSnapshot? = null
    private var counters = CaptionDiagnostics()
    private var rendered = CaptionSnapshot(identity)

    init {
        require(sampleRate > 0 && maxCues in 16..65_536 && maxSourceCharacters > 0 && maxSegments > 0)
        require(maximumClockUncertaintyMs in 0..250)
    }

    val snapshot: CaptionSnapshot get() = rendered.copy(diagnostics = counters)
    val finalizedFrame: Long get() = finalized

    /** A source revision can append text, but cannot alter text already bound to generated PCM. */
    fun updateSource(identity: CaptionIdentity, segment: Int, text: String, revision: Long = 0): Boolean {
        if (!owns(identity)) return false
        val previous = sources[segment]
        if (segment <= retiredSegmentThrough ||
            revision < 0 ||
            text.length > maxSourceCharacters ||
            previous != null &&
            (revision < previous.revision || !text.startsWith(previous.text))
        ) {
            return rejectTiming()
        }
        while ((previous == null && sources.size >= maxSegments || sourceCharacters() - (previous?.text?.length ?: 0) + text.length > maxSourceCharacters) &&
            retireCompletedSource(segment)
        ) {
            // Retire only independently completed source/audio associations, never a future source.
        }
        if (previous == null &&
            sources.size >= maxSegments ||
            sourceCharacters() - (previous?.text?.length ?: 0) + text.length > maxSourceCharacters
        ) {
            return rejectTiming()
        }
        val lengths = previous?.lengths.orEmpty().toMutableMap()
        lengths[revision] = text.length
        // Revision identities are bounded separately from append-only text length.
        while (lengths.size > 32) lengths.remove(lengths.keys.first())
        sources[segment] = Source(text, revision, lengths)
        if (rendered.segment == -1 || rendered.segment == segment) {
            rendered = rendered.copy(segment = segment, text = text)
        }
        return true
    }

    /** The host records only frames whose time-changing transforms have actually completed. */
    fun finalizedThrough(identity: CaptionIdentity, endFrame: Long): Boolean {
        if (!owns(identity)) return false
        if (endFrame < finalized || sourceEndedAt?.let { endFrame > it } == true) return rejectTiming()
        finalized = endFrame
        return true
    }

    /** Source EOS is not playback completion. The final output frame must still be presented. */
    fun finishInput(identity: CaptionIdentity, finalFrame: Long): Boolean {
        if (!owns(identity)) return false
        if (finalFrame != finalized || sourceEndedAt?.let { it != finalFrame } == true) return rejectTiming()
        sourceEndedAt = finalFrame
        return true
    }

    /** Advisory hints have no authority to commit acoustic words or advance the caption clock. */
    fun offerDisplayHints(identity: CaptionIdentity, cues: List<CaptionCue>, openTail: Boolean = false): Int {
        val display = hints ?: return 0
        if (!owns(identity) || playbackFinished || cues.size > maxCues) return 0
        val elapsed = clock?.lowerFrame ?: 0L
        var accepted = 0
        for ((index, cue) in cues.withIndex()) {
            if (!valid(cue, finalized)) continue
            val text = sources[cue.segment]?.text ?: continue
            if (display.append(cue, text, openTail && index == cues.lastIndex, elapsed, clock?.upperFrame ?: 0L)) accepted++
        }
        return accepted
    }

    fun offer(
        identity: CaptionIdentity,
        cues: List<CaptionCue>,
        analyzedThroughFrame: Long,
        stableThroughFrame: Long
    ): CaptionOfferResult {
        if (!owns(identity)) return CaptionOfferResult(rejected = cues.size)
        if (cues.size > maxCues || analyzedThroughFrame !in 0..finalized || stableThroughFrame !in 0..analyzedThroughFrame) {
            rejectTiming()
            return CaptionOfferResult(rejected = cues.size)
        }
        var accepted = 0
        var pending = 0
        var late = 0
        var rejected = 0
        var conflicts = 0
        val incomingIds = cues.mapTo(mutableSetOf()) { it.id }
        val readyCandidates = candidates.values.filter { it.id !in incomingIds && it.endFrameExclusive <= stableThroughFrame }
        for (cue in (cues + readyCandidates).sortedWith(compareBy(CaptionCue::startFrame, CaptionCue::segment, CaptionCue::startChar, CaptionCue::id))) {
            if (!valid(cue, analyzedThroughFrame)) {
                rejected++
                rejectTiming()
                continue
            }
            if (cue.provenance == CaptionProvenance.SDK_ESTIMATE || cue.provenance == CaptionProvenance.MODEL_DURATION) {
                // Such metadata may help a provider search, but cannot become live word evidence.
                counters = counters.copy(rejectedEstimates = counters.rejectedEstimates + 1)
                rejected++
                continue
            }
            if (cue.provenance == CaptionProvenance.PHRASE) {
                if (offerPhrase(cue)) accepted++ else rejected++
                continue
            }
            val existing = words.firstOrNull { it.cue.id == cue.id }
            if (existing != null) {
                if (sameInterval(existing.cue, cue)) continue
                if (cue.revision > existing.cue.revision) {
                    invalidate(cue.id)
                    counters = counters.copy(conflictingCues = counters.conflictingCues + 1)
                    conflicts++
                } else {
                    rejected++
                }
                continue
            }
            if (cue.id in invalidated) {
                rejected++
                continue
            }
            val archived = replayOnly[cue.id]
            if (archived != null) {
                if (sameInterval(archived, cue)) continue
                if (cue.revision > archived.revision) {
                    invalidate(cue.id)
                    replayOnly.remove(cue.id)
                    counters = counters.copy(conflictingCues = counters.conflictingCues + 1)
                    conflicts++
                } else {
                    rejected++
                }
                continue
            }
            val prior = candidates[cue.id]
            if (prior != null && cue.revision < prior.revision) {
                rejected++
                continue
            }
            candidates[cue.id] = cue
            if (cue.endFrameExclusive > stableThroughFrame) {
                pending++
                continue
            }
            candidates.remove(cue.id)
            val observed = clock
            if (observed != null && cue.endFrameExclusive <= observed.lowerFrame) {
                retainReplay(cue)
                counters = counters.copy(lateAlignmentWords = counters.lateAlignmentWords + 1, expiredAlignmentWords = counters.expiredAlignmentWords + 1)
                late++
                continue
            }
            if (words.any { it.cue.id !in invalidated && intervalsOverlap(it.cue, cue) }) {
                counters = counters.copy(conflictingCues = counters.conflictingCues + 1)
                conflicts++
                continue
            }
            val timely = observed == null || cue.startFrame > observed.upperFrame
            words.add(Committed(cue, timely, !timely))
            words.sortWith(compareBy({ it.cue.startFrame }, { it.cue.id }))
            counters = counters.copy(
                acceptedWords = counters.acceptedWords + 1,
                preOnsetWords = counters.preOnsetWords + if (timely) 1 else 0,
                lateAlignmentWords = counters.lateAlignmentWords + if (timely) 0 else 1
            )
            accepted++
            if (!timely) late++
        }
        trim()
        return CaptionOfferResult(accepted, pending, late, rejected, conflicts)
    }

    /** A display refresh selects the current interval directly; missed intervals are never replayed. */
    fun present(observation: CaptionClockSnapshot, approximatePhraseFrame: Long? = null): CaptionSnapshot {
        if (!owns(observation.identity)) return snapshot
        if (playbackFinished) return snapshot
        val previous = clock
        if (previous != null &&
            (
                observation.observedAtNanos < previous.observedAtNanos ||
                    observation.clockEpoch < previous.clockEpoch ||
                    observation.routeEpoch < previous.routeEpoch
                )
        ) {
            rejectTiming()
            return snapshot
        }
        if (!valid(observation)) {
            rejectTiming()
            return withdraw(observation, CaptionClockQuality.INVALID)
        }
        if (previous != null &&
            observation.clockEpoch == previous.clockEpoch &&
            observation.routeEpoch == previous.routeEpoch &&
            observation.presentedFrame < previous.presentedFrame
        ) {
            rejectTiming()
            return withdraw(observation, CaptionClockQuality.INVALID)
        }
        val epochChanged = previous != null &&
            (observation.clockEpoch != previous.clockEpoch || observation.routeEpoch != previous.routeEpoch)
        if (epochChanged) {
            counters = counters.copy(clockReacquisitions = counters.clockReacquisitions + 1)
            previousPhraseHead = 0L
            lastEstimated = null
        }
        clock = observation
        val transport = when {
            observation.terminal && sourceEndedAt != null && observation.presentedFrame >= sourceEndedAt!! -> CaptionTransport.FINISHED
            else -> observation.transport
        }
        if (transport == CaptionTransport.CANCELLED || transport == CaptionTransport.FAILED) {
            retired = true
            rendered = base(observation, transport).copy(precision = CaptionPrecision.TEXT_ONLY)
            clearWork()
            return snapshot
        }
        if (transport == CaptionTransport.FINISHED) {
            // Host completion can clear emphasis even on a route without a precise clock.
            // It never manufactures a word boundary or improves timing qualification.
            rendered = base(observation, transport).copy(
                completedWordRange = rendered.wordRange?.takeIf { rendered.precision == CaptionPrecision.WORD_ALIGNED } ?: rendered.completedWordRange,
                precision = CaptionPrecision.TEXT_ONLY
            )
            playbackFinished = true
            hints?.clear()
            lastEstimated = null
            return snapshot
        }
        if ((transport == CaptionTransport.PAUSED || transport == CaptionTransport.BUFFERING) &&
            rendered.precision == CaptionPrecision.WORD_ALIGNED &&
            rendered.wordRange != null &&
            rendered.cueId !in invalidated &&
            (previous == null || observation.routeEpoch == previous.routeEpoch)
        ) {
            rendered = rendered.copy(
                heldLastWord = true,
                lateReacquisition = false,
                presentedFrame = observation.presentedFrame,
                observedAtNanos = observation.observedAtNanos,
                clockQuality = observation.quality,
                clockEpoch = observation.clockEpoch,
                routeEpoch = observation.routeEpoch,
                transport = transport
            )
            return snapshot
        }
        val precise = observation.quality == CaptionClockQuality.TIMESTAMP_LOCKED &&
            observation.uncertaintyFrames <= sampleRate.toLong() * maximumClockUncertaintyMs / 1_000
        if (!precise) {
            if (hints != null &&
                observation.quality == CaptionClockQuality.HEAD_APPROXIMATE &&
                (transport == CaptionTransport.PLAYING || transport == CaptionTransport.DRAINING) &&
                approximatePhraseFrame != null &&
                approximatePhraseFrame in 1..observation.acceptedFrame &&
                approximatePhraseFrame >= previousPhraseHead
            ) {
                previousPhraseHead = approximatePhraseFrame
                val phrase = approximatePhrase(approximatePhraseFrame)
                if (phrase != null) {
                    rendered = base(observation, transport, phrase.first).copy(
                        phraseRange = phrase.second,
                        precision = CaptionPrecision.PHRASE_ONLY
                    )
                    return snapshot
                }
            }
            return withdraw(observation)
        }
        val position = observation.lowerFrame
        val current = words.lastOrNull { it.cue.id !in invalidated && it.cue.startFrame <= position }
        val phrase = phrases.lastOrNull { it.startFrame <= position && observation.presentedFrame < it.endFrameExclusive }
        val estimate = if (observation.playing &&
            (transport == CaptionTransport.PLAYING || transport == CaptionTransport.DRAINING) &&
            observation.presentedFrame > 0
        ) {
            hints?.wordAt(position)?.takeIf { hint ->
                observation.presentedFrame < hint.endFrameExclusive &&
                    (phrase == null || phrase.segment == hint.segment && hint.startChar >= phrase.startChar && hint.endCharExclusive <= phrase.endCharExclusive) &&
                    !conflictsWithAlignment(hint, position)
            }
        } else {
            null
        }
        if (current != null) {
            val cue = current.cue
            val active = observation.presentedFrame < cue.endFrameExclusive
            val hold = !active && estimate == null && (!current.late || cue.id in displayed) && canHold(cue, phrase)
            if (active || hold) {
                // A faster estimate may already have exposed a later word. Leave
                // the transcript visible until the audio catches up or re-locks.
                if (lastEstimated?.let { before(cue, it) } == true) return withdraw(observation)
                val skipped = words.count {
                    it.cue.id !in displayed &&
                        it.cue.id !in invalidated &&
                        it.cue.endFrameExclusive <= position &&
                        it.cue.id != cue.id
                }
                counters = counters.copy(skippedHistoricalWords = counters.skippedHistoricalWords + skipped)
                words.filter { it.cue.endFrameExclusive <= position }.forEach { displayed.add(it.cue.id) }
                val first = displayed.add(cue.id)
                rendered = base(observation, transport, cue.segment).copy(
                    wordRange = cue.range,
                    precision = CaptionPrecision.WORD_ALIGNED,
                    heldLastWord = hold,
                    completedWordRange = cue.range.takeIf { hold },
                    lateReacquisition = current.late && first,
                    wordStartFrame = cue.startFrame,
                    wordEndFrameExclusive = cue.endFrameExclusive,
                    cueId = cue.id
                )
                trim()
                return snapshot
            }
        }
        if (estimate != null && lastEstimated?.let { before(estimate, it) } != true) {
            lastEstimated = estimate
            rendered = base(observation, transport, estimate.segment).copy(
                wordRange = estimate.range,
                precision = CaptionPrecision.ESTIMATED_WORD,
                wordStartFrame = estimate.startFrame,
                wordEndFrameExclusive = estimate.endFrameExclusive,
                cueId = estimate.id
            )
            return snapshot
        }
        rendered = base(observation, transport, phrase?.segment).copy(
            phraseRange = phrase?.range,
            precision = if (phrase != null) CaptionPrecision.PHRASE_ONLY else CaptionPrecision.TEXT_ONLY
        )
        trim()
        return snapshot
    }

    fun cancel(identity: CaptionIdentity): CaptionSnapshot {
        if (!owns(identity)) return snapshot
        retired = true
        clearWork()
        rendered = rendered.copy(
            wordRange = null,
            phraseRange = null,
            completedWordRange = null,
            precision = CaptionPrecision.TEXT_ONLY,
            transport = CaptionTransport.CANCELLED,
            heldLastWord = false,
            lateReacquisition = false,
            cueId = null
        )
        return snapshot
    }

    /** Metadata can be attached only to the host's independently verified exact-audio artifact. */
    fun replayCues(): List<CaptionCue> = (words.map { it.cue }.filter { it.id !in invalidated } + replayOnly.values)
        .distinctBy { it.id }.sortedBy { it.startFrame }.take(maxCues)

    private fun before(first: CaptionCue, second: CaptionCue): Boolean =
        first.segment < second.segment || first.segment == second.segment && first.endCharExclusive <= second.startChar

    private fun conflictsWithAlignment(hint: CaptionCue, frame: Long): Boolean = words.any {
        it.cue.id !in invalidated &&
            if (it.cue.startFrame <= frame) !before(it.cue, hint) else !before(hint, it.cue)
    }

    /** Coarse head motion may follow a mapped phrase but cannot qualify individual word timing. */
    private fun approximatePhrase(frame: Long): Pair<Int, IntRange>? {
        val display = hints ?: return null
        phrases.lastOrNull { frame in it.startFrame until it.endFrameExclusive }?.let { return it.segment to it.range }
        val index = words.indexOfLast { it.cue.startFrame <= frame && it.cue.id !in invalidated }
        val anchor = words.getOrNull(index)?.cue
        if (anchor != null) {
            val text = sources[anchor.segment]?.text ?: return null
            val next = words.getOrNull(index + 1)?.cue
            if (frame < anchor.endFrameExclusive || next != null && next.id !in invalidated && display.adjacent(anchor, next, text)) {
                var start: CaptionCue = anchor
                for (i in index - 1 downTo maxOf(0, index - 3)) {
                    val prior = words[i].cue
                    if (prior.id in invalidated || !display.adjacent(prior, start, text)) break
                    start = prior
                }
                return anchor.segment to (start.startChar until anchor.endCharExclusive)
            }
        }
        return display.phraseAt(frame)
    }

    private fun offerPhrase(cue: CaptionCue): Boolean {
        val index = phrases.indexOfFirst { it.id == cue.id }
        if (index >= 0) {
            val previous = phrases[index]
            if (sameInterval(previous, cue)) return true
            // A provisional exact phrase may grow only at its tail, never shift its onset/source.
            if (cue.segment != previous.segment ||
                cue.startChar != previous.startChar ||
                cue.endCharExclusive != previous.endCharExclusive ||
                cue.startFrame != previous.startFrame ||
                cue.endFrameExclusive < previous.endFrameExclusive ||
                cue.revision < previous.revision
            ) {
                return rejectTiming()
            }
            phrases[index] = cue
        } else {
            phrases.add(cue)
        }
        phrases.sortWith(compareBy(CaptionCue::startFrame, CaptionCue::id))
        return true
    }

    private fun valid(cue: CaptionCue, analyzedThrough: Long): Boolean {
        val source = sources[cue.segment] ?: return false
        val sourceLength = source.lengths[cue.sourceRevision] ?: return false
        return cue.id.isNotBlank() &&
            cue.id.length <= 256 &&
            cue.revision >= 0 &&
            cue.startFrame >= 0 &&
            cue.endFrameExclusive > cue.startFrame &&
            cue.endFrameExclusive <= analyzedThrough &&
            cue.startChar >= 0 &&
            cue.endCharExclusive > cue.startChar &&
            cue.endCharExclusive <= sourceLength &&
            boundary(source.text, cue.startChar) &&
            boundary(source.text, cue.endCharExclusive)
    }

    private fun valid(value: CaptionClockSnapshot): Boolean = value.presentedFrame >= 0 &&
        value.acceptedFrame in value.presentedFrame..finalized &&
        value.uncertaintyFrames >= 0 &&
        value.clockEpoch >= 0 &&
        value.routeEpoch >= 0

    private fun boundary(text: String, offset: Int): Boolean = offset == 0 ||
        offset == text.length ||
        !(text[offset - 1].isHighSurrogate() && text[offset].isLowSurrogate())

    private fun canHold(cue: CaptionCue, phrase: CaptionCue?): Boolean {
        if (phrase != null && (phrase.segment != cue.segment || cue.endCharExclusive <= phrase.startChar)) return false
        val source = sources[cue.segment]?.text ?: return false
        val next = words.firstOrNull { it.cue.id !in invalidated && it.cue.startFrame >= cue.endFrameExclusive }
        if (next != null && next.cue.segment == cue.segment) {
            // Several spoken words may expand one displayed token (numbers or initialisms).
            // Distinct acoustic identities can keep that exact visual token held between them.
            if (next.cue.range == cue.range) return true
            if (next.cue.startChar < cue.endCharExclusive) return false
            return source.substring(cue.endCharExclusive, next.cue.startChar).none { it.isLetterOrDigit() }
        }
        return source.substring(cue.endCharExclusive).none { it.isLetterOrDigit() }
    }

    private fun base(value: CaptionClockSnapshot, transport: CaptionTransport, segment: Int? = null): CaptionSnapshot {
        val selected = segment ?: rendered.segment.takeIf { it in sources } ?: sources.keys.firstOrNull() ?: -1
        return CaptionSnapshot(
            identity = identity,
            segment = selected,
            text = sources[selected]?.text.orEmpty(),
            clockQuality = value.quality,
            clockEpoch = value.clockEpoch,
            routeEpoch = value.routeEpoch,
            presentedFrame = value.presentedFrame,
            observedAtNanos = value.observedAtNanos,
            transport = transport
        )
    }

    private fun withdraw(value: CaptionClockSnapshot, quality: CaptionClockQuality = value.quality): CaptionSnapshot {
        rendered = base(value, value.transport).copy(
            precision = CaptionPrecision.REACQUIRING,
            clockQuality = quality
        )
        return snapshot
    }

    private fun owns(value: CaptionIdentity): Boolean {
        if (!retired && value == identity) return true
        counters = counters.copy(rejectedEvents = counters.rejectedEvents + 1)
        return false
    }

    private fun rejectTiming(): Boolean {
        counters = counters.copy(rejectedTiming = counters.rejectedTiming + 1)
        return false
    }

    private fun sameInterval(left: CaptionCue, right: CaptionCue): Boolean = left.segment == right.segment &&
        left.startChar == right.startChar &&
        left.endCharExclusive == right.endCharExclusive &&
        left.startFrame == right.startFrame &&
        left.endFrameExclusive == right.endFrameExclusive &&
        left.provenance == right.provenance

    private fun intervalsOverlap(left: CaptionCue, right: CaptionCue): Boolean =
        left.startFrame < right.endFrameExclusive && right.startFrame < left.endFrameExclusive

    private fun retainReplay(cue: CaptionCue) {
        if (cue.id in invalidated) return
        replayOnly[cue.id] = cue
        while (replayOnly.size > maxCues) replayOnly.remove(replayOnly.keys.first())
    }

    private fun invalidate(id: String) {
        invalidated.add(id)
        while (invalidated.size > maxCues) invalidated.remove(invalidated.first())
    }

    private fun sourceCharacters(): Long = sources.values.sumOf { it.text.length.toLong() }

    private fun retireCompletedSource(updatingSegment: Int): Boolean {
        val position = clock?.lowerFrame ?: return false
        val authoritativeSegment = rendered.segment.takeIf {
            rendered.clockQuality == CaptionClockQuality.TIMESTAMP_LOCKED &&
                rendered.precision in setOf(CaptionPrecision.WORD_ALIGNED, CaptionPrecision.PHRASE_ONLY)
        }
        val segment = sources.keys.sorted().firstOrNull { candidate ->
            candidate != rendered.segment &&
                candidate != updatingSegment &&
                candidates.values.none { it.segment == candidate } &&
                (
                    words.any { it.cue.segment == candidate } ||
                        phrases.any { it.segment == candidate } ||
                        authoritativeSegment?.let { candidate < it } == true
                    ) &&
                words.none { it.cue.segment == candidate && it.cue.endFrameExclusive > position } &&
                phrases.none { it.segment == candidate && it.endFrameExclusive > position }
        } ?: return false
        // Segment indices are source order. Retiring a later segment must not let a delayed
        // earlier callback recreate a source that no longer has an authoritative audio owner.
        if (sources.keys.any { it < segment }) return false
        val removed = words.filter { it.cue.segment == segment }
        removed.forEach { retainReplay(it.cue) }
        words.removeAll(removed.toSet())
        removed.forEach {
            displayed.remove(it.cue.id)
            invalidated.remove(it.cue.id)
        }
        phrases.removeAll { it.segment == segment }
        hints?.retireThrough(segment)
        sources.remove(segment)
        retiredSegmentThrough = maxOf(retiredSegmentThrough, segment)
        counters = counters.copy(evictedCues = counters.evictedCues + removed.size)
        return true
    }

    private fun trim() {
        while (candidates.size > maxCues) {
            candidates.remove(candidates.keys.first())
            counters = counters.copy(evictedCues = counters.evictedCues + 1)
        }
        while (words.size > maxCues) {
            val past = words.indexOfFirst { it.cue.endFrameExclusive < (clock?.lowerFrame ?: 0) && it.cue.id != rendered.cueId }
            if (past < 0) {
                words.removeAt(words.lastIndex)
            } else {
                val removed = words.removeAt(past)
                retainReplay(removed.cue)
                displayed.remove(removed.cue.id)
                invalidated.remove(removed.cue.id)
            }
            counters = counters.copy(evictedCues = counters.evictedCues + 1)
        }
        while (phrases.size > maxCues) phrases.removeAt(0)
    }

    private fun clearWork() {
        hints?.clear()
        lastEstimated = null
        candidates.clear()
        words.clear()
        phrases.clear()
        replayOnly.clear()
        invalidated.clear()
        displayed.clear()
        sources.clear()
    }
}
