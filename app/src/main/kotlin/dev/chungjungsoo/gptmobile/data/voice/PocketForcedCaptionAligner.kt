package dev.chungjungsoo.gptmobile.data.voice

import dev.melo.kokoro.PocketForcedAlignment
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs

/** Owns the universal acoustic model and its verified files until native retirement completes. */
internal class PocketForcedCaptionAligner private constructor(
    private val lease: PocketForcedAlignmentModelStore.ModelLease,
    private val vocabulary: PocketForcedCaptionVocabulary,
    private val admission: ((Boolean) -> Boolean)?,
    private val onNativeCleanupFailed: (Any) -> Unit
) : PocketCaptionAlignmentEngine {
    override val supportsNativeCancellation: Boolean get() = true
    override val capabilities: Set<PocketCaptionAlignmentCapability>
        get() = if (native?.supportsOpenPrefix == true) {
            setOf(PocketCaptionAlignmentCapability.COMPLETE_WINDOW, PocketCaptionAlignmentCapability.OPEN_PREFIX)
        } else {
            setOf(PocketCaptionAlignmentCapability.COMPLETE_WINDOW)
        }
    private val operationLock = Any()

    @Volatile private var native: PocketForcedCaptionNativeApi? = null
    private var closed = false
    private var retirementFailure: Throwable? = null

    override fun align(text: String, samples: FloatArray, checkActive: () -> Unit): PocketCaptionAlignment =
        align(text, samples, null, checkActive)

    override fun align(text: String, samples: FloatArray, languageTag: String?, checkActive: () -> Unit): PocketCaptionAlignment =
        alignWindow(text, samples, languageTag, 0, 0, checkActive)

    override fun alignWindow(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        leadingContextFrames: Int,
        trailingContextFrames: Int,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = alignSource(text, samples, languageTag, leadingContextFrames, trailingContextFrames, null, false, false, checkActive)

    override fun alignNeighborhood(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        neighborhood: PocketCaptionNeighborhood,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = alignSource(text, samples, languageTag, 0, 0, neighborhood, false, false, checkActive)

    override fun alignPrefix(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        leadingContextFrames: Int,
        finalSource: Boolean,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = alignSource(text, samples, languageTag, leadingContextFrames, 0, null, true, finalSource, checkActive)

    private fun alignSource(
        text: String,
        samples: FloatArray,
        languageTag: String?,
        leadingContextFrames: Int,
        trailingContextFrames: Int,
        neighborhood: PocketCaptionNeighborhood?,
        openPrefix: Boolean,
        finalSource: Boolean,
        checkActive: () -> Unit
    ): PocketCaptionAlignment = synchronized(operationLock) {
        check(!closed && native != null)
        checkActive()
        if (openPrefix && !supportsOpenPrefix) return@synchronized PocketCaptionAlignment(PocketCaptionStatus.PHRASE_TIMING)
        if (languageTag == null || !PocketForcedAlignmentModelStore.supportsLanguage(languageTag)) {
            return@synchronized PocketCaptionAlignment(PocketCaptionStatus.UNSUPPORTED_LANGUAGE)
        }
        val maximumFrames = if (openPrefix) PocketForcedAlignment.MAX_PREFIX_SECONDS * VOICE_PCM_SAMPLE_RATE else PocketCaptionPolicy.MAX_PHRASE_FRAMES
        if (samples.size !in 1..maximumFrames) return@synchronized PocketCaptionAlignment(PocketCaptionStatus.AUDIO_LIMIT)
        if (
            leadingContextFrames !in 0..VOICE_PCM_SAMPLE_RATE / 2 ||
            trailingContextFrames !in 0..VOICE_PCM_SAMPLE_RATE / 2 ||
            leadingContextFrames.toLong() + trailingContextFrames >= samples.size
        ) {
            return@synchronized PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
        }
        if (!samples.all(Float::isFinite)) return@synchronized PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
        val neighborhoodRequest = if (neighborhood != null) {
            PocketForcedCaptionSource.prepareNeighborhood(text, vocabulary, neighborhood)
                ?: return@synchronized PocketCaptionAlignment(PocketCaptionStatus.UNSUPPORTED_TEXT)
        } else {
            null
        }
        val request = neighborhoodRequest?.source ?: PocketForcedCaptionSource.prepare(text, vocabulary)
            ?: return@synchronized PocketCaptionAlignment(PocketCaptionStatus.UNSUPPORTED_TEXT)
        if (openPrefix && request.words.size > PocketForcedAlignment.MAX_PREFIX_WORDS) return@synchronized PocketCaptionAlignment(PocketCaptionStatus.TEXT_LIMIT)
        val result = try {
            PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.ALIGNING) {
                checkActive()
                if (admission?.invoke(true) != true) return@cancellable null
                val engine = checkNotNull(native)
                val result = if (openPrefix) {
                    engine.alignPrefix(samples, VOICE_PCM_SAMPLE_RATE, request.tokenIds, request.wordIndices, leadingContextFrames, finalSource)
                } else if (neighborhoodRequest != null) {
                    engine.alignNeighborhood(samples, VOICE_PCM_SAMPLE_RATE, request.tokenIds, request.wordIndices, neighborhoodRequest.firstRequiredWord, neighborhoodRequest.endRequiredWord)
                } else {
                    engine.alignWindow(samples, VOICE_PCM_SAMPLE_RATE, request.tokenIds, request.wordIndices, leadingContextFrames, trailingContextFrames)
                }
                result.also { checkActive() }
            }
        } catch (failure: PocketForcedAlignment.Failure) {
            if (failure.code == "CAPTION_ALIGNMENT_CANCELLED") throw CancellationException("Pocket caption alignment cancelled").also { it.initCause(failure) }
            throw failure
        } ?: return@synchronized PocketCaptionAlignment(PocketCaptionStatus.MEMORY_NOT_ADMITTED)
        checkActive()
        validate(neighborhoodRequest?.target ?: request, samples.size, result, openPrefix)
    }

    override fun cancel() {
        native?.cancel()
    }

    override fun close() = synchronized(operationLock) {
        retirementFailure?.let { throw PocketCaptionCleanupFailure(this, it) }
        if (closed) return@synchronized
        try {
            native?.let { current -> PocketCaptionNativeGate.exclusive { current.close() } }
        } catch (failure: Throwable) {
            retirementFailure = failure
            onNativeCleanupFailed(this)
            throw PocketCaptionCleanupFailure(this, failure)
        }
        native = null
        closed = true
        lease.close()
    }

    private fun validate(request: PocketForcedCaptionRequest, frames: Int, result: PocketForcedAlignment.Result, openPrefix: Boolean = false): PocketCaptionAlignment {
        val status = when (result.status) {
            "ALIGNED" -> PocketCaptionStatus.ALIGNED
            "PREFIX_PENDING" -> if (openPrefix) PocketCaptionStatus.BUFFERING else PocketCaptionStatus.NATIVE_ERROR
            "SILENCE", "TEXT_MISMATCH", "NO_PATH", "AMBIGUOUS_SOURCE" -> PocketCaptionStatus.ACOUSTIC_REJECTION
            "INVALID_TARGET" -> PocketCaptionStatus.UNSUPPORTED_TEXT
            "AUDIO_LIMIT" -> PocketCaptionStatus.AUDIO_LIMIT
            "INVALID_AUDIO", "BOUNDARY_TRUNCATED" -> PocketCaptionStatus.INVALID_TIMING
            else -> PocketCaptionStatus.NATIVE_ERROR
        }
        if (status != PocketCaptionStatus.ALIGNED) return PocketCaptionAlignment(status)
        val count = if (openPrefix) result.tokenStartFrames.size else request.tokenIds.size
        if (count !in 1..request.tokenIds.size) return PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
        val lastWord = request.wordIndices[count - 1]
        // The native result is an exact prefix of this immutable source request.
        // Ending on a separator or inside the same word cannot publish that word.
        if (lastWord < 0 || openPrefix && request.wordIndices.drop(count).any { it == lastWord }) {
            return PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
        }
        val acceptedWords = if (openPrefix) request.words.take(lastWord + 1) else request.words
        if (result.inputSampleRate != VOICE_PCM_SAMPLE_RATE ||
            result.inputFrames != frames ||
            result.analysisFrames < PocketForcedAlignment.RECEPTIVE_FIELD ||
            result.analysisFrames > PocketForcedAlignment.SAMPLE_RATE * PocketForcedAlignment.MAX_SECONDS ||
            abs(result.analysisFrames.toLong() * VOICE_PCM_SAMPLE_RATE - frames.toLong() * PocketForcedAlignment.SAMPLE_RATE) > VOICE_PCM_SAMPLE_RATE ||
            result.emissionFrames != (result.analysisFrames - PocketForcedAlignment.RECEPTIVE_FIELD) / PocketForcedAlignment.FRAME_STRIDE + 1 ||
            result.tokenStartFrames.size != count ||
            result.tokenEndFrames.size != count ||
            result.tokenScores.size != count ||
            !result.pathScore.isFinite() ||
            !result.pathGap.isFinite() ||
            result.pathGap < 0 ||
            !result.textAgreement.isFinite() ||
            result.textAgreement !in 0f..1f ||
            !result.minimumWordScore.isFinite() ||
            result.minimumWordScore !in 0f..1f ||
            result.inferenceMicros < 0 ||
            result.alignmentMicros < 0
        ) {
            return PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
        }

        val starts = IntArray(acceptedWords.size) { -1 }
        val ends = IntArray(acceptedWords.size)
        var previousEnd = 0
        for (index in 0 until count) {
            val start = result.tokenStartFrames[index]
            val end = result.tokenEndFrames[index]
            val score = result.tokenScores[index]
            if (start < previousEnd || end <= start || end > frames || !score.isFinite() || score !in 0f..1f) {
                return PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
            }
            val word = request.wordIndices[index]
            if (word >= 0) {
                if (score <= 0) return PocketCaptionAlignment(PocketCaptionStatus.ACOUSTIC_REJECTION)
                if (starts[word] == -1) starts[word] = start
                ends[word] = end
            }
            previousEnd = end
        }
        if (starts.any { it < 0 }) return PocketCaptionAlignment(PocketCaptionStatus.INVALID_TIMING)
        val cues = acceptedWords.mapIndexed { index, word ->
            VoiceWordCue(word.startByte, word.endByte, starts[index].toLong(), ends[index].toLong(), VoiceWordCueProvenance.FORCED_ALIGNMENT)
        }
        return PocketCaptionAlignment(PocketCaptionStatus.ALIGNED, cues)
    }

    companion object {
        const val IMPLEMENTATION_ID = "${PocketForcedAlignment.RUNTIME_ID}:${PocketForcedCaptionSource.IMPLEMENTATION_ID}"

        fun open(
            store: PocketForcedAlignmentModelStore,
            checkActive: () -> Unit,
            onNativeCleanupFailed: (Any) -> Unit = {},
            admission: ((Boolean) -> Boolean)? = null
        ): PocketForcedCaptionAligner? {
            checkActive()
            val lease = store.acquire() ?: return null
            val vocabulary = try {
                PocketForcedCaptionVocabulary.read(File(lease.directory, PocketForcedAlignmentModelStore.TOKENS_FILE))
            } catch (failure: Throwable) {
                lease.close()
                throw failure
            }
            return open(lease, vocabulary, checkActive, onNativeCleanupFailed, admission)
        }

        internal fun open(
            lease: PocketForcedAlignmentModelStore.ModelLease,
            vocabulary: PocketForcedCaptionVocabulary,
            checkActive: () -> Unit,
            onNativeCleanupFailed: (Any) -> Unit = {},
            admission: ((Boolean) -> Boolean)? = null,
            nativeFactory: (File) -> PocketForcedCaptionNativeApi = ::JniPocketForcedCaptionNativeApi
        ): PocketForcedCaptionAligner {
            val aligner = PocketForcedCaptionAligner(lease, vocabulary, admission, onNativeCleanupFailed)
            try {
                PocketCaptionNativeGate.cancellable(checkActive, PocketCaptionWorkPhase.CONSTRUCTING) {
                    checkActive()
                    if (admission?.invoke(false) != true) throw PocketCaptionUnavailable(PocketCaptionStatus.MEMORY_NOT_ADMITTED)
                    aligner.native = nativeFactory(File(lease.directory, PocketForcedAlignmentModelStore.MODEL_FILE))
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

/** Native boundary injection tests ownership and source policy without substituting fake acoustics. */
internal interface PocketForcedCaptionNativeApi : AutoCloseable {
    val supportsOpenPrefix: Boolean get() = false
    fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray): PocketForcedAlignment.Result
    fun alignWindow(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, leadingContextFrames: Int, trailingContextFrames: Int): PocketForcedAlignment.Result =
        align(samples, sampleRate, tokens, words)
    fun alignNeighborhood(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, firstRequiredWord: Int, endRequiredWord: Int): PocketForcedAlignment.Result =
        throw UnsupportedOperationException("Known source alignment is not available")
    fun alignPrefix(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, leadingContextFrames: Int, finalSource: Boolean): PocketForcedAlignment.Result =
        throw UnsupportedOperationException("Open prefix alignment is not available")
    fun cancel()
}

private class JniPocketForcedCaptionNativeApi(model: File) : PocketForcedCaptionNativeApi {
    private val native = PocketForcedAlignment(model.absolutePath, 2)
    override val supportsOpenPrefix: Boolean get() = native.supports(PocketForcedAlignment.Capability.OPEN_PREFIX)
    override fun align(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray) = native.align(samples, sampleRate, tokens, words)
    override fun alignWindow(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, leadingContextFrames: Int, trailingContextFrames: Int) =
        native.alignWindow(samples, sampleRate, tokens, words, leadingContextFrames, trailingContextFrames)
    override fun alignNeighborhood(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, firstRequiredWord: Int, endRequiredWord: Int) =
        native.alignNeighborhood(samples, sampleRate, tokens, words, firstRequiredWord, endRequiredWord)
    override fun alignPrefix(samples: FloatArray, sampleRate: Int, tokens: IntArray, words: IntArray, leadingContextFrames: Int, finalSource: Boolean) =
        native.alignPrefix(samples, sampleRate, tokens, words, leadingContextFrames, finalSource)
    override fun cancel() = native.cancel()
    override fun close() = native.close()
}
