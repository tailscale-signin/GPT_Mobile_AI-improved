package dev.chungjungsoo.gptmobile.data.voice

import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.time.Duration
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidVoiceAudioTest {
    @Test fun resumingAndChangingSpeedReissueOnlyTheMeasuredSuffixAndPreserveWholeUtteranceOffsets() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        val source = "one two three"
        val ranges = mutableListOf<IntRange>()
        var completions = 0
        audio.bindSpokenRange { _, text, range ->
            assertEquals(source, text)
            ranges += range
        }
        fun issued(text: String): Pair<UtteranceProgressListener, String> {
            val listener = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).setOnUtteranceProgressListener(listener.capture())
            verify(engine).speak(eq<CharSequence>(text), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            org.mockito.Mockito.clearInvocations(engine)
            listener.value.onStart(utterance.value)
            shadowOf(Looper.getMainLooper()).idle()
            return listener.value to utterance.value
        }
        try {
            audio.speak(source, { completions++ }, { error(it) })
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            val (first, firstId) = issued(source)
            first.onRangeStart(firstId, 4, 7, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(audio.setPlaybackPaused(true))
            first.onDone(firstId)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, completions)
            assertTrue(audio.setPlaybackPaused(false))
            val (next, nextId) = issued("two three")
            first.onRangeStart(firstId, 0, 3, 2)
            next.onRangeStart(nextId, 4, 9, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(4..6, 8..12), ranges)
            assertTrue(audio.setPlaybackSpeed(1.25f))
            verify(engine).setSpeechRate(1.25f)
            val (last, lastId) = issued("three")
            next.onDone(nextId)
            last.onDone(lastId)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, completions)
            assertTrue(!audio.transportAvailable)
        } finally {
            audio.close()
        }
    }

    @Test fun volumeAppliesToTheNextUtteranceWithoutRestartingActiveSystemSpeech() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        try {
            audio.configureSpeechVolume(.4f)
            audio.speak("First reply", {}, { error(it) })
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            val first = ArgumentCaptor.forClass(Bundle::class.java)
            verify(engine).speak(eq<CharSequence>("First reply"), eq(TextToSpeech.QUEUE_ADD), first.capture(), anyString())
            assertEquals(.4f, first.value.getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME), 0f)
            org.mockito.Mockito.clearInvocations(engine)
            audio.configureSpeechVolume(2f)
            verify(engine, org.mockito.Mockito.never()).stop()
            verify(engine, org.mockito.Mockito.never()).speak(any(CharSequence::class.java), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
            audio.speak("Next reply", {}, { error(it) })
            shadowOf(Looper.getMainLooper()).idle()
            val next = ArgumentCaptor.forClass(Bundle::class.java)
            verify(engine).speak(eq<CharSequence>("Next reply"), eq(TextToSpeech.QUEUE_ADD), next.capture(), anyString())
            assertEquals(1f, next.value.getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME), 0f)
            assertEquals(.4f, first.value.getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME), 0f)
        } finally {
            audio.close()
        }
    }

    @Test fun modernPlatformFailureKeepsItsTypedCodeAndRejectsStaleCallbacks() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val failures = mutableListOf<VoicePlaybackFailure>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speakWithFailure("Saved reply", {}, failures::add)
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val listener = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).setOnUtteranceProgressListener(listener.capture())
            verify(engine).speak(eq<CharSequence>("Saved reply"), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            listener.value.onError("stale-private-id", TextToSpeech.ERROR_NETWORK)
            main.idle()
            assertTrue(failures.isEmpty())
            listener.value.onError(utterance.value, TextToSpeech.ERROR_SERVICE)
            main.idle()
            listener.value.onError(utterance.value, TextToSpeech.ERROR_NETWORK)
            main.idle()
            assertEquals(1, failures.size)
            assertEquals("SERVICE_FAILED", failures.single().code)
            assertEquals(TextToSpeech.ERROR_SERVICE, failures.single().platformErrorCode)
            assertEquals(VoicePlaybackFailureStage.PLAYBACK, failures.single().stage)
            assertEquals("system", failures.single().sourceProvider)
            assertEquals(null, failures.single().cause)
        } finally {
            audio.close()
        }
    }

    @Test fun offlineFallbackRejectsNetworkOnlyCatalogWithoutSpeaking() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val onlineVoice = android.speech.tts.Voice("network", Locale.US, 400, 200, true, emptySet())
        org.mockito.Mockito.`when`(engine.voices).thenReturn(setOf(onlineVoice))
        val failures = mutableListOf<VoicePlaybackFailure>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        audio.synthesisLanguageTag = "en-US"
        try {
            audio.captureOfflineSpeech()("Saved reply", {}, failures::add)
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("OFFLINE_VOICE_UNAVAILABLE", failures.single().code)
            assertEquals(VoicePlaybackFailureStage.CATALOG, failures.single().stage)
            verify(engine, org.mockito.Mockito.never()).speak(org.mockito.ArgumentMatchers.any(CharSequence::class.java), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
        } finally {
            audio.close()
        }
    }

    @Test fun constructorFailureRetainsTheActualCauseForTypedFallback() {
        val observed = IllegalStateException("private service detail")
        val failures = mutableListOf<VoicePlaybackFailure>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, _ -> throw observed }
        try {
            audio.captureOfflineSpeech()("Saved reply", {}, failures::add)
            assertSame(observed, failures.single().cause)
            assertEquals("INITIALIZATION_FAILED", failures.single().code)
            assertEquals(VoicePlaybackFailureStage.INITIALIZATION, failures.single().stage)
        } finally {
            audio.close()
        }
    }

    @Test fun interiorSourceAddressesStayFilteredBeforeAndroidLiteralCorrections() {
        val candidates = mapOf(
            "x_https://example.test/private" to "x_https",
            "R#www.example.test" to "R#www.example.test",
            "x_h&#116;tps://example.test/private" to "x_h",
            "x_https&#58;//example.test/private" to "x_https",
            "x_0123456789abcdef0123456789abcdef" to "x_0123456789abcdef0123456789abcdef"
        )
        for ((candidate, key) in candidates) {
            var initialized: TextToSpeech.OnInitListener? = null
            val engine = mock(TextToSpeech::class.java)
            val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
                initialized = listener
                engine
            }
            audio.allowOnlineSpeech = true
            val original = "Before $candidate After."
            val expected = VoiceSpeechText.project(original)
            val prepared = requireNotNull(VoiceSpeechBuffer(preserveLiteralTerms = true).append(original, final = true)).joinToString("")
            assertTrue(VoicePronunciationOverrides.valid(key, "leaked"))
            audio.configurePronunciation(mapOf(key to "leaked"))
            try {
                audio.speak(prepared, {}, { error(it) })
                requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
                shadowOf(Looper.getMainLooper()).idle()
                verify(engine).speak(eq<CharSequence>(expected), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
            } finally {
                audio.close()
            }
        }
    }

    @Test fun bufferLiteralCorrectionsKeepAndroidSnapshotCaptionAndCancellationOwnership() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
            initialized = listener
            engine
        }
        audio.allowOnlineSpeech = true
        val original = "Read snake_case and R#1."
        val prepared = requireNotNull(VoiceSpeechBuffer(preserveLiteralTerms = true).append(original, final = true)).joinToString("")
        assertEquals(original, prepared)
        val ranges = mutableListOf<Triple<Int, String, IntRange>>()
        audio.bindSpokenRange { index, text, range -> ranges += Triple(index, text, range) }
        audio.configurePronunciation(mapOf("snake_case" to "custom", "R#1" to "release"))
        try {
            audio.speak(prepared, {}, { error(it) })
            audio.configurePronunciation(mapOf("snake_case" to "changed", "R#1" to "changed"))
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            val callbacks = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(callbacks.capture())
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("Read custom and release."), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            callbacks.value.onRangeStart(utterance.value, 5, 11, 0)
            callbacks.value.onRangeStart(utterance.value, 16, 23, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(Triple(0, original, 5..14), Triple(0, original, 20..22)), ranges)
            audio.stop()
            callbacks.value.onRangeStart(utterance.value, 5, 11, 2)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, ranges.size)
        } finally {
            audio.close()
        }
    }

    @Test fun savedCorrectionsReachAndroidSpeechWhileCallbacksKeepOriginalCaptions() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
            initialized = listener
            engine
        }
        audio.allowOnlineSpeech = true
        val original = "São uses C++."
        val ranges = mutableListOf<Triple<Int, String, IntRange>>()
        audio.bindSpokenRange { index, text, range -> ranges += Triple(index, text, range) }
        audio.configurePronunciation(mapOf("São" to "sow", "C++" to "see plus plus"))
        try {
            audio.speak(original, {}, { error(it) })
            // A pending utterance owns its correction snapshot even if settings change.
            audio.configurePronunciation(mapOf("São" to "changed"))
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            val callbacks = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(callbacks.capture())
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("sow uses see plus plus."), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            callbacks.value.onRangeStart(utterance.value, 9, 12, 0)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(Triple(0, original, 9..11)), ranges)
            audio.stop()
            callbacks.value.onRangeStart(utterance.value, 13, 17, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, ranges.size)
        } finally {
            audio.close()
        }
    }

    @Test fun diagnosticTimingUsesRealTtsCallbacksAndRejectsCancelledUtterances() {
        var time = 10L
        val trace = VoiceDiagnosticTrace({ time }, { 1000 + time }, { true }, {})
        val probe = trace.advance(1, reset = true)
        probe.responseText()
        time = 30
        probe.queued()
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
            initialized = listener
            engine
        }
        audio.allowOnlineSpeech = true
        audio.bindDiagnostics(probe)
        var playbackStarts = 0
        audio.bindPlaybackStarted { playbackStarts++ }
        try {
            audio.speak("Measured words.", {}, { error(it) })
            assertEquals(0, playbackStarts)
            time = 130
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            val callbacks = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(callbacks.capture())
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("Measured words."), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            time = 200
            callbacks.value.onBeginSynthesis(utterance.value, 24000, 2, 1)
            time = 400
            callbacks.value.onStart(utterance.value)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, playbackStarts)
            callbacks.value.onStart(utterance.value)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, playbackStarts)
            assertEquals(100L, trace.incidentFields()["voice_warmup_ms"])
            assertEquals(170L, trace.incidentFields()["voice_queue_to_synthesis_ms"])
            assertEquals(200L, trace.incidentFields()["voice_synthesis_to_first_audio_ms"])
            assertEquals(390L, trace.incidentFields()["voice_response_to_first_audio_ms"])
            assertEquals("UTTERANCE_START", trace.incidentFields()["voice_first_audio_basis"])
            audio.stop()
            val stopped = trace.incidentFields()
            time = 900
            callbacks.value.onStart(utterance.value)
            callbacks.value.onBeginSynthesis(utterance.value, 24000, 2, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, playbackStarts)
            assertEquals(stopped, trace.incidentFields())
        } finally {
            audio.close()
            trace.close()
        }
    }

    @Test fun speechConfigurationRunsOnWorkerAndIsReusedUntilSettingsChange() {
        val work = java.util.ArrayDeque<Runnable>()
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val threads = mutableListOf<Thread>()
        org.mockito.Mockito.`when`(engine.setLanguage(org.mockito.ArgumentMatchers.any(Locale::class.java))).thenAnswer {
            threads += Thread.currentThread()
            TextToSpeech.LANG_AVAILABLE
        }
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { work.add(it) }) { _, callback ->
            initialized = callback
            engine
        }
        fun drain() {
            val worker = Thread { while (work.isNotEmpty()) work.removeFirst().run() }
            worker.start()
            worker.join(3000)
            assertTrue("speech worker must finish", !worker.isAlive)
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("First chunk", {}, { error(it) })
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(threads.isEmpty())
            drain()
            audio.speak("Second chunk", {}, { error(it) })
            drain()
            assertEquals(1, threads.size)
            assertTrue(threads.none { it == Looper.getMainLooper().thread })
            audio.speechRate = 1.5f
            audio.speak("Changed configuration", {}, { error(it) })
            drain()
            assertEquals(2, threads.size)
        } finally {
            audio.close()
            drain()
        }
    }

    @Test fun cancellingDuringConfigurationNeverStartsStaleAudio() {
        val work = java.util.ArrayDeque<Runnable>()
        val configured = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        org.mockito.Mockito.`when`(engine.setLanguage(org.mockito.ArgumentMatchers.any(Locale::class.java))).thenAnswer {
            configured.countDown()
            release.await(3, java.util.concurrent.TimeUnit.SECONDS)
            TextToSpeech.LANG_AVAILABLE
        }
        val failures = mutableListOf<String>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { work.add(it) }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        audio.speak("Must not play", {}, failures::add)
        requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        val task = work.removeFirst()
        val worker = Thread { task.run() }
        worker.start()
        try {
            assertTrue(configured.await(3, java.util.concurrent.TimeUnit.SECONDS))
            audio.stop()
            release.countDown()
            worker.join(3000)
            assertTrue(!worker.isAlive)
            shadowOf(Looper.getMainLooper()).idle()
            verify(engine, org.mockito.Mockito.never()).speak(org.mockito.ArgumentMatchers.any(CharSequence::class.java), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
            assertTrue(failures.isEmpty())
        } finally {
            release.countDown()
            audio.close()
            while (work.isNotEmpty()) work.removeFirst().run()
        }
    }

    @Test fun completedSpeechRetiresTimeoutAndDuplicateCallbacks() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val failures = mutableListOf<String>()
        var completions = 0
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
            initialized = listener
            engine
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("Finished sentence.", { completions++ }, failures::add)
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val listener = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(listener.capture())
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("Finished sentence."), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            listener.value.onStart(utterance.value)
            main.idle()
            listener.value.onDone(utterance.value)
            main.idle()
            listener.value.onDone(utterance.value)
            main.idleFor(Duration.ofMinutes(10))
            assertEquals(1, completions)
            assertTrue(failures.isEmpty())
            verify(engine, org.mockito.Mockito.never()).stop()
        } finally {
            audio.close()
        }
        verify(engine, org.mockito.Mockito.never()).stop()
    }

    @Test fun unrelatedUtteranceCallbacksCannotChangePlaybackOrLeakTheirIdentifier() {
        val context = RuntimeEnvironment.getApplication()
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val records = mutableListOf<String>()
        val failures = mutableListOf<String>()
        var completions = 0
        val audio = AndroidVoiceAudio(context, java.util.concurrent.Executor { it.run() }, { _, callback ->
            initialized = callback
            engine
        }, AndroidRecognitionService(context), RecognitionStartGate { 0L }) { _, message, _ -> records += message }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("Current reply", { completions++ }, failures::add)
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val listener = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(listener.capture())
            listener.value.onStart("private-other-utterance")
            listener.value.onDone("private-other-utterance")
            @Suppress("DEPRECATION")
            listener.value.onError("private-other-utterance")
            main.idle()
            assertTrue(records.none { it.contains("private-other-utterance") })
            assertEquals(0, completions)
            assertTrue(failures.isEmpty())
            verify(engine, org.mockito.Mockito.never()).shutdown()
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("Current reply"), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            listener.value.onDone(utterance.value)
            main.idle()
            assertEquals(1, completions)
        } finally {
            audio.close()
        }
    }

    @Test fun completedCallbackCannotIdleLaterPlayback() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        var completions = 0
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("First reply", { completions++ }, { error(it) })
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            val listener = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(listener.capture())
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("First reply"), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            listener.value.onDone(utterance.value)
            main.idle()
            verify(engine, org.mockito.Mockito.never()).stop()

            audio.speak("Next reply", { completions++ }, { error(it) })
            listener.value.onDone(utterance.value)
            main.idle()
            assertEquals(1, completions)
            audio.stop()
            // The stale completion must not mark the current reply idle.
            verify(engine, org.mockito.Mockito.times(1)).stop()
        } finally {
            audio.close()
        }
    }

    @Test fun failedInitializationReleasesEngineAndNextReplyCanSpeak() {
        val callbacks = mutableListOf<TextToSpeech.OnInitListener>()
        val engines = mutableListOf<TextToSpeech>()
        val failures = mutableListOf<String>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
            callbacks += listener
            mock(TextToSpeech::class.java).also { engines += it }
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("First reply", {}, failures::add)
            callbacks[0].onInit(TextToSpeech.ERROR)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, failures.size)
            // ERROR means the platform never bound this object. Calling shutdown here creates
            // a false "not bound to TTS engine" incident and releases no service.
            verify(engines[0], org.mockito.Mockito.never()).shutdown()

            audio.speak("Next reply", {}, failures::add)
            assertEquals(2, engines.size)
            // A duplicate callback from the failed engine cannot consume the new reply.
            callbacks[0].onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            callbacks[1].onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            verify(engines[1]).setLanguage(Locale.getDefault())
            verify(engines[1]).speak(eq<CharSequence>("Next reply"), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
            assertEquals(1, failures.size)
        } finally {
            audio.close()
        }
    }

    @Test fun cancelledInitializationFailureDoesNotNotifyOrBlockTheNextReply() {
        val callbacks = mutableListOf<TextToSpeech.OnInitListener>()
        val failures = mutableListOf<String>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, listener ->
            callbacks += listener
            mock(TextToSpeech::class.java)
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("Cancelled reply", {}, failures::add)
            audio.stop()
            callbacks[0].onInit(TextToSpeech.ERROR)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(failures.isEmpty())
            audio.speak("Fresh reply", {}, failures::add)
            assertEquals(2, callbacks.size)
        } finally {
            audio.close()
        }
    }

    @Test fun engineConstructionFailureRetiresTimeoutAndAudioFocusBeforeRetry() {
        val context = RuntimeEnvironment.getApplication()
        val audioManager = shadowOf(requireNotNull(context.getSystemService(AudioManager::class.java)))
        val main = shadowOf(Looper.getMainLooper())
        var attempts = 0
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val failures = mutableListOf<String>()
        var completions = 0
        val audio = AndroidVoiceAudio(context, java.util.concurrent.Executor { it.run() }) { _, callback ->
            attempts++
            if (attempts == 1) throw IllegalStateException("Speech service unavailable")
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("Failed reply", { completions++ }, failures::add)
            assertEquals(1, attempts)
            assertEquals(1, failures.size)
            val failedRequest = requireNotNull(audioManager.lastAudioFocusRequest.audioFocusRequest)
            assertSame(failedRequest, audioManager.lastAbandonedAudioFocusRequest)
            // No user action should be needed to prevent a second timeout error.
            main.idleFor(Duration.ofSeconds(11))
            assertEquals(1, failures.size)

            audio.speak("Recovered reply", { completions++ }, failures::add)
            assertEquals(2, attempts)
            val recoveredRequest = requireNotNull(audioManager.lastAudioFocusRequest.audioFocusRequest)
            assertNotSame(failedRequest, recoveredRequest)
            assertSame(failedRequest, audioManager.lastAbandonedAudioFocusRequest)
            requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
            main.idle()
            val listener = ArgumentCaptor.forClass(UtteranceProgressListener::class.java)
            verify(engine).setOnUtteranceProgressListener(listener.capture())
            val utterance = ArgumentCaptor.forClass(String::class.java)
            verify(engine).speak(eq<CharSequence>("Recovered reply"), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), utterance.capture())
            listener.value.onStart(utterance.value)
            main.idle()
            listener.value.onDone(utterance.value)
            main.idleFor(Duration.ofSeconds(11))
            assertEquals(1, completions)
            assertEquals(1, failures.size)
            assertSame(recoveredRequest, audioManager.lastAbandonedAudioFocusRequest)
        } finally {
            audio.close()
        }
    }

    @Test fun stoppingOrClosingDuringBindingNeverCallsStopOnAnUnboundEngine() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val failures = mutableListOf<String>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.speak("Pending reply", {}, failures::add)
        repeat(4) { audio.stop() }
        audio.close()
        audio.close()
        requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        verify(engine, org.mockito.Mockito.never()).stop()
        verify(engine, org.mockito.Mockito.times(1)).shutdown()
        verify(engine, org.mockito.Mockito.never()).speak(org.mockito.ArgumentMatchers.any(CharSequence::class.java), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
        assertTrue(failures.isEmpty())
    }

    @Test fun preparingVoicesAndClosingAnIdleReadyEngineDoesNotStopIt() {
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            initialized = callback
            engine
        }
        audio.prepareVoices()
        requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        repeat(3) { audio.stop() }
        audio.close()
        verify(engine, org.mockito.Mockito.never()).stop()
        verify(engine, org.mockito.Mockito.times(1)).shutdown()
    }

    @Test fun disconnectedPlaybackRetiresItsEngineBeforeTheNextReply() {
        val callbacks = mutableListOf<TextToSpeech.OnInitListener>()
        val engines = mutableListOf<TextToSpeech>()
        val failures = mutableListOf<String>()
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { it.run() }) { _, callback ->
            callbacks += callback
            mock(TextToSpeech::class.java).also { engine ->
                engines += engine
                if (engines.size == 1) {
                    org.mockito.Mockito.`when`(engine.speak(org.mockito.ArgumentMatchers.any(CharSequence::class.java), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())).thenReturn(TextToSpeech.ERROR)
                }
            }
        }
        audio.allowOnlineSpeech = true
        try {
            audio.speak("Disconnected reply", {}, failures::add)
            callbacks[0].onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, failures.size)
            verify(engines[0]).shutdown()
            verify(engines[0], org.mockito.Mockito.never()).stop()

            audio.speak("Recovered reply", {}, failures::add)
            assertEquals(2, engines.size)
            callbacks[1].onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            verify(engines[1]).speak(eq<CharSequence>("Recovered reply"), eq(TextToSpeech.QUEUE_ADD), any(Bundle::class.java), anyString())
            assertEquals(1, failures.size)
        } finally {
            audio.close()
        }
    }

    @Test fun repeatedStopCancelsQueuedSpeechOnlyOnce() {
        val work = java.util.ArrayDeque<Runnable>()
        fun drain() {
            while (work.isNotEmpty()) work.removeFirst().run()
        }
        var initialized: TextToSpeech.OnInitListener? = null
        val engine = mock(TextToSpeech::class.java)
        val audio = AndroidVoiceAudio(RuntimeEnvironment.getApplication(), java.util.concurrent.Executor { work.add(it) }) { _, callback ->
            initialized = callback
            engine
        }
        audio.allowOnlineSpeech = true
        audio.speak("Speaking reply", {}, {})
        requireNotNull(initialized).onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        drain()
        repeat(4) { audio.stop() }
        drain()
        audio.close()
        drain()
        verify(engine, org.mockito.Mockito.times(1)).stop()
        verify(engine, org.mockito.Mockito.times(1)).shutdown()
    }
}
