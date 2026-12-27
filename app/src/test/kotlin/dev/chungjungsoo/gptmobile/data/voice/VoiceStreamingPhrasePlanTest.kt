package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStreamingPhrasePlanTest {
    @Test fun aShortUnpunctuatedTailStaysWithItsPhraseWithoutSplittingNamesOrMeasures() {
        for (text in listOf("The soft light fills the whole room", "Review the latest figures from Dr. Chen", "Set the next delay to 3.5 ms", "We can check the last few items now, ")) {
            val plan = VoiceStreamingPhrasePlan(text, emptyMap(), 1f)
            val phrase = requireNotNull(plan.next(6))
            assertEquals(text, phrase.text)
            assertEquals(text.indices.map { it..it }, phrase.sourceCharacters)
            assertEquals(null, plan.next(6))
        }
        val long = VoiceStreamingPhrasePlan("The soft light fills the whole room every day", emptyMap(), 1f)
        assertEquals("The soft light fills the whole ", long.next(6)?.text)
    }

    @Test fun aLongStreamingSentenceSplitsAtAnExistingClauseWithExactCaptionOffsets() {
        val first = "When the lights dim, "
        val input = first + "the audience can see the stars above the stage."
        val plan = VoiceStreamingPhrasePlan(input, emptyMap(), 1f)
        val phrases = generateSequence { plan.next(6) }.toList()
        assertEquals(first, phrases.first().text)
        assertEquals(input, phrases.joinToString("") { it.text })
        assertEquals(input.indices.map { it..it }, phrases.flatMap { it.sourceCharacters })
        val short = first + "the show begins."
        assertEquals(short, VoiceStreamingPhrasePlan(short, emptyMap(), 1f).next(6)?.text)
    }

    @Test fun aNearbySentenceEndingUsesTheSameSdkInputAndKeepsItsCaptionOffsets() {
        for (sentence in listOf("The soft light fills the whole room. ", "The soft light fills the whole room today! ")) {
            val input = sentence + "More follows."
            val plan = VoiceStreamingPhrasePlan(input, emptyMap(), 1f)
            val first = requireNotNull(plan.next(6))
            assertEquals(sentence, first.text)
            assertEquals(sentence.indices.map { it..it }, first.sourceCharacters)
            assertEquals("More follows.", plan.next(6)?.text)
            assertEquals(null, plan.next(6))
        }
        val longer = VoiceStreamingPhrasePlan("The soft light fills the whole room every single day.", emptyMap(), 1f)
        assertEquals("The soft light fills the whole ", longer.next(6)?.text)
    }

    @Test fun portugueseTransportContinuationPreservesDisplayedTextAndOriginalWordOffsets() {
        val text = "Hoje vamos passear pelas Furnas e visitar os nossos amigos antes de voltar para casa."
        val plan = VoiceStreamingPhrasePlan(text, VoicePronunciationDictionary.EMPTY, 1f, preferCompleteClauses = true)
        val phrases = generateSequence { plan.next(6) }.toList()
        assertTrue(phrases.size > 1)
        assertTrue(phrases.first().text.trimEnd().endsWith(","))
        assertTrue(phrases.last().text.endsWith("."))
        assertTrue(phrases.all { it.text.length == it.sourceCharacters.size && it.text.length <= 240 })
        val mapped = phrases.flatMap { it.sourceCharacters }.filterNot(IntRange::isEmpty)
        assertEquals(text.indices.map { it..it }, mapped)
        for (phrase in phrases) {
            assertTrue(phrase.sourceCharacters.indices.all { index -> !phrase.sourceCharacters[index].isEmpty() || phrase.text[index] == ',' })
        }
    }

    @Test fun portugueseTransportPrefersAnExistingClauseAndNeverAddsPunctuationToAQuestion() {
        val first = "Hoje vamos passear pelas Furnas, "
        val text = first + "depois vamos visitar os nossos amigos. Tudo bem?"
        val plan = VoiceStreamingPhrasePlan(text, VoicePronunciationDictionary.EMPTY, 1f, preferCompleteClauses = true)
        val phrases = generateSequence { plan.next(8) }.toList()
        assertEquals(first, phrases.first().text)
        assertEquals(first.indices.map { it..it }, phrases.first().sourceCharacters)
        assertEquals("Tudo bem?", phrases.last().text)
        assertTrue(phrases.last().sourceCharacters.none(IntRange::isEmpty))
    }

    @Test fun aLongSavedReplyIsSplitBeforeInferenceWithoutLosingItsText() {
        val text = "A complete sentence with useful details. ".repeat(120).trimEnd()
        val plan = VoiceStreamingPhrasePlan(text, emptyMap(), .5f)
        val phrases = generateSequence { plan.next(8) }.toList()
        assertTrue(phrases.size > 50)
        assertTrue(phrases.all { it.text.length <= 64 })
        assertEquals(text, phrases.joinToString("") { it.text })
        for (phrase in phrases) {
            assertEquals(phrase.text, phrase.sourceCharacters.joinToString("") { text.substring(it) })
        }
    }

    @Test fun pronunciationExpansionsKeepOriginalCaptionOffsetsInLaterPhrases() {
        val text = "Here are the first words. Sentoria is ready."
        val plan = VoiceStreamingPhrasePlan(text, mapOf("sentoria" to "sen toria"), 1f)
        val phrases = generateSequence { plan.next(4) }.toList()
        assertTrue(phrases.size > 1)
        assertEquals("Here are the first words. sen toria is ready.", phrases.joinToString("") { it.text })
        val phrase = phrases.first { "sen" in it.text }
        val start = phrase.text.indexOf("sen")
        val startByte = phrase.text.substring(0, start).toByteArray(Charsets.UTF_8).size
        val mapped = VoiceStreamFrames(phrase.text, sourceCharacters = phrase.sourceCharacters).accept(
            VoicePcmChunk(floatArrayOf(.1f), wordCues = listOf(VoiceWordCue(startByte, startByte + 3, 0, 1)))
        )
        val original = text.indexOf("Sentoria")
        assertEquals(original until original + "Sentoria".length, mapped.single().range)
    }

    @Test fun unbrokenUnicodeTextDoesNotSplitSurrogatesOrDropCombiningMarks() {
        for (separator in listOf("", " ")) {
            val text = List(100) { "🙂xe\u0301" }.joinToString(separator)
            val plan = VoiceStreamingPhrasePlan(text, emptyMap(), .5f)
            val phrases = generateSequence { plan.next(8) }.toList()
            assertEquals(text, phrases.joinToString("") { it.text })
            assertTrue(phrases.size > 1)
            assertTrue(phrases.all { it.text.length <= 64 })
            assertTrue(phrases.all { !it.text.first().isLowSurrogate() && !it.text.last().isHighSurrogate() })
            assertTrue(phrases.all { it.text.first() != '\u0301' })
            assertFalse(phrases.any { it.text.isBlank() })
        }
    }

    @Test fun sdkCorrectionsUseFullSymbolicTermsAndKeepOriginalWordCues() {
        val text = "São uses C++ and C# with .NET."
        val plan = VoiceStreamingPhrasePlan(text, mapOf("São" to "sow", "C++" to "see plus plus", "C#" to "see sharp", ".NET" to "dot net"), 1f)
        val phrases = generateSequence { plan.next(4) }.toList()
        assertEquals("sow uses see plus plus and see sharp with dot net.", phrases.joinToString("") { it.text })
        val phrase = phrases.first { "sharp" in it.text }
        val start = phrase.text.indexOf("sharp")
        val range = phrase.sourceCharacters[start]
        assertEquals("C#", text.substring(range))
        assertTrue(phrase.sourceCharacters.subList(start, start + 5).all { it == range })
    }

    @Test fun aPronunciationGroupMustFitWholeWithinTheRateDependentCharacterCeiling() {
        val input = "Sentoria"
        val pronunciation = List(8) { "pronouncing" }.joinToString(" ")
        val overrides = mapOf(input to pronunciation)
        assertEquals(95, pronunciation.length)
        assertTrue(VoicePronunciationOverrides.valid(input, pronunciation))

        val slow = VoiceStreamingPhrasePlan(input, overrides, .5f)
        val failure = assertThrows(IllegalArgumentException::class.java) { slow.next(4) }
        assertEquals("STREAM_INPUT_LIMIT", failure.message)

        val normal = VoiceStreamingPhrasePlan(input, overrides, 1f)
        val phrase = normal.next(4)!!
        assertEquals(pronunciation, phrase.text)
        assertTrue(phrase.text.length <= 128)
        assertEquals(List(pronunciation.length) { input.indices }, phrase.sourceCharacters)
        assertEquals(null, normal.next(4))
    }

    @Test fun literalFallbackKeepsSingleCharacterCorrectionsAndContextualNamesWhole() {
        val name = "Dr. " + "A".repeat(80)
        for ((input, overrides) in listOf("X" to mapOf("X" to "spoken".repeat(13)), name to emptyMap())) {
            val slow = VoiceStreamingPhrasePlan(input, overrides, .5f)
            assertEquals("STREAM_INPUT_LIMIT", assertThrows(IllegalArgumentException::class.java) { slow.next(4) }.message)
            val normal = VoiceStreamingPhrasePlan(input, overrides, 1f)
            assertEquals(overrides[input] ?: input, normal.next(4)!!.text)
            assertEquals(null, normal.next(4))
        }
    }

    @Test fun separatorAfterTheExactCharacterCeilingRemainsInTheFollowingChunk() {
        val input = "a".repeat(128) + " b"
        val plan = VoiceStreamingPhrasePlan(input, emptyMap(), 1f)
        val first = plan.next(8)!!
        val second = plan.next(8)!!

        assertEquals("a".repeat(128), first.text)
        assertEquals(" b", second.text)
        assertEquals(listOf(128..128, 129..129), second.sourceCharacters)
        assertEquals(input, first.text + second.text)
        assertEquals(null, plan.next(8))
    }

    @Test fun repeatedWhitespaceBoundariesRemainExactAtEveryCharacterCeiling() {
        for ((speed, ceiling) in listOf(.5f to 64, 1f to 128, 1.5f to 192)) {
            for (separator in listOf(" ", "\t", "\n", " \t\n")) {
                for (width in listOf(ceiling - separator.length, ceiling)) {
                    val input = listOf("a".repeat(ceiling), "b".repeat(width), "c".repeat(width), "end").joinToString(separator)
                    val plan = VoiceStreamingPhrasePlan(input, emptyMap(), speed)
                    val phrases = generateSequence { plan.next(4) }.toList()

                    assertEquals(input, phrases.joinToString("") { it.text })
                    assertTrue(phrases.all { it.text.length <= ceiling && it.text.isNotBlank() })
                    for (phrase in phrases) {
                        assertEquals(phrase.text, phrase.sourceCharacters.joinToString("") { input.substring(it) })
                    }
                }
            }
        }
    }

    @Test fun anUnbrokenWordDoesNotGainASeparatorAtTheSameCharacterBoundary() {
        for (length in listOf(1, 64, 127, 128, 129, 256, 257, 513)) {
            val input = "a".repeat(length - 1) + "b"
            val plan = VoiceStreamingPhrasePlan(input, emptyMap(), 1f)
            val phrases = generateSequence { plan.next(8) }.toList()

            assertEquals(input, phrases.joinToString("") { it.text })
            assertTrue(phrases.all { it.text.length <= 128 && it.text.none(Char::isWhitespace) })
            assertEquals(input.indices.map { it..it }, phrases.flatMap { it.sourceCharacters })
        }
    }

    @Test fun aWhitespaceTailDoesNotCreateAStandaloneSpeechRequest() {
        val plan = VoiceStreamingPhrasePlan("a".repeat(128) + " \t\n", emptyMap(), 1f)

        assertEquals("a".repeat(128), plan.next(8)!!.text)
        assertEquals(null, plan.next(8))
        assertEquals(null, plan.next(8))
        assertEquals(null, VoiceStreamingPhrasePlan(" \t\n", emptyMap(), 1f).next(8))
    }

    @Test fun aSeparatorMustFitWithSpeechWithoutWideningTheCharacterCeiling() {
        val fitting = "a".repeat(128) + " ".repeat(127) + "b"
        val fittingPlan = VoiceStreamingPhrasePlan(fitting, emptyMap(), 1f)
        val fittingPhrases = generateSequence { fittingPlan.next(8) }.toList()
        assertEquals(fitting, fittingPhrases.joinToString("") { it.text })
        assertTrue(fittingPhrases.all { it.text.length <= 128 && it.text.isNotBlank() })

        for (tail in listOf(" ".repeat(128) + "b", " ".repeat(127) + "🙂")) {
            val plan = VoiceStreamingPhrasePlan("a".repeat(128) + tail, emptyMap(), 1f)
            assertEquals("a".repeat(128), plan.next(8)!!.text)
            val failure = assertThrows(IllegalArgumentException::class.java) { plan.next(8) }
            assertEquals("STREAM_INPUT_LIMIT", failure.message)
        }
    }
}
