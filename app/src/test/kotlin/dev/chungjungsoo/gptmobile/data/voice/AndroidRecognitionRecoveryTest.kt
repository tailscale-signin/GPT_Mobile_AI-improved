package dev.chungjungsoo.gptmobile.data.voice

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import java.time.Duration
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidRecognitionRecoveryTest {
    private class Service : RecognitionService {
        val engine: SpeechRecognizer = mock(SpeechRecognizer::class.java)
        var available = true
        var throwOnAvailability = false
        var creations = 0
        var qualifications = 0
        var deferSupport = false
        var qualification = RecognitionQualification(RecognitionSupportStatus.SUPPORTED)
        lateinit var confirmSupport: () -> Unit
        val modes = mutableListOf<Boolean>()
        override fun available(onDevice: Boolean): Boolean {
            modes += onDevice
            if (throwOnAvailability) throw IllegalStateException("Service manager unavailable")
            return available
        }
        override fun create(onDevice: Boolean): SpeechRecognizer {
            creations++
            return engine
        }
        override fun checkSupport(recognizer: SpeechRecognizer, intent: Intent, onDevice: Boolean, result: (RecognitionQualification) -> Unit) {
            qualifications++
            confirmSupport = { result(qualification) }
            if (!deferSupport) confirmSupport()
        }
        fun listener(): RecognitionListener {
            val captor = ArgumentCaptor.forClass(RecognitionListener::class.java)
            verify(engine, org.mockito.Mockito.atLeastOnce()).setRecognitionListener(captor.capture())
            return captor.value
        }
    }

    private class Listener : VoiceAudio.Listener {
        val failures = mutableListOf<String>()
        val codes = mutableListOf<String>()
        val causes = mutableListOf<Throwable?>()
        val repairs = mutableListOf<VoiceRecoveryAction>()
        var retryable = 0
        var ready = false
        var final = ""
        override fun ready() {
            ready = true
        }
        override fun level(value: Float) = Unit
        override fun partial(text: String) = Unit
        override fun final(text: String) {
            final = text
        }
        override fun error(message: String) {
            failures += message
        }
        override fun failure(message: String, retryMillis: Long) {
            failures += message
        }
        override fun retryableFailure(message: String, retryMillis: Long) {
            retryable++
        }
        override fun repairRequired(message: String, retryMillis: Long, action: VoiceRecoveryAction) {
            repairs += action
            failure(message, retryMillis)
        }
        override fun failure(message: String, code: String, retryMillis: Long, retryable: Boolean, recoveryAction: VoiceRecoveryAction?, cause: Throwable?) {
            codes += code
            causes += cause
            super.failure(message, code, retryMillis, retryable, recoveryAction, cause)
        }
    }

    private fun audio(service: Service, gate: RecognitionStartGate): AndroidVoiceAudio {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        return AndroidVoiceAudio(context, Executor { it.run() }, { _, _ -> mock(TextToSpeech::class.java) }, service, gate)
    }

    @Test fun readyErrorTenKeepsThePlatformLimitCategoryAndUnconfirmedRootCause() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            service.listener().onReadyForSpeech(Bundle())
            service.listener().onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            assertEquals(listOf("VOICE_RECOGNIZER_RATE_LIMITED"), listener.codes)
            val fields = (listener.causes.single() as AndroidRecognitionFailure).reportFields(false)
            assertEquals("RECOGNITION", fields["voice_recognition_phase"])
            assertEquals("SERVICE_REPORTED_LIMIT", fields["voice_recognition_classification"])
            assertEquals("CAUSE_UNCONFIRMED", fields["voice_recognition_confidence"])
            assertEquals(15_000L, audio.retryAfterMillis())
        } finally {
            audio.close()
        }
    }

    @Test fun heldMicrophoneIsReportedBeforeCreatingAnAndroidRecognizer() {
        val owner = "local-retirement-owner"
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            assertTrue(VoiceMicrophoneLease.acquire(owner, VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, 4))
            VoiceMicrophoneLease.releaseUnconfirmed(owner)
            audio.listen(listener)
            assertEquals(listOf("VOICE_MICROPHONE_BUSY"), listener.codes)
            assertEquals(0, service.creations)
            val fields = (listener.causes.single() as LocalVoiceCaptureException).reportFields()
            assertEquals("LOCAL_RECOGNITION", fields["voice_microphone_owner_kind"])
            assertEquals("RELEASE_UNCONFIRMED", fields["voice_microphone_release_state"])
            assertEquals(4L, fields["voice_microphone_owner_generation"])
            assertFalse(fields.values.contains(owner))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release(owner)
        }
    }

    @Test fun bindingErrorTenDoesNotScheduleAutomaticRetryAndSurvivesSessionRecreation() {
        var now = 0L
        val gate = RecognitionStartGate { now }
        val service = Service()
        val first = audio(service, gate)
        val listener = Listener()
        first.listen(listener)
        service.listener().onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
        assertEquals(0, listener.retryable)
        assertTrue(listener.failures.single().contains("continue typing"))
        assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
        assertEquals(listOf(VoiceRecoveryAction.SPEECH_SERVICE), listener.repairs)
        assertEquals(15000L, first.retryAfterMillis())
        first.listen(listener)
        assertEquals(1, service.creations)
        first.close()
        val secondService = Service()
        val second = audio(secondService, gate)
        try {
            second.listen(listener)
            assertEquals(0, secondService.creations)
            now = 15000
            second.listen(Listener())
            assertEquals(1, secondService.creations)
        } finally {
            second.close()
        }
    }

    @Test fun preReadyErrorTenRetainsPlatformEvidenceWithoutClaimingAConfirmedQuota() {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val service = Service()
        val records = mutableListOf<Pair<String, String>>()
        val audio = AndroidVoiceAudio(context, Executor { it.run() }, { _, _ -> mock(TextToSpeech::class.java) }, service, RecognitionStartGate { 0L }) { tag, message, _ -> records += tag to message }
        val listener = Listener()
        audio.languageTag = "en-US\nprivate-setting"
        try {
            audio.listen(listener)
            val platform = service.listener()
            platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            audio.stop()
            val failure = records.single { it.first == "VoiceRecognition" }.second
            assertTrue(failure.contains("recognition_error=10"))
            assertTrue(failure.contains("errorCode=SPEECH_SERVICE_START_FAILED"))
            assertTrue(failure.contains("classificationConfidence=CAUSE_UNCONFIRMED"))
            assertTrue(failure.contains("retryDelaySource=LOCAL_BACKOFF"))
            assertTrue(failure.contains("providerReset=NOT_SUPPLIED"))
            assertTrue(failure.contains("failedStage=service_start"))
            assertTrue(failure.contains("locale=und"))
            assertFalse(records.any { it.second.contains("private-setting") })
            assertEquals(1, records.count { it.second.startsWith("recognizer_created") })
            assertEquals(1, records.count { it.second.startsWith("recognizer_retired") })
            assertTrue(records.single { it.second.startsWith("recognizer_created") }.second.contains("activeOwnedEngines=1"))
            assertTrue(records.single { it.second.startsWith("recognizer_retired") }.second.contains("activeOwnedEngines=0"))
            assertTrue(listener.failures.single().contains("unavailable or limiting connections"))
            assertEquals(0, listener.retryable)
            assertEquals(15000L, audio.retryAfterMillis())
            val cause = listener.causes.single() as AndroidRecognitionFailure
            assertEquals(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, cause.platformError)
            assertEquals(AndroidRecognitionFailure.Stage.STARTING, cause.stage)
            assertTrue(cause.dispatched)
            assertEquals("capture_start", cause.reportFields(false)["failed_stage"])
            verify(service.engine).destroy()
        } finally {
            audio.close()
        }
    }

    @Test fun supportErrorTenRetainsItsUndispatchedAttemptAndCannotRestartCapture() {
        val service = Service().apply {
            qualification = RecognitionQualification(RecognitionSupportStatus.FAILED, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
        }
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            val cause = listener.causes.single() as AndroidRecognitionFailure
            assertEquals(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, cause.platformError)
            assertEquals(AndroidRecognitionFailure.Stage.SUPPORT_CHECK, cause.stage)
            assertFalse(cause.dispatched)
            assertEquals("precheck", cause.reportFields(false)["failed_stage"])
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
            assertEquals(listOf(VoiceRecoveryAction.SPEECH_SERVICE), listener.repairs)
            assertEquals(0, listener.retryable)
            assertEquals(15_000L, audio.retryAfterMillis())
            audio.listen(Listener())
            verify(service.engine, never()).startListening(any(Intent::class.java))
            verify(service.engine).destroy()
            assertEquals(1, service.qualifications)
        } finally {
            audio.close()
        }
    }

    @Test fun platformErrorTenDuringDeferredSupportEscalatesWithoutLaunchingLateCapture() {
        var now = 0L
        val service = Service().apply { deferSupport = true }
        val audio = audio(service, RecognitionStartGate { now }).apply { translationLanguages = listOf("en-US", "fr-FR") }
        val listeners = mutableListOf<Listener>()
        val callbacks = mutableListOf<RecognitionListener>()
        try {
            for ((at, cooldown) in listOf(0L to 15_000L, 18_232L to 30_000L)) {
                now = at
                val listener = Listener().also(listeners::add)
                audio.listen(listener)
                val platform = service.listener().also(callbacks::add)
                val lateSupport = service.confirmSupport
                platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
                val cause = listener.causes.single() as AndroidRecognitionFailure
                assertEquals(AndroidRecognitionFailure.Stage.SUPPORT_CHECK, cause.stage)
                assertFalse(cause.dispatched)
                assertEquals("precheck", cause.reportFields(false)["failed_stage"])
                assertEquals(cooldown, cause.reportFields(false)["retry_delay_ms"])
                assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
                assertEquals(listOf(VoiceRecoveryAction.SPEECH_SERVICE), listener.repairs)
                assertEquals(0, listener.retryable)
                assertEquals(cooldown, audio.retryAfterMillis())
                assertTrue(VoiceMicrophoneLease.acquire("quota-precheck-released"))
                VoiceMicrophoneLease.release("quota-precheck-released")

                // Manager binding errors reach RecognitionListener before the separate
                // capability callback. Neither a late success nor a duplicate error may
                // resurrect its capture or reset/extend the next attempt's cooldown.
                lateSupport()
                callbacks.forEach { it.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS) }
                val denied = Listener()
                audio.listen(denied)
                assertEquals(listener.codes, denied.codes)
                assertEquals(cooldown, audio.retryAfterMillis())
                assertEquals(listeners.size, service.creations)
                assertEquals(listeners.size, service.qualifications)
                verify(service.engine, times(listeners.size)).destroy()
                verify(service.engine, never()).startListening(any(Intent::class.java))
            }
            now = 100_000L
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            assertEquals(0L, audio.retryAfterMillis())
            assertEquals(2, service.creations)
            assertEquals(2, listeners.sumOf { it.failures.size })
            verify(service.engine, never()).startListening(any(Intent::class.java))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("quota-precheck-released")
        }
        verify(service.engine, times(2)).destroy()
    }

    @Test fun deferredSupportErrorTenRequiresAnExplicitRetryEvenWhenTranslationAutoContinues() {
        var now = 0L
        val service = Service().apply { deferSupport = true }
        val audio = audio(service, RecognitionStartGate { now }).apply { translationLanguages = listOf("en-US", "fr-FR") }
        val session = VoiceSession(audio, { true }, {}, { now }).apply { autoContinue = true }
        try {
            session.access(enabled = true, permission = true, foreground = true)
            session.resume()
            service.listener().onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            assertEquals(VoicePhase.ERROR, session.state.phase)
            assertEquals(VoiceRecoveryAction.SPEECH_SERVICE, session.state.recoveryAction)
            assertEquals(15_000L, session.state.retryAtMillis)
            now = 18_232L
            session.tick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            assertEquals(1, service.creations)
            session.resume()
            assertEquals(2, service.creations)
            service.listener().onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            assertEquals(48_232L, session.state.retryAtMillis)
            now = 100_000L
            session.tick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            assertEquals(VoicePhase.ERROR, session.state.phase)
            assertEquals(2, service.creations)
            verify(service.engine, never()).startListening(any(Intent::class.java))
        } finally {
            session.close()
        }
    }

    @Test fun anUnavailableOfflineRecognizerNeverBindsAnOnlineService() {
        val service = Service().apply { available = false }
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            assertEquals(listOf(true), service.modes)
            assertEquals(0, service.creations)
            assertTrue(listener.failures.single().contains("On device speech is unavailable"))
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
            assertEquals(0, listener.retryable)
        } finally {
            audio.close()
        }
    }

    @Test fun serviceInspectionExceptionReleasesTheAttemptAndLeavesChatUsable() {
        val service = Service().apply { throwOnAvailability = true }
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            assertEquals(0, service.creations)
            assertEquals(1, listener.failures.size)
            assertTrue(listener.failures.single().contains("continue typing"))
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
            assertTrue(listener.causes.single() is IllegalStateException)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            assertEquals(1, listener.failures.size)
        } finally {
            audio.close()
        }
    }

    @Test fun readyRecognitionStillReturnsResultsAndFencesCallbacksAfterClose() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        audio.listen(listener)
        val platform = service.listener()
        platform.onReadyForSpeech(Bundle())
        assertTrue(listener.ready)
        platform.onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Read the repository")) })
        assertEquals("Read the repository", listener.final)
        audio.close()
        platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
        assertTrue(listener.failures.isEmpty())
    }

    @Test fun stalledReadyRecognitionRequestsFinalTextBeforeReleasingTheMicrophone() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            val platform = service.listener()
            platform.onReadyForSpeech(Bundle())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29))
            verify(service.engine, never()).stopListening()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            verify(service.engine).stopListening()
            assertTrue(listener.failures.isEmpty())
            platform.onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Retain the finished words")) })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            assertEquals("Retain the finished words", listener.final)
            assertTrue(listener.failures.isEmpty())
            assertTrue(VoiceMicrophoneLease.acquire("finished-deadline-test"))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("finished-deadline-test")
        }
    }

    @Test fun routeAdmissionRollsBackRejectedChangesAndReleasesOnlyOwnedRoutes() {
        val manager = mock(AudioManager::class.java)
        val device = mock(AudioDeviceInfo::class.java)
        `when`(device.id).thenReturn(71)
        `when`(manager.availableCommunicationDevices).thenReturn(listOf(device))
        `when`(manager.mode).thenReturn(AudioManager.MODE_NORMAL)
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getSystemService(name: String): Any? = if (name == Context.AUDIO_SERVICE) manager else super.getSystemService(name)
        }
        fun owner() = AndroidVoiceAudio(context, Executor { it.run() }, { _, _ -> mock(TextToSpeech::class.java) }, Service(), RecognitionStartGate { 0L })
        val rejected = owner()
        var resets = 0
        rejected.routeChanged = { resets++ }
        try {
            assertFalse(rejected.selectRoute(17))
            assertEquals(0, resets)
            verify(manager, never()).setCommunicationDevice(device)
            verify(manager, never()).clearCommunicationDevice()
            assertFalse(rejected.selectRoute(71))
            assertEquals(1, resets)
            // A rejected first request withdraws its own route and mode immediately.
            verify(manager).clearCommunicationDevice()
            verify(manager).mode = AudioManager.MODE_NORMAL
        } finally {
            rejected.close()
        }
        // Closing a rejected owner must not repeat the rollback.
        verify(manager).clearCommunicationDevice()
        val accepted = owner()
        accepted.routeChanged = { resets++ }
        try {
            `when`(manager.setCommunicationDevice(device)).thenReturn(true)
            assertTrue(accepted.selectRoute(71))
            assertEquals(2, resets)
            `when`(manager.communicationDevice).thenReturn(device)
            assertTrue(accepted.selectRoute(71))
            assertEquals(2, resets)
        } finally {
            accepted.close()
        }
        verify(manager, times(2)).clearCommunicationDevice()
        verify(manager, times(2)).mode = AudioManager.MODE_NORMAL
    }

    @Test fun routeAdmissionUsesDeviceIdentityWhenDisplayNameIsMissingOrUnreadable() {
        val manager = mock(AudioManager::class.java)
        val device = mock(AudioDeviceInfo::class.java)
        `when`(device.id).thenReturn(71)
        `when`(manager.availableCommunicationDevices).thenReturn(listOf(device))
        `when`(manager.mode).thenReturn(AudioManager.MODE_NORMAL)
        `when`(manager.setCommunicationDevice(device)).thenReturn(true)
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getSystemService(name: String): Any? = if (name == Context.AUDIO_SERVICE) manager else super.getSystemService(name)
        }
        val owner = AndroidVoiceAudio(context, Executor { it.run() }, { _, _ -> mock(TextToSpeech::class.java) }, Service(), RecognitionStartGate { 0L })
        var resets = 0
        owner.routeChanged = { resets++ }
        try {
            assertEquals(listOf(71 to "Audio device"), owner.routes())
            `when`(device.productName).thenReturn(" ")
            assertEquals(listOf(71 to "Audio device"), owner.routes())
            `when`(device.productName).thenThrow(IllegalStateException("Device metadata unavailable"))
            assertEquals(listOf(71 to "Audio device"), owner.routes())
            assertTrue(owner.selectRoute(71))
            assertEquals(1, resets)
            verify(manager).setCommunicationDevice(device)
        } finally {
            owner.close()
        }
        verify(manager).clearCommunicationDevice()
    }

    @Test fun doneSpeakingDuringQualificationNeverStartsALateMicrophone() {
        val service = Service().apply { deferSupport = true }
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener().apply { final = "waiting" }
        try {
            audio.listen(listener)
            audio.finishListening()
            assertEquals("", listener.final)
            assertTrue(VoiceMicrophoneLease.acquire("finished-before-support"))
            service.confirmSupport()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            verify(service.engine, never()).startListening(any(Intent::class.java))
            verify(service.engine, never()).stopListening()
            verify(service.engine).destroy()
            assertTrue(listener.failures.isEmpty())
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("finished-before-support")
        }
    }

    @Test fun permissionRevokedDuringQualificationReleasesTheMicrophoneBeforeDispatch() {
        val service = Service().apply { deferSupport = true }
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
            service.confirmSupport()
            verify(service.engine, never()).startListening(any(Intent::class.java))
            verify(service.engine).destroy()
            assertEquals(listOf(VoiceRecoveryAction.MICROPHONE_PERMISSION), listener.repairs)
            assertTrue(VoiceMicrophoneLease.acquire("permission-changed"))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("permission-changed")
        }
    }

    @Test fun changedRoomPrivacyPreventsPendingOnlineRecognition() {
        val service = Service().apply { deferSupport = true }
        val audio = audio(service, RecognitionStartGate { 0L })
        var privacy = ConversationPrivacyContext(7, false)
        audio.bindConversationPrivacy { privacy }
        audio.allowOnlineSpeech = true
        val listener = Listener()
        try {
            audio.listen(listener)
            privacy = ConversationPrivacyContext(7, true)
            service.confirmSupport()
            assertEquals(listOf(false), service.modes)
            verify(service.engine, never()).startListening(any(Intent::class.java))
            verify(service.engine).destroy()
            assertEquals(1, listener.failures.size)
            assertEquals(0, listener.retryable)
            assertTrue(VoiceMicrophoneLease.acquire("privacy-changed"))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("privacy-changed")
        }
    }

    @Test fun doneSpeakingRequestsOneFinalResultWithoutCancellingCapturedWords() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            val platform = service.listener()
            platform.onReadyForSpeech(Bundle())
            audio.finishListening()
            audio.finishListening()
            verify(service.engine, times(1)).stopListening()
            platform.onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Finished manually")) })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            assertEquals("Finished manually", listener.final)
            assertTrue(listener.failures.isEmpty())
        } finally {
            audio.close()
        }
    }

    @Test fun doneSpeakingDispatchFailureReportsRecoveryInsteadOfCrashingTheUi() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        val cause = IllegalStateException("Platform stopped")
        doThrow(cause).`when`(service.engine).stopListening()
        try {
            audio.listen(listener)
            service.listener().onReadyForSpeech(Bundle())
            audio.finishListening()
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
            assertEquals(listOf(cause), listener.causes)
            assertEquals(listOf(VoiceRecoveryAction.SPEECH_SERVICE), listener.repairs)
        } finally {
            audio.close()
        }
    }

    @Test fun stalledCaptureRetainsPartialSpeechAndDuplicateCallbacksCannotExtendItsDeadline() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val submitted = mutableListOf<String>()
        val session = VoiceSession(audio, {
            submitted += it
            true
        }, {}).apply { autoContinue = true }
        try {
            session.access(true, true, true)
            session.resume()
            val platform = service.listener()
            platform.onReadyForSpeech(Bundle())
            platform.onPartialResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Keep my partial words")) })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29))
            platform.onReadyForSpeech(Bundle())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertEquals(VoicePhase.FINALIZING, session.state.phase)
            verify(service.engine).stopListening()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
            platform.onEndOfSpeech()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertEquals(VoicePhase.ERROR, session.state.phase)
            assertTrue(session.state.hasDraft)
            assertEquals("Keep my partial words", session.state.transcript)
            verify(service.engine).destroy()
            assertTrue(VoiceMicrophoneLease.acquire("stalled-deadline-test"))
            platform.onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Stale words")) })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            session.tick()
            verify(service.engine, times(1)).startListening(any(Intent::class.java))
            assertTrue(submitted.isEmpty())
            session.resume()
            assertEquals(VoicePhase.REVIEWING, session.state.phase)
            assertEquals("Keep my partial words", session.state.transcript)
        } finally {
            session.close()
            VoiceMicrophoneLease.release("stalled-deadline-test")
        }
    }

    @Test fun captureFinalizationExceptionReleasesItsLeaseAndRetainsServiceRepairCause() {
        val service = Service()
        val failure = IllegalStateException("Speech binder disconnected")
        doThrow(failure).`when`(service.engine).stopListening()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            service.listener().onReadyForSpeech(Bundle())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), listener.codes)
            assertEquals(listOf(VoiceRecoveryAction.SPEECH_SERVICE), listener.repairs)
            assertEquals(listOf(failure), listener.causes)
            assertEquals(0, listener.retryable)
            assertEquals(5000L, audio.retryAfterMillis())
            assertTrue(VoiceMicrophoneLease.acquire("failed-finalization-test"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            assertEquals(1, listener.codes.size)
            verify(service.engine).destroy()
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("failed-finalization-test")
        }
    }

    @Test fun missingPermissionAndClosedLifecycleNeverStartRecognition() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val listener = Listener()
        audio.listen(listener)
        assertEquals(0, service.creations)
        assertFalse(listener.failures.isEmpty())
        assertEquals(listOf("VOICE_MICROPHONE_PERMISSION_REQUIRED"), listener.codes)
        audio.close()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        audio.listen(listener)
        verify(service.engine, never()).startListening(any(Intent::class.java))
    }

    @Test fun errorTenAfterReadyUsesRateCooldownAndClosesTheOldRecognizer() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            val platform = service.listener()
            platform.onReadyForSpeech(Bundle())
            platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            assertEquals(0, listener.retryable)
            assertTrue(listener.failures.single().contains("Automatic retries are paused"))
            assertEquals(15000L, audio.retryAfterMillis())
            val cause = listener.causes.single() as AndroidRecognitionFailure
            assertEquals(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, cause.platformError)
            assertEquals(AndroidRecognitionFailure.Stage.RECOGNITION, cause.stage)
            assertTrue(cause.dispatched)
            verify(service.engine).cancel()
            verify(service.engine).destroy()
            // A retired binder cannot extend the cooldown or trigger another retry.
            platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            assertEquals(0, listener.retryable)
            assertEquals(1, listener.failures.size)
            assertEquals(15000L, audio.retryAfterMillis())
        } finally {
            audio.close()
        }
    }

    @Test fun networkFailureKeepsItsDetailedCodeAndExistingAutomaticRetryEligibility() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            service.listener().onReadyForSpeech(Bundle())
            service.listener().onError(SpeechRecognizer.ERROR_NETWORK)
            assertEquals(listOf("VOICE_RECOGNIZER_NETWORK_FAILED"), listener.codes)
            assertEquals(1, listener.retryable)
            assertTrue(listener.repairs.isEmpty())
            assertEquals(500L, audio.retryAfterMillis())
        } finally {
            audio.close()
        }
    }

    @Test fun startupDeadlineKeepsItsDetailedTimeoutCodeAndRequiresServiceRepair() {
        val service = Service()
        val audio = audio(service, RecognitionStartGate { 0L })
        val listener = Listener()
        try {
            audio.listen(listener)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(15))
            assertEquals(listOf("VOICE_RECOGNIZER_TIMED_OUT"), listener.codes)
            assertEquals(listOf(VoiceRecoveryAction.SPEECH_SERVICE), listener.repairs)
            assertEquals(0, listener.retryable)
            service.listener().onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            assertEquals(1, listener.codes.size)
        } finally {
            audio.close()
        }
    }

    @Test fun completedTurnsReuseOneQualifiedRecognizerAndIgnoreTheOldListener() {
        var now = 0L
        val service = Service()
        val audio = audio(service, RecognitionStartGate { now })
        val first = Listener()
        val second = Listener()
        try {
            audio.listen(first)
            audio.listen(first)
            val old = service.listener()
            old.onReadyForSpeech(Bundle())
            old.onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("First turn")) })
            // VoiceSession calls stop() after final and again before the next turn.
            repeat(3) { audio.stop() }
            verify(service.engine, never()).cancel()
            verify(service.engine, never()).destroy()
            now = 500
            audio.listen(second)
            assertEquals(1, service.creations)
            assertEquals(1, service.qualifications)
            verify(service.engine, times(2)).startListening(any(Intent::class.java))
            old.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
            old.onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Stale result")) })
            assertEquals("First turn", first.final)
            assertTrue(first.failures.isEmpty())
            assertTrue(second.failures.isEmpty())
            assertEquals("", second.final)
            service.listener().onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Second turn")) })
            assertEquals("Second turn", second.final)
            audio.releaseRecognition()
            verify(service.engine, times(1)).cancel()
            verify(service.engine, times(1)).destroy()
        } finally {
            audio.close()
        }
        verify(service.engine, times(1)).destroy()
    }

    @Test fun quietTranslationTurnsReuseTheQualifiedServiceWithoutNewBindings() {
        var now = 0L
        val service = Service()
        val audio = audio(service, RecognitionStartGate { now }).apply { translationLanguages = listOf("en-US", "fr-FR") }
        try {
            for (error in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                val listener = Listener()
                audio.listen(listener)
                val old = service.listener()
                old.onReadyForSpeech(Bundle())
                old.onError(error)
                assertTrue(listener.failures.isEmpty())
                assertEquals("", listener.final)
                repeat(3) { audio.stop() }
                verify(service.engine, never()).cancel()
                verify(service.engine, never()).destroy()
                now += 500
                old.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
                assertEquals(0L, audio.retryAfterMillis())
            }
            val recovered = Listener()
            audio.listen(recovered)
            assertEquals(1, service.creations)
            assertEquals(1, service.qualifications)
            verify(service.engine, times(3)).startListening(any(Intent::class.java))
            service.listener().onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Bonjour")) })
            assertEquals("Bonjour", recovered.final)
            assertTrue(VoiceMicrophoneLease.acquire("after-quiet-translation"))
            VoiceMicrophoneLease.release("after-quiet-translation")
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("after-quiet-translation")
        }
        verify(service.engine, times(1)).destroy()
    }

    @Test fun aDeniedRetryRetainsTheRateLimitAndServiceRepairCategoriesAcrossNavigation() {
        for (error in listOf(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, SpeechRecognizer.ERROR_CLIENT)) {
            val gate = RecognitionStartGate { 0L }
            val service = Service()
            val first = audio(service, gate)
            val original = Listener()
            first.listenWithFeedback(original) { false }
            service.listener().onError(error)
            first.close()
            val nextService = Service()
            val next = audio(nextService, gate)
            try {
                repeat(3) {
                    val denied = Listener()
                    next.listenWithFeedback(denied) { false }
                    assertEquals(original.codes, denied.codes)
                    assertEquals(original.repairs, denied.repairs)
                    assertEquals(0, denied.retryable)
                    assertEquals(0, nextService.creations)
                }
                assertEquals(if (error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS) 15_000L else 5_000L, next.retryAfterMillis())
            } finally {
                next.close()
            }
        }
    }

    @Test fun requestLimitNeverAutoRestartsAContinuousVoiceSessionBeforeOrAfterReady() {
        for (ready in listOf(false, true)) {
            var now = 0L
            val service = Service()
            val audio = audio(service, RecognitionStartGate { now })
            val session = VoiceSession(audio, { true }, {}, { now }).apply { autoContinue = true }
            try {
                session.access(enabled = true, permission = true, foreground = true)
                session.resume()
                val platform = service.listener()
                if (ready) platform.onReadyForSpeech(Bundle())
                platform.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS)
                assertEquals(VoicePhase.ERROR, session.state.phase)
                assertEquals(VoiceRecoveryAction.SPEECH_SERVICE, session.state.recoveryAction)
                assertEquals(15000L, session.state.retryAtMillis)
                now = 20000
                session.tick()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
                verify(service.engine, times(1)).startListening(any(Intent::class.java))
                assertEquals(VoicePhase.ERROR, session.state.phase)
                session.resume()
                verify(service.engine, times(2)).startListening(any(Intent::class.java))
            } finally {
                session.close()
            }
        }
    }

    @Test fun changingLanguageRequalifiesAndChangingPrivacyModeRecreatesTheRecognizer() {
        var now = 0L
        val service = Service()
        val audio = audio(service, RecognitionStartGate { now }).apply { languageTag = "en-US" }
        try {
            fun finish() = service.listener().onResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Complete")) })
            audio.listen(Listener())
            finish()
            now = 500
            audio.languageTag = "fr-CA"
            audio.listen(Listener())
            assertEquals(1, service.creations)
            assertEquals(2, service.qualifications)
            finish()
            now = 1000
            audio.allowOnlineSpeech = true
            audio.listen(Listener())
            assertEquals(2, service.creations)
            assertEquals(3, service.qualifications)
            assertEquals(listOf(true, true, false), service.modes)
            verify(service.engine, times(1)).destroy()
        } finally {
            audio.close()
        }
        verify(service.engine, times(2)).destroy()
    }

    @Test fun localMicrophoneOwnerBlocksSystemRecognitionUntilCaptureIsReleased() {
        var now = 0L
        val service = Service()
        val audio = audio(service, RecognitionStartGate { now })
        assertTrue(VoiceMicrophoneLease.acquire("local-test"))
        try {
            val blocked = Listener()
            audio.listen(blocked)
            assertEquals(0, service.creations)
            assertTrue(blocked.failures.single().contains("Another voice session"))
            VoiceMicrophoneLease.release("local-test")
            now = 500
            audio.listen(Listener())
            assertEquals(1, service.creations)
            assertFalse(VoiceMicrophoneLease.acquire("another-local-test"))
            audio.stop()
            assertTrue(VoiceMicrophoneLease.acquire("another-local-test"))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("local-test")
            VoiceMicrophoneLease.release("another-local-test")
        }
    }

    @Test fun serviceUnavailableReleasesTheCommonMicrophoneLease() {
        val service = Service().apply { available = false }
        val audio = audio(service, RecognitionStartGate { 0L })
        try {
            audio.listen(Listener())
            assertTrue(VoiceMicrophoneLease.acquire("recovered-local-test"))
        } finally {
            audio.close()
            VoiceMicrophoneLease.release("recovered-local-test")
        }
    }

    @Test fun failedSystemRecorderDestructionRetainsItsLeaseAndCannotStartAReplacement() {
        val service = Service()
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        var owner: String? = null
        val audio = AndroidVoiceAudio(context, Executor { it.run() }, { _, _ -> mock(TextToSpeech::class.java) }, service, RecognitionStartGate { 1000L }) { _, message, _ ->
            Regex("session=([A-Za-z0-9-]+)").find(message)?.groupValues?.get(1)?.let { owner = it }
        }
        try {
            audio.listen(Listener())
            assertEquals(1, service.creations)
            val original = IllegalStateException("private platform release detail")
            doThrow(original).`when`(service.engine).destroy()
            audio.stop()
            assertEquals(VoiceMicrophoneLease.ReleaseState.RELEASE_UNCONFIRMED, VoiceMicrophoneLease.observeOwned(requireNotNull(owner))?.releaseState)
            assertFalse(VoiceMicrophoneLease.acquire("replacement-recorder"))
            VoiceMicrophoneLease.release("replacement-recorder")
            val retry = Listener()
            audio.listen(retry)
            assertEquals(listOf("VOICE_MICROPHONE_RELEASE_UNCONFIRMED"), retry.codes)
            assertTrue(retry.causes.single()?.cause === original)
            assertEquals(1, service.creations)
            audio.close()
            verify(service.engine, times(1)).destroy()
            assertTrue(VoiceMicrophoneLease.isHeld())
        } finally {
            audio.close()
            // Test-only cleanup; production deliberately keeps the process lease until restart.
            owner?.let(VoiceMicrophoneLease::release)
            VoiceMicrophoneLease.release("replacement-recorder")
        }
    }
}
