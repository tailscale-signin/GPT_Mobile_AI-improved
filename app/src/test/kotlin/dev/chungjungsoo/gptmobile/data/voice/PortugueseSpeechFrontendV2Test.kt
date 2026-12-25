package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PortugueseSpeechFrontendV2Test {
    @Test fun publisherDifficultVectorsMatchBothTokensAndStress() {
        val source = requireNotNull(javaClass.getResourceAsStream("/voice/portuguese-v2-publisher-vectors.tsv"))
        var count = 0
        source.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith('#') }.forEach { line ->
                val fields = line.split('\t')
                val text = fields[0].replace("\\t", "\t").replace("\\n", "\n").replace("\\r", "\r").replace("\\\\", "\\")
                val actual = PortugueseSpeechFrontend.planV2(text, maxTokens = 512).single()
                assertArrayEquals(text, fields[1].split(',').map(String::toLong).toLongArray(), actual.tokens)
                assertArrayEquals(text, fields[2].split(',').map(String::toLong).toLongArray(), actual.stress)
                count++
            }
        }
        assertEquals(99, count)
    }

    @Test fun legacyPhonemizerKeepsItsOwnPronunciationWhenEnhancedVoicesAreUsed() {
        val text = "Amanhã o padeiro vai à padaria."
        val before = PortugueseSpeechFrontend.plan(text, maxTokens = 512).single()
        val enhanced = PortugueseSpeechFrontend.planV2(text, maxTokens = 512).single()
        val after = PortugueseSpeechFrontend.plan(text, maxTokens = 512).single()
        assertArrayEquals(before.tokens, after.tokens)
        assertArrayEquals(before.stress, after.stress)
        assertFalse(before.tokens.contentEquals(enhanced.tokens))
        assertEquals(before.words, enhanced.words)
        assertNotEquals(PortugueseSpeechFrontend.VERSION, PortugueseSpeechFrontend.V2_VERSION)
    }

    @Test fun upgradedOrthographyPreservesPortuguesePronunciationWithoutChangingDisplayedWords() {
        for ((new, old) in listOf("fatura" to "factura", "arquiteto" to "arquitecto", "heroico" to "heróico", "seção" to "secção")) {
            val newPlan = PortugueseSpeechFrontend.planV2(new).single()
            val oldPlan = PortugueseSpeechFrontend.planV2(old).single()
            assertArrayEquals(new, oldPlan.tokens, newPlan.tokens)
            assertArrayEquals(new, oldPlan.stress, newPlan.stress)
            assertEquals(listOf(new), displayed(new, listOf(newPlan)))
        }
        assertFalse(PortugueseSpeechFrontend.planV2("fato").single().tokens.contentEquals(PortugueseSpeechFrontend.planV2("facto").single().tokens))
        assertFalse(PortugueseSpeechFrontend.planV2("pato").single().tokens.contentEquals(PortugueseSpeechFrontend.planV2("pacto").single().tokens))
    }

    @Test fun contextualReadingsSeparateSauceSoakingAndBundleWithoutChangingCaptions() {
        assertEquals("o", stressed("molho de tomate", "molho"))
        assertEquals("o", stressed("bacalhau de molho de véspera", "molho"))
        assertEquals("ɔ", stressed("um molho de coentros", "molho"))
        assertEquals("ɔ", stressed("eu sempre molho o pão", "molho"))
        assertEquals("e", stressed("tenho sede", "sede"))
        assertEquals("ɛ", stressed("a sede da junta", "sede"))
        assertEquals("e", stressed("vou colher uvas", "colher"))
        assertEquals("ɛ", stressed("uma colher de sopa", "colher"))
        assertEquals("e", stressed("já leste o livro", "leste"))
        assertEquals("ɛ", stressed("do lado leste do monte", "leste"))
    }

    @Test fun enhancedPlaybackKeepsUnicodeNumberSpansAndBoundedNaturalPhrases() {
        val text = "🙂 Cafe\u0301: 1.250,50 € às 10h30. Amanhã o padeiro vai à padaria e depois vamos passear junto ao mar"
        val plans = PortugueseSpeechFrontend.planForPlaybackV2(text, VoicePortugueseProfile(), 80)
        assertTrue(plans.size > 1)
        assertEquals(
            listOf("Cafe\u0301", "1.250,50 €", "às", "10h30", "Amanhã", "o", "padeiro", "vai", "à", "padaria", "e", "depois", "vamos", "passear", "junto", "ao", "mar"),
            displayed(text, plans)
        )
        for (plan in plans) {
            assertTrue(plan.tokens.size <= 80)
            assertEquals(plan.tokens.size, plan.stress.size)
            assertEquals(plan.tokens.size, plan.tokenWords.size)
            assertEquals(1L, plan.tokens.first())
            assertEquals(2L, plan.tokens.last())
        }
        assertEquals(6L, plans.last().tokens[plans.last().tokens.lastIndex - 1])
        assertEquals(-1, plans.last().tokenWords[plans.last().tokenWords.lastIndex - 1])
    }

    @Test fun enhancedAzoresProfileRetainsExplicitRuleCoverageAndOriginalWords() {
        val text = "Amanhã quero comer e passear nas Furnas."
        val mainland = PortugueseSpeechFrontend.planV2(text, maxTokens = 512).single()
        val azores = PortugueseSpeechFrontend.planV2(
            text,
            VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL),
            maxTokens = 512
        ).single()
        assertEquals(mainland.words, azores.words)
        assertEquals(setOf("azores.final-r.oxytone.v1"), azores.appliedRules)
        assertEquals(mainland.tokens.size - 2, azores.tokens.size)
        assertEquals(displayed(text, listOf(mainland)), displayed(text, listOf(azores)))
    }

    @Test fun enhancedEmptyMalformedAndOversizedInputsRemainBounded() {
        for (text in listOf("", "🙂", "... !!!", "h")) assertTrue(PortugueseSpeechFrontend.planV2(text).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.planV2("\uD800") }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.planV2("a".repeat(4097)) }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.planV2("12,50 €", maxTokens = 6) }
        assertThrows(IllegalArgumentException::class.java) { PortugueseSpeechFrontend.planV2("ð") }
    }

    private fun displayed(text: String, plans: List<PortugueseSpeechFrontend.Encoded>): List<String> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return plans.flatMap { plan -> plan.words.map { String(bytes, it.startByte, it.endByte - it.startByte, Charsets.UTF_8) } }
    }

    private fun stressed(text: String, word: String): String {
        val plan = PortugueseSpeechFrontend.planV2(text, maxTokens = 512).single()
        val index = displayed(text, listOf(plan)).indexOf(word)
        val token = plan.tokens.indices.single { plan.tokenWords[it] == index && plan.stress[it] == 1L }
        return PortugueseSpeechFrontend.symbols[plan.tokens[token].toInt()]
    }
}
