package dev.chungjungsoo.gptmobile.data.voice

import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.ByteArrayInputStream
import java.io.File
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito

class PocketCaptionFactoryTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun cpuBenchmarkUsesInstalledEnglishAlignmentInsideMeasuredStreamingAndRetainsItUntilClose() = runBlocking {
        benchmarkCaptions(installed = true, matches = true, enabled = true)
    }

    @Test fun cpuBenchmarkMissingRejectedAndDisabledAlignmentKeepTheirHonestFallbacks() = runBlocking {
        benchmarkCaptions(installed = false, matches = true, enabled = true)
        benchmarkCaptions(installed = true, matches = false, enabled = true)
        benchmarkCaptions(installed = true, matches = true, enabled = false)
    }

    @Test fun captionCapableBenchmarkCannotReuseAPhraseOnlyEnglishEngine() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val models = MediaPipeSpeechModelStore(files.newFolder(), files.newFolder(), scope)
            val captions = captionModels(byteArrayOf(1)) { error("Identity inspection cannot download models") }
            val configuration = benchmarkConfiguration(MediaPipeSpeechEngine.POCKET)
            val benchmark = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, VoiceSpeechBackend.POCKET_CPU)
            val ordinary = MediaPipeVoicePhraseEngineFactory(models, MediaPipeSpeechEngine.POCKET, VoiceSpeechBackend.POCKET_CPU, 1f, configuration.engineVoiceId!!, captionModelStore = captions)
            val phraseOnly = MediaPipeVoicePhraseEngineFactory(models, MediaPipeSpeechEngine.POCKET, VoiceSpeechBackend.POCKET_CPU, 1f, configuration.engineVoiceId!!)
            assertEquals(ordinary.residentIdentity, benchmark.residentIdentity)
            assertNotEquals(phraseOnly.residentIdentity, benchmark.residentIdentity)
            assertTrue(benchmark.residentIdentity.contains(PocketCaptionModelStore.MODEL_SHA256))
            assertFalse(captions.isReady())
        } finally {
            scope.cancel()
        }
    }

    /** Real factory/store/wrapper/aligner and measurement; only SDK synthesis and native calls are injected. */
    private suspend fun benchmarkCaptions(installed: Boolean, matches: Boolean, enabled: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val native = Class.forName("dev.chungjungsoo.gptmobile.data.voice.JniPocketCaptionNativeApi")
            .getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null) as PocketCaptionNativeApi
        mockkObject(native)
        try {
            val bytes = "Verified fixture bytes; native model execution is injected".toByteArray()
            var downloads = 0
            val source = {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        downloads++
                        return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    override fun cancel() = Unit
                }
            }
            val captions = captionModels(bytes, source)
            if (installed) captions.install()
            val model = MediaPipeSpeechCatalog.model(MediaPipeSpeechEngine.POCKET).copy(downloadBytes = bytes.size.toLong(), sha256 = digest(bytes))
            val models = MediaPipeSpeechModelStore(files.newFolder(), files.newFolder(), scope, listOf(model), sourceFactory = source)
            models.install(model.engine)
            val downloadsBeforeBenchmark = downloads
            val configuration = benchmarkConfiguration(model.engine)
            var now = 0L
            var loads = 0
            var aligns = 0
            var frees = 0
            var emittedFrames = 0
            every { native.load(any()) } answers {
                assertEquals(captions.modelDirectory(), firstArg<File>())
                assertEquals(0, emittedFrames)
                loads++
                now += 11_000_000L
                42
            }
            every { native.transcribe(any(), any(), any()) } answers {
                assertEquals(42, firstArg<Int>())
                assertEquals(24_000, thirdArg<Int>())
                aligns++
                now += 19_000_000L
                PocketCaptionTranscript(
                    if (matches) listOf(PocketCaptionWord("hello", 0.0, .1), PocketCaptionWord("world", .1, .2)) else listOf(PocketCaptionWord("different", 0.0, .2)),
                    true
                )
            }
            every { native.free(any()) } answers {
                assertEquals(42, firstArg<Int>())
                assertTrue(captions.modelDirectory().isDirectory)
                frees++
            }
            Mockito.mockConstruction(AndroidMediaPipeSpeechTask::class.java) { task, _ ->
                Mockito.`when`(task.voiceIds()).thenReturn(setOf(model.defaultVoice))
                Mockito.`when`(task.openStream(anyString(), anyString())).thenAnswer {
                    var sent = false
                    object : MediaPipeSpeechStream {
                        override fun readNext(): AudioChunk? = if (sent) null else AudioChunk(FloatArray(4_800) { .2f }, 24_000, isFinal = true).also { sent = true }
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }
            }.use {
                val factory = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, VoiceSpeechBackend.POCKET_CPU)
                val measurement = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.POCKET_CPU, 0, nanoTime = { now })
                // This is the actual benchmark's factory type and preparation-observer attachment.
                factory.playbackMeasurement = measurement
                assertEquals(0, loads)
                factory.create(files.root, "unused", 2).use { engine ->
                    assertEquals(0, loads)
                    engine.setCaptionAlignmentEnabled(enabled)
                    assertEquals(!enabled, engine.supportsIncrementalInput)
                    val cues = mutableListOf<VoiceWordCue>()
                    engine.stream("hello world", 0, 1f) { chunk ->
                        emittedFrames += chunk.samples.size
                        cues += chunk.wordCues.filter(VoiceWordCue::finalEnd)
                        if (chunk.samples.isNotEmpty()) measurement.pcmReady(now / 1_000_000, chunk.samples.size, chunk.sampleRate, engine.executionEvidence)
                        true
                    }
                    assertEquals(4_800, emittedFrames)
                    val aligned = installed && enabled && matches
                    val attempted = installed && enabled
                    val status = when {
                        !enabled -> PocketCaptionStatus.DISABLED
                        !installed -> PocketCaptionStatus.PACK_UNAVAILABLE
                        matches -> PocketCaptionStatus.ALIGNED
                        else -> PocketCaptionStatus.TEXT_MISMATCH
                    }
                    assertEquals(if (attempted) 1 else 0, loads)
                    assertEquals(if (attempted) 1 else 0, aligns)
                    assertEquals(0, frees)
                    assertEquals(status, (engine as PocketCaptionVoicePhraseEngine).captionStatus)
                    assertEquals(
                        if (!enabled) {
                            0
                        } else if (aligned) {
                            2
                        } else {
                            1
                        },
                        cues.size
                    )
                    assertTrue(cues.all { cue -> cue.provenance == if (aligned) VoiceWordCueProvenance.ASR_ALIGNMENT else VoiceWordCueProvenance.SYNTHESIS_SEGMENT })
                    val row = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
                    assertEquals(if (attempted) 30L else 0L, row.firstPcmMs)
                    assertTrue(row.preparationPhases.keys.containsAll(listOf("MODEL_LEASE", "SDK_TASK_OPEN")))
                    // SDK kernel evidence is unavailable; alignment must not invent such a receipt.
                    assertNull(engine.executionEvidence)
                    assertTrue(row.captionAlignmentStatuses.isEmpty())
                    if (attempted) {
                        engine.stream("hello world", 0, 1f) { true }
                        assertEquals(1, loads)
                        assertEquals(2, aligns)
                    }
                }
                assertEquals(if (installed && enabled) 1 else 0, frees)
            }
            assertEquals(downloadsBeforeBenchmark, downloads)
            captions.remove()
            assertFalse(captions.isReady())
        } finally {
            unmockkObject(native)
            scope.cancel()
        }
    }

    private fun captionModels(bytes: ByteArray, source: () -> LocalVoiceAssetSource): PocketCaptionModelStore {
        val asset = LocalVoiceAsset("fixture.ort", bytes.size.toLong(), digest(bytes), listOf("https://fixtures.invalid/caption"))
        return PocketCaptionModelStore(
            LocalVoiceModelStore(files.newFolder(), listOf(asset), revision = "verified-caption-fixture", sourceFactory = source),
            LocalVoiceModelStore(files.newFolder(), listOf(asset), revision = "uninstalled-recognition-fixture", sourceFactory = source),
            reusableAssets = emptyList(),
            sourceFactory = source
        )
    }

    private fun benchmarkConfiguration(engine: MediaPipeSpeechEngine) = VoiceSpeechBenchmarkConfiguration(
        VoiceSpeechBenchmarkMode.QUICK,
        listOf(VoiceSpeechBackend.POCKET_CPU),
        KokoroVoice.HEART,
        2,
        1f,
        MediaPipeSpeechCatalog.model(engine).sha256,
        MediaPipeSpeechCatalog.RUNTIME_ID,
        153,
        34,
        "host-fixture",
        engine = VoiceSpeechBenchmarkEngine.POCKET,
        engineVoiceId = MediaPipeSpeechCatalog.model(engine).defaultVoice,
        playback = true
    )

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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
