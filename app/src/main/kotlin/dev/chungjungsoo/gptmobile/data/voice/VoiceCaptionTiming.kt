package dev.chungjungsoo.gptmobile.data.voice

// Refresh faster than the interpolation lease to absorb normal UI scheduling jitter.
internal const val VOICE_CAPTION_REFRESH_INTERVAL_MS = 50L
internal const val VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS = 100_000_000L

/** An immutable observation of the caption clock; monotonic nanoseconds share System.nanoTime's domain. */
data class VoiceCaptionTiming(
    val playbackId: String,
    val wordStartFrame: Long,
    val wordEndFrame: Long,
    val presentedFrame: Long,
    val sampleRate: Int,
    val observedAtNanos: Long,
    val playing: Boolean,
    val routeEpoch: Long = 0,
    val bufferedEndFrame: Long = wordEndFrame,
    val cueProvenance: VoiceWordCueProvenance = VoiceWordCueProvenance.NATIVE_DURATION,
    val reconcilesEstimate: Boolean = false,
    val acousticWordTimingSelected: Boolean = false,
    /** Raw output-device observation, before caption calibration or display interpolation. */
    val rawPresentedFrame: Long? = null,
    /** Visual-only range of the last completed word, relative to the receiving text. */
    val completedWordRange: IntRange? = null,
    /** An acoustic correction withdrew an earlier premature highlight, not a word end. */
    val retractsWord: Boolean = false,
    /** Pocket prefers measured boundaries, not unconditionally visible estimates. */
    val requireVerifiedWordTiming: Boolean = false,
    /** Explicit presentation fallback authorized by the observed PCM queue. */
    val estimatedFallback: Boolean = false
) {
    init {
        require(sampleRate > 0 && wordStartFrame >= 0 && wordEndFrame >= wordStartFrame && presentedFrame >= 0)
        require(rawPresentedFrame == null || rawPresentedFrame >= 0)
    }

    /** Only presentation is gated; the producer retains every timing hint for alignment. */
    internal fun allowsWordHighlight(): Boolean =
        cueProvenance != VoiceWordCueProvenance.SYNTHESIS_SEGMENT &&
            (
                !requireVerifiedWordTiming ||
                    cueProvenance != VoiceWordCueProvenance.ESTIMATED ||
                    estimatedFallback &&
                    rawPresentedFrame?.let { it >= wordStartFrame && it > 0 } == true
                )

    internal fun showsSpokenWord(): Boolean = presentedFrame in wordStartFrame until wordEndFrame &&
        allowsWordHighlight() &&
        (!estimatedFallback || rawPresentedFrame?.let { it in wordStartFrame until wordEndFrame } == true)

    /** Validate the immutable device observation before accepting even an empty cue. */
    internal fun isCurrentAfter(previous: VoiceCaptionTiming): Boolean =
        playbackId == previous.playbackId &&
            routeEpoch >= previous.routeEpoch &&
            observedAtNanos >= previous.observedAtNanos &&
            presentedFrame >= previous.presentedFrame &&
            (rawPresentedFrame == null || previous.rawPresentedFrame == null || rawPresentedFrame >= previous.rawPresentedFrame)

    /** A source correction must describe the word at the observed presentation position. */
    internal fun authorizesSourceCorrection(): Boolean = reconcilesEstimate &&
        cueProvenance in setOf(VoiceWordCueProvenance.FORCED_ALIGNMENT, VoiceWordCueProvenance.ASR_ALIGNMENT) &&
        presentedFrame >= wordStartFrame &&
        presentedFrame < wordEndFrame

    /** Cosmetic interpolation cannot enter a later word or run on a stale observation. */
    fun frameAt(nowNanos: Long): Long {
        if (!playing) return presentedFrame
        val elapsed = (nowNanos - observedAtNanos).coerceIn(0, VOICE_CAPTION_OBSERVATION_INTERVAL_NANOS)
        val limit = maxOf(presentedFrame, minOf(wordEndFrame, bufferedEndFrame))
        return (presentedFrame + elapsed * sampleRate / 1_000_000_000L).coerceAtMost(limit)
    }
}

internal typealias TimedSpokenRangeObserver = (Int, String, IntRange, VoiceCaptionTiming) -> Unit
