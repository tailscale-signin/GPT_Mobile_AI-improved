package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnostics
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonshineVoiceRecognizerTest {
    @Test fun systemMutedInputHasItsOwnCodeAndNeverSchedulesCaptureRecreation() {
        val failure = LocalVoiceCaptureException("Input paused", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true, systemMicrophoneMuted = true)
        val capture = FakeCapture(readFailure = failure)
        val fixture = Fixture(FakeDecoder(reusable = true), capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(capture.released.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(listOf("VOICE_MICROPHONE_SYSTEM_MUTED"), fixture.codes)
            assertTrue(fixture.retryDelays.isEmpty())
            assertEquals(VoiceCaptureFailureCause.SYSTEM_MUTED, observedVoiceCaptureCause(fixture.codes.single(), fixture.causes.single()))
            assertEquals(VoiceCaptureRecovery.WAIT_FOR_INPUT_CHANGE, observedVoiceCaptureCause(fixture.codes.single(), null)?.recovery())
            assertEquals(1, capture.closeCount.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun recorderStartupDoesNotAnnounceListeningBeforeCapturedPcm() {
        val emptyRead = CountDownLatch(1)
        val accepted = CountDownLatch(1)
        val capture = FakeCapture(beforeRead = { emptyRead.countDown() })
        val decoder = FakeDecoder { accepted.countDown() }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(emptyRead.await(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(0, fixture.readyEvents.get())
            capture.chunks.add(FloatArray(1600) { .1f })
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(1, fixture.readyEvents.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun capturePolicyFailureRetainsAnInitializedReusableRecognizer() {
        val initialized = CountDownLatch(1)
        val failure = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = false)
        val decoder = FakeDecoder(reusable = true, beforeStart = { initialized.countDown() })
        val capture = FakeCapture(readFailure = failure, beforeRead = { assertTrue(initialized.await(3, TimeUnit.SECONDS)) })
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(capture.released.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(listOf("VOICE_MICROPHONE_POLICY_SILENCED"), fixture.codes)
            assertEquals(0, fixture.readyEvents.get())
            assertEquals(1, decoder.streamReleases.get())
            assertEquals(0, decoder.closeCount.get())
            assertEquals(0, fixture.releases.get())
        } finally {
            fixture.close()
        }
        assertEquals(1, decoder.closeCount.get())
        assertEquals(1, fixture.releases.get())
    }

    @Test fun captureFailureCannotHideALaterDecoderFaultAndRetainAnUnhealthyModel() {
        for (failDuringAccept in listOf(false, true)) {
            val failure = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = false)
            val captured = AtomicInteger()
            val capture = FakeCapture()
            val decoder = FakeDecoder(reusable = true, beforeStart = { assertTrue(capture.released.await(3, TimeUnit.SECONDS)) }, finishFailure = IllegalStateException("Native finalize failed").takeUnless { failDuringAccept }) {
                if (failDuringAccept) throw IllegalStateException("Native accept failed")
            }
            val fixture = Fixture(decoder, capture = capture, captureFactory = {
                object : LocalVoiceCapture by capture {
                    override fun read(): FloatArray = if (captured.getAndIncrement() == 0) FloatArray(1600) { .1f } else throw failure
                }
            })
            try {
                fixture.audio.listen(fixture.listener)
                assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
                fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
                fixture.drain()
                assertEquals(0, decoder.streamReleases.get())
                assertEquals(1, decoder.closeCount.get())
                assertEquals(1, fixture.releases.get())
                assertTrue(fixture.finals.isEmpty())
            } finally {
                fixture.close()
            }
        }
    }

    @Test fun coldModelCapturesFirstWordsAndFinishesCaptureBeforeLoadingCompletes() {
        val loading = CountDownLatch(1)
        val finishLoading = CountDownLatch(1)
        val captured = CountDownLatch(1)
        val decoder = FakeDecoder(beforeStart = {
            loading.countDown()
            assertTrue(finishLoading.await(3, TimeUnit.SECONDS))
        }).apply { finalOnFinish = "The first words are preserved" }
        val capture = FakeCapture(beforeRead = { captured.countDown() }).apply {
            repeat(80) { index -> chunks.add(FloatArray(1600) { index / 100f }) }
        }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.captureBatchMs = 100
            // Seed the separately tested interruption handoff; its prefix must precede
            // the new recorder even when the user finishes during cold initialization.
            @Suppress("UNCHECKED_CAST")
            val preRoll = fixture.audio.javaClass.getDeclaredField("pendingPreRoll").apply { isAccessible = true }
                .get(fixture.audio) as AtomicReference<List<VoicePreRoll>>
            preRoll.set(listOf(VoicePreRoll(FloatArray(1600) { -.1f }, System.nanoTime())))
            fixture.audio.listen(fixture.listener)
            assertTrue(loading.await(3, TimeUnit.SECONDS))
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            assertTrue(captured.await(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(1, fixture.readyEvents.get())
            assertTrue(decoder.firstSamples.isEmpty())
            assertFalse(fixture.deadlines.any { it.first == 12_000L })
            fixture.audio.finishListening()
            assertTrue(capture.released.await(3, TimeUnit.SECONDS))
            finishLoading.countDown()
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(listOf(-.1f) + (0 until 80).map { it / 100f }, decoder.firstSamples.toList())
            assertEquals(listOf("The first words are preserved"), fixture.finals)
            assertTrue(fixture.codes.isEmpty())
        } finally {
            finishLoading.countDown()
            fixture.close()
        }
    }

    @Test fun startupCaptureHasABoundedThirtySecondBudgetWhileTheDecoderLoads() {
        val loading = CountDownLatch(1)
        val finishLoading = CountDownLatch(1)
        val decoder = FakeDecoder(beforeStart = {
            loading.countDown()
            assertTrue(finishLoading.await(3, TimeUnit.SECONDS))
        })
        val capture = FakeCapture().apply {
            repeat(305) { chunks.add(FloatArray(1600) { .1f }) }
        }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.captureBatchMs = 100
            fixture.audio.listen(fixture.listener)
            assertTrue(loading.await(3, TimeUnit.SECONDS))
            assertTrue(capture.released.await(3, TimeUnit.SECONDS))
            finishLoading.countDown()
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(listOf("VOICE_AUDIO_QUEUE_OVERFLOW"), fixture.codes)
            assertTrue(fixture.finals.isEmpty())
            assertTrue(decoder.firstSamples.isEmpty())
            assertEquals(1, capture.closeCount.get())
        } finally {
            finishLoading.countDown()
            fixture.close()
        }
    }

    @Test fun cancellationDuringModelLoadingStopsCaptureAndDiscardsEarlyAudio() {
        val loading = CountDownLatch(1)
        val finishLoading = CountDownLatch(1)
        val decoder = FakeDecoder(beforeStart = {
            loading.countDown()
            assertTrue(finishLoading.await(3, TimeUnit.SECONDS))
        }).apply { finalOnFinish = "Cancelled words" }
        val capture = FakeCapture().apply { chunks.add(FloatArray(1600) { .1f }) }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(loading.await(3, TimeUnit.SECONDS))
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            fixture.audio.stop()
            assertTrue(capture.released.await(3, TimeUnit.SECONDS))
            finishLoading.countDown()
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertTrue(decoder.firstSamples.isEmpty())
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.codes.isEmpty())
            assertEquals(1, capture.closeCount.get())
            assertEquals(1, fixture.releases.get())
        } finally {
            finishLoading.countDown()
            fixture.close()
        }
    }

    @Test fun aHeldMicrophoneLeaseReportsAdmissionWithoutCreatingCaptureAndExplicitRetryRecovers() {
        val owner = "independent-active-capture"
        val created = AtomicInteger()
        val decoder = FakeDecoder()
        val capture = FakeCapture()
        val fixture = Fixture(decoder, capture = capture, captureFactory = {
            created.incrementAndGet()
            capture
        })
        try {
            assertTrue(VoiceMicrophoneLease.acquire(owner, VoiceMicrophoneLease.OwnerKind.INTERRUPTION_MONITOR, 37))
            VoiceMicrophoneLease.requestRelease(owner)
            fixture.audio.listen(fixture.listener)
            assertEquals(listOf("VOICE_MICROPHONE_BUSY"), fixture.codes)
            assertEquals(listOf(500L), fixture.retryDelays)
            val cause = fixture.causes.single() as LocalVoiceCaptureException
            assertEquals("MICROPHONE_LEASE_HELD", cause.code)
            assertEquals("capture_lease", cause.phase)
            assertTrue(cause.retryable)
            val fields = cause.reportFields()
            assertEquals("INTERRUPTION_MONITOR", fields["voice_microphone_owner_kind"])
            assertEquals(37L, fields["voice_microphone_owner_generation"])
            assertEquals("RELEASE_REQUESTED", fields["voice_microphone_release_state"])
            assertEquals("OWNER_RELEASE_CONFIRMED", fields["voice_microphone_prerequisite"])
            assertTrue(fields["voice_microphone_owner_hash"].toString().matches(Regex("[a-f0-9]{64}")))
            assertFalse(fields.values.contains(owner))
            assertEquals(0L, cause.capturedSamples)
            assertEquals(0, created.get())
            assertTrue(fixture.deadlines.isEmpty())
            fixture.audio.stop()
            assertFalse(VoiceMicrophoneLease.acquire("lease-precheck-probe"))
            VoiceMicrophoneLease.release(owner)
            fixture.audio.listen(fixture.listener)
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            assertEquals(1, created.get())
            assertEquals(listOf("VOICE_MICROPHONE_BUSY"), fixture.codes)
        } finally {
            VoiceMicrophoneLease.release(owner)
            fixture.close()
            VoiceMicrophoneLease.release("lease-precheck-probe")
        }
    }

    @Test fun recorderDestructionFailureRetainsOwnershipAndPreventsFalseRetirement() {
        val lease = "failed-main-recorder-retirement"
        val failure = IllegalStateException("Private recorder release detail")
        val capture = FakeCapture(closeFailure = failure)
        val fixture = Fixture(FakeDecoder(), capture = capture, leaseIdentity = lease)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            fixture.audio.close()
            assertFalse(fixture.audio.awaitClosed(3_000))
            assertTrue(fixture.audio.retirementUnconfirmed)
            assertFalse(fixture.audio.isRetired)
            val admission = VoiceMicrophoneLease.acquireObserved("next-screen", VoiceMicrophoneLease.OwnerKind.SYSTEM_RECOGNITION, 2)
            assertFalse(admission.acquired)
            assertEquals(VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, admission.blocker?.ownerKind)
            assertEquals(VoiceMicrophoneLease.ReleaseState.RELEASE_UNCONFIRMED, admission.blocker?.releaseState)
            assertEquals(1, capture.closeCount.get())
        } finally {
            fixture.close()
            VoiceMicrophoneLease.release(lease)
            VoiceMicrophoneLease.release("next-screen")
        }
    }

    @Test fun silencedInputRetainsTheReleaseBarrierAfterFailedRecorderDestruction() {
        val lease = "failed-silenced-recorder-retirement"
        val closeFailure = IllegalStateException("Private release detail")
        val capture = FakeCapture(
            startFailure = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true),
            closeFailure = closeFailure
        )
        val fixture = Fixture(FakeDecoder(), capture = capture, leaseIdentity = lease)
        try {
            fixture.audio.listen(fixture.listener)
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(1, capture.closeCount.get())
            assertEquals(listOf("VOICE_MICROPHONE_RELEASE_UNCONFIRMED"), fixture.codes)
            assertSame(closeFailure, fixture.causes.single())
            assertTrue(fixture.audio.retirementUnconfirmed)
            assertTrue(fixture.retryableErrors.isEmpty())
            assertFalse(VoiceMicrophoneLease.acquire("after-failed-recreation"))
        } finally {
            fixture.close()
            VoiceMicrophoneLease.release(lease)
            VoiceMicrophoneLease.release("after-failed-recreation")
        }
    }

    @Test fun failedFinalPcmDrainStillClosesTheRecorderAndReportsTheFailure() {
        val failure = IllegalStateException("Private buffered audio detail")
        val capture = FakeCapture(drainFailure = failure)
        val fixture = Fixture(FakeDecoder(), capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(capture.started.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(1, capture.closeCount.get())
            assertEquals(listOf("VOICE_RECOGNIZER_FAILED"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            assertFalse(fixture.audio.retirementUnconfirmed)
            assertTrue(VoiceMicrophoneLease.acquire("after-drain-failure"))
        } finally {
            fixture.close()
            VoiceMicrophoneLease.release("after-drain-failure")
        }
    }

    @Test fun securityFailureReportsCurrentPermissionWithoutRetryOrInferredRevocation() {
        assertCapturePermissionFailure(grantedAtFailure = false, expected = false, duringRead = true)
        assertCapturePermissionFailure(grantedAtFailure = true, expected = true)
    }

    @Test fun retiredPermissionFailureCannotChangeANewGenerationOrPrivateSnapshot() {
        assertCapturePermissionFailure(grantedAtFailure = false, expected = true, duringRead = true) { trace ->
            trace.advance(2, reset = true).permission(true)
        }
        assertCapturePermissionFailure(grantedAtFailure = false, expected = null, duringRead = true) {
            VoiceDiagnosticTrace.clearAll()
        }
    }

    private fun assertCapturePermissionFailure(grantedAtFailure: Boolean, expected: Boolean?, duringRead: Boolean = false, retire: (VoiceDiagnosticTrace) -> Unit = {}) {
        val trace = VoiceDiagnosticTrace({ 10 }, { 1000 }, { true }, {})
        val permission = AtomicBoolean(true)
        val initialObservation = AtomicReference<Any?>()
        val failure = SecurityException("Private platform detail")
        val observeFailure = {
            initialObservation.set(trace.incidentFields()["voice_permission_granted"])
            permission.set(grantedAtFailure)
            retire(trace)
        }
        val capture = if (duringRead) {
            FakeCapture(readFailure = failure, beforeRead = observeFailure)
        } else {
            FakeCapture(startFailure = failure, beforeStart = observeFailure)
        }
        val attempts = AtomicInteger()
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, capture = capture, captureFactory = {
            attempts.incrementAndGet()
            capture
        }, permissionCheck = permission::get)
        try {
            fixture.audio.bindDiagnostics(trace.advance(1, reset = true))
            fixture.audio.listen(fixture.listener)
            if (duringRead) assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(true, initialObservation.get())
            val fields = trace.incidentFields()
            val report = IssueReportDiagnostics.fromFields("VOICE_STATE", fields, 1000)
            assertEquals(expected, fields["voice_permission_granted"])
            assertEquals(expected?.let(::JsonPrimitive), report?.values?.get("voice_permission_granted"))
            assertEquals(listOf("VOICE_MICROPHONE_PERMISSION_REQUIRED"), fixture.codes)
            assertEquals(listOf(VoiceRecoveryAction.MICROPHONE_PERMISSION), fixture.repairs)
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertTrue(fixture.finals.isEmpty())
            assertEquals(1, attempts.get())
            assertEquals(1, capture.closeCount.get())
            assertEquals(1, fixture.releases.get())
        } finally {
            fixture.close()
            trace.close()
        }
    }

    @Test fun systemSilencedCaptureRequiresAnExplicitRetryBeforeAnotherRecorder() {
        val failure = LocalVoiceCaptureException("Android is silencing input", "MICROPHONE_CAPTURE_SILENCED", "capture_start", retryable = true)
        val first = FakeCapture(startFailure = failure)
        val replacement = FakeCapture()
        val calls = AtomicInteger()
        val decoder = FakeDecoder(reusable = true) { events(LocalSpeechEvent.Final("recovered words")) }
        val fixture = Fixture(decoder, capture = first, captureFactory = {
            if (calls.incrementAndGet() == 1) first else replacement.also { assertTrue(first.closed) }
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(first.released.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(1, calls.get())
            assertEquals(1L, replacement.started.count)
            assertEquals(listOf("VOICE_MICROPHONE_POLICY_SILENCED"), fixture.codes)
            assertTrue(fixture.retryableErrors.isEmpty())
            fixture.audio.listen(fixture.listener)
            assertTrue(replacement.started.await(3, TimeUnit.SECONDS))
            replacement.chunks.add(FloatArray(1600))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(2, calls.get())
            assertEquals(listOf("recovered words"), fixture.finals)
            assertEquals(1, first.closeCount.get())
            assertEquals(1, replacement.closeCount.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun emptyFinalizationDoesNotDiscardNonEmptyPartialTranscript() {
        val accepted = CountDownLatch(1)
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Partial("recognized words"))
            accepted.countDown()
        }.apply { finalOnFinish = "" }
        val capture = FakeCapture().apply { chunks.add(FloatArray(1600) { 0.1f }) }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("recognized words"), fixture.finals)
            assertTrue(fixture.codes.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun lateSilencingDrainsCapturedAudioAndDeliversOnlyAnEditableTranscript() {
        val error = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", capturedSamples = 1600)
        val capture = FakeCapture(readFailure = error).apply { chunks.add(FloatArray(1600) { 0.1f }) }
        val decoder = FakeDecoder().apply { finalOnFinish = "captured words" }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("captured words"), fixture.partials)
            assertEquals(listOf("VOICE_MICROPHONE_POLICY_SILENCED"), fixture.codes)
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.retryableErrors.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun persistentSystemSilencingReleasesOneRecorderAndWaitsForManualRetry() {
        val failure = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true)
        val first = FakeCapture(readFailure = failure)
        val second = FakeCapture(readFailure = failure)
        val third = FakeCapture(readFailure = failure)
        val calls = AtomicInteger()
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, capture = first, captureFactory = {
            when (calls.incrementAndGet()) {
                1 -> first
                2 -> second.also { assertTrue(first.closed) }
                3 -> third.also { assertTrue(second.closed) }
                else -> error("Unexpected capture attempt")
            }
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(1, calls.get())
            assertEquals(listOf("VOICE_MICROPHONE_POLICY_SILENCED"), fixture.codes)
            assertTrue(fixture.retryDelays.isEmpty())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertTrue(fixture.finals.isEmpty())
            assertEquals(1, first.closeCount.get())
            assertEquals(0, second.closeCount.get())
            assertEquals(0, third.closeCount.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun finishingAnUnrecoveredSilentCapturePreservesItsCauseWithoutFinalizingEmptyInput() {
        val failure = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_read", retryable = true)
        val calls = AtomicInteger()
        val capture = FakeCapture(startFailure = failure)
        val decoder = FakeDecoder().apply { finalOnFinish = "must not submit uncaptured words" }
        val fixture = Fixture(decoder, captureFactory = {
            calls.incrementAndGet()
            capture
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(capture.released.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.audio.finishListening()
            fixture.drain()
            assertEquals(1, calls.get())
            assertEquals(listOf("VOICE_MICROPHONE_POLICY_SILENCED"), fixture.codes)
            assertEquals(listOf(failure), fixture.causes)
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.partials.isEmpty())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertTrue(decoder.firstSamples.isEmpty())
            assertEquals(1, capture.closeCount.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun capturedPcmClearsTheEarlierDeadRecorderCauseEvenWhenNoWordsAreRecognized() {
        val failure = LocalVoiceCaptureException("Recorder stopped", "MICROPHONE_DEAD_OBJECT", "capture_read", retryable = true)
        val first = FakeCapture(startFailure = failure)
        val replacement = FakeCapture().apply { chunks.add(FloatArray(1600) { .1f }) }
        val accepted = CountDownLatch(1)
        val decoder = FakeDecoder { accepted.countDown() }.apply { finalOnFinish = "" }
        val calls = AtomicInteger()
        val fixture = Fixture(decoder, captureFactory = { if (calls.incrementAndGet() == 1) first else replacement })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(2, calls.get())
            assertEquals(listOf("VOICE_NO_SPEECH"), fixture.codes)
            assertEquals(listOf<Throwable?>(null), fixture.causes)
            assertTrue(fixture.finals.isEmpty())
            assertEquals(1, decoder.firstSamples.size)
        } finally {
            fixture.close()
        }
    }

    @Test fun doneSpeakingBeforeTheDecoderWorkerIsReadySkipsLoadingAndMicrophoneAdmission() {
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder)
        val release = CountDownLatch(1)
        fixture.worker.execute { release.await(3, TimeUnit.SECONDS) }
        try {
            fixture.audio.listen(fixture.listener)
            fixture.audio.finishListening()
            release.countDown()
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertTrue(decoder.threads.isEmpty())
            assertEquals(1L, fixture.capture.started.count)
            assertEquals(0, fixture.releases.get())
            assertTrue(fixture.finals.isEmpty())
            assertEquals(listOf("VOICE_NO_SPEECH"), fixture.codes)
        } finally {
            release.countDown()
            fixture.close()
        }
    }

    @Test fun cancellationAfterSilencedInputCannotReopenCaptureOrDeliverAStaleFailure() {
        val failure = LocalVoiceCaptureException("Input silenced", "MICROPHONE_CAPTURE_SILENCED", "capture_start", retryable = true)
        val attempts = AtomicInteger()
        val first = FakeCapture(startFailure = failure)
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, captureFactory = {
            attempts.incrementAndGet()
            first
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(first.released.await(3, TimeUnit.SECONDS))
            fixture.audio.stop()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(1, attempts.get())
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.codes.isEmpty())
            assertTrue(VoiceMicrophoneLease.acquire("cancelled-retry"))
        } finally {
            VoiceMicrophoneLease.release("cancelled-retry")
            fixture.close()
        }
    }

    @Test fun deniedAudioFocusKeepsItsCauseAndDefersRetryUntilTheSessionBackoff() {
        val failure = LocalVoiceCaptureException(
            "Another audio session holds focus",
            "MICROPHONE_FOCUS_DENIED",
            "audio_focus",
            retryable = true,
            audioFocusResult = 0
        )
        val capture = FakeCapture(startFailure = failure)
        val calls = AtomicInteger()
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, capture = capture, captureFactory = {
            assertEquals("Audio focus must not be retried without a backoff", 1, calls.incrementAndGet())
            capture
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(1, calls.get())
            assertEquals(listOf("VOICE_MICROPHONE_FOCUS_DENIED"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            assertEquals(listOf(1_000L), fixture.retryDelays)
            assertEquals(1, fixture.retryableErrors.size)
            assertTrue(fixture.finals.isEmpty())
            assertEquals(1, capture.closeCount.get())
            assertEquals(0, failure.diagnosticFields()["audioFocusResult"])
            assertEquals(null, failure.diagnosticFields()["audioReadResult"])
        } finally {
            fixture.close()
        }
    }

    @Test fun aRecorderLostBeforePcmIsRecreatedOnceAndOldDeadlinesCannotEndItsReplacement() {
        val first = FakeCapture(readFailure = LocalVoiceCaptureException("Recorder unavailable", "MICROPHONE_DEAD_OBJECT", "capture_read", retryable = true))
        val replacement = FakeCapture()
        val factoryCalls = AtomicInteger()
        val decoder = FakeDecoder { events(LocalSpeechEvent.Final("recovered words")) }
        val fixture = Fixture(decoder, capture = first, captureFactory = {
            if (factoryCalls.incrementAndGet() == 1) first else replacement.also { assertTrue(first.closed) }
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(replacement.started.await(3, TimeUnit.SECONDS))
            // The scheduler can already have queued an old callback when cancellation runs.
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            fixture.deadlines.first { it.first == 30_000L }.second.invoke()
            replacement.chunks.add(FloatArray(1600))
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(2, factoryCalls.get())
            assertEquals(1, first.closeCount.get())
            assertEquals(1, replacement.closeCount.get())
            assertEquals(listOf("recovered words"), fixture.finals)
            assertTrue(fixture.codes.isEmpty())
            assertEquals(1, fixture.releases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun aPartialPlatformPcmBufferPreventsSilentCaptureRecreation() {
        val failure = LocalVoiceCaptureException("Capture stopped", "MICROPHONE_DEAD_OBJECT", "capture_read", retryable = true, capturedSamples = 128)
        val first = FakeCapture(readFailure = failure)
        val calls = AtomicInteger()
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, capture = first, captureFactory = {
            assertEquals(1, calls.incrementAndGet())
            first
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(1, calls.get())
            assertEquals(listOf("VOICE_MICROPHONE_DEAD_OBJECT"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            val owner = requireNotNull(failure.microphoneObservation)
            assertEquals(VoiceMicrophoneLease.ObservationKind.OWNED_CAPTURE, owner.observationKind)
            assertEquals(VoiceMicrophoneLease.OwnerKind.LOCAL_RECOGNITION, owner.ownerKind)
            assertEquals(VoiceMicrophoneLease.ReleaseState.HELD, owner.releaseState)
            assertFalse("voice_microphone_prerequisite" in failure.reportFields())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertEquals(1, first.closeCount.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun aSecondInitializationFailureEndsTheTurnWithoutAnUnboundedRetry() {
        val failure = LocalVoiceCaptureException("Recorder could not start", "MICROPHONE_START_FAILED", "capture_start", retryable = true)
        val first = FakeCapture(startFailure = failure)
        val second = FakeCapture(startFailure = failure)
        val calls = AtomicInteger()
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, captureFactory = {
            when (calls.incrementAndGet()) {
                1 -> first
                2 -> second.also { assertTrue(first.closed) }
                else -> error("Capture retry exceeded its limit")
            }
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(2, calls.get())
            assertEquals(listOf("VOICE_MICROPHONE_START_FAILED"), fixture.codes)
            assertTrue(fixture.retryableErrors.isEmpty())
            assertEquals(1, first.closeCount.get())
            assertEquals(1, second.closeCount.get())
            assertEquals(1, fixture.releases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun cancellationDuringReplacementCreationClosesItWithoutStartingAnotherCapture() {
        val first = FakeCapture(startFailure = LocalVoiceCaptureException("Recorder unavailable", "MICROPHONE_UNINITIALIZED", "capture_initialization", retryable = true))
        val second = FakeCapture()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val calls = AtomicInteger()
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, captureFactory = {
            if (calls.incrementAndGet() == 1) {
                first
            } else {
                entered.countDown()
                assertTrue(resume.await(3, TimeUnit.SECONDS))
                second
            }
        })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            fixture.audio.stop()
            resume.countDown()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(2, calls.get())
            assertEquals(1L, second.started.count)
            assertEquals(1, first.closeCount.get())
            assertEquals(1, second.closeCount.get())
            assertTrue(fixture.codes.isEmpty())
            assertTrue(fixture.finals.isEmpty())
            assertEquals(1, fixture.releases.get())
        } finally {
            resume.countDown()
            fixture.close()
        }
    }

    @Test fun closeDuringInferenceNeverFreesNativeStateUntilInferenceReturns() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val decoder = FakeDecoder {
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
            events(LocalSpeechEvent.Final("stale result"))
        }
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            fixture.audio.close()
            assertFalse(decoder.closed.await(100, TimeUnit.MILLISECONDS))
            assertFalse(VoiceMicrophoneLease.acquire("other-session"))
            resume.countDown()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertTrue(fixture.finals.isEmpty())
            assertEquals(1, fixture.releases.get())
            assertTrue(VoiceMicrophoneLease.acquire("other-session"))
            VoiceMicrophoneLease.release("other-session")
            assertEquals(1, decoder.threads.distinct().size)
        } finally {
            resume.countDown()
            fixture.close()
            VoiceMicrophoneLease.release("other-session")
        }
    }

    @Test fun microphoneHandoffWaitsForCleanupAndDoesNotConfuseStopWithRelease() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val decoder = FakeDecoder {
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
        }
        val fixture = Fixture(decoder)
        val released = mutableListOf<Boolean>()
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            fixture.audio.stopCapture(released::add)
            assertTrue(released.isEmpty())
            assertFalse(VoiceMicrophoneLease.acquire("handoff-test"))
            resume.countDown()
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.deadlines.single { it.first == 100L }.second()
            assertEquals(listOf(true), released)
            assertTrue(VoiceMicrophoneLease.acquire("handoff-test"))
            assertTrue(fixture.capture.closed)
            assertEquals(1, fixture.releases.get())
        } finally {
            resume.countDown()
            fixture.close()
            VoiceMicrophoneLease.release("handoff-test")
        }
    }

    @Test fun timedOutMicrophoneHandoffDoesNotReleaseUnconfirmedOwnership() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val decoder = FakeDecoder {
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
        }
        val fixture = Fixture(decoder)
        val released = mutableListOf<Boolean>()
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            fixture.deadlines.clear()
            fixture.audio.stopCapture(released::add)
            var scheduledWait = 0L
            repeat(80) {
                val timer = requireNotNull(fixture.deadlines.poll())
                assertTrue(timer.first in 1L..100L)
                scheduledWait += timer.first
                timer.second()
            }
            assertEquals(listOf(false), released)
            assertTrue(scheduledWait <= VoiceCaptureHandoff.TIMEOUT_MILLIS)
            assertTrue(fixture.deadlines.isEmpty())
            assertFalse(VoiceMicrophoneLease.acquire("timed-out-handoff-test"))
            resume.countDown()
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.audio.stopCapture(released::add)
            assertEquals(listOf(false, true), released)
            assertTrue(VoiceMicrophoneLease.acquire("timed-out-handoff-test"))
        } finally {
            resume.countDown()
            fixture.close()
            VoiceMicrophoneLease.release("timed-out-handoff-test")
        }
    }

    @Test fun missingModelDoesNotCreateDecoderOpenMicrophoneOrDownload() {
        val fixture = Fixture(FakeDecoder(), modelsPresent = false)
        try {
            fixture.audio.listen(fixture.listener)
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf(VoiceRecoveryAction.LOCAL_MODEL), fixture.repairs)
            assertEquals(1L, fixture.capture.started.count)
            assertEquals(0, fixture.releases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun unsupportedLanguageAndMissingPermissionDoNotAcquireMicrophone() {
        val fixture = Fixture(FakeDecoder())
        try {
            fixture.audio.languageTag = "pt-PT"
            fixture.audio.listen(fixture.listener)
            assertEquals(listOf(VoiceRecoveryAction.LOCAL_MODEL), fixture.repairs)
            assertEquals(1L, fixture.capture.started.count)
        } finally {
            fixture.close()
        }
        val noPermission = Fixture(FakeDecoder(), permission = false)
        try {
            noPermission.audio.listen(noPermission.listener)
            assertEquals(listOf(VoiceRecoveryAction.MICROPHONE_PERMISSION), noPermission.repairs)
        } finally {
            noPermission.close()
        }
    }

    @Test fun finalTranscriptArrivesOnceAndEventuallyReleasesNativeResources() {
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Speech)
            events(LocalSpeechEvent.Partial("hello"))
            events(LocalSpeechEvent.Final("hello world"))
        }
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("hello world"), fixture.finals)
            assertTrue(fixture.capture.closed)
            assertEquals(1, fixture.releases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun decoderCallbackFailureStopsCaptureWithoutThrowingAcrossTheCallback() {
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Speech)
            events(LocalSpeechEvent.Failure("MOONSHINE_CALLBACK_ERROR"))
        }
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.errors.single().contains("stopped unexpectedly"))
            assertTrue(fixture.capture.closed)
            assertEquals(1, fixture.releases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun silenceDeadlineStopsCaptureAndNeverSendsAnEmptyTurn() {
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.errors.isEmpty())
            assertTrue(fixture.retryableErrors.single().contains("No speech"))
            assertEquals(1, decoder.finishCount.get())
            assertEquals(listOf("VOICE_NO_SPEECH"), fixture.codes)
            assertTrue(fixture.capture.closed)
        } finally {
            fixture.close()
        }
    }

    @Test fun silenceDeadlineFinalizesBufferedSpeechBeforeDeclaringNoSpeech() {
        val accepted = CountDownLatch(1)
        val decoder = FakeDecoder { accepted.countDown() }.apply { finalOnFinish = "Buffered final words" }
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600) { .1f })
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(1, decoder.finishCount.get())
            assertEquals(listOf("Buffered final words"), fixture.finals)
            assertTrue(fixture.codes.isEmpty())
            assertTrue(fixture.capture.closed)
        } finally {
            fixture.close()
        }
    }

    @Test fun silenceDeadlineDrainsQueuedPcmBeforeFinalizing() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val captured = CountDownLatch(1)
        val capture = FakeCapture(beforeRead = { captured.countDown() }).apply {
            chunks.add(FloatArray(1600) { .1f })
            chunks.add(FloatArray(1600) { .2f })
        }
        val decoder = FakeDecoder {
            if (firstSamples.size == 1) {
                entered.countDown()
                assertTrue(resume.await(3, TimeUnit.SECONDS))
            }
        }.apply { finalOnFinish = "Both audio chunks" }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(captured.await(3, TimeUnit.SECONDS))
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            resume.countDown()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(listOf(.1f, .2f), decoder.firstSamples.toList())
            assertEquals(1, decoder.finishCount.get())
            assertEquals(listOf("Both audio chunks"), fixture.finals)
            assertTrue(fixture.codes.isEmpty())
        } finally {
            resume.countDown()
            fixture.close()
        }
    }

    @Test fun nativeFinalizeFailureAfterSilenceDeadlineRemainsAnExecutionFailure() {
        val failure = IllegalStateException("Native finalization failed")
        val decoder = FakeDecoder(finishFailure = failure)
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.submit {}.get(3, TimeUnit.SECONDS)
            fixture.drain()
            assertEquals(1, decoder.finishCount.get())
            assertEquals(listOf("VOICE_RECOGNIZER_FAILED"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertTrue(fixture.finals.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun permissionRevocationAfterPrecheckRequiresPermissionRepairAndReleasesCapture() {
        val failure = SecurityException("Private platform detail")
        val decoder = FakeDecoder()
        val fixture = Fixture(decoder, capture = FakeCapture(startFailure = failure))
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf(VoiceRecoveryAction.MICROPHONE_PERMISSION), fixture.repairs)
            assertEquals(listOf("VOICE_MICROPHONE_PERMISSION_REQUIRED"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.errors.isEmpty())
            assertTrue(fixture.capture.closed)
            assertEquals(1, fixture.releases.get())
            assertTrue(VoiceMicrophoneLease.acquire("after-permission-failure"))
        } finally {
            fixture.close()
            VoiceMicrophoneLease.release("after-permission-failure")
        }
    }

    @Test fun missingNativeRuntimePreservesCauseAndOffersARepairInsteadOfAnAutomaticRetry() {
        val failure = UnsatisfiedLinkError("Private native library path")
        val fixture = Fixture(FakeDecoder(), decoderFactoryFailure = failure)
        try {
            fixture.audio.listen(fixture.listener)
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf(VoiceRecoveryAction.LOCAL_MODEL), fixture.repairs)
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.errors.isEmpty())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertEquals(1L, fixture.capture.started.count)
            assertEquals(1, fixture.releases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun selectedNpuInitializationAndExecutionFailuresDoNotCreateAReplacementDecoder() {
        for (duringExecution in listOf(false, true)) {
            val failure = VoiceRecognitionRuntimeException("ASR_NPU_EXECUTION_FAILED", "Selected NPU runtime failed")
            val decoder = FakeDecoder(
                beforeStart = { if (!duringExecution) throw failure },
                accept = { throw failure }
            )
            val fixture = Fixture(decoder)
            try {
                fixture.audio.listen(fixture.listener)
                if (duringExecution) {
                    assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
                    fixture.capture.chunks.add(FloatArray(1600))
                }
                assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
                fixture.worker.shutdown()
                assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
                fixture.drain()
                assertEquals(1, fixture.decoderFactoryCalls.get())
                assertEquals(listOf("VOICE_RECOGNIZER_FAILED"), fixture.codes)
                assertSame(failure, fixture.causes.single())
                assertEquals(listOf(VoiceRecoveryAction.LOCAL_MODEL), fixture.repairs)
                assertTrue(fixture.retryableErrors.isEmpty())
                assertTrue(fixture.finals.isEmpty())
                assertEquals(1, fixture.releases.get())
            } finally {
                fixture.close()
            }
        }
    }

    @Test fun nativeAllocationFailureIsReportedAndReleasesModelAndMicrophoneOwnership() {
        val failure = OutOfMemoryError("Private allocation detail")
        val fixture = Fixture(FakeDecoder(), decoderFactoryFailure = failure)
        try {
            fixture.audio.listen(fixture.listener)
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf(VoiceRecoveryAction.LOCAL_MODEL), fixture.repairs)
            assertEquals(listOf("VOICE_RECOGNIZER_MEMORY_PRESSURE"), fixture.codes)
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.errors.isEmpty())
            assertTrue(fixture.retryableErrors.isEmpty())
            assertEquals(1, fixture.releases.get())
            assertTrue(VoiceMicrophoneLease.acquire("after-memory-failure"))
        } finally {
            fixture.close()
            VoiceMicrophoneLease.release("after-memory-failure")
        }
    }

    @Test fun nativeFailureAfterSilenceDeadlineCannotBePromotedToAutomaticRetry() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val failure = UnsatisfiedLinkError("Private runtime failure")
        val decoder = FakeDecoder {
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
            throw failure
        }
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            resume.countDown()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("VOICE_RECOGNIZER_UNAVAILABLE"), fixture.codes)
            assertEquals(listOf(VoiceRecoveryAction.LOCAL_MODEL), fixture.repairs)
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.retryableErrors.isEmpty())
        } finally {
            resume.countDown()
            fixture.close()
        }
    }

    @Test fun silenceDeadlineCannotHideDecoderCleanupFailure() {
        val failure = IllegalStateException("Private release failure")
        val decoder = FakeDecoder(closeFailure = failure)
        val fixture = Fixture(decoder)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.timersReady.await(3, TimeUnit.SECONDS))
            fixture.deadlines.first { it.first == 12_000L }.second.invoke()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("VOICE_RECOGNIZER_FAILED"), fixture.codes)
            assertTrue(fixture.errors.single().contains("releasing"))
            assertSame(failure, fixture.causes.single())
            assertTrue(fixture.retryableErrors.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun slowDecoderStopsAtTheBoundedQueueInsteadOfDroppingOrGrowingAudio() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Partial("Captured words"))
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
        }
        val fixture = Fixture(decoder)
        try {
            fixture.audio.captureBatchMs = 100
            fixture.audio.listen(fixture.listener)
            assertTrue(fixture.capture.started.await(3, TimeUnit.SECONDS))
            fixture.capture.chunks.add(FloatArray(1600))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repeat(45) { fixture.capture.chunks.add(FloatArray(1600)) }
            assertTrue(fixture.capture.released.await(3, TimeUnit.SECONDS))
            resume.countDown()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertTrue(fixture.finals.isEmpty())
            assertTrue(fixture.errors.single().contains("could not keep up"))
            assertEquals(listOf("VOICE_AUDIO_QUEUE_OVERFLOW"), fixture.codes)
        } finally {
            resume.countDown()
            fixture.close()
        }
    }

    @Test fun automaticPairIsConfiguredBeforeCaptureWithoutInventingDetectedLanguageFromTheDefaultLocale() {
        val accepted = CountDownLatch(1)
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Partial("Bonjour à tous"))
            accepted.countDown()
        }.apply { finalOnFinish = "Bonjour à tous" }
        val fixture = Fixture(
            decoder,
            capture = FakeCapture().apply { chunks.add(FloatArray(1600) { .1f }) },
            automaticLanguageSupport = VoiceRecognitionModel.NEMOTRON_3_5::supportsAutomaticLanguages
        )
        try {
            fixture.audio.languageTag = "en-US"
            fixture.audio.automaticLanguages = listOf("en-US", "fr-FR")
            fixture.audio.listen(fixture.listener)
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf(listOf("en-US", "fr-FR")), decoder.automaticConfigurations.toList())
            assertEquals(listOf("en-US" to emptyList<String>()), decoder.recognitionConfigurations.toList())
            assertEquals(listOf("Bonjour à tous"), fixture.finals)
            assertTrue(fixture.detectedLanguages.isEmpty())
            assertTrue(fixture.codes.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun timedPartialSurvivesAnEmptyFinalWithoutResettingTheAudioClock() {
        val accepted = CountDownLatch(1)
        val timed = VoiceRecognitionTranscript.fromWords(
            "  recognized words  ",
            listOf(VoiceRecognitionWord("recognized", .25, .5), VoiceRecognitionWord("words", .6, .9)),
            0.0,
            71,
            4,
            false,
            16_000,
            16_000
        )
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Partial(timed.text, timed))
            accepted.countDown()
        }.apply { finalOnFinish = "" }
        val capture = FakeCapture().apply { chunks.add(FloatArray(16_000) { .1f }) }
        val fixture = Fixture(decoder, capture = capture)
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("recognized words"), fixture.finals)
            val final = fixture.timedFinals.single()
            assertEquals(timed.trimmed().timings, final.timings)
            assertEquals(4_000L, final.timings.first().startFrame)
            assertEquals(timed.streamId, final.streamId)
            assertTrue(final.revision > timed.revision)
            assertTrue(final.isFinal)
            assertTrue(fixture.codes.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun staleAndForeignTypedCallbacksCannotReplaceTheCaptureOwnedFinal() {
        val accepted = CountDownLatch(1)
        fun timed(text: String, revision: Long, stream: Long = 71, final: Boolean = false) = VoiceRecognitionTranscript.fromTokens(
            text, text.split(' '), listOf(.1, .3), 0.0, stream, revision, final, 16_000, 16_000
        )
        val current = timed("new words", 4)
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Partial(current.text, current))
            val older = timed("old words", 3)
            events(LocalSpeechEvent.Partial(older.text, older))
            val foreign = timed("other stream", 9, stream = 72)
            events(LocalSpeechEvent.Partial(foreign.text, foreign))
            val staleEnd = timed("old ending", 2, final = true)
            events(LocalSpeechEvent.Final(staleEnd.text, staleEnd))
            accepted.countDown()
        }.apply { finalOnFinish = "" }
        val fixture = Fixture(decoder, capture = FakeCapture().apply { chunks.add(FloatArray(16_000) { .1f }) })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf("new words"), fixture.finals)
            assertEquals(listOf(4L), fixture.timedPartials.map { it.revision })
            val terminal = fixture.timedFinals.single()
            assertEquals(71L, terminal.streamId)
            assertTrue(terminal.isFinal && terminal.revision > current.revision)
            assertTrue(fixture.codes.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun terminalFlagsOnPartialCallbacksCannotPoisonCaptureAdmission() {
        val accepted = CountDownLatch(1)
        val current = VoiceRecognitionTranscript.fromTokens("new words", listOf("new", "words"), listOf(.1, .3), 0.0, 71, 1, false, 16_000, 16_000)
        val decoder = FakeDecoder {
            events(LocalSpeechEvent.Partial(current.text, current.copy(revision = 9, isFinal = true)))
            events(LocalSpeechEvent.Partial(current.text, current))
            accepted.countDown()
        }.apply { finalOnFinish = "" }
        val fixture = Fixture(decoder, capture = FakeCapture().apply { chunks.add(FloatArray(16_000) { .1f }) })
        try {
            fixture.audio.listen(fixture.listener)
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            fixture.audio.finishListening()
            assertTrue(decoder.closed.await(3, TimeUnit.SECONDS))
            fixture.worker.shutdown()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.drain()
            assertEquals(listOf(1L), fixture.timedPartials.map { it.revision })
            assertEquals(listOf("new words"), fixture.finals)
            assertEquals(2L, fixture.timedFinals.single().revision)
            assertTrue(fixture.codes.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test fun prewarmCoalescesRequestsWithoutMicrophonePermissionAndRetainsOneVerifiedLease() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val decoder = FakeDecoder(reusable = true, beforeStart = {
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
        })
        val fixture = WarmFixture(listOf(decoder), permission = false)
        try {
            fixture.audio.prewarm()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            repeat(3) { fixture.audio.prewarm() }
            resume.countDown()
            fixture.quiesce()
            assertEquals(1, fixture.created.get())
            assertEquals(1, fixture.leases.get())
            assertEquals(0, fixture.captures.get())
            assertEquals(1, decoder.streamReleases.get())
            assertEquals(0, decoder.closeCount.get())
            fixture.audio.releaseWarmModel()
            fixture.quiesce()
            assertEquals(0, fixture.leases.get())
            assertEquals(1, decoder.closeCount.get())
        } finally {
            resume.countDown()
            fixture.close()
        }
    }

    @Test fun vocabularyChangeDuringPrewarmRetiresTheOldModelBeforePreparingItsReplacement() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val first = FakeDecoder(reusable = true, beforeStart = {
            entered.countDown()
            assertTrue(resume.await(3, TimeUnit.SECONDS))
        })
        val second = FakeDecoder(reusable = true)
        val fixture = WarmFixture(listOf(first, second))
        try {
            fixture.audio.prewarm()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            fixture.audio.configureVocabulary(listOf("OpenAI", "OpenAI", " GPT Mobile "))
            resume.countDown()
            fixture.quiesce()
            assertEquals(1, first.closeCount.get())
            assertEquals(0, fixture.leases.get())
            fixture.audio.prewarm()
            fixture.quiesce()
            assertEquals(2, fixture.created.get())
            assertEquals(listOf("en-US" to listOf("OpenAI", "GPT Mobile")), second.recognitionConfigurations.toList())
            assertEquals(1, fixture.leases.get())
            assertEquals(0, fixture.captures.get())
        } finally {
            resume.countDown()
            fixture.close()
        }
    }

    @Test fun languageVocabularyAndStyleChangesRetireIncompatibleWarmModels() {
        val decoders = List(4) { FakeDecoder(reusable = true) }
        val fixture = WarmFixture(decoders)
        try {
            fixture.audio.prewarm()
            fixture.quiesce()
            fixture.audio.configureVocabulary(listOf("Kotlin"))
            fixture.quiesce()
            fixture.audio.prewarm()
            fixture.quiesce()
            fixture.audio.languageTag = "en-GB"
            fixture.quiesce()
            fixture.audio.prewarm()
            fixture.quiesce()
            fixture.audio.listeningStyle = VoiceListeningStyle.QUICK
            fixture.quiesce()
            fixture.audio.prewarm()
            fixture.quiesce()
            assertEquals(4, fixture.created.get())
            assertEquals(listOf(1, 1, 1, 0), decoders.map { it.closeCount.get() })
            assertEquals(listOf("en-GB" to listOf("Kotlin")), decoders.last().recognitionConfigurations.toList())
            assertEquals(listOf(VoiceListeningStyle.QUICK), decoders.last().styles.toList())
            assertEquals(1, fixture.leases.get())
            assertEquals(0, fixture.captures.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun unconfirmedNativeRetirementHoldsTheLeaseAndCannotRetryDestructionOrCreateACapture() {
        for (reusable in listOf(false, true)) {
            val decoder = FakeDecoder(closeFailure = IllegalStateException("native retirement uncertain"), reusable = reusable)
            val fixture = WarmFixture(listOf(decoder))
            try {
                fixture.audio.prewarm()
                fixture.quiesce()
                fixture.audio.releaseWarmModel { fixture.retirementCallbacks.incrementAndGet() }
                fixture.quiesce()
                fixture.audio.prewarm()
                fixture.audio.listen(fixture.listener)
                fixture.audio.releaseWarmModel { fixture.retirementCallbacks.incrementAndGet() }
                fixture.quiesce()
                assertEquals(1, fixture.created.get())
                assertEquals(1, decoder.closeCount.get())
                assertEquals(1, fixture.leases.get())
                assertEquals(0, fixture.captures.get())
                assertEquals(0, fixture.retirementCallbacks.get())
            } finally {
                fixture.close()
            }
            assertEquals(1, decoder.closeCount.get())
            assertEquals(1, fixture.leases.get())
        }
    }

    @Test fun terminatedWorkerCannotConfirmAReleaseAfterNativeDestructionFailed() {
        val decoder = FakeDecoder(closeFailure = IllegalStateException("native retirement uncertain"), reusable = true)
        val fixture = WarmFixture(listOf(decoder))
        try {
            fixture.audio.prewarm()
            fixture.quiesce()
            fixture.audio.close()
            assertTrue(fixture.worker.awaitTermination(3, TimeUnit.SECONDS))
            fixture.audio.releaseWarmModel { fixture.retirementCallbacks.incrementAndGet() }
            fixture.drain()
            assertFalse(fixture.audio.awaitClosed(0))
            assertEquals(0, fixture.retirementCallbacks.get())
            assertEquals(1, decoder.closeCount.get())
            assertEquals(1, fixture.leases.get())
        } finally {
            fixture.close()
        }
    }

    @Test fun aNewOwnerSharingAnUnconfirmedRetirementCannotLoadOrCapture() {
        val retirement = VoiceRecognitionRetirement()
        val decoder = FakeDecoder(closeFailure = IllegalStateException("native retirement uncertain"), reusable = true)
        val previous = WarmFixture(listOf(decoder), retirement = retirement)
        val replacement = WarmFixture(listOf(FakeDecoder(reusable = true)), retirement = retirement)
        try {
            previous.audio.prewarm()
            previous.quiesce()
            previous.audio.close()
            assertTrue(previous.worker.awaitTermination(3, TimeUnit.SECONDS))
            assertTrue(retirement.blocked)
            replacement.audio.prewarm()
            replacement.audio.listen(replacement.listener)
            replacement.quiesce()
            assertEquals(0, replacement.created.get())
            assertEquals(0, replacement.leases.get())
            assertEquals(0, replacement.captures.get())
            assertEquals(1, previous.leases.get())
            assertEquals(1, decoder.closeCount.get())
        } finally {
            previous.close()
            replacement.close()
        }
    }

    @Test fun retirementFailureWhileQueuedAtTheNativeGateBlocksPrewarmAndCapture() {
        for (prewarm in listOf(true, false)) {
            val retirement = VoiceRecognitionRetirement()
            val fixture = WarmFixture(listOf(FakeDecoder(reusable = true)), retirement = retirement)
            try {
                VoiceNativeEngineGate.exclusive {
                    if (prewarm) fixture.audio.prewarm() else fixture.audio.listen(fixture.listener)
                    // The request passed its entry check while cleanup was still pending.
                    // A failure is observed before that request can enter the native gate.
                    retirement.block()
                }
                fixture.quiesce()
                assertEquals(0, fixture.created.get())
                assertEquals(0, fixture.leases.get())
                assertEquals(0, fixture.captures.get())
            } finally {
                fixture.close()
            }
        }
    }

    private class WarmFixture(decoders: List<FakeDecoder>, permission: Boolean = true, retirement: VoiceRecognitionRetirement = VoiceRecognitionRetirement()) {
        val worker = Executors.newSingleThreadExecutor()
        val callbacks = ConcurrentLinkedQueue<() -> Unit>()
        val created = AtomicInteger()
        val leases = AtomicInteger()
        val captures = AtomicInteger()
        val retirementCallbacks = AtomicInteger()
        val audio = MoonshineVoiceRecognizer(
            modelsReady = {
                leases.incrementAndGet()
                true
            },
            modelDirectory = { File("verified-model") },
            releaseModel = { leases.decrementAndGet() },
            hasPermission = { permission },
            post = { callbacks.add(it) },
            schedule = { _, _ -> {} },
            decoderFactory = { decoders[created.getAndIncrement()] },
            captureFactory = {
                captures.incrementAndGet()
                FakeCapture()
            },
            worker = worker,
            retirement = retirement
        ).apply { languageTag = "en-US" }
        val listener = object : VoiceAudio.Listener {
            override fun ready() = Unit
            override fun level(value: Float) = Unit
            override fun partial(text: String) = Unit
            override fun final(text: String) = Unit
            override fun error(message: String) = Unit
        }
        fun quiesce() {
            worker.submit {}.get(3, TimeUnit.SECONDS)
            drain()
        }
        fun drain() {
            while (true) (callbacks.poll() ?: break).invoke()
        }
        fun close() {
            audio.close()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    private class Fixture(
        decoder: FakeDecoder,
        modelsPresent: Boolean = true,
        permission: Boolean = true,
        val capture: FakeCapture = FakeCapture(),
        decoderFactoryFailure: Throwable? = null,
        captureFactory: (() -> LocalVoiceCapture)? = null,
        automaticLanguageSupport: (List<String>) -> Boolean = { false },
        leaseIdentity: String? = null,
        permissionCheck: () -> Boolean = { permission }
    ) {
        val callbacks = ConcurrentLinkedQueue<() -> Unit>()
        val worker = Executors.newSingleThreadExecutor()
        val releases = AtomicInteger()
        val readyEvents = AtomicInteger()
        val decoderFactoryCalls = AtomicInteger()
        val finals = mutableListOf<String>()
        val partials = mutableListOf<String>()
        val detectedLanguages = mutableListOf<String?>()
        val timedPartials = mutableListOf<VoiceRecognitionTranscript>()
        val timedFinals = mutableListOf<VoiceRecognitionTranscript>()
        val errors = mutableListOf<String>()
        val retryableErrors = mutableListOf<String>()
        val retryDelays = mutableListOf<Long>()
        val repairs = mutableListOf<VoiceRecoveryAction>()
        val codes = mutableListOf<String>()
        val causes = mutableListOf<Throwable?>()
        val deadlines = ConcurrentLinkedQueue<Pair<Long, () -> Unit>>()
        val timersReady = CountDownLatch(2)
        val audio = MoonshineVoiceRecognizer(
            modelsReady = { modelsPresent },
            modelDirectory = { File("test-model") },
            releaseModel = {
                releases.incrementAndGet()
            },
            hasPermission = permissionCheck,
            post = {
                callbacks.add(it)
            },
            schedule = { delay, action ->
                deadlines.add(delay to action)
                timersReady.countDown()
                val cancel: () -> Unit = {}
                cancel
            },
            decoderFactory = {
                decoderFactoryCalls.incrementAndGet()
                decoderFactoryFailure?.let { throw it }
                decoder
            },
            captureFactory = captureFactory ?: { capture },
            worker = worker,
            leaseId = { leaseIdentity ?: "test-capture:${java.util.UUID.randomUUID()}" },
            supportsAutomaticLanguages = automaticLanguageSupport
        ).apply { languageTag = "en-CA" }
        val listener = object : VoiceAudio.Listener {
            override fun ready() {
                readyEvents.incrementAndGet()
            }
            override fun level(value: Float) = Unit
            override fun detectedLanguage(language: String?) {
                detectedLanguages += language
            }
            override fun partial(text: String) {
                partials += text
            }
            override fun final(text: String) {
                finals += text
            }
            override fun partialTranscript(transcript: VoiceRecognitionTranscript) {
                timedPartials += transcript
                partial(transcript.text)
            }
            override fun finalTranscript(transcript: VoiceRecognitionTranscript) {
                timedFinals += transcript
                final(transcript.text)
            }
            override fun error(message: String) {
                errors += message
            }
            override fun repairRequired(message: String, retryMillis: Long, action: VoiceRecoveryAction) {
                repairs += action
            }
            override fun retryableFailure(message: String, retryMillis: Long) {
                retryableErrors += message
                retryDelays += retryMillis
            }
            override fun failure(message: String, code: String, retryMillis: Long, retryable: Boolean, recoveryAction: VoiceRecoveryAction?, cause: Throwable?) {
                codes += code
                causes += cause
                super.failure(message, code, retryMillis, retryable, recoveryAction, cause)
            }
        }

        fun drain() {
            while (true) (callbacks.poll() ?: break).invoke()
        }
        fun close() {
            audio.close()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    private class FakeDecoder(
        private val closeFailure: Throwable? = null,
        private val reusable: Boolean = false,
        private val beforeStart: () -> Unit = {},
        private val finishFailure: Throwable? = null,
        private val accept: FakeDecoder.() -> Unit = {}
    ) : LocalSpeechDecoder {
        override val supportsReuse: Boolean get() = reusable
        val closeCount = AtomicInteger()
        val finishCount = AtomicInteger()
        val streamReleases = AtomicInteger()
        val recognitionConfigurations = ConcurrentLinkedQueue<Pair<String, List<String>>>()
        val automaticConfigurations = ConcurrentLinkedQueue<List<String>>()
        val styles = ConcurrentLinkedQueue<VoiceListeningStyle>()
        val firstSamples = ConcurrentLinkedQueue<Float>()
        override fun configure(style: VoiceListeningStyle) {
            styles.add(style)
        }
        override fun configureRecognition(languageTag: String, vocabulary: List<String>) {
            recognitionConfigurations.add(languageTag to vocabulary.toList())
        }
        override fun configureAutomaticLanguages(languages: List<String>) {
            automaticConfigurations.add(languages.toList())
        }
        override fun releaseStream() {
            streamReleases.incrementAndGet()
        }
        var finalOnFinish: String? = null
        lateinit var events: (LocalSpeechEvent) -> Unit
        val threads = ConcurrentLinkedQueue<Thread>()
        val closed = CountDownLatch(1)
        override fun start(directory: File, events: (LocalSpeechEvent) -> Unit) {
            threads.add(Thread.currentThread())
            this.events = events
            beforeStart()
        }
        override fun accept(samples: FloatArray) {
            threads.add(Thread.currentThread())
            samples.firstOrNull()?.let(firstSamples::add)
            accept.invoke(this)
        }
        override fun finish() {
            finishCount.incrementAndGet()
            threads.add(Thread.currentThread())
            finishFailure?.let { throw it }
            finalOnFinish?.let { events(LocalSpeechEvent.Final(it)) }
        }
        override fun close() {
            threads.add(Thread.currentThread())
            closeCount.incrementAndGet()
            closed.countDown()
            closeFailure?.let { throw it }
        }
    }

    private class FakeCapture(private val startFailure: Throwable? = null, private val readFailure: Throwable? = null, private val closeFailure: Throwable? = null, private val drainFailure: Throwable? = null, private val beforeStart: () -> Unit = {}, private val beforeRead: () -> Unit = {}) : LocalVoiceCapture {
        val chunks = LinkedBlockingQueue<FloatArray>()
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val closeCount = AtomicInteger()

        @Volatile var closed = false
        override fun start() {
            started.countDown()
            beforeStart()
            startFailure?.let { throw it }
        }
        override fun read(): FloatArray = chunks.poll(20, TimeUnit.MILLISECONDS) ?: run {
            beforeRead()
            readFailure?.let { throw it }
            FloatArray(0)
        }
        override fun stop() = Unit
        override fun drainPending(): FloatArray {
            drainFailure?.let { throw it }
            return FloatArray(0)
        }
        override fun close() {
            closed = true
            closeCount.incrementAndGet()
            released.countDown()
            closeFailure?.let { throw it }
        }
    }
}
