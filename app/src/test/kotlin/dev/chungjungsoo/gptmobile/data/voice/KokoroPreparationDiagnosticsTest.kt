package dev.chungjungsoo.gptmobile.data.voice

import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import androidx.test.core.app.ApplicationProvider
import io.mockk.Called
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Real shared preparation worker, injected native factory; no device/audio execution qualification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class KokoroPreparationDiagnosticsTest {
    @Test fun cancelledSharedPreparationHasOneOutcomeForTheOriginalFactoryWithoutAutomaticRetry() {
        for (stop in listOf(false, true)) {
            val loading = CountDownLatch(1)
            val released = CountDownLatch(1)
            val attempts = AtomicInteger()
            val records = CopyOnWriteArrayList<Pair<String, String>>()
            val factory = object : VoicePhraseEngineFactory {
                override val identity = "private/model/location:voice-choice"
                override val selectedBackend = VoiceSpeechBackend.POCKET_GPU
                override val requiresKokoroAssets = false
                override fun cancelPending() {
                    if (loading.count == 0L) released.countDown()
                }
                override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine {
                    attempts.incrementAndGet()
                    loading.countDown()
                    check(released.await(3, TimeUnit.SECONDS))
                    throw CancellationException("Private native preparation detail")
                }
            }
            withOutput(factory, records) { output ->
                val done = CountDownLatch(1)
                output.prewarmForBenchmark(KokoroVoice.HEART, VoiceSpeechPrewarmMode.MODEL_ONLY) { prepared ->
                    assertFalse(prepared)
                    done.countDown()
                }
                assertTrue(loading.await(3, TimeUnit.SECONDS))
                if (stop) output.stop("user_stop") else output.cancelPrewarm()
                assertTrue(done.await(3, TimeUnit.SECONDS))
                assertEquals(1, attempts.get())
                val outcome = records.single { it.first.startsWith("speech_preparation_outcome") }
                assertEquals("I", outcome.second)
                assertTrue(outcome.first.contains("outcome=CANCELLED"))
                assertTrue(outcome.first.contains("selectedBackend=POCKET_GPU"))
                assertTrue(outcome.first.contains("cancellationOrigin=${if (stop) "STOP_REQUESTED" else "PREWARM_CANCELLED"}"))
                assertTrue(outcome.first.contains("cleanupPending=false"))
                assertFalse(records.any { "kokoro_failure" in it.first || "kokoro_preparation_failed" in it.first || "private" in it.first.lowercase() })
            }
        }
    }

    @Test fun failedFactoryPreparationHasOneFailureAndTheSelectedBackendIdentity() {
        for (backend in listOf(VoiceSpeechBackend.PHONON_CPU, VoiceSpeechBackend.POCKET_NPU)) {
            val records = CopyOnWriteArrayList<Pair<String, String>>()
            val factory = object : VoicePhraseEngineFactory {
                override val identity = "private-artifact-path-$backend"
                override val selectedBackend = backend
                override val requiresKokoroAssets = false
                override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = throw IllegalStateException("Private model path")
            }
            withOutput(factory, records) { output ->
                val done = CountDownLatch(1)
                output.prewarmForBenchmark(KokoroVoice.HEART, VoiceSpeechPrewarmMode.MODEL_ONLY) { done.countDown() }
                assertTrue(done.await(3, TimeUnit.SECONDS))
                val outcome = records.single { it.first.startsWith("speech_preparation_outcome") }
                assertEquals("W", outcome.second)
                assertTrue(outcome.first.contains("outcome=FAILED"))
                assertTrue(outcome.first.contains("selectedBackend=${backend.name}"))
                assertTrue(outcome.first.contains("exceptionType=IllegalStateException"))
                assertTrue(Regex("factoryIdentityHash=[a-f0-9]{64}").containsMatchIn(outcome.first))
                assertFalse(records.any { "private" in it.first.lowercase() })
            }
        }
    }

    @Test fun preparedEngineDoesNotClaimInferencePlacementOrAcousticCaptionQualification() {
        val records = CopyOnWriteArrayList<Pair<String, String>>()
        val generated = AtomicInteger()
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "pocket-gpu-initialized-only"
            override val selectedBackend = VoiceSpeechBackend.POCKET_GPU
            override val requiresKokoroAssets = false
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = object : VoicePhraseEngine {
                override fun generate(text: String, speaker: Int, speed: Float): VoicePhraseAudio {
                    generated.incrementAndGet()
                    error("Model-only preparation must not infer")
                }
                override fun resetCancellation() = Unit
                override fun cancel() = Unit
                override fun close() = Unit
            }
        }
        withOutput(factory, records) { output ->
            val done = CountDownLatch(1)
            output.prewarmForBenchmark(KokoroVoice.HEART, VoiceSpeechPrewarmMode.MODEL_ONLY) { prepared ->
                assertTrue(prepared)
                done.countDown()
            }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            val outcome = records.single { it.first.startsWith("speech_preparation_outcome") }
            assertEquals("I", outcome.second)
            assertTrue(outcome.first.contains("outcome=READY"))
            assertTrue(outcome.first.contains("executionQualification=NOT_OBSERVED"))
            assertTrue(outcome.first.contains("captionQualification=NOT_MEASURED"))
            assertEquals(0, generated.get())
        }
    }

    @Test fun cancelledPreparationWithUnconfirmedNativeRetirementRemainsOneActionableOutcome() {
        val records = CopyOnWriteArrayList<Pair<String, String>>()
        val factory = object : VoicePhraseEngineFactory {
            override val identity = "uncertain-native-owner"
            override val selectedBackend = VoiceSpeechBackend.POCKET_NPU
            override val requiresKokoroAssets = false
            override val nativeCleanupPending = true
            override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = throw CancellationException()
        }
        withOutput(factory, records, retired = false) { output ->
            val done = CountDownLatch(1)
            output.prewarmForBenchmark(KokoroVoice.HEART, VoiceSpeechPrewarmMode.MODEL_ONLY) { done.countDown() }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            val outcome = records.single { it.first.startsWith("speech_preparation_outcome") }
            assertEquals("W", outcome.second)
            assertTrue(outcome.first.contains("outcome=CANCELLED"))
            assertTrue(outcome.first.contains("cleanupPending=true"))
            assertTrue(outcome.first.contains("cancellationOrigin=FACTORY_CANCELLATION"))
        }
    }

    private fun withOutput(factory: VoicePhraseEngineFactory, records: MutableList<Pair<String, String>>, retired: Boolean = true, test: (KokoroVoiceOutput) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val models = mockk<LocalVoiceModelStore>()
        val output = KokoroVoiceOutput(context, models, { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }, { 1f }, preparationDiagnostics = { _, message, level -> records += message to level })
        try {
            output.configureEngine(factory)
            test(output)
            verify { models wasNot Called }
        } finally {
            output.close()
            assertEquals(retired, output.awaitClosed(3_000))
        }
    }
}
