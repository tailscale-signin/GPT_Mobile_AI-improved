package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.PocketForcedAlignment
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Controlled native results verify the boundary contract, not a model's acoustic accuracy. */
class PocketForcedCaptionAlignerTest {
    @Test fun openPrefixReturnsOnlyWholeSourceWordsWithoutForcingFutureTokens() {
        val fixture = Fixture { samples, _, _, _ -> forcedCaptionResult(4, samples.size) }
        fixture.open().use { engine ->
            assertTrue(engine.supportsOpenPrefix)
            assertTrue(PocketCaptionAlignmentCapability.COMPLETE_WINDOW in engine.capabilities)
            val source = "  CAFE\u0301 prêt bientôt"
            val result = engine.alignPrefix(source, FloatArray(24_000), "fr-FR", 2_400, false) {}
            assertEquals(PocketCaptionStatus.ALIGNED, result.status)
            assertEquals(listOf("CAFE\u0301"), result.cues.map { source.toByteArray().copyOfRange(it.startByte, it.endByte).decodeToString() })
            assertEquals(listOf(2_400 to false), fixture.prefixes)
            assertTrue(fixture.contexts.isEmpty())
        }
    }

    @Test fun incompleteNativePrefixAndTrailingSeparatorCannotEscapeSourceValidation() {
        for (count in listOf(0, 2, 5, 6, 10)) {
            val fixture = Fixture { samples, _, _, _ -> forcedCaptionResult(count, samples.size) }
            fixture.open().use { engine ->
                val result = engine.alignPrefix("café prêt", FloatArray(24_000), "fr-FR", 0, false) {}
                assertEquals("count=$count", PocketCaptionStatus.INVALID_TIMING, result.status)
                assertTrue(result.cues.isEmpty())
            }
        }
    }

    @Test fun pendingPrefixDoesNotFallBackToBatchAlignmentAndCapabilityMustBeExplicit() {
        val pending = Fixture { samples, _, _, _ -> forcedCaptionResult(0, samples.size, status = "PREFIX_PENDING") }
        pending.open().use { engine ->
            assertEquals(PocketCaptionStatus.BUFFERING, engine.alignPrefix("hello later", FloatArray(24_000), "en-US", 0, false) {}.status)
            assertEquals(1, pending.calls)
        }
        val legacy = Fixture(prefixSupported = false)
        legacy.open().use { engine ->
            assertFalse(engine.supportsOpenPrefix)
            assertEquals(PocketCaptionStatus.PHRASE_TIMING, engine.alignPrefix("hello later", FloatArray(24_000), "en-US", 0, false) {}.status)
            assertEquals(0, legacy.calls)
        }
    }

    @Test fun prefixSourceAndAudioBoundsAreEnforcedBeforeNativeAndFinalSourceIsExplicit() {
        val fixture = Fixture()
        fixture.open().use { engine ->
            assertEquals(PocketCaptionStatus.TEXT_LIMIT, engine.alignPrefix("a b c d e f g h i", FloatArray(24_000), "en-US", 0, false) {}.status)
            assertEquals(PocketCaptionStatus.AUDIO_LIMIT, engine.alignPrefix("hello", FloatArray(144_001), "en-US", 0, false) {}.status)
            assertEquals(0, fixture.calls)
            assertEquals(PocketCaptionStatus.ALIGNED, engine.alignPrefix("hello", FloatArray(24_000), "en-US", 0, true) {}.status)
            assertEquals(listOf(0 to true), fixture.prefixes)
        }
    }

    @Test fun knownNeighborhoodPublishesOnlyCompleteCentralWordsWithOriginalByteOwnership() {
        val text = "avant café prêt après"
        val start = "avant ".toByteArray().size
        val end = "avant café prêt".toByteArray().size
        val fixture = Fixture()
        fixture.open().use { engine ->
            val result = engine.alignNeighborhood(text, FloatArray(24_000), "fr-FR", PocketCaptionNeighborhood(start, end)) {}
            assertEquals(PocketCaptionStatus.ALIGNED, result.status)
            assertEquals(listOf(1 to 3), fixture.neighborhoods)
            assertEquals(listOf(0, 1, 2, 3), fixture.neighborhoodOwners.filter { it >= 0 }.distinct())
            assertEquals(listOf("café", "prêt"), result.cues.map { text.toByteArray().copyOfRange(it.startByte, it.endByte).decodeToString() })
            assertEquals(start, result.cues.first().startByte)
            assertEquals(end, result.cues.last().endByte)
            assertEquals(1, fixture.calls)
        }
    }

    @Test fun rejectedNeighborhoodCannotPublishAmbiguousSourceCandidates() {
        val fixture = Fixture { samples, _, _, _ -> forcedCaptionResult(0, samples.size, status = "AMBIGUOUS_SOURCE") }
        fixture.open().use { engine ->
            val result = engine.alignNeighborhood("go go later", FloatArray(24_000), "en-US", PocketCaptionNeighborhood(3, 5)) {}
            assertEquals(PocketCaptionStatus.ACOUSTIC_REJECTION, result.status)
            assertTrue(result.cues.isEmpty())
        }
    }

    @Test fun neighborhoodSourceCutsAndUnexpectedNeighborSpansCannotEscapeValidation() {
        val fixture = Fixture { samples, _, tokens, _ -> forcedCaptionResult(tokens.size + 1, samples.size) }
        fixture.open().use { engine ->
            assertEquals(PocketCaptionStatus.UNSUPPORTED_TEXT, engine.alignNeighborhood("avant café après", FloatArray(24_000), "fr-FR", PocketCaptionNeighborhood(7, 10)) {}.status)
            assertEquals(0, fixture.calls)
            val result = engine.alignNeighborhood("avant café après", FloatArray(24_000), "fr-FR", PocketCaptionNeighborhood(6, 11)) {}
            assertEquals(PocketCaptionStatus.INVALID_TIMING, result.status)
            assertTrue(result.cues.isEmpty())
        }
    }

    @Test fun acceptedTokenIntervalsKeepExactSourceBytesAndOriginal24kFrameDomain() {
        val original = FloatArray(12_000) { (it % 71 - 35) / 100f }
        val fixture = Fixture { samples, rate, tokens, _ ->
            assertArrayEquals(original, samples, 0f)
            assertEquals(24_000, rate)
            forcedCaptionResult(tokens.size, samples.size)
        }
        val engine = fixture.open()
        val text = "  CAFE\u0301 prêt! "
        val result = engine.align(text, original, "fr-FR") {}
        assertEquals(PocketCaptionStatus.ALIGNED, result.status)
        assertEquals(listOf("CAFE\u0301", "prêt"), result.cues.map { text.toByteArray().copyOfRange(it.startByte, it.endByte).decodeToString() })
        assertEquals(listOf(240L to 1_920L, 2_640L to 4_320L), result.cues.map { it.startFrame to it.endFrame })
        assertTrue(result.cues.all { it.provenance == VoiceWordCueProvenance.FORCED_ALIGNMENT && it.finalEnd })
        assertFalse(fixture.released)
        engine.close()
        engine.close()
        assertTrue(fixture.released)
        assertEquals(1, fixture.closed)
    }

    @Test fun streamingContextIsExplicitBoundedAndNeverInheritedByWholeUtterances() {
        val fixture = Fixture()
        fixture.open().use { engine ->
            val pcm = FloatArray(24_000)
            assertEquals(PocketCaptionStatus.ALIGNED, engine.alignWindow("hello", pcm, "en-US", 6_000, 4_800) {}.status)
            assertEquals(PocketCaptionStatus.ALIGNED, engine.align("hello", pcm, "en-US") {}.status)
            assertEquals(listOf(6_000 to 4_800, 0 to 0), fixture.contexts)
            for ((leading, trailing) in listOf(-1 to 0, 0 to -1, 12_001 to 0, 0 to 12_001, 12_000 to 12_000)) {
                assertEquals(PocketCaptionStatus.INVALID_TIMING, engine.alignWindow("hello", pcm, "en-US", leading, trailing) {}.status)
            }
            assertEquals(2, fixture.calls)
        }
    }

    @Test fun selectedLanguageIsRequiredOnEveryCallAndAllSevenProfilesAreSupported() {
        val fixture = Fixture()
        val engine = fixture.open()
        for (language in listOf("en-US", "fr-FR", "de-DE", "es-ES", "it-IT", "pt-BR", "nl-NL")) {
            assertEquals(language, PocketCaptionStatus.ALIGNED, engine.align("hello", FloatArray(12_000), language) {}.status)
        }
        assertEquals(7, fixture.calls)
        assertEquals(PocketCaptionStatus.UNSUPPORTED_LANGUAGE, engine.align("hello", FloatArray(12_000), "ja-JP") {}.status)
        assertEquals(PocketCaptionStatus.UNSUPPORTED_LANGUAGE, engine.align("hello", FloatArray(12_000)) {}.status)
        assertEquals(7, fixture.calls)
        engine.close()
    }

    @Test fun silenceWrongTextAndImpossiblePathNeverProduceWordCues() {
        for (status in listOf("SILENCE", "TEXT_MISMATCH", "NO_PATH")) {
            val fixture = Fixture { samples, _, _, _ -> forcedCaptionResult(0, samples.size, status = status) }
            val engine = fixture.open()
            val result = engine.align("absent words", FloatArray(12_000), "en-US") {}
            assertEquals(PocketCaptionStatus.ACOUSTIC_REJECTION, result.status)
            assertTrue(result.cues.isEmpty())
            engine.close()
        }
    }

    @Test fun invalidNativeDomainsBoundsAndScoresInvalidateTheEntirePhrase() {
        val invalid: List<(Int, Int) -> PocketForcedAlignment.Result> = listOf(
            { count, frames -> forcedCaptionResult(count, frames, sampleRate = 16_000) },
            { count, frames -> forcedCaptionResult(count, frames, reportedFrames = frames + 1) },
            { count, frames -> forcedCaptionResult(count, frames, analysisFrames = 7_000) },
            { count, frames -> forcedCaptionResult(count, frames, emissionFrames = 999) },
            { count, frames -> forcedCaptionResult(count - 1, frames) },
            { count, frames -> forcedCaptionResult(count, frames).also { it.tokenStartFrames[0] = -1 } },
            { count, frames -> forcedCaptionResult(count, frames).also { it.tokenStartFrames[1] = it.tokenEndFrames[0] - 1 } },
            { count, frames -> forcedCaptionResult(count, frames).also { it.tokenEndFrames[count - 1] = frames + 1 } },
            { count, frames -> forcedCaptionResult(count, frames).also { it.tokenScores[0] = Float.NaN } },
            { count, frames -> forcedCaptionResult(count, frames, pathGap = Float.POSITIVE_INFINITY) }
        )
        for ((index, resultFactory) in invalid.withIndex()) {
            val fixture = Fixture { samples, _, tokens, _ -> resultFactory(tokens.size, samples.size) }
            val engine = fixture.open()
            val result = engine.align("un deux", FloatArray(12_000), "fr-FR") {}
            assertEquals("case=$index", PocketCaptionStatus.INVALID_TIMING, result.status)
            assertTrue(result.cues.isEmpty())
            engine.close()
        }
    }

    @Test fun wordIntervalsLeaveObservedSilenceGapsInsteadOfExtendingToTheNextWord() {
        val fixture = Fixture { samples, _, _, _ ->
            forcedCaptionResult(7, samples.size).also {
                intArrayOf(240, 720, 2_400, 4_000, 4_480, 4_960, 5_440).copyInto(it.tokenStartFrames)
                intArrayOf(480, 960, 2_640, 4_240, 4_720, 5_200, 5_680).copyInto(it.tokenEndFrames)
            }
        }
        val engine = fixture.open()
        val result = engine.align("un deux", FloatArray(12_000), "fr-FR") {}
        assertEquals(listOf(240L to 960L, 4_000L to 5_680L), result.cues.map { it.startFrame to it.endFrame })
        engine.close()
    }

    @Test fun internalHyphenSeparatorsStillProduceOneOriginalWordCue() {
        val fixture = Fixture()
        val engine = fixture.open()
        val text = "rendez-vous"
        val result = engine.align(text, FloatArray(12_000), "fr-FR") {}
        assertEquals(PocketCaptionStatus.ALIGNED, result.status)
        assertEquals(1, result.cues.size)
        assertEquals(text.toByteArray().size, result.cues.single().endByte)
        engine.close()
    }

    @Test fun unsupportedSourceAndNonfinitePcmCannotEnterNativeInference() {
        val fixture = Fixture()
        val engine = fixture.open()
        assertEquals(PocketCaptionStatus.UNSUPPORTED_TEXT, engine.align("€20", FloatArray(12_000), "fr-FR") {}.status)
        assertEquals(PocketCaptionStatus.INVALID_TIMING, engine.align("hello", floatArrayOf(Float.NaN), "en-US") {}.status)
        assertEquals(PocketCaptionStatus.AUDIO_LIMIT, engine.align("hello", FloatArray(0), "en-US") {}.status)
        assertEquals(0, fixture.calls)
        engine.close()
    }

    @Test fun missingOrRejectedMemoryAdmissionReleasesLeaseBeforeAnyNativeAllocation() {
        for (admission in listOf<((Boolean) -> Boolean)?>(null, { false })) {
            val fixture = Fixture()
            val failure = assertThrows(PocketCaptionUnavailable::class.java) { fixture.open(admission) }
            assertEquals(PocketCaptionStatus.MEMORY_NOT_ADMITTED, failure.status)
            assertEquals(0, fixture.opens)
            assertTrue(fixture.released)
        }
    }

    @Test fun residentMemoryAdmissionDoesNotCountTheLoadedModelTwiceAndCanRejectBeforeInference() {
        val admitted = mutableListOf<Boolean>()
        val fixture = Fixture()
        val engine = fixture.open { resident ->
            admitted += resident
            !resident
        }
        assertEquals(PocketCaptionStatus.MEMORY_NOT_ADMITTED, engine.align("hello", FloatArray(12_000), "en-US") {}.status)
        assertEquals(listOf(false, true), admitted)
        assertEquals(0, fixture.calls)
        assertFalse(fixture.released)
        engine.close()
        assertTrue(fixture.released)
    }

    @Test fun cancellationAfterNativeReturnSuppressesCuesAndDoesNotReleaseTheOwnerEarly() {
        val cancelled = AtomicBoolean()
        val fixture = Fixture { samples, _, tokens, _ ->
            cancelled.set(true)
            forcedCaptionResult(tokens.size, samples.size)
        }
        val checkActive = { if (cancelled.get()) throw CancellationException("controlled cancellation") }
        val engine = fixture.open()
        assertThrows(CancellationException::class.java) { engine.align("hello", FloatArray(12_000), "en-US", checkActive) }
        assertFalse(fixture.released)
        assertEquals(0, fixture.closed)
        engine.close()
        assertTrue(fixture.released)
    }

    @Test fun unconfirmedDestructionRetainsTheModelLeaseAndIsNotRetried() {
        val fixture = Fixture()
        fixture.failClose = true
        val engine = fixture.open()
        assertThrows(PocketCaptionCleanupFailure::class.java) { engine.close() }
        assertThrows(PocketCaptionCleanupFailure::class.java) { engine.close() }
        assertFalse(fixture.released)
        assertEquals(1, fixture.closed)
        assertTrue(fixture.retained === engine)
    }

    private class Fixture(
        private val prefixSupported: Boolean = true,
        private val result: (FloatArray, Int, IntArray, IntArray) -> PocketForcedAlignment.Result = { samples, _, tokens, _ -> forcedCaptionResult(tokens.size, samples.size) }
    ) {
        var released = false
        var opens = 0
        var calls = 0
        val contexts = mutableListOf<Pair<Int, Int>>()
        val neighborhoods = mutableListOf<Pair<Int, Int>>()
        val prefixes = mutableListOf<Pair<Int, Boolean>>()
        var neighborhoodOwners = emptyList<Int>()
        var closed = 0
        var failClose = false
        var retained: Any? = null
        fun open(admission: ((Boolean) -> Boolean)? = { true }): PocketForcedCaptionAligner = PocketForcedCaptionAligner.open(
            PocketForcedAlignmentModelStore.ModelLease(File("unused")) { released = true },
            forcedCaptionTestVocabulary(),
            {},
            { retained = it },
            admission
        ) {
            opens++
            object : PocketForcedCaptionNativeApi {
                override val supportsOpenPrefix: Boolean get() = prefixSupported
                override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray): PocketForcedAlignment.Result {
                    calls++
                    return result(samples, sampleRate, tokens, words)
                }
                override fun alignWindow(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, leadingContextFrames: Int, trailingContextFrames: Int): PocketForcedAlignment.Result {
                    contexts += leadingContextFrames to trailingContextFrames
                    return align(samples, sampleRate, tokens, words)
                }
                override fun alignNeighborhood(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, firstRequiredWord: Int, endRequiredWord: Int): PocketForcedAlignment.Result {
                    neighborhoods += firstRequiredWord to endRequiredWord
                    neighborhoodOwners = words.toList()
                    val first = words.indexOfFirst { it == firstRequiredWord }
                    val end = words.indexOfLast { it == endRequiredWord - 1 } + 1
                    return align(samples, sampleRate, tokens.copyOfRange(first, end), words.copyOfRange(first, end).map { if (it < 0) -1 else it - firstRequiredWord }.toIntArray())
                }
                override fun alignPrefix(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, leadingContextFrames: Int, finalSource: Boolean): PocketForcedAlignment.Result {
                    prefixes += leadingContextFrames to finalSource
                    return align(samples, sampleRate, tokens, words)
                }
                override fun cancel() = Unit
                override fun close() {
                    closed++
                    if (failClose) error("controlled retirement failure")
                }
            }
        }
    }
}

internal fun forcedCaptionResult(
    count: Int,
    frames: Int,
    status: String = "ALIGNED",
    sampleRate: Int = VOICE_PCM_SAMPLE_RATE,
    reportedFrames: Int = frames,
    analysisFrames: Int = (frames * 2 + 2) / 3,
    emissionFrames: Int = (analysisFrames - 400) / 320 + 1,
    pathGap: Float = .05f
) = PocketForcedAlignment.Result(
    status,
    IntArray(count) { it * 480 + 240 },
    IntArray(count) { it * 480 + 480 },
    FloatArray(count) { .8f },
    sampleRate,
    reportedFrames,
    analysisFrames,
    emissionFrames,
    -.1f,
    pathGap,
    1f,
    .8f,
    2_000,
    50
)
