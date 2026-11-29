package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStreamingComparisonTest {
    @Test fun portugueseNativeBackendCannotInheritAnSdkBenchmarkQualityClaim() {
        assertThrows(IllegalArgumentException::class.java) {
            VoiceIndependentSpeechQuality(
                VoiceSpeechBackend.PORTUGUESE_CPU,
                "a".repeat(64),
                "ort1.31-tiny-voca-pt-pt-cpu-v1",
                "ptpt-f3",
                1f,
                "speaker",
                setOf("b".repeat(64))
            )
        }
        assertTrue(VoiceSpeechBenchmarkEngine.entries.none { VoiceSpeechBackend.PORTUGUESE_CPU in it.supportedBackends })
    }

    private val cpu = VoiceSpeechBackend.LITERT_KOKORO_CPU
    private val gpu = VoiceSpeechBackend.LITERT_KOKORO_GPU
    private val routeIdentity = "speaker:" + "d".repeat(32)

    private fun report(): VoiceSpeechBenchmarkReport {
        val config = VoiceSpeechBenchmarkConfiguration(
            VoiceSpeechBenchmarkMode.FULL, listOf(cpu, gpu), KokoroVoice.HEART, 2, 1.5f,
            "a".repeat(64), "fixture-runtime", 153, 37, "b".repeat(64),
            playback = true,
            playbackScenarios = VoiceSpeechPlaybackScenario.entries - VoiceSpeechPlaybackScenario.SUSTAINED,
            engine = VoiceSpeechBenchmarkEngine.MEDIAPIPE_KOKORO,
            engineVoiceId = "af_heart"
        )
        val rows = config.backends.flatMap { backend ->
            VoiceSpeechPlaybackProtocol.plans(config).map { plan ->
                val cancelled = plan.cancellationTarget != null
                val words = plan.manifest.spans.size
                VoiceSpeechPlaybackResult(
                    requestedBackend = backend,
                    state = if (cancelled) VoiceSpeechPlaybackState.CANCELLED else VoiceSpeechPlaybackState.COMPLETE,
                    firstPresentedAudioMs = if (cancelled) {
                        null
                    } else if (backend == gpu) {
                        90
                    } else {
                        140
                    },
                    totalSynthesisMs = if (cancelled) 0 else 50,
                    totalAudioMs = if (cancelled) 0 else 1_000,
                    chunks = if (cancelled) 0 else 1,
                    cancellationMs = 80L.takeIf { cancelled },
                    route = "speaker",
                    thermalBefore = 0,
                    thermalAfter = 0,
                    captionWordsExpected = words,
                    captionWordsObserved = words,
                    protocolVersion = VoiceSpeechPlaybackProtocol.VERSION,
                    scenario = plan.scenario,
                    repeat = plan.repeat,
                    warmup = plan.warmup,
                    expectedResident = plan.expectedResident,
                    engineReused = plan.expectedResident,
                    fixtureHash = plan.manifest.hash,
                    manifestWordsExpected = words,
                    manifestWordsPrepared = words,
                    manifestWordsObserved = words,
                    renderedManifestWords = words,
                    unexpectedCaptionWords = 0,
                    activePlaybackUnderruns = 0,
                    chunkRecords = if (cancelled) emptyList() else listOf(VoiceSpeechPlaybackChunk(0, 50, 50, 1_000, null, null, null, false, null, null, null)),
                    calibrations = listOf(VoiceSpeechCalibrationObservation("speaker", 0, 0)),
                    cancellationTarget = plan.cancellationTarget,
                    cancellationTargetReached = true.takeIf { cancelled },
                    cleanupState = "RETIRED",
                    arrivalIntervalMs = plan.arrivalIntervalMs,
                    streamedAudioValidated = true,
                    requestedDelegate = requestedSpeechDelegate(backend),
                    observedProviderStatus = "NOT_EXPOSED_BY_SDK",
                    engineStreamCalls = if (cancelled) 0 else 1,
                    prewarmMode = plan.prewarmMode,
                    recoveryAfter = plan.recoveryAfter,
                    captionNativeTimingWords = 0,
                    captionEstimatedTimingWords = words,
                    captionTimingRevisions = 0,
                    outputRouteIdentity = routeIdentity,
                    outputRouteIdentityChanges = 0
                )
            }
        }
        return VoiceSpeechBenchmarkReport(
            1,
            config,
            VoiceSpeechBenchmarkRunState.COMPLETE,
            finishedAtMillis = 2,
            playbackResults = rows,
            engineResults = config.backends.map { VoiceSpeechEngineBenchmarkResult(it, VoiceSpeechBenchmarkBackendState.COMPLETE) }
        )
    }

    @Test fun matchedMeasuredLatencyCandidateDoesNotClaimAcousticQualityOrAutomaticQualification() {
        val report = report()
        val rows = report.streamingComparisons()
        assertTrue(rows.all { it.eligibleForLatencyComparison })
        assertEquals(gpu, report.measuredStreamingCandidate())
        assertNull(report.recommendation())
        assertTrue(rows.all { it.independentQualityStatus == "NOT_MEASURED" && !it.qualifiedForAutomaticSelection })
        assertTrue(rows.all { it.cueProvenance == "ESTIMATED" && it.captionCoverage == 1.0 })
        assertTrue(rows.all { it.p95FirstPresentedMs == null })
    }

    @Test fun missingMeasurementsDifferentRoutesAndStallsCannotWinLatencySelection() {
        val original = report()
        fun changed(update: (VoiceSpeechPlaybackResult) -> VoiceSpeechPlaybackResult) = original.copy(playbackResults = original.playbackResults.map { if (it.requestedBackend == gpu) update(it) else it })
        assertNull(changed { it.copy(activePlaybackUnderruns = 1) }.measuredStreamingCandidate())
        assertNull(changed { it.copy(activePlaybackUnderruns = null) }.measuredStreamingCandidate())
        assertNull(changed { it.copy(route = "bluetooth") }.measuredStreamingCandidate())
        assertNull(changed { it.copy(outputRouteIdentity = "speaker:" + "e".repeat(32)) }.measuredStreamingCandidate())
        assertNull(changed { it.copy(outputRouteIdentity = null, outputRouteIdentityChanges = null) }.measuredStreamingCandidate())
        assertNull(changed { it.copy(outputRouteIdentityChanges = 1) }.measuredStreamingCandidate())
        assertNull(changed { it.copy(captionEstimatedTimingWords = null) }.measuredStreamingCandidate())
        assertNull(changed { it.copy(engineReused = false) }.measuredStreamingCandidate())
        val incomplete = original.copy(playbackResults = original.playbackResults.dropLast(1))
        assertNull(incomplete.measuredStreamingCandidate())
        assertNull(original.copy(state = VoiceSpeechBenchmarkRunState.INTERRUPTED).measuredStreamingCandidate())
        assertNull(original.copy(configuration = original.configuration.copy(pcmProcessingId = null)).measuredStreamingCandidate())
        assertNull(original.copy(configuration = original.configuration.copy(pcmProcessingId = "old-sdk-resampling")).measuredStreamingCandidate())
    }

    @Test fun independentQualityIsBoundToVoiceModelRateAndActualFixturesAndRoundTrips() {
        val original = report()
        val c = original.configuration
        val q = VoiceIndependentSpeechQuality(
            gpu, c.modelSha256, c.runtimeId, requireNotNull(c.engineVoiceId), c.speechRate, "speaker",
            original.playbackResults.filter { it.requestedBackend == gpu && it.cancellationTarget == null && !it.warmup }.mapNotNull { it.fixtureHash }.toSet(),
            pitchDeviationPercent = 1.0, pitchPairs = 20, wordTimingP95Ms = 80.0, alignedWords = 100, pronunciationPassRate = 1.0, ratedWords = 20, outputRouteIdentity = routeIdentity
        )
        val qualified = original.copy(independentSpeechQuality = listOf(q))
        assertTrue(qualified.streamingComparisons().single { it.backend == gpu }.qualifiedForAutomaticSelection)
        assertEquals(qualified, speechBenchmarkReportFromJson(speechBenchmarkJson(qualified, local = true)))
        val foreignVoice = original.copy(independentSpeechQuality = listOf(q.copy(voiceId = "af_bella")))
        assertFalse(foreignVoice.streamingComparisons().single { it.backend == gpu }.qualifiedForAutomaticSelection)
        assertNull(speechBenchmarkReportFromJson(speechBenchmarkJson(foreignVoice, local = true)))
        val otherDevice = original.copy(independentSpeechQuality = listOf(q.copy(outputRouteIdentity = "speaker:" + "e".repeat(32))))
        assertFalse(otherDevice.streamingComparisons().single { it.backend == gpu }.qualifiedForAutomaticSelection)
        val badPitch = original.copy(independentSpeechQuality = listOf(q.copy(pitchDeviationPercent = 20.0)))
        assertNull(badPitch.measuredStreamingCandidate())
        assertEquals("QUALITY_TARGET_NOT_MET", badPitch.streamingComparisons().single { it.backend == gpu }.independentQualityStatus)
    }

    @Test fun outputRouteIdentityRetainsOnlyOpaqueDeviceIdentityAndMarksChanges() {
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
        assertNull(measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0).outputRouteIdentity)
        measurement.outputRouteIdentity(routeIdentity)
        measurement.outputRouteIdentity(routeIdentity)
        assertEquals(0, measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0).outputRouteIdentityChanges)
        val changed = "bluetooth:" + "a".repeat(32)
        measurement.outputRouteIdentity(changed)
        measurement.terminal(0, 0, 0, "audio_timestamp", "bluetooth")
        measurement.outputRouteIdentity(routeIdentity)
        val result = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(changed, result.outputRouteIdentity)
        assertEquals(1, result.outputRouteIdentityChanges)
        val lost = VoiceSpeechPlaybackMeasurement(gpu, 0)
        lost.outputRouteIdentity(routeIdentity)
        lost.outputRouteIdentity(null)
        assertNull(lost.result(VoiceSpeechPlaybackState.COMPLETE, 0).outputRouteIdentity)
        assertEquals(1, lost.result(VoiceSpeechPlaybackState.COMPLETE, 0).outputRouteIdentityChanges)
        lost.outputRouteIdentity("speaker:Private headphones")
        assertNull(lost.result(VoiceSpeechPlaybackState.COMPLETE, 0).outputRouteIdentity)
        assertEquals(1, lost.result(VoiceSpeechPlaybackState.COMPLETE, 0).outputRouteIdentityChanges)
        val original = report()
        for (changes in listOf(0, 1)) {
            val unknown = original.copy(playbackResults = original.playbackResults.map { it.copy(outputRouteIdentity = null, outputRouteIdentityChanges = changes) })
            assertEquals(unknown, speechBenchmarkReportFromJson(speechBenchmarkJson(unknown, local = true)))
            assertNull(unknown.measuredStreamingCandidate())
        }
    }

    @Test fun enginePcmScopeReflectsTheRecordedProcessorAndPreservesLegacyFieldCompatibility() {
        val original = report()
        for ((processor, scope) in listOf(
            VoiceTempoProcessor.IMPLEMENTATION_ID to "ENGINE_CALLBACKS_AFTER_APP_TEMPO_BEFORE_PAUSE_TRIMMING",
            null to "LEGACY_ENGINE_CALLBACK_PROCESSING_UNRECORDED",
            "other-processor" to "ENGINE_CALLBACK_PROCESSING_UNRECOGNIZED"
        )) {
            val value = original.copy(
                configuration = original.configuration.copy(pcmProcessingId = processor),
                playbackResults = original.playbackResults.map {
                    if (it.cancellationTarget != null) it else it.copy(firstSdkPcmAfterStreamStartMs = 20, sdkPcm = VoicePcmSignal(24_000, .1, .2, 0, 24_000))
                }
            )
            val document = speechBenchmarkJson(value, local = true)
            val row = document.getValue("playbackResults").jsonArray.first().jsonObject
            assertEquals(JsonPrimitive(scope), row["enginePcmObservationScope"])
            assertEquals(row["firstSdkPcmAfterStreamStartMs"], row["firstEnginePcmAfterStreamStartMs"])
            assertEquals(row["sdkPcmSignal"], row["enginePcmSignal"])
            assertEquals(JsonPrimitive(scope), row.getValue("enginePcmSignal").jsonObject["scope"])
            assertEquals(value, speechBenchmarkReportFromJson(document))
        }
    }

    @Test fun provenanceCountsDeduplicateWordsAndCountOnlyNewerCorrections() {
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
        measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.ESTIMATED)
        measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.ESTIMATED)
        measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.ESTIMATED, 2)
        measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.ESTIMATED, 1)
        measurement.captionTimingObserved(0, 5..9, VoiceWordCueProvenance.NATIVE_DURATION)
        val row = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(1, row.captionEstimatedTimingWords)
        assertEquals(1, row.captionNativeTimingWords)
        assertEquals(1, row.captionTimingRevisions)
        val fresh = VoiceSpeechPlaybackMeasurement(cpu, 0).result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertNull(fresh.captionEstimatedTimingWords)
        assertNull(fresh.captionAsrAlignmentTimingWords)
        assertNull(fresh.captionForcedAlignmentTimingWords)
    }

    @Test fun asrAlignmentCountsStayDistinctAndDoNotQualifyIndependentAcousticAccuracy() {
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
        repeat(3) { measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.ASR_ALIGNMENT) }
        val measured = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(1, measured.captionAsrAlignmentTimingWords)
        assertEquals(0, measured.captionNativeTimingWords)
        assertEquals(0, measured.captionEstimatedTimingWords)
        assertEquals(0, measured.captionTimingRevisions)

        val original = report()
        val aligned = original.copy(
            playbackResults = original.playbackResults.map {
                it.copy(captionEstimatedTimingWords = 0, captionAsrAlignmentTimingWords = it.captionEstimatedTimingWords)
            }
        )
        val comparisons = aligned.streamingComparisons()
        assertTrue(comparisons.all { it.cueProvenance == "ASR_ALIGNMENT" && checkNotNull(it.asrAlignmentTimingWords) > 0 })
        assertTrue(comparisons.all { it.eligibleForLatencyComparison && !it.qualifiedForAutomaticSelection && it.independentQualityStatus == "NOT_MEASURED" })
        val document = speechBenchmarkJson(aligned, local = true)
        assertEquals(aligned, speechBenchmarkReportFromJson(document))
        val exported = document.getValue("streamingComparisons").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("ASR_ALIGNMENT"), exported["cueProvenance"])
        assertEquals(JsonPrimitive("TEXT_BOUNDARIES_OBSERVED_NOT_ACOUSTIC_WORD_ACCURACY"), exported["captionCoverageScope"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), exported["independentQualityStatus"])
        assertEquals(JsonPrimitive(false), exported["qualifiedForAutomaticSelection"])
    }

    @Test fun newAsrCountsPreserveLegacyReportsButRejectMissingOrImpossibleCounts() {
        val original = report()
        fun edited(report: VoiceSpeechBenchmarkReport, edit: (Map<String, kotlinx.serialization.json.JsonElement>) -> Map<String, kotlinx.serialization.json.JsonElement>): JsonObject {
            val document = speechBenchmarkJson(report, local = true)
            return JsonObject(document + ("playbackResults" to JsonArray(document.getValue("playbackResults").jsonArray.map { JsonObject(edit(it.jsonObject)) })))
        }
        val legacy = edited(original) { it - setOf("captionAsrAlignmentTimingWords", "captionAlignmentStatuses") }
        assertEquals(original, speechBenchmarkReportFromJson(legacy))
        assertTrue(original.streamingComparisons().all { it.asrAlignmentTimingWords == null && it.cueProvenance == "ESTIMATED" })
        for (invalid in listOf(-1, VoiceSpeechCaptionManifest.MAX_WORDS + 1)) {
            assertNull(speechBenchmarkReportFromJson(edited(original) { it + ("captionAsrAlignmentTimingWords" to JsonPrimitive(invalid)) }))
        }
        val aligned = original.copy(
            playbackResults = original.playbackResults.map {
                it.copy(captionEstimatedTimingWords = 0, captionAsrAlignmentTimingWords = it.captionEstimatedTimingWords)
            }
        )
        assertNull(speechBenchmarkReportFromJson(edited(aligned) { it - "captionAsrAlignmentTimingWords" }))
        assertNull(speechBenchmarkReportFromJson(edited(aligned) { it - "captionNativeTimingWords" }))
        val absent = original.copy(playbackResults = original.playbackResults.map { it.copy(captionNativeTimingWords = 0, captionEstimatedTimingWords = 0) })
        assertTrue(absent.streamingComparisons().all { !it.eligibleForLatencyComparison })
    }

    @Test fun mixedAsrAndSdkSourcesRemainVisibleRatherThanCollapsingIntoNativeTiming() {
        val row = report().streamingComparisons().first()
        assertEquals("MIXED_ESTIMATED_AND_ASR_ALIGNMENT", row.copy(asrAlignmentTimingWords = 1).cueProvenance)
        assertEquals("MIXED_NATIVE_DURATION_AND_ASR_ALIGNMENT", row.copy(nativeTimingWords = 1, estimatedTimingWords = 0, asrAlignmentTimingWords = 1).cueProvenance)
        assertEquals("MIXED_NATIVE_DURATION_ESTIMATED_AND_ASR_ALIGNMENT", row.copy(nativeTimingWords = 1, asrAlignmentTimingWords = 1).cueProvenance)
    }

    @Test fun forcedAlignmentCountsDeduplicateRevisionsWithoutClaimingIndependentAcousticAccuracy() {
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
        for (revision in listOf(0, 0, 2, 1, 2)) measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.FORCED_ALIGNMENT, revision)
        measurement.captionTimingObserved(0, 5..8, VoiceWordCueProvenance.ASR_ALIGNMENT)
        val observed = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(1, observed.captionForcedAlignmentTimingWords)
        assertEquals(1, observed.captionAsrAlignmentTimingWords)
        assertEquals(0, observed.captionNativeTimingWords)
        assertEquals(0, observed.captionEstimatedTimingWords)
        assertEquals(0, observed.captionSynthesisSegmentCues)
        assertEquals(1, observed.captionTimingRevisions)

        val original = report()
        val aligned = original.copy(playbackResults = original.playbackResults.map { it.copy(captionEstimatedTimingWords = 0, captionForcedAlignmentTimingWords = it.captionEstimatedTimingWords, captionAlignmentStatuses = setOf("ALIGNED")) })
        assertTrue(aligned.streamingComparisons().all { it.cueProvenance == "FORCED_ALIGNMENT" && checkNotNull(it.forcedAlignmentTimingWords) > 0 && it.asrAlignmentTimingWords == null })
        assertTrue(aligned.streamingComparisons().all { it.eligibleForLatencyComparison && !it.qualifiedForAutomaticSelection && it.independentQualityStatus == "NOT_MEASURED" })
        val document = speechBenchmarkJson(aligned, local = true)
        assertEquals(aligned, speechBenchmarkReportFromJson(document))
        val playback = document.getValue("playbackResults").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("KNOWN_TEXT_ACOUSTIC_MODEL_ALIGNMENT_NOT_INDEPENDENT_ACOUSTIC_VALIDATION"), playback["forcedAlignmentScope"])
        val comparison = document.getValue("streamingComparisons").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("FORCED_ALIGNMENT"), comparison["cueProvenance"])
        assertEquals(JsonPrimitive("TEXT_BOUNDARIES_OBSERVED_NOT_ACOUSTIC_WORD_ACCURACY"), comparison["captionCoverageScope"])
        assertEquals(JsonPrimitive(false), comparison["qualifiedForAutomaticSelection"])
        assertEquals(playback["forcedAlignmentScope"], comparison["forcedAlignmentScope"])
    }

    @Test fun forcedAlignmentCountsPreserveLegacyAbsenceAndRejectIncompleteOrImpossibleReceipts() {
        val original = report()
        fun edited(report: VoiceSpeechBenchmarkReport, edit: (Map<String, kotlinx.serialization.json.JsonElement>) -> Map<String, kotlinx.serialization.json.JsonElement>): JsonObject {
            val document = speechBenchmarkJson(report, local = true)
            return JsonObject(document + ("playbackResults" to JsonArray(document.getValue("playbackResults").jsonArray.map { JsonObject(edit(it.jsonObject)) })))
        }
        assertEquals(original, speechBenchmarkReportFromJson(edited(original) { it - "captionForcedAlignmentTimingWords" }))
        assertTrue(original.streamingComparisons().all { it.forcedAlignmentTimingWords == null && it.cueProvenance == "ESTIMATED" })
        for (invalid in listOf(-1, VoiceSpeechCaptionManifest.MAX_WORDS, VoiceSpeechCaptionManifest.MAX_WORDS + 1)) {
            assertNull(speechBenchmarkReportFromJson(edited(original) { it + ("captionForcedAlignmentTimingWords" to JsonPrimitive(invalid)) }))
        }
        val forced = original.copy(playbackResults = original.playbackResults.map { it.copy(captionEstimatedTimingWords = 0, captionForcedAlignmentTimingWords = it.captionEstimatedTimingWords) })
        for (missing in listOf("captionForcedAlignmentTimingWords", "captionNativeTimingWords", "captionEstimatedTimingWords", "captionTimingRevisions")) {
            assertNull(speechBenchmarkReportFromJson(edited(forced) { it - missing }))
        }
    }

    @Test fun forcedAlignmentMixedWithOtherSourcesOrPhraseFallbackRemainsExplicit() {
        val row = report().streamingComparisons().first().copy(nativeTimingWords = 0, estimatedTimingWords = 0, forcedAlignmentTimingWords = 1)
        assertEquals("MIXED_ASR_ALIGNMENT_AND_FORCED_ALIGNMENT", row.copy(asrAlignmentTimingWords = 1).cueProvenance)
        assertEquals("MIXED_ESTIMATED_AND_FORCED_ALIGNMENT", row.copy(estimatedTimingWords = 1).cueProvenance)
        assertEquals("MIXED_NATIVE_DURATION_AND_FORCED_ALIGNMENT", row.copy(nativeTimingWords = 1).cueProvenance)
        assertEquals("MIXED_FORCED_ALIGNMENT_AND_SYNTHESIS_SEGMENT", row.copy(synthesisSegmentCues = 1).cueProvenance)
        assertEquals("MIXED_NATIVE_DURATION_ESTIMATED_ASR_ALIGNMENT_FORCED_ALIGNMENT_AND_SYNTHESIS_SEGMENT", row.copy(nativeTimingWords = 1, estimatedTimingWords = 1, asrAlignmentTimingWords = 1, synthesisSegmentCues = 1).cueProvenance)
        val original = report()
        val mixed = original.copy(playbackResults = original.playbackResults.map { it.copy(captionEstimatedTimingWords = 0, captionForcedAlignmentTimingWords = it.captionEstimatedTimingWords, captionSynthesisSegmentCues = 1) })
        assertTrue(mixed.playbackResults.none { it.captionManifestValid })
        assertTrue(mixed.streamingComparisons().all { !it.eligibleForLatencyComparison && !it.qualifiedForAutomaticSelection && "SYNTHESIS_SEGMENT_CUES_ARE_NOT_WORD_TIMING" in it.exclusions })
        assertEquals(mixed, speechBenchmarkReportFromJson(speechBenchmarkJson(mixed, local = true)))
    }

    @Test fun typedAlignmentSnapshotsWorkWithoutNativeEvidenceAndNeverCreateWordCoverage() {
        val measurement = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.POCKET_MULTILINGUAL_CPU, 0)
        val first = alignmentEvidence()
        repeat(4) { measurement.captionAlignmentObserved(first) }
        measurement.captionAlignmentObserved(first.copy(status = "ACOUSTIC_REJECTION", fallbackSegments = 1, elapsedMs = 30))
        val last = first.copy(alignedWords = 5, fallbackSegments = 1, elapsedMs = 50)
        measurement.captionAlignmentObserved(last)
        val other = alignmentEvidence(2).copy(languageTag = "pt-BR", status = "MEMORY_NOT_ADMITTED", alignedWords = 0, fallbackSegments = 1)
        measurement.captionAlignmentObserved(other)
        val result = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(listOf(last, other), result.captionAlignmentEvidence)
        assertEquals(setOf("ALIGNED", "ACOUSTIC_REJECTION", "MEMORY_NOT_ADMITTED"), result.captionAlignmentStatuses)
        assertFalse(result.captionAlignmentEvidenceTruncated)
        assertEquals(0, result.chunks)
        assertNull(result.effectiveProvider)
        assertFalse(result.acceleratorExecutionObserved)
        assertNull(result.captionForcedAlignmentTimingWords)
        assertNull(result.captionAsrAlignmentTimingWords)
        assertEquals(0, result.captionWordsExpected)
        assertFalse(result.captionManifestValid)
    }

    @Test fun alignmentSnapshotsRejectChangedOwnershipInvalidFieldsAndRegressingOrLateCounters() {
        val measurement = VoiceSpeechPlaybackMeasurement(cpu, 0)
        val first = alignmentEvidence().copy(fallbackSegments = 1)
        measurement.captionAlignmentObserved(first)
        for (invalid in listOf(
            first.copy(implementationId = "other-model"), first.copy(modelSha256 = "b".repeat(64)), first.copy(languageTag = "pt-BR"),
            first.copy(alignedWords = first.alignedWords - 1), first.copy(fallbackSegments = 0), first.copy(elapsedMs = first.elapsedMs - 1),
            first.copy(attemptId = 0), first.copy(attemptId = -1), first.copy(implementationId = "private transcript"),
            first.copy(modelSha256 = "wrong"), first.copy(languageTag = "private transcript"), first.copy(status = "unknown"),
            first.copy(alignedWords = -1), first.copy(fallbackSegments = VoiceSpeechCaptionManifest.MAX_WORDS + 1), first.copy(elapsedMs = 3_600_001)
        )) {
            measurement.captionAlignmentObserved(invalid)
        }
        assertEquals(listOf(first), measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0).captionAlignmentEvidence)
        measurement.terminal(0, 0, 0, "audio_timestamp", "speaker")
        measurement.captionAlignmentObserved(first.copy(alignedWords = 3, elapsedMs = 40))
        measurement.captionAlignmentObserved(first.copy(attemptId = 2, status = "PACK_UNAVAILABLE"))
        val result = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(listOf(first), result.captionAlignmentEvidence)
        assertEquals(setOf("ALIGNED"), result.captionAlignmentStatuses)
    }

    @Test fun alignmentAttemptsStayBoundedAndReportTruncationWithoutDuplicatingCumulativeCounters() {
        val measurement = VoiceSpeechPlaybackMeasurement(cpu, 0)
        for (attempt in 1..MAX_CAPTION_ALIGNMENT_ATTEMPTS) measurement.captionAlignmentObserved(alignmentEvidence(attempt.toLong()))
        measurement.captionAlignmentObserved(alignmentEvidence(MAX_CAPTION_ALIGNMENT_ATTEMPTS + 1L).copy(status = "MEMORY_NOT_ADMITTED", alignedWords = 0, fallbackSegments = 1))
        val updated = alignmentEvidence().copy(alignedWords = 3, elapsedMs = 30)
        measurement.captionAlignmentObserved(updated)
        val result = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(MAX_CAPTION_ALIGNMENT_ATTEMPTS, result.captionAlignmentEvidence.size)
        assertTrue(result.captionAlignmentEvidenceTruncated)
        assertEquals(updated, result.captionAlignmentEvidence.first())
        assertTrue("MEMORY_NOT_ADMITTED" in result.captionAlignmentStatuses)
        assertNull(result.captionForcedAlignmentTimingWords)
        val original = report()
        val tracked = original.copy(playbackResults = original.playbackResults.map { it.copy(captionAlignmentEvidence = result.captionAlignmentEvidence, captionAlignmentEvidenceTruncated = true, captionAlignmentStatuses = result.captionAlignmentStatuses) })
        assertEquals(tracked, speechBenchmarkReportFromJson(speechBenchmarkJson(tracked, local = true)))
    }

    @Test fun typedAlignmentEvidenceRoundTripsWithLegacyAbsenceAndRejectsInvalidOrAmbiguousRecords() {
        val original = report()
        val evidence = alignmentEvidence()
        val tracked = original.copy(playbackResults = original.playbackResults.map { it.copy(captionAlignmentEvidence = listOf(evidence), captionAlignmentStatuses = setOf("ALIGNED")) })
        val document = speechBenchmarkJson(tracked, local = true)
        assertEquals(tracked, speechBenchmarkReportFromJson(document))
        val exported = document.getValue("playbackResults").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("LATEST_CUMULATIVE_SNAPSHOT_PER_ATTEMPT_CONFIGURED_MODEL_IDENTITY_IS_NOT_ALIGNMENT_SUCCESS_OR_KERNEL_ATTRIBUTION"), exported["captionAlignmentEvidenceScope"])
        val record = exported.getValue("captionAlignmentEvidence").jsonArray.single().jsonObject
        fun edited(records: List<JsonObject>, changes: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()) = JsonObject(
            document + ("playbackResults" to JsonArray(document.getValue("playbackResults").jsonArray.map { JsonObject(it.jsonObject + ("captionAlignmentEvidence" to JsonArray(records)) + changes) }))
        )
        for ((key, value) in listOf(
            "attemptId" to JsonPrimitive(0), "implementationId" to JsonPrimitive("private transcript"), "modelSha256" to JsonPrimitive("bad"),
            "languageTag" to JsonPrimitive("private transcript"), "status" to JsonPrimitive("UNKNOWN"), "alignedWords" to JsonPrimitive(-1),
            "alignedWords" to JsonPrimitive(VoiceSpeechCaptionManifest.MAX_WORDS + 1), "fallbackSegments" to JsonPrimitive(-1), "elapsedMs" to JsonPrimitive(3_600_001)
        )) {
            assertNull(speechBenchmarkReportFromJson(edited(listOf(JsonObject(record + (key to value))))))
        }
        assertNull(speechBenchmarkReportFromJson(edited(listOf(record, record))))
        assertNull(speechBenchmarkReportFromJson(edited(List(MAX_CAPTION_ALIGNMENT_ATTEMPTS + 1) { JsonObject(record + ("attemptId" to JsonPrimitive(it + 1))) })))
        assertNull(speechBenchmarkReportFromJson(edited(listOf(record), mapOf("captionAlignmentEvidenceTruncated" to JsonPrimitive(true)))))
        assertNull(speechBenchmarkReportFromJson(edited(listOf(record), mapOf("captionAlignmentStatuses" to JsonArray(emptyList())))))
        val legacyDocument = speechBenchmarkJson(original, local = true)
        val legacy = JsonObject(legacyDocument + ("playbackResults" to JsonArray(legacyDocument.getValue("playbackResults").jsonArray.map { JsonObject(it.jsonObject - setOf("captionAlignmentEvidence", "captionAlignmentEvidenceTruncated")) })))
        assertEquals(original, speechBenchmarkReportFromJson(legacy))
    }

    private fun alignmentEvidence(attempt: Long = 1) = VoiceCaptionAlignmentEvidence(attempt, "omnilingual-ctc-v2-known-text-v1", "a".repeat(64), "fr-FR", "ALIGNED", 2, 0, 20)

    @Test fun synthesisSegmentExtensionsCountOnceAndNeverBecomeManifestWords() {
        val plan = VoiceSpeechPlaybackPlan(VoiceSpeechPlaybackScenario.COLD_START, 0, listOf("hello"))
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0, plan)
        measurement.captionsPrepared(0, listOf(0..4))
        for (revision in listOf(0, 0, 2, 1, 2)) {
            measurement.captionTimingObserved(0, 0..4, VoiceWordCueProvenance.SYNTHESIS_SEGMENT, revision)
        }
        measurement.captionClockCrossed(0, 0..4)
        measurement.caption(VoiceCaptionTiming("segment", 0, 2_400, 1_200, 24_000, 1, true, cueProvenance = VoiceWordCueProvenance.SYNTHESIS_SEGMENT), 0, 0..4)
        val row = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(1, row.captionSynthesisSegmentCues)
        assertEquals(1, row.captionTimingRevisions)
        assertEquals(0, row.captionNativeTimingWords)
        assertEquals(0, row.captionEstimatedTimingWords)
        assertEquals(0, row.captionAsrAlignmentTimingWords)
        assertEquals(0, row.captionForcedAlignmentTimingWords)
        assertEquals(0, row.captionWordsExpected)
        assertEquals(0, row.captionWordsObserved)
        assertEquals(1, row.manifestWordsExpected)
        assertEquals(0, row.manifestWordsPrepared)
        assertEquals(0, row.manifestWordsObserved)
        assertEquals(0, row.renderedManifestWords)
        assertEquals(0, row.unexpectedCaptionWords)
        assertEquals(0, row.captionTimingViolations)
        assertFalse(row.captionManifestValid)
    }

    @Test fun renderedSynthesisSegmentCannotMasqueradeAsAWordWithoutProducerTimingTelemetry() {
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
        measurement.captionsPrepared(0, listOf(0..4))
        measurement.captionTimingObserved(0, 0..4, VoiceWordCueProvenance.ASR_ALIGNMENT)
        measurement.caption(VoiceCaptionTiming("segment", 0, 2_400, 1_200, 24_000, 1, true, cueProvenance = VoiceWordCueProvenance.SYNTHESIS_SEGMENT), 0, 0..4)
        val row = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(1, row.captionSynthesisSegmentCues)
        assertEquals(0, row.captionWordsExpected)
        assertEquals(0, row.captionWordsObserved)
        assertEquals(0, row.captionAsrAlignmentTimingWords)
    }

    @Test fun projectedPronunciationOverlapRetainsPhraseFallbackRegardlessOfCueOrder() {
        for (segmentRange in listOf(0..3, 2..8)) {
            for (segmentFirst in listOf(false, true)) {
                for ((wordRevision, wordProvenance) in listOf(0, 1).flatMap { revision -> listOf(VoiceWordCueProvenance.ASR_ALIGNMENT, VoiceWordCueProvenance.FORCED_ALIGNMENT).map { revision to it } }) {
                    val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
                    measurement.captionsPrepared(0, listOf(0..3))
                    if (segmentFirst) measurement.captionTimingObserved(0, segmentRange, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
                    measurement.captionTimingObserved(0, 0..3, wordProvenance, wordRevision)
                    if (!segmentFirst) measurement.captionTimingObserved(0, segmentRange, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
                    measurement.captionClockCrossed(0, 0..3)
                    val row = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
                    assertEquals(1, row.captionSynthesisSegmentCues)
                    assertEquals(0, row.captionAsrAlignmentTimingWords)
                    assertEquals(0, row.captionForcedAlignmentTimingWords)
                    assertEquals(0, row.captionWordsExpected)
                    assertFalse(row.captionManifestValid)
                }
            }
        }
    }

    @Test fun mixedWordAndPhraseCuesRetainTheirSeparateCountsAndCannotQualifyWordTiming() {
        val measurement = VoiceSpeechPlaybackMeasurement(gpu, 0)
        measurement.captionsPrepared(0, listOf(0..3, 5..13))
        measurement.captionTimingObserved(0, 0..3, VoiceWordCueProvenance.ASR_ALIGNMENT)
        measurement.captionTimingObserved(0, 5..13, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
        measurement.captionTimingObserved(1, 5..13, VoiceWordCueProvenance.SYNTHESIS_SEGMENT)
        val observed = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(1, observed.captionAsrAlignmentTimingWords)
        assertEquals(2, observed.captionSynthesisSegmentCues)
        assertEquals(1, observed.captionWordsExpected)
        val mixed = report().copy(playbackResults = report().playbackResults.map { it.copy(captionSynthesisSegmentCues = 1) })
        assertTrue(mixed.playbackResults.none { it.captionManifestValid })
        assertTrue(
            mixed.streamingComparisons().all {
                it.cueProvenance == "MIXED_ESTIMATED_AND_SYNTHESIS_SEGMENT" &&
                    (it.synthesisSegmentCues ?: 0) > 0 &&
                    !it.eligibleForLatencyComparison &&
                    !it.qualifiedForAutomaticSelection &&
                    "SYNTHESIS_SEGMENT_CUES_ARE_NOT_WORD_TIMING" in it.exclusions
            }
        )
        assertNull(mixed.measuredStreamingCandidate())
    }

    @Test fun synthesisSegmentReportsRoundTripWithAnExplicitPhraseScope() {
        val original = report()
        val phrases = original.copy(
            playbackResults = original.playbackResults.map {
                it.copy(
                    captionNativeTimingWords = 0, captionEstimatedTimingWords = 0, captionAsrAlignmentTimingWords = 0,
                    captionSynthesisSegmentCues = 1, captionWordsExpected = 0, captionWordsObserved = 0,
                    manifestWordsPrepared = 0, manifestWordsObserved = 0, renderedManifestWords = 0,
                    captionAlignmentStatuses = setOf("PHRASE_TIMING")
                )
            }
        )
        val document = speechBenchmarkJson(phrases, local = true)
        assertEquals(phrases, speechBenchmarkReportFromJson(document))
        val row = document.getValue("streamingComparisons").jsonArray.first().jsonObject
        assertEquals(JsonPrimitive("SYNTHESIS_SEGMENT"), row["cueProvenance"])
        assertEquals(JsonPrimitive("SYNTHESIZED_PHRASE_PCM_INTERVAL_NOT_WORD_ALIGNMENT"), row["synthesisSegmentScope"])
        assertEquals(JsonPrimitive(false), row["eligibleForLatencyComparison"])
        assertTrue(phrases.streamingComparisons().all { it.captionCoverage == 0.0 && (it.synthesisSegmentCues ?: 0) > 0 })
    }

    @Test fun segmentCountsPreserveLegacyAbsenceAndRejectPartialOrImpossibleReceipts() {
        val original = report()
        fun edited(report: VoiceSpeechBenchmarkReport, edit: (Map<String, kotlinx.serialization.json.JsonElement>) -> Map<String, kotlinx.serialization.json.JsonElement>): JsonObject {
            val document = speechBenchmarkJson(report, local = true)
            return JsonObject(document + ("playbackResults" to JsonArray(document.getValue("playbackResults").jsonArray.map { JsonObject(edit(it.jsonObject)) })))
        }
        assertEquals(original, speechBenchmarkReportFromJson(edited(original) { it - "captionSynthesisSegmentCues" }))
        assertTrue(original.streamingComparisons().all { it.synthesisSegmentCues == null })
        for (invalid in listOf(-1, VoiceSpeechCaptionManifest.MAX_WORDS, VoiceSpeechCaptionManifest.MAX_WORDS + 1)) {
            assertNull(speechBenchmarkReportFromJson(edited(original) { it + ("captionSynthesisSegmentCues" to JsonPrimitive(invalid)) }))
        }
        val phrases = original.copy(playbackResults = original.playbackResults.map { it.copy(captionEstimatedTimingWords = 0, captionSynthesisSegmentCues = 1) })
        assertNull(speechBenchmarkReportFromJson(edited(phrases) { it - "captionSynthesisSegmentCues" }))
        assertNull(speechBenchmarkReportFromJson(edited(phrases) { it - "captionNativeTimingWords" }))
        assertNull(speechBenchmarkReportFromJson(edited(phrases) { it - "captionTimingRevisions" }))
    }

    @Test fun everyMixedSegmentProvenanceKeepsItsWordSourceVisible() {
        val row = report().streamingComparisons().first().copy(nativeTimingWords = 0, estimatedTimingWords = 0, synthesisSegmentCues = 1)
        assertEquals("SYNTHESIS_SEGMENT", row.cueProvenance)
        assertEquals("MIXED_NATIVE_DURATION_AND_SYNTHESIS_SEGMENT", row.copy(nativeTimingWords = 1).cueProvenance)
        assertEquals("MIXED_ASR_ALIGNMENT_AND_SYNTHESIS_SEGMENT", row.copy(asrAlignmentTimingWords = 1).cueProvenance)
        assertEquals("MIXED_ESTIMATED_ASR_ALIGNMENT_AND_SYNTHESIS_SEGMENT", row.copy(estimatedTimingWords = 1, asrAlignmentTimingWords = 1).cueProvenance)
        assertEquals("MIXED_NATIVE_DURATION_ESTIMATED_ASR_ALIGNMENT_AND_SYNTHESIS_SEGMENT", row.copy(nativeTimingWords = 1, estimatedTimingWords = 1, asrAlignmentTimingWords = 1).cueProvenance)
    }

    @Test fun captionPackFailuresAreBoundedObservedReasonsAndNeverInventedCueSuccess() {
        val measurement = VoiceSpeechPlaybackMeasurement(VoiceSpeechBackend.POCKET_GPU, 0)
        fun observed(summary: String) = VoiceSpeechExecutionEvidence(
            VoiceSpeechBackend.POCKET_GPU,
            "litert-compiled-pocket-gpu-requested",
            "a".repeat(64),
            "fixture-runtime",
            "fixture-device",
            VoiceSpeechStage.READY,
            observedAtMillis = 0,
            discoverySummary = summary
        )
        for (summary in listOf("caption_status=PACK_UNAVAILABLE;caption_words=0", "caption_status=TEXT_MISMATCH", "caption_status=PACK_UNAVAILABLE", "caption_status=UNSUPPORTED_LANGUAGE", "caption_status=UNSUPPORTED_TEXT", "caption_status=ACOUSTIC_REJECTION", "caption_status=MEMORY_NOT_ADMITTED")) {
            measurement.pcmReady(10, 240, 24_000, observed(summary))
        }
        for (summary in listOf("caption_status=private transcript", "caption_status=ALIGNED;caption_status=DISABLED", "caption_status=ALIGNED;" + "a".repeat(512))) {
            measurement.pcmReady(10, 240, 24_000, observed(summary))
        }
        val measured = measurement.result(VoiceSpeechPlaybackState.COMPLETE, 0)
        assertEquals(setOf("PACK_UNAVAILABLE", "TEXT_MISMATCH", "UNSUPPORTED_LANGUAGE", "UNSUPPORTED_TEXT", "ACOUSTIC_REJECTION", "MEMORY_NOT_ADMITTED"), measured.captionAlignmentStatuses)
        assertNull(measured.captionAsrAlignmentTimingWords)
        assertNull(measured.captionForcedAlignmentTimingWords)
        val original = report()
        val missing = original.copy(
            playbackResults = original.playbackResults.map {
                it.copy(captionAlignmentStatuses = setOf("PACK_UNAVAILABLE"), captionNativeTimingWords = null, captionEstimatedTimingWords = null, captionTimingRevisions = null, manifestWordsObserved = 0, renderedManifestWords = 0)
            }
        )
        assertTrue(missing.streamingComparisons().all { it.captionAlignmentStatuses == setOf("PACK_UNAVAILABLE") && !it.eligibleForLatencyComparison && !it.qualifiedForAutomaticSelection })
        assertEquals(missing, speechBenchmarkReportFromJson(speechBenchmarkJson(missing, local = true)))
    }
}
