package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale

internal data class PocketForcedCaptionWord(val startByte: Int, val endByte: Int)

/** Target order is independent of spelling repetition and of pronunciation-to-display projection. */
internal data class PocketForcedCaptionRequest(
    val tokenIds: IntArray,
    val wordIndices: IntArray,
    val words: List<PocketForcedCaptionWord>
)

/** The pinned CTC vocabulary contains Unicode scalars, not BPE pieces or guessed pronunciations. */
internal class PocketForcedCaptionVocabulary private constructor(private val tokens: Map<Int, Int>) {
    fun token(codePoint: Int): Int? = tokens[codePoint]

    companion object {
        const val SIZE = 10_288
        const val SPACE = 4
        private const val MAX_BYTES = 256 * 1024

        fun read(file: File): PocketForcedCaptionVocabulary {
            require(file.length() in 1..MAX_BYTES.toLong()) { "POCKET_CAPTION_VOCABULARY" }
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            return parse(decoder.decode(ByteBuffer.wrap(file.readBytes())).toString())
        }

        internal fun parse(text: String, expectedSize: Int = SIZE): PocketForcedCaptionVocabulary {
            val lines = text.lineSequence().toList().let { if (it.lastOrNull().isNullOrEmpty()) it.dropLast(1) else it }
            require(expectedSize in 5..SIZE && lines.size == expectedSize) { "POCKET_CAPTION_VOCABULARY" }
            val specials = listOf("<s>", "<pad>", "</s>", "<unk>")
            val tokens = HashMap<Int, Int>(lines.size)
            for ((index, line) in lines.withIndex()) {
                val separator = line.lastIndexOf(' ')
                require(separator > 0 && line.substring(separator + 1).toIntOrNull() == index) { "POCKET_CAPTION_VOCABULARY" }
                val token = line.substring(0, separator)
                if (index < specials.size) {
                    require(token == specials[index]) { "POCKET_CAPTION_VOCABULARY" }
                } else {
                    require(token.codePointCount(0, token.length) == 1) { "POCKET_CAPTION_VOCABULARY" }
                    val codePoint = token.codePointAt(0)
                    // The verified vocabulary includes a C1 control label. It is a legal
                    // scalar in that file; source validation still refuses to target it.
                    require(codePoint !in 0xD800..0xDFFF) { "POCKET_CAPTION_VOCABULARY" }
                    require(tokens.put(codePoint, index) == null) { "POCKET_CAPTION_VOCABULARY" }
                }
            }
            require(tokens[' '.code] == SPACE) { "POCKET_CAPTION_VOCABULARY" }
            return PocketForcedCaptionVocabulary(tokens)
        }
    }
}

/**
 * Keep source ranges in the exact spoken input. Normalization changes CTC labels only; it never
 * searches a recognized string for a word or changes the text already sent to the synthesizer.
 */
internal object PocketForcedCaptionSource {
    const val IMPLEMENTATION_ID = "pocket-ctc-unicode-source-v1"
    const val MAX_TARGET_TOKENS = 512
    private const val APOSTROPHES = "'’‘"
    private const val HYPHENS = "-‐‑"
    private const val SILENT_PUNCTUATION = ".,;:!?()[]{}\"'“”‘’«»…—–-‐‑。，、；：！？"
    private val apostrophes = APOSTROPHES.map(Char::code).toSet()
    private val hyphens = HYPHENS.map(Char::code).toSet()
    private val connectors = apostrophes + hyphens
    private val punctuation = SILENT_PUNCTUATION.map(Char::code).toSet()

    private fun letterOrNumber(value: Int): Boolean = Character.isLetter(value) || Character.getType(value) in numberTypes
    private fun wordCharacter(value: Int): Boolean = letterOrNumber(value) || Character.getType(value) in markTypes
    private val numberTypes = setOf(Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt())
    private val markTypes = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt())

    fun prepare(text: String, vocabulary: PocketForcedCaptionVocabulary): PocketForcedCaptionRequest? {
        if (text.length !in 1..PocketCaptionPolicy.MAX_PHRASE_CHARACTERS) return null
        val words = ArrayList<PocketForcedCaptionWord>()
        val tokens = ArrayList<Int>()
        val owners = ArrayList<Int>()
        var position = 0
        var consumedBytes = 0
        fun append(codePoint: Int, owner: Int): Boolean {
            val token = vocabulary.token(codePoint) ?: return false
            if (tokens.size == MAX_TARGET_TOKENS) return false
            tokens += token
            owners += owner
            return true
        }
        while (position < text.length) {
            val value = text.codePointAt(position)
            if (value in 0xD800..0xDFFF) return null
            if (!letterOrNumber(value)) {
                if (!Character.isWhitespace(value) && !Character.isSpaceChar(value) && value !in punctuation) return null
                val width = Character.charCount(value)
                consumedBytes += text.substring(position, position + width).toByteArray(Charsets.UTF_8).size
                position += width
                continue
            }
            val start = position
            var decimal = false
            position += Character.charCount(value)
            while (position < text.length) {
                val next = text.codePointAt(position)
                if (wordCharacter(next)) {
                    position += Character.charCount(next)
                    continue
                }
                val after = position + Character.charCount(next)
                val following = if (after < text.length) text.codePointAt(after) else -1
                if (next in connectors && letterOrNumber(following)) {
                    position = after
                    continue
                }
                if (next in intArrayOf('.'.code, ','.code) && Character.isDigit(text.codePointBefore(position)) && Character.isDigit(following)) {
                    decimal = true
                    position = after
                    continue
                }
                break
            }
            // A decimal separator can change what the TTS frontend says. Do not invent a
            // number reading after synthesis; a separately verified policy can support it.
            if (decimal) return null
            val source = text.substring(start, position)
            val normalized = Normalizer.normalize(source, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            val word = words.size
            if (word > 0 && !append(' '.code, -1)) return null
            var offset = 0
            while (offset < normalized.length) {
                val codePoint = normalized.codePointAt(offset)
                val target = when (codePoint) {
                    in apostrophes -> '\''.code
                    in hyphens -> ' '.code
                    else -> codePoint
                }
                if (!append(target, if (target == ' '.code) -1 else word)) return null
                offset += Character.charCount(codePoint)
            }
            val endByte = consumedBytes + source.toByteArray(Charsets.UTF_8).size
            words += PocketForcedCaptionWord(consumedBytes, endByte)
            consumedBytes = endByte
        }
        if (words.isEmpty()) return null
        return PocketForcedCaptionRequest(tokens.toIntArray(), owners.toIntArray(), words)
    }
}
