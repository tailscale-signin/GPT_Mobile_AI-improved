package dev.chungjungsoo.gptmobile.data.voice

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCaptionConfigurationTest {
    private data class Window(val frames: Int, val leading: Int, val finalSource: Boolean)

    @Test fun englishSharedAlignmentKeepsSpeechOutsideTheSdkEstimatedWordCut() {
        val shared = mockk<PocketForcedAlignmentModelStore>()
        every { shared.isReady() } returns true
        val legacy = mockk<PocketCaptionModelStore>()
        val admission: (Boolean) -> Boolean = { true }
        val aligner = mockk<PocketForcedCaptionAligner>(relaxed = true)
        val analyzed = LinkedBlockingQueue<Window>()
        val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
        every { aligner.supportsOpenPrefix } returns true
        every { aligner.alignPrefix(any(), any(), any(), any(), any(), any()) } answers {
            analyzed.put(Window(secondArg<FloatArray>().size, arg(3), arg(4)))
            PocketCaptionAlignment(
                PocketCaptionStatus.ALIGNED,
                listOf(VoiceWordCue(0, 6, 500, 9_000, VoiceWordCueProvenance.FORCED_ALIGNMENT))
            )
        }
        mockkObject(PocketForcedCaptionAligner.Companion)
        try {
            every { PocketForcedCaptionAligner.open(shared, any(), any(), admission) } returns aligner
            val source = source(VoicePcmChunk(FloatArray(12_000) { .25f }, wordCues = listOf(VoiceWordCue(0, 6, 2_000, 6_000)))) {
                // Observe rolling work while the source is still open. Once it closes,
                // the worker may legitimately prioritize the complete-source request.
                assertEquals(Window(12_000, 0, false), analyzed.poll(3, TimeUnit.SECONDS))
                val correction = checkNotNull(updates.poll(3, TimeUnit.SECONDS))
                assertEquals(500L, correction.wordCues.single().startFrame)
                assertEquals(9_000L, correction.wordCues.single().endFrame)
            }
            PocketCaptionConfiguration(legacy, shared, admission).wrap(source, {}, sourceWordTiming = true, phraseClock = false).use { engine ->
                engine.setCaptionAlignmentEnabled(true)
                var emitted = 0
                engine.streamCaptioned("hello.", 0, 1f, updates::put) {
                    emitted += it.samples.size
                    true
                }
                assertEquals(12_000, emitted)
                val observed = analyzed.poll(3, TimeUnit.SECONDS)
                assertEquals("Alignment result: ${engine.captionAlignmentEvidence}", Window(12_000, 500, true), observed)
                val correction = checkNotNull(updates.poll(3, TimeUnit.SECONDS))
                assertEquals(500L, correction.wordCues.single().startFrame)
                assertEquals(9_000L, correction.wordCues.single().endFrame)
            }
            verify(exactly = 0) { legacy.isReady() }
            verify(exactly = 2) { aligner.alignPrefix(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { aligner.close() }
        } finally {
            unmockkObject(PocketForcedCaptionAligner.Companion)
        }
    }

    @Test fun compiledPhraseUsesSharedAlignmentAndDisabledCaptionsOpenNoModel() {
        val shared = mockk<PocketForcedAlignmentModelStore>()
        every { shared.isReady() } returns true
        val admission: (Boolean) -> Boolean = { true }
        val aligner = mockk<PocketForcedCaptionAligner>(relaxed = true)
        every { aligner.supportsOpenPrefix } returns true
        every { aligner.alignPrefix(any(), any(), any(), any(), any(), any()) } answers {
            assertEquals("en-US", thirdArg<String>())
            PocketCaptionAlignment(
                PocketCaptionStatus.ALIGNED,
                listOf(VoiceWordCue(0, 5, 200, 5_500, VoiceWordCueProvenance.FORCED_ALIGNMENT))
            )
        }
        mockkObject(PocketForcedCaptionAligner.Companion)
        try {
            every { PocketForcedCaptionAligner.open(shared, any(), any(), admission) } returns aligner
            val configuration = PocketCaptionConfiguration(null, shared, admission)
            assertTrue(configuration.hasAcousticWordTiming)
            val session = object : PocketCompiledSession {
                override val tokenCount = 5
                override fun receipt() = "host injected PCM; accelerator execution unmeasured"
                override fun resetMeasurements() = Unit
                override fun synthesize(text: String, voice: String, emit: (FloatArray) -> Unit) = emit(FloatArray(6_000) { .25f })
                override fun close() = Unit
            }
            val source = PocketCompiledVoicePhraseEngine(session, AtomicBoolean(), VoiceSpeechBackend.POCKET_GPU, 1f, "alba", 0, "HOST_TEST")
            configuration.wrap(source, {}, sourceWordTiming = false, phraseClock = true).use { engine ->
                engine.setCaptionAlignmentEnabled(false)
                engine.streamCaptioned("hello", 0, 1f, { error("Disabled captions cannot publish a correction") }) { true }
                verify(exactly = 0) { PocketForcedCaptionAligner.open(shared, any(), any(), admission) }
                engine.setCaptionAlignmentEnabled(true)
                val updates = LinkedBlockingQueue<VoiceCaptionUpdate>()
                engine.streamCaptioned("hello", 0, 1f, updates::put) { true }
                val correction = checkNotNull(updates.poll(3, TimeUnit.SECONDS))
                assertEquals("ALIGNED", correction.alignmentEvidence?.status)
                assertEquals(VoiceWordCueProvenance.FORCED_ALIGNMENT, correction.wordCues.single().provenance)
                assertEquals(PocketForcedAlignmentModelStore.MODEL_SHA256, correction.alignmentEvidence?.modelSha256)
            }
            verify(exactly = 1) { PocketForcedCaptionAligner.open(shared, any(), any(), admission) }
            verify(exactly = 1) { aligner.close() }
        } finally {
            unmockkObject(PocketForcedCaptionAligner.Companion)
        }
    }

    @Test fun installedSharedPackSelectionIsImmutableAndLegacyOnlyInstallsStayUsable() {
        val legacy = mockk<PocketCaptionModelStore>()
        val shared = mockk<PocketForcedAlignmentModelStore>()
        every { legacy.isReady() } returns true
        var sharedReady = false
        every { shared.isReady() } answers { sharedReady }
        val before = PocketCaptionConfiguration(legacy, shared, { true })
        val legacyIdentity = before.identity
        assertTrue(before.hasAcousticWordTiming)
        sharedReady = true
        val after = PocketCaptionConfiguration(legacy, shared, { true })
        assertNotEquals(legacyIdentity, after.identity)
        assertTrue(after.identity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
        assertEquals(legacyIdentity, before.identity)
        assertTrue(before.hasAcousticWordTiming)
        assertTrue(after.hasAcousticWordTiming)
        sharedReady = false
        assertFalse(after.hasAcousticWordTiming)
        assertEquals(legacyIdentity, PocketCaptionConfiguration(legacy, shared, { true }).identity)
    }

    private fun source(chunk: VoicePcmChunk, afterEmit: () -> Unit = {}) = object : VoicePhraseEngine {
        override val synthesisLanguageTag = "en-US"
        override val supportsStreaming = true
        override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) {
            emit(chunk.copy(samples = chunk.samples.copyOf()))
            afterEmit()
        }
        override fun resetCancellation() = Unit
        override fun cancel() = Unit
        override fun close() = Unit
    }
}
