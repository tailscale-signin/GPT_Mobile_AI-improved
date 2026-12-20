package dev.chungjungsoo.gptmobile.data.voice

/** Numeric observations for one playback and one output-route epoch. No text or audio is retained. */
internal data class VoiceLiveCaptionHealthSnapshot(
    val routeEpoch: Long = 0,
    val alignmentRequested: Boolean = false,
    val alignmentStatus: PocketCaptionStatus? = null,
    val beforeOnsetWords: Int = 0,
    val duringWordWords: Int = 0,
    val expiredWords: Int = 0,
    val presentedAlignedWords: Int = 0,
    val presentedNativeSpans: Int = 0,
    val presentedEstimatedSpans: Int = 0,
    val presentedPhraseSpans: Int = 0,
    val observationsLimited: Boolean = false,
    val work: PocketCaptionWorkSnapshot? = null
) {
    val analyzedWords: Int get() = beforeOnsetWords + duringWordWords + expiredWords
    val timingLabel: String get() = when {
        alignmentRequested && presentedEstimatedSpans > 0 && presentedAlignedWords == 0 -> when {
            alignmentStatus in setOf(PocketCaptionStatus.PACK_UNAVAILABLE, PocketCaptionStatus.NATIVE_ERROR, PocketCaptionStatus.UNSUPPORTED_LANGUAGE, PocketCaptionStatus.UNSUPPORTED_TEXT, PocketCaptionStatus.MEMORY_NOT_ADMITTED) -> "Estimated word timing · alignment unavailable"
            analyzedWords > 0 && beforeOnsetWords + duringWordWords == 0 -> "Estimated word timing · alignment arrived late"
            alignmentStatus in setOf(PocketCaptionStatus.ACOUSTIC_REJECTION, PocketCaptionStatus.TEXT_MISMATCH, PocketCaptionStatus.INVALID_TIMING, PocketCaptionStatus.BACKLOG) -> "Estimated word timing · refinement incomplete"
            else -> "Estimated word timing · refining"
        }
        alignmentRequested && presentedPhraseSpans > 0 && presentedAlignedWords == 0 -> when {
            alignmentStatus in setOf(PocketCaptionStatus.PACK_UNAVAILABLE, PocketCaptionStatus.NATIVE_ERROR, PocketCaptionStatus.UNSUPPORTED_LANGUAGE, PocketCaptionStatus.UNSUPPORTED_TEXT, PocketCaptionStatus.MEMORY_NOT_ADMITTED) -> "Phrase timing · alignment unavailable"
            else -> "Phrase timing · waiting for verified words"
        }
        alignmentRequested && alignmentStatus in setOf(PocketCaptionStatus.PACK_UNAVAILABLE, PocketCaptionStatus.NATIVE_ERROR, PocketCaptionStatus.UNSUPPORTED_LANGUAGE, PocketCaptionStatus.UNSUPPORTED_TEXT, PocketCaptionStatus.MEMORY_NOT_ADMITTED) -> "Word alignment unavailable"
        alignmentRequested && analyzedWords > 0 && beforeOnsetWords + duringWordWords == 0 -> "Word alignment arrived after speech"
        alignmentRequested && presentedAlignedWords > 0 -> "Acoustic word timing observed"
        alignmentRequested && alignmentStatus in setOf(PocketCaptionStatus.ACOUSTIC_REJECTION, PocketCaptionStatus.TEXT_MISMATCH, PocketCaptionStatus.INVALID_TIMING, PocketCaptionStatus.BACKLOG) -> "Word timing incomplete"
        alignmentRequested -> "Preparing word alignment"
        presentedNativeSpans > 0 -> "Native word timing observed"
        presentedEstimatedSpans > 0 -> "Estimated word timing"
        presentedPhraseSpans > 0 -> "Phrase timing"
        else -> "Timing not yet observed"
    }
}

/** Source coordinates only; replay uses a new tracker and cannot reuse a prior observation. */
internal data class VoiceCaptionCueIdentity(val streamStart: Long, val segment: Int, val start: Int, val end: Int)

internal class VoiceLiveCaptionHealth(private val capacity: Int = 4_096) {
    private var epoch = 0L
    private var status: PocketCaptionStatus? = null
    private val arrivals = HashSet<VoiceCaptionCueIdentity>()
    private val presented = HashSet<Pair<VoiceCaptionCueIdentity, VoiceWordCueProvenance>>()
    private var before = 0
    private var during = 0
    private var expired = 0
    private var aligned = 0
    private var native = 0
    private var estimated = 0
    private var phrases = 0
    private var limited = false

    init {
        require(capacity in 1..8_192)
    }

    @Synchronized fun route(routeEpoch: Long) {
        if (routeEpoch <= epoch) return
        epoch = routeEpoch
        status = null
        arrivals.clear()
        presented.clear()
        before = 0
        during = 0
        expired = 0
        aligned = 0
        native = 0
        estimated = 0
        phrases = 0
        limited = false
    }

    @Synchronized fun alignmentStatus(routeEpoch: Long, observed: PocketCaptionStatus?) {
        route(routeEpoch)
        if (routeEpoch == epoch && observed != null) status = observed
    }

    /** Use actual presented PCM, independently of any user caption offset. */
    @Synchronized fun aligned(identity: VoiceCaptionCueIdentity, startFrame: Long, endFrame: Long, presentedFrame: Long, routeEpoch: Long) {
        route(routeEpoch)
        if (routeEpoch != epoch || startFrame < 0 || endFrame <= startFrame || presentedFrame < 0 || identity in arrivals) return
        if (arrivals.size >= capacity) {
            limited = true
            return
        }
        arrivals += identity
        when {
            endFrame <= presentedFrame -> expired++
            startFrame < presentedFrame -> during++
            else -> before++
        }
    }

    /** A crossing after the interval ended is not useful live timing. Paused/replayed callbacks cannot count. */
    @Synchronized fun presented(identity: VoiceCaptionCueIdentity, provenance: VoiceWordCueProvenance, startFrame: Long, endFrame: Long, presentedFrame: Long, routeEpoch: Long, playing: Boolean) {
        route(routeEpoch)
        if (routeEpoch != epoch || !playing || presentedFrame !in startFrame until endFrame) return
        record(identity, provenance)
    }

    /** The caption core already selected this phrase at an advancing playback position. */
    @Synchronized fun phraseDelivered(identity: VoiceCaptionCueIdentity, routeEpoch: Long, playing: Boolean) {
        route(routeEpoch)
        if (routeEpoch != epoch || !playing || identity.start < 0 || identity.end <= identity.start) return
        record(identity, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
    }

    private fun record(identity: VoiceCaptionCueIdentity, provenance: VoiceWordCueProvenance) {
        val key = identity to provenance
        if (key in presented) return
        if (presented.size >= capacity) {
            limited = true
            return
        }
        presented += key
        when (provenance) {
            VoiceWordCueProvenance.ASR_ALIGNMENT, VoiceWordCueProvenance.FORCED_ALIGNMENT -> aligned++
            VoiceWordCueProvenance.NATIVE_DURATION -> native++
            VoiceWordCueProvenance.ESTIMATED -> estimated++
            VoiceWordCueProvenance.SYNTHESIS_SEGMENT -> phrases++
        }
    }

    @Synchronized fun snapshot(alignmentRequested: Boolean, work: PocketCaptionWorkSnapshot? = null): VoiceLiveCaptionHealthSnapshot = VoiceLiveCaptionHealthSnapshot(
        epoch, alignmentRequested, status, before, during, expired, aligned, native, estimated, phrases, limited, work
    )
}

internal fun VoicePcmCue.healthIdentity(): VoiceCaptionCueIdentity = VoiceCaptionCueIdentity(
    streamStart,
    segment,
    if (startByte >= 0) startByte else range.first,
    if (endByte >= 0) endByte else range.last + 1
)
