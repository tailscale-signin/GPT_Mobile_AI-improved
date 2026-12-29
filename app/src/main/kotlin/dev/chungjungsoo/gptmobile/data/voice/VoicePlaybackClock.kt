package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality

internal data class VoicePlaybackPosition(
    val frames: Long,
    val basis: String,
    val presenting: Boolean,
    val captionFrames: Long = frames,
    val quality: CaptionClockQuality = CaptionClockQuality.HEAD_APPROXIMATE,
    val uncertaintyFrames: Long = Long.MAX_VALUE,
    val clockEpoch: Long = 0,
    val captionPresenting: Boolean = presenting,
    /** Coarse phrase following must never promote a consumed frame to measured word timing. */
    val phraseFrames: Long = captionFrames
)

/** Converts a valid route timestamp to the presentation clock, with a conservative fallback. */
internal class VoicePlaybackClock(private val sampleRate: Int) {
    private var last = 0L
    private var resumeAfter = 0L
    private var lastProgressNanos: Long? = null
    private var lastCaption = 0L
    private var lastCaptionProgressNanos: Long? = null
    private var lastObservationNanos: Long? = null
    private var previousPlaying: Boolean? = null
    private var playbackRate = sampleRate
    private var previousQuality = CaptionClockQuality.ACQUIRING
    private var hasTrustedCaption = false
    private var clockEpoch = 0L
    private data class TimestampAnchor(val frame: Long, val nanos: Long)
    private var timestampAnchor: TimestampAnchor? = null
    private var previousProbe: TimestampAnchor? = null
    private var nextProbeMs = 0L
    private var missedProbes = 0

    @Volatile var routeEpoch = 0L
        private set

    init {
        require(sampleRate in 1..384_000)
    }

    fun timestampDue(nowMs: Long, playing: Boolean, interrupted: Boolean): Boolean =
        playing && (interrupted || previousPlaying != true || nowMs >= nextProbeMs)

    private fun resetProbes() {
        nextProbeMs = 0
        previousProbe = null
        missedProbes = 0
    }

    /**
     * Only a new hardware read can establish that the route clock is advancing. Interpolated
     * positions and repeated reads of one timestamp never qualify for slow polling.
     */
    private fun observeProbe(nowMs: Long, nowNanos: Long, candidate: TimestampAnchor?): TimestampAnchor? {
        val prior = previousProbe
        val fresh = candidate?.takeIf { nowNanos - it.nanos <= MAX_PROBE_AGE_NANOS }
        previousProbe = fresh
        val advancing = if (fresh != null && prior != null) {
            val elapsed = fresh.nanos - prior.nanos
            val frames = fresh.frame - prior.frame
            elapsed in 1..TIMESTAMP_AGE_NANOS.last &&
                frames > 0 &&
                kotlin.math.abs(frames - elapsed * playbackRate / 1_000_000_000L) <= playbackRate / 25
        } else {
            false
        }
        missedProbes = if (fresh == null) (missedProbes + 1).coerceAtMost(10) else 0
        nextProbeMs = nowMs + when {
            advancing -> 10_000L
            missedProbes >= 10 -> 1_000L
            else -> 100L
        }
        return fresh.takeIf { advancing }
    }

    /** Supply probeAtMs only on an actual AudioTrack read, including a failed read. */
    fun position(head: Long, frame: Long?, timestampNanos: Long?, nowNanos: Long, playing: Boolean, interrupted: Boolean = false, acceptedFrames: Long? = null, probeAtMs: Long? = null, speed: Float = 1f): VoicePlaybackPosition {
        require(head >= 0)
        require(speed in .75f..1.5f)
        require(acceptedFrames == null || acceptedFrames >= 0)
        val bound = minOf(head, acceptedFrames ?: head)
        val previousObservation = lastObservationNanos
        if (previousObservation != null && nowNanos < previousObservation) {
            timestampAnchor = null
            resetProbes()
            clockEpoch++
            lastCaptionProgressNanos = null
            previousQuality = CaptionClockQuality.INVALID
            return VoicePlaybackPosition(last, "playback_head", false, lastCaption, CaptionClockQuality.INVALID, Long.MAX_VALUE, clockEpoch, false)
        }
        val stateChanged = previousPlaying != null && previousPlaying != playing
        val nextRate = (sampleRate * speed).toInt().coerceAtLeast(1)
        val speedChanged = playbackRate != nextRate
        playbackRate = nextRate
        if (interrupted || !playing || speedChanged) {
            resumeAfter = last
            lastProgressNanos = null
            lastCaptionProgressNanos = null
            timestampAnchor = null
            resetProbes()
            if (interrupted || stateChanged || speedChanged) clockEpoch++
        }
        previousPlaying = playing
        val retained = timestampAnchor?.takeIf { nowNanos - it.nanos in TIMESTAMP_AGE_NANOS }
        val age = timestampNanos?.let { nowNanos - it }
        val normalizedFrame = frame?.takeIf { it >= 0 }?.let { extendTimestamp(it, head) }
        val valid = playing &&
            normalizedFrame != null &&
            timestampNanos != null &&
            age != null &&
            age in TIMESTAMP_AGE_NANOS &&
            (acceptedFrames == null || normalizedFrame <= acceptedFrames) &&
            (retained == null || timestampNanos > retained.nanos && normalizedFrame >= retained.frame || timestampNanos == retained.nanos && normalizedFrame == retained.frame)
        // A failed platform probe does not invalidate an otherwise current route
        // anchor. Jumping to the consumed head here would lead the actual audio,
        // and monotonic presentation could never undo that early word crossing.
        // Pause, refill and route changes still retire the anchor immediately.
        val candidate = if (valid) TimestampAnchor(normalizedFrame, timestampNanos) else null
        val measured = if (probeAtMs != null && playing) observeProbe(probeAtMs, nowNanos, candidate) else candidate
        timestampAnchor = measured ?: retained
        val anchor = timestampAnchor
        val predicted = if (playing && anchor != null) anchor.frame + (nowNanos - anchor.nanos) * playbackRate / 1_000_000_000L else bound
        val observed = predicted.coerceIn(0, bound)
        val current = if (playing) maxOf(last, observed) else last
        if (playing && current > last) lastProgressNanos = nowNanos
        // PLAYSTATE_PLAYING also covers a starving track. Expire the animation clock
        // unless presentation has actually progressed within one caption observation.
        val recentProgress = lastProgressNanos?.let { nowNanos - it in 0..VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS } == true
        var caption = lastCaption
        var quality = if (playing) CaptionClockQuality.HEAD_APPROXIMATE else CaptionClockQuality.STALLED
        var uncertainty = Long.MAX_VALUE
        if (playing && anchor != null) {
            val elapsed = previousObservation?.let { (nowNanos - it).coerceAtLeast(0) } ?: 0
            val allowedAdvance = elapsed / 1_000_000_000L * playbackRate +
                elapsed % 1_000_000_000L * playbackRate / 1_000_000_000L + playbackRate / 4
            val discontinuity = hasTrustedCaption &&
                (observed < lastCaption || observed - lastCaption > allowedAdvance)
            val recovering = previousQuality == CaptionClockQuality.HEAD_APPROXIMATE || previousQuality == CaptionClockQuality.INVALID
            if (discontinuity || recovering) {
                clockEpoch++
                lastCaptionProgressNanos = null
            }
            // A correction may move this dedicated caption position backwards in a new epoch.
            // Transport receipts and drain accounting keep their historical monotonic watermark.
            caption = observed
            quality = if (discontinuity || recovering) CaptionClockQuality.ACQUIRING else CaptionClockQuality.TIMESTAMP_LOCKED
            val ageNanos = (nowNanos - anchor.nanos).coerceAtLeast(0)
            // Conservative interpolation budget; physical route accuracy remains qualification.
            uncertainty = playbackRate.toLong() / 100 + ageNanos * playbackRate / 1_000_000_000_000L
            hasTrustedCaption = true
        } else if (playing && !hasTrustedCaption) {
            caption = bound
        }
        if (playing && caption > lastCaption && quality == CaptionClockQuality.TIMESTAMP_LOCKED) lastCaptionProgressNanos = nowNanos
        val captionProgress = lastCaptionProgressNanos?.let { nowNanos - it in 0..VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS } == true
        if (playing && quality == CaptionClockQuality.TIMESTAMP_LOCKED && !captionProgress) quality = CaptionClockQuality.STALLED
        if (quality == CaptionClockQuality.STALLED && previousQuality == CaptionClockQuality.TIMESTAMP_LOCKED && previousProbe != null) {
            // PLAYSTATE_PLAYING can survive an underrun. Reacquire before trusting the next buffer.
            timestampAnchor = null
            resetProbes()
        }
        last = current
        lastCaption = caption
        lastObservationNanos = nowNanos
        previousQuality = quality
        return VoicePlaybackPosition(
            current,
            if (anchor != null && playing) "audio_timestamp" else "playback_head",
            playing && current <= bound && current > resumeAfter && recentProgress,
            caption,
            quality,
            uncertainty,
            clockEpoch,
            playing && quality == CaptionClockQuality.TIMESTAMP_LOCKED && captionProgress,
            if (quality == CaptionClockQuality.HEAD_APPROXIMATE) bound else caption
        )
    }

    fun hasPresentedSinceInterruption(): Boolean = last > resumeAfter

    fun routeChanged() {
        // A new route invalidates the timestamp anchor, not words already presented.
        // A new playback owns a new clock; only that boundary may reset progress.
        resumeAfter = last
        lastProgressNanos = null
        lastCaptionProgressNanos = null
        timestampAnchor = null
        resetProbes()
        clockEpoch++
        previousQuality = CaptionClockQuality.ACQUIRING
        routeEpoch++
    }

    private fun extendTimestamp(frame: Long, head: Long): Long? {
        if (frame > UNSIGNED_MASK) return frame
        var extended = (head and UNSIGNED_MASK.inv()) + frame
        if (extended > head && extended - head > HALF_WRAP) extended -= WRAP
        if (extended < head && head - extended > HALF_WRAP) {
            if (extended > Long.MAX_VALUE - WRAP) return null
            extended += WRAP
        }
        return extended.takeIf { it >= 0 }
    }

    companion object {
        private const val UNSIGNED_MASK = 0xffff_ffffL
        private const val WRAP = 1L shl 32
        private const val HALF_WRAP = 1L shl 31

        // An established clock may be interpolated much longer than a newly polled sample
        // can be considered fresh during playback startup or a device handoff.
        private const val MAX_PROBE_AGE_NANOS = 500_000_000L
        private val TIMESTAMP_AGE_NANOS = -100_000_000L..15_000_000_000L

        fun drained(written: Long, consumed: Long, presented: Long): Boolean = consumed >= written && presented >= written

        /** A growing synthesis queue is not a new presentation observation. */
        fun captionsMayConsume(position: VoicePlaybackPosition, previousPresented: Long, draining: Boolean): Boolean =
            draining || position.presenting && position.frames > previousPresented

        fun captionsAdvancing(presenting: Boolean, presented: Long, caption: Long, accepted: Long, draining: Boolean): Boolean =
            presenting && presented > 0 && presented < accepted || draining && caption < accepted

        fun captionRefreshRequired(
            cueChanged: Boolean,
            previousPlaying: Boolean?,
            playing: Boolean,
            nowMs: Long,
            lastUpdateMs: Long,
            routeChanged: Boolean = false,
            terminal: Boolean = false
        ): Boolean =
            cueChanged ||
                previousPlaying != playing ||
                routeChanged ||
                terminal ||
                playing &&
                nowMs - lastUpdateMs >= VOICE_CAPTION_REFRESH_INTERVAL_MS

        fun captionFrames(
            presented: Long,
            sampleRate: Int,
            offsetMs: Int,
            drainElapsedMs: Long = 0,
            acceptedFrames: Long = Long.MAX_VALUE,
            limitToPresented: Boolean = false
        ): Long {
            val offset = offsetMs.coerceIn(-500, 500)
            val tail = if (offset > 0) drainElapsedMs.coerceIn(0, offset.toLong()) else 0L
            // The writer can present a batch before the producer increments the
            // enqueue counter. Presented audio is already accepted by definition.
            val knownAccepted = maxOf(acceptedFrames, presented, 0L)
            val calibrated = (presented - (offset - tail) * sampleRate / 1_000).coerceIn(0, knownAccepted)
            // Pocket's optional verified/estimated renderer cannot follow a queue
            // that continuously consumes future words at a negative offset.
            return if (limitToPresented) minOf(calibrated, presented) else calibrated
        }
    }
}

/** Terminal PCM must drain even when starvation left less audio than AudioTrack's restart threshold. */
internal class VoicePlaybackDrain {
    var startedAt: Long? = null
        private set
    private var releasedTail = false

    fun complete(written: Long, consumed: Long, presented: Long, nowMs: Long, captionOffsetMs: Int, releaseTail: () -> Unit): Boolean {
        if (consumed < written) {
            if (!releasedTail) {
                releaseTail()
                releasedTail = true
            }
            return false
        }
        if (presented < written) return false
        val started = startedAt ?: nowMs.also { startedAt = it }
        return nowMs - started >= captionOffsetMs.coerceAtLeast(0)
    }
}
