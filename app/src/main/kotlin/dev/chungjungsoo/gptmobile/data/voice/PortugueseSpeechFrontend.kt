/*
 * Model inventory and tokenization adapted from tiny-voca PT-PT / pronuncia-pt 0.2.0.
 * Copyright 2026 José Rui; original tiny-voca Copyright 2026 Muhammed Nazeem.
 * Apache-2.0; source commit 744e42406fd481fbe61f3b67bf8012a7d29cb57a.
 * Adds original-text caption projection, bounded chunks and explicit regional rule coverage.
 */
package dev.chungjungsoo.gptmobile.data.voice

import java.text.Normalizer
import java.util.Locale

/**
 * Text frontend for the pinned European Portuguese model. Each nasal symbol is an atomic
 * model token; lexical stress is a parallel feature, never an extra phone or pitch shift.
 * Display text is unchanged. Word byte ranges always refer to the complete original input,
 * including when a number expands to several spoken words or speech needs multiple chunks.
 */
internal object PortugueseSpeechFrontend {
    const val VERSION = "pronuncia-pt-0.2.0-kotlin-1"
    const val UPSTREAM_COMMIT = "744e42406fd481fbe61f3b67bf8012a7d29cb57a"
    const val MODEL_FRONTEND_FINGERPRINT = "5a15e081f3d834a1b59f294b174a78f6797c14c84dabb2f434e31fe7df070b31"
    const val V2_VERSION = "pronuncia-pt-0.4.6-kotlin-1"
    const val V2_UPSTREAM_COMMIT = "fd2e21827959961551d08c158453f70aca65ab57"
    const val MAX_REQUEST_TOKENS = 128
    const val MAX_MODEL_TOKENS = 512

    val symbols: List<String> = listOf(
        "<pad>", "<bos>", "<eos>", "<sp>", "<unk>",
        ",", ".", "?", "!", ";", ":", "\"", "'", "(", ")", "—", "…",
        "p", "b", "t", "d", "k", "ɡ", "f", "v", "s", "z", "ʃ", "ʒ", "m", "n", "ɲ", "l", "ʎ", "ɾ", "ʁ", "j", "w",
        "i", "e", "ɛ", "a", "ɐ", "ɔ", "o", "u", "ɨ", "ĩ", "ẽ", "ɐ̃", "õ", "ũ", "ɐ̃ʊ̃"
    )

    data class Word(val startByte: Int, val endByte: Int)

    data class Encoded(
        val tokens: LongArray,
        val stress: LongArray,
        val tokenWords: IntArray,
        val words: List<Word>,
        val appliedRules: Set<String> = emptySet()
    )

    private val ids = symbols.withIndex().associate { it.value to it.index.toLong() }
    private val punctuation = symbols.subList(5, 17).toSet()
    private val phoneSymbols = symbols.drop(17).toSet()

    // Normalization has already mapped Unicode whitespace runs to an ASCII space.
    private val separators = Regex("[^\\s-]+")
    private val marks = Regex("\\p{M}+")
    private val eastPrepositions = setOf("a", "de", "do", "ao", "no", "para", "pelo", "o")

    private sealed interface Piece
    private data class Punctuation(val symbol: String) : Piece
    private data class SpokenWord(
        val spelling: String,
        val span: Word,
        val segment: Int,
        val phones: MutableList<PortugueseSpeechPhonology.Phone>,
        val rules: MutableSet<String> = mutableSetOf()
    ) : Piece

    private class Group(val word: Word) {
        val tokens = mutableListOf<Long>()
        val stress = mutableListOf<Long>()
        val owners = mutableListOf<Boolean>()
        val rules = mutableSetOf<String>()

        fun add(token: Long, lexicalStress: Int = 0, owned: Boolean = false) {
            tokens += token
            stress += lexicalStress.toLong()
            owners += owned
        }
    }

    /**
     * Returns no chunks for text without pronounceable content. Rejects malformed Unicode,
     * unsupported phones and an individual word/number expansion exceeding the token budget.
     * Nothing is truncated and the caller can surface a precise synthesis error.
     */
    fun plan(
        text: String,
        profile: VoicePortugueseProfile = VoicePortugueseProfile(),
        maxTokens: Int = MAX_REQUEST_TOKENS
    ): List<Encoded> = planInternal(text, profile, maxTokens, naturalProsody = false)

    /** Complete native phrases without changing the displayed text or the pinned phonemizer vectors. */
    fun planForPlayback(text: String, profile: VoicePortugueseProfile, maxTokens: Int): List<Encoded> =
        planInternal(text, profile, maxTokens, naturalProsody = true)

    /** Enhanced F07/M02 voices use their own pronunciation rules and tables. Legacy voices keep 0.2.0. */
    fun planV2(
        text: String,
        profile: VoicePortugueseProfile = VoicePortugueseProfile(),
        maxTokens: Int = MAX_REQUEST_TOKENS
    ): List<Encoded> = planInternal(text, profile, maxTokens, naturalProsody = false, enhanced = true)

    fun planForPlaybackV2(text: String, profile: VoicePortugueseProfile, maxTokens: Int): List<Encoded> =
        planInternal(text, profile, maxTokens, naturalProsody = true, enhanced = true)

    private fun planInternal(
        text: String,
        profile: VoicePortugueseProfile,
        maxTokens: Int,
        naturalProsody: Boolean,
        enhanced: Boolean = false
    ): List<Encoded> {
        require(maxTokens in 3..MAX_MODEL_TOKENS) { "Portuguese speech token budget must be between 3 and $MAX_MODEL_TOKENS." }
        val mapped = PortugueseSpeechText.normalize(text)
        val byteOffsets = utf8Offsets(text)
        val pieces = pieces(mapped, byteOffsets, enhanced)
        resolveContext(pieces.filterIsInstance<SpokenWord>(), enhanced)
        val normalizedProfile = profile.normalized()
        pieces.filterIsInstance<SpokenWord>().forEach { adapt(it, normalizedProfile) }
        val groups = groups(pieces, naturalProsody)
        if (groups.isEmpty()) return emptyList()

        val result = mutableListOf<Encoded>()
        var tokens = mutableListOf(1L)
        var stress = mutableListOf(0L)
        var tokenWords = mutableListOf(-1)
        var words = mutableListOf<Word>()
        var rules = mutableSetOf<String>()
        fun finish(final: Boolean) {
            if (words.isEmpty()) return
            // The publisher's player inserts terminal punctuation for an otherwise unfinished
            // utterance so the last syllable resolves rather than cutting off. A synthetic
            // continuation comma at a forced split keeps the thought open. Neither owns a word.
            if (naturalProsody && tokens.lastOrNull { it !in closingTokens } !in pauseTokens) {
                tokens += if (final) 6L else 5L
                stress += 0L
                tokenWords += -1
            }
            tokens += 2L
            stress += 0L
            tokenWords += -1
            result += Encoded(tokens.toLongArray(), stress.toLongArray(), tokenWords.toIntArray(), words.toList(), rules.toSet())
            tokens = mutableListOf(1L)
            stress = mutableListOf(0L)
            tokenWords = mutableListOf(-1)
            words = mutableListOf()
            rules = mutableSetOf()
        }
        val reserved = if (naturalProsody) 3 else 2
        val naturalBreaks = if (naturalProsody) naturalBreaks(groups, maxTokens) else emptySet()
        for ((index, group) in groups.withIndex()) {
            if (index in naturalBreaks) finish(final = false)
            require(group.tokens.size + reserved <= maxTokens) { "One Portuguese word or number needs more than ${maxTokens - reserved} speech tokens." }
            var needsSpace = tokens.last() >= 17 && group.tokens.first() >= 17
            if (tokens.size + (if (needsSpace) 1 else 0) + group.tokens.size + reserved - 1 > maxTokens) {
                finish(final = false)
                needsSpace = false
            }
            if (needsSpace) {
                tokens += 3L
                stress += 0L
                tokenWords += -1
            }
            val wordIndex = words.size
            words += group.word
            tokens.addAll(group.tokens)
            stress.addAll(group.stress)
            tokenWords.addAll(group.owners.map { if (it) wordIndex else -1 })
            rules.addAll(group.rules)
        }
        finish(final = true)
        return result
    }

    private fun pieces(mapped: PortugueseSpeechText.Mapped, byteOffsets: IntArray, enhanced: Boolean): List<Piece> {
        val result = mutableListOf<Piece>()
        var cursor = 0
        var segment = 0
        fun words(end: Int) {
            for (match in separators.findAll(mapped.text.substring(cursor, end))) {
                val lower = match.value.lowercase(Locale.ROOT)
                val spelling = lower.filter(::isLetter)
                if (spelling.isEmpty()) continue
                val accepted = match.value.indices.filter { index -> match.value[index].lowercase(Locale.ROOT).any(::isLetter) }
                if (accepted.isEmpty()) continue
                val source = mapped.sourceRange(cursor + match.range.first + accepted.first(), cursor + match.range.first + accepted.last() + 1)
                result += SpokenWord(
                    spelling,
                    Word(byteOffsets[source.first], byteOffsets[source.last + 1]),
                    segment,
                    if (enhanced) PortugueseSpeechPhonologyV2.word(spelling) else PortugueseSpeechPhonology.word(spelling)
                )
            }
        }
        for (index in mapped.text.indices) {
            val char = mapped.text[index].toString()
            if (char !in punctuation) continue
            words(index)
            result += Punctuation(char)
            cursor = index + 1
            segment++
        }
        words(mapped.text.length)
        return result
    }

    private fun isLetter(char: Char): Boolean = char in 'a'..'z' || char in 'à'..'ü'

    private fun resolveContext(words: List<SpokenWord>, enhanced: Boolean) {
        val spellings = if (enhanced) words.map { it.spelling } else emptyList()
        for ((index, word) in words.withIndex()) {
            if (enhanced) {
                if (PortugueseSpeechV2Context.opensVowel(spellings, index)) {
                    for (phoneIndex in word.phones.indices) {
                        val phone = word.phones[phoneIndex]
                        if (phone.stress != 0 && phone.symbol in setOf("e", "o")) {
                            word.phones[phoneIndex] = phone.copy(symbol = if (phone.symbol == "e") "ɛ" else "ɔ")
                        }
                    }
                }
            } else if (word.spelling == "leste" && index > 0 && words[index - 1].spelling in eastPrepositions) {
                for (phoneIndex in word.phones.indices) {
                    val phone = word.phones[phoneIndex]
                    if (phone.symbol == "e" && phone.stress != 0) word.phones[phoneIndex] = phone.copy(symbol = "ɛ")
                }
            }
            if (word.phones.lastOrNull()?.symbol != "S") continue
            val nextWord = words.getOrNull(index + 1)?.takeIf { it.segment == word.segment }
            val next = nextWord?.phones?.firstOrNull()?.symbol
            val symbol = when {
                next in PortugueseSpeechPhonology.vowels || next == "j" || next == "w" -> "z"
                next in PortugueseSpeechPhonology.voiced -> "ʒ"
                else -> "ʃ"
            }
            word.phones[word.phones.lastIndex] = PortugueseSpeechPhonology.Phone(symbol)
        }
    }

    /**
     * Discrete coverage, not interpolated timbre: light keeps the prototype's attested
     * comer/passear examples; expanded applies final-R deletion to stressed final syllables.
     * Henriques (2021), Confluência, p.527 reports this oxytone rule in Azorean speech:
     * https://www.revistaconfluencia.org.br/rc/article/download/507/299/2137
     * This is an experimental São Miguel selection, not a claim about every island/speaker.
     * The model has no [y]/[ø]; the characteristic rounded front vowels are never fabricated.
     */
    private fun adapt(word: SpokenWord, profile: VoicePortugueseProfile) {
        if (profile.region != VoicePortugueseRegion.AZORES || profile.island != VoiceAzoresIsland.SAO_MIGUEL || profile.accentStrength < .25f) return
        if (!word.spelling.endsWith('r') || word.phones.lastOrNull()?.symbol !in setOf("ɾ", "ʁ")) return
        val finalVowel = word.phones.lastOrNull { it.symbol in PortugueseSpeechPhonology.vowels }
        if (finalVowel?.stress != 1) return
        if (profile.accentStrength < .75f && word.spelling !in setOf("comer", "passear")) return
        word.phones.removeAt(word.phones.lastIndex)
        word.rules += if (profile.accentStrength < .75f) "azores.final-r.examples.v1" else "azores.final-r.oxytone.v1"
    }

    private val pauseTokens = setOf(5L, 6L, 7L, 8L, 9L, 10L, 15L, 16L)
    private val closingTokens = setOf(11L, 12L, 14L)

    /**
     * Prefer genuine sentence endings and, on overflow, a nearby existing clause ending.
     * Count precisely the same spaces and reserved BOS/EOS/pause tokens as the packer.
     * This avoids many short independent utterances and preserves connected speech.
     */
    private fun naturalBreaks(groups: List<Group>, maxTokens: Int): Set<Int> {
        val breaks = mutableSetOf<Int>()
        var start = 0
        while (start < groups.size) {
            var end = start
            var count = 1
            var previous = 1L
            var clause = -1
            var clauseCount = 0
            while (end < groups.size) {
                val group = groups[end]
                val space = if (previous >= 17 && group.tokens.first() >= 17) 1 else 0
                if (count + space + group.tokens.size + 2 > maxTokens) break
                count += space + group.tokens.size
                previous = group.tokens.last()
                end++
                val ending = group.tokens.lastOrNull { it !in closingTokens }
                if (ending in pauseTokens) {
                    clause = end
                    clauseCount = count
                }
                if (ending in setOf(6L, 7L, 8L, 16L)) break
            }
            // The normal packer reports an oversized unsplittable word with its exact error.
            if (end == start) return emptySet()
            val boundary = if (end < groups.size && clause > start && clauseCount >= maxTokens / 2) clause else end
            if (boundary < groups.size) breaks += boundary
            start = boundary
        }
        return breaks
    }

    private fun groups(pieces: List<Piece>, naturalProsody: Boolean): List<Group> {
        val result = mutableListOf<Group>()
        val pending = mutableListOf<Long>()
        for (piece in pieces) {
            when (piece) {
                is Punctuation -> {
                    val token = ids.getValue(piece.symbol)
                    val preceding = result.lastOrNull()
                    if (naturalProsody && token in pauseTokens && preceding != null && pending.isEmpty()) {
                        if (preceding.tokens.lastOrNull() != token) preceding.add(token)
                    } else if (pending.lastOrNull() != token) {
                        pending += token
                    }
                }
                is SpokenWord -> {
                    if (piece.phones.isEmpty()) continue
                    val previous = result.lastOrNull()
                    val group = if (previous?.word == piece.span && pending.isEmpty()) {
                        previous.apply { add(3L) }
                    } else {
                        Group(piece.span).also { group ->
                            pending.forEach { group.add(it) }
                            pending.clear()
                            result += group
                        }
                    }
                    for (phone in piece.phones) {
                        val canonical = canonical(phone.symbol)
                            ?: throw IllegalArgumentException("Portuguese speech cannot represent a phoneme in this word.")
                        group.add(ids.getValue(canonical), phone.stress, owned = true)
                    }
                    group.rules.addAll(piece.rules)
                }
            }
        }
        result.lastOrNull()?.let { last -> pending.forEach { last.add(it) } }
        return result
    }

    private fun canonical(phone: String): String? {
        if (phone in phoneSymbols) return phone
        val bare = marks.replace(Normalizer.normalize(phone, Normalizer.Form.NFD), "")
        return listOf(bare, bare.replace("ː", ""), bare + "ː").firstOrNull { it != phone && it in phoneSymbols }
    }

    private fun utf8Offsets(text: String): IntArray {
        val result = IntArray(text.length + 1)
        var index = 0
        var bytes = 0
        while (index < text.length) {
            val codepoint = text.codePointAt(index)
            val width = Character.charCount(codepoint)
            repeat(width) { result[index + it] = bytes }
            bytes += when {
                codepoint <= 0x7F -> 1
                codepoint <= 0x7FF -> 2
                codepoint <= 0xFFFF -> 3
                else -> 4
            }
            index += width
        }
        result[text.length] = bytes
        return result
    }
}
