package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInterruptionRoutingTest {
    @Test fun aDelayedReleasePollCannotBackdateNewConfirmationAcrossItsDeadline() {
        var nanos = 0L
        var confirmed = false
        val checks = mutableListOf<() -> Unit>()
        val results = mutableListOf<Boolean>()
        VoiceCaptureHandoff.awaitRelease(
            200,
            state = { true.takeIf { confirmed } },
            schedule = { delay, check ->
                assertEquals(100L, delay)
                checks += check
            },
            released = results::add,
            nowNanos = { nanos }
        )
        assertTrue(results.isEmpty())
        nanos = 200_000_001L
        confirmed = true
        checks.single()()
        assertEquals(listOf(false), results)
        checks.single()()
        assertEquals(listOf(false), results)
        assertEquals(1, checks.size)
    }

    @Test fun confirmationObservedAtTheDeadlineStillCompletesExactlyOnce() {
        var nanos = 0L
        var confirmed = false
        val checks = mutableListOf<() -> Unit>()
        val results = mutableListOf<Boolean>()
        VoiceCaptureHandoff.awaitRelease(
            200,
            state = { true.takeIf { confirmed } },
            schedule = { _, check -> checks += check },
            released = results::add,
            nowNanos = { nanos }
        )
        nanos = 200_000_000L
        confirmed = true
        checks.single()()
        assertEquals(listOf(true), results)
        nanos++
        checks.single()()
        assertEquals(listOf(true), results)
    }

    @Test fun zeroRemainingBudgetOnlyAcceptsAnInitiallyReleasedInput() {
        for (initial in listOf(true, false)) {
            val results = mutableListOf<Boolean>()
            VoiceCaptureHandoff.awaitRelease(
                0,
                state = { true.takeIf { initial } },
                schedule = { _, _ -> error("Zero budget must not schedule another release check") },
                released = results::add,
                nowNanos = { 0L }
            )
            assertEquals(listOf(initial), results)
        }
    }

    @Test fun anUnconfirmedInterruptionStopFailsOnceWithoutStartingEitherRecognizer() {
        for (backend in VoiceRecognitionBackend.entries) {
            val input = Input().apply { deferConfirmedRelease = true }
            val system = SystemAudio()
            val audio = VoicePluginAudio(system, input) {}.apply { recognitionBackend = backend }
            val failures = mutableListOf<Throwable?>()
            val session = VoiceSession(audio, { true }, {}).apply {
                autoContinue = true
                access(true, true, true)
            }
            // Observe the same typed failure separately from the session's bounded state.
            audio.listen(failureListener(failures))
            val first = input.confirmedReleases.single()
            first(false)
            first(true)
            assertEquals(1, failures.size)
            val cause = failures.single() as LocalVoiceCaptureException
            assertEquals("MICROPHONE_RELEASE_TIMEOUT", cause.code)
            assertEquals("capture_release", cause.phase)
            assertFalse(cause.retryable)
            assertEquals(0, input.listening)
            assertTrue(system.listeners.isEmpty())
            assertTrue(input.captureBudgets.isEmpty())
            session.listenForConversation()
            val current = input.confirmedReleases.last()
            current(false)
            assertEquals(VoicePhase.ERROR, session.state.phase)
            session.tick()
            assertEquals(2, input.confirmedReleases.size)
            current(true)
            assertEquals(VoicePhase.ERROR, session.state.phase)
            session.close()
        }
    }

    @Test fun monitorAndRecognizerReleaseShareOneEightSecondBudget() {
        for (elapsedMillis in listOf(7250L, 8000L)) {
            val input = Input().apply {
                deferConfirmedRelease = true
                deferCaptureRelease = true
            }
            val system = SystemAudio()
            var nanos = 0L
            val audio = VoicePluginAudio(system, input, null, captureOfflineSpeech = { error("No playback in handoff test") }, releaseSystemRecognition = {}, nowNanos = { nanos })
            val failures = mutableListOf<Throwable?>()
            audio.listen(failureListener(failures))
            assertEquals(listOf(8000L), input.interruptionBudgets)
            nanos = elapsedMillis * 1_000_000
            input.confirmedReleases.single()(true)
            assertEquals(listOf(8000L - elapsedMillis), input.captureBudgets)
            input.captureReleases.single()(false)
            input.captureReleases.single()(true)
            assertEquals(1, failures.size)
            assertEquals(0, input.listening)
            assertTrue(system.listeners.isEmpty())
            audio.close()
        }
    }

    @Test fun cancelledConfirmedMonitorCallbacksCannotFailOrRestartTheNextTurn() {
        val input = Input().apply { deferConfirmedRelease = true }
        val system = SystemAudio()
        val audio = VoicePluginAudio(system, input) {}
        val failures = mutableListOf<Throwable?>()
        audio.listen(failureListener(failures))
        val stale = input.confirmedReleases.single()
        audio.stop()
        audio.listen(failureListener(failures))
        stale(false)
        stale(true)
        assertTrue(failures.isEmpty())
        assertEquals(0, input.listening)
        input.confirmedReleases.last()(true)
        assertEquals(1, input.listening)
        assertTrue(failures.isEmpty())
        audio.close()
    }

    @Test fun routeChangeWaitsForBothRecordersWithinTheOriginalHandoffBudget() {
        val input = Input().apply {
            deferConfirmedRelease = true
            deferCaptureRelease = true
        }
        val system = SystemAudio()
        var nanos = 0L
        var selections = 0
        val results = mutableListOf<Boolean>()
        val audio = VoicePluginAudio(system, input, null, captureOfflineSpeech = { error("No playback in route test") }, releaseSystemRecognition = {}, nowNanos = { nanos })
        audio.changeRoute({
            selections++
            true
        }, results::add)
        assertEquals(listOf(8000L), input.interruptionBudgets)
        assertTrue(input.captureBudgets.isEmpty())
        assertEquals(0, selections)
        nanos = 7_250_000_000L
        input.confirmedReleases.single()(true)
        input.confirmedReleases.single()(true)
        assertEquals(listOf(750L), input.captureBudgets)
        assertEquals(0, selections)
        input.captureReleases.single()(true)
        input.captureReleases.single()(true)
        assertEquals(1, selections)
        assertEquals(listOf(true), results)
        assertEquals(0, input.listening)
        assertTrue(system.listeners.isEmpty())
        audio.close()
    }

    @Test fun unconfirmedOrCancelledMonitorCannotChangeTheAudioRoute() {
        val input = Input().apply { deferConfirmedRelease = true }
        val audio = VoicePluginAudio(SystemAudio(), input) {}
        var selections = 0
        val results = mutableListOf<Boolean>()
        audio.changeRoute({
            selections++
            true
        }, results::add)
        val failed = input.confirmedReleases.last()
        failed(false)
        failed(true)
        assertEquals(listOf(false), results)
        assertTrue(input.captureBudgets.isEmpty())
        audio.changeRoute({
            selections++
            true
        }, results::add)
        val cancelled = input.confirmedReleases.last()
        audio.stop()
        cancelled(true)
        assertEquals(0, selections)
        assertEquals(listOf(false), results)
        assertTrue(input.captureBudgets.isEmpty())
        audio.close()
    }

    private fun failureListener(failures: MutableList<Throwable?>) = object : VoiceAudio.Listener {
        override fun ready() = Unit
        override fun level(value: Float) = Unit
        override fun partial(text: String) = Unit
        override fun final(text: String) = Unit
        override fun error(message: String) = Unit
        override fun failure(message: String, code: String, retryMillis: Long, retryable: Boolean, recoveryAction: VoiceRecoveryAction?, cause: Throwable?) {
            assertEquals("VOICE_MICROPHONE_BUSY", code)
            assertEquals(0L, retryMillis)
            assertFalse(retryable)
            failures += cause
        }
    }

    @Test fun admittedCaptureKeepsOneCueAcrossAsynchronousMonitorRetirementOnBothBackends() {
        for (backend in VoiceRecognitionBackend.entries) {
            val input = Input().apply { deferRelease = true }
            val system = SystemAudio()
            val audio = VoicePluginAudio(system, input) {}.apply { recognitionBackend = backend }
            var cues = 0
            val session = VoiceSession(audio, { true }, {}).apply {
                microphoneFeedback = {
                    cues++
                    true
                }
                access(true, true, true)
            }
            session.listenForConversation()
            val cancelled = input.released.single()
            session.stopTurn()
            cancelled()
            assertEquals(0, input.listening)
            assertEquals(0, system.listeners.size)
            assertEquals(0, cues)

            session.listenForConversation()
            assertEquals(0, cues)
            input.released.last()()
            val capture = if (backend == VoiceRecognitionBackend.LOCAL_MOONSHINE) input.listeners.single() else system.listeners.single()
            capture.ready()
            capture.ready()
            assertEquals(1, cues)
            assertEquals(VoicePhase.LISTENING, session.state.phase)
            session.stopTurn()
            capture.ready()
            assertEquals(1, cues)
            assertEquals(VoicePhase.PAUSED, session.state.phase)
            session.close()
        }
    }

    @Test fun recognitionWaitsForTheMonitorLeaseAndCancelledHandoffsCannotRestartIt() {
        val input = Input().apply { deferRelease = true }
        val audio = VoicePluginAudio(SystemAudio(), input) {}
        val listener = object : VoiceAudio.Listener {
            override fun ready() = Unit
            override fun level(value: Float) = Unit
            override fun partial(text: String) = Unit
            override fun final(text: String) = Unit
            override fun error(message: String) = Unit
        }
        audio.listen(listener)
        assertEquals(0, input.listening)
        val cancelled = input.released.single()
        audio.stop()
        cancelled()
        assertEquals(0, input.listening)
        audio.listen(listener)
        input.released.last()()
        assertEquals(1, input.listening)
        audio.close()
    }

    @Test fun systemRecognitionDoesNotCaptureAnUnusablePreRoll() {
        val input = Input()
        val output = Output()
        val audio = VoicePluginAudio(SystemAudio(), input, output) {}.apply {
            kokoroVoice = KokoroVoice.HEART
            recognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
        }
        audio.configureInterruption(true) {}
        audio.speak("Reply", {}, {})
        requireNotNull(output.started)()
        assertEquals(VoiceInterruptionStatus.UNAVAILABLE, audio.interruptionState.value)
        assertEquals(0, input.started.size)
        audio.close()
    }

    @Test fun monitorStartsAtActualPlaybackAndCompletionRetiresLateAudioCallbacks() {
        val input = Input()
        val output = Output()
        val audio = VoicePluginAudio(SystemAudio(), input, output) {}.apply { kokoroVoice = KokoroVoice.HEART }
        var interruptions = 0
        audio.configureInterruption(true) { interruptions++ }
        audio.speak("First reply", {}, {})
        assertEquals(0, input.started.size)
        val started = requireNotNull(output.started)
        started()
        started()
        assertEquals(1, input.started.size)
        val staleDetection = input.started.single()
        requireNotNull(output.completed)()
        staleDetection()
        started()
        assertEquals(0, interruptions)
        assertEquals(1, input.started.size)
        audio.close()
    }

    @Test fun togglingHandsFreeFencesTheRetiredMonitorWithinTheSameReply() {
        val input = Input()
        val output = Output()
        val audio = VoicePluginAudio(SystemAudio(), input, output) {}.apply { kokoroVoice = KokoroVoice.HEART }
        var interruptions = 0
        audio.configureInterruption(true) { interruptions++ }
        audio.speak("Reply", {}, {})
        requireNotNull(output.started)()
        val staleDetection = input.started.single()
        audio.configureInterruption(false) { interruptions++ }
        audio.configureInterruption(true) { interruptions++ }
        assertEquals(2, input.started.size)
        staleDetection()
        assertEquals(0, interruptions)
        input.started.last()()
        input.started.last()()
        assertEquals(1, interruptions)
        audio.close()
    }

    private class Input :
        VoiceRecognitionInput,
        VoiceInterruptionInput {
        override var languageTag = "en-US"
        override val interruptionState = MutableStateFlow(VoiceInterruptionStatus.OFF)
        val started = mutableListOf<() -> Unit>()
        val released = mutableListOf<() -> Unit>()
        val confirmedReleases = mutableListOf<(Boolean) -> Unit>()
        val interruptionBudgets = mutableListOf<Long>()
        val captureReleases = mutableListOf<(Boolean) -> Unit>()
        val captureBudgets = mutableListOf<Long>()
        var deferRelease = false
        var deferConfirmedRelease = false
        var deferCaptureRelease = false
        var listening = 0
        val listeners = mutableListOf<VoiceAudio.Listener>()
        override fun startInterruptionMonitoring(outputLevel: () -> Float?, interrupted: () -> Unit) {
            started += interrupted
        }
        override fun stopInterruptionMonitoring() = Unit
        override fun afterInterruptionStopped(released: () -> Unit) {
            if (deferRelease) this.released += released else released()
        }
        override fun stopInterruptionMonitoring(timeoutMs: Long, released: (Boolean) -> Unit) {
            interruptionBudgets += timeoutMs
            if (deferConfirmedRelease) confirmedReleases += released else afterInterruptionStopped { released(true) }
        }
        override fun stopCapture(timeoutMs: Long, released: (Boolean) -> Unit) {
            captureBudgets += timeoutMs
            if (deferCaptureRelease) captureReleases += released else released(true)
        }
        override fun listen(listener: VoiceAudio.Listener) {
            listening++
            listeners += listener
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    private class Output : KokoroOutput {
        var started: (() -> Unit)? = null
        var completed: (() -> Unit)? = null
        override val reportsPlaybackStart get() = true
        override fun bindPlaybackStarted(started: (() -> Unit)?) {
            this.started = started
        }
        override fun speak(text: String, voice: KokoroVoice, complete: () -> Unit, error: (String, Boolean) -> Unit) {
            completed = complete
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    private class SystemAudio : VoiceAudio {
        val listeners = mutableListOf<VoiceAudio.Listener>()
        override fun listen(listener: VoiceAudio.Listener) {
            listeners += listener
        }
        override fun speak(text: String, complete: () -> Unit, error: (String) -> Unit) = Unit
        override fun stop() = Unit
        override fun close() = Unit
    }
}
