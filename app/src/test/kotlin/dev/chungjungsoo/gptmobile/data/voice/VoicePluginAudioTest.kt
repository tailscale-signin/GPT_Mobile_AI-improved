package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePluginAudioTest {
    @Test fun transportHoldsTheActiveOwnerAndStopsBeforeTheNextReplay() {
        var onStarted: (() -> Unit)? = null
        var onSpoken: SpokenRangeObserver? = null
        var onComplete: (() -> Unit)? = null
        var phrase = ""
        var pauseCalls = 0
        val speeds = mutableListOf<Float>()
        val output = object : KokoroOutput {
            override val transportAvailable = true
            override fun setPlaybackPaused(paused: Boolean): Boolean {
                pauseCalls++
                return true
            }
            override fun setPlaybackSpeed(speed: Float) = speeds.add(speed)
            override fun bindPlaybackStarted(started: (() -> Unit)?) {
                onStarted = started
            }
            override fun bindSpokenRange(spoken: SpokenRangeObserver?) {
                onSpoken = spoken
            }
            override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) {
                phrase = text
                onComplete = complete
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val plugin = VoicePluginAudio(system, local, DeferredKokoroOutput { output }) {}.apply { kokoroVoice = KokoroVoice.HEART }
        val session = VoiceSession(plugin, { error("Unexpected request") }, {})
        try {
            session.access(true, false, true)
            assertTrue(session.beginMessage("selected", manual = true))
            session.reply("selected", "one two.")
            assertFalse(session.togglePlaybackPause())
            requireNotNull(onStarted)()
            assertTrue(session.playbackTransport.value.available)
            assertFalse(session.changePlaybackSpeed(Float.NaN))
            assertTrue(session.changePlaybackSpeed(1.25f))
            assertEquals(listOf(1.25f), speeds)
            val deliver = requireNotNull(onSpoken)
            deliver(0, phrase, 0..2)
            assertEquals(0..2, session.captionCursors.value.range)
            assertTrue(session.togglePlaybackPause())
            assertTrue(session.playbackTransport.value.paused)
            assertEquals(VoicePhase.SPEAKING, session.state.phase)
            deliver(0, phrase, 4..6)
            assertEquals(0..2, session.captionCursors.value.range)
            assertTrue(session.togglePlaybackPause())
            deliver(0, phrase, 4..6)
            assertEquals(4..6, session.captionCursors.value.range)
            assertEquals(2, pauseCalls)
            val stale = requireNotNull(onComplete)
            session.stopSpeaking()
            assertFalse(session.togglePlaybackPause())
            assertFalse(session.changePlaybackSpeed(1f))
            assertEquals(VoiceTransportState(), session.playbackTransport.value)
            session.replay()
            requireNotNull(onStarted)()
            stale()
            assertTrue(session.playbackTransport.value.available)
            assertEquals(1f, session.playbackTransport.value.speed, 0f)
            requireNotNull(onComplete)()
            assertFalse(session.playbackTransport.value.available)
            assertEquals(0, local.starts)
        } finally {
            session.close()
        }
    }

    @Test fun playbackMeterFollowsTheActualRouteAcrossSilenceFallbackAndRetiredCallbacks() {
        for (streaming in listOf(false, true)) {
            for (hasMeter in listOf(false, true)) {
                val meter = if (hasMeter) MutableStateFlow<Float?>(null) else null
                var localStarted: (() -> Unit)? = null
                var localComplete: (() -> Unit)? = null
                var localError: ((VoicePlaybackFailure, Boolean) -> Unit)? = null
                val output = object : KokoroOutput {
                    override val outputLevel = meter
                    override fun bindPlaybackStarted(started: (() -> Unit)?) {
                        localStarted = started
                    }
                    override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) = error("Use the typed playback path", false)
                    override fun speakProjectedWithFailure(text: String, voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit) {
                        localComplete = complete
                        localError = error
                    }
                    override fun openReplyWithFailure(voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit): VoiceReplyPlayback {
                        localComplete = complete
                        localError = error
                        return object : VoiceReplyPlayback {
                            override fun enqueue(text: String) = Unit
                            override fun finish() = Unit
                        }
                    }
                    override fun stop() = Unit
                    override fun close() = Unit
                }
                val system = SystemAudio()
                var fallbackComplete: (() -> Unit)? = null
                val plugin = VoicePluginAudio(system, local, output, { _, complete, _ ->
                    fallbackComplete = complete
                    requireNotNull(system.onPlaybackStarted)()
                }) {}.apply { kokoroVoice = KokoroVoice.HEART }
                fun beginLocal() {
                    if (streaming) {
                        val reply = requireNotNull(plugin.openReplyWithFailure({}, { error(it) }))
                        reply.enqueue("Retained answer.")
                        reply.finish()
                    } else {
                        plugin.speakWithFailure("Retained answer.", {}, { error(it) })
                    }
                    assertFalse(plugin.playbackHasMeter.value)
                    requireNotNull(localStarted)()
                    assertEquals(hasMeter, plugin.playbackHasMeter.value)
                }
                beginLocal()
                meter?.value = 0f
                plugin.configureInterruption(false, null)
                assertEquals("Silence and disabled interruption do not remove a meter", hasMeter, plugin.playbackHasMeter.value)
                meter?.value = null
                assertEquals("A temporarily unavailable sample remains a metered route", hasMeter, plugin.playbackHasMeter.value)
                requireNotNull(localComplete)()
                assertFalse(plugin.playbackHasMeter.value)
                beginLocal()
                val retiredLocalStart = requireNotNull(localStarted)
                requireNotNull(localError)(VoicePlaybackFailure("Local output failed"), true)
                assertFalse("Android fallback has no local PCM meter", plugin.playbackHasMeter.value)
                retiredLocalStart()
                assertFalse(plugin.playbackHasMeter.value)
                requireNotNull(fallbackComplete)()
                assertFalse(plugin.playbackHasMeter.value)
                plugin.kokoroVoice = null
                plugin.speak("System reply", {}, { error(it) })
                requireNotNull(system.onPlaybackStarted)()
                assertFalse(plugin.playbackHasMeter.value)
                plugin.kokoroVoice = KokoroVoice.HEART
                beginLocal()
                val stoppedStart = requireNotNull(localStarted)
                plugin.stop()
                stoppedStart()
                assertFalse(plugin.playbackHasMeter.value)
                beginLocal()
                val closedStart = requireNotNull(localStarted)
                plugin.close()
                closedStart()
                assertFalse(plugin.playbackHasMeter.value)
            }
        }
    }

    @Test fun speechVolumeReachesSystemAndDeferredLocalPlaybackWithoutRestartingEither() {
        val output = LocalOutput()
        var creations = 0
        val plugin = VoicePluginAudio(
            system,
            local,
            DeferredKokoroOutput {
                creations++
                output
            }
        ) {}.apply { kokoroVoice = KokoroVoice.HEART }
        plugin.configureSpeechVolume(2f)
        assertEquals(2f, system.speechVolume, 0f)
        assertEquals(0, creations)
        plugin.speak("Keep speaking.", {}, { error(it) })
        assertEquals(2f, output.speechVolume, 0f)
        assertEquals(1, creations)
        val systemStops = system.stops
        val localStops = output.stopped
        plugin.configureSpeechVolume(.4f)
        assertEquals(.4f, system.speechVolume, 0f)
        assertEquals(.4f, output.speechVolume, 0f)
        assertEquals(systemStops, system.stops)
        assertEquals(localStops, output.stopped)
        assertEquals(1, creations)
        plugin.close()
    }

    @Test fun pronunciationSettingsReachSystemAndLocalOutputsWithTheSameValidatedTerms() {
        val output = LocalOutput()
        val plugin = VoicePluginAudio(system, local, output) {}
        plugin.configurePronunciation(mapOf("São" to "sow", "C++" to "see plus plus", "invalid" to "<script>"))
        val expected = mapOf("são" to "sow", "c++" to "see plus plus")
        assertEquals(expected, system.pronunciations)
        assertEquals(expected, output.pronunciations)
        plugin.configurePronunciation(emptyMap())
        assertTrue(system.pronunciations.isEmpty())
        assertTrue(output.pronunciations.isEmpty())
    }

    @Test fun voiceConversationRequiresKokoroAndNeverFallsBackToAndroidSpeech() {
        val failures = mutableListOf<String>()
        var fallbackCalls = 0
        val output = LocalOutput()
        val plugin = VoicePluginAudio(system, local, output, { _, _, _ -> fallbackCalls++ }) {}.apply {
            requireLocalOutput = true
            kokoroVoice = KokoroVoice.HEART
        }
        plugin.speak("Here is the answer.", {}, failures::add)
        requireNotNull(output.onError)("Kokoro could not start.", true)
        assertEquals(0, fallbackCalls)
        assertTrue(system.spoken.isEmpty())
        assertEquals(listOf("Kokoro could not start."), failures)
        plugin.kokoroVoice = null
        plugin.speak("Keep this in chat.", {}, failures::add)
        assertTrue(system.spoken.isEmpty())
        assertEquals(2, failures.size)
    }

    @Test fun projectedReplyAndReplayPreserveLeadingNumbersThroughTheDeferredOutput() {
        val spoken = mutableListOf<String>()
        val completions = mutableListOf<() -> Unit>()
        val output = object : KokoroOutput {
            override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) =
                kotlin.error("Already-projected speech must not reenter raw Markdown projection")
            override fun speakProjected(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) {
                spoken += requireNotNull(KokoroSpeechText.projectedParts(text) { true }).joinToString(" ")
                completions += complete
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val plugin = VoicePluginAudio(system, local, DeferredKokoroOutput { output }) {}.apply { kokoroVoice = KokoroVoice.HEART }
        val session = VoiceSession(plugin, { true }, {})
        session.access(true, true, true)
        session.restore("Read this answer", "", review = false, pending = true)
        session.resume()
        val original = "<span>1. Continue with the answer.</span>"
        session.reply("run", original)
        var completion = 0
        while (completion < completions.size) completions[completion++]()
        assertEquals("one. continue with the answer.", spoken.joinToString(" "))
        assertEquals(original, session.state.reply)
        session.replay()
        while (completion < completions.size) completions[completion++]()
        assertEquals("one. continue with the answer. one. continue with the answer.", spoken.joinToString(" "))
        assertEquals(original, session.state.reply)
        session.close()
    }

    private class SystemAudio : VoiceAudio {
        var onPlaybackStarted: (() -> Unit)? = null
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            onPlaybackStarted = started
        }
        var speechVolume = 1f
        override fun configureSpeechVolume(value: Float) {
            speechVolume = value
        }
        var pronunciations: Map<String, String> = emptyMap()
        override fun configurePronunciation(overrides: Map<String, String>, language: String) {
            pronunciations = overrides
        }
        var starts = 0
        var stops = 0
        var closes = 0
        val spoken = mutableListOf<String>()
        var cooldown = 0L
        var listener: VoiceAudio.Listener? = null
        override fun retryAfterMillis() = cooldown
        override fun listen(listener: VoiceAudio.Listener) {
            starts++
            this.listener = listener
        }
        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) {
            spoken += text
        }
        override fun stop() {
            stops++
        }
        override fun close() {
            closes++
        }
    }

    private class LocalInput : LocalVoiceRecognitionInput {
        override var languageTag = "en-CA"
        override var automaticLanguages = emptyList<String>()
        override var listeningStyle = VoiceListeningStyle.NATURAL
        override var captureBatchMs = 40
        var starts = 0
        var stops = 0
        var closes = 0
        val warmReleaseCallbacks = mutableListOf<(() -> Unit)?>()
        val stopsAtWarmRelease = mutableListOf<Int>()
        var deferCaptureRelease = false
        val captureReleaseCallbacks = mutableListOf<(Boolean) -> Unit>()
        var failure: String? = null
        var listener: VoiceAudio.Listener? = null
        override fun listen(listener: VoiceAudio.Listener) {
            starts++
            this.listener = listener
            failure?.let(listener::error) ?: listener.ready()
        }
        override fun stop() {
            stops++
        }
        override fun stopCapture(released: (Boolean) -> Unit) {
            stop()
            if (deferCaptureRelease) captureReleaseCallbacks += released else released(true)
        }
        override fun releaseWarmModel(completed: (() -> Unit)?) {
            warmReleaseCallbacks += completed
            stopsAtWarmRelease += stops
        }
        override fun close() {
            closes++
        }
    }

    private class LocalOutput : KokoroOutput {
        var speechVolume = 1f
        override fun configureSpeechVolume(value: Float) {
            speechVolume = value
        }
        var pronunciations: Map<String, String> = emptyMap()
        override fun configurePronunciation(overrides: Map<String, String>, language: String) {
            pronunciations = overrides
        }
        var voice: KokoroVoice? = null
        var onError: ((String, Boolean) -> Unit)? = null
        var onComplete: (() -> Unit)? = null
        var stopped = 0
        var closed = 0

        override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) {
            this.voice = voice
            onComplete = complete
            onError = error
        }
        override fun stop() {
            stopped++
        }
        override fun close() {
            closed++
        }
    }

    private val system = SystemAudio()
    private val local = LocalInput()
    private var retired = 0
    private val audio = VoicePluginAudio(system, local) { retired++ }
    private val listener = object : VoiceAudio.Listener {
        override fun ready() = Unit
        override fun level(value: Float) = Unit
        override fun partial(text: String) = Unit
        override fun final(text: String) = Unit
        override fun error(message: String) = Unit
    }

    @Test fun localFailureNeverStartsSystemRecognition() {
        local.failure = "Model is missing"
        audio.listen(listener)
        assertEquals(1, local.starts)
        assertEquals(0, system.starts)
        assertEquals(1, retired)
    }

    @Test fun localSelectionIgnoresSystemQuotaWithoutResettingIt() {
        system.cooldown = 60_000
        assertEquals(0, audio.retryAfterMillis())
        audio.listen(listener)
        assertEquals(1, local.starts)
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        assertEquals(60_000, audio.retryAfterMillis())
        assertEquals(60_000, system.cooldown)
    }

    @Test fun selectingSystemIsExplicitAndStopsLocalCapture() {
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.listen(listener)
        assertEquals(1, system.starts)
        assertEquals(0, local.starts)
        assertTrue(local.stops > 0)
    }

    @Test fun systemCaptureWaitsForConfirmedLocalMicrophoneReleaseAndStartsOnlyOnce() {
        local.deferCaptureRelease = true
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.listen(listener)
        assertEquals(0, system.starts)
        local.captureReleaseCallbacks.single()(true)
        assertEquals(1, system.starts)
        local.captureReleaseCallbacks.single()(true)
        assertEquals(1, system.starts)
    }

    @Test fun routeSelectionWaitsForCaptureRetirementAndSelectsOnlyOnce() {
        audio.listen(listener)
        local.deferCaptureRelease = true
        val starts = local.starts
        val completions = mutableListOf<Boolean>()
        var selections = 0
        val previousRetirements = retired
        audio.changeRoute({
            selections++
            true
        }, completions::add)
        assertEquals(previousRetirements + 1, retired)
        assertEquals(0, selections)
        assertTrue(completions.isEmpty())
        val release = local.captureReleaseCallbacks.single()
        release(true)
        release(true)
        assertEquals(1, selections)
        assertEquals(listOf(true), completions)
        assertEquals(starts, local.starts)
        assertEquals(0, system.starts)
    }

    @Test fun unconfirmedCaptureDoesNotChangeTheRouteOrAcceptALaterSuccess() {
        local.deferCaptureRelease = true
        val completions = mutableListOf<Boolean>()
        var selections = 0
        audio.changeRoute({
            selections++
            true
        }, completions::add)
        val release = local.captureReleaseCallbacks.single()
        release(false)
        release(true)
        assertEquals(0, selections)
        assertEquals(listOf(false), completions)
    }

    @Test fun supersededStoppedAndClosedRouteSelectionsCannotChangeAndroidAfterRelease() {
        local.deferCaptureRelease = true
        val selected = mutableListOf<Int>()
        val completions = mutableListOf<Boolean>()
        audio.changeRoute({
            selected += 1
            true
        }, completions::add)
        val superseded = local.captureReleaseCallbacks.last()
        audio.changeRoute({
            selected += 2
            false
        }, completions::add)
        superseded(true)
        assertTrue(selected.isEmpty())
        local.captureReleaseCallbacks.last()(true)
        assertEquals(listOf(2), selected)
        assertEquals(listOf(false), completions)

        audio.changeRoute({
            selected += 3
            true
        }, completions::add)
        val stopped = local.captureReleaseCallbacks.last()
        audio.stop()
        stopped(true)
        audio.changeRoute({
            selected += 4
            true
        }, completions::add)
        val closed = local.captureReleaseCallbacks.last()
        audio.close()
        closed(true)
        audio.changeRoute({
            selected += 5
            true
        }, completions::add)
        assertEquals(listOf(2), selected)
        assertEquals(listOf(false), completions)
    }

    @Test fun stoppedOrReconfiguredCaptureCannotStartAfterALateRelease() {
        local.deferCaptureRelease = true
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.listen(listener)
        val stopped = local.captureReleaseCallbacks.last()
        audio.stop()
        stopped(true)
        assertEquals(0, system.starts)
        audio.listen(listener)
        val reconfigured = local.captureReleaseCallbacks.last()
        audio.recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        reconfigured(true)
        assertEquals(0, system.starts)
        assertEquals(0, local.starts)
        audio.listen(listener)
        val closed = local.captureReleaseCallbacks.last()
        audio.close()
        closed(true)
        assertEquals(0, local.starts)
    }

    @Test fun unconfirmedMicrophoneReleaseKeepsItsTypedCauseAndDoesNotStartEitherBackend() {
        local.deferCaptureRelease = true
        val failures = mutableListOf<Pair<String, Throwable?>>()
        val observing = object : VoiceAudio.Listener by listener {
            override fun failure(message: String, code: String, retryMillis: Long, retryable: Boolean, recoveryAction: VoiceRecoveryAction?, cause: Throwable?) {
                failures += code to cause
                assertFalse(retryable)
            }
        }
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.listen(observing)
        local.captureReleaseCallbacks.single()(false)
        local.captureReleaseCallbacks.single()(true)
        assertEquals(0, system.starts)
        assertEquals(0, local.starts)
        assertEquals("VOICE_MICROPHONE_BUSY", failures.single().first)
        assertEquals("MICROPHONE_RELEASE_TIMEOUT", (failures.single().second as LocalVoiceCaptureException).code)
    }

    @Test fun leavingLocalRequestsWarmReleaseAfterCaptureStopsWithoutClaimingRetirement() {
        audio.listen(listener)
        val stopped = local.stops
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        assertEquals(listOf(stopped + 1), local.stopsAtWarmRelease)
        assertEquals(1, local.warmReleaseCallbacks.size)
        // Route selection requests cleanup; only the native owner can confirm retirement.
        assertEquals(null, local.warmReleaseCallbacks.single())
        assertEquals(0, local.closes)
        assertEquals(VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, audio.recognitionBackend)
    }

    @Test fun warmReleaseOccursOncePerOpenLocalToSystemTransition() {
        audio.recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        assertTrue(local.warmReleaseCallbacks.isEmpty())
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.listen(listener)
        audio.recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        audio.recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        assertEquals(1, local.warmReleaseCallbacks.size)
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        assertEquals(2, local.warmReleaseCallbacks.size)
        assertTrue(local.warmReleaseCallbacks.all { it == null })
        audio.close()
        audio.recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        assertEquals(2, local.warmReleaseCallbacks.size)
    }

    @Test fun spokenReplyStopsLocalInputAndUsesExistingOutput() {
        audio.listen(listener)
        val stopped = local.stops
        audio.speak("A reply from the selected profile", {}, {})
        assertEquals(stopped + 1, local.stops)
        assertEquals(listOf("A reply from the selected profile"), system.spoken)
        assertEquals(0, system.starts)
    }

    @Test fun closeIsTerminalAndReleasesBothEnginesOnce() {
        audio.close()
        audio.close()
        audio.listen(listener)
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        audio.speak("Must not play", {}, {})
        assertEquals(1, local.closes)
        assertEquals(1, system.closes)
        assertEquals(0, local.starts)
        assertEquals(0, system.starts)
        assertTrue(system.spoken.isEmpty())
    }

    @Test fun explicitEngineChangePreservesDraftAndFencesOldCallbacks() {
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        val submitted = mutableListOf<String>()
        val session = VoiceSession(audio, {
            submitted += it
            true
        }, {}).apply { autoContinue = true }
        session.access(true, true, true)
        session.resume()
        val old = requireNotNull(system.listener)
        old.ready()
        old.partial("Keep my words")
        system.cooldown = 60_000
        old.repairRequired("Android is limited", 60_000, VoiceRecoveryAction.SPEECH_SERVICE)
        session.recognitionConfigurationChanged()
        audio.recognitionBackend = VoiceRecognitionBackend.LOCAL_MOONSHINE
        local.failure = "No model installed"
        session.resume()
        assertEquals(VoicePhase.REVIEWING, session.state.phase)
        assertEquals("Keep my words", session.state.transcript)
        assertEquals(0, local.starts)
        assertEquals(null, session.state.recoveryAction)
        old.final("Must never be sent")
        assertTrue(submitted.isEmpty())
        session.sendDraft()
        assertEquals(listOf("Keep my words"), submitted)
    }

    @Test fun supportedLocalTranslationStartsImmediatelyAfterSystemServiceQuotaAndDoesNotReuseItsLanguageEvidence() {
        audio.recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        val session = VoiceSession(audio, { true }, {}).apply { autoContinue = true }
        try {
            session.access(true, true, true)
            session.resume()
            val old = requireNotNull(system.listener)
            old.ready()
            old.detectedLanguage("en-US")
            system.cooldown = 60_000
            old.repairRequired("Android is limited", 60_000, VoiceRecoveryAction.SPEECH_SERVICE)
            assertEquals(VoiceRecoveryAction.SPEECH_SERVICE, session.state.recoveryAction)

            val pair = listOf("en-US", "fr-FR")
            session.recognitionConfigurationChanged()
            local.automaticLanguages = pair
            audio.recognitionBackend = SpeechLanguages.translationRecognitionBackend(
                null,
                VoiceRecognitionBackend.LOCAL_MOONSHINE,
                VoiceRecognitionModel.NEMOTRON_3_5,
                pair
            )
            session.resume()
            assertEquals(1, system.starts)
            assertEquals(1, local.starts)
            assertEquals(0L, audio.retryAfterMillis())
            assertEquals(0L, session.state.retryAtMillis)
            assertEquals(null, session.state.recoveryAction)
            assertEquals(VoicePhase.LISTENING, session.state.phase)

            requireNotNull(local.listener).partial("Bonjour à tous")
            old.detectedLanguage("en-US")
            old.final("Old service result")
            assertEquals("Bonjour à tous", session.state.transcript)
            assertEquals(null, session.recognizedLanguageFor("Bonjour à tous", pair))
        } finally {
            session.close()
        }
    }

    @Test fun sharedMicrophoneOwnershipRejectsOtherEnginesAndStaleRelease() {
        val first = "local-${System.nanoTime()}"
        val second = "system-${System.nanoTime()}"
        try {
            assertTrue(VoiceMicrophoneLease.acquire(first))
            assertFalse(VoiceMicrophoneLease.acquire(first))
            assertFalse(VoiceMicrophoneLease.acquire(second))
            VoiceMicrophoneLease.release(second)
            assertFalse(VoiceMicrophoneLease.acquire(second))
            VoiceMicrophoneLease.release(first)
            assertTrue(VoiceMicrophoneLease.acquire(second))
        } finally {
            VoiceMicrophoneLease.release(first)
            VoiceMicrophoneLease.release(second)
        }
    }

    @Test fun missingOrUnknownSavedBackendUsesLocalWithoutSilentSystemFallback() {
        assertEquals(VoiceRecognitionBackend.LOCAL_MOONSHINE, VoiceRecognitionBackend.fromSaved(null))
        assertEquals(VoiceRecognitionBackend.LOCAL_MOONSHINE, VoiceRecognitionBackend.fromSaved("uninstalled"))
        assertEquals(VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, VoiceRecognitionBackend.fromSaved("ANDROID_SPEECH_SERVICE"))
    }

    @Test fun deferredOfflineFallbackKeepsTheStreamingRepliesPronunciationSnapshot() {
        val system = SystemAudio()
        val output = StreamingOutput()
        val spoken = mutableListOf<String>()
        val plugin = VoicePluginAudio(
            system,
            LocalInput(),
            output,
            captureOfflineSpeech = {
                val snapshot = VoicePronunciationDictionary(system.pronunciations)
                val say: VoiceOfflineSpeech = { text, _, _ -> spoken += snapshot.project(text).text }
                say
            },
            releaseSystemRecognition = {}
        ).apply { kokoroVoice = KokoroVoice.HEART }
        plugin.configurePronunciation(mapOf("Sao" to "sow"))
        val reply = requireNotNull(plugin.openReply({}, { error(it) }))
        reply.enqueue("Sao spoke.")
        plugin.configurePronunciation(mapOf("Sao" to "new name"))
        requireNotNull(output.onError)(VoicePlaybackFailure("Start failed"), true)
        reply.finish()
        assertEquals(listOf("sow spoke."), spoken)
        assertEquals(mapOf("sao" to "new name"), system.pronunciations)
        plugin.close()
    }

    @Test fun streamedUnknownPronunciationUsesOfflineSpeechOnlyBeforeKokoroAudio() {
        var kokoroFailure: ((VoicePlaybackFailure, Boolean) -> Unit)? = null
        val bufferedByKokoro = mutableListOf<String>()
        val offlineSpeech = mutableListOf<String>()
        val failures = mutableListOf<String>()
        var completed = 0
        val output = object : KokoroOutput {
            override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) = Unit

            override fun openReplyWithFailure(
                voice: KokoroVoice,
                complete: () -> Unit,
                error: (VoicePlaybackFailure, Boolean) -> Unit
            ): VoiceReplyPlayback {
                kokoroFailure = error
                return object : VoiceReplyPlayback {
                    override fun enqueue(text: String) {
                        bufferedByKokoro += text
                    }
                    override fun finish() = Unit
                }
            }

            override fun stop() = Unit
            override fun close() = Unit
        }
        val plugin = VoicePluginAudio(system, local, output, { text, complete, _ ->
            offlineSpeech += text
            complete()
        }) {}.apply { kokoroVoice = KokoroVoice.HEART }

        val first = requireNotNull(plugin.openReplyWithFailure({ completed++ }) { failures += it.message })
        first.enqueue("Here is ")
        first.enqueue("an unfamiliar name.")
        first.finish()
        requireNotNull(kokoroFailure)(VoicePlaybackFailure("Pronunciation unavailable"), true)
        assertEquals(listOf("Here is ", "an unfamiliar name."), bufferedByKokoro)
        assertEquals(listOf("Here is an unfamiliar name."), offlineSpeech)
        assertEquals(1, completed)
        assertTrue(failures.isEmpty())

        val second = requireNotNull(plugin.openReplyWithFailure({ completed++ }) { failures += it.message })
        second.enqueue("This reply has already started.")
        second.finish()
        requireNotNull(kokoroFailure)(VoicePlaybackFailure("Pronunciation unavailable after playback started"), false)
        assertEquals(listOf("Here is an unfamiliar name."), offlineSpeech)
        assertEquals(listOf("Pronunciation unavailable after playback started"), failures)
        assertEquals(1, completed)
        plugin.close()
    }

    @Test fun streamingFallbackStartsOnceAndRetiredProducerCannotFinishOrReplaceItsFailure() {
        for (failureBeforeFinish in listOf(true, false)) {
            val output = StreamingOutput()
            val fallbackText = mutableListOf<String>()
            var offlineComplete: (() -> Unit)? = null
            var offlineError: ((VoicePlaybackFailure) -> Unit)? = null
            var completed = 0
            val failures = mutableListOf<VoicePlaybackFailure>()
            val originalCause = IllegalStateException("Original native failure")
            val original = VoicePlaybackFailure("Original failure", originalCause, "SYNTHESIS_FAILED", "qnn-gpu")
            val plugin = VoicePluginAudio(system, local, output, { text, complete, error ->
                fallbackText += text
                offlineComplete = complete
                offlineError = error
            }) {}.apply { kokoroVoice = KokoroVoice.HEART }
            val reply = requireNotNull(plugin.openReplyWithFailure({ completed++ }, failures::add))
            reply.enqueue("First ")
            if (failureBeforeFinish) requireNotNull(output.onError)(original, true)
            reply.enqueue("second.")
            reply.finish()
            if (!failureBeforeFinish) requireNotNull(output.onError)(original, true)
            requireNotNull(output.onError)(VoicePlaybackFailure("Duplicate failure"), true)
            requireNotNull(output.onError)(VoicePlaybackFailure("Late permanent failure"), false)
            requireNotNull(output.onComplete)()
            reply.finish()
            assertEquals(listOf("First second."), fallbackText)
            assertEquals(0, completed)
            assertTrue(failures.isEmpty())

            val fallbackCause = IllegalArgumentException("Private fallback failure")
            val fallback = VoicePlaybackFailure("Android voice failed", fallbackCause, "SERVICE_FAILED", "system", stage = VoicePlaybackFailureStage.PLAYBACK, platformErrorCode = -4)
            requireNotNull(offlineError)(fallback)
            requireNotNull(offlineComplete)()
            requireNotNull(output.onComplete)()
            requireNotNull(output.onError)(original, true)
            assertEquals(0, completed)
            assertEquals(1, failures.size)
            assertEquals("Android voice failed", failures.single().message)
            assertEquals(originalCause, failures.single().cause)
            assertEquals("SYNTHESIS_FAILED", failures.single().code)
            assertEquals("qnn-gpu", failures.single().sourceProvider)
            assertEquals(fallback, failures.single().fallbackFailure)
            assertEquals(fallbackCause, failures.single().fallbackFailure?.cause)
            assertEquals(listOf("First second."), fallbackText)
            plugin.close()
        }
    }

    @Test fun stoppedStreamingFallbackRejectsBothProducersAndTheDeferredFinish() {
        val output = StreamingOutput()
        var fallbackCalls = 0
        var offlineComplete: (() -> Unit)? = null
        var offlineError: ((VoicePlaybackFailure) -> Unit)? = null
        var completed = 0
        val failures = mutableListOf<VoicePlaybackFailure>()
        val plugin = VoicePluginAudio(system, local, output, { _, complete, error ->
            fallbackCalls++
            offlineComplete = complete
            offlineError = error
        }) {}.apply { kokoroVoice = KokoroVoice.HEART }
        val reply = requireNotNull(plugin.openReplyWithFailure({ completed++ }, failures::add))
        reply.enqueue("Retained answer.")
        requireNotNull(output.onError)(VoicePlaybackFailure("Kokoro failed"), true)
        reply.finish()
        assertEquals(1, fallbackCalls)
        plugin.stop()
        requireNotNull(offlineComplete)()
        requireNotNull(offlineError)(VoicePlaybackFailure("Stale Android callback"))
        requireNotNull(output.onComplete)()
        requireNotNull(output.onError)(VoicePlaybackFailure("Stale Kokoro callback"), true)
        reply.finish()
        assertEquals(1, fallbackCalls)
        assertEquals(0, completed)
        assertTrue(failures.isEmpty())
        plugin.close()
    }

    private class StreamingOutput : KokoroOutput {
        var onComplete: (() -> Unit)? = null
        var onError: ((VoicePlaybackFailure, Boolean) -> Unit)? = null
        override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) = Unit
        override fun openReplyWithFailure(voice: KokoroVoice, complete: () -> Unit, error: (VoicePlaybackFailure, Boolean) -> Unit): VoiceReplyPlayback {
            onComplete = complete
            onError = error
            return object : VoiceReplyPlayback {
                override fun enqueue(text: String) = Unit
                override fun finish() = Unit
            }
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    @Test fun strictKokoroOnlySettingStillRejectsOfflineFallback() {
        var kokoroFailure: ((VoicePlaybackFailure, Boolean) -> Unit)? = null
        var fallbackCalls = 0
        val failures = mutableListOf<String>()
        val output = object : KokoroOutput {
            override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) = Unit
            override fun openReplyWithFailure(
                voice: KokoroVoice,
                complete: () -> Unit,
                error: (VoicePlaybackFailure, Boolean) -> Unit
            ): VoiceReplyPlayback {
                kokoroFailure = error
                return object : VoiceReplyPlayback {
                    override fun enqueue(text: String) = Unit
                    override fun finish() = Unit
                }
            }
            override fun stop() = Unit
            override fun close() = Unit
        }
        val plugin = VoicePluginAudio(system, local, output, { _, _, _ -> fallbackCalls++ }) {}.apply {
            kokoroVoice = KokoroVoice.HEART
            requireLocalOutput = true
        }
        val playback = requireNotNull(plugin.openReplyWithFailure({}, { failures += it.message }))
        playback.enqueue("A word that cannot be pronounced.")
        playback.finish()
        requireNotNull(kokoroFailure)(VoicePlaybackFailure("Unsupported word"), true)
        assertEquals(0, fallbackCalls)
        assertEquals(listOf("Unsupported word"), failures)
        plugin.close()
    }

    @Test fun kokoroUsesTheExistingPlaybackEntryAndFallsBackOnlyBeforeAudio() {
        val output = LocalOutput()
        val fallback = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val plugin = kokoroPlugin(output, fallback)
        plugin.speak("first chunk", {}, failures::add)
        assertEquals(KokoroVoice.EMMA, output.voice)
        assertTrue(system.spoken.isEmpty())
        requireNotNull(output.onError)("Model missing", true)
        assertEquals(listOf("first chunk"), fallback)

        plugin.speak("second chunk", {}, failures::add)
        requireNotNull(output.onError)("Playback interrupted", false)
        assertEquals(listOf("Playback interrupted"), failures)
        assertEquals(listOf("first chunk"), fallback)
    }

    @Test fun stoppedKokoroCallbacksCannotRestartPlaybackOrContinueTheQueue() {
        val output = LocalOutput()
        val fallback = mutableListOf<String>()
        val plugin = kokoroPlugin(output, fallback)
        var completed = 0
        plugin.speak("cancel this", { completed++ }, {})
        val oldCompletion = requireNotNull(output.onComplete)
        val oldFailure = requireNotNull(output.onError)
        plugin.stop()
        oldCompletion()
        oldFailure("Cancelled", true)
        assertEquals(0, completed)
        assertTrue(fallback.isEmpty())
        assertTrue(output.stopped > 0)
        plugin.close()
        plugin.close()
        assertEquals(1, output.closed)
    }

    @Test fun recognitionLanguageDoesNotDisableReplyPlayback() {
        local.languageTag = "fr-CA"
        val output = LocalOutput()
        val plugin = kokoroPlugin(output, mutableListOf())
        plugin.speak("Hello", {}, {})
        assertEquals(KokoroVoice.EMMA, output.voice)
    }

    @Test fun unsupportedSynthesisUsesOnlyTheOfflineFallback() {
        local.languageTag = "fr-CA"
        val output = LocalOutput()
        val fallback = mutableListOf<String>()
        kokoroPlugin(output, fallback).apply { synthesisSupported = false }.speak("Bonjour", {}, {})
        assertEquals(null, output.voice)
        assertEquals(listOf("Bonjour"), fallback)
        assertTrue(system.spoken.isEmpty())
    }

    private fun kokoroPlugin(output: LocalOutput, fallback: MutableList<String>) =
        VoicePluginAudio(system, local, output, { text, _, _ -> fallback += text }) { retired++ }
            .apply { kokoroVoice = KokoroVoice.EMMA }
}
