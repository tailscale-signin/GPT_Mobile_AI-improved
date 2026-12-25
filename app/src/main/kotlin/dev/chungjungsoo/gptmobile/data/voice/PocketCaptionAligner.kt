package dev.chungjungsoo.gptmobile.data.voice

import ai.moonshine.voice.JNI
import ai.moonshine.voice.TranscriberOption
import java.io.File

/** Endpoint contracts are independent of whether the acoustic encoder retains state. */
internal enum class PocketCaptionAlignmentCapability { COMPLETE_WINDOW, OPEN_PREFIX }

internal interface PocketCaptionAlignmentEngine : AutoCloseable {
    /** A false value means cancellation can suppress publication, but cannot interrupt native inference. */
    val supportsNativeCancellation: Boolean get() = false
    val capabilities: Set<PocketCaptionAlignmentCapability> get() = setOf(PocketCaptionAlignmentCapability.COMPLETE_WINDOW)
    val supportsOpenPrefix: Boolean get() = PocketCaptionAlignmentCapability.OPEN_PREFIX in capabilities
    fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment

    /** A warm multilingual engine may select a different output language before every reply. */
    fun align(text: String, samples: FloatArray, languageTag: String?, checkActive: () -> Unit): PocketCaptionAlignment =
        align(text, samples, checkActive)

    /** Only copied streaming windows may contain neighboring speech outside the known target. */
    fun alignWindow(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        leadingContextFrames: Int,
        trailingContextFrames: Int,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = align(text, samples, languageTag, checkActive)

    /** Partial edge words are allowed only from this known source neighborhood. */
    fun alignNeighborhood(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        neighborhood: PocketCaptionNeighborhood,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = PocketCaptionAlignment(PocketCaptionStatus.PHRASE_TIMING)

    /** Partial PCM is never sent through a complete-target implementation as a fallback. */
    fun alignPrefix(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        leadingContextFrames: Int,
        finalSource: Boolean,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = PocketCaptionAlignment(PocketCaptionStatus.PHRASE_TIMING)

    /** Must be nonblocking and safe while the serialized synthesis owner is in native inference. */
    fun cancel() = Unit
}

/** The retained reference also retains its model lease when native destruction is unconfirmed. */
internal class PocketCaptionCleanupFailure(val retained: Any, cause: Throwable) : IllegalStateException("Pocket caption native cleanup is unconfirmed.", cause)

/** A bounded preparation reason is visible without exposing model paths or source text. */
internal class PocketCaptionUnavailable(val status: PocketCaptionStatus) : IllegalStateException(status.name)

/** One caption owner serializes its independent CPU session, inference and retirement. */
internal class PocketCaptionAligner private constructor(
    private val lease: PocketCaptionModelStore.ModelLease,
    private val native: PocketCaptionNativeApi,
    private val onNativeCleanupFailed: (Any) -> Unit,
    private val admission: ((Boolean) -> Boolean)?
) : PocketCaptionAlignmentEngine {
    private val operationLock = Any()
    private var handle = -1
    private var closed = false
    private var retirementFailure: Throwable? = null

    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment = synchronized(operationLock) {
        check(!closed && handle >= 0)
        require(samples.size in 1..PocketCaptionPolicy.MAX_PHRASE_FRAMES)
        checkActive()
        // The pinned English frontend drops a partial 80 ms block. Supply one complete
        // zero tail to the analysis only. No padding enters playback or accepted cue ranges.
        val analysisFrames = ((samples.size + ANALYSIS_BLOCK_FRAMES - 1) / ANALYSIS_BLOCK_FRAMES + 1) * ANALYSIS_BLOCK_FRAMES
        val analysis = samples.copyOf(analysisFrames)
        val transcript = try {
            PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.ALIGNING) {
                checkActive()
                if (admission?.invoke(true) != true) return@cancellable null
                native.transcribe(handle, analysis, VOICE_PCM_SAMPLE_RATE).also { checkActive() }
            }
        } finally {
            analysis.fill(0f)
        }
        if (transcript == null) PocketCaptionAlignment(PocketCaptionStatus.MEMORY_NOT_ADMITTED) else PocketCaptionPolicy.align(text, samples.size, transcript)
    }

    override fun close() = synchronized(operationLock) {
        retirementFailure?.let { throw PocketCaptionCleanupFailure(this, it) }
        if (closed) return@synchronized
        try {
            if (handle >= 0) PocketCaptionNativeGate.exclusive { native.free(handle) }
        } catch (failure: Throwable) {
            retirementFailure = failure
            onNativeCleanupFailed(this)
            throw PocketCaptionCleanupFailure(this, failure)
        }
        handle = -1
        closed = true
        lease.close()
    }

    companion object {
        internal const val ANALYSIS_BLOCK_FRAMES = VOICE_PCM_SAMPLE_RATE * 80 / 1_000

        fun open(
            store: PocketCaptionModelStore,
            checkActive: () -> Unit,
            onNativeCleanupFailed: (Any) -> Unit = {},
            native: PocketCaptionNativeApi = JniPocketCaptionNativeApi,
            admission: ((Boolean) -> Boolean)? = store::admitAlignment
        ): PocketCaptionAligner? {
            checkActive()
            val lease = store.acquire() ?: return null
            return open(lease, checkActive, onNativeCleanupFailed, native, admission)
        }

        internal fun open(
            lease: PocketCaptionModelStore.ModelLease,
            checkActive: () -> Unit,
            onNativeCleanupFailed: (Any) -> Unit,
            native: PocketCaptionNativeApi,
            admission: ((Boolean) -> Boolean)? = null
        ): PocketCaptionAligner {
            val aligner = PocketCaptionAligner(lease, native, onNativeCleanupFailed, admission)
            try {
                PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.CONSTRUCTING) {
                    checkActive()
                    if (admission?.invoke(false) != true) throw PocketCaptionUnavailable(PocketCaptionStatus.MEMORY_NOT_ADMITTED)
                    aligner.handle = native.load(lease.directory)
                    check(aligner.handle >= 0) { "POCKET_CAPTION_MODEL_LOAD" }
                    checkActive()
                }
                return aligner
            } catch (failure: Throwable) {
                try {
                    aligner.close()
                } catch (cleanup: PocketCaptionCleanupFailure) {
                    cleanup.addSuppressed(failure)
                    throw cleanup
                }
                throw failure
            }
        }
    }
}

/** Injectable boundary verifies cancellation/lease ordering without pretending to execute Android JNI. */
internal interface PocketCaptionNativeApi {
    fun load(directory: File): Int
    fun transcribe(model: Int, samples: FloatArray, sampleRate: Int): PocketCaptionTranscript
    fun free(model: Int)
}

private object JniPocketCaptionNativeApi : PocketCaptionNativeApi {
    override fun load(directory: File): Int {
        JNI.ensureLibraryLoaded()
        return JNI.moonshineLoadTranscriberFromFiles(
            directory.absolutePath,
            JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING,
            arrayOf(
                TranscriberOption("word_timestamps", "true"),
                // Pinned 0.1.6 speculative verification batches attention rows incompatibly
                // with the aligner and omits EOS (upstream Moonshine issue #247).
                TranscriberOption("use_speculative_decoding", "false"),
                TranscriberOption("return_audio_data", "false"),
                TranscriberOption("log_output_text", "false"),
                TranscriberOption("identify_speakers", "false"),
                TranscriberOption("vad_window_duration", "0.25"),
                TranscriberOption("vad_max_segment_duration", "12")
            )
        )
    }

    override fun transcribe(model: Int, samples: FloatArray, sampleRate: Int): PocketCaptionTranscript {
        val transcript = checkNotNull(JNI.moonshineTranscribeWithoutStreaming(model, samples, sampleRate, 0)) { "POCKET_CAPTION_TRANSCRIPTION" }
        if (transcript.lines.size > PocketCaptionPolicy.MAX_RECOGNIZED_WORDS) return PocketCaptionTranscript(emptyList(), false)
        val words = ArrayList<PocketCaptionWord>()
        var complete = true
        for (line in transcript.lines) {
            complete = complete && line.isComplete && (line.text.isNullOrBlank() || !line.words.isNullOrEmpty())
            for (word in line.words.orEmpty()) {
                if (words.size == PocketCaptionPolicy.MAX_RECOGNIZED_WORDS) return PocketCaptionTranscript(emptyList(), false)
                words += PocketCaptionWord(word.word.orEmpty(), word.start.toDouble(), word.end.toDouble())
            }
        }
        // WordTiming.confidence is hardcoded to 1.0 by this runtime. Never expose it as
        // confidence, and never treat a complete transcript as acoustic accuracy proof.
        return PocketCaptionTranscript(words, complete)
    }

    override fun free(model: Int) = JNI.moonshineFreeTranscriber(model)
}
