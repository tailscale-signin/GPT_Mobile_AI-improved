package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PortugueseSpeechFrontendTest {
    private val mainland = VoicePortugueseProfile()
    private fun saoMiguel(strength: Float = 1f) = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, strength)

    @Test fun pinnedInventoryKeepsNasalDiphthongAtomicAndStressSeparate() {
        assertEquals(53, PortugueseSpeechFrontend.symbols.size)
        assertEquals(53, PortugueseSpeechFrontend.symbols.toSet().size)
        val bread = PortugueseSpeechFrontend.plan("pão").single()
        assertArrayEquals(longArrayOf(1, 17, 52, 2), bread.tokens)
        assertArrayEquals(longArrayOf(0, 0, 1, 0), bread.stress)
        assertArrayEquals(intArrayOf(-1, 0, 0, -1), bread.tokenWords)
        assertEquals("ɐ̃ʊ̃", PortugueseSpeechFrontend.symbols[52])
        assertFalse("y" in PortugueseSpeechFrontend.symbols)
        assertFalse("ø" in PortugueseSpeechFrontend.symbols)
    }

    @Test fun publisherGoldenVectorsMatchTokensAndStressExactly() {
        for (golden in PortugueseSpeechGoldenVectors.cases) {
            val encoded = PortugueseSpeechFrontend.plan(golden.text, maxTokens = 512).single()
            assertArrayEquals(golden.text, golden.tokens, encoded.tokens)
            assertArrayEquals(golden.text, golden.stress, encoded.stress)
        }
    }

    @Test fun naturalPlaybackCompletesUnpunctuatedPhrasesWithoutInventingCaptionText() {
        val text = "🙂 Olá, São Miguel"
        val raw = PortugueseSpeechFrontend.plan(text).single()
        val completed = PortugueseSpeechFrontend.planForPlayback(text, mainland, 128).single()
        assertArrayEquals(raw.tokens.dropLast(1).toLongArray() + longArrayOf(6, 2), completed.tokens)
        assertArrayEquals(raw.stress.dropLast(1).toLongArray() + longArrayOf(0, 0), completed.stress)
        assertArrayEquals(raw.tokenWords.dropLast(1).toIntArray() + intArrayOf(-1, -1), completed.tokenWords)
        assertEquals(raw.words, completed.words)
        assertEquals(listOf("Olá", "São", "Miguel"), displayedWords(text, listOf(completed)))
        val question = PortugueseSpeechFrontend.planForPlayback("Tudo bem?", mainland, 128).single()
        assertEquals(7L, question.tokens[question.tokens.lastIndex - 1])
        assertEquals(1, question.tokens.count { it == 7L })
        assertFalse(6L in question.tokens)
    }

    @Test fun naturalPlaybackUsesBoundedContinuationPausesAndKeepsEveryOriginalWord() {
        val text = "Hoje vamos passear pelas Furnas e comer pão com queijo, depois podemos voltar ao mar"
        val plans = PortugueseSpeechFrontend.planForPlayback(text, saoMiguel(), 32)
        assertTrue(plans.size > 1)
        assertEquals(displayedWords(text, PortugueseSpeechFrontend.plan(text, saoMiguel(), 32)), displayedWords(text, plans))
        for (plan in plans) {
            assertTrue(plan.tokens.size <= 32)
            assertEquals(2L, plan.tokens.last())
            val end = plan.tokens.lastIndex - 1
            assertTrue(plan.tokens[end] in setOf(5L, 6L, 7L, 8L, 9L, 10L, 15L, 16L))
            assertEquals(-1, plan.tokenWords[end])
            assertEquals(0L, plan.stress[end])
        }
        assertEquals(6L, plans.last().tokens[plans.last().tokens.lastIndex - 1])
    }

    @Test fun normalizationRetainsOriginalUtf8SpansForEmojiNfdCurrencyAndTime() {
        val original = "🙂 Cafe\u0301: 1.250,50 € às 10h30."
        val plans = PortugueseSpeechFrontend.plan(original)
        assertEquals(listOf("Cafe\u0301", "1.250,50 €", "às", "10h30"), displayedWords(original, plans))
        val words = plans.flatMap { it.words }
        assertEquals("🙂 ".toByteArray(Charsets.UTF_8).size, words.first().startByte)
        val numeric = words[1]
        val numericTokens = plans.flatMap { plan ->
            plan.tokens.indices.filter { plan.tokenWords[it] >= 0 && plan.words[plan.tokenWords[it]] == numeric }
        }
        assertTrue(numericTokens.size > 20)
        assertArrayEquals(
            PortugueseSpeechFrontend.plan("Café").single().tokens,
            PortugueseSpeechFrontend.plan("Cafe\u0301").single().tokens
        )
    }

    @Test fun mobileChunksKeepEveryWordAndWholeNumberExpansion() {
        val original = "Hoje vamos passear pelas Furnas e comer pão. Depois são 12 euros para o jardim."
        val plans = PortugueseSpeechFrontend.plan(original, maxTokens = 30)
        assertTrue(plans.size > 1)
        assertEquals(
            listOf("Hoje", "vamos", "passear", "pelas", "Furnas", "e", "comer", "pão", "Depois", "são", "12", "euros", "para", "o", "jardim"),
            displayedWords(original, plans)
        )
        for (plan in plans) {
            assertTrue(plan.tokens.size <= 30)
            assertEquals(1L, plan.tokens.first())
            assertEquals(2L, plan.tokens.last())
            assertEquals(plan.tokens.size, plan.stress.size)
            assertEquals(plan.tokens.size, plan.tokenWords.size)
            assertTrue(plan.tokens.drop(1).dropLast(1).all { it == 3L || it in 5L..52L })
            assertTrue(plan.stress.all { it in 0L..1L })
            assertEquals(plan.words.indices.toSet(), plan.tokenWords.filter { it >= 0 }.toSet())
        }
    }

    @Test fun finalSAssimilationUsesFollowingWordAndRespectsPunctuation() {
        assertEquals("z", wordPhones("os olhos", "os").last())
        assertEquals("ʒ", wordPhones("os dias", "os").last())
        assertEquals("ʃ", wordPhones("os carros", "os").last())
        assertEquals("ʃ", wordPhones("os, olhos", "os").last())
        assertEquals("e", wordPhones("Já leste?", "leste")[1])
        assertEquals("ɛ", wordPhones("A leste.", "leste")[1])
    }

    @Test fun accentCoverageChangesOnlySupportedStressedFinalRhotic() {
        val text = "Quero comer, passear, cantar e ver o mar por prazer. O açúcar é melhor."
        val light = PortugueseSpeechFrontend.plan(text, saoMiguel(.5f))
        val expanded = PortugueseSpeechFrontend.plan(text, saoMiguel())
        assertEquals(setOf("azores.final-r.examples.v1"), light.flatMap { it.appliedRules }.toSet())
        assertEquals(setOf("azores.final-r.oxytone.v1"), expanded.flatMap { it.appliedRules }.toSet())
        for (word in listOf("comer", "passear")) {
            assertEquals(wordPhones(text, word).dropLast(1), wordPhones(text, word, saoMiguel(.5f)))
        }
        for (word in listOf("comer", "passear", "cantar", "ver", "mar", "prazer", "melhor")) {
            assertEquals(wordPhones(text, word).dropLast(1), wordPhones(text, word, saoMiguel()))
        }
        for (word in listOf("Quero", "por", "açúcar")) {
            assertEquals(wordPhones(text, word), wordPhones(text, word, saoMiguel()))
        }
        assertEquals(wordPhones(text, "cantar"), wordPhones(text, "cantar", saoMiguel(.5f)))
        assertEquals(displayedWords(text, PortugueseSpeechFrontend.plan(text)), displayedWords(text, expanded))
    }

    @Test fun mainlandOtherIslandsAndUnsupportedFrontVowelsRemainUnchanged() {
        val text = "Vou comer e passear nas Furnas."
        val baseline = PortugueseSpeechFrontend.plan(text).single()
        assertArrayEquals(baseline.tokens, PortugueseSpeechFrontend.plan(text, saoMiguel(0f)).single().tokens)
        assertArrayEquals(baseline.tokens, PortugueseSpeechFrontend.plan(text, saoMiguel(.24f)).single().tokens)
        for (island in VoiceAzoresIsland.entries.filter { it != VoiceAzoresIsland.SAO_MIGUEL }) {
            val profile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, island)
            assertArrayEquals(island.name, baseline.tokens, PortugueseSpeechFrontend.plan(text, profile).single().tokens)
        }
        assertEquals(wordPhones(text, "Furnas"), wordPhones(text, "Furnas", saoMiguel()))
        assertEquals(wordPhones(text, "comer", saoMiguel(.5f)), wordPhones(text, "comer", saoMiguel(.25f)))
    }

    @Test fun noSpeechAndUnrepresentableInputsNeverReachNativeModel() {
        for (text in listOf("", "   ", "🙂", "... !!!", "h")) assertTrue(PortugueseSpeechFrontend.plan(text).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.plan("\uD800") }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.plan("a".repeat(4097)) }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.plan("9".repeat(25)) }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.plan("p".repeat(127)) }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.plan("12,50 €", maxTokens = 6) }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.plan("ð") }
    }

    @Test fun unicodeDecimalDigitsAndRepeatedPunctuationHaveStableMeaning() {
        assertArrayEquals(PortugueseSpeechFrontend.plan("12 euros").single().tokens, PortugueseSpeechFrontend.plan("١٢ euros").single().tokens)
        assertArrayEquals(PortugueseSpeechFrontend.plan("Sim!").single().tokens, PortugueseSpeechFrontend.plan("Sim!!!").single().tokens)
        val ordinary = PortugueseSpeechFrontend.plan("12,50 € às 10h30").single().tokens
        for (space in listOf("\u00A0", "\u202F", "\u2003", "\u0085", "\u001C")) {
            val original = "12,50$space€ às${space}10h30"
            val plans = PortugueseSpeechFrontend.plan(original)
            assertArrayEquals(ordinary, plans.single().tokens)
            assertEquals(listOf("12,50$space€", "às", "10h30"), displayedWords(original, plans))
        }
        assertEquals("é nove horas", PortugueseSpeechText.normalize("é 9h").text)
        assertEquals("énoveh", PortugueseSpeechText.normalize("é9h").text)
    }

    private fun displayedWords(text: String, plans: List<PortugueseSpeechFrontend.Encoded>): List<String> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return plans.flatMap { plan -> plan.words.map { String(bytes, it.startByte, it.endByte - it.startByte, Charsets.UTF_8) } }
    }

    private fun wordPhones(text: String, word: String, profile: VoicePortugueseProfile = mainland): List<String> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val plans = PortugueseSpeechFrontend.plan(text, profile)
        for (plan in plans) {
            val wordIndex = plan.words.indexOfFirst { String(bytes, it.startByte, it.endByte - it.startByte, Charsets.UTF_8) == word }
            if (wordIndex >= 0) return plan.tokens.indices.filter { plan.tokenWords[it] == wordIndex }.map { PortugueseSpeechFrontend.symbols[plan.tokens[it].toInt()] }
        }
        error("Missing original word: $word")
    }
}
