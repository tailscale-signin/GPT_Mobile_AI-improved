/*
 * Number rules adapted from pronuncia-pt 0.2.0, Copyright 2026 José Rui, Apache-2.0.
 * Source commit 744e42406fd481fbe61f3b67bf8012a7d29cb57a.
 * Adds bounded expansion and projection to the original, unmodified display text.
 */
package dev.chungjungsoo.gptmobile.data.voice

import java.math.BigInteger
import java.text.Normalizer

internal object PortugueseSpeechText {
    const val MAX_INPUT_CHARACTERS = 4096
    private const val MAX_EXPANDED_CHARACTERS = 32768
    private const val MAX_NUMBER_DIGITS = 24

    data class Mapped(val text: String, val starts: IntArray, val ends: IntArray) {
        fun sourceRange(start: Int, end: Int): IntRange {
            require(start >= 0 && end > start && end <= text.length)
            var first = Int.MAX_VALUE
            var last = 0
            for (index in start until end) {
                first = minOf(first, starts[index])
                last = maxOf(last, ends[index])
            }
            return first until last
        }

        fun replace(pattern: Regex, replacement: (MatchResult) -> String): Mapped {
            val result = StringBuilder()
            val newStarts = mutableListOf<Int>()
            val newEnds = mutableListOf<Int>()
            var cursor = 0
            fun appendOriginal(end: Int) {
                result.append(text, cursor, end)
                for (index in cursor until end) {
                    newStarts += starts[index]
                    newEnds += ends[index]
                }
            }
            for (match in pattern.findAll(text)) {
                appendOriginal(match.range.first)
                val source = sourceRange(match.range.first, match.range.last + 1)
                val expanded = replacement(match)
                require(result.length + expanded.length <= MAX_EXPANDED_CHARACTERS) { "Portuguese number expansion is too long." }
                result.append(expanded)
                repeat(expanded.length) {
                    newStarts += source.first
                    newEnds += source.last + 1
                }
                cursor = match.range.last + 1
            }
            appendOriginal(text.length)
            require(result.length <= MAX_EXPANDED_CHARACTERS) { "Portuguese number expansion is too long." }
            return Mapped(result.toString(), newStarts.toIntArray(), newEnds.toIntArray())
        }
    }

    fun normalize(original: String): Mapped {
        require(original.length <= MAX_INPUT_CHARACTERS) { "Portuguese speech text exceeds $MAX_INPUT_CHARACTERS characters." }
        val normalized = StringBuilder()
        val starts = mutableListOf<Int>()
        val ends = mutableListOf<Int>()
        var index = 0
        while (index < original.length) {
            val start = index
            val codepoint = original.codePointAt(index)
            require(codepoint !in 0xD800..0xDFFF) { "Portuguese speech text contains an unpaired Unicode surrogate." }
            index += Character.charCount(codepoint)
            while (index < original.length && isMark(original.codePointAt(index))) {
                index += Character.charCount(original.codePointAt(index))
            }
            val cluster = Normalizer.normalize(original.substring(start, index), Normalizer.Form.NFC)
            var clusterIndex = 0
            while (clusterIndex < cluster.length) {
                val current = cluster.codePointAt(clusterIndex)
                val digit = if (Character.getType(current) == Character.DECIMAL_DIGIT_NUMBER.toInt()) Character.digit(current, 10) else -1
                val replacement = when (current) {
                    '‘'.code, '’'.code -> "'"
                    '“'.code, '”'.code, '«'.code, '»'.code -> "\""
                    '–'.code, '―'.code -> "—"
                    '['.code -> "("
                    ']'.code -> ")"
                    else -> if (digit >= 0) digit.toString() else String(Character.toChars(current))
                }
                normalized.append(replacement)
                repeat(replacement.length) {
                    starts += start
                    ends += index
                }
                clusterIndex += Character.charCount(current)
            }
        }
        var mapped = Mapped(normalized.toString(), starts.toIntArray(), ends.toIntArray())
        mapped = mapped.replace(Regex("\\.{3,}")) { "…" }
        // Explicit Unicode boundaries/whitespace also work with Android's ICU regex engine.
        // Decimal code points have already been normalized to ASCII above.
        mapped = mapped.replace(Regex("(?<![\\p{L}\\p{N}_])([0-9]{1,2})h([0-9]{2})(?![\\p{L}\\p{N}_])")) {
            cardinal(it.groupValues[1]) + " e " + cardinal(it.groupValues[2])
        }
        mapped = mapped.replace(Regex("(?<![\\p{L}\\p{N}_])([0-9]{1,2})h(?![\\p{L}\\p{N}_])")) { cardinal(it.groupValues[1]) + " horas" }
        mapped = mapped.replace(Regex("(?<![\\p{L}\\p{N}_])[0-9]{1,3}(?:\\.[0-9]{3})+(?![\\p{L}\\p{N}_])")) { it.value.replace(".", "") }
        mapped = mapped.replace(Regex("(?<![\\p{L}\\p{N}_])([0-9]+),([0-9]{2})[\\s\\p{Z}\\u0085\\u001C-\\u001F]*€")) {
            cardinal(it.groupValues[1]) + (if (it.groupValues[1] == "1") " euro" else " euros") +
                if (it.groupValues[2] == "00") {
                    ""
                } else {
                    " e " + cardinal(it.groupValues[2]) +
                        (if (it.groupValues[2] == "01") " cêntimo" else " cêntimos")
                }
        }
        mapped = mapped.replace(Regex("(?<![\\p{L}\\p{N}_])([0-9]+),([0-9]+)(?![\\p{L}\\p{N}_])")) {
            val fraction = it.groupValues[2]
            cardinal(it.groupValues[1]) + " vírgula " + if (fraction.length > 2) {
                require(fraction.length <= MAX_NUMBER_DIGITS) { "Portuguese decimal has too many digits." }
                fraction.map { digit -> cardinal(digit.toString()) }.joinToString(" ")
            } else {
                cardinal(fraction)
            }
        }
        mapped = mapped.replace(Regex("([0-9]+)[\\s\\p{Z}\\u0085\\u001C-\\u001F]*%")) { cardinal(it.groupValues[1]) + " por cento" }
        mapped = mapped.replace(Regex("([0-9]+)[\\s\\p{Z}\\u0085\\u001C-\\u001F]*€")) {
            cardinal(it.groupValues[1]) + if (it.groupValues[1] == "1") " euro" else " euros"
        }
        mapped = mapped.replace(Regex("[0-9]+")) { cardinal(it.value) }
        return mapped.replace(Regex("[\\s\\p{Z}\\u0085\\u001C-\\u001F]+")) { " " }
    }

    private fun isMark(codepoint: Int): Boolean = Character.getType(codepoint) in setOf(
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt()
    )

    private val units = listOf(
        "zero", "um", "dois", "três", "quatro", "cinco", "seis", "sete", "oito", "nove",
        "dez", "onze", "doze", "treze", "catorze", "quinze", "dezasseis", "dezassete", "dezoito", "dezanove"
    )
    private val tens = listOf("", "", "vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa")
    private val hundreds = listOf("", "cento", "duzentos", "trezentos", "quatrocentos", "quinhentos", "seiscentos", "setecentos", "oitocentos", "novecentos")
    private val thousand = BigInteger.valueOf(1000)
    private val scales = listOf(
        Triple("bilião", "biliões", BigInteger("1000000000000")),
        Triple("milhão", "milhões", BigInteger("1000000"))
    )

    private fun cardinal(digits: String): String {
        require(digits.length <= MAX_NUMBER_DIGITS) { "Portuguese number exceeds $MAX_NUMBER_DIGITS digits." }
        return cardinal(BigInteger(digits))
    }

    private fun cardinal(value: BigInteger): String {
        if (value < thousand) return belowThousand(value.toInt())
        var remainder = value
        val groups = mutableListOf<String>()
        for ((singular, plural, base) in scales) {
            val (quotient, rest) = remainder.divideAndRemainder(base)
            remainder = rest
            if (quotient.signum() != 0) groups += cardinal(quotient) + " " + if (quotient == BigInteger.ONE) singular else plural
        }
        val (quotient, rest) = remainder.divideAndRemainder(thousand)
        if (quotient.signum() != 0) groups += if (quotient == BigInteger.ONE) "mil" else cardinal(quotient) + " mil"
        val last = rest.toInt()
        if (last != 0) groups += belowThousand(last)
        return if (groups.size > 1 && (last < 100 || last % 100 == 0)) {
            groups.dropLast(1).joinToString(" ") + " e " + groups.last()
        } else {
            groups.joinToString(" ")
        }
    }

    private fun belowThousand(value: Int): String = when {
        value < 20 -> units[value]
        value < 100 -> tens[value / 10] + if (value % 10 == 0) "" else " e " + units[value % 10]
        value == 100 -> "cem"
        else -> hundreds[value / 100] + if (value % 100 == 0) "" else " e " + belowThousand(value % 100)
    }
}
