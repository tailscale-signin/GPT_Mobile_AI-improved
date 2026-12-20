package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionClockSnapshot
import dev.chungjungsoo.gptmobile.caption.CaptionCue
import dev.chungjungsoo.gptmobile.caption.CaptionDiagnostics
import dev.chungjungsoo.gptmobile.caption.CaptionIdentity
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.caption.CaptionProvenance
import dev.chungjungsoo.gptmobile.caption.CaptionSession
import dev.chungjungsoo.gptmobile.caption.CaptionSnapshot
import dev.chungjungsoo.gptmobile.caption.CaptionTransport

/** SDK search hints cannot mutate the strict PCM/source cue state or abort speech. */
internal fun VoicePcmChunk.forPocketCaptionPlayback(): VoicePcmChunk =
    if (wordCues.any { it.provenance == VoiceWordCueProvenance.ESTIMATED }) {
        copy(wordCues = wordCues.filterNot { it.provenance == VoiceWordCueProvenance.ESTIMATED })
    } else {
        this
    }

/**
 * First-party caption plugin adapter. All coordinates have already passed source projection,
 * tempo and pause trimming. It owns no audio controls, threads, microphone or synthesis calls.
 */
internal class PocketCaptionSync(playbackId: String, private val sampleRate: Int = VOICE_PCM_SAMPLE_RATE) {
    private val identity = CaptionIdentity(playbackId, playbackId)
    private val session = CaptionSession(identity, sampleRate, allowDisplayHints = true)
    private var finalizedFrames = 0L
    private var retired = false
    private var inputFinished = false
    private var displayHintSeen = false
    private var previousDelayFrames: Long? = null
    private var calibrationEpoch = 0L
    private data class CalibratedTail(val observedAtNanos: Long, val clockEpoch: Long, val routeEpoch: Long, val uncertaintyFrames: Long)
    private var calibratedTail: CalibratedTail? = null

    @Synchronized fun streamStart(): Long = finalizedFrames

    @Synchronized fun source(segment: Int, text: String): Boolean =
        !retired && session.updateSource(identity, segment, text)

    /**
     * Map only against finalized PCM. Invalid SDK hints never enter the strict audio validator,
     * the alignment history, replay metadata or playback receipts. A packet with no hints leaves
     * all previous intervals intact. The caller holds the stream lock while reading trim history.
     */
    fun displayHints(
        stream: VoiceStreamPause,
        streamStart: Long,
        chunk: VoicePcmChunk,
        project: (VoiceStreamCue) -> VoiceReplyStreamCaption?
    ) {
        if (chunk.wordCues.size > VoiceStreamFrames.MAX_CUES + 1) return
        for (hint in chunk.wordCues) {
            val cue = stream.displayHint(hint) ?: continue
            val mapped = project(cue) ?: continue
            if (mapped.cue.range.isEmpty() || mapped.cue.range.first < 0 || mapped.cue.range.last >= mapped.text.length) continue
            offerHint(streamStart, mapped)
        }
    }

    @Synchronized private fun offerHint(streamStart: Long, mapped: VoiceReplyStreamCaption) {
        if (retired || inputFinished || streamStart !in 0..finalizedFrames || mapped.cue.endFrame > finalizedFrames - streamStart) return
        if (session.offerDisplayHints(identity, listOf(candidate(mapped.segment, streamStart, mapped.cue)), openTail = !mapped.cue.finalEnd) > 0) {
            displayHintSeen = true
        }
    }

    @Synchronized fun hasDisplayHint(): Boolean = displayHintSeen && !retired

    @Synchronized fun phrase(streamStart: Long, mapped: VoiceReplyStreamCaption) {
        if (retired || inputFinished || streamStart !in 0..finalizedFrames) return
        val cue = mapped.cue
        if (cue.provenance != VoiceWordCueProvenance.SYNTHESIS_SEGMENT || cue.endFrame > finalizedFrames - streamStart) return
        session.offer(identity, listOf(candidate(mapped.segment, streamStart, cue)), finalizedFrames, finalizedFrames)
    }

    /** Final PCM is registered before acoustic work may publish metadata for it. */
    @Synchronized fun append(segment: Int, text: String, streamStart: Long, cues: List<VoiceStreamCue>, frames: Int) {
        if (retired) return
        require(!inputFinished && streamStart in 0..finalizedFrames && frames >= 0)
        require(finalizedFrames <= VoiceIncrementalStreamLimits.MAX_FRAMES - frames)
        finalizedFrames += frames
        check(session.finalizedThrough(identity, finalizedFrames))
        if (text.isNotEmpty()) session.updateSource(identity, segment, text)
        val candidates = cues.filter { it.finalEnd || it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT }
            .mapNotNull { cue ->
                if (cue.range.isEmpty() ||
                    cue.range.first < 0 ||
                    cue.range.last >= text.length ||
                    cue.startFrame < 0 ||
                    cue.endFrame <= cue.startFrame ||
                    cue.endFrame > finalizedFrames - streamStart
                ) {
                    return@mapNotNull null
                }
                candidate(segment, streamStart, cue)
            }
        if (candidates.isNotEmpty()) session.offer(identity, candidates, finalizedFrames, finalizedFrames)
    }

    /** Revisions are metadata only. Completed late words cannot become a live animation queue. */
    @Synchronized fun align(streamStart: Long, cues: List<VoicePcmCue>, replayed: Boolean): VoiceCaptionReplacementObservation? {
        if (retired || streamStart !in 0..finalizedFrames || cues.isEmpty() || cues.size > VoiceStreamFrames.MAX_CUES) return null
        var previousFrame = streamStart
        var previousByte = -1
        for (cue in cues) {
            if (cue.streamStart != streamStart ||
                cue.startByte < previousByte ||
                cue.endByte <= cue.startByte ||
                cue.frame < previousFrame ||
                cue.endFrame <= cue.frame ||
                cue.endFrame > finalizedFrames ||
                cue.range.isEmpty() ||
                cue.range.first < 0 ||
                cue.range.last >= cue.text.length ||
                cue.provenance !in ACOUSTIC
            ) {
                return null
            }
            previousFrame = cue.endFrame
            previousByte = cue.endByte
        }
        val before = session.snapshot
        for (cue in cues) if (!session.updateSource(identity, cue.segment, cue.text)) return null
        val offered = session.offer(
            identity,
            cues.map { cue ->
                CaptionCue(
                    cueId(streamStart, cue.segment, cue.range, CaptionProvenance.ACOUSTIC_ALIGNMENT, cue.startByte, cue.endByte),
                    cue.segment,
                    cue.range.first,
                    cue.range.last + 1,
                    cue.frame,
                    cue.endFrame,
                    CaptionProvenance.ACOUSTIC_ALIGNMENT,
                    // An exact-PCM cache can contribute missing cues but never replace live evidence.
                    revision = if (replayed) 0 else 1
                )
            },
            finalizedFrames,
            finalizedFrames
        )
        val after = session.snapshot
        val expired = (after.diagnostics.expiredAlignmentWords - before.diagnostics.expiredAlignmentWords).toInt()
        return VoiceCaptionReplacementObservation(
            before.presentedFrame,
            cues.size,
            offered.accepted,
            expired,
            offered.rejected + offered.conflicts,
            offered.late,
            0,
            null,
            null
        )
    }

    @Synchronized fun present(
        position: VoicePlaybackPosition,
        acceptedFrames: Long,
        observedAtNanos: Long,
        routeEpoch: Long,
        transport: CaptionTransport,
        terminal: Boolean,
        offsetMs: Int = 0
    ): CaptionSnapshot {
        if (retired) return session.snapshot
        val accepted = acceptedFrames.coerceIn(0, finalizedFrames)
        val raw = position.captionFrames.coerceIn(0, accepted)
        // A route offset is a constant presentation adjustment, never a tempo correction.
        // Pocket does not allow an ahead offset to enter audio that has not been presented.
        val delayFrames = offsetMs.coerceIn(0, 500).toLong() * sampleRate / 1_000
        if (previousDelayFrames != null && previousDelayFrames != delayFrames) {
            calibrationEpoch++
            calibratedTail = null
        }
        previousDelayFrames = delayFrames
        if (calibratedTail?.let { it.clockEpoch != position.clockEpoch || it.routeEpoch != routeEpoch } == true ||
            transport !in setOf(CaptionTransport.PLAYING, CaptionTransport.DRAINING) ||
            position.quality in setOf(CaptionClockQuality.INVALID, CaptionClockQuality.HEAD_APPROXIMATE, CaptionClockQuality.ACQUIRING)
        ) {
            calibratedTail = null
        }
        if (calibratedTail == null &&
            delayFrames > 0 &&
            inputFinished &&
            raw >= finalizedFrames &&
            accepted >= finalizedFrames &&
            transport == CaptionTransport.DRAINING &&
            position.quality == CaptionClockQuality.TIMESTAMP_LOCKED
        ) {
            calibratedTail = CalibratedTail(observedAtNanos, position.clockEpoch, routeEpoch, position.uncertaintyFrames)
        }
        // The calibrated device tail is part of this single observed clock. It
        // exists only after a trusted final frame, lasts at most the chosen delay,
        // advances at 1x final-PCM rate and cannot enter unpresented/generated audio.
        val tail = calibratedTail?.takeIf { observedAtNanos >= it.observedAtNanos && raw >= finalizedFrames }
        val tailFrames = tail?.let { ((observedAtNanos - it.observedAtNanos).coerceAtMost(500_000_000L) * sampleRate / 1_000_000_000L).coerceAtMost(delayFrames) } ?: 0
        val displayed = (raw - delayFrames + tailFrames).coerceIn(0, accepted)
        val completed = terminal && position.frames >= finalizedFrames && accepted >= finalizedFrames && inputFinished
        val calibrated = tail != null && tailFrames < delayFrames
        val approximate = if (!completed &&
            position.presenting &&
            position.quality == CaptionClockQuality.HEAD_APPROXIMATE &&
            transport in setOf(CaptionTransport.PLAYING, CaptionTransport.DRAINING)
        ) {
            (position.phraseFrames.coerceIn(0, accepted) - delayFrames).coerceAtLeast(0)
        } else {
            null
        }
        return session.present(
            CaptionClockSnapshot(
                identity,
                if (completed) finalizedFrames else displayed,
                accepted,
                observedAtNanos,
                (position.captionPresenting || calibrated) && transport in setOf(CaptionTransport.PLAYING, CaptionTransport.DRAINING),
                if (calibrated) CaptionClockQuality.TIMESTAMP_LOCKED else position.quality,
                if (calibrated) requireNotNull(tail).uncertaintyFrames + sampleRate / 1_000 else position.uncertaintyFrames,
                position.clockEpoch + calibrationEpoch,
                routeEpoch,
                completed,
                if (completed) CaptionTransport.FINISHED else transport
            ),
            approximatePhraseFrame = approximate
        )
    }

    @Synchronized fun finishInput() {
        if (retired || inputFinished) return
        inputFinished = session.finishInput(identity, finalizedFrames)
    }

    @Synchronized fun diagnostics(): CaptionDiagnostics = session.snapshot.diagnostics

    @Synchronized fun snapshot(): CaptionSnapshot = session.snapshot

    @Synchronized fun metrics(writtenFrames: Long): VoiceCaptionSyncMetrics = session.snapshot.let {
        VoiceCaptionSyncMetrics(
            VERSION,
            it.precision,
            it.clockQuality,
            finalizedFrames,
            writtenFrames.coerceIn(0, finalizedFrames),
            it.presentedFrame.coerceIn(0, writtenFrames.coerceIn(0, finalizedFrames)),
            it.diagnostics
        )
    }

    @Synchronized fun cancel() {
        if (retired) return
        retired = true
        session.cancel(identity)
    }

    private fun candidate(segment: Int, streamStart: Long, cue: VoiceStreamCue): CaptionCue {
        val provenance = when (cue.provenance) {
            VoiceWordCueProvenance.FORCED_ALIGNMENT, VoiceWordCueProvenance.ASR_ALIGNMENT -> CaptionProvenance.ACOUSTIC_ALIGNMENT
            VoiceWordCueProvenance.SYNTHESIS_SEGMENT -> CaptionProvenance.PHRASE
            VoiceWordCueProvenance.NATIVE_DURATION -> CaptionProvenance.MODEL_DURATION
            VoiceWordCueProvenance.ESTIMATED -> CaptionProvenance.SDK_ESTIMATE
        }
        return CaptionCue(
            cueId(streamStart, segment, cue.range, provenance, cue.startByte, cue.endByte),
            segment,
            cue.range.first,
            cue.range.last + 1,
            streamStart + cue.startFrame,
            streamStart + cue.endFrame,
            provenance,
            cue.revision.toLong()
        )
    }

    private fun cueId(streamStart: Long, segment: Int, range: IntRange, provenance: CaptionProvenance, startByte: Int, endByte: Int): String =
        "$streamStart:$segment:${range.first}:${range.last}:$startByte:$endByte:$provenance"

    companion object {
        const val PLUGIN_ID = "pocket-caption-sync"
        const val VERSION = 1
        private val ACOUSTIC = setOf(VoiceWordCueProvenance.FORCED_ALIGNMENT, VoiceWordCueProvenance.ASR_ALIGNMENT)
    }
}

/** Existing callback transport, with precision kept explicit through the UI source projection. */
internal fun CaptionSnapshot.voiceTiming(sampleRate: Int, acceptedFrames: Long, rawPresentedFrame: Long = presentedFrame): Pair<VoicePcmCue, VoiceCaptionTiming>? {
    if (segment < 0 || text.isEmpty()) return null
    val estimated = precision == CaptionPrecision.ESTIMATED_WORD
    val active = wordRange.takeIf { (precision == CaptionPrecision.WORD_ALIGNED || estimated) && !heldLastWord }
    val phrase = phraseRange.takeIf { precision == CaptionPrecision.PHRASE_ONLY }
    val range = active ?: phrase ?: IntRange.EMPTY
    val start = wordStartFrame ?: presentedFrame
    val end = wordEndFrameExclusive ?: start
    val provenance = when (precision) {
        CaptionPrecision.WORD_ALIGNED -> VoiceWordCueProvenance.FORCED_ALIGNMENT
        CaptionPrecision.ESTIMATED_WORD -> VoiceWordCueProvenance.ESTIMATED
        else -> VoiceWordCueProvenance.SYNTHESIS_SEGMENT
    }
    val held = completedWordRange ?: wordRange.takeIf { heldLastWord }
    val cue = VoicePcmCue(start, segment, text, range, end, provenance, completedWordRange = held)
    val timing = VoiceCaptionTiming(
        identity.playbackId,
        start,
        end,
        presentedFrame,
        sampleRate,
        observedAtNanos,
        transport in setOf(CaptionTransport.PLAYING, CaptionTransport.DRAINING),
        routeEpoch,
        acceptedFrames,
        provenance,
        acousticWordTimingSelected = true,
        rawPresentedFrame = rawPresentedFrame,
        completedWordRange = held,
        requireVerifiedWordTiming = true,
        estimatedFallback = estimated,
        captionSyncPrecision = precision,
        captionSyncPhraseRange = phrase,
        captionSyncHeldWord = heldLastWord,
        captionSyncClockEpoch = clockEpoch,
        captionSyncClockQuality = clockQuality,
        captionSyncLateReacquisition = lateReacquisition,
        captionSyncCompleted = transport == CaptionTransport.FINISHED
    )
    return cue to timing
}
