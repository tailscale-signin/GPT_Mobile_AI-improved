package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.caption.CaptionClockQuality
import dev.chungjungsoo.gptmobile.caption.CaptionDiagnostics
import dev.chungjungsoo.gptmobile.caption.CaptionPrecision
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSpeechBenchmarkEvidenceExportTest {
    @Test fun pocketPluginCountersAndExplicitProviderCapabilityRoundTripWithoutAcousticQualification() {
        val metrics = VoiceCaptionSyncMetrics(
            1,
            CaptionPrecision.TEXT_ONLY,
            CaptionClockQuality.HEAD_APPROXIMATE,
            10_000,
            8_000,
            6_000,
            CaptionDiagnostics(acceptedWords = 3, preOnsetWords = 2, lateAlignmentWords = 2, expiredAlignmentWords = 1)
        )
        val config = configuration().copy(engine = VoiceSpeechBenchmarkEngine.POCKET, backends = listOf(VoiceSpeechBackend.POCKET_CPU), playback = true)
        val result = VoiceSpeechPlaybackResult(
            VoiceSpeechBackend.POCKET_CPU,
            VoiceSpeechPlaybackState.COMPLETE,
            protocolVersion = VoiceSpeechPlaybackProtocol.VERSION,
            captionSync = metrics,
            requestedDelegate = "CPU",
            observedProviderStatus = "NOT_EXPOSED_BY_SDK",
            captionAlignmentStatuses = setOf("ALIGNED"),
            captionAlignmentEvidence = listOf(VoiceCaptionAlignmentEvidence(1, "forced4-open-prefix", "a".repeat(64), "pt-PT", "ALIGNED", 3, 0, 90, "OPEN_PREFIX"))
        )
        val report = VoiceSpeechBenchmarkReport(
            10,
            config,
            VoiceSpeechBenchmarkRunState.COMPLETE,
            playbackResults = listOf(result),
            engineResults = listOf(VoiceSpeechEngineBenchmarkResult(VoiceSpeechBackend.POCKET_CPU, VoiceSpeechBenchmarkBackendState.COMPLETE))
        )
        val json = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(json))
        assertFalse(result.captionManifestValid)
        assertEquals(VoiceSpeechPlaybackQuality.INCOMPLETE, result.quality)
        val row = json.getValue("playbackResults").jsonArray.single().jsonObject
        val plugin = row.getValue("captionSync").jsonObject
        assertEquals(JsonPrimitive("pocket-caption-sync"), plugin["pluginId"])
        val invalidCounters = JsonObject(plugin.getValue("counters").jsonObject + ("preOnsetWords" to JsonPrimitive(99)))
        val invalidPlugin = JsonObject(plugin + ("counters" to invalidCounters))
        val invalidRow = JsonObject(row + ("captionSync" to invalidPlugin))
        assertNull(speechBenchmarkReportFromJson(JsonObject(json + ("playbackResults" to JsonArray(listOf(invalidRow))))))
        val legacy = JsonObject(row - "captionSync")
        assertNull(speechBenchmarkReportFromJson(JsonObject(json + ("playbackResults" to JsonArray(listOf(legacy)))))!!.playbackResults.single().captionSync)
    }

    @Test fun cancellationAvailabilityFollowsTheExecutedProtocolForNativeCompiledAndSdkEngines() {
        for ((engine, backend, target) in listOf(
            Triple(VoiceSpeechBenchmarkEngine.NATIVE_KOKORO, VoiceSpeechBackend.CPU, VoiceSpeechCancellationTarget.INFERENCE),
            Triple(VoiceSpeechBenchmarkEngine.POCKET_COMPILED, VoiceSpeechBackend.POCKET_GPU, VoiceSpeechCancellationTarget.INFERENCE),
            Triple(VoiceSpeechBenchmarkEngine.POCKET, VoiceSpeechBackend.POCKET_CPU, VoiceSpeechCancellationTarget.SDK_STREAM_CALL)
        )) {
            val config = configuration().copy(
                engine = engine,
                backends = listOf(backend),
                playback = true,
                playbackScenarios = listOf(VoiceSpeechPlaybackScenario.CANCELLATION)
            )
            val report = VoiceSpeechBenchmarkReport(
                1,
                config,
                VoiceSpeechBenchmarkRunState.COMPLETE,
                playbackResults = listOf(VoiceSpeechPlaybackResult(backend, VoiceSpeechPlaybackState.CANCELLED, cancellationTarget = target, cancellationTargetReached = true))
            )
            val targets = speechBenchmarkJson(report).getValue("backendStates").jsonArray.single().jsonObject.getValue("cancellationTargets").jsonArray
                .map { it.jsonObject }.associateBy { it.getValue("target") }
            assertEquals(JsonPrimitive("OBSERVED"), targets.getValue(JsonPrimitive(target.name))["status"])
            val unavailable = if (target == VoiceSpeechCancellationTarget.INFERENCE) VoiceSpeechCancellationTarget.SDK_STREAM_CALL else VoiceSpeechCancellationTarget.INFERENCE
            assertEquals(JsonPrimitive("UNAVAILABLE"), targets.getValue(JsonPrimitive(unavailable.name))["status"])
        }
    }

    private fun configuration() = VoiceSpeechBenchmarkConfiguration(
        VoiceSpeechBenchmarkMode.QUICK, listOf(VoiceSpeechBackend.CPU), KokoroVoice.HEART, 2, 1f,
        "a".repeat(64), "test-runtime", 149, 36, "b".repeat(64)
    )

    private fun failure(measured: Boolean?) = VoiceSpeechBenchmarkFailureObservation.from(
        VoiceSpeechExecutionEvidence(
            VoiceSpeechBackend.CPU, "cpu", "a".repeat(64), "test-runtime", "b".repeat(64), VoiceSpeechStage.VALIDATING,
            failure = VoiceSpeechFailureCode.OUTPUT_INVALID, observedAtMillis = 1,
            audioMeasurementAvailable = measured, audioFinite = true.takeIf { measured == true },
            audioRms = 0.0.takeIf { measured == true }, audioPeak = 0.0.takeIf { measured == true },
            clippedSamples = 0L.takeIf { measured == true }, nonSilentSamples = 0L.takeIf { measured == true },
            validationReason = if (measured == true) "SILENT_PCM" else "AUDIO_TOO_LONG",
            outputFrames = if (measured == true) 12_600 else 2_511_000,
            durationStatsAvailable = true, durationSumOverflow = false,
            durationCount = 93, durationSum = 4185, durationMin = 45, durationMax = 45,
            cacheAdmission = "BOUNDED_THREE_SHAPES"
        )
    )

    @Test fun failureAvailabilityAndValidationScalarsSurviveCurrentRoundTripAndLegacyZeroesRemainUnknown() {
        for (measured in listOf(false, true)) {
            val report = VoiceSpeechBenchmarkReport(
                10,
                configuration(),
                VoiceSpeechBenchmarkRunState.COMPLETE,
                results = listOf(VoiceSpeechBenchmarkBackendResult(VoiceSpeechBackend.CPU, VoiceSpeechBenchmarkBackendState.FAILED, failure = VoiceSpeechFailureCode.OUTPUT_INVALID, failureObservation = failure(measured)))
            )
            val json = speechBenchmarkJson(report, local = true)
            assertEquals(report, speechBenchmarkReportFromJson(json))
            val row = json.getValue("results").jsonArray.single().jsonObject
            val observation = row.getValue("failureObservation").jsonObject
            assertEquals(if (measured) JsonPrimitive(0.0) else JsonNull, observation["audioRms"])
            assertEquals(JsonPrimitive(measured), observation["audioMeasurementAvailable"])
            val oldObservation = JsonObject(observation - "audioMeasurementAvailable" - "audioFinite" + mapOf("audioRms" to JsonPrimitive(0.0), "audioPeak" to JsonPrimitive(0.0)))
            val legacy = JsonObject(json + mapOf("schemaVersion" to JsonPrimitive(4), "results" to JsonArray(listOf(JsonObject(row + ("failureObservation" to oldObservation))))))
            val restored = checkNotNull(speechBenchmarkReportFromJson(legacy)).results.single().failureObservation!!
            assertNull(restored.audioMeasurementAvailable)
            assertNull(restored.audioRms)
            assertNull(restored.audioPeak)
        }
    }

    @Test fun deadlineRequestAndNativeRetirementStaySeparateInPersistedRunningAndFinishedReports() {
        val timeout = VoiceSpeechBenchmarkTimeout(VoiceSpeechBenchmarkDeadlineScope.CHUNK, 30_000, 30_050, VoiceSpeechStage.PREPARING)
        val pending = VoiceSpeechBenchmarkReport(
            10,
            configuration(),
            results = listOf(
                VoiceSpeechBenchmarkBackendResult(
                    VoiceSpeechBackend.CPU,
                    VoiceSpeechBenchmarkBackendState.RUNNING,
                    stopReason = VoiceSpeechBenchmarkStopReason.DEADLINE,
                    deadline = timeout,
                    cleanupState = VoiceSpeechBenchmarkCleanupState.PENDING
                )
            )
        )
        assertEquals(pending, speechBenchmarkReportFromJson(speechBenchmarkJson(pending, local = true)))
        val finished = pending.copy(
            state = VoiceSpeechBenchmarkRunState.COMPLETE,
            results = listOf(pending.results.single().copy(state = VoiceSpeechBenchmarkBackendState.FAILED, cleanupState = VoiceSpeechBenchmarkCleanupState.RETIRED, deadlineNativeRetirementMs = 6500))
        )
        assertEquals(finished, speechBenchmarkReportFromJson(speechBenchmarkJson(finished, local = true)))
        assertNull(finished.recommendation())
    }

    @Test fun signedInvalidDurationsAndOverflowRemainDistinctThroughHistory() {
        val negative = failure(false).copy(validationReason = "TOKEN_DURATION_INVALID", durationSum = -1, durationMin = -2, durationMax = 1)
        val overflow = negative.copy(durationSum = null, durationSumOverflow = true, durationMin = Long.MIN_VALUE, durationMax = Long.MAX_VALUE)
        for (observation in listOf(negative, overflow)) {
            val report = VoiceSpeechBenchmarkReport(
                10,
                configuration(),
                VoiceSpeechBenchmarkRunState.COMPLETE,
                results = listOf(VoiceSpeechBenchmarkBackendResult(VoiceSpeechBackend.CPU, VoiceSpeechBenchmarkBackendState.FAILED, failureObservation = observation))
            )
            assertEquals(report, speechBenchmarkReportFromJson(speechBenchmarkJson(report, local = true)))
        }
    }

    @Test fun clippedFailureAndAdvisoryTargetsRoundTripWithoutCreatingSuccessfulPerformanceEvidence() {
        val clipped = failure(true).copy(validationReason = "CLIPPED_PCM", audioRms = .1, audioPeak = 1.02, clippedSamples = 8, nonSilentSamples = 1200)
        val report = VoiceSpeechBenchmarkReport(
            10,
            configuration(),
            VoiceSpeechBenchmarkRunState.COMPLETE,
            results = listOf(VoiceSpeechBenchmarkBackendResult(VoiceSpeechBackend.CPU, VoiceSpeechBenchmarkBackendState.FAILED, failure = VoiceSpeechFailureCode.OUTPUT_INVALID, failureObservation = clipped))
        )
        val json = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(json))
        assertEquals(JsonPrimitive("cpu-reference-duration-timing-signal-v2"), json["audioReferenceProtocol"])
        assertEquals(JsonPrimitive(0L), json.getValue("audioReferenceLimits").jsonObject["maximumReferenceAndCandidateClippedSamples"])
        val targets = json.getValue("performanceTargets").jsonObject
        assertEquals(JsonPrimitive("PRODUCT_BUDGETS_NOT_MEASURED_ACHIEVEMENTS"), targets["scope"])
        assertEquals(JsonPrimitive(800L), targets["prepareToFirstPcmExclusiveUpperBoundMs"])
        assertEquals(JsonPrimitive(400L), targets["warmFirstPcmExclusiveUpperBoundMs"])
        assertEquals(JsonPrimitive(.5), targets["longSpeechRealTimeFactorExclusiveUpperBound"])
        assertEquals(JsonPrimitive(.8), targets["acceleratorKernelTimeShareExclusiveLowerBound"])
        assertNull(report.recommendation())
        assertTrue(report.qualifiedResults().isEmpty())
    }

    @Test fun boundedBatteryCounterHistoryPreservesUnknownAndRejectsDuplicateOrUnselectedBackends() {
        val pending = VoiceSpeechBenchmarkEnergyObservation(VoiceSpeechBackend.CPU, VoiceSpeechEnergyEndpoint())
        val report = VoiceSpeechBenchmarkReport(10, configuration(), energyObservations = listOf(pending))
        val local = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(local))
        assertEquals(JsonNull, local["batteryEnergy"])
        val historical = checkNotNull(speechBenchmarkReportFromJson(JsonObject(local - "batteryCounterObservations")))
        assertTrue(historical.energyObservations.isEmpty())
        val entry = local.getValue("batteryCounterObservations").jsonArray.single()
        assertNull(speechBenchmarkReportFromJson(JsonObject(local + ("batteryCounterObservations" to JsonArray(listOf(entry, entry))))))
        val wrongBackend = JsonObject(entry.jsonObject + ("requestedBackend" to JsonPrimitive(VoiceSpeechBackend.QNN_GPU.name)))
        assertNull(speechBenchmarkReportFromJson(JsonObject(local + ("batteryCounterObservations" to JsonArray(listOf(wrongBackend))))))
        assertNull(report.recommendation())
    }

    @Test fun playbackGenerationWallCostDoesNotMasqueradeAsInferenceWithoutGraphPreparation() {
        val observation = failure(true).copy(currentPrepareMs = 120, synthesisMs = 100)
        val chunk = VoiceSpeechPlaybackChunk(0, 220, 220, 1000, 4, "a".repeat(64), "cpu", true, null, null, observation)
        val row = VoiceSpeechPlaybackResult(VoiceSpeechBackend.CPU, VoiceSpeechPlaybackState.COMPLETE, totalSynthesisMs = 220, chunkRecords = listOf(chunk))
        val report = VoiceSpeechBenchmarkReport(10, configuration().copy(playback = true), playbackResults = listOf(row))
        val exported = speechBenchmarkJson(report).getValue("playbackResults").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(220L), exported["completedGenerationWallMs"])
        assertEquals(JsonPrimitive(120L), exported["totalGraphPreparationMs"])
        assertEquals(JsonPrimitive(100L), exported["totalNativeRunMs"])
        val missing = report.copy(playbackResults = listOf(row.copy(chunkRecords = listOf(chunk.copy(observation = null)))))
        val unknown = speechBenchmarkJson(missing).getValue("playbackResults").jsonArray.single().jsonObject
        assertEquals(JsonNull, unknown["totalGraphPreparationMs"])
        assertEquals(JsonNull, unknown["totalNativeRunMs"])
    }

    @Test fun verifiedPlaybackDoesNotPromoteAnExplicitUnknownPcmMeasurementWhenRestored() {
        for (available in listOf(null, false, true)) {
            val observation = failure(available).copy(
                audioRms = .1.takeIf { available == true },
                audioPeak = .2.takeIf { available == true },
                clippedSamples = 0L.takeIf { available == true },
                nonSilentSamples = 24_000L.takeIf { available == true },
                validationReason = null
            )
            val chunk = VoiceSpeechPlaybackChunk(0, 100, 100, 1000, 4, "a".repeat(64), "cpu", true, null, null, observation)
            val row = VoiceSpeechPlaybackResult(VoiceSpeechBackend.CPU, VoiceSpeechPlaybackState.COMPLETE, totalSynthesisMs = 100, totalAudioMs = 1000, chunks = 1, validatedChunks = 1, chunkRecords = listOf(chunk))
            val report = VoiceSpeechBenchmarkReport(10, configuration().copy(playback = true), playbackResults = listOf(row))
            val restored = checkNotNull(speechBenchmarkReportFromJson(speechBenchmarkJson(report, local = true)))
            assertEquals(available, restored.playbackResults.single().chunkRecords.single().observation!!.audioMeasurementAvailable)
            assertEquals(report, restored)
        }
    }

    private fun sdkReport(): VoiceSpeechBenchmarkReport {
        val config = configuration().copy(
            mode = VoiceSpeechBenchmarkMode.STABILITY,
            engine = VoiceSpeechBenchmarkEngine.PHONON,
            engineVoiceId = "freya",
            backends = listOf(VoiceSpeechBackend.PHONON_CPU),
            deadlines = VoiceSpeechBenchmarkDeadlines.forMode(VoiceSpeechBenchmarkMode.STABILITY)
        )
        val samples = VoiceSpeechBenchmarkFixture.entries.flatMap { fixture ->
            (0..20).map { repeat ->
                VoiceSpeechEngineBenchmarkSample(
                    fixture, repeat, 10, "c".repeat(64), 150, 0, 129, null, 78_000, 130, 1, 1,
                    true, 0, 0, .1, .2, 0, 78_000,
                    List(128) { VoiceSpeechEnginePcmReceipt(it, it.toLong(), 600, 0) }, 2
                )
            }
        }
        return VoiceSpeechBenchmarkReport(
            10,
            config,
            VoiceSpeechBenchmarkRunState.COMPLETE,
            results = emptyList(),
            engineResults = listOf(VoiceSpeechEngineBenchmarkResult(VoiceSpeechBackend.PHONON_CPU, VoiceSpeechBenchmarkBackendState.COMPLETE, samples = samples, cleanupState = "RETIRED"))
        )
    }

    @Test fun sdkStabilityRetainsAllSamplesAndBoundedCallbackReceiptsWithoutClaimingProviderOrQuality() {
        val report = sdkReport()
        val local = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(local))
        assertTrue(local.toString().toByteArray().size < 4 * 1024 * 1024)
        val exported = speechBenchmarkJson(report)
        assertEquals(JsonNull, exported["recommendedBackend"])
        assertEquals(JsonNull, exported["audioReferenceProtocol"])
        assertFalse(exported.getValue("configuration").jsonObject.containsKey("localDeviceKey"))
        assertEquals(JsonPrimitive("freya"), exported.getValue("configuration").jsonObject["engineVoiceId"])
        val result = exported.getValue("engineResults").jsonArray.single().jsonObject
        assertEquals(JsonNull, result["observedProvider"])
        assertEquals(JsonPrimitive("NOT_EXPOSED_BY_SDK"), result["providerEvidenceStatus"])
        assertEquals(63, result.getValue("samples").jsonArray.size)
        result.getValue("fixtureStatistics").jsonArray.forEach { statistics ->
            assertEquals(JsonPrimitive(20), statistics.jsonObject["warmSampleCount"])
            assertEquals(JsonPrimitive(150L), statistics.jsonObject["p95WarmMs"])
        }
        assertNull(report.recommendation())
    }

    @Test fun impossibleSdkPlacementAndCallbackCountsCannotBeRestoredAsEvidence() {
        val original = speechBenchmarkJson(sdkReport(), local = true)
        val result = original.getValue("engineResults").jsonArray.single().jsonObject
        val inventedProvider = JsonObject(result + ("observedProvider" to JsonPrimitive("gpu")))
        assertNull(speechBenchmarkReportFromJson(JsonObject(original + ("engineResults" to JsonArray(listOf(inventedProvider))))))
        val samples = result.getValue("samples").jsonArray
        val inconsistent = JsonObject(samples.first().jsonObject + ("omittedPcmReceipts" to JsonPrimitive(0)))
        val invalidResult = JsonObject(result + ("samples" to JsonArray(listOf(inconsistent) + samples.drop(1))))
        assertNull(speechBenchmarkReportFromJson(JsonObject(original + ("engineResults" to JsonArray(listOf(invalidResult))))))
    }

    @Test fun boundedSdkPlaybackTracesKeepCompleteTotalsAndCannotInventNativeExecution() {
        val sdk = sdkReport()
        val records = List(128) { index -> VoiceSpeechPlaybackChunk(index, index.toLong(), 1, 1, null, null, null, false, null, null, null) }
        val row = VoiceSpeechPlaybackResult(
            VoiceSpeechBackend.PHONON_CPU, VoiceSpeechPlaybackState.COMPLETE, totalSynthesisMs = 130, totalAudioMs = 130, chunks = 130,
            protocolVersion = VoiceSpeechPlaybackProtocol.VERSION, chunkRecords = records, requestedDelegate = "CPU",
            observedProviderStatus = "NOT_EXPOSED_BY_SDK", streamedAudioValidated = true, engineStreamCalls = 1,
            engineStreamWallMs = 150, omittedPcmRecords = 2, cleanupState = "RETIRED"
        )
        val report = sdk.copy(
            configuration = sdk.configuration.copy(mode = VoiceSpeechBenchmarkMode.FULL, playback = true),
            engineResults = listOf(sdk.engineResults.single().copy(samples = emptyList())),
            playbackResults = listOf(row)
        )
        val json = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(json))
        val npu = VoiceSpeechBackend.LITERT_KOKORO_NPU
        val npuReport = report.copy(
            configuration = report.configuration.copy(engine = VoiceSpeechBenchmarkEngine.MEDIAPIPE_KOKORO, backends = listOf(npu), engineVoiceId = "af_heart"),
            engineResults = listOf(VoiceSpeechEngineBenchmarkResult(npu, VoiceSpeechBenchmarkBackendState.COMPLETE, cleanupState = "RETIRED")),
            playbackResults = listOf(row.copy(requestedBackend = npu, requestedDelegate = "NPU"))
        )
        val npuJson = speechBenchmarkJson(npuReport, local = true)
        assertEquals(npuReport, speechBenchmarkReportFromJson(npuJson))
        assertEquals(JsonPrimitive("NPU"), npuJson.getValue("playbackResults").jsonArray.single().jsonObject["requestedDelegate"])
        assertFalse(npuReport.playbackResults.single().executionVerified)

        val exported = json.getValue("playbackResults").jsonArray.single().jsonObject
        assertEquals(JsonNull, exported["completedGenerationWallMs"])
        assertEquals(JsonPrimitive(130L), exported["deliveredPcmProductionMs"])
        assertEquals(JsonPrimitive(150L), exported["engineStreamWallMs"])
        assertEquals(JsonPrimitive(2), exported["omittedPcmRecords"])
        assertEquals(JsonNull, json["audioReferenceLimits"])
        assertEquals(JsonPrimitive("NOT_EXPOSED_BY_SDK"), json["cacheBudgetScope"])
        for (changes in listOf(
            mapOf("effectiveProvider" to JsonPrimitive("cpu")),
            mapOf("acceleratorExecutionObserved" to JsonPrimitive(true)),
            mapOf("requestedDelegate" to JsonPrimitive("GPU")),
            mapOf("omittedPcmRecords" to JsonPrimitive(0))
        )) {
            val forged = JsonObject(exported + changes)
            assertNull(speechBenchmarkReportFromJson(JsonObject(json + ("playbackResults" to JsonArray(listOf(forged))))))
        }
    }

    @Test fun sdkPlaybackRoundTripsWithoutNativeJoinEvidenceAndRejectsAnInsertedJoin() {
        val sdk = sdkReport()
        val row = VoiceSpeechPlaybackResult(
            VoiceSpeechBackend.PHONON_CPU, VoiceSpeechPlaybackState.COMPLETE, totalSynthesisMs = 1, totalAudioMs = 1, chunks = 1,
            protocolVersion = VoiceSpeechPlaybackProtocol.VERSION,
            chunkRecords = listOf(VoiceSpeechPlaybackChunk(0, 1, 1, 1, null, null, null, false, null, null, null)),
            requestedDelegate = "CPU", observedProviderStatus = "NOT_EXPOSED_BY_SDK", streamedAudioValidated = true,
            engineStreamCalls = 1, engineStreamWallMs = 1, cleanupState = "RETIRED"
        )
        val report = sdk.copy(
            configuration = sdk.configuration.copy(mode = VoiceSpeechBenchmarkMode.FULL, playback = true),
            engineResults = listOf(sdk.engineResults.single().copy(samples = emptyList())),
            playbackResults = listOf(row)
        )
        val original = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(original))
        val exported = original.getValue("playbackResults").jsonArray.single().jsonObject
        val chunk = exported.getValue("chunkRecords").jsonArray.single().jsonObject
        assertFalse(chunk.containsKey("join"))
        val join = JsonObject(
            mapOf(
                "startFrame" to JsonPrimitive(24_000),
                "boundary" to JsonPrimitive("TOKEN_LIMIT"),
                "punctuation" to JsonPrimitive("NONE"),
                "rawQuietMs" to JsonPrimitive(20),
                "retainedQuietMs" to JsonPrimitive(20),
                "headroomMs" to JsonPrimitive(1_000),
                "textWaitMs" to JsonPrimitive(0),
                "rawTailFrames" to JsonPrimitive(240),
                "rawHeadFrames" to JsonPrimitive(240),
                "retainedTailFrames" to JsonPrimitive(240),
                "retainedHeadFrames" to JsonPrimitive(240),
                "refillMs" to JsonPrimitive(0)
            )
        )
        val changedChunk = JsonObject(chunk + ("join" to join))
        val changedRow = JsonObject(exported + ("chunkRecords" to JsonArray(listOf(changedChunk))))
        val changed = JsonObject(original + ("playbackResults" to JsonArray(listOf(changedRow))))
        assertEquals(chunk, JsonObject(changedChunk - "join"))
        assertNull(speechBenchmarkReportFromJson(changed))
    }

    @Test fun compiledContextEvidenceAndSelectedModelConfigurationRoundTripWithoutConferringAcceleration() {
        val observation = failure(false).copy(
            graphPreparationSource = "DISK_CONTEXT",
            contextCacheStatus = "HIT",
            contextLoadMs = 47,
            contextStoreMs = 0,
            contextBytes = 65_536,
            contextCacheEvictions = 1,
            contextFallback = false,
            htpPerformanceMode = "high_performance"
        )
        val config = configuration().copy(
            backends = listOf(VoiceSpeechBackend.QNN_HTP),
            modelSha256 = KokoroModelVariant.ORIGINAL_FP32.modelSha256,
            nativeModelVariant = KokoroModelVariant.ORIGINAL_FP32,
            htpPerformanceMode = "high_performance",
            sustainedTargetAudioMs = 600_000,
            kokoroBucket = MediaPipeKokoroBucket.TOKENS_256,
            incrementalInput = false
        )
        val report = VoiceSpeechBenchmarkReport(
            10,
            config,
            VoiceSpeechBenchmarkRunState.COMPLETE,
            results = listOf(VoiceSpeechBenchmarkBackendResult(VoiceSpeechBackend.QNN_HTP, VoiceSpeechBenchmarkBackendState.FAILED, failure = VoiceSpeechFailureCode.OUTPUT_INVALID, failureObservation = observation))
        )
        val json = speechBenchmarkJson(report, local = true)
        assertEquals(report, speechBenchmarkReportFromJson(json))
        val public = speechBenchmarkJson(report)
        val exportedConfig = public.getValue("configuration").jsonObject
        assertEquals(JsonPrimitive("ORIGINAL_FP32"), exportedConfig["nativeModelVariant"])
        assertEquals(JsonPrimitive(KokoroModelVariant.ORIGINAL_FP32.modelSha256), exportedConfig["modelSha256"])
        assertEquals(JsonPrimitive("high_performance"), exportedConfig["htpPerformanceMode"])
        assertEquals(JsonPrimitive(600_000L), exportedConfig["sustainedTargetAudioMs"])
        assertFalse(exportedConfig.containsKey("localDeviceKey"))
        assertNull(report.recommendation())
        assertFalse(report.results.single().executionVerified)

        val row = json.getValue("results").jsonArray.single().jsonObject
        val exported = row.getValue("failureObservation").jsonObject
        assertEquals(JsonPrimitive("DISK_CONTEXT"), exported["graphPreparationSource"])
        assertEquals(JsonPrimitive("HIT"), exported["contextCacheStatus"])
        assertEquals(JsonPrimitive(47L), exported["contextLoadMs"])
        assertEquals(JsonPrimitive(false), exported["contextFallback"])
        val cacheKeys = setOf("graphPreparationSource", "contextCacheStatus", "contextLoadMs", "contextStoreMs", "contextBytes", "contextCacheEvictions", "contextFallback", "htpPerformanceMode")
        val old = JsonObject(json + mapOf("schemaVersion" to JsonPrimitive(5), "results" to JsonArray(listOf(JsonObject(row + ("failureObservation" to JsonObject(exported - cacheKeys)))))))
        val historical = checkNotNull(speechBenchmarkReportFromJson(old)).results.single().failureObservation!!
        assertNull(historical.graphPreparationSource)
        assertNull(historical.contextCacheStatus)
        assertNull(historical.contextLoadMs)
        assertNull(historical.contextFallback)

        for (changes in listOf(
            mapOf("contextBytes" to JsonPrimitive(256L * 1024 * 1024 + 1)),
            mapOf("contextLoadMs" to JsonPrimitive(-1)),
            mapOf("contextCacheStatus" to JsonPrimitive("device-private-path")),
            mapOf("graphPreparationSource" to JsonPrimitive("MEASURED_GPU_SPEEDUP")),
            mapOf("htpPerformanceMode" to JsonPrimitive("unsafe"))
        )) {
            val invalid = JsonObject(row + ("failureObservation" to JsonObject(exported + changes)))
            assertNull(speechBenchmarkReportFromJson(JsonObject(json + ("results" to JsonArray(listOf(invalid))))))
        }
    }

    private fun sustainedReport(): VoiceSpeechBenchmarkReport {
        val config = configuration().copy(
            playback = true,
            playbackScenarios = listOf(VoiceSpeechPlaybackScenario.SUSTAINED),
            sustainedTargetAudioMs = 60_000
        )
        var clock = 0L
        val series = VoiceSpeechSustainedSeries(config.sustainedTargetAudioMs) { clock }
        val rows = VoiceSpeechPlaybackProtocol.expandedPlans(config, 3).map { plan ->
            val chunk = VoiceSpeechPlaybackChunk(0, 100, 100, 20_000, 9, VoiceSpeechWorkload.digest("the voice"), "cpu", true, null, null, null)
            clock += 21_000_000_000
            series.observe(
                VoiceSpeechPlaybackResult(
                    VoiceSpeechBackend.CPU, VoiceSpeechPlaybackState.COMPLETE, firstPresentedAudioMs = 150,
                    elapsedMs = 21_000, totalSynthesisMs = 100, totalAudioMs = 20_000, chunks = 1, validatedChunks = 1,
                    effectiveProvider = "cpu", protocolVersion = VoiceSpeechPlaybackProtocol.VERSION,
                    scenario = plan.scenario, repeat = plan.repeat, expectedResident = plan.expectedResident, engineReused = plan.expectedResident,
                    fixtureHash = plan.manifest.hash, manifestWordsExpected = plan.manifest.spans.size,
                    manifestWordsPrepared = plan.manifest.spans.size, manifestWordsObserved = plan.manifest.spans.size, renderedManifestWords = plan.manifest.spans.size, unexpectedCaptionWords = 0,
                    chunkRecords = listOf(chunk), cleanupState = "RETIRED", thermalBefore = 0, thermalAfter = 0, activePlaybackUnderruns = 0
                )
            )
        }
        return VoiceSpeechBenchmarkReport(
            10,
            config,
            VoiceSpeechBenchmarkRunState.COMPLETE,
            results = listOf(VoiceSpeechBenchmarkBackendResult(VoiceSpeechBackend.CPU, VoiceSpeechBenchmarkBackendState.COMPLETE)),
            playbackResults = rows
        )
    }

    @Test fun sustainedDurationReceiptsRoundTripAndLegacyMissingOrForgedTotalsCannotQualify() {
        val report = sustainedReport()
        val json = speechBenchmarkJson(report, local = true)
        val restored = checkNotNull(speechBenchmarkReportFromJson(json))
        assertEquals(report, restored)
        assertTrue(VoiceSpeechSustainedSeries.qualified(restored.playbackResults, 60_000))
        val last = json.getValue("playbackResults").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive(60_000L), last["sustainedTargetAudioMs"])
        assertEquals(JsonPrimitive(60_000L), last["sustainedObservedAudioMs"])
        assertEquals(JsonPrimitive(63_000L), last["sustainedWallElapsedMs"])
        assertEquals(JsonPrimitive(240_000L), last["sustainedWallDeadlineMs"])
        assertEquals(JsonPrimitive(3), last["sustainedCompletedRepeats"])
        assertEquals(JsonPrimitive("TARGET_REACHED"), last["sustainedQualification"])
        assertNull(restored.recommendation())

        fun replacedLast(changes: Map<String, kotlinx.serialization.json.JsonElement>) = JsonObject(
            json + ("playbackResults" to JsonArray(json.getValue("playbackResults").jsonArray.dropLast(1) + JsonObject(last + changes)))
        )
        val forged = checkNotNull(speechBenchmarkReportFromJson(replacedLast(mapOf("sustainedObservedAudioMs" to JsonPrimitive(600_000L)))))
        assertFalse(VoiceSpeechSustainedSeries.qualified(forged.playbackResults, 60_000))
        val missing = checkNotNull(speechBenchmarkReportFromJson(replacedLast(mapOf("sustainedQualification" to JsonNull))))
        assertFalse(VoiceSpeechSustainedSeries.qualified(missing.playbackResults, 60_000))
        for (changes in listOf(
            mapOf("sustainedCompletedRepeats" to JsonPrimitive(17)),
            mapOf("sustainedObservedAudioMs" to JsonPrimitive(-1)),
            mapOf("sustainedWallDeadlineMs" to JsonPrimitive(1_320_001L)),
            mapOf("sustainedTargetAudioMs" to JsonPrimitive(120_000L)),
            mapOf("sustainedQualification" to JsonPrimitive("LOOKS_FAST"))
        )) {
            assertNull(speechBenchmarkReportFromJson(replacedLast(changes)))
        }

        val keys = setOf("sustainedTargetAudioMs", "sustainedObservedAudioMs", "sustainedWallElapsedMs", "sustainedWallDeadlineMs", "sustainedCompletedRepeats", "sustainedQualification")
        val legacyRows = json.getValue("playbackResults").jsonArray.map { JsonObject(it.jsonObject - keys + ("protocolVersion" to JsonPrimitive(3))) }
        val legacyConfig = JsonObject(json.getValue("configuration").jsonObject - "sustainedTargetAudioMs" + ("playbackProtocolVersion" to JsonPrimitive(3)))
        val legacy = checkNotNull(speechBenchmarkReportFromJson(JsonObject(json + mapOf("schemaVersion" to JsonPrimitive(5), "configuration" to legacyConfig, "playbackResults" to JsonArray(legacyRows)))))
        assertFalse(legacy.configuration.currentProtocol)
        assertEquals(VoiceSpeechBenchmarkOutcome.HISTORICAL, legacy.outcome)
        assertTrue(legacy.playbackResults.all { it.sustainedQualification == null && it.quality == VoiceSpeechPlaybackQuality.UNASSESSED })
        val resaved = checkNotNull(speechBenchmarkReportFromJson(speechBenchmarkJson(legacy, local = true)))
        assertEquals(legacy, resaved)
        assertNull(resaved.recommendation())
        assertFalse(VoiceSpeechSustainedSeries.qualified(resaved.playbackResults, 60_000))
    }
}
