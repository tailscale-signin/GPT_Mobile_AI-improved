package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceSpokenLead

/**
 * Cursor positions are UTF-16 offsets in the audio projection. The rendered passage can
 * retain a skipped introduction, replace a literal # with “number”, or split identifiers.
 * Build an exact offset map once per changed projection. Never search for the current
 * word alone, which would light up the wrong occurrence in a repeated sentence.
 */
internal class VoiceSpokenProjection(private val source: String, private val passage: String) {
    private val shift = when {
        source.isEmpty() || passage.isEmpty() -> null
        passage.startsWith(source) || source.startsWith(passage) -> 0
        else -> passage.indexOf(source).takeIf { start ->
            start > 0 &&
                !passage[start - 1].isLetterOrDigit() &&
                passage.indexOf(source, start + 1) < 0 &&
                passage.getOrNull(start + source.length)?.isLetterOrDigit() != true
        }
    }
    private val offsets = if (shift == null) mapIdentifiers() else null

    private fun mapIdentifiers(): IntArray {
        val map = IntArray(source.length) { -1 }
        val trimmed = VoiceSpokenLead.trim(passage, final = true)
        val skipped = passage.length - trimmed.length
        var target = if (skipped > 0 && trimmed.isNotEmpty() && !source.startsWith(passage.take(skipped))) skipped else 0
        for (index in source.indices) {
            val letter = source[index]
            if (letter.isWhitespace() || letter == '_') continue
            while (target < passage.length && (passage[target].isWhitespace() || passage[target] == '_')) target++
            if (letter == '#' && passage.startsWith("number ", target)) {
                target += "number ".length
                continue
            }
            if (passage.getOrNull(target) != letter) break
            map[index] = target++
        }
        return map
    }

    fun range(observed: IntRange?): IntRange? {
        if (observed == null || observed.isEmpty() || observed.first < 0 || observed.last >= source.length) return null
        val result = if (shift != null) {
            (observed.first + shift)..(observed.last + shift)
        } else {
            val map = offsets ?: return null
            val from = observed.firstOrNull { map[it] >= 0 } ?: return null
            val to = observed.lastOrNull { map[it] >= 0 } ?: return null
            if (observed.any { map[it] < 0 && source[it].isLetterOrDigit() }) return null
            map[from]..map[to]
        }
        return result.takeIf {
            it.first >= 0 &&
                it.last < passage.length &&
                !passage[it.first].isLowSurrogate() &&
                !passage[it.last].isHighSurrogate()
        }
    }
}
