package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketCompiledCaptionFactoryTest {
    @Test fun gpuAndNpuFactorySelectTheInstalledSharedPackAndPreserveTheExistingResidentKey() {
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        val speech = mockk<PocketCompiledSpeechModelStore>()
        every { speech.isReady() } returns true
        val legacy = mockk<PocketCaptionModelStore>()
        every { legacy.isReady() } returns true
        val shared = mockk<PocketForcedAlignmentModelStore>()
        var installed = false
        every { shared.isReady() } answers { installed }
        for (backend in listOf(VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU)) {
            installed = false
            val original = PocketCompiledVoicePhraseEngineFactory(context, speech, backend, 1f, "mary", legacy, shared) { true }
            val oldIdentity = original.residentIdentity
            assertTrue(original.hasAcousticWordTiming)
            installed = true
            val aligned = PocketCompiledVoicePhraseEngineFactory(context, speech, backend, 1f, "mary", legacy, shared) { true }
            assertTrue(aligned.hasAcousticWordTiming)
            assertTrue(aligned.residentIdentity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
            assertTrue(aligned.residentIdentity.contains(PocketForcedAlignmentModelStore.TOKENS_SHA256))
            assertNotEquals(oldIdentity, aligned.residentIdentity)
            assertEquals(oldIdentity, original.residentIdentity)
            assertEquals(backend, aligned.selectedBackend)
            installed = false
            assertFalse(aligned.hasAcousticWordTiming)
            assertTrue(original.hasAcousticWordTiming)
            assertEquals(oldIdentity, PocketCompiledVoicePhraseEngineFactory(context, speech, backend, 1f, "mary", legacy, shared) { true }.residentIdentity)
        }
        verify(exactly = 0) { speech.acquire() }
        verify(exactly = 0) { legacy.acquire() }
        verify(exactly = 0) { shared.acquire() }
    }
}
