package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.util.IdentityHashMap
import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

internal data class SoproSegmentTrace(
    val segmentIndex: Int,
    val textTokenCount: Int,
    val generatedTokenCount: Int,
    val acousticFrameCapacity: Int,
    val acousticValidFrames: Int,
    val vocoderPath: String,
    val vocoderMelFrames: Int,
    val outputFrames: Int
)

/**
 * Candidate CPU chain, intended for controlled auditions only. The caller supplies an
 * authorized reference and an immutable verified installation lease, and admits memory
 * before every allocation phase. This is not a registered voice backend.
 */
internal class SoproLiteRtCandidateSession private constructor(
    private val context: Context,
    private val directory: File,
    private val threads: Int,
    private val referencePcm: FloatArray,
    private val admitMemory: (Long) -> Unit,
    private val seed: Long,
    private val onSegmentTrace: (SoproSegmentTrace) -> Unit
) : SoproCandidateSession {
    private var closed = false
    private var quarantine: Throwable? = null
    private var prepared: Prepared? = null
    private var tokenizer: SoproTokenizer? = null
    private var tables: SoproEmbeddingTables? = null
    private var dsp: SoproReferenceDsp? = null

    private data class Prepared(
        val referenceTokens: IntArray,
        val style: FloatArray,
        val condition: FloatArray,
        val acoustic: FloatArray,
        val levelDb: Double
    )

    @Synchronized
    override fun synthesize(text: String, language: String, checkActive: () -> Unit, emit: (FloatArray) -> Unit) {
        check(!closed && quarantine == null) { "SOPRO_SESSION_UNAVAILABLE" }
        require(language == "pt") { "SOPRO_LANGUAGE" }
        try {
            checkActive()
            // Conservative admission floors, not measured peak device residency.
            admitMemory(REFERENCE_ADMISSION)
            val tok = tokenizer ?: SoproTokenizer.open(File(directory, "host_assets/tokenizer.model")).also { tokenizer = it }
            // Preflight all exact source spans before expensive graph initialization.
            val segments = SoproTextSegments.plan(text, checkActive) { tok.encode(it, checkActive) }
            val embeddings = tables ?: SoproEmbeddingTables.open(File(directory, "host_assets/ar_tables_fp32.bin"), checkActive).also { tables = it }
            val frontend = dsp ?: SoproReferenceDsp.open(File(directory, "host_assets/dsp_constants_fp32.bin")).also { dsp = it }
            val reference = prepared ?: prepare(frontend, embeddings, checkActive).also { prepared = it }
            // Keep a single bounded source-level delivery. The playback adapter buffers
            // all segments before releasing any PCM, so failure never speaks half a reply.
            val random = SplittableRandom(seed)
            var totalFrames = 0L
            for ((segmentIndex, segment) in segments.withIndex()) {
                checkActive()
                admitMemory(AR_ADMISSION)
                val prefix = SoproArHost.prefix(
                    reference.style,
                    embeddings.text(segment.tokens),
                    embeddings.semantic(reference.referenceTokens.copyOf(120)),
                    embeddings.semantic(intArrayOf(SoproArHost.BOS))
                )
                val generated = SoproLiteRtAr.open(context, directory, threads, checkActive).use {
                    // Keep the API-31-compatible concrete receiver call rather than a
                    // method reference that resolves through the newer RandomGenerator API.
                    it.generate(prefix, embeddings, SoproArHost.MAX_STEPS, checkActive) { random.nextDouble() }
                }
                require(generated.endedByEos && generated.tokens.isNotEmpty()) { "SOPRO_INCOMPLETE_GENERATION" }
                val plan = SoproHostContract.plan(reference.referenceTokens, generated.tokens)
                admitMemory(ACOUSTIC_ADMISSION + plan.oneHotBytes * 2)
                val noise = noise(plan, random, checkActive)
                val acoustic = SoproLiteRtAcousticVocoder(context, directory, threads)
                val solved = acoustic.solve(plan, reference.acoustic, reference.condition, noise, checkActive)
                val mel = frontend.vocoderMel(plan, solved)
                checkActive()
                admitMemory(VOCODER_ADMISSION)
                val raw = acoustic.decode(mel, plan.vocoderFrames, checkActive)
                val pcm = SoproPcmPostprocess.apply(raw, reference.levelDb, checkActive)
                totalFrames += pcm.size
                require(totalFrames <= VoiceStreamFrames.MAX_STREAM_FRAMES) { "SOPRO_REPLY_FRAME_LIMIT" }
                checkActive()
                onSegmentTrace(
                    SoproSegmentTrace(
                        segmentIndex = segmentIndex,
                        textTokenCount = segment.tokens.size,
                        generatedTokenCount = generated.tokens.size,
                        acousticFrameCapacity = plan.frameCapacity,
                        acousticValidFrames = plan.validFrames,
                        vocoderPath = plan.vocoderPath.name,
                        vocoderMelFrames = plan.vocoderFrames,
                        outputFrames = pcm.size
                    )
                )
                checkActive()
                emit(pcm)
                checkActive()
            }
        } catch (error: Throwable) {
            if (hasRetirementFailure(error)) quarantine = error
            throw error
        }
    }

    private fun prepare(frontend: SoproReferenceDsp, embeddings: SoproEmbeddingTables, checkActive: () -> Unit): Prepared {
        val features = frontend.prepare(referencePcm, checkActive)
        val pin = SoproGraphPin(
            "wfp16/sopro_speaker_encoder_wfp16.tflite",
            6516144L,
            "39f46f2b66bc6c3f73b48f69faf7e480efc72d3a20a5a0cca8b4ee325ecabd0e"
        )
        val speaker = SoproCpuFloatGraph.open(
            context,
            directory,
            pin,
            SoproCpuFloatGraph.BASE_CONTRACT,
            threads,
            listOf(80 * 1_001),
            listOf(192, 128, 8, 512),
            checkActive
        ).use { SoproSpeakerFeatures.fromOutputs(it.invoke(listOf(features.speaker), checkActive)) }
        val semantic = SoproLiteRtReferenceGraph.open(context, directory, SoproReferenceGraph.SEMANTIC, threads, checkActive).use {
            it.referenceTokens(features.semantic, checkActive)
        }
        val style = SoproLiteRtReferenceGraph.open(context, directory, SoproReferenceGraph.STYLE, threads, checkActive).use {
            it.stylePrefix(embeddings.semantic(semantic.copyOf(160)), checkActive)
        }
        checkActive()
        return Prepared(semantic, style, speaker.condition, features.acoustic, features.levelDb)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        quarantine?.let { throw IllegalStateException("SOPRO_NATIVE_RETIREMENT_UNCONFIRMED", it) }
        referencePcm.fill(0f)
        prepared?.let {
            it.referenceTokens.fill(0)
            it.style.fill(0f)
            it.condition.fill(0f)
            it.acoustic.fill(0f)
        }
        prepared = null
        tokenizer = null
        tables = null
        dsp = null
        closed = true
    }

    companion object {
        const val REFERENCE_ADMISSION = 384L * 1_024 * 1_024
        const val AR_ADMISSION = 768L * 1_024 * 1_024
        const val ACOUSTIC_ADMISSION = 768L * 1_024 * 1_024
        const val VOCODER_ADMISSION = 512L * 1_024 * 1_024

        /**
         * Transfer a verified lease to the normal phrase-engine lifecycle. The reference must
         * already be authorized by the caller; no recording, cloning service or network is used.
         */
        fun createEngine(
            context: Context,
            directory: File,
            threads: Int,
            authorizedReferencePcm24: FloatArray,
            modelLease: AutoCloseable,
            admitMemory: (Long) -> Unit,
            onCleanupFailure: (Any) -> Unit,
            seed: Long,
            externalCheckActive: () -> Unit = {},
            onSegmentTrace: (SoproSegmentTrace) -> Unit = {}
        ): SoproCandidatePhraseEngine {
            require(threads in 1..8)
            require(directory.isDirectory && !Files.isSymbolicLink(directory.toPath())) { "SOPRO_INSTALLATION" }
            require(authorizedReferencePcm24.size in 240_000..480_000 && authorizedReferencePcm24.all { it.isFinite() && it in -1f..1f }) { "SOPRO_REFERENCE_PCM" }
            admitMemory(REFERENCE_ADMISSION)
            val session = SoproLiteRtCandidateSession(
                context.applicationContext,
                directory,
                threads,
                authorizedReferencePcm24.copyOf(),
                admitMemory,
                seed,
                onSegmentTrace
            )
            return SoproCandidatePhraseEngine(session, modelLease, onCleanupFailure, externalCheckActive)
        }

        internal fun noise(plan: SoproHostContract.AcousticPlan, random: SplittableRandom, checkActive: () -> Unit): FloatArray {
            val noise = FloatArray(100 * plan.frameCapacity)
            for (band in 0 until 100) {
                checkActive()
                for (frame in 0 until plan.validFrames) {
                    val u = maxOf(random.nextDouble(), 1e-15)
                    val v = random.nextDouble()
                    noise[band * plan.frameCapacity + frame] = (sqrt(-2.0 * ln(u)) * cos(2.0 * PI * v)).toFloat()
                }
            }
            return noise
        }

        /** Nested use{} blocks can suppress a retirement error under a synthesis error. */
        internal fun hasRetirementFailure(error: Throwable): Boolean {
            val seen = IdentityHashMap<Throwable, Boolean>()
            val pending = ArrayDeque<Throwable>()
            pending.add(error)
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                if (seen.put(next, true) != null) continue
                if (next is SoproGraphRetirementFailure) return true
                next.cause?.let { pending.add(it) }
                next.suppressed.forEach { pending.add(it) }
            }
            return false
        }
    }
}
