package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.TinyVocaPortuguese
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/** Bounded phrase inference feeds the existing PCM queue without waiting for caption analysis. */
internal class PortugueseVoicePhraseEngine(
    private val session: PortugueseSpeechSession,
    private val modelLease: AutoCloseable,
    private var voiceId: String = PortugueseSpeechCatalog.DEFAULT_VOICE,
    profile: VoicePortugueseProfile = VoicePortugueseProfile(),
    private val onCleanupFailure: (Any) -> Unit = {},
    private val planner: (String, VoicePortugueseProfile, Int) -> List<PortugueseSpeechFrontend.Encoded> = PortugueseSpeechFrontend::plan
) : VoicePhraseEngine {
    private val portugueseProfile = profile.normalized()
    private val operationLock = Any()
    private val stateLock = Any()
    private val cancelled = AtomicBoolean()
    private var active = false
    private var closing = false
    private var closed = false
    private var retirementFailed = false
    private var attempt = 0L
    private var started = 0L
    private var stageStarted = 0L
    private var stageSequence = 0L
    private var stage = VoiceSpeechStage.READY

    @Volatile private var evidence: VoiceSpeechExecutionEvidence? = null

    init {
        PortugueseSpeechCatalog.modelVoice(voiceId)
    }

    override val executionProvider = "tiny-voca-portuguese-cpu"
    override val synthesisLanguageTag = "pt-PT"
    override val supportsStreaming = true
    override val executionEvidence get() = evidence
    override val executionProgress: VoiceSpeechProgress?
        get() = synchronized(stateLock) {
            if (attempt == 0L) return@synchronized null
            val now = System.nanoTime()
            VoiceSpeechProgress(stage, attempt, stageSequence, (now - stageStarted).coerceAtLeast(0) / 1_000_000, (now - started).coerceAtLeast(0) / 1_000_000, cancelled.get(), active)
        }

    override fun selectVoice(voiceId: String) = synchronized(operationLock) {
        PortugueseSpeechCatalog.modelVoice(voiceId)
        synchronized(stateLock) {
            check(!active && !closing && !closed && !retirementFailed) { "Portuguese speech is not idle." }
            this.voiceId = voiceId
        }
    }

    override fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean) = produce(text, speed, emit, publishEvidence = true)

    override fun warmFirstInference(speaker: Int, speed: Float): Boolean {
        produce("Olá. Estou aqui.", 1f, { true }, publishEvidence = false)
        return true
    }

    private fun produce(text: String, speed: Float, emit: (VoicePcmChunk) -> Boolean, publishEvidence: Boolean) = synchronized(operationLock) {
        val textBytes = text.toByteArray(Charsets.UTF_8).size
        require(text.isNotBlank() && textBytes <= MAX_TEXT_BYTES) { "PORTUGUESE_INPUT_LIMIT" }
        require(speed.isFinite() && speed in .5f..2f) { "Invalid speech tempo." }
        synchronized(stateLock) {
            check(!closing && !closed && !retirementFailed && !active) { "Portuguese speech is unavailable." }
            checkActive()
            active = true
            attempt++
            started = System.nanoTime()
            stageSequence = 0
        }
        if (publishEvidence) evidence = null
        var totalFrames = 0L
        var totalTokens = 0
        var inferenceMicros = 0L
        var squares = 0.0
        var peak = 0.0
        var nonSilent = 0L
        try {
            updateStage(VoiceSpeechStage.FRONTEND)
            val plans = planner(text, portugueseProfile, TinyVocaPortuguese.MAX_INPUT_TOKENS)
            require(plans.isNotEmpty() && plans.size <= MAX_PHRASES) { "PORTUGUESE_PHRASE_LIMIT" }
            val boundaries = VoiceStreamFrames.utf8Boundaries(text)
            var previousWordEnd = 0
            plans.forEach { plan ->
                plan.words.forEach { word ->
                    require(word.startByte >= previousWordEnd && word.endByte > word.startByte && word.endByte <= textBytes) { "PORTUGUESE_CUE_TEXT_RANGE" }
                    require(boundaries[word.startByte] >= 0 && boundaries[word.endByte] >= 0) { "PORTUGUESE_CUE_TEXT_BOUNDARY" }
                    previousWordEnd = word.endByte
                }
            }
            val selectedVoice = PortugueseSpeechCatalog.modelVoice(voiceId)
            val frameLimit = VoiceTempoProcessor.inputFrameLimit(speed, VoiceStreamFrames.MAX_STREAM_FRAMES)
            val tempo = VoiceTempoProcessor(speed, VoiceStreamFrames.MAX_STREAM_FRAMES, VoiceStreamFrames.MAX_CUES)
            fun forward(chunk: VoicePcmChunk) {
                checkActive()
                if (!emit(chunk)) {
                    cancel()
                    throw CancellationException("Portuguese speech playback stopped")
                }
                checkActive()
            }
            for (plan in plans) {
                checkActive()
                require(plan.tokens.size in 1..TinyVocaPortuguese.MAX_INPUT_TOKENS && plan.tokens.size == plan.stress.size) { "PORTUGUESE_TOKEN_LIMIT" }
                updateStage(VoiceSpeechStage.SYNTHESIS)
                val audio = session.generate(plan.tokens, plan.stress, selectedVoice)
                checkActive()
                updateStage(VoiceSpeechStage.VALIDATING)
                require(audio.samples.isNotEmpty() && audio.samples.size <= TinyVocaPortuguese.MAX_FRAMES * TinyVocaPortuguese.HOP) { "PORTUGUESE_AUDIO_LIMIT" }
                require(totalFrames + audio.samples.size <= frameLimit && audio.inferenceMicros >= 0) { "PORTUGUESE_STREAM_LIMIT" }
                require(audio.appliedGain.isFinite() && audio.appliedGain > 0f && audio.appliedGain <= 1f) { "PORTUGUESE_GAIN_INVALID" }
                var phraseNonSilent = false
                audio.samples.forEach { sample ->
                    require(sample.isFinite() && abs(sample) <= 1f) { "PORTUGUESE_PCM_INVALID" }
                    val magnitude = abs(sample).toDouble()
                    peak = maxOf(peak, magnitude)
                    squares += sample.toDouble() * sample
                    if (magnitude >= 1e-5) {
                        nonSilent++
                        phraseNonSilent = true
                    }
                }
                require(phraseNonSilent) { "PORTUGUESE_PCM_SILENT" }
                val cues = PortugueseSpeechDurations.cues(plan, audio.durations, audio.samples.size, totalFrames)
                var offset = 0
                while (offset < audio.samples.size) {
                    checkActive()
                    val end = minOf(offset + CHUNK_FRAMES, audio.samples.size)
                    tempo.accept(VoicePcmChunk(audio.samples.copyOfRange(offset, end), wordCues = if (offset == 0) cues else emptyList()), ::forward)
                    offset = end
                }
                totalFrames += audio.samples.size
                totalTokens += plan.tokens.size
                inferenceMicros += audio.inferenceMicros
            }
            tempo.finish(::forward)
            checkActive()
            updateStage(VoiceSpeechStage.READY)
            if (publishEvidence) {
                evidence = VoiceSpeechExecutionEvidence(
                    selectedBackend = VoiceSpeechBackend.PORTUGUESE_CPU,
                    effectiveProvider = executionProvider,
                    modelSha256 = PortugueseSpeechModelStore.MODEL_SHA256,
                    runtimeId = TinyVocaPortuguese.RUNTIME_ID,
                    deviceKey = "cpu",
                    stage = VoiceSpeechStage.READY,
                    synthesisMs = inferenceMicros / 1_000,
                    tokenCount = totalTokens,
                    verifiedAudio = true,
                    observedAtMillis = System.currentTimeMillis(),
                    profileAvailable = false,
                    audioRms = sqrt(squares / totalFrames),
                    audioPeak = peak,
                    nonSilentSamples = nonSilent,
                    audioMeasurementAvailable = true,
                    audioFinite = true,
                    outputFrames = totalFrames
                )
            }
        } finally {
            synchronized(stateLock) { active = false }
        }
    }

    private fun updateStage(value: VoiceSpeechStage) = synchronized(stateLock) {
        stage = value
        stageStarted = System.nanoTime()
        stageSequence++
    }

    private fun checkActive() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw CancellationException("Portuguese speech cancelled")
    }

    override fun cancel() {
        cancelled.set(true)
        session.cancel()
    }

    override fun resetCancellation() = synchronized(stateLock) {
        check(!active && !closing && !closed && !retirementFailed) { "Portuguese speech is not idle." }
        session.resetCancellation()
        cancelled.set(false)
    }

    override fun close() {
        synchronized(stateLock) {
            if (closed) return
            check(!retirementFailed) { "Portuguese native cleanup is unconfirmed." }
            closing = true
        }
        try {
            cancel()
            synchronized(operationLock) {
                synchronized(stateLock) { if (closed) return }
                session.close()
                modelLease.close()
                synchronized(stateLock) { closed = true }
            }
        } catch (failure: Throwable) {
            synchronized(stateLock) { retirementFailed = true }
            onCleanupFailure(listOf(session, modelLease, failure))
            throw failure
        }
    }

    companion object {
        const val CHUNK_FRAMES = 4_800
        private const val MAX_TEXT_BYTES = 16_384
        private const val MAX_PHRASES = 128
    }
}
