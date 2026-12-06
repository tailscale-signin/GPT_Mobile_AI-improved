package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Controlled matched reports test evidence policy; these are not phone performance results. */
class VoiceWorkloadRecommendationTest {
    private val cpu = VoiceSpeechBackend.LITERT_KOKORO_CPU
    private val gpu = VoiceSpeechBackend.LITERT_KOKORO_GPU
    private val routeIdentity = "speaker:" + "d".repeat(32)

    private fun report(sustained: Boolean = true): VoiceSpeechBenchmarkReport {
        val config = VoiceSpeechBenchmarkConfiguration(
            VoiceSpeechBenchmarkMode.FULL, listOf(cpu, gpu), KokoroVoice.HEART, 2, 1.5f,
            "a".repeat(64), "fixture-runtime", 153, 37, "b".repeat(64),
            playback = true,
            playbackScenarios = if (sustained) VoiceSpeechPlaybackScenario.entries else VoiceSpeechPlaybackScenario.entries - VoiceSpeechPlaybackScenario.SUSTAINED,
            sustainedTargetAudioMs = 300_000,
            engine = VoiceSpeechBenchmarkEngine.MEDIAPIPE_KOKORO,
            engineVoiceId = "af_heart"
        )
        val rows = config.backends.flatMap { backend ->
            VoiceSpeechPlaybackProtocol.expandedPlans(config, if (sustained) 2 else 0).map { plan ->
                val cancelled = plan.cancellationTarget != null
                val long = plan.scenario == VoiceSpeechPlaybackScenario.SUSTAINED
                val generationMs = if (long) {
                    if (backend == gpu) 30_000L else 90_000L
                } else {
                    50L
                }
                val audioMs = if (long) 150_000L else 1_000L
                val chunks = if (cancelled) {
                    0
                } else if (long) {
                    5
                } else {
                    1
                }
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
                    elapsedMs = if (long) 150_000 else 1_000,
                    totalSynthesisMs = if (cancelled) 0 else generationMs,
                    totalAudioMs = if (cancelled) 0 else audioMs,
                    chunks = chunks,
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
                    chunkRecords = List(chunks) { index -> VoiceSpeechPlaybackChunk(index, generationMs / chunks * (index + 1), generationMs / chunks, audioMs / chunks, null, null, null, false, null, null, null) },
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
                    outputRouteIdentityChanges = 0,
                    sustainedTargetAudioMs = 300_000L.takeIf { long },
                    sustainedObservedAudioMs = (150_000L * (plan.repeat + 1)).takeIf { long },
                    sustainedWallElapsedMs = (150_000L * (plan.repeat + 1)).takeIf { long },
                    sustainedWallDeadlineMs = 720_000L.takeIf { long },
                    sustainedCompletedRepeats = (plan.repeat + 1).takeIf { long },
                    sustainedQualification = if (long) {
                        if (plan.repeat == 1) "TARGET_REACHED" else "IN_PROGRESS"
                    } else {
                        null
                    }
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

    private fun qualified(sustained: Boolean = true): VoiceSpeechBenchmarkReport {
        val report = report(sustained)
        val c = report.configuration
        return report.copy(
            independentSpeechQuality = c.backends.map { backend ->
                VoiceIndependentSpeechQuality(
                    backend, c.modelSha256, c.runtimeId, requireNotNull(c.engineVoiceId), c.speechRate, "speaker",
                    report.playbackResults.filter { it.requestedBackend == backend && it.cancellationTarget == null && !it.warmup }.mapNotNull { it.fixtureHash }.toSet(),
                    pitchDeviationPercent = 1.0, pitchPairs = 20, wordTimingP95Ms = 80.0, alignedWords = 100,
                    pronunciationPassRate = 1.0, ratedWords = 20, outputRouteIdentity = routeIdentity
                )
            },
            energyObservations = c.backends.flatMap { backend ->
                (1..if (c.comparesColdStartsFirst) 2 else 1).map { window ->
                    VoiceSpeechBenchmarkEnergyObservation(
                        backend,
                        VoiceSpeechEnergyEndpoint(10_000_000L, VoiceSpeechEnergyChargeState.DISCHARGING, false),
                        VoiceSpeechEnergyEndpoint(if (backend == cpu) 9_900_000L else 9_700_000L, VoiceSpeechEnergyChargeState.DISCHARGING, false),
                        elapsedMs = 400_000,
                        monitorRegistered = true,
                        monitoringConfirmed = true,
                        window = window
                    )
                }
            }
        )
    }

    @Test fun allFourObjectivesUseTheirOwnQualifiedMeasurements() {
        val report = qualified()
        assertTrue(report.streamingComparisons().all { it.qualifiedForAutomaticSelection })
        assertEquals(gpu, report.workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
        assertEquals(gpu, report.workloadRecommendation(OptimizationWorkload.LONG_REPLIES).backend)
        assertEquals(cpu, report.workloadRecommendation(OptimizationWorkload.BATTERY).backend)
        assertEquals(gpu, report.workloadRecommendation(OptimizationWorkload.BALANCED).backend)
        assertEquals(.2, report.workloadRecommendation(OptimizationWorkload.LONG_REPLIES).sustainedProductionRealTimeFactor!!, .00001)
        assertNull("The native backend automatic selector cannot claim SDK placement", report.recommendation())
    }

    @Test fun missingIndependentQualityCannotBecomeAQualifiedFastRecommendation() {
        assertNull(report().workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
        val qualified = qualified()
        assertNull(qualified.copy(independentSpeechQuality = qualified.independentSpeechQuality.take(1)).workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
    }

    @Test fun shortRunsDoNotSubstituteForSustainedOrEnergyQualification() {
        val report = qualified(sustained = false)
        assertEquals(gpu, report.workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
        for (workload in OptimizationWorkload.entries - OptimizationWorkload.FAST_CONVERSATION) assertNull(report.workloadRecommendation(workload).backend)
        val original = qualified()
        for (change in listOf<(VoiceSpeechPlaybackResult) -> VoiceSpeechPlaybackResult>(
            { it.copy(sustainedQualification = "INSUFFICIENT_DURATION") },
            { it.copy(thermalAfter = 3) },
            { it.copy(activePlaybackUnderruns = 1) },
            { it.copy(sustainedObservedAudioMs = 300_000) }
        )) {
            val modified = original.copy(playbackResults = original.playbackResults.map { if (it.requestedBackend == gpu && it.scenario == VoiceSpeechPlaybackScenario.SUSTAINED) change(it) else it })
            assertNull(modified.workloadRecommendation(OptimizationWorkload.LONG_REPLIES).backend)
        }
    }

    @Test fun missingCoarsePoweredOrMismatchedCounterWindowsNeverBecomeZeroCost() {
        val original = qualified()
        for (observations in listOf(
            emptyList(),
            original.energyObservations.dropLast(1),
            original.energyObservations + original.energyObservations.last(),
            original.energyObservations.map { it.copy(end = it.start) },
            original.energyObservations.map { it.copy(externalPowerObserved = true) },
            original.energyObservations.map { it.copy(monitoringConfirmed = false) },
            original.energyObservations.map { it.copy(elapsedMs = 1) }
        )) {
            val report = original.copy(energyObservations = observations)
            assertNull(report.workloadRecommendation(OptimizationWorkload.BATTERY).backend)
            assertNull(report.workloadRecommendation(OptimizationWorkload.BALANCED).backend)
            assertEquals(gpu, report.workloadRecommendation(OptimizationWorkload.LONG_REPLIES).backend)
        }
    }

    @Test fun devicesCampaignsAndExplicitRouteConsentCannotBeMixed() {
        val original = qualified()
        assertNull(original.copy(state = VoiceSpeechBenchmarkRunState.INTERRUPTED).workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
        val differentDevice = original.copy(
            playbackResults = original.playbackResults.map { if (it.requestedBackend == gpu) it.copy(outputRouteIdentity = "speaker:" + "e".repeat(32)) else it },
            independentSpeechQuality = original.independentSpeechQuality.map { if (it.backend == gpu) it.copy(outputRouteIdentity = "speaker:" + "e".repeat(32)) else it }
        )
        assertNull(differentDevice.workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
        assertNull(original.copy(configuration = original.configuration.copy(backends = listOf(cpu))).workloadRecommendation(OptimizationWorkload.FAST_CONVERSATION).backend)
    }

    @Test fun exportedWorkloadReviewsRetainMeasurementScopeAndDoNotApplyAnySelection() {
        val original = qualified()
        val document = speechBenchmarkJson(original, local = true)
        val recommendations = document.getValue("workloadRecommendations").jsonArray
        assertEquals(4, recommendations.size)
        assertTrue(recommendations.all { it.jsonObject["selectionApplied"] == JsonPrimitive(false) })
        assertEquals(original, speechBenchmarkReportFromJson(document))
    }
}
