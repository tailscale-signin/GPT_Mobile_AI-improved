package dev.chungjungsoo.gptmobile.caption

/** One immutable render state. The view never advances this state using a timer. */
data class CaptionSnapshot(
    val identity: CaptionIdentity,
    val segment: Int = -1,
    val text: String = "",
    val wordRange: IntRange? = null,
    val phraseRange: IntRange? = null,
    val precision: CaptionPrecision = CaptionPrecision.TEXT_ONLY,
    val heldLastWord: Boolean = false,
    val lateReacquisition: Boolean = false,
    val completedWordRange: IntRange? = null,
    val clockQuality: CaptionClockQuality = CaptionClockQuality.ACQUIRING,
    val clockEpoch: Long = 0,
    val routeEpoch: Long = 0,
    val presentedFrame: Long = 0,
    val observedAtNanos: Long = 0,
    val transport: CaptionTransport = CaptionTransport.PREPARING,
    val wordStartFrame: Long? = null,
    val wordEndFrameExclusive: Long? = null,
    val cueId: String? = null,
    val diagnostics: CaptionDiagnostics = CaptionDiagnostics()
)

/** Counters contain no text or audio and never claim independently measured word accuracy. */
data class CaptionDiagnostics(
    val acceptedWords: Long = 0,
    val preOnsetWords: Long = 0,
    val lateAlignmentWords: Long = 0,
    val expiredAlignmentWords: Long = 0,
    val rejectedEstimates: Long = 0,
    val rejectedEvents: Long = 0,
    val rejectedTiming: Long = 0,
    val conflictingCues: Long = 0,
    val clockReacquisitions: Long = 0,
    val skippedHistoricalWords: Long = 0,
    val evictedCues: Long = 0
)
