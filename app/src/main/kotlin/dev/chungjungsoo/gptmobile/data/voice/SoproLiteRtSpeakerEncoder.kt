package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** Shape and order from the pinned Sopro serving_default speaker encoder contract. */
internal data class SoproSpeakerFeatures(
    val identity: FloatArray,
    val style: FloatArray,
    val control: FloatArray,
    val condition: FloatArray
) {
    companion object {
        fun fromOutputs(outputs: List<FloatArray>): SoproSpeakerFeatures {
            require(outputs.size == 4) { "SOPRO_SPEAKER_OUTPUT_COUNT" }
            val sizes = listOf(192, 128, 8, 512)
            require(outputs.zip(sizes).all { (values, size) -> values.size == size && values.all(Float::isFinite) }) { "SOPRO_SPEAKER_OUTPUT_INVALID" }
            require(outputs[0].any { it != 0f }) { "SOPRO_SPEAKER_IDENTITY_EMPTY" }
            return SoproSpeakerFeatures(outputs[0].copyOf(), outputs[1].copyOf(), outputs[2].copyOf(), outputs[3].copyOf())
        }
    }
}

/** Real CPU graph entry point for the reference conditioning stage; not a full TTS session. */
internal class SoproLiteRtSpeakerEncoder private constructor(
    private val environment: Environment,
    private val model: CompiledModel,
    private val inputs: List<TensorBuffer>,
    private val outputs: List<TensorBuffer>
) : AutoCloseable {
    private var retired = false
    private var cleanupFailed = false

    @Synchronized
    fun encode(mel: FloatArray, checkActive: () -> Unit): SoproSpeakerFeatures {
        check(!retired && !cleanupFailed) { "SOPRO_SPEAKER_UNAVAILABLE" }
        require(mel.size == 80 * 1_001 && mel.all(Float::isFinite)) { "SOPRO_SPEAKER_MEL_INVALID" }
        checkActive()
        inputs.single().writeFloat(mel)
        model.run(inputs, outputs)
        checkActive()
        return SoproSpeakerFeatures.fromOutputs(outputs.map { it.readFloat() })
    }

    @Synchronized
    override fun close() {
        if (retired) return
        check(!cleanupFailed) { "SOPRO_SPEAKER_RETIREMENT_UNCONFIRMED" }
        try {
            // The environment must outlive every buffer and the model.
            (inputs + outputs).forEach { it.close() }
            model.close()
            environment.close()
            retired = true
        } catch (error: Throwable) {
            cleanupFailed = true
            throw SoproGraphRetirementFailure(listOf(this, inputs, outputs, model, environment), error)
        }
    }

    companion object {
        const val GRAPH_BYTES = 6_516_144L
        const val GRAPH_SHA256 = "39f46f2b66bc6c3f73b48f69faf7e480efc72d3a20a5a0cca8b4ee325ecabd0e"

        /** Caller must hold the verified immutable installation lease throughout the graph lifetime. */
        fun open(context: Context, graph: File, threads: Int, checkActive: () -> Unit): SoproLiteRtSpeakerEncoder {
            require(threads in 1..8)
            checkActive()
            require(graph.isFile && !Files.isSymbolicLink(graph.toPath()) && graph.length() == GRAPH_BYTES) { "SOPRO_SPEAKER_GRAPH_INVALID" }
            val digest = MessageDigest.getInstance("SHA-256")
            graph.inputStream().buffered().use { input ->
                val block = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val read = input.read(block)
                    if (read < 0) break
                    digest.update(block, 0, read)
                }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == GRAPH_SHA256) { "SOPRO_SPEAKER_GRAPH_HASH" }
            checkActive()
            val environment = Environment.create(context, emptyMap())
            var model: CompiledModel? = null
            val buffers = mutableListOf<TensorBuffer>()
            try {
                val options = CompiledModel.Options(Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = threads)
                }
                val opened = CompiledModel.create(graph.absolutePath, options, environment).also { model = it }
                val inputs = opened.createInputBuffers().also(buffers::addAll)
                val outputs = opened.createOutputBuffers().also(buffers::addAll)
                require(inputs.size == 1 && outputs.size == 4) { "SOPRO_SPEAKER_GRAPH_SIGNATURE" }
                checkActive()
                return SoproLiteRtSpeakerEncoder(environment, opened, inputs, outputs)
            } catch (error: Throwable) {
                try {
                    buffers.forEach { it.close() }
                    model?.close()
                    environment.close()
                } catch (cleanup: Throwable) {
                    throw SoproGraphRetirementFailure(listOf(buffers, model, environment, error), cleanup)
                }
                throw error
            }
        }
    }
}

internal class SoproGraphRetirementFailure(val retainedResources: Any, cause: Throwable) :
    IllegalStateException("Sopro native graph retirement is unconfirmed.", cause)
