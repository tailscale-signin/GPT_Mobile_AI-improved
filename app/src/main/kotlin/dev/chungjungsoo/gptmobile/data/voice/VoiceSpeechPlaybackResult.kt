package dev.chungjungsoo.gptmobile.data.voice

private val OUTPUT_ROUTE_IDENTITY = Regex("(speaker|earpiece|bluetooth|usb|wired|other):[a-f0-9]{32}")
internal fun isVoiceOutputRouteIdentity(value: String): Boolean = value.matches(OUTPUT_ROUTE_IDENTITY)
internal val VOICE_CAPTION_ALIGNMENT_STATUSES = setOf("DISABLED", "PACK_UNAVAILABLE", "ALIGNED", "PHRASE_TIMING", "TEXT_MISMATCH", "INVALID_TIMING", "AUDIO_LIMIT", "TEXT_LIMIT", "NATIVE_ERROR", "UNSUPPORTED_LANGUAGE", "UNSUPPORTED_TEXT", "ACOUSTIC_REJECTION", "MEMORY_NOT_ADMITTED", "BACKLOG")
internal const val MAX_CAPTION_ALIGNMENT_ATTEMPTS = 128
private val CAPTION_ALIGNMENT_IMPLEMENTATION = Regex("[A-Za-z0-9_.:+-]{1,160}")
private val CAPTION_ALIGNMENT_MODEL = Regex("[a-f0-9]{64}")
private val CAPTION_ALIGNMENT_LANGUAGE = Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}")
internal fun isValidVoiceCaptionAlignmentEvidence(value: VoiceCaptionAlignmentEvidence): Boolean =
    value.attemptId > 0 &&
        value.implementationId.matches(CAPTION_ALIGNMENT_IMPLEMENTATION) &&
        value.modelSha256.matches(CAPTION_ALIGNMENT_MODEL) &&
        (value.languageTag == null || value.languageTag.matches(CAPTION_ALIGNMENT_LANGUAGE)) &&
        (value.capability == null || value.capability in setOf("COMPLETE_WINDOW", "OPEN_PREFIX")) &&
        value.status in VOICE_CAPTION_ALIGNMENT_STATUSES &&
        value.alignedWords in 0..VoiceSpeechCaptionManifest.MAX_WORDS &&
        value.fallbackSegments in 0..VoiceSpeechCaptionManifest.MAX_WORDS &&
        value.elapsedMs in 0L..3_600_000L

internal enum class VoiceSpeechPlaybackState { COMPLETE, FAILED, UNSUPPORTED, CANCELLED }

internal data class VoiceSpeechPlaybackChunk(
    val index: Int,
    val completedAtMs: Long,
    val generationMs: Long,
    val audioMs: Long,
    val inputBytes: Int?,
    val inputSha256: String?,
    val effectiveProvider: String?,
    val verifiedAudio: Boolean,
    val acceleratorKernels: Int?,
    val cpuKernels: Int?,
    val observation: VoiceSpeechBenchmarkFailureObservation?,
    val audioObservation: VoiceSpeechAudioObservation? = null,
    val join: VoiceSpeechPhraseJoin? = null
)

internal data class VoiceSpeechReserveObservation(val phase: String, val elapsedMs: Long, val targetMs: Long, val acceptedMs: Long, val exitReason: String, val startMs: Long? = null, val endMs: Long? = null)
internal data class VoiceSpeechCalibrationObservation(val route: String, val offsetMs: Int, val routeEpoch: Long)
internal data class VoiceSpeechProgressObservation(val stage: VoiceSpeechStage, val attemptId: Long, val stageSequence: Long, val stageElapsedMs: Long, val attemptElapsedMs: Long, val cancellationRequested: Boolean, val active: Boolean = true)

/** Fixed-fixture observations. An unmeasured value is never evidence of zero cost or successful execution. */
internal data class VoiceSpeechPlaybackResult(
    val requestedBackend: VoiceSpeechBackend,
    val state: VoiceSpeechPlaybackState,
    val firstPcmMs: Long? = null,
    val firstQueuedPcmMs: Long? = null,
    val firstPresentedAudioMs: Long? = null,
    val elapsedMs: Long = 0,
    val totalSynthesisMs: Long = 0,
    val totalAudioMs: Long = 0,
    val chunks: Int = 0,
    val underruns: Int? = null,
    val bufferRestarts: Int = 0,
    val longestRefillMs: Long = 0,
    val cancellationMs: Long? = null,
    val captionObservations: Int = 0,
    val captionClockRegressions: Int = 0,
    val captionTimingViolations: Int = 0,
    val clockBasis: String? = null,
    val route: String? = null,
    val effectiveProvider: String? = null,
    val acceleratorExecutionObserved: Boolean = false,
    val thermalBefore: Int? = null,
    val thermalAfter: Int? = null,
    val failure: VoiceSpeechFailureCode? = null,
    val failureStage: VoiceSpeechStage? = null,
    val validatedChunks: Int = 0,
    val captionWordsExpected: Int = 0,
    val captionWordsObserved: Int = 0,
    val protocolVersion: Int = 0,
    val scenario: VoiceSpeechPlaybackScenario = VoiceSpeechPlaybackScenario.COLD_START,
    val repeat: Int = 0,
    val warmup: Boolean = false,
    val expectedResident: Boolean = false,
    val engineReused: Boolean? = null,
    val fixtureHash: String? = null,
    val manifestWordsExpected: Int? = null,
    val manifestWordsPrepared: Int? = null,
    val manifestWordsObserved: Int? = null,
    val unexpectedCaptionWords: Int? = null,
    val firstAudioTrackWriteMs: Long? = null,
    val trackPlayRequestedMs: Long? = null,
    val sessionPrepareMs: Long? = null,
    val requestedThreads: Int? = null,
    val effectiveThreads: Int? = null,
    val activePlaybackUnderruns: Int? = null,
    val startupUnderruns: Int? = null,
    val drainUnderruns: Int? = null,
    val chunkRecords: List<VoiceSpeechPlaybackChunk> = emptyList(),
    val reserves: List<VoiceSpeechReserveObservation> = emptyList(),
    val calibrations: List<VoiceSpeechCalibrationObservation> = emptyList(),
    val progress: List<VoiceSpeechProgressObservation> = emptyList(),
    val pipelineFailureCode: String? = null,
    val nativeCode: Int? = null,
    val failedChunk: Int? = null,
    val failedInputBytes: Int? = null,
    val failedInputByteLimit: Int? = null,
    val failedTokenCount: Int? = null,
    val failedTokenLimit: Int? = null,
    val failedRequestedProvider: String? = null,
    val failedEffectiveProvider: String? = null,
    val failedDiscoverySummary: String? = null,
    val failedAttemptMs: Long? = null,
    val failureObservation: VoiceSpeechBenchmarkFailureObservation? = null,
    val cancellationTarget: VoiceSpeechCancellationTarget? = null,
    val cancellationTargetReached: Boolean? = null,
    val cleanupState: String = "NOT_OBSERVED",
    val arrivalIntervalMs: Long = 0,
    val underrunsByPhase: Map<String, Int> = emptyMap(),
    val preparationPhases: Map<String, Long> = emptyMap(),
    val timeoutLimitMs: Long? = null,
    val timeoutElapsedMs: Long? = null,
    val timeoutScope: String? = null,
    val streamedAudioValidated: Boolean? = null,
    val requestedDelegate: String? = null,
    val observedProviderStatus: String? = null,
    val engineStreamCalls: Int? = null,
    val engineStreamWallMs: Long? = null,
    val omittedPcmRecords: Int = 0,
    val sustainedTargetAudioMs: Long? = null,
    val sustainedObservedAudioMs: Long? = null,
    val sustainedWallElapsedMs: Long? = null,
    val sustainedWallDeadlineMs: Long? = null,
    val sustainedCompletedRepeats: Int? = null,
    val sustainedQualification: String? = null,
    val renderedManifestWords: Int? = null,
    val nativeRetirementMs: Long? = null,
    val stopOrigin: VoiceSpeechStopOrigin? = null,
    val sdkCancelToReadReturnMs: Long? = null,
    val prewarmMode: VoiceSpeechPrewarmMode? = null,
    val prewarmCompleted: Boolean? = null,
    val prewarmElapsedMs: Long? = null,
    val recoveryAfter: VoiceSpeechCancellationTarget? = null,
    // Legacy storage name: engine callback PCM; configuration.pcmProcessingId identifies processing.
    val sdkPcm: VoicePcmSignal? = null,
    val cacheDirectoryPresent: Boolean? = null,
    val cacheDirectoriesEvicted: Int? = null,
    val firstSdkPcmAfterStreamStartMs: Long? = null,
    val captionNativeTimingWords: Int? = null,
    val captionEstimatedTimingWords: Int? = null,
    val captionAsrAlignmentTimingWords: Int? = null,
    val captionTimingRevisions: Int? = null,
    val outputRouteIdentity: String? = null,
    val outputRouteIdentityChanges: Int? = null,
    val captionAlignmentStatuses: Set<String> = emptySet(),
    val captionSynthesisSegmentCues: Int? = null,
    val captionForcedAlignmentTimingWords: Int? = null,
    val captionAlignmentEvidence: List<VoiceCaptionAlignmentEvidence> = emptyList(),
    val captionAlignmentEvidenceTruncated: Boolean = false,
    val captionSync: VoiceCaptionSyncMetrics? = null
) {
    val captionManifestValid: Boolean
        get() = protocolVersion == VoiceSpeechPlaybackProtocol.VERSION &&
            manifestWordsExpected?.let { it > 0 && manifestWordsPrepared == it && manifestWordsObserved == it } == true &&
            renderedManifestWords?.let { it > 0 } == true &&
            unexpectedCaptionWords == 0 &&
            (captionSynthesisSegmentCues ?: 0) == 0 &&
            captionClockRegressions == 0 &&
            captionTimingViolations == 0

    val executionVerified: Boolean get() = chunks > 0 &&
        validatedChunks == chunks &&
        effectiveProvider == VoiceSpeechBenchmarkBackendResult.provider(requestedBackend) &&
        (requestedBackend == VoiceSpeechBackend.CPU || acceleratorExecutionObserved)

    val synthesisRealTimeFactor: Double? get() = (totalSynthesisMs.toDouble() / totalAudioMs).takeIf { totalAudioMs > 0 && chunks > 0 && it.isFinite() }

    val streamingStructureVerified: Boolean get() = requestedBackend.isStreamingLocal &&
        requestedSpeechDelegate(requestedBackend) != "UNSUPPORTED" &&
        requestedDelegate == requestedSpeechDelegate(requestedBackend) &&
        observedProviderStatus == "NOT_EXPOSED_BY_SDK" &&
        streamedAudioValidated == true &&
        (engineStreamCalls ?: 0) > 0 &&
        chunks > 0 &&
        totalAudioMs > 0

    /** Completion and interactive suitability are independent verdicts. Targets are product budgets, not acoustic claims. */
    val quality: VoiceSpeechPlaybackQuality
        get() = when {
            protocolVersion != VoiceSpeechPlaybackProtocol.VERSION -> VoiceSpeechPlaybackQuality.UNASSESSED
            cancellationTarget != null && cancellationTargetReached != true -> VoiceSpeechPlaybackQuality.CANCELLATION_TARGET_NOT_REACHED
            cancellationTarget != null && cleanupState != "RETIRED" -> VoiceSpeechPlaybackQuality.INCOMPLETE
            cancellationTarget != null && state == VoiceSpeechPlaybackState.CANCELLED && failure == null && cancellationMs?.let { it <= VoiceSpeechPlaybackProtocol.CANCELLATION_TARGET_MS } == true -> VoiceSpeechPlaybackQuality.CANCELLATION_VALIDATED
            state == VoiceSpeechPlaybackState.FAILED || state == VoiceSpeechPlaybackState.UNSUPPORTED -> VoiceSpeechPlaybackQuality.FAILED
            state != VoiceSpeechPlaybackState.COMPLETE || !(executionVerified || streamingStructureVerified) || !captionManifestValid || firstPresentedAudioMs == null || cleanupState != "RETIRED" -> VoiceSpeechPlaybackQuality.INCOMPLETE
            scenario == VoiceSpeechPlaybackScenario.SUSTAINED && sustainedQualification !in setOf("IN_PROGRESS", "TARGET_REACHED") -> VoiceSpeechPlaybackQuality.INCOMPLETE
            thermalBefore !in 0..1 || thermalAfter !in 0..1 -> VoiceSpeechPlaybackQuality.THERMAL_LIMITED
            bufferRestarts > 0 || (activePlaybackUnderruns ?: 0) > 0 -> VoiceSpeechPlaybackQuality.COMPLETE_WITH_STALLS
            firstPresentedAudioMs > VoiceSpeechPlaybackProtocol.FIRST_AUDIO_TARGET_MS -> VoiceSpeechPlaybackQuality.SLOW_START
            expectedResident && engineReused != true -> VoiceSpeechPlaybackQuality.INCOMPLETE
            activePlaybackUnderruns == null -> VoiceSpeechPlaybackQuality.INCOMPLETE
            streamingStructureVerified -> VoiceSpeechPlaybackQuality.STREAMING_PLAYBACK_OBSERVED
            else -> VoiceSpeechPlaybackQuality.PLAYBACK_VALIDATED
        }
}

/** Optional numeric observer. No transcript, PCM, raw device identity or credentials cross this boundary. */
internal interface VoicePlaybackMeasurementObserver {
    /** Each production reply captures its observer once, before any asynchronous work starts. */
    fun forPlayback(): VoicePlaybackMeasurementObserver = this
    fun pcmReady(synthesisMs: Long, audioFrames: Int, sampleRate: Int, evidence: VoiceSpeechExecutionEvidence?) = Unit
    fun phraseJoin(join: VoiceSpeechPhraseJoin) = Unit
    fun refillAt(frame: Long, elapsedMs: Long) = Unit
    fun pcmQueued() = Unit
    fun captionsPrepared(segment: Int, ranges: List<IntRange>) = Unit
    fun outputRouteIdentity(identity: String?) = Unit
    fun firstPresented(clockBasis: String, route: String) = Unit
    fun terminal(underruns: Int?, bufferRestarts: Int, longestRefillMs: Long, clockBasis: String, route: String) = Unit
    fun captionClockCrossed(segment: Int, range: IntRange) = Unit
    fun captionTimingObserved(segment: Int, range: IntRange, provenance: VoiceWordCueProvenance, revision: Int = 0) = Unit
    fun captionAlignmentObserved(evidence: VoiceCaptionAlignmentEvidence) = Unit
    fun captionSyncObserved(evidence: VoiceCaptionSyncMetrics) = Unit
    fun firstAudioTrackWrite() = Unit
    fun trackPlayRequested() = Unit
    fun reserveCompleted(phase: String, elapsedMs: Long, targetMs: Long, acceptedMs: Long, exitReason: String) = Unit
    fun underrunObserved(delta: Int, phase: String) = Unit
    fun calibration(route: String, offsetMs: Int, routeEpoch: Long) = Unit
    fun nativePreparation(elapsedMs: Long, requestedThreads: Int, effectiveThreads: Int) = Unit
    fun engineReady(reused: Boolean) = Unit
    fun preparationPhase(stage: String, elapsedMs: Long) = Unit
    fun executionProgress(progress: VoiceSpeechProgress) = Unit
}

/** A new reply captures the current receipt; delayed callbacks keep their previous receipt. */
internal class VoiceSpeechPlaybackMeasurementRelay : VoicePlaybackMeasurementObserver {
    @Volatile var current: VoiceSpeechPlaybackMeasurement? = null
    override fun forPlayback(): VoicePlaybackMeasurementObserver = current ?: Empty

    private object Empty : VoicePlaybackMeasurementObserver
}

/** Native, output and main-thread caption callbacks share one bounded receipt. */
internal class VoiceSpeechPlaybackMeasurement(
    private val backend: VoiceSpeechBackend,
    private val thermalBefore: Int?,
    private val plan: VoiceSpeechPlaybackPlan? = null,
    private val nanoTime: () -> Long = System::nanoTime
) : VoicePlaybackMeasurementObserver {
    private val started = nanoTime()
    private val captionAlignmentStatuses = linkedSetOf<String>()
    private val captionAlignmentAttempts = linkedMapOf<Long, VoiceCaptionAlignmentEvidence>()
    private var captionAlignmentEvidenceTruncated = false
    private var captionSync: VoiceCaptionSyncMetrics? = null
    private var firstPcm: Long? = null
    private var firstQueued: Long? = null
    private var firstPresented: Long? = null
    private var firstWrite: Long? = null
    private var playRequested: Long? = null
    private var prepareMs: Long? = null
    private var requestedThreads: Int? = null
    private var effectiveThreads: Int? = null
    private var reused: Boolean? = null
    private var synthesis = 0L
    private var audioMs = 0L
    private var streamingFrames = 0L
    private var omittedPcmRecords = 0
    private var chunks = 0
    private var validatedChunks = 0
    private var underruns: Int? = null
    private var activeUnderruns: Int? = null
    private var startupUnderruns: Int? = null
    private var drainUnderruns: Int? = null
    private var restarts = 0
    private var refill = 0L
    private var clock: String? = null
    private var route: String? = null
    private var outputRouteIdentity: String? = null
    private var outputRouteIdentityChanges = 0
    private var outputRouteObserved = false
    private var provider: String? = null
    private var accelerated = false
    private var captions = 0
    private var regressions = 0
    private var violations = 0
    private var lastCaptionFrame: Long? = null
    private var lastCaptionTiming: VoiceCaptionTiming? = null
    private var cancellationRequested: Long? = null
    private var cancellationTargetReached: Boolean? = null
    private var stoppedAt: Long? = null
    private var currentStage: VoiceSpeechStage? = null
    private var modelPreparationActive = false
    private var preparationAttemptStarted: Long? = null
    private var attemptStarted: Long? = null
    private var attemptBytes: Int? = null
    private var attemptHash: String? = null
    private var pendingJoin: VoiceSpeechPhraseJoin? = null
    private var attemptAudio: VoiceSpeechAudioObservation? = null
    private val expectedWords = mutableSetOf<VoiceSpeechCaptionSpan>()
    private val observedWords = mutableSetOf<VoiceSpeechCaptionSpan>()
    private val timingWords = mutableMapOf<VoiceSpeechCaptionSpan, Pair<VoiceWordCueProvenance, Int>>()
    private val synthesisSegmentSpans = mutableSetOf<VoiceSpeechCaptionSpan>()
    private var timingRevisions = 0
    private val chunkRecords = mutableListOf<VoiceSpeechPlaybackChunk>()
    private val reserves = mutableListOf<VoiceSpeechReserveObservation>()
    private val calibrations = mutableListOf<VoiceSpeechCalibrationObservation>()
    private val progress = mutableListOf<VoiceSpeechProgressObservation>()
    private val phaseUnderruns = linkedMapOf<String, Int>()
    private val preparationPhases = linkedMapOf<String, Long>()
    private var capturedFailure: VoiceSpeechPlaybackFailureEvidence? = null

    @Synchronized fun preparationStarted() {
        if (stoppedAt == null) {
            modelPreparationActive = true
            currentStage = VoiceSpeechStage.PREPARING
            preparationAttemptStarted = elapsed()
        }
    }

    @Synchronized fun attemptStarted(text: String) {
        if (stoppedAt != null) return
        modelPreparationActive = false
        currentStage = VoiceSpeechStage.FRONTEND
        attemptStarted = elapsed()
        attemptBytes = text.toByteArray(Charsets.UTF_8).size
        attemptHash = VoiceSpeechWorkload.digest(text)
        attemptAudio = null
    }

    /** The complete input is not yet known; do not label the first delta as the whole attempt. */
    @Synchronized fun incrementalAttemptStarted() {
        if (stoppedAt != null) return
        modelPreparationActive = false
        currentStage = VoiceSpeechStage.FRONTEND
        attemptStarted = elapsed()
        attemptBytes = null
        attemptHash = null
        attemptAudio = null
    }

    /** Called only by the fixed-fixture benchmark engine, before optional playback trimming. */
    @Synchronized fun audioGenerated(observation: VoiceSpeechAudioObservation) {
        if (stoppedAt != null) return
        require(observation.valid && observation.inputSha256 == attemptHash && observation.inputBytes == attemptBytes)
        attemptAudio = observation
    }

    @Synchronized fun nativeFailure(error: Throwable, deviceKey: String, modelSha256: String = KokoroModelPack.MODEL_SHA256) {
        if (stoppedAt != null) return
        modelPreparationActive = false
        if (generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(12).any { it is java.util.concurrent.CancellationException }) return
        if (capturedFailure == null) capturedFailure = speechPlaybackFailureEvidence(error, backend, deviceKey, modelSha256)
    }

    @Synchronized fun reached(target: VoiceSpeechCancellationTarget): Boolean = when (target) {
        VoiceSpeechCancellationTarget.PREPARATION -> currentStage == VoiceSpeechStage.PREPARING
        VoiceSpeechCancellationTarget.INFERENCE -> currentStage == VoiceSpeechStage.SYNTHESIS
        VoiceSpeechCancellationTarget.SDK_STREAM_CALL -> currentStage == VoiceSpeechStage.SDK_STREAM_CALL
        VoiceSpeechCancellationTarget.PLAYBACK -> firstPresented != null
    }

    /** Native stage admission needs a fresh active snapshot; model opening and audio presentation are observed separately. */
    @Synchronized fun reached(target: VoiceSpeechCancellationTarget, currentProgress: VoiceSpeechProgress?): Boolean {
        currentProgress?.let(::executionProgress)
        if (stoppedAt != null) return false
        val activeStage = currentProgress?.takeIf { it.active }?.stage
        return when (target) {
            VoiceSpeechCancellationTarget.PREPARATION -> modelPreparationActive || activeStage == VoiceSpeechStage.PREPARING
            VoiceSpeechCancellationTarget.INFERENCE -> activeStage == VoiceSpeechStage.SYNTHESIS
            VoiceSpeechCancellationTarget.SDK_STREAM_CALL -> activeStage == VoiceSpeechStage.SDK_STREAM_CALL
            VoiceSpeechCancellationTarget.PLAYBACK -> firstPresented != null
        }
    }

    @Synchronized override fun phraseJoin(join: VoiceSpeechPhraseJoin) {
        if (stoppedAt == null) pendingJoin = join
    }

    @Synchronized override fun refillAt(frame: Long, elapsedMs: Long) {
        // The output writer reports the exact previously drained PCM frame on restart.
        val index = chunkRecords.indexOfLast { it.join?.startFrame == frame }
        if (index < 0) return
        val record = chunkRecords[index]
        val join = requireNotNull(record.join)
        chunkRecords[index] = record.copy(join = join.copy(refillMs = elapsedMs))
    }

    @Synchronized override fun pcmReady(synthesisMs: Long, audioFrames: Int, sampleRate: Int, evidence: VoiceSpeechExecutionEvidence?) {
        if (stoppedAt != null) return
        evidence?.discoverySummary?.takeIf { it.length <= 512 }?.split(';', ',')
            ?.filter { it.substringBefore('=') == "caption_status" }?.map { it.substringAfter('=') }?.distinct()?.singleOrNull()
            ?.takeIf { it in VOICE_CAPTION_ALIGNMENT_STATUSES }?.let(captionAlignmentStatuses::add)
        if (firstPcm == null) firstPcm = elapsed()
        val duration = if (backend.isStreamingLocal && sampleRate == VOICE_PCM_SAMPLE_RATE) {
            val before = streamingFrames * 1_000 / sampleRate
            streamingFrames += audioFrames.coerceAtLeast(0)
            streamingFrames * 1_000 / sampleRate - before
        } else {
            audioFrames.coerceAtLeast(0).toLong() * 1000 / sampleRate.coerceAtLeast(1)
        }
        synthesis += synthesisMs.coerceAtLeast(0)
        audioMs += duration
        chunks++
        provider = evidence?.effectiveProvider?.takeIf { it in PROVIDERS } ?: provider
        accelerated = accelerated || evidence?.let { it.verifiedAudio && it.profileAvailable == true && it.acceleratorKernels > 0 && it.effectiveProvider == VoiceSpeechBenchmarkBackendResult.provider(backend) } == true
        val valid = audioFrames > 0 &&
            sampleRate == 24_000 &&
            evidence?.verifiedAudio == true &&
            evidence.effectiveProvider == VoiceSpeechBenchmarkBackendResult.provider(backend) &&
            (backend == VoiceSpeechBackend.CPU || evidence.profileAvailable == true && evidence.acceleratorKernels > 0)
        if (valid) validatedChunks++
        if (chunkRecords.size < VoiceSpeechPlaybackProtocol.MAX_CHUNKS_PER_SAMPLE) {
            chunkRecords += VoiceSpeechPlaybackChunk(
                chunks - 1, elapsed(), synthesisMs.coerceAtLeast(0), duration, attemptBytes, attemptHash, evidence?.effectiveProvider?.takeIf { it in PROVIDERS }, valid,
                evidence?.acceleratorKernels?.takeIf { evidence.profileAvailable == true }, evidence?.cpuKernels?.takeIf { evidence.profileAvailable == true }, evidence?.let(VoiceSpeechBenchmarkFailureObservation::from),
                attemptAudio, pendingJoin
            )
        } else if (backend.isStreamingLocal) {
            omittedPcmRecords++
        } else {
            violations++
        }
        pendingJoin = null
        attemptStarted = null
        currentStage = VoiceSpeechStage.READY
    }

    @Synchronized override fun pcmQueued() {
        if (stoppedAt == null && firstQueued == null) firstQueued = elapsed()
    }

    @Synchronized override fun firstAudioTrackWrite() {
        if (stoppedAt == null && firstWrite == null) firstWrite = elapsed()
    }

    @Synchronized override fun trackPlayRequested() {
        if (stoppedAt == null && playRequested == null) playRequested = elapsed()
    }

    @Synchronized override fun nativePreparation(elapsedMs: Long, requestedThreads: Int, effectiveThreads: Int) {
        if (stoppedAt != null) return
        prepareMs = elapsedMs.coerceAtLeast(0)
        this.requestedThreads = requestedThreads.takeIf { it in VoiceCpuSchedulingPolicy.supported }
        this.effectiveThreads = effectiveThreads.takeIf { it in VoiceCpuSchedulingPolicy.supported }
    }

    @Synchronized override fun engineReady(reused: Boolean) {
        if (stoppedAt != null) return
        modelPreparationActive = false
        this.reused = reused
        currentStage = VoiceSpeechStage.READY
    }

    @Synchronized override fun executionProgress(progress: VoiceSpeechProgress) {
        if (stoppedAt != null) return
        currentStage = progress.stage.takeIf { progress.active }
        if (this.progress.size < 128 && (this.progress.lastOrNull()?.let { it.attemptId != progress.attemptId || it.stageSequence != progress.stageSequence || it.active != progress.active || progress.attemptElapsedMs - it.attemptElapsedMs >= 1000 } != false)) this.progress += VoiceSpeechProgressObservation(progress.stage, progress.attemptId, progress.stageSequence, progress.stageElapsedMs, progress.attemptElapsedMs, progress.cancellationRequested, progress.active)
    }

    @Synchronized override fun preparationPhase(stage: String, elapsedMs: Long) {
        if (stoppedAt == null && stage in SPEECH_PREPARATION_PHASES) preparationPhases[stage] = elapsedMs.coerceAtLeast(0)
    }

    @Synchronized override fun reserveCompleted(phase: String, elapsedMs: Long, targetMs: Long, acceptedMs: Long, exitReason: String) {
        if (stoppedAt != null || reserves.size >= 128) return
        val end = elapsed()
        val duration = elapsedMs.coerceAtLeast(0)
        reserves += VoiceSpeechReserveObservation(safeCode(phase) ?: "UNKNOWN", duration, targetMs.coerceAtLeast(0), acceptedMs.coerceAtLeast(0), safeCode(exitReason) ?: "UNKNOWN", (end - duration).coerceAtLeast(0), end)
    }

    @Synchronized override fun underrunObserved(delta: Int, phase: String) {
        if (stoppedAt != null) return
        if (phase.lowercase() in setOf("startup", "active", "refill", "draining", "paused", "cancelled")) phaseUnderruns[phase.lowercase()] = (phaseUnderruns[phase.lowercase()] ?: 0) + delta.coerceAtLeast(0)
        when (phase.uppercase()) {
            "STARTUP" -> startupUnderruns = (startupUnderruns ?: 0) + delta.coerceAtLeast(0)
            "ACTIVE", "PLAYBACK", "ACTIVE_PLAYBACK" -> activeUnderruns = (activeUnderruns ?: 0) + delta.coerceAtLeast(0)
            "DRAIN", "DRAINING", "END" -> drainUnderruns = (drainUnderruns ?: 0) + delta.coerceAtLeast(0)
        }
    }

    @Synchronized override fun calibration(route: String, offsetMs: Int, routeEpoch: Long) {
        if (stoppedAt != null || calibrations.size >= 32 || offsetMs !in -2000..2000 || routeEpoch < 0) return
        val value = VoiceSpeechCalibrationObservation(safeRoute(route) ?: "other", offsetMs, routeEpoch)
        if (calibrations.lastOrNull() != value) calibrations += value
    }

    @Synchronized override fun outputRouteIdentity(identity: String?) {
        if (stoppedAt != null) return
        val observed = identity?.takeIf(::isVoiceOutputRouteIdentity)
        if (outputRouteObserved && outputRouteIdentity != observed) {
            outputRouteIdentityChanges = (outputRouteIdentityChanges + 1).coerceAtMost(100_000)
        }
        outputRouteObserved = true
        outputRouteIdentity = observed
    }

    @Synchronized override fun firstPresented(clockBasis: String, route: String) {
        if (stoppedAt != null) return
        if (firstPresented == null) firstPresented = elapsed()
        this.clock = clockBasis.takeIf { it in CLOCKS } ?: this.clock
        this.route = safeRoute(route) ?: this.route
    }

    @Synchronized override fun captionsPrepared(segment: Int, ranges: List<IntRange>) {
        if (stoppedAt != null) return
        for (range in ranges.filterNot { it.isEmpty() }) {
            val span = VoiceSpeechCaptionSpan(segment, range.first, range.last)
            if (span in expectedWords || expectedWords.size < VoiceSpeechCaptionManifest.MAX_WORDS) expectedWords.add(span) else violations++
        }
    }

    @Synchronized override fun captionSyncObserved(evidence: VoiceCaptionSyncMetrics) {
        if (stoppedAt != null || !evidence.valid) return
        captionSync = evidence
    }

    /** Cumulative snapshots are replaced, never summed once per PCM packet or converted into word cues. */
    @Synchronized override fun captionAlignmentObserved(evidence: VoiceCaptionAlignmentEvidence) {
        if (stoppedAt != null || !isValidVoiceCaptionAlignmentEvidence(evidence)) return
        val previous = captionAlignmentAttempts[evidence.attemptId]
        if (previous != null &&
            (
                previous.implementationId != evidence.implementationId ||
                    previous.modelSha256 != evidence.modelSha256 ||
                    previous.languageTag != evidence.languageTag ||
                    previous.capability != evidence.capability ||
                    previous.alignedWords > evidence.alignedWords ||
                    previous.fallbackSegments > evidence.fallbackSegments ||
                    previous.elapsedMs > evidence.elapsedMs
                )
        ) {
            return
        }
        captionAlignmentStatuses.add(evidence.status)
        if (previous == null && captionAlignmentAttempts.size >= MAX_CAPTION_ALIGNMENT_ATTEMPTS) {
            captionAlignmentEvidenceTruncated = true
            return
        }
        captionAlignmentAttempts[evidence.attemptId] = evidence
    }

    @Synchronized override fun captionTimingObserved(segment: Int, range: IntRange, provenance: VoiceWordCueProvenance, revision: Int) {
        if (stoppedAt != null || range.isEmpty()) return
        if (segment < 0 || range.first < 0 || range.last >= 1_000_000 || revision < 0) {
            violations++
            return
        }
        val span = VoiceSpeechCaptionSpan(segment, range.first, range.last)
        val previous = timingWords[span]
        if (previous == null && timingWords.size >= VoiceSpeechCaptionManifest.MAX_WORDS) {
            violations++
            return
        }
        // Pronunciation expansion can map separate generated phrases to one source
        // range. An equal-revision word cue must not erase the other phrase's fallback.
        if (provenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT) synthesisSegmentSpans.add(span)
        if (previous != null) {
            if (revision <= previous.second) return
            if (timingRevisions >= 100_000) {
                violations++
                return
            }
            timingRevisions++
        }
        timingWords[span] = provenance to revision
    }

    private val crossedWords = mutableSetOf<VoiceSpeechCaptionSpan>()

    @Synchronized override fun captionClockCrossed(segment: Int, range: IntRange) {
        if (stoppedAt != null || range.isEmpty()) return
        val span = VoiceSpeechCaptionSpan(segment, range.first, range.last)
        if (span in crossedWords || crossedWords.size < VoiceSpeechCaptionManifest.MAX_WORDS) crossedWords.add(span) else violations++
    }

    @Synchronized fun caption(timing: VoiceCaptionTiming, segment: Int? = null, range: IntRange? = null) {
        if (stoppedAt != null) return
        captions++
        if (lastCaptionFrame?.let { timing.presentedFrame < it } == true &&
            lastCaptionTiming?.let(timing::allowsClockRecoveryAfter) != true
        ) {
            regressions++
        }
        if (timing.wordEndFrame < timing.wordStartFrame || timing.presentedFrame > timing.bufferedEndFrame) violations++
        lastCaptionFrame = timing.presentedFrame
        lastCaptionTiming = timing
        // Phrase/static/reacquiring snapshots are presentation updates, not
        // evidence that a source word was heard or highlighted at its onset.
        if (timing.captionSyncPrecision != null && !timing.showsSpokenWord()) return
        if (segment != null && range != null && !range.isEmpty()) {
            val span = VoiceSpeechCaptionSpan(segment, range.first, range.last)
            if (timing.cueProvenance == VoiceWordCueProvenance.SYNTHESIS_SEGMENT) {
                captionTimingObserved(segment, range, timing.cueProvenance)
            }
            if (span in observedWords || observedWords.size < VoiceSpeechCaptionManifest.MAX_WORDS) observedWords.add(span) else violations++
        }
    }

    private var stopOrigin: VoiceSpeechStopOrigin? = null
    private var cacheDirectoryPresent: Boolean? = null
    private var cacheDirectoriesEvicted: Int? = null

    @Synchronized fun cacheObserved(present: Boolean, evicted: Int) {
        if (stoppedAt == null) {
            cacheDirectoryPresent = present
            cacheDirectoriesEvicted = evicted
        }
    }

    @Synchronized fun cancelRequested(targetReached: Boolean? = null, origin: VoiceSpeechStopOrigin? = null) {
        if (stoppedAt != null) return
        if (cancellationRequested == null) {
            cancellationRequested = elapsed()
            stopOrigin = origin
        }
        cancellationTargetReached = targetReached ?: cancellationTargetReached
    }

    @Synchronized fun stopToRetiredMs(retiredAt: Long?): Long? = retiredAt?.let { end ->
        cancellationRequested?.let { requested -> ((end - started).coerceAtLeast(0) / 1_000_000 - requested).coerceAtLeast(0) }
    }

    @Synchronized override fun terminal(underruns: Int?, bufferRestarts: Int, longestRefillMs: Long, clockBasis: String, route: String) {
        if (stoppedAt != null) return
        this.underruns = underruns?.coerceAtLeast(0)
        restarts = bufferRestarts.coerceAtLeast(0)
        refill = longestRefillMs.coerceAtLeast(0)
        clock = clockBasis.takeIf { it in CLOCKS } ?: clock
        this.route = safeRoute(route) ?: this.route
        stoppedAt = elapsed()
    }

    @Synchronized fun result(state: VoiceSpeechPlaybackState, thermalAfter: Int?, failure: VoiceSpeechFailureCode? = null, stage: VoiceSpeechStage? = null, pipelineFailureCode: String? = null, failureEvidence: VoiceSpeechPlaybackFailureEvidence? = null): VoiceSpeechPlaybackResult {
        val ended = stoppedAt ?: elapsed()
        // The factory can retain a typed native cause before a later pipeline wrapper loses it.
        val native = listOfNotNull(failureEvidence, capturedFailure).maxByOrNull {
            (if (it.classification.nativeCode != null) 4 else 0) + (if (it.classification.stage != null) 2 else 0) + (if (it.observation != null) 1 else 0)
        }
        val manifest = plan?.manifest
        // A whole synthesized phrase can share a lexical range with a one-word fixture.
        // Its PCM interval still does not establish a word boundary or word coverage.
        val segmentRanges = synthesisSegmentSpans.groupBy { it.segment }
        fun wordOnly(span: VoiceSpeechCaptionSpan) = segmentRanges[span.segment].orEmpty().none { it.first <= span.last && span.first <= it.last }
        val wordTimings = timingWords.filterKeys(::wordOnly)
        val preparedWordSpans = expectedWords.filterTo(mutableSetOf(), ::wordOnly)
        val observedWordSpans = observedWords.filterTo(mutableSetOf(), ::wordOnly)
        val crossedWordSpans = crossedWords.filterTo(mutableSetOf(), ::wordOnly)
        return VoiceSpeechPlaybackResult(
            requestedBackend = backend, state = state, firstPcmMs = firstPcm, firstQueuedPcmMs = firstQueued, firstPresentedAudioMs = firstPresented,
            elapsedMs = ended, totalSynthesisMs = synthesis, totalAudioMs = audioMs, chunks = chunks, underruns = underruns, bufferRestarts = restarts, longestRefillMs = refill,
            cancellationMs = cancellationRequested?.let { requested -> stoppedAt?.let { (it - requested).coerceAtLeast(0) } },
            captionObservations = captions, captionClockRegressions = regressions, captionTimingViolations = violations + observedWordSpans.count { it !in preparedWordSpans },
            clockBasis = clock, route = route, effectiveProvider = provider, acceleratorExecutionObserved = accelerated,
            thermalBefore = thermalBefore, thermalAfter = thermalAfter, failure = native?.classification?.code ?: failure, failureStage = native?.classification?.stage ?: stage,
            validatedChunks = validatedChunks, captionWordsExpected = preparedWordSpans.size, captionWordsObserved = observedWordSpans.count { it in preparedWordSpans },
            protocolVersion = plan?.protocolVersion ?: 0,
            scenario = plan?.scenario ?: VoiceSpeechPlaybackScenario.COLD_START, repeat = plan?.repeat ?: 0, warmup = plan?.warmup ?: false, expectedResident = plan?.expectedResident ?: false,
            engineReused = reused, fixtureHash = manifest?.hash, manifestWordsExpected = manifest?.spans?.size,
            manifestWordsPrepared = manifest?.let { m -> preparedWordSpans.count { it in m.spans } }, manifestWordsObserved = manifest?.let { m -> (crossedWordSpans + observedWordSpans).count { it in m.spans } },
            renderedManifestWords = manifest?.let { m -> observedWordSpans.count { it in m.spans } },
            unexpectedCaptionWords = manifest?.let { m -> (preparedWordSpans + observedWordSpans + crossedWordSpans).count { it !in m.spans } },
            firstAudioTrackWriteMs = firstWrite, trackPlayRequestedMs = playRequested, sessionPrepareMs = prepareMs,
            requestedThreads = requestedThreads, effectiveThreads = effectiveThreads, activePlaybackUnderruns = activeUnderruns, startupUnderruns = startupUnderruns, drainUnderruns = drainUnderruns,
            chunkRecords = chunkRecords.toList(), reserves = reserves.toList(), calibrations = calibrations.toList(), progress = progress.toList(), pipelineFailureCode = safeCode(pipelineFailureCode),
            nativeCode = native?.classification?.nativeCode, failedChunk = chunks.takeIf { attemptStarted != null && (failure != null || native != null) },
            failedInputBytes = native?.inputBytes ?: attemptBytes.takeIf { failure != null || native != null }, failedInputByteLimit = native?.inputByteLimit,
            failedTokenCount = native?.tokenCount, failedTokenLimit = native?.tokenLimit, failedRequestedProvider = native?.requestedProvider,
            failedEffectiveProvider = native?.effectiveProvider, failedDiscoverySummary = native?.discoverySummary,
            failedAttemptMs = (attemptStarted ?: preparationAttemptStarted.takeIf { native != null && chunks == 0 })?.let { (ended - it).coerceAtLeast(0) }.takeIf { failure != null || native != null }, failureObservation = native?.observation,
            prewarmMode = plan?.prewarmMode, recoveryAfter = plan?.recoveryAfter,
            cancellationTarget = plan?.cancellationTarget, cancellationTargetReached = cancellationTargetReached, arrivalIntervalMs = plan?.arrivalIntervalMs ?: 0,
            underrunsByPhase = phaseUnderruns.toMap(), preparationPhases = preparationPhases.toMap(),
            timeoutLimitMs = native?.timeoutLimitMs, timeoutElapsedMs = native?.timeoutElapsedMs, timeoutScope = native?.timeoutScope,
            omittedPcmRecords = omittedPcmRecords, stopOrigin = stopOrigin,
            cacheDirectoryPresent = cacheDirectoryPresent, cacheDirectoriesEvicted = cacheDirectoriesEvicted,
            captionNativeTimingWords = wordTimings.count { it.value.first == VoiceWordCueProvenance.NATIVE_DURATION }.takeIf { timingWords.isNotEmpty() },
            captionEstimatedTimingWords = wordTimings.count { it.value.first == VoiceWordCueProvenance.ESTIMATED }.takeIf { timingWords.isNotEmpty() },
            captionAsrAlignmentTimingWords = wordTimings.count { it.value.first == VoiceWordCueProvenance.ASR_ALIGNMENT }.takeIf { timingWords.isNotEmpty() },
            captionForcedAlignmentTimingWords = wordTimings.count { it.value.first == VoiceWordCueProvenance.FORCED_ALIGNMENT }.takeIf { timingWords.isNotEmpty() },
            captionSynthesisSegmentCues = synthesisSegmentSpans.size.takeIf { timingWords.isNotEmpty() },
            captionAlignmentStatuses = captionAlignmentStatuses.toSet(),
            captionAlignmentEvidence = captionAlignmentAttempts.values.toList(),
            captionAlignmentEvidenceTruncated = captionAlignmentEvidenceTruncated,
            captionSync = captionSync,
            captionTimingRevisions = timingRevisions.takeIf { timingWords.isNotEmpty() },
            outputRouteIdentity = outputRouteIdentity,
            outputRouteIdentityChanges = outputRouteIdentityChanges.takeIf { outputRouteObserved }
        )
    }

    private fun elapsed() = (nanoTime() - started).coerceAtLeast(0) / 1_000_000
    private fun safeRoute(value: String): String? = when {
        value.isBlank() || value == "unknown" -> null
        value in setOf("speaker", "earpiece", "bluetooth", "usb", "wired") -> value
        else -> "other"
    }
    private fun safeCode(value: String?): String? = value?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) }
    private companion object {
        val PROVIDERS = setOf("cpu", "qnn-gpu", "qnn-htp")
        val CLOCKS = setOf("audio_timestamp", "playback_head")
    }
}

internal data class VoiceSpeechPlaybackFailureEvidence(
    val classification: VoiceSpeechBenchmarkFailure,
    val inputBytes: Int?,
    val inputByteLimit: Int?,
    val tokenCount: Int?,
    val tokenLimit: Int?,
    val requestedProvider: String?,
    val effectiveProvider: String?,
    val discoverySummary: String?,
    val observation: VoiceSpeechBenchmarkFailureObservation?,
    val timeoutLimitMs: Long? = null,
    val timeoutElapsedMs: Long? = null,
    val timeoutScope: String? = null
)

internal fun speechPlaybackFailureEvidence(error: Throwable?, requested: VoiceSpeechBackend, deviceKey: String, modelSha256: String = KokoroModelPack.MODEL_SHA256): VoiceSpeechPlaybackFailureEvidence? {
    if (error == null) return null
    val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(12).toList()
    val native = causes.filterIsInstance<dev.melo.kokoro.TimedKokoro.Failure>().firstOrNull()
    val timeout = causes.filterIsInstance<VoicePlaybackTimeout>().firstOrNull()
    val typed = causes.filterIsInstance<VoiceSpeechPreparationFailure>().firstOrNull()?.executionEvidence
    val classified = speechBenchmarkFailure((native ?: error) as? Exception ?: IllegalStateException("EXECUTION_FAILED"))
    val observed = native?.let { speechFailureExecutionEvidence(it, requested, deviceKey, modelSha256) } ?: typed
    return VoiceSpeechPlaybackFailureEvidence(
        if (typed?.failure != null) {
            VoiceSpeechBenchmarkFailure(typed.failure, classified.state, typed.failureStage ?: typed.stage, typed.nativeCode)
        } else if (timeout != null) {
            classified.copy(stage = timeout.stage)
        } else {
            classified
        },
        native?.inputBytes?.takeIf { it >= 0 } ?: typed?.failedInputBytes, native?.inputByteLimit?.takeIf { it > 0 } ?: typed?.failedInputByteLimit,
        native?.tokenCount?.takeIf { it >= 0 } ?: typed?.failedTokenCount, native?.tokenLimit?.takeIf { it > 0 } ?: typed?.failedTokenLimit,
        native?.provider?.takeIf { it in setOf("cpu", "qnn-gpu", "qnn-htp") } ?: typed?.failedProvider ?: VoiceSpeechBenchmarkBackendResult.provider(requested),
        observed?.effectiveProvider?.takeIf { it in setOf("cpu", "qnn-gpu", "qnn-htp") }, safeSpeechDiscoverySummary(native?.discoverySummary ?: typed?.failedDiscoverySummary), observed?.let(VoiceSpeechBenchmarkFailureObservation::from),
        timeout?.limitMs, timeout?.elapsedMs, timeout?.scope?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) }
    )
}
