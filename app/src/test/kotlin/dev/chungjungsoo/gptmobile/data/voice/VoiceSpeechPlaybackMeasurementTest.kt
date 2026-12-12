package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionDiagnostics
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSpeechPlaybackMeasurementTest {
    @Test fun pluginPrecisionDowngradesCannotClaimWordsAndTypedClockRecoveryIsNotAnUnexpectedRegression() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.POCKET_CPU, 0) { 0 }
        receipt.captionsPrepared(0, listOf(0..2, 4..6))
        val word = VoiceCaptionTiming(
            "playback", 100, 300, 200, 1_000, 1, true,
            bufferedEndFrame = 1_000, cueProvenance = VoiceWordCueProvenance.FORCED_ALIGNMENT, captionSyncPrecision = CaptionPrecision.WORD_ALIGNED
        )
        receipt.caption(word, 0, 4..6)
        receipt.caption(
            word.copy(
                presentedFrame = 110,
                observedAtNanos = 2,
                captionSyncClockEpoch = 1,
                captionSyncPrecision = CaptionPrecision.REACQUIRING
            ),
            0,
            IntRange.EMPTY
        )
        receipt.caption(word.copy(presentedFrame = 150, observedAtNanos = 3, captionSyncClockEpoch = 1), 0, 0..2)
        receipt.caption(
            word.copy(
                observedAtNanos = 4,
                captionSyncClockEpoch = 1,
                captionSyncPrecision = CaptionPrecision.PHRASE_ONLY,
                captionSyncPhraseRange = 0..12
            ),
            0,
            0..12
        )
        val result = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(2, result.captionWordsObserved)
        assertEquals(0, result.captionClockRegressions)
        assertEquals(0, result.captionTimingViolations)
    }

    @Test fun pluginCountersCannotArriveAfterTerminalOrClaimMorePresentedThanWrittenFrames() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.POCKET_CPU, 0) { 0 }
        val valid = VoiceCaptionSyncMetrics(
            1,
            CaptionPrecision.TEXT_ONLY,
            CaptionClockQuality.HEAD_APPROXIMATE,
            12_000,
            8_000,
            4_000,
            CaptionDiagnostics(acceptedWords = 2, preOnsetWords = 1)
        )
        receipt.captionSyncObserved(valid.copy(presentedFrames = 9_000))
        assertNull(receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0).captionSync)
        receipt.captionSyncObserved(valid)
        receipt.terminal(0, 0, 0, "playback_head", "speaker")
        receipt.captionSyncObserved(valid.copy(diagnostics = CaptionDiagnostics()))
        assertEquals(valid, receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0).captionSync)
    }

    @Test fun portuguesePcmDoesNotInheritAnUnexposedSdkDelegateReceipt() {
        val result = VoiceSpeechPlaybackResult(
            requestedBackend = VoiceSpeechBackend.PORTUGUESE_CPU,
            state = VoiceSpeechPlaybackState.COMPLETE,
            chunks = 1,
            totalAudioMs = 1000,
            streamedAudioValidated = true,
            requestedDelegate = "UNSUPPORTED",
            observedProviderStatus = "NOT_EXPOSED_BY_SDK",
            engineStreamCalls = 1
        )
        assertTrue(VoiceSpeechBackend.PORTUGUESE_CPU.isStreamingLocal)
        assertFalse(result.streamingStructureVerified)
        assertFalse(result.copy(requestedDelegate = "CPU").streamingStructureVerified)
        assertTrue(result.copy(requestedBackend = VoiceSpeechBackend.POCKET_CPU, requestedDelegate = "CPU").streamingStructureVerified)
    }

    @Test fun portugueseNativeProgressAdmitsInferenceCancellationWithoutAnSdkStreamCall() {
        val measurement = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.PORTUGUESE_CPU, 0) { 0 }
        val progress = VoiceSpeechProgress(VoiceSpeechStage.SYNTHESIS, 1, 1, 20, 30, false, true)
        assertTrue(measurement.reached(VoiceSpeechCancellationTarget.INFERENCE, progress))
        assertFalse(measurement.reached(VoiceSpeechCancellationTarget.SDK_STREAM_CALL, progress))
        assertFalse(measurement.reached(VoiceSpeechCancellationTarget.INFERENCE, progress.copy(active = false)))
    }

    @Test fun productionStagesRetainTheirDistinctClockAndSumEveryChunk() {
        var now = 1_000_000_000L
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, 0) { now }
        now += 2_000_000_000L
        receipt.pcmReady(1_800, 24_000, 24_000, evidence("cpu"))
        now += 5_000_000L
        receipt.pcmQueued()
        now += 150_000_000L
        receipt.firstPresented("audio_timestamp", "speaker")
        now += 700_000_000L
        receipt.pcmReady(600, 48_000, 24_000, evidence("cpu"))
        receipt.pcmQueued()
        receipt.firstPresented("audio_timestamp", "speaker")
        receipt.terminal(2, 1, 350, "audio_timestamp", "speaker")
        val result = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 1)
        assertEquals(2_000L, result.firstPcmMs)
        assertEquals(2_005L, result.firstQueuedPcmMs)
        assertEquals(2_155L, result.firstPresentedAudioMs)
        assertEquals(2_400L, result.totalSynthesisMs)
        assertEquals(3_000L, result.totalAudioMs)
        assertEquals(2, result.chunks)
        assertEquals(2, result.validatedChunks)
        assertEquals(2, result.underruns)
        assertEquals(1, result.bufferRestarts)
        assertEquals(350L, result.longestRefillMs)
        assertEquals("audio_timestamp", result.clockBasis)
        assertFalse(result.acceleratorExecutionObserved)
        assertNull(result.cancellationMs)
    }

    @Test fun terminalReceiptRejectsLateNativeAndCaptionUpdatesAndMeasuresAudioStop() {
        var now = 0L
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.QNN_HTP, null) { now }
        now = 10_000_000L
        receipt.pcmReady(10, 24_000, 24_000, evidence("qnn-htp", 39))
        receipt.caption(timing(10))
        now = 20_000_000L
        receipt.cancelRequested()
        now = 27_000_000L
        receipt.terminal(null, 0, 0, "playback_head", "bluetooth")
        val before = receipt.result(VoiceSpeechPlaybackState.CANCELLED, null)
        now = 100_000_000L
        receipt.cancelRequested()
        receipt.pcmReady(100, 48_000, 24_000, evidence("cpu"))
        receipt.caption(timing(0))
        receipt.firstPresented("audio_timestamp", "speaker")
        receipt.terminal(50, 5, 5_000, "unknown", "private-device-name")
        assertEquals(before, receipt.result(VoiceSpeechPlaybackState.CANCELLED, null))
        assertEquals(7L, before.cancellationMs)
        assertNull(before.firstPresentedAudioMs)
        assertNull(before.underruns)
        assertNull(before.thermalBefore)
        assertTrue(before.acceleratorExecutionObserved)
    }

    @Test fun cancellationAfterTerminalCannotInventACancellationMeasurement() {
        var now = 0L
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, 0) { now }
        now = 10_000_000L
        receipt.firstPresented("audio_timestamp", "speaker")
        now = 27_000_000L
        receipt.terminal(0, 0, 0, "audio_timestamp", "speaker")
        val before = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertNull(before.cancellationMs)

        now = 100_000_000L
        receipt.cancelRequested()
        now = 200_000_000L
        receipt.cancelRequested()

        val after = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertNull(after.cancellationMs)
        assertEquals(before, after)
    }

    @Test fun captionsMeasureRegressionsAndAcceptedBufferViolationsWithoutRetainingText() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, 0) { 0 }
        receipt.caption(timing(20))
        receipt.caption(timing(10))
        receipt.caption(timing(200, buffered = 100))
        val result = receipt.result(VoiceSpeechPlaybackState.FAILED, 0)
        assertEquals(3, result.captionObservations)
        assertEquals(1, result.captionClockRegressions)
        assertEquals(1, result.captionTimingViolations)
        assertNull(result.firstPcmMs)
    }

    @Test fun unobservedTerminalMetadataStaysUnknown() {
        for (route in listOf("unknown", "")) {
            val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, null) { 0 }
            receipt.cancelRequested()
            receipt.terminal(null, 0, 0, "unknown", route)
            val result = receipt.result(VoiceSpeechPlaybackState.CANCELLED, null)
            assertNull(result.firstPresentedAudioMs)
            assertNull(result.clockBasis)
            assertNull(result.route)
            assertEquals(0L, result.cancellationMs)
        }
    }

    @Test fun missingTerminalMetadataPreservesPreviouslyObservedClockAndRoute() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, 0) { 0 }
        receipt.firstPresented("audio_timestamp", "speaker")
        receipt.firstPresented("unknown", "unknown")
        receipt.terminal(null, 0, 0, "unknown", "unknown")
        val result = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals("audio_timestamp", result.clockBasis)
        assertEquals("speaker", result.route)
        assertEquals(0L, result.firstPresentedAudioMs)
    }

    @Test fun observedOtherRouteRemainsDistinctFromAnUnknownRoute() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, 0) { 0 }
        receipt.firstPresented("playback_head", "other")
        receipt.terminal(null, 0, 0, "playback_head", "other")
        val result = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals("playback_head", result.clockBasis)
        assertEquals("other", result.route)
    }

    @Test fun missingOrMismatchedProcessorEvidenceCannotBecomeAnAcceleratorObservation() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.QNN_GPU, 0) { 0 }
        receipt.pcmReady(1, 100, 24_000, null)
        receipt.pcmReady(1, 100, 24_000, evidence("qnn-htp", 39))
        assertFalse(receipt.result(VoiceSpeechPlaybackState.FAILED, 0).acceleratorExecutionObserved)
        receipt.terminal(null, 0, 0, "unrecognized-clock", "serial-device-name")
        val result = receipt.result(VoiceSpeechPlaybackState.FAILED, 0)
        assertNull(result.clockBasis)
        assertEquals("other", result.route)
    }

    @Test fun oneSuccessfulAcceleratorChunkCannotHideMissingOrCpuFallbackEvidence() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.QNN_HTP, 0) { 0 }
        receipt.pcmReady(1, 100, 24_000, evidence("qnn-htp", 39))
        receipt.pcmReady(1, 100, 24_000, null)
        receipt.pcmReady(1, 100, 24_000, evidence("cpu"))
        receipt.pcmReady(1, 100, 24_000, evidence("qnn-htp", 39))
        val result = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertTrue(result.acceleratorExecutionObserved)
        assertEquals(4, result.chunks)
        assertEquals(2, result.validatedChunks)
    }

    @Test fun captionCoverageCountsPreparedDistinctWordsAndAcceptsClearCues() {
        val receipt = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.CPU, 0) { 0 }
        receipt.captionsPrepared(0, listOf(0..4, 0..4, 6..9))
        receipt.caption(timing(10), 0, 0..4)
        receipt.caption(timing(20), 0, 0..4)
        receipt.caption(VoiceCaptionTiming("local", 100, 100, 100, 24_000, 0, true, bufferedEndFrame = 1_000), 0, IntRange.EMPTY)
        val partial = receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(2, partial.captionWordsExpected)
        assertEquals(1, partial.captionWordsObserved)
        assertEquals(0, partial.captionTimingViolations)
        receipt.caption(timing(110), 0, 6..9)
        assertEquals(2, receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0).captionWordsObserved)
        receipt.caption(timing(120), 0, 11..15)
        assertEquals(1, receipt.result(VoiceSpeechPlaybackState.COMPLETE, 0).captionTimingViolations)
    }

    private fun timing(frame: Long, buffered: Long = 1_000) = VoiceCaptionTiming("local", 0, 100, frame, 24_000, 0, true, bufferedEndFrame = buffered)

    private fun evidence(provider: String, kernels: Int = 0) = VoiceSpeechExecutionEvidence(
        VoiceSpeechBackend.CPU, provider, "a".repeat(64), "test-runtime", "b".repeat(64),
        VoiceSpeechStage.READY, acceleratorKernels = kernels, verifiedAudio = true, observedAtMillis = 0, profileAvailable = kernels > 0
    )
}
