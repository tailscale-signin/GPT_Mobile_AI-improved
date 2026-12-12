/*
 * Adapted from pronuncia-pt 0.4.6, Copyright 2026 José Rui, Apache-2.0.
 * Source fd2e21827959961551d08c158453f70aca65ab57. Uses its unchanged lexical
 * source tables, including Natura-derived MPL-1.1 spelling data.
 */
package dev.chungjungsoo.gptmobile.data.voice

internal object PortugueseSpeechPhonologyV2 {
    private val pronouncedPrefix = Regex(
        "^(?:facto|pacto|compact|contact|intact|tact|impact|ficç|convicç|fricç|egípc|rapt|apt|inapt|adept|erupç|núpc|opç|opcion|eucalipt|cépt|conceptu|ruptur|corrupt|abrupt|bact|caract|dicç|seccion)"
    )
    private val writtenStress = Regex("[áéíóúâêô]")
    private val greekSuffix = Regex("oi(?=(?:de|co|ca)s?$)")
    private val closedSyllable = Regex("[eo](?=[cp][cçt])")
    private val silentAfterHigh = Regex("(?<=[iuáéíóúâêô])[cp](?=[cçt])")
    private val silentAfterMid = Regex("([aeo])[cp](?=[cçt])")

    private fun pronounced(spelling: String): Boolean = when (spelling) {
        in PortugueseSpeechV2Lexicon.pronounced -> true
        in PortugueseSpeechV2Lexicon.silent -> false
        else -> pronouncedPrefix.containsMatchIn(spelling)
    }

    private fun silentConsonants(spelling: String, force: Boolean = false): String = if (!force && pronounced(spelling)) {
        closedSyllable.replace(spelling) { it.value.uppercase() }
    } else {
        silentAfterMid.replace(silentAfterHigh.replace(spelling, "")) { it.groupValues[1].uppercase() }
    }

    private fun oldSpelling(spelling: String): String {
        PortugueseSpeechV2Lexicon.brazilToPortugal[spelling]?.let { return it }
        val old = PortugueseSpeechV2Lexicon.oldSpelling[spelling]
            ?: return if (writtenStress.containsMatchIn(spelling)) spelling else greekSuffix.replace(spelling, "ói")
        return if (pronounced(old)) silentConsonants(old, force = true) else old
    }

    fun word(original: String): MutableList<PortugueseSpeechPhonology.Phone> {
        val spelling = oldSpelling(original)
        val result = PortugueseSpeechV2Lexicon.exceptions[spelling]?.split(' ')?.map { phone ->
            if (phone.startsWith('ˈ')) PortugueseSpeechPhonology.Phone(phone.substring(1), 1) else PortugueseSpeechPhonology.Phone(phone)
        }?.toMutableList() ?: PortugueseSpeechPhonology.preparedWord(
            silentConsonants(PortugueseSpeechV2Lexicon.diaeresis[spelling] ?: spelling)
        )
        if (spelling.endsWith("el") &&
            result.size >= 2 &&
            result.last().symbol == "l" &&
            result[result.lastIndex - 1] == PortugueseSpeechPhonology.Phone("e", 1)
        ) {
            result[result.lastIndex - 1] = PortugueseSpeechPhonology.Phone("ɛ", 1)
        }
        if (spelling in PortugueseSpeechV2Lexicon.openVowels) {
            for (index in result.indices) {
                val phone = result[index]
                if (phone.stress != 0 && phone.symbol in setOf("e", "o")) {
                    result[index] = phone.copy(symbol = if (phone.symbol == "e") "ɛ" else "ɔ")
                }
            }
        }
        return result
    }
}
