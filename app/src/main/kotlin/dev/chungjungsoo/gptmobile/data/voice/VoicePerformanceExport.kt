package dev.chungjungsoo.gptmobile.data.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Numeric observations and fixed labels only. No transcript, audio, model prompt or device identifier. */
internal fun voicePerformanceExport(snapshot: VoicePerformanceSnapshot, latest: VoiceSynthesisFeedback? = null): String =
    Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), voicePerformanceJson(snapshot, latest))

internal fun writeVoicePerformanceExport(snapshot: VoicePerformanceSnapshot, latest: VoiceSynthesisFeedback?, output: java.io.OutputStream) {
    VoiceExportJsonWriter(output).apply {
        element(voicePerformanceJson(snapshot, latest))
        finish()
    }
}

private fun voicePerformanceJson(snapshot: VoicePerformanceSnapshot, latest: VoiceSynthesisFeedback?): JsonObject {
    val rows = snapshot.rows.filter {
        it.metric in VoicePerformanceHistory.METRICS &&
            it.engine in VoicePerformanceHistory.ENGINES &&
            it.count in 1..256 &&
            it.observedSamples >= it.count &&
            it.p50Ms in 0..86_400_000L &&
            it.p95Ms in it.p50Ms..86_400_000L
    }
    val synthesis = latest?.takeIf { it.generatedAudioMs > 0 }
    val conversationLatency = rows.filter { it.metric == "speech_end_to_answer_audio" }
    val document = buildJsonObject {
        put("schemaVersion", 6)
        put("scope", "current_app_process")
        put("seriesWindow", "since_last_performance_reset")
        put("latestSynthesisWindow", "most_recent_synthesis_may_precede_series_reset")
        put("sampleWindow", "bounded_recent_samples_per_stage_provider_and_warm_state")
        put("sampleCapacity", snapshot.sampleCapacity.coerceIn(8, 256))
        put("percentileScope", "retained_recent_samples_only")
        put("observedSamplesScope", "since_last_performance_reset")
        put("timingUnit", "milliseconds")
        put("pairedSpeedComparison", false)
        put("acousticSpeakerLatency", JsonNull)
        put("batteryEnergy", JsonNull)
        put("cpuUtilization", JsonNull)
        put("gpuUtilization", JsonNull)
        put("npuUtilization", JsonNull)
        put(
            "availability",
            buildJsonObject {
                put("speechStageTimings", if (rows.any { it.metric !in VoicePerformanceHistory.FRAME_METRICS }) "OBSERVED" else "NO_RECORDED_SAMPLES")
                put("latestSynthesis", if (synthesis != null) "OBSERVED" else "NO_RECORDED_SAMPLE")
                put("graphicsGpuFrameDuration", if (rows.any { it.metric == "gpu_duration" }) "OBSERVED" else "NO_RECORDED_SAMPLES")
                put("endToEndConversationLatency", if (conversationLatency.isNotEmpty()) "MEASURED" else "NO_COMPLETE_CAPTURE_TO_PRESENTATION_SAMPLE")
                put("cpuGpuNpuUtilization", "NOT_MEASURED")
                put("acousticSpeakerLatency", "NOT_MEASURED")
                put("batteryEnergy", "NOT_MEASURED")
            }
        )
        put(
            "conversationLatency",
            buildJsonObject {
                put("scope", "DETECTED_SPEECH_END_TO_PRESENTED_ANSWER_AUDIO")
                put("audioBoundary", "AUDIO_TIMESTAMP_OR_PLAYBACK_HEAD_NOT_ACOUSTIC_LOOPBACK")
                put("elapsedTimeIncludes", "DRAFT_REVIEW_QUEUE_AND_PROCESSING")
                put("sampleScope", "SERIES_ROWS_PER_PROVIDER_AND_WARM_STATE")
                put("retainedSamples", conversationLatency.sumOf { it.count })
                put("observedSamples", conversationLatency.sumOf { it.observedSamples })
            }
        )
        put("gpuFrameDurationScope", "android_graphics_frame_metrics_not_speech_accelerator_execution")
        put("captureQueueMs", snapshot.captureQueueMs?.let(::JsonPrimitive) ?: JsonNull)
        put("thermalStatus", snapshot.thermalStatus?.let(::JsonPrimitive) ?: JsonNull)
        put("processMemoryKb", snapshot.processMemoryKb?.let(::JsonPrimitive) ?: JsonNull)
        put("observedFrameSamples", snapshot.sampledFrames)
        put("frameSampleCountScope", "frame_duration_and_frame_interval_observations_since_last_reset")
        put("droppedFrameMetricCallbacks", snapshot.droppedFrameSamples)
        put(
            "series",
            buildJsonArray {
                for (row in rows) {
                    add(
                        buildJsonObject {
                            put("metric", row.metric)
                            val modelFamily = row.engine.takeIf { it in MODEL_FAMILIES }
                            put("observedProvider", row.engine.takeIf { modelFamily == null }?.let(::JsonPrimitive) ?: JsonNull)
                            put("modelFamily", modelFamily?.let(::JsonPrimitive) ?: JsonNull)
                            put("warm", row.warm?.let(::JsonPrimitive) ?: JsonNull)
                            put("samples", row.count)
                            put("observedSamples", row.observedSamples)
                            put("evictedSamples", row.observedSamples - row.count)
                            put("p50Ms", row.p50Ms)
                            put("p95Ms", row.p95Ms)
                        }
                    )
                }
            }
        )
        put(
            "latestSynthesis",
            synthesis?.let { sample ->
                buildJsonObject {
                    val sdk = streamingExecution(sample.executionProvider)
                    val nativeThreads = sample.executionProvider in NATIVE_THREAD_PROVIDERS
                    put("observedProvider", sample.executionProvider.takeIf { it in OBSERVED_PROVIDERS }?.let(::JsonPrimitive) ?: JsonNull)
                    val modelFamily = sdk?.first ?: "PORTUGUESE".takeIf { sample.executionProvider == "tiny-voca-portuguese-cpu" }
                    put("modelFamily", modelFamily?.let(::JsonPrimitive) ?: JsonNull)
                    put("requestedDelegate", sdk?.second?.let(::JsonPrimitive) ?: JsonNull)
                    put("route", sample.route.takeIf { it in setOf("speaker", "earpiece", "bluetooth", "usb", "wired", "other") }?.let(::JsonPrimitive) ?: JsonNull)
                    put("clockBasis", sample.clockBasis.takeIf { it in setOf("audio_timestamp", "playback_head") }?.let(::JsonPrimitive) ?: JsonNull)
                    put("warm", sample.warm)
                    put("synthesisMs", sample.synthesisMs)
                    put("generatedAudioMs", sample.generatedAudioMs)
                    put("bufferedAudioMs", sample.bufferedAudioMs)
                    put("threads", sample.threads.takeIf { nativeThreads }?.let(::JsonPrimitive) ?: JsonNull)
                    put(
                        "threadsScope",
                        when {
                            nativeThreads -> "configured_native_cpu_threads"
                            sdk != null -> "not_exposed_by_sdk"
                            sample.executionProvider == "gateway-cuda" -> "managed_by_gateway"
                            else -> "unknown"
                        }
                    )
                    put("underruns", sample.underruns)
                    put("captionOffsetMs", sample.captionOffsetMs)
                    put(
                        "captionHealth",
                        sample.captionHealth?.let { health ->
                            buildJsonObject {
                                put("scope", "CURRENT_PLAYBACK_AND_OUTPUT_ROUTE")
                                put("measurement", "CUE_DELIVERY_NOT_ACOUSTIC_BOUNDARY_ACCURACY")
                                put("denominator", "RETAINED_DISTINCT_ANALYZED_WORD_CUES_NOT_ALL_SPOKEN_WORDS")
                                put("routeEpoch", health.routeEpoch)
                                put("alignmentRequested", health.alignmentRequested)
                                put("alignmentStatus", health.alignmentStatus?.name?.let(::JsonPrimitive) ?: JsonNull)
                                put("analyzedWords", health.analyzedWords)
                                put("beforeOnsetWords", health.beforeOnsetWords)
                                put("duringWordWords", health.duringWordWords)
                                put("expiredWords", health.expiredWords)
                                put("presentedAlignedWords", health.presentedAlignedWords)
                                put("presentedNativeSpans", health.presentedNativeSpans)
                                put("presentedEstimatedSpans", health.presentedEstimatedSpans)
                                put("presentedPhraseSpans", health.presentedPhraseSpans)
                                put("observationsLimited", health.observationsLimited)
                                put(
                                    "nativeWork",
                                    health.work?.let { work ->
                                        buildJsonObject {
                                            put("phase", work.phase.name)
                                            put("pendingWindows", work.pendingWindows)
                                            put("nativeInFlight", work.nativeInFlight)
                                            put("cancellationRequested", work.cancellationRequested)
                                            put("inferenceCancellationSupported", work.inferenceCancellationSupported?.let(::JsonPrimitive) ?: JsonNull)
                                        }
                                    } ?: JsonNull
                                )
                                put("acousticAccuracy", JsonNull)
                            }
                        } ?: JsonNull
                    )
                    put("bufferReserveMs", sample.bufferMs)
                    put("productionRatio", sample.productionRatio?.takeIf { it.isFinite() && it >= 0 }?.let(::JsonPrimitive) ?: JsonNull)
                    put("firstAudioMs", sample.firstAudioMs?.let(::JsonPrimitive) ?: JsonNull)
                    put("firstAudioScope", "playback_operation_start_to_first_observed_presented_audio")
                    put("cancellationMs", sample.cancellationMs?.let(::JsonPrimitive) ?: JsonNull)
                    put(
                        "executionEvidence",
                        sample.executionEvidence?.let(::performanceExecutionJson) ?: JsonNull
                    )
                }
            } ?: JsonNull
        )
    }
    return document
}

private val MODEL_FAMILIES = setOf("MEDIAPIPE", "MEDIAPIPE_KOKORO", "MEDIAPIPE_PHONON", "MEDIAPIPE_POCKET", "COMPILED_POCKET", "PORTUGUESE")
private val NATIVE_THREAD_PROVIDERS = setOf("cpu", "qnn-gpu", "qnn-htp", "tiny-voca-portuguese-cpu")
private val OBSERVED_PROVIDERS = NATIVE_THREAD_PROVIDERS + "gateway-cuda"

private fun streamingExecution(provider: String): Pair<String, String>? = when (provider) {
    "mediapipe-kokoro-cpu-requested" -> "MEDIAPIPE_KOKORO" to "CPU"
    "mediapipe-kokoro-gpu-requested" -> "MEDIAPIPE_KOKORO" to "GPU"
    "mediapipe-kokoro-npu-requested" -> "MEDIAPIPE_KOKORO" to "NPU"
    "mediapipe-phonon-cpu-requested" -> "MEDIAPIPE_PHONON" to "CPU"
    "mediapipe-pocket-cpu-requested", "mediapipe-pocket-multilingual-cpu-requested" -> "MEDIAPIPE_POCKET" to "CPU"
    "litert-compiled-pocket-gpu-requested" -> "COMPILED_POCKET" to "GPU"
    "litert-compiled-pocket-npu-requested" -> "COMPILED_POCKET" to "NPU"
    else -> null
}

private fun performanceExecutionJson(evidence: VoiceSpeechExecutionEvidence) = buildJsonObject {
    fun number(name: String, value: Long?, maximum: Long = Long.MAX_VALUE) {
        put(name, value?.takeIf { it in 0..maximum }?.let(::JsonPrimitive) ?: JsonNull)
    }
    fun flag(name: String, value: Boolean?) {
        put(name, value?.let(::JsonPrimitive) ?: JsonNull)
    }
    fun amplitude(name: String, value: Double?) {
        put(name, value?.takeIf { it.isFinite() && it in 0.0..1_000_000.0 }?.let(::JsonPrimitive) ?: JsonNull)
    }
    val profiled = evidence.profileAvailable == true
    put("selectedBackend", evidence.selectedBackend.name)
    put("effectiveProvider", evidence.effectiveProvider.takeIf { it in OBSERVED_PROVIDERS }?.let(::JsonPrimitive) ?: JsonNull)
    put("stage", evidence.stage.name)
    put("failure", evidence.failure?.name?.let(::JsonPrimitive) ?: JsonNull)
    put("audioTimingValidated", evidence.verifiedAudio)
    flag("profileAvailable", evidence.profileAvailable)
    put(
        "profileScope",
        when (evidence.profileAvailable) {
            true -> "first_inference_of_exact_graph_shape"
            false -> "not_collected"
            null -> "unknown"
        }
    )
    number("profileId", evidence.profileId?.takeIf { profiled && it > 0 })
    flag("profileReused", evidence.profileReused?.takeIf { profiled })
    number("acceleratorKernelEvents", evidence.acceleratorKernels.toLong().takeIf { profiled })
    number("cpuKernelEvents", evidence.cpuKernels.toLong().takeIf { profiled })
    number("acceleratorMicros", evidence.acceleratorMicros.takeIf { profiled }, 3_600_000_000)
    number("cpuMicros", evidence.cpuMicros.takeIf { profiled }, 3_600_000_000)
    put("prepareScope", "initial_prepare_of_exact_graph_shape")
    number("prepareMs", evidence.prepareMs, 3_600_000)
    number("currentPrepareMs", evidence.currentPrepareMs, 3_600_000)
    number("synthesisMs", evidence.synthesisMs, 3_600_000)
    number("tokenCount", evidence.tokenCount.toLong(), 511)
    flag("graphPreparedThisCall", evidence.graphPreparedThisCall)
    flag("cacheHit", evidence.cacheHit)
    number("cachedShapeCount", evidence.cachedShapeCount?.toLong(), 32)
    number("cacheLimit", evidence.cacheLimit?.toLong(), 32)
    number("cacheEstimatedBytes", evidence.cacheEstimatedBytes, 16L * 1024 * 1024 * 1024)
    number("cacheBudgetBytes", evidence.cacheBudgetBytes, 16L * 1024 * 1024 * 1024)
    number("activeShapeEstimatedBytes", evidence.activeShapeEstimatedBytes, 16L * 1024 * 1024 * 1024)
    number("availableMemoryBytes", evidence.availableMemoryBytes, 256L * 1024 * 1024 * 1024)
    put("cacheAdmission", safeSpeechCacheAdmission(evidence.cacheAdmission)?.let(::JsonPrimitive) ?: JsonNull)
    put("graphPreparationSource", safeSpeechGraphPreparation(evidence.graphPreparationSource)?.let(::JsonPrimitive) ?: JsonNull)
    put("contextCacheStatus", safeSpeechContextCacheStatus(evidence.contextCacheStatus)?.let(::JsonPrimitive) ?: JsonNull)
    number("contextLoadMs", evidence.contextLoadMs, 3_600_000)
    number("contextStoreMs", evidence.contextStoreMs, 3_600_000)
    number("contextBytes", evidence.contextBytes, 512L * 1024 * 1024)
    number("contextCacheEvictions", evidence.contextCacheEvictions)
    flag("contextFallback", evidence.contextFallback)
    put("htpPerformanceMode", safeSpeechHtpPerformanceMode(evidence.htpPerformanceMode)?.let(::JsonPrimitive) ?: JsonNull)
    flag("audioMeasurementAvailable", evidence.audioMeasurementAvailable)
    val measured = evidence.audioMeasurementAvailable == true
    flag("audioFinite", evidence.audioFinite.takeIf { measured })
    amplitude("audioRms", evidence.audioRms.takeIf { measured })
    amplitude("audioPeak", evidence.audioPeak.takeIf { measured })
    number("clippedSamples", evidence.clippedSamples.takeIf { measured }, 720_000)
    number("nonSilentSamples", evidence.nonSilentSamples.takeIf { measured }, 720_000)
    put("validationReason", safeSpeechValidationReason(evidence.validationReason)?.let(::JsonPrimitive) ?: JsonNull)
    number("outputTensorCount", evidence.outputTensorCount)
    number("outputFrames", evidence.outputFrames)
    number("outputElementType", evidence.outputElementType, 255)
    number("outputRank", evidence.outputRank, 64)
    number("durationCount", evidence.durationCount)
    number("durationElementType", evidence.durationElementType, 255)
    number("durationRank", evidence.durationRank, 64)
    flag("durationStatsAvailable", evidence.durationStatsAvailable)
    val durationMeasured = evidence.durationStatsAvailable == true
    flag("durationSumOverflow", evidence.durationSumOverflow.takeIf { durationMeasured })
    // Signed durations are useful evidence for TOKEN_DURATION_INVALID; never coerce them to zero.
    put("durationSum", evidence.durationSum?.takeIf { durationMeasured && evidence.durationSumOverflow != true }?.let(::JsonPrimitive) ?: JsonNull)
    put("durationMin", evidence.durationMin?.takeIf { durationMeasured }?.let(::JsonPrimitive) ?: JsonNull)
    put("durationMax", evidence.durationMax?.takeIf { durationMeasured }?.let(::JsonPrimitive) ?: JsonNull)
}
