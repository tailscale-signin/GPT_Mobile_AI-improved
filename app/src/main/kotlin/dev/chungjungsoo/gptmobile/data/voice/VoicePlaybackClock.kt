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
    val captionPresenting: Boolean = presenting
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
    private var previousQuality = CaptionClockQuality.ACQUIRING
    private var hasTrustedCaption = false
    private var clockEpoch = 0L
    private data class TimestampAnchor(val frame: Long, val nanos: Long)
    private var timestampAnchor: TimestampAnchor? = null

    @Volatile var routeEpoch = 0L
        private set

    init {
        require(sampleRate in 1..384_000)
    }

    fun position(head: Long, frame: Long?, timestampNanos: Long?, nowNanos: Long, playing: Boolean, interrupted: Boolean = false, acceptedFrames: Long? = null): VoicePlaybackPosition {
        require(head >= 0)
        require(acceptedFrames == null || acceptedFrames >= 0)
        val bound = minOf(head, acceptedFrames ?: head)
        val previousObservation = lastObservationNanos
        if (previousObservation != null && nowNanos < previousObservation) {
            timestampAnchor = null
            clockEpoch++
            lastCaptionProgressNanos = null
            previousQuality = CaptionClockQuality.INVALID
            return VoicePlaybackPosition(last, "playback_head", false, lastCaption, CaptionClockQuality.INVALID, Long.MAX_VALUE, clockEpoch, false)
        }
        val stateChanged = previousPlaying != null && previousPlaying != playing
        if (interrupted || !playing) {
            resumeAfter = last
            lastProgressNanos = null
            lastCaptionProgressNanos = null
            timestampAnchor = null
            if (interrupted || stateChanged) clockEpoch++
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
        timestampAnchor = if (valid) TimestampAnchor(normalizedFrame, timestampNanos) else retained
        val anchor = timestampAnchor
        val predicted = if (playing && anchor != null) anchor.frame + (nowNanos - anchor.nanos) * sampleRate / 1_000_000_000L else bound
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
            val allowedAdvance = elapsed / 1_000_000_000L * sampleRate +
                elapsed % 1_000_000_000L * sampleRate / 1_000_000_000L + sampleRate / 4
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
            uncertainty = sampleRate.toLong() / 100 + ageNanos * sampleRate / 1_000_000_000_000L
            hasTrustedCaption = true
        } else if (playing && !hasTrustedCaption) {
            caption = bound
        }
        if (playing && caption > lastCaption && quality == CaptionClockQuality.TIMESTAMP_LOCKED) lastCaptionProgressNanos = nowNanos
        val captionProgress = lastCaptionProgressNanos?.let { nowNanos - it in 0..VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS } == true
        if (playing && quality == CaptionClockQuality.TIMESTAMP_LOCKED && !captionProgress) quality = CaptionClockQuality.STALLED
        last = current
        lastCaption = caption
        lastObservationNanos = nowNanos
        previousQuality = quality
        return VoicePlaybackPosition(
            current,
            if (anchor != null && playing) "audio_timestamp" else "playback_head",
            playing && current > resumeAfter && recentProgress,
            caption,
            quality,
            uncertainty,
            clockEpoch,
            playing && quality == CaptionClockQuality.TIMESTAMP_LOCKED && captionProgress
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
