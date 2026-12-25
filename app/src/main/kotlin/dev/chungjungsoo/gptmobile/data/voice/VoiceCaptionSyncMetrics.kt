package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionDiagnostics
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision

/** Internal scheduling evidence only. Acoustic error and audible-word coverage require a labelled fixture. */
internal data class VoiceCaptionSyncMetrics(
    val version: Int,
    val precision: CaptionPrecision,
    val clockQuality: CaptionClockQuality,
    val finalizedFrames: Long,
    val writtenFrames: Long,
    val presentedFrames: Long,
    val diagnostics: CaptionDiagnostics
) {
    val valid: Boolean get() = version == PocketCaptionSync.VERSION &&
        finalizedFrames in 0..VoiceIncrementalStreamLimits.MAX_FRAMES &&
        writtenFrames in 0..finalizedFrames &&
        presentedFrames in 0..writtenFrames &&
        counters().values.all { it in 0..1_000_000_000L } &&
        diagnostics.preOnsetWords <= diagnostics.acceptedWords &&
        diagnostics.expiredAlignmentWords <= diagnostics.lateAlignmentWords

    fun counters(): Map<String, Long> = with(diagnostics) {
        linkedMapOf(
            "acceptedWords" to acceptedWords, "preOnsetWords" to preOnsetWords,
            "lateAlignmentWords" to lateAlignmentWords, "expiredAlignmentWords" to expiredAlignmentWords,
            "rejectedEstimates" to rejectedEstimates, "rejectedEvents" to rejectedEvents,
            "rejectedTiming" to rejectedTiming, "conflictingCues" to conflictingCues,
            "clockReacquisitions" to clockReacquisitions, "skippedHistoricalWords" to skippedHistoricalWords,
            "evictedCues" to evictedCues
        )
    }
}
