package dev.chungjungsoo.gptmobile.data.voice

import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import com.google.mediapipe.tasks.audio.texttospeech.WordTimestamp
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito

class PocketCaptionFactoryTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun cpuBenchmarkRefinesEnglishCaptionsAfterImmediatePcmAndRetainsTheAlignerUntilClose() = runBlocking {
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

    @Test fun multilingualBenchmarkCannotReuseAPhraseOnlyOrUnadmittedEngine() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val models = MediaPipeSpeechModelStore(files.newFolder(), files.newFolder(), scope)
            val captions = captionModels(byteArrayOf(1)) { error("Identity inspection cannot download models") }
            val forced = forcedCaptionModels { error("Identity inspection cannot download models") }
            val configuration = benchmarkConfiguration(MediaPipeSpeechEngine.POCKET_MULTILINGUAL)
            val admission: (Boolean) -> Boolean = { error("Identity inspection cannot invoke memory admission") }
            val benchmark = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, forced, admission)
            val ordinary = MediaPipeVoicePhraseEngineFactory(
                models,
                MediaPipeSpeechEngine.POCKET_MULTILINGUAL,
                VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU,
                1f,
                configuration.engineVoiceId!!,
                forcedAlignmentModelStore = forced,
                forcedAlignmentAdmission = admission
            )
            val phraseOnly = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU)
            val unadmitted = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, forced)
            assertEquals(ordinary.residentIdentity, benchmark.residentIdentity)
            assertNotEquals(phraseOnly.residentIdentity, benchmark.residentIdentity)
            assertNotEquals(unadmitted.residentIdentity, benchmark.residentIdentity)
            assertTrue(benchmark.residentIdentity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
            assertTrue(benchmark.residentIdentity.contains(PocketForcedAlignmentModelStore.TOKENS_SHA256))
            assertFalse(forced.isReady())
            assertFalse(ordinary.hasAcousticWordTiming)
        } finally {
            scope.cancel()
        }
    }

    @Test fun multilingualBenchmarkUsesItsVerifiedForcedPackAndMemoryProbeBeforeNativeLoad() = runBlocking {
        sharedBenchmarkBeforeNativeLoad(MediaPipeSpeechEngine.POCKET_MULTILINGUAL)
    }

    @Test fun englishBenchmarkReusesTheInstalledSharedPackWithoutInstallingLegacyAttentionWeights() = runBlocking {
        sharedBenchmarkBeforeNativeLoad(MediaPipeSpeechEngine.POCKET)
    }

    private suspend fun sharedBenchmarkBeforeNativeLoad(type: MediaPipeSpeechEngine) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var downloads = 0
            val forced = forcedCaptionModels { downloads++ }
            forced.install()
            val captions = captionModels(byteArrayOf(1)) { error("Shared alignment cannot download the legacy English attention pack") }
            val bytes = "Verified fixture speech bytes; synthesis is injected".toByteArray()
            val model = MediaPipeSpeechCatalog.model(type).copy(downloadBytes = bytes.size.toLong(), sha256 = digest(bytes))
            val models = MediaPipeSpeechModelStore(files.newFolder(), files.newFolder(), scope, listOf(model)) {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        downloads++
                        return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    override fun cancel() = Unit
                }
            }
            models.install(model.engine)
            val downloadsBeforeBenchmark = downloads
            val voiceId = if (type == MediaPipeSpeechEngine.POCKET) "marius" else "estelle"
            val text = if (type == MediaPipeSpeechEngine.POCKET) "Hello" else "Bonjour"
            val backend = if (type == MediaPipeSpeechEngine.POCKET) VoiceSpeechBackend.POCKET_CPU else VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU
            val configuration = benchmarkConfiguration(model.engine).copy(engineVoiceId = voiceId)
            val admission = mutableListOf<Boolean>()
            Mockito.mockConstruction(AndroidMediaPipeSpeechTask::class.java) { task, _ ->
                Mockito.`when`(task.voiceIds()).thenReturn(setOf(model.defaultVoice, voiceId))
                Mockito.`when`(task.openStream(anyString(), anyString())).thenAnswer {
                    var sent = false
                    object : MediaPipeSpeechStream {
                        override fun readNext(): AudioChunk? = if (sent) null else AudioChunk(FloatArray(4_800) { .2f }, 24_000, isFinal = true).also { sent = true }
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }
            }.use {
                val factory = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, backend, forced) { resident ->
                    admission += resident
                    false
                }
                assertTrue(factory.hasAcousticWordTiming)
                val captionUpdates = AtomicInteger()
                factory.create(files.root, "unused", 2).use { engine ->
                    engine.setCaptionAlignmentEnabled(true)
                    val cues = mutableListOf<VoiceWordCue>()
                    var frames = 0
                    engine.streamCaptioned(text, 0, 1f, { captionUpdates.incrementAndGet() }) { chunk ->
                        frames += chunk.samples.size
                        cues += chunk.wordCues.filter(VoiceWordCue::finalEnd)
                        true
                    }
                    assertEquals(4_800, frames)
                    awaitCaptionEvidence { engine.captionAlignmentEvidence?.status == "MEMORY_NOT_ADMITTED" }
                    assertEquals("Rejected alignment cannot clear retained captions with an empty update", 0, captionUpdates.get())
                    assertEquals(listOf(false), admission)
                    val expectedCues = listOf(VoiceWordCue(0, text.toByteArray(Charsets.UTF_8).size, 0L, 4_800L, VoiceWordCueProvenance.SYNTHESIS_SEGMENT))
                    assertEquals(expectedCues, cues)
                    assertEquals("MEMORY_NOT_ADMITTED", engine.captionAlignmentEvidence?.status)
                    assertEquals(if (type == MediaPipeSpeechEngine.POCKET) "en-US" else "fr-FR", engine.captionAlignmentEvidence?.languageTag)
                    assertEquals(PocketForcedAlignmentModelStore.MODEL_SHA256, engine.captionAlignmentEvidence?.modelSha256)
                    assertEquals(0, engine.captionAlignmentEvidence?.alignedWords)
                    assertEquals(1, engine.captionAlignmentEvidence?.fallbackSegments)
                    assertNull(engine.executionEvidence)
                }
                assertEquals("Closing rejected alignment cannot publish an empty replacement", 0, captionUpdates.get())
            }
            assertEquals(downloadsBeforeBenchmark, downloads)
            forced.remove()
            models.remove(model.engine)
            assertFalse(forced.isReady())
            assertFalse(models.isReady(model.engine))
        } finally {
            scope.cancel()
        }
    }

    @Test fun installingSharedEnglishAlignmentRequiresANewResidentAndKeepsOldKeysImmutable() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val models = MediaPipeSpeechModelStore(files.newFolder(), files.newFolder(), scope)
            val legacy = captionModels(byteArrayOf(1)) { error("Inspecting identities cannot download legacy models") }
            val shared = forcedCaptionModels { }
            val configuration = benchmarkConfiguration(MediaPipeSpeechEngine.POCKET)
            fun factory() = mediaPipeSpeechBenchmarkFactory(models, legacy, configuration, VoiceSpeechBackend.POCKET_CPU, shared) { true }
            val original = factory()
            val legacyIdentity = original.residentIdentity
            assertTrue(legacyIdentity.contains(PocketCaptionModelStore.MODEL_SHA256))
            assertFalse(legacyIdentity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
            shared.install()
            val aligned = factory()
            assertTrue(aligned.residentIdentity.contains(PocketForcedAlignmentModelStore.MODEL_SHA256))
            assertNotEquals(legacyIdentity, aligned.residentIdentity)
            assertEquals(legacyIdentity, original.residentIdentity)
            assertFalse(legacy.isReady())
            shared.remove()
            assertEquals(legacyIdentity, factory().residentIdentity)
            assertNotEquals(legacyIdentity, aligned.residentIdentity)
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
            val now = AtomicLong()
            val loads = AtomicInteger()
            val aligns = AtomicInteger()
            val frees = AtomicInteger()
            val emittedFrames = AtomicInteger()
            val alignmentEntered = CountDownLatch(1)
            val releaseAlignment = CountDownLatch(1)
            val completedAlignments = CountDownLatch(2)
            every { native.load(any()) } answers {
                assertEquals(captions.modelDirectory(), firstArg<File>())
                assertEquals(4_800, emittedFrames.get())
                alignmentEntered.countDown()
                check(releaseAlignment.await(3, TimeUnit.SECONDS))
                loads.incrementAndGet()
                now.addAndGet(11_000_000L)
                42
            }
            every { native.transcribe(any(), any(), any()) } answers {
                assertEquals(42, firstArg<Int>())
                assertEquals(24_000, thirdArg<Int>())
                aligns.incrementAndGet()
                completedAlignments.countDown()
                now.addAndGet(19_000_000L)
                PocketCaptionTranscript(
                    if (matches) listOf(PocketCaptionWord("hello", 0.0, .1), PocketCaptionWord("world", .1, .2)) else listOf(PocketCaptionWord("different", 0.0, .2)),
                    true
                )
            }
            every { native.free(any()) } answers {
                assertEquals(42, firstArg<Int>())
                assertTrue(captions.modelDirectory().isDirectory)
                frees.incrementAndGet()
            }
            Mockito.mockConstruction(AndroidMediaPipeSpeechTask::class.java) { task, _ ->
                Mockito.`when`(task.voiceIds()).thenReturn(setOf(model.defaultVoice))
                Mockito.`when`(task.openStream(anyString(), anyString())).thenAnswer {
                    var sent = false
                    object : MediaPipeSpeechStream {
                        override fun readNext(): AudioChunk? = if (sent) {
                            null
                        } else {
                            AudioChunk(
                                FloatArray(4_800) { .2f },
                                24_000,
                                isFinal = true,
                                wordTimestamps = listOf(WordTimestamp("hello", 0, 5, 0f, .1f), WordTimestamp("world", 6, 11, .1f, .2f))
                            ).also { sent = true }
                        }
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }
            }.use {
                val factory = mediaPipeSpeechBenchmarkFactory(models, captions, configuration, VoiceSpeechBackend.POCKET_CPU)
                assertEquals(installed, factory.hasAcousticWordTiming)
                val measurement = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.POCKET_CPU, 0, nanoTime = now::get)
                // This is the actual benchmark's factory type and preparation-observer attachment.
                factory.playbackMeasurement = measurement
                assertEquals(0, loads.get())
                factory.create(files.root, "unused", 2).use { engine ->
                    assertEquals(0, loads.get())
                    engine.setCaptionAlignmentEnabled(enabled)
                    assertTrue(engine.supportsIncrementalInput)
                    val cues = mutableListOf<VoiceWordCue>()
                    val updates = CopyOnWriteArrayList<VoiceCaptionUpdate>()
                    val completed = CountDownLatch(1)
                    try {
                        engine.streamCaptioned("hello world", 0, 1f, { update ->
                            updates += update
                            update.alignmentEvidence?.let(measurement::captionAlignmentObserved)
                            completed.countDown()
                        }) { chunk ->
                            emittedFrames.addAndGet(chunk.samples.size)
                            cues += chunk.wordCues.filter(VoiceWordCue::finalEnd)
                            if (chunk.samples.isNotEmpty()) measurement.pcmReady(now.get() / 1_000_000, chunk.samples.size, chunk.sampleRate, engine.executionEvidence)
                            true
                        }
                        assertEquals("Every PCM frame must leave synthesis before acoustic preparation completes", 4_800, emittedFrames.get())
                        if (installed && enabled) {
                            assertTrue(alignmentEntered.await(3, TimeUnit.SECONDS))
                            assertEquals(1L, completed.count)
                            assertTrue(updates.isEmpty())
                        }
                    } finally {
                        releaseAlignment.countDown()
                    }
                    if (enabled) assertTrue(completed.await(3, TimeUnit.SECONDS))
                    val aligned = installed && enabled && matches
                    val attempted = installed && enabled
                    val status = when {
                        !enabled -> PocketCaptionStatus.DISABLED
                        !installed -> PocketCaptionStatus.PACK_UNAVAILABLE
                        matches -> PocketCaptionStatus.ALIGNED
                        else -> PocketCaptionStatus.TEXT_MISMATCH
                    }
                    assertEquals(if (attempted) 1 else 0, loads.get())
                    assertEquals(if (attempted) 1 else 0, aligns.get())
                    assertEquals(0, frees.get())
                    assertEquals(status, (engine as PocketCaptionVoicePhraseEngine).captionStatus)
                    assertEquals(2, cues.size)
                    assertTrue(cues.all { cue -> cue.provenance == VoiceWordCueProvenance.ESTIMATED })
                    assertEquals(if (enabled) 1 else 0, updates.size)
                    assertEquals(if (aligned) 2 else 0, updates.flatMap { it.wordCues }.size)
                    assertTrue(updates.flatMap { it.wordCues }.all { it.provenance == VoiceWordCueProvenance.ASR_ALIGNMENT })
                    val row = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
                    assertEquals("Acoustic preparation cannot be charged as a pre-PCM delay", 0L, row.firstPcmMs)
                    assertTrue(row.preparationPhases.keys.containsAll(listOf("MODEL_LEASE", "SDK_TASK_OPEN")))
                    // SDK kernel evidence is unavailable; alignment must not invent such a receipt.
                    assertNull(engine.executionEvidence)
                    assertEquals(if (enabled) setOf(status.name) else emptySet<String>(), row.captionAlignmentStatuses)
                    if (attempted) {
                        val reused = CountDownLatch(1)
                        engine.streamCaptioned("hello world", 0, 1f, { reused.countDown() }) { true }
                        assertTrue(reused.await(3, TimeUnit.SECONDS))
                        assertTrue("Warm replay must still complete fresh acoustic refinement", completedAlignments.await(3, TimeUnit.SECONDS))
                        assertEquals(1, loads.get())
                        assertEquals(2, aligns.get())
                    }
                }
                assertEquals(if (installed && enabled) 1 else 0, frees.get())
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
            memoryAdmission = { true },
            sourceFactory = source
        )
    }

    private fun forcedCaptionModels(download: () -> Unit): PocketForcedAlignmentModelStore {
        val vocabulary = buildString {
            append("<s> 0\n<pad> 1\n</s> 2\n<unk> 3\n  4\n")
            for (id in 5 until PocketForcedCaptionVocabulary.SIZE) appendCodePoint(0x4E00 + id).append(' ').append(id).append('\n')
        }.toByteArray()
        val bodies = mapOf(PocketForcedAlignmentModelStore.MODEL_FILE to "Verified fixture weights; native load must be rejected".toByteArray(), PocketForcedAlignmentModelStore.TOKENS_FILE to vocabulary)
        val assets = bodies.map { (name, bytes) -> LocalVoiceAsset(name, bytes.size.toLong(), digest(bytes), listOf("https://fixtures.invalid/$name")) }
        return PocketForcedAlignmentModelStore(
            LocalVoiceModelStore(files.newFolder(), assets, revision = "verified-forced-caption-fixture", sourceFactory = {
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        download()
                        val bytes = bodies.getValue(url.substringAfterLast('/'))
                        return LocalVoiceAssetStream(ByteArrayInputStream(bytes), bytes.size.toLong())
                    }
                    override fun cancel() = Unit
                }
            })
        )
    }

    private fun benchmarkConfiguration(engine: MediaPipeSpeechEngine) = VoiceSpeechBenchmarkConfiguration(
        VoiceSpeechBenchmarkMode.QUICK,
        listOf(if (engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU else VoiceSpeechBackend.POCKET_CPU),
        KokoroVoice.HEART,
        2,
        1f,
        MediaPipeSpeechCatalog.model(engine).sha256,
        MediaPipeSpeechCatalog.RUNTIME_ID,
        153,
        34,
        "host-fixture",
        engine = if (engine == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) VoiceSpeechBenchmarkEngine.POCKET_MULTILINGUAL else VoiceSpeechBenchmarkEngine.POCKET,
        engineVoiceId = MediaPipeSpeechCatalog.model(engine).defaultVoice,
        playback = true
    )

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun awaitCaptionEvidence(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(1)
        }
        throw AssertionError("Caption worker did not publish its bounded fixture evidence")
    }

    @Test fun compiledGpuAndNpuPathsTimePhrasesAfterTheirRealTempoProcessor() {
        for (backend in listOf(VoiceSpeechBackend.POCKET_GPU, VoiceSpeechBackend.POCKET_NPU)) {
            for (speed in listOf(.5f, 1f, 2f)) {
                val synthesized = mutableListOf<String>()
                val session = object : PocketCompiledSession {
                    override val tokenCount = 4
                    override fun receipt() = "host_injected_pcm;kernel_attribution=NOT_MEASURED"
                    override fun resetMeasurements() = Unit
                    override fun synthesize(text: String, voice: String, emit: (FloatArray) -> Unit) {
                        synthesized += text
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
                assertEquals(listOf(text), synthesized)
                assertEquals(1, final.size)
                assertEquals(0L, final.first().startFrame)
                assertEquals(frames.frames, final.last().endFrame)
                assertTrue(final.all { it.provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT })
                assertEquals(false, checkNotNull(engine.executionEvidence).profileAvailable)
                engine.close()
            }
        }
    }

    @Test fun everyCpuPocketFactoryPreservesContinuousInputAndWarmReuseRefreshesTheObserver() = runBlocking {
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
                        override fun voiceIds() = MediaPipeSpeechVoices.profiles(type).flatMap { it.voices }.toSet()
                        override fun openStream(text: String, voiceId: String): MediaPipeSpeechStream {
                            var sent = false
                            return object : MediaPipeSpeechStream {
                                override fun readNext(): AudioChunk? = if (sent) {
                                    null
                                } else {
                                    AudioChunk(
                                        samples = FloatArray(2_400) { .2f },
                                        sampleRateHz = 24_000,
                                        isFinal = true,
                                        wordTimestamps = listOf(WordTimestamp(text, 0, text.toByteArray(Charsets.UTF_8).size, 0f, .1f))
                                    ).also { sent = true }
                                }
                                override fun cancel() = Unit
                                override fun close() = Unit
                            }
                        }
                        override fun cancel() = Unit
                        override fun close() = Unit
                    }
                }
                val nextVoice = if (type == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) "estelle" else "marius"
                val other = MediaPipeVoicePhraseEngineFactory(store, type, backend, 1f, voiceId = nextVoice, onValidatedSynthesis = { voice, _ -> reused += voice }) { error("Warm reuse must not reopen native speech") }
                val unavailable = MediaPipeVoicePhraseEngineFactory(store, type, backend, 1f, voiceId = "unavailable") { error("A failed voice switch must not reopen native speech") }
                assertEquals(factory.residentIdentity, other.residentIdentity)
                val captionUpdates = LinkedBlockingQueue<VoiceCaptionUpdate>()
                factory.create(files.root, "unused", 2).use { engine ->
                    assertTrue(engine is PocketCaptionVoicePhraseEngine)
                    assertTrue(engine.supportsIncrementalInput)
                    // This is the same ordering used by KokoroVoiceOutput.synthesize().
                    engine.resetCancellation()
                    engine.setCaptionAlignmentEnabled(true)
                    assertTrue(engine.supportsIncrementalInput)
                    val frames = VoiceStreamFrames("Bonjour")
                    val final = mutableListOf<VoiceWordCue>()
                    engine.streamCaptioned("Bonjour", 0, 1f, { captionUpdates.add(it) }) {
                        frames.accept(it)
                        final += it.wordCues.filter(VoiceWordCue::finalEnd)
                        true
                    }
                    frames.finish()
                    awaitCaptionEvidence { engine.captionAlignmentEvidence?.status == "PACK_UNAVAILABLE" }
                    val unavailableCaption = requireNotNull(captionUpdates.poll(3, TimeUnit.SECONDS))
                    assertTrue(unavailableCaption.wordCues.isEmpty())
                    assertEquals("PACK_UNAVAILABLE", unavailableCaption.alignmentEvidence?.status)
                    assertNull("Unavailable refinement cannot replace retained playback captions", frames.captionUpdate(unavailableCaption))
                    assertEquals(1, final.size)
                    assertEquals(VoiceWordCueProvenance.ESTIMATED, final.single().provenance)
                    assertEquals(2_400L, final.single().endFrame)
                    assertEquals(listOf(model.defaultVoice), first)
                    assertEquals("en-US", engine.synthesisLanguageTag)
                    assertEquals("PACK_UNAVAILABLE", engine.captionAlignmentEvidence?.status)
                    assertEquals(0, engine.captionAlignmentEvidence?.fallbackSegments)
                    other.prepareForPlayback(engine)
                    val reusedFrames = VoiceStreamFrames("Again")
                    engine.streamCaptioned("Again", 0, 1f, { captionUpdates.add(it) }) {
                        reusedFrames.accept(it)
                        true
                    }
                    reusedFrames.finish()
                    awaitCaptionEvidence { engine.captionAlignmentEvidence?.status == "PACK_UNAVAILABLE" }
                    val reusedCaption = requireNotNull(captionUpdates.poll(3, TimeUnit.SECONDS))
                    assertTrue(reusedCaption.wordCues.isEmpty())
                    assertEquals("PACK_UNAVAILABLE", reusedCaption.alignmentEvidence?.status)
                    assertNull(reusedFrames.captionUpdate(reusedCaption))
                    assertEquals(listOf(model.defaultVoice), first)
                    assertEquals(listOf(nextVoice), reused)
                    val language = if (type == MediaPipeSpeechEngine.POCKET_MULTILINGUAL) "fr-FR" else "en-US"
                    assertEquals(language, engine.synthesisLanguageTag)
                    assertEquals(language, engine.captionAlignmentEvidence?.languageTag)
                    assertThrows(IllegalArgumentException::class.java) { unavailable.prepareForPlayback(engine) }
                    assertEquals(language, engine.synthesisLanguageTag)
                    engine.setCaptionAlignmentEnabled(false)
                    assertTrue(engine.supportsIncrementalInput)
                }
                assertTrue("Warm reuse and close cannot publish an additional refinement", captionUpdates.isEmpty())
                store.remove(type)
                assertFalse(store.isReady(type))
            } finally {
                scope.cancel()
            }
        }
    }
}
