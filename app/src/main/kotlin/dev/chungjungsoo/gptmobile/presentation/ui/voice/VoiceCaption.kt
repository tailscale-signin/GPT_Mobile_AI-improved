package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionTiming
import dev.chungjungsoo.gptmobile.data.voice.VoicePhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechText
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceWordCueProvenance
import java.text.BreakIterator
import java.util.Locale

/** Retains the complete phrase; a highlight requires an observed range in this exact text. */
internal data class VoiceCaption(val text: String, val speaker: String, val live: Boolean, val preview: Boolean = false) {
    /** Preview begins where speech will start; pauses keep the last observed word. */
    fun focusOffset(active: IntRange?, lastSpoken: Int, speaking: Boolean, staticTranscript: Boolean = false): Int = active?.first ?: when {
        speaker == "AI reply" && lastSpoken >= 0 -> lastSpoken
        staticTranscript -> 0
        speaking || preview -> 0
        else -> text.length
    }

    fun playbackWord(observed: IntRange?, words: List<IntRange>, timing: VoiceCaptionTiming?): IntRange? {
        if (timing?.showsSpokenWord() == false) return null
        return highlightRange(observed, words)
    }

    /** Only an audio-owned phrase projected into this spoken text may receive emphasis. */
    fun playbackPhrase(timing: VoiceCaptionTiming?): IntRange? = timing?.captionSyncPhraseRange?.takeIf {
        timing.captionSyncPrecision == CaptionPrecision.PHRASE_ONLY && validRange(it)
    }

    /** Speech engines may report a phrase. Never illuminate more than one spoken word. */
    fun highlightRange(observed: IntRange?, words: List<IntRange> = wordRanges()): IntRange? {
        val range = observed?.takeIf(::validRange) ?: return null
        // Speech ranges advance through long replies. Find the first intersecting
        // word without walking the entire preceding transcript on every callback.
        val index = words.binarySearchBy(range.first) { it.last }
        val first = if (index >= 0) index else -index - 1
        return words.getOrNull(first)?.takeIf { it.first <= range.last }
    }

    /** BreakIterator respects punctuation, non-Latin text and surrogate boundaries. */
    fun wordRanges(): List<IntRange> {
        val iterator = BreakIterator.getWordInstance(Locale.getDefault())
        iterator.setText(text)
        val ranges = mutableListOf<IntRange>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val firstPoint = text.codePointAt(start)
            val word = Character.isLetterOrDigit(firstPoint) ||
                text.substring(start, end).any(Char::isLetterOrDigit) ||
                Character.getType(firstPoint) == Character.OTHER_SYMBOL.toInt()
            if (word && isCharacterBoundary(start) && isCharacterBoundary(end)) ranges += start until end
            start = end
            end = iterator.next()
        }
        return ranges
    }

    private fun isCharacterBoundary(index: Int): Boolean =
        index == 0 || index == text.length || !(text[index].isLowSurrogate() && text[index - 1].isHighSurrogate())

    private fun validRange(range: IntRange): Boolean = speaker == "AI reply" &&
        !range.isEmpty() &&
        range.first >= 0 &&
        range.last < text.length &&
        isCharacterBoundary(range.first) &&
        isCharacterBoundary(range.last + 1)

    companion object {
        fun from(state: VoiceState, replyOnly: Boolean = false): VoiceCaption? {
            val capturing = state.phase in setOf(VoicePhase.STARTING, VoicePhase.LISTENING, VoicePhase.FINALIZING, VoicePhase.REVIEWING) || state.hasDraft
            val response = (replyOnly || !capturing) && state.reply.isNotBlank()
            if (replyOnly && !response) return null
            val text = if (response) {
                state.playbackCaption ?: VoiceSpeechText.forPlayback(state.reply, final = state.replyComplete || !state.awaitingReply, includeDetails = state.readingDetails)
            } else {
                state.transcript
            }
            if (text.isBlank()) return null
            val live = if (response) {
                state.phase == VoicePhase.SPEAKING
            } else {
                state.phase in setOf(VoicePhase.LISTENING, VoicePhase.FINALIZING)
            }
            return VoiceCaption(text, if (response) "AI reply" else "You", live, response && state.phase in setOf(VoicePhase.THINKING, VoicePhase.PREPARING))
        }
    }
}

/**
 * Visual-only continuity between observed words. Never predicts a word from text or
 * advances audio, receipts, or the acoustic cursor. One presentation owns this state.
 */
internal data class VoiceCaptionHighlightHold(
    val text: String = "",
    val playbackId: String? = null,
    val range: IntRange? = null,
    val verifiedRange: IntRange? = null,
    val estimated: Boolean = false,
    val captionSync: Boolean = false,
    val clockEpoch: Long = 0
) {
    fun observe(
        caption: VoiceCaption,
        words: List<IntRange>,
        observed: IntRange?,
        timing: VoiceCaptionTiming?,
        speaking: Boolean
    ): VoiceCaptionHighlightHold {
        if (caption.speaker != "AI reply") return VoiceCaptionHighlightHold()
        val precision = timing?.captionSyncPrecision
        val sync = captionSync || precision != null
        val owner = timing?.playbackId
        val sameSource = playbackId == owner &&
            caption.text.startsWith(text) &&
            (!sync || clockEpoch == timing?.captionSyncClockEpoch)
        if (sync) {
            val empty = VoiceCaptionHighlightHold(
                text = caption.text,
                playbackId = owner,
                captionSync = true,
                clockEpoch = timing?.captionSyncClockEpoch ?: clockEpoch
            )
            if (timing?.captionSyncCompleted == true && !caption.preview) {
                // FINISHED is text-only. The session retains its last accepted word
                // solely for a subdued completed style, never a live timing claim.
                val completed = timing.completedWordRange?.let { caption.highlightRange(it, words) }
                    ?: range?.takeIf { sameSource && !estimated }?.let { caption.highlightRange(it, words) }
                return empty.copy(range = completed, verifiedRange = completed)
            }
            if (!speaking) return empty
            if (precision == CaptionPrecision.ESTIMATED_WORD && timing != null) {
                val hint = caption.playbackWord(observed, words, timing) ?: return empty
                return empty.copy(range = hint, estimated = true)
            }
            if (precision != CaptionPrecision.WORD_ALIGNED || timing == null || !timing.allowsWordHighlight()) return empty
            val actual = caption.playbackWord(observed, words, timing)
            val held = if (timing.captionSyncHeldWord && !timing.retractsWord) {
                timing.completedWordRange?.let { caption.highlightRange(it, words) }
                    ?: range?.takeIf { sameSource && !estimated }?.let { caption.highlightRange(it, words) }
            } else {
                null
            }
            return empty.copy(range = actual ?: held, verifiedRange = actual ?: held)
        }
        if (!speaking) return VoiceCaptionHighlightHold()
        val actual = caption.playbackWord(observed, words, timing)
        val completed = timing?.takeIf { !it.retractsWord && it.allowsWordHighlight() }?.completedWordRange?.let {
            caption.highlightRange(it, words)
        }
        val fallback = timing?.estimatedFallback == true && timing.cueProvenance == VoiceWordCueProvenance.ESTIMATED
        val retract = timing?.let { it.retractsWord && it.allowsWordHighlight() } == true
        val previousVerified = verifiedRange?.takeIf { sameSource }?.let { caption.highlightRange(it, words) }
        val retained = if (sameSource) {
            when {
                !retract -> range
                fallback && estimated -> previousVerified
                fallback -> range
                else -> null
            }?.let { caption.highlightRange(it, words) }
        } else {
            null
        }
        val observedWord = actual ?: completed
        val nextVerified = when {
            observedWord != null && !fallback -> observedWord
            retract && !fallback -> null
            else -> previousVerified
        }
        val nextEstimated = if (observedWord != null) fallback else sameSource && estimated && !retract
        return VoiceCaptionHighlightHold(caption.text, owner, observedWord ?: retained, nextVerified, nextEstimated)
    }
}

/** Holds a fractional line while browsing. Sync stays detached until the reader selects Follow. */
internal data class VoiceCaptionReader(private val manualLine: Float? = null) {
    val following get() = manualLine == null

    fun position(live: Int, last: Int): Float = (manualLine ?: live.toFloat()).coerceIn(0f, last.toFloat())

    fun scroll(line: Float, last: Int, resumeAtEnd: Boolean = true) =
        VoiceCaptionReader(line.takeUnless { resumeAtEnd && it >= last }?.coerceIn(0f, last.toFloat()))

    fun reanchor(line: Float) = if (following) this else VoiceCaptionReader(line.coerceAtLeast(0f))
}
