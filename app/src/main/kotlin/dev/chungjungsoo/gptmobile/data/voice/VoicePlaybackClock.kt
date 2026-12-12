package dev.chungjungsoo.gptmobile.data.voice

internal data class VoicePlaybackPosition(val frames: Long, val basis: String, val presenting: Boolean)

/** Converts a valid route timestamp to the presentation clock, with a conservative fallback. */
internal class VoicePlaybackClock(private val sampleRate: Int) {
    private var last = 0L
    private var resumeAfter = 0L
    private var lastProgressNanos: Long? = null
    private data class TimestampAnchor(val frame: Long, val nanos: Long)
    private var timestampAnchor: TimestampAnchor? = null

    @Volatile var routeEpoch = 0L
        private set

    fun position(head: Long, frame: Long?, timestampNanos: Long?, nowNanos: Long, playing: Boolean, interrupted: Boolean = false): VoicePlaybackPosition {
        require(head >= 0)
        if (interrupted || !playing) {
            resumeAfter = last
            lastProgressNanos = null
            timestampAnchor = null
        }
        val retained = timestampAnchor?.takeIf { nowNanos - it.nanos in TIMESTAMP_AGE_NANOS }
        val age = timestampNanos?.let { nowNanos - it }
        val valid = playing &&
            frame != null &&
            frame >= 0 &&
            timestampNanos != null &&
            age != null &&
            age in TIMESTAMP_AGE_NANOS &&
            (retained == null || timestampNanos > retained.nanos && frame >= retained.frame || timestampNanos == retained.nanos && frame == retained.frame)
        // A failed platform probe does not invalidate an otherwise current route
        // anchor. Jumping to the consumed head here would lead the actual audio,
        // and monotonic presentation could never undo that early word crossing.
        // Pause, refill and route changes still retire the anchor immediately.
        timestampAnchor = if (valid) TimestampAnchor(frame, timestampNanos) else retained
        val anchor = timestampAnchor
        val predicted = if (playing && anchor != null) anchor.frame + (nowNanos - anchor.nanos) * sampleRate / 1_000_000_000L else head
        val current = if (playing) maxOf(last, predicted.coerceIn(0, head)) else last
        if (playing && current > last) lastProgressNanos = nowNanos
        // PLAYSTATE_PLAYING also covers a starving track. Expire the animation clock
        // unless presentation has actually progressed within one caption observation.
        val recentProgress = lastProgressNanos?.let { nowNanos - it in 0..VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS } == true
        last = current
        return VoicePlaybackPosition(current, if (anchor != null && playing) "audio_timestamp" else "playback_head", playing && current > resumeAfter && recentProgress)
    }

    fun hasPresentedSinceInterruption(): Boolean = last > resumeAfter

    fun routeChanged() {
        // A new route invalidates the timestamp anchor, not words already presented.
        // A new playback owns a new clock; only that boundary may reset progress.
        resumeAfter = last
        lastProgressNanos = null
        timestampAnchor = null
        routeEpoch++
    }

    companion object {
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
