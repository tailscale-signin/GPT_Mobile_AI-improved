package dev.chungjungsoo.gptmobile.data.voice

import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.melo.kokoro.KokoroFrontend
import dev.melo.kokoro.TimedKokoro
import java.io.File

/** All backends return durations and audio from the same inference operation. */
internal data class VoicePhraseAudio(val samples: FloatArray, val durations: LongArray, val wordTokens: IntArray)

internal const val VOICE_PCM_SAMPLE_RATE = 24_000

/** Synthesis segments time a complete input phrase; they do not assert individual word boundaries. */
enum class VoiceWordCueProvenance { NATIVE_DURATION, ESTIMATED, ASR_ALIGNMENT, FORCED_ALIGNMENT, SYNTHESIS_SEGMENT }

/** UTF-8 byte offsets are end-exclusive in the exact stream input; frames are relative to that call. */
internal data class VoiceWordCue(
    val startByte: Int,
    val endByte: Int,
    val startFrame: Long,
    val endFrame: Long,
    val provenance: VoiceWordCueProvenance = VoiceWordCueProvenance.ESTIMATED,
    val finalEnd: Boolean = true,
    /** Increasing corrections replace this exact byte span; they never introduce another word. */
    val revision: Int = 0
)

/** Mono float PCM. The producer must not mutate samples after handing them to the consumer. */
internal data class VoicePcmChunk(
    val samples: FloatArray,
    val sampleRate: Int = VOICE_PCM_SAMPLE_RATE,
    val wordCues: List<VoiceWordCue> = emptyList(),
    /** Bounded optional analysis handoff after frame mapping, before playback queue waits. Never waits for inference. */
    val onTimelineAccepted: (() -> Unit)? = null
)

/**
 * An immutable acoustic correction for an already-emitted PCM window. Byte/frame offsets use
 * the owning stream's exact input and post-tempo PCM. This metadata never contains audio and
 * cannot hold its producer. The playback owner ignores updates from retired replies.
 */
internal data class VoiceCaptionUpdate(
    val startByte: Int,
    val endByte: Int,
    val startFrame: Long,
    val endFrame: Long,
    val wordCues: List<VoiceWordCue>,
    val alignmentEvidence: VoiceCaptionAlignmentEvidence? = null,
    val replayed: Boolean = false
)

/** Cumulative observations for one caption attempt; separate from speech kernel attribution. */
internal data class VoiceCaptionAlignmentEvidence(
    val attemptId: Long,
    val implementationId: String,
    val modelSha256: String,
    val languageTag: String?,
    val status: String,
    val alignedWords: Int,
    val fallbackSegments: Int,
    val elapsedMs: Long,
    /** Selected endpoint contract, independent of pack availability and acoustic success. */
    val capability: String? = null
)

/** Accepted PCM and measured speech delivery reserve; optional analysis yields before either runs out. */
internal data class VoiceCaptionPlaybackState(
    val bufferedMs: Long,
    val speechReserveMs: Long,
    /** False once queued text has rendered and the producer is idle or finished. */
    val synthesisPending: Boolean,
    /** An idle producer may receive more text; cold model construction still needs a speech reserve. */
    val replyPending: Boolean = synthesisPending,
    /** Actual output coordinates; local pre-trim capture windows never infer this offset. */
    val presentedFrame: Long? = null,
    val observedAtNanos: Long? = null,
    /** Frames accepted by successful output-device writes. */
    val acceptedFrame: Long? = null
)

/** Safe to poll while native work is running; elapsed times belong to this attempt and phase. */
internal data class VoiceSpeechProgress(
    val stage: VoiceSpeechStage,
    val attemptId: Long,
    val stageSequence: Long,
    val stageElapsedMs: Long,
    val attemptElapsedMs: Long,
    val cancellationRequested: Boolean,
    val active: Boolean = true
)

internal fun TimedKokoro.speechProgress(): VoiceSpeechProgress? = progress()?.let { current ->
    val stage = VoiceSpeechStage.entries.firstOrNull { it.name.equals(current.stage, ignoreCase = true) } ?: return@let null
    VoiceSpeechProgress(stage, current.attemptId, current.stageSequence, current.stageElapsedMs, current.attemptElapsedMs, current.cancellationRequested, current.active)
}

internal interface VoicePhraseEngine : AutoCloseable {
    val executionProvider: String get() = "cpu"

    /** The actual selected synthesis voice, refreshed after a successful idle voice change. */
    val synthesisLanguageTag: String? get() = null
    val captionAlignmentEvidence: VoiceCaptionAlignmentEvidence? get() = null
    val executionEvidence: VoiceSpeechExecutionEvidence? get() = null
    val executionProgress: VoiceSpeechProgress? get() = null
    val sdkCancelToReadReturnMs: Long? get() = null
    val supportsStreaming: Boolean get() = false
    val supportsIncrementalInput: Boolean get() = false
    fun generate(text: String, speaker: Int, speed: Float): VoicePhraseAudio = throw UnsupportedOperationException("This engine streams PCM")
    fun preparePhrase(text: String): KokoroFrontend.EncodedPhrase? = null
    fun generatePrepared(text: String, encoded: KokoroFrontend.EncodedPhrase?, speaker: Int, speed: Float): VoicePhraseAudio = generate(text, speaker, speed)

    /**
     * Runs on the synthesis owner. emit blocks for bounded playback backpressure;
     * false requires prompt cancellation. Only 24 kHz mono PCM is currently accepted.
     * cancel() may interrupt this call; close() runs only after the owner returns.
     */
    fun stream(text: String, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean): Unit =
        throw UnsupportedOperationException("This engine generates complete phrases")

    /**
     * One reply owns one stream. nextText runs on a dedicated input worker and returns
     * stable, ordered text or null exactly at input completion. It must respond to
     * interruption. emit remains on the synthesis owner with playback backpressure.
     * Cancellation retires both workers before releasing a stream or model lease.
     */
    fun streamInput(nextText: () -> String?, speaker: Int, speed: Float, emit: (VoicePcmChunk) -> Boolean): Unit =
        throw UnsupportedOperationException("This engine accepts complete phrase input")

    /** Optional acoustic metadata arrives independently; PCM callbacks retain their synthesis owner. */
    fun streamCaptioned(text: String, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) =
        stream(text, speaker, speed, emit)

    fun streamInputCaptioned(nextText: () -> String?, speaker: Int, speed: Float, onCaptionUpdate: (VoiceCaptionUpdate) -> Unit, emit: (VoicePcmChunk) -> Boolean) =
        streamInput(nextText, speaker, speed, emit)

    /** Selected only while the previous synthesis owner has retired. */
    fun selectVoice(voiceId: String): Unit = throw UnsupportedOperationException("This engine uses numeric speakers")

    /** The synthesis owner enables optional audio-derived caption alignment for this playback only. */
    fun setCaptionAlignmentEnabled(enabled: Boolean) = Unit

    /** Safe on the playback worker: never acquires the synthesis owner or waits for native work. */
    val captionWorkState: PocketCaptionWorkSnapshot? get() = null
    fun updateCaptionPlaybackState(state: VoiceCaptionPlaybackState) = Unit

    /** Live caption-off cancels optional work without cancelling speech or waiting for its owner. */
    fun stopCaptionAlignment() = Unit

    /** Live caption-on requests a fresh attempt at the next safe source/audio boundary. */
    fun resumeCaptionAlignment() = Unit

    /** Optional inference of a fixed public phrase. Discard PCM and keep reply evidence untouched. */
    fun warmFirstInference(speaker: Int, speed: Float): Boolean = false
    fun resetCancellation()
    fun cancel()
}

internal interface VoicePhraseEngineFactory {
    val selectedBackend: VoiceSpeechBackend get() = VoiceSpeechBackend.CPU

    /** Thread calibration must use the same model artifact as the selected native engine. */
    val cpuCalibrationFactory: VoicePhraseEngineFactory get() = TimedKokoroPhraseEngineFactory
    val preparationTimeoutMs: Long get() = 30_000
    val requiresKokoroAssets: Boolean get() = true

    /** Cached availability of the acoustic word timer selected by this factory. */
    val hasAcousticWordTiming: Boolean get() = false

    /** A failed native destructor cannot authorize a replacement owner or model removal. */
    val nativeCleanupPending: Boolean get() = false
    fun isReady(): Boolean = true

    /** Includes model/runtime/configuration revision; changing it invalidates the warm engine. */
    val identity: String

    /** Model residency may outlive a per-utterance voice selection. */
    val residentIdentity: String get() = identity
    fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine
    fun playbackDictionary(dictionary: VoicePronunciationDictionary): VoicePronunciationDictionary = dictionary
    fun prepareForPlayback(engine: VoicePhraseEngine) = Unit

    /** Optional local reads while the microphone owns JNI. Never opens an engine or downloads a model. */
    fun prefetchAssets(current: () -> Boolean) = Unit

    /** Map only the selected local JNI library. The platform owns its pages; model creation still needs the native gate. */
    fun preloadRuntime() {
        if (!RuntimePlugin.VOICE.bundled) return
        when {
            selectedBackend.isStreamingLocal -> System.loadLibrary("mediapipe_tasks_audio_jni")
            selectedBackend != VoiceSpeechBackend.GATEWAY_CUDA -> System.loadLibrary("timed_kokoro")
        }
    }

    /** Stops qualification before the engine has been published to the playback owner. */
    fun cancelPending() = Unit
}

internal object TimedKokoroPhraseEngineFactory : VoicePhraseEngineFactory {
    override val identity = "kokoro-cpu-${TimedKokoro.RUNTIME_ID}-${KokoroModelPack.MODEL_SHA256}"
    override val cpuCalibrationFactory: VoicePhraseEngineFactory get() = this
    private val original by lazy {
        object : VoicePhraseEngineFactory {
            override val identity = "kokoro-cpu-${TimedKokoro.RUNTIME_ID}-${KokoroModelVariant.ORIGINAL_FP32.modelSha256}"
            override val cpuCalibrationFactory: VoicePhraseEngineFactory get() = this
            override fun create(directory: File, lexicon: String, threads: Int) = createVariant(directory, lexicon, threads, KokoroModelVariant.ORIGINAL_FP32)
        }
    }

    fun forVariant(variant: KokoroModelVariant): VoicePhraseEngineFactory = if (variant == KokoroModelVariant.INT8) this else original

    override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = createVariant(directory, lexicon, threads, KokoroModelVariant.INT8)

    private fun createVariant(directory: File, lexicon: String, threads: Int, variant: KokoroModelVariant): VoicePhraseEngine {
        if (!RuntimePlugin.VOICE.bundled) return companionSpeechEngine(directory, lexicon, variant, threads)
        val engine = TimedKokoro(
            File(directory, variant.modelFile).absolutePath,
            File(directory, KokoroModelPack.VOICES).absolutePath,
            File(directory, KokoroModelPack.TOKENS).absolutePath,
            File(directory, lexicon).absolutePath,
            threads
        )
        return object : VoicePhraseEngine {
            override val executionProgress: VoiceSpeechProgress? get() = engine.speechProgress()
            override fun generate(text: String, speaker: Int, speed: Float): VoicePhraseAudio =
                engine.generate(text, speaker, speed).let { VoicePhraseAudio(it.samples, it.durations, it.wordTokens) }
            override fun preparePhrase(text: String): KokoroFrontend.EncodedPhrase = engine.encode(text)
            override fun generatePrepared(text: String, encoded: KokoroFrontend.EncodedPhrase?, speaker: Int, speed: Float): VoicePhraseAudio {
                val audio = if (encoded == null) engine.generate(text, speaker, speed) else engine.generate(encoded, speaker, speed)
                return VoicePhraseAudio(audio.samples, audio.durations, audio.wordTokens)
            }
            override fun warmFirstInference(speaker: Int, speed: Float): Boolean = engine.warmCpuInference(speaker, speed)
            override fun resetCancellation() = engine.resetCancellation()
            override fun cancel() = engine.cancel()
            override fun close() = engine.close()
        }
    }
}

internal fun TimedKokoro.warmCpuInference(speaker: Int, speed: Float): Boolean {
    // generate validates native PCM and durations. None of these samples enter the
    // playback queue, captions, benchmark observations or conversational diagnostics.
    generate(VoiceSilentWarmup.PHRASE, speaker, speed)
    return true
}
