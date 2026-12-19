/*
 * Adapted from pronuncia-pt 0.2.0, Copyright 2026 José Rui, Apache-2.0.
 * https://github.com/joseruimemory/tiny-voca-pt-pt/tree/744e42406fd481fbe61f3b67bf8012a7d29cb57a/pronuncia-pt
 * Kotlin port; source-span projection and experimental regional rules are separate.
 */
package dev.chungjungsoo.gptmobile.data.voice

/** The same Lisbon phonemes and separate lexical stress used to train the pinned model. */
internal object PortugueseSpeechPhonology {
    data class Phone(val symbol: String, val stress: Int = 0)

    val vowels = setOf("i", "e", "ɛ", "a", "ɐ", "ɔ", "o", "u", "ɨ", "ĩ", "ẽ", "ɐ̃", "õ", "ũ", "ɐ̃ʊ̃")
    val voiced = setOf("b", "d", "ɡ", "v", "z", "ʒ", "m", "n", "ɲ", "l", "ʎ", "ɾ", "ʁ")

    private data class Unit(val vowel: Boolean, val base: String, val accent: String? = null)

    private val accents = mapOf(
        'á' to ("a" to "´"), 'à' to ("a" to "`"), 'â' to ("a" to "^"), 'ã' to ("a" to "~"),
        'é' to ("e" to "´"), 'ê' to ("e" to "^"), 'í' to ("i" to "´"), 'ó' to ("o" to "´"),
        'ô' to ("o" to "^"), 'õ' to ("o" to "~"), 'ú' to ("u" to "´"), 'ü' to ("u" to "¨"),
        'è' to ("e" to "´"), 'y' to ("i" to null)
    )
    private val pronounced = Regex(
        "^(?:facto|pacto|compact|contact|intact|tact|impact|ficç|convicç|fricç|egípc|rapt|apt|inapt|adept|erupç|núpc|opç|opcion|eucalipt|cépt|conceptu|ruptur|corrupt|abrupt|bact|caract|dicç|seccion)"
    )
    private val silentAfterHigh = Regex("(?<=[iuáéíóúâêô])[cp](?=[cçt])")
    private val silentAfterMid = Regex("([aeo])[cp](?=[cçt])")
    private val penultimate = Regex("(?:[aeoAEO]s?|am|em|ens)$")
    private val digraphs = setOf("ch", "lh", "nh", "rr", "ss")
    private val velars = setOf("qu", "gu", "qü", "gü")
    private val consonants = mapOf(
        "ç" to "s", "ch" to "ʃ", "lh" to "ʎ", "nh" to "ɲ", "rr" to "ʁ", "ss" to "s",
        "j" to "ʒ", "q" to "k", "k" to "k", "w" to "w", "ɡ" to "ɡ"
    )

    fun word(spelling: String): MutableList<Phone> {
        val result = rules(spelling)
        if (spelling in PortugueseSpeechLexicon.openVowels) {
            for (index in result.indices) {
                val phone = result[index]
                if (phone.stress != 0 && phone.symbol in setOf("e", "o")) {
                    result[index] = phone.copy(symbol = if (phone.symbol == "e") "ɛ" else "ɔ")
                }
            }
        }
        return result
    }

    private fun units(spelling: String): List<Unit> {
        val result = mutableListOf<Unit>()
        var index = 0
        while (index < spelling.length) {
            val char = spelling[index]
            val pair = spelling.substring(index, (index + 2).coerceAtMost(spelling.length))
            if (pair in digraphs) {
                result += Unit(false, pair)
                index += 2
                continue
            }
            if (pair in velars && index + 2 < spelling.length) {
                val following = accents[spelling[index + 2]]?.first ?: spelling[index + 2].toString()
                if (following in "ei" && pair[1] == 'u') {
                    result += Unit(false, if (char == 'q') "k" else "ɡ")
                    index += 2
                    continue
                }
                if (following in "aoei") {
                    result += Unit(false, if (char == 'q') "k" else "ɡ")
                    result += Unit(false, "w")
                    index += 2
                    continue
                }
            }
            when {
                char in "AEO" -> result += Unit(true, char.lowercase(), "aberta")
                char in "aeiou" || char in accents -> {
                    val (base, accent) = accents[char] ?: (char.toString() to null)
                    result += Unit(true, base, accent)
                }
                char != 'h' -> result += Unit(false, char.toString())
            }
            index++
        }
        return result
    }

    private fun nuclei(units: List<Unit>): List<Int> {
        val result = mutableListOf<Int>()
        for ((index, unit) in units.withIndex()) {
            if (!unit.vowel) continue
            val previous = units.getOrNull(index - 1)
            if (previous?.vowel == true && (unit.accent == null || unit.accent == "¨")) {
                if (previous.accent == "~" && unit.base in "oe") continue
                if (unit.base in "iu") {
                    val next = units.getOrNull(index + 1)
                    val next2 = units.getOrNull(index + 2)
                    val hiatus = next != null &&
                        (
                            next == Unit(false, "nh") ||
                                (!next.vowel && next.base in "lmnrz" && (next2 == null || !next2.vowel))
                            )
                    if (!hiatus) continue
                }
            }
            result += index
        }
        return result
    }

    private fun stressed(spelling: String, units: List<Unit>, nuclei: List<Int>): Int? {
        if (nuclei.isEmpty()) return null
        nuclei.firstOrNull { units[it].accent == "´" || units[it].accent == "^" }?.let { return it }
        nuclei.lastOrNull { units[it].accent == "~" }?.let { return it }
        if (nuclei.size == 1) return nuclei[0]
        return if (penultimate.containsMatchIn(spelling)) nuclei[nuclei.size - 2] else nuclei.last()
    }

    private fun rules(original: String): MutableList<Phone> {
        PortugueseSpeechLexicon.exceptions[original]?.let { pronunciation ->
            return pronunciation.split(' ').map { phone ->
                if (phone.startsWith('ˈ')) Phone(phone.substring(1), 1) else Phone(phone)
            }.toMutableList()
        }
        val spelling = if (pronounced.containsMatchIn(original)) {
            original
        } else {
            silentAfterMid.replace(silentAfterHigh.replace(original, "")) { it.groupValues[1].uppercase() }
        }
        return preparedWord(spelling)
    }

    /** Shared acoustic inventory rules after the selected model's own lexical preparation. */
    internal fun preparedWord(spelling: String): MutableList<Phone> {
        val units = units(spelling)
        val nuclei = nuclei(units)
        val stressed = stressed(spelling, units, nuclei)
        val result = mutableListOf<Phone>()
        val skipped = mutableSetOf<Int>()
        for ((index, unit) in units.withIndex()) {
            if (index in skipped) continue
            val previous = units.getOrNull(index - 1)
            val next = units.getOrNull(index + 1)
            val next2 = units.getOrNull(index + 2)
            val final = index == units.lastIndex
            val base = unit.base
            if (unit.vowel) {
                val accent = unit.accent
                val tonic = index == stressed
                val stress = if (tonic) 1 else 0
                if (index !in nuclei) {
                    if (base == "u" && previous?.base == "o" && (previous.accent == null || previous.accent == "^")) continue
                    result += Phone(if (base in "ie") "j" else "w")
                    continue
                }
                val nasalMN = next != null && !next.vowel && next.base in setOf("m", "n") && (next2 == null || !next2.vowel)
                if (nasalMN) skipped += index + 1
                if (base == "e" && nasalMN && (next2 == null || (next2 == Unit(false, "s") && index + 3 == units.size))) {
                    result += Phone("ɐ̃", stress)
                    result += Phone("j")
                    continue
                }
                if (base == "a" && nasalMN && next2 == null && !tonic) {
                    result += Phone("ɐ̃ʊ̃")
                    continue
                }
                if (base == "a" && accent == "~" && next?.vowel == true && next.base == "o") {
                    result += Phone("ɐ̃ʊ̃", stress)
                    skipped += index + 1
                    continue
                }
                if (accent == "~" || nasalMN) {
                    result += Phone(
                        when (base) {
                            "a" -> "ɐ̃"
                            "e" -> "ẽ"
                            "i" -> "ĩ"
                            "o" -> "õ"
                            else -> "ũ"
                        },
                        stress
                    )
                    if (accent == "~" && next?.vowel == true && next.base == "e") {
                        result += Phone("j")
                        skipped += index + 1
                    }
                    continue
                }
                if (base == "e" && next == Unit(false, "x") && next2 != null && !next2.vowel && accent == null) {
                    result += Phone("ɐ", stress)
                    result += Phone("j")
                    result += Phone("ʃ")
                    skipped += index + 1
                    continue
                }
                if (base == "e" && next?.vowel == true && next.base == "i" && index + 1 !in nuclei) {
                    result += Phone(if (accent == "´") "ɛ" else "ɐ", stress)
                    continue
                }
                if (tonic) {
                    val vowel = when (base) {
                        "a" -> when {
                            accent == "´" -> "a"
                            accent == "^" -> "ɐ"
                            next != null && !next.vowel && next.base in setOf("m", "n", "nh") && next2?.vowel == true -> "ɐ"
                            else -> "a"
                        }
                        "e" -> when {
                            accent == "´" || accent == "aberta" -> "ɛ"
                            accent == "^" -> "e"
                            next != null && !next.vowel && next.base in setOf("lh", "nh", "ch", "j") -> "ɐ"
                            else -> "e"
                        }
                        "o" -> if (accent == "´" || accent == "aberta") "ɔ" else "o"
                        else -> base
                    }
                    result += Phone(vowel, 1)
                    continue
                }
                if (base == "o" && next?.vowel == true && next.base == "u" && index + 1 !in nuclei) {
                    result += Phone("o")
                    continue
                }
                if (base in "eiou" && next?.vowel == true && index + 1 in nuclei && accent == null) {
                    result += Phone(if (base in "ei") "j" else "w")
                    continue
                }
                if (accent == "`" || accent == "aberta") {
                    result += Phone(
                        when (base) {
                            "a" -> "a"
                            "e" -> "ɛ"
                            else -> "ɔ"
                        }
                    )
                    continue
                }
                if (base == "e" && index == 0 && next == Unit(false, "x")) {
                    if (next2?.vowel == true) {
                        result += Phone("i")
                        result += Phone("z")
                    } else {
                        result += Phone("ɐ")
                        result += Phone("j")
                        result += Phone("ʃ")
                    }
                    skipped += index + 1
                    continue
                }
                result += Phone(
                    when (base) {
                        "a" -> "ɐ"
                        "e" -> "ɨ"
                        "o" -> "u"
                        else -> base
                    }
                )
                continue
            }
            val nextVowel = next?.vowel == true
            val front = nextVowel && next.base in "ei"
            when (base) {
                "s", "z" -> result += Phone(
                    when {
                        base == "s" && index == 0 -> "s"
                        nextVowel && previous?.vowel == true -> "z"
                        nextVowel -> if (base == "s") "s" else "z"
                        final -> "S"
                        firstSound(requireNotNull(next)) in voiced -> "ʒ"
                        else -> "ʃ"
                    }
                )
                "x" -> if (final) {
                    result += Phone("k")
                    result += Phone("s")
                } else {
                    result += Phone("ʃ")
                }
                "r" -> result += Phone(if (index == 0 || (previous != null && !previous.vowel && previous.base in setOf("n", "l", "s"))) "ʁ" else "ɾ")
                "c" -> result += Phone(if (front) "s" else "k")
                "g" -> result += Phone(if (front) "ʒ" else "ɡ")
                else -> result += Phone(consonants[base] ?: base)
            }
        }
        return result
    }

    private fun firstSound(unit: Unit): String = if (unit.vowel) {
        "a"
    } else {
        when (unit.base) {
            "c" -> "k"
            "g" -> "ɡ"
            "r" -> "ɾ"
            else -> consonants[unit.base] ?: unit.base
        }
    }
}
