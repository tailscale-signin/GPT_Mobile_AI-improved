package dev.chungjungsoo.gptmobile.data.voice

import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PocketCaptionFactoryTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun compiledGpuAndNpuPathsTimePhrasesAfterTheirRealTempoProcessor() {
        for (backend in listOf(VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU)) {
            for (speed in listOf(.5f, 1f, 2f)) {
                val session = object : PocketCompiledSession {
                    override val tokenCount = 4
                    override fun receipt() = "host_injected_pcm;kernel_attribution=NOT_MEASURED"
                    override fun resetMeasurements() = Unit
                    override fun synthesize(text: String, voice: String, emit: (FloatArray) -> Unit) {
                        emit(FloatArray(9_000) { (.25 * sin(2 * PI * 180 * it / VOICE_PCM_SAMPLE_RATE)).toFloat() })
                    }
                    override fun close() = Unit
                }
                val native = PocketCompiledVoicePhraseEngine(session, AtomicBoolean(), backend, speed, "alba", 0, "HOST_TEST")
                val engine = PocketCaptionVoicePhraseEngine(native, { null })
                engine.setCaptionAlignmentEnabled(true)
                val text = "First phrase. Second phrase."
                val frames = VoiceStreamFrames(text)
                val final = mutableListOf<VoiceWordCue>()
                engine.stream(text, 0, speed) {
                    frames.accept(it)
                    final += it.wordCues.filter(VoiceWordCue::finalEnd)
                    true
                }
                frames.finish()
                assertEquals(2, final.size)
                assertEquals(0L, final.first().startFrame)
                assertEquals(final.first().endFrame, final.last().startFrame)
                assertEquals(frames.frames, final.last().endFrame)
                assertTrue(final.all { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT })
                assertEquals(false, checkNotNull(engine.executionEvidence).profileAvailable)
                engine.close()
            }
        }
    }

    @Test fun everyCpuPocketFactoryUsesOwnedPhraseTimingAndWarmReuseRefreshesTheObserver() = runBlocking {
        for ((type, backend) in listOf(MediaPipeSpeechEngine.POCKET to VoiceSpeechBackend.POCKET_CPU, MediaPipeSpeechEngine.POCKET_MULTILINGUAL to VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val bytes = "Verified test bytes, not a speech model".toByteArray()
                val model = MediaPipeSpeechCatalog.model(type).copy(
                    downloadBytes = bytes.size.toLong(),
                    sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                )
                val store = MediaPipeSpeechModelStore(files.newFolder(), files.newFolder(), scope, listOf(model)) {
                    object : LocalVoiceAssetSource {
                        override fun open(url: String) = LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                        override fun cancel() = Unit
                    }
                }
                store.install(type)
                val first = mutableListOf<String>()
                val reused = mutableListOf<String>()
                val factory = MediaPipeVoicePhraseEngineFactory(store, type, backend, 1f, onValidatedSynthesis = { voice, _ -> first += voice }) {
                    object : MediaPipeSpeechTask {
                        override fun voiceIds() = setOf(model.defaultVoice)
                        override fun openStream(text: String, voiceId: String): MediaPipeSpeechStream {
                            var sent = false
                            return object : MediaPipeSpeechStream {
                                override fun readNext(): AudioChunk? = if (sent) null else AudioChunk(samples = FloatArray(2_400) { .2f }, sampleRateHz = 24_000, isFinal = true).also { sent = true }
                                override fun cancel() = Unit
                                override fun close() = Unit
                            }
                        }
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }
                val other = MediaPipeVoicePhraseEngineFactory(store, type, backend, 1f, onValidatedSynthesis = { voice, _ -> reused += voice }) { error("Warm reuse must not reopen native speech") }
                factory.create(files.root, "unused", 2).use { engine ->
                    assertTrue(engine is PocketCaptionVoicePhraseEngine)
                    assertTrue(engine.supportsIncrementalInput)
                    // This is the same ordering used by KokoroVoiceOutput.synthesize().
                    engine.resetCancellation()
                    engine.setCaptionAlignmentEnabled(true)
                    assertFalse(engine.supportsIncrementalInput)
                    val frames = VoiceStreamFrames("Bonjour")
                    val final = mutableListOf<VoiceWordCue>()
                    engine.stream("Bonjour", 0, 1f) {
                        frames.accept(it)
                        final += it.wordCues.filter(VoiceWordCue::finalEnd)
                        true
                    }
                    frames.finish()
                    assertEquals(1, final.size)
                    assertEquals(VoiceWordCueProvenance.SYNTHESIS_SEGMENT, final.single().provenance)
                    assertEquals(2_400L, final.single().endFrame)
                    assertEquals(listOf(model.defaultVoice), first)
                    other.prepareForPlayback(engine)
                    engine.stream("Again", 0, 1f) { true }
                    assertEquals(listOf(model.defaultVoice), first)
                    assertEquals(listOf(model.defaultVoice), reused)
                    engine.setCaptionAlignmentEnabled(false)
                    assertTrue(engine.supportsIncrementalInput)
                }
                store.remove(type)
                assertFalse(store.isReady(type))
            } finally {
                scope.cancel()
            }
        }
    }
}
