package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketForcedCaptionSourceTest {
    private val vocabulary = forcedCaptionTestVocabulary()

    @Test fun knownNeighborhoodKeepsCentralUnicodeOccurrenceAndFullNativeSource() {
        val text = "Avant café l’été après."
        val start = "Avant ".toByteArray().size
        val end = "Avant café l’été".toByteArray().size
        val prepared = checkNotNull(PocketForcedCaptionSource.prepareNeighborhood(text, vocabulary, PocketCaptionNeighborhood(start, end)))
        assertEquals(listOf("Avant", "café", "l’été", "après"), sourceWords(text, prepared.source))
        assertEquals(listOf("café", "l’été"), sourceWords(text, prepared.target))
        assertEquals(1, prepared.firstRequiredWord)
        assertEquals(3, prepared.endRequiredWord)
        assertArrayEquals(ids("café l'été"), prepared.target.tokenIds)
        assertEquals(listOf(0, 1), prepared.target.wordIndices.filter { it >= 0 }.distinct())
        assertEquals(start, prepared.target.words.first().startByte)
        assertEquals(end, prepared.target.words.last().endByte)
    }

    @Test fun neighborhoodRejectsSplitScalarsWordsAndUnboundedSourceBeforeInference() {
        val text = "café next"
        for ((start, end) in listOf(-1 to 5, 0 to 0, 0 to 11, 4 to 5, 0 to 4, 1 to 5, 0 to 7, 5 to 6)) {
            assertNull("$start:$end", PocketForcedCaptionSource.prepareNeighborhood(text, vocabulary, PocketCaptionNeighborhood(start, end)))
        }
        val nineWords = "one two three four five six seven eight nine"
        assertTrue(PocketForcedCaptionSource.prepare(nineWords, vocabulary) != null)
        assertNull(PocketForcedCaptionSource.prepareNeighborhood(nineWords, vocabulary, PocketCaptionNeighborhood(0, 3)))
    }

    @Test fun repeatedNeighborhoodWordsRetainTheSelectedOccurrenceWithoutStringSearch() {
        val text = "café café café"
        val start = "café ".toByteArray().size
        val end = "café café".toByteArray().size
        val prepared = checkNotNull(PocketForcedCaptionSource.prepareNeighborhood(text, vocabulary, PocketCaptionNeighborhood(start, end)))
        assertEquals(1, prepared.firstRequiredWord)
        assertEquals(listOf(PocketForcedCaptionWord(start, end)), prepared.target.words)
        assertArrayEquals(ids("café"), prepared.target.tokenIds)
        // The native lattice decides whether this occurrence is acoustically ambiguous;
        // source parsing must not silently retarget it to the first matching spelling.
        assertEquals(3, prepared.source.words.size)
    }

    @Test fun allSevenLanguagesKeepOriginalWordsAndUtf8SpansWithoutRemovingAccents() {
        val text = "  Hello! ÉTÉ, Straße, mañana; l’estate coração IJsselmeer. "
        val request = checkNotNull(PocketForcedCaptionSource.prepare(text, vocabulary))
        assertEquals(listOf("Hello", "ÉTÉ", "Straße", "mañana", "l’estate", "coração", "IJsselmeer"), sourceWords(text, request))
        assertArrayEquals(ids("hello été straße mañana l'estate coração ijsselmeer"), request.tokenIds)
        assertEquals((0..6).toSet(), request.wordIndices.filter { it >= 0 }.toSet())
        assertEquals(6, request.wordIndices.count { it == -1 })
    }

    @Test fun decomposedAccentsAndRepeatedWordsRetainDistinctOriginalSourcePositions() {
        val text = "Cafe\u0301 café CAFE\u0301"
        val request = checkNotNull(PocketForcedCaptionSource.prepare(text, vocabulary))
        assertEquals(listOf("Cafe\u0301", "café", "CAFE\u0301"), sourceWords(text, request))
        assertArrayEquals(ids("café café café"), request.tokenIds)
        assertEquals(listOf(0, 7, 13), request.words.map { it.startByte })
        assertTrue(request.words.zipWithNext().all { (left, right) -> left.endByte < right.startByte })
    }

    @Test fun lexicalHyphensBecomeAcousticSeparatorsWithinOneSourceWord() {
        val text = "c’est-à-dire rendez‐vous alma‑gémea"
        val request = checkNotNull(PocketForcedCaptionSource.prepare(text, vocabulary))
        assertEquals(listOf("c’est-à-dire", "rendez‐vous", "alma‑gémea"), sourceWords(text, request))
        assertArrayEquals(ids("c'est à dire rendez vous alma gémea"), request.tokenIds)
        assertEquals(listOf(0, 1, 2), request.wordIndices.filter { it >= 0 }.distinct())
        val first = request.wordIndices.indexOfFirst { it == -1 }
        assertEquals(0, request.wordIndices[first - 1])
        assertEquals(0, request.wordIndices[first + 1])
    }

    @Test fun unicodeWhitespaceAndPunctuationDoNotMoveSourceRanges() {
        val text = "«été»\u00a0\u202Fcafé—mañana\nStraße"
        val request = checkNotNull(PocketForcedCaptionSource.prepare(text, vocabulary))
        assertEquals(listOf("été", "café", "mañana", "Straße"), sourceWords(text, request))
        assertArrayEquals(ids("été café mañana straße"), request.tokenIds)
    }

    @Test fun integerTargetsAreExactWhileUnverifiedDecimalReadingsFailClosed() {
        val text = "42 2026"
        assertArrayEquals(ids(text), checkNotNull(PocketForcedCaptionSource.prepare(text, vocabulary)).tokenIds)
        for (value in listOf("3.14", "12,50", "1,234.50", "1.234,50")) {
            assertNull(value, PocketForcedCaptionSource.prepare(value, vocabulary))
        }
    }

    @Test fun unknownSymbolsAndMissingCharactersNeverBecomeUnknownTokensOrGuessedWords() {
        for (text in listOf("hello 😀", "€20", "20%", "A&B", "C++", "@name", "hello\u0000world", "Ωμέγα", "a\uD800b")) {
            assertNull(text, PocketForcedCaptionSource.prepare(text, vocabulary))
        }
    }

    @Test fun unsupportedAndEmptySourcesHaveNoPartialAcceptedTarget() {
        for (text in listOf("", "  …!", "a".repeat(PocketCaptionPolicy.MAX_PHRASE_CHARACTERS + 1), "first 😀 last")) {
            assertNull(PocketForcedCaptionSource.prepare(text, vocabulary))
        }
    }

    @Test fun characterVocabularyParsingPreservesSpaceAndRejectsCorruptMappings() {
        val valid = "<s> 0\n<pad> 1\n</s> 2\n<unk> 3\n  4\na 5\né 6\n"
        val parsed = PocketForcedCaptionVocabulary.parse(valid, 7)
        assertEquals(4, parsed.token(' '.code))
        assertEquals(6, parsed.token('é'.code))
        val corrupt = listOf(
            valid.replace("  4", "_ 4"),
            valid.replace("é 6", "a 6"),
            valid.replace("é 6", "é 5"),
            valid.replace("é 6", "ab 6"),
            valid.replace("<s> 0", "<blank> 0"),
            valid.replace("é 6", "\uD800 6")
        )
        corrupt.forEach { assertThrows(IllegalArgumentException::class.java) { PocketForcedCaptionVocabulary.parse(it, 7) } }
    }

    @Test fun verifiedVocabularyControlLabelsAreAcceptedButNeverRequestedFromSourceText() {
        val tokens = "<s> 0\n<pad> 1\n</s> 2\n<unk> 3\n  4\na 5\n\u0097 6\n"
        val vocabulary = PocketForcedCaptionVocabulary.parse(tokens, 7)
        assertEquals(6, vocabulary.token(0x97))
        assertNull(PocketForcedCaptionSource.prepare("a\u0097a", vocabulary))
    }

    private fun ids(text: String): IntArray = text.codePoints().toArray().map { checkNotNull(vocabulary.token(it)) }.toIntArray()
    private fun sourceWords(text: String, request: PocketForcedCaptionRequest): List<String> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return request.words.map { bytes.copyOfRange(it.startByte, it.endByte).decodeToString() }
    }
}

/** A small explicit vocabulary exercises mapping; actual pinned-model tests use its full asset. */
internal fun forcedCaptionTestVocabulary(): PocketForcedCaptionVocabulary {
    val characters = (('a'..'z').map(Char::code) + ('0'..'9').map(Char::code) + listOf('\'', '-', '.', ',').map(Char::code) + (0x00C0..0x017F) + (0x0300..0x036F)).distinct()
    val lines = listOf("<s> 0", "<pad> 1", "</s> 2", "<unk> 3", "  4") + characters.mapIndexed { index, point -> "${String(Character.toChars(point))} ${index + 5}" }
    return PocketForcedCaptionVocabulary.parse(lines.joinToString("\n"), lines.size)
}
