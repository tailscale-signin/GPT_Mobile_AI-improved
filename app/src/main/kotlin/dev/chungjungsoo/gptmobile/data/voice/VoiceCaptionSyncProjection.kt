package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionPrecision

/** Exact UTF-16 source projection for the plugin's independent presentation states. */
internal data class VoiceCaptionSyncProjection(val spokenRange: IntRange?, val timing: VoiceCaptionTiming)

internal fun projectCaptionSync(source: String, start: Int, range: IntRange, timing: VoiceCaptionTiming): VoiceCaptionSyncProjection? {
    if (timing.captionSyncPrecision == null || start < 0 || start > Int.MAX_VALUE - source.length) return null
    fun valid(candidate: IntRange?): Boolean {
        if (candidate == null) return true
        if (candidate.isEmpty() || candidate.first < 0 || candidate.last >= source.length) return false
        if (candidate.first > 0 && source[candidate.first].isLowSurrogate() && source[candidate.first - 1].isHighSurrogate()) return false
        if (candidate.last < source.lastIndex && source[candidate.last].isHighSurrogate() && source[candidate.last + 1].isLowSurrogate()) return false
        return true
    }
    val selected = range.takeUnless(IntRange::isEmpty)
    if (!valid(selected) || !valid(timing.captionSyncPhraseRange) || !valid(timing.completedWordRange)) return null
    fun mapped(candidate: IntRange?): IntRange? = candidate?.let { start + it.first..start + it.last }
    val precise = timing.captionSyncPrecision == CaptionPrecision.WORD_ALIGNED
    val word = selected.takeIf { precise && !timing.captionSyncHeldWord && timing.allowsWordHighlight() }
    val completed = timing.completedWordRange.takeIf { timing.captionSyncCompleted || precise && timing.captionSyncHeldWord }
    val phrase = timing.captionSyncPhraseRange.takeIf { timing.captionSyncPrecision == CaptionPrecision.PHRASE_ONLY }
    return VoiceCaptionSyncProjection(
        mapped(word),
        timing.copy(completedWordRange = mapped(completed), captionSyncPhraseRange = mapped(phrase))
    )
}
