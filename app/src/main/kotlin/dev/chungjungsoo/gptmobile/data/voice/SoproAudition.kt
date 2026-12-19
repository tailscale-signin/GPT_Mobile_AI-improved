package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Explicit local experiment, not a reply backend or a native-listener qualification. */
internal object SoproAudition {
    val phrases = listOf(
        "short" to "Olá. Tudo bem?",
        "regional" to "Bom dia! Amanhã vamos passear pela Ribeira Grande e pelas Furnas.",
        "conversation" to "Queres vir comigo amanhã? Podemos tomar um café e conversar um bocadinho.",
        "streaming" to "Quando o sol nasce sobre a ilha, gosto de caminhar junto ao mar e ouvir as ondas a chegar à costa. Depois passo pelas ruas pequenas, cumprimento os vizinhos e paro numa pastelaria para tomar um café. Ao fim da tarde encontro os amigos na praça, conversamos sobre a família, o trabalho e os planos para o fim de semana, enquanto a brisa do Atlântico refresca a cidade."
    )

    val phraseOptions = listOf(
        "short" to "Short phrase",
        "regional" to "Regional vocabulary",
        "conversation" to "Conversation",
        "streaming" to "Long streaming test"
    )

    private val busy = AtomicBoolean()
    private val retained = AtomicReference<Any?>(null)

    data class Result(
        val wav: ByteArray,
        val elapsedMs: Long,
        val firstPcmMs: Long,
        val metrics: SoproSignalMetrics,
        val segmentTrace: List<SoproSegmentTrace>
    ) {
        val frames get() = metrics.frames
        val rms get() = metrics.rms
        val peak get() = metrics.peak
    }

    fun run(context: Context, store: SoproCandidateModelStore, reference: FloatArray, phraseId: String, checkActive: () -> Unit): Result {
        require(phrases.any { it.first == phraseId }) { "SOPRO_AUDITION_PHRASE" }
        check(retained.get() == null) { "SOPRO_NATIVE_RETIREMENT_UNCONFIRMED" }
        check(busy.compareAndSet(false, true)) { "SOPRO_AUDITION_BUSY" }
        try {
            return VoiceNativeEngineGate.exclusive {
                checkActive()
                check(retained.get() == null) { "SOPRO_NATIVE_RETIREMENT_UNCONFIRMED" }
                val text = phrases.first { it.first == phraseId }.second
                val validator = VoiceStreamFrames(text)
                val pcm = FloatArray(VoiceStreamFrames.MAX_STREAM_FRAMES.toInt())
                var count = 0
                var firstPcmMs: Long? = null
                val segmentTrace = mutableListOf<SoproSegmentTrace>()
                val started = System.nanoTime()
                store.createEngine(
                    context,
                    4,
                    reference,
                    1729L,
                    { retained.set(it) },
                    checkActive,
                    { trace -> segmentTrace.add(trace) }
                ).use { engine ->
                    engine.stream(text, 0, 1f) { chunk ->
                        checkActive()
                        validator.accept(chunk)
                        if (chunk.samples.isNotEmpty() && firstPcmMs == null) firstPcmMs = (System.nanoTime() - started) / 1_000_000
                        require(chunk.samples.size <= pcm.size - count) { "SOPRO_REPLY_FRAME_LIMIT" }
                        for (sample in chunk.samples) {
                            require(sample.isFinite() && abs(sample) < 1f) { "SOPRO_PCM_INVALID" }
                        }
                        chunk.samples.copyInto(pcm, count)
                        count += chunk.samples.size
                        true
                    }
                    validator.finish()
                }
                checkActive()
                val elapsed = (System.nanoTime() - started) / 1_000_000
                val samples = pcm.copyOf(count)
                val (wav, metrics) = SoproAuditionWav.encodeMeasured(samples, checkActive)
                Result(wav, elapsed, requireNotNull(firstPcmMs), metrics, segmentTrace.toList())
            }
        } finally {
            busy.set(false)
        }
    }
}
