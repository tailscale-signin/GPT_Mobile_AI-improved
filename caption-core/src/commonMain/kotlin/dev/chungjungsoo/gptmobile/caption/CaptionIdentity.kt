package dev.chungjungsoo.gptmobile.caption

import kotlin.jvm.JvmInline

/** A new play, replay or track reset requires a new identity, even for identical PCM. */
data class CaptionIdentity(val playbackId: String, val contentId: String, val trackEpoch: Long = 0) {
    init {
        require(playbackId.isNotBlank() && contentId.isNotBlank() && trackEpoch >= 0)
    }
}

/** Final app PCM frames; never raw synthesis samples, interleaved samples or bytes. */
@JvmInline
value class PlaybackFrame(val value: Long) {
    init {
        require(value >= 0)
    }
}

/** Source PCM has its own coordinate system until the host supplies its transform. */
@JvmInline
value class SynthesisFrame(val value: Long) {
    init {
        require(value >= 0)
    }
}

enum class CaptionProvenance { ACOUSTIC_ALIGNMENT, SDK_ESTIMATE, MODEL_DURATION, PHRASE }

enum class CaptionAlignmentCapability { COMPLETE_WINDOW, COMPLETE_PHRASE, OPEN_PREFIX }

enum class CaptionClockQuality { ACQUIRING, TIMESTAMP_LOCKED, HEAD_APPROXIMATE, STALLED, INVALID }

enum class CaptionPrecision { WORD_ALIGNED, PHRASE_ONLY, TEXT_ONLY, REACQUIRING, ESTIMATED_WORD }

enum class CaptionTransport { PREPARING, PLAYING, PAUSED, BUFFERING, DRAINING, FINISHED, CANCELLED, FAILED }
