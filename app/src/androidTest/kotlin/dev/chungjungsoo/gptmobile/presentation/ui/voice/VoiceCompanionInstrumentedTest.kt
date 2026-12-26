package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.voice.GatewayPronunciationEngine
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelPack
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalSpeechEvent
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore
import dev.chungjungsoo.gptmobile.data.voice.MoonshineStreamDecoder
import dev.chungjungsoo.gptmobile.data.voice.TimedKokoroPhraseEngineFactory
import dev.melo.gptmobile.plugin.PluginProtocol
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run with -e voiceCompanionRequired true on a Lite installation with the signed companion,
 * Moonshine Tiny and Kokoro INT8. No microphone, playback, network or download is needed. */
class VoiceCompanionInstrumentedTest {
    private val required = InstrumentationRegistry.getArguments().getString("voiceCompanionRequired") == "true"

    private fun fixture(description: String, ready: Boolean) {
        if (required) assertTrue(description, ready) else assumeTrue(description, ready)
    }

    @Test fun signedCompanionRoundTripsSpeechAndReusesRecognitionWithoutMicrophonePermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fixture("Use the Lite host", !RuntimePlugin.VOICE.bundled)
        fixture("Install the signed Voice Engine", RuntimePlugin.VOICE.companionInstalled)
        for (permission in listOf(android.Manifest.permission.INTERNET, android.Manifest.permission.RECORD_AUDIO)) {
            assertEquals(PackageManager.PERMISSION_DENIED, context.packageManager.checkPermission(permission, PluginProtocol.VOICE_PACKAGE))
        }
        val root = File(context.noBackupFilesDir, "voice-models")
        val speech = KokoroModelPack.store(root)
        val listening = LocalVoiceModelStore(root)
        runBlocking {
            speech.refresh()
            listening.refresh()
        }
        fixture("Install verified Kokoro INT8 and Moonshine Tiny packs", speech.isInstalled() && listening.isInstalled())
        check(speech.acquireUse())
        val phrase = "Hello world. This is a test of the speech engine."
        val audio = try {
            val directory = speech.modelDirectory()
            val tokens = GatewayPronunciationEngine(directory, KokoroModelPack.US_LEXICON).use { it.encode(phrase) }
            TimedKokoroPhraseEngineFactory.create(directory, KokoroModelPack.US_LEXICON, 2).use { model ->
                model.generate(phrase, KokoroVoice.HEART.speakerId, 1f).also {
                    assertArrayEquals(tokens.wordTokens, it.wordTokens)
                    assertEquals(it.durations.sum() * 600, it.samples.size.toLong())
                    assertTrue(it.samples.size > 24_000)
                }
            }
        } finally {
            speech.releaseUse()
        }

        // Convert 24 kHz synthesis to 16 kHz capture and add trailing silence for the endpointer.
        val frames = audio.samples.size * 2 / 3
        val capture = FloatArray(frames + 16_000) { if (it < frames) audio.samples[it * 3 / 2] else 0f }
        check(listening.acquireUse())
        try {
            val decoder = MoonshineStreamDecoder()
            try {
                repeat(2) {
                    val events = mutableListOf<LocalSpeechEvent>()
                    decoder.configureRecognition("en-US", listOf("hello world"))
                    decoder.start(listening.modelDirectory(), events::add)
                    for (start in capture.indices step 1_600) {
                        decoder.accept(capture.copyOfRange(start, minOf(start + 1_600, capture.size)))
                    }
                    decoder.finish()
                    decoder.releaseStream()
                    assertTrue(events.filterIsInstance<LocalSpeechEvent.Final>().any { it.transcript?.isFinal == true && it.text.isNotBlank() })
                }
            } finally {
                decoder.close()
            }
        } finally {
            listening.releaseUse()
        }
    }
}
