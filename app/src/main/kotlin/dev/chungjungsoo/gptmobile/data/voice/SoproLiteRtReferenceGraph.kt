package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** The single-input/single-output reference graphs have no ambiguous buffer ordering. */
internal enum class SoproReferenceGraph(
    val relativePath: String,
    val bytes: Long,
    val sha256: String,
    val inputSize: Int,
    val outputSize: Int
) {
    SEMANTIC(
        "r6/wfp16/sopro_semantic_encoder_wfp16.tflite",
        41_371_840L,
        "0b1af43d356f225b3707746364b23187b18fcdb59318c0369a5596482d431484",
        80 * 1_002,
        235 * 27
    ),
    STYLE(
        "r9/fp32/sopro_style_prefix_fp32.tflite",
        3_193_116L,
        "5dbe43a551015ab2a03451a015918dfeaa550e9456f0d277a7646db92769eaf5",
        160 * 512,
        8 * 512
    )
}

/** CPU reference-encoding stage. The caller retains its immutable model installation lease. */
internal class SoproLiteRtReferenceGraph private constructor(
    private val kind: SoproReferenceGraph,
    private val environment: Environment,
    private val model: CompiledModel,
    private val inputs: List<TensorBuffer>,
    private val outputs: List<TensorBuffer>
) : AutoCloseable {
    private var closed = false
    private var retirementFailed = false

    @Synchronized
    fun referenceTokens(whisperMel: FloatArray, checkActive: () -> Unit): IntArray {
        check(kind == SoproReferenceGraph.SEMANTIC)
        return SoproHostContract.decodeReference(run(whisperMel, checkActive))
    }

    @Synchronized
    fun stylePrefix(semanticEmbeddings: FloatArray, checkActive: () -> Unit): FloatArray {
        check(kind == SoproReferenceGraph.STYLE)
        return run(semanticEmbeddings, checkActive)
    }

    private fun run(values: FloatArray, checkActive: () -> Unit): FloatArray {
        check(!closed && !retirementFailed) { "SOPRO_REFERENCE_GRAPH_UNAVAILABLE" }
        require(values.size == kind.inputSize && values.all(Float::isFinite)) { "SOPRO_REFERENCE_INPUT" }
        checkActive()
        inputs.single().writeFloat(values)
        model.run(inputs, outputs)
        checkActive()
        val result = outputs.single().readFloat()
        require(result.size == kind.outputSize && result.all(Float::isFinite)) { "SOPRO_REFERENCE_OUTPUT" }
        return result
    }

    @Synchronized
    override fun close() {
        if (closed) return
        check(!retirementFailed) { "SOPRO_REFERENCE_RETIREMENT_UNCONFIRMED" }
        try {
            (inputs + outputs).forEach { it.close() }
            model.close()
            environment.close()
            closed = true
        } catch (error: Throwable) {
            retirementFailed = true
            throw SoproGraphRetirementFailure(listOf(this, model, environment, inputs, outputs), error)
        }
    }

    companion object {
        fun open(context: Context, directory: File, kind: SoproReferenceGraph, threads: Int, checkActive: () -> Unit): SoproLiteRtReferenceGraph {
            require(threads in 1..8)
            val file = File(directory, kind.relativePath)
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == kind.bytes) { "SOPRO_REFERENCE_FILE" }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val bytes = ByteArray(64 * 1_024)
                while (true) {
                    checkActive()
                    val n = input.read(bytes)
                    if (n < 0) break
                    digest.update(bytes, 0, n)
                }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == kind.sha256) { "SOPRO_REFERENCE_HASH" }
            checkActive()
            val environment = Environment.create(context, emptyMap())
            var model: CompiledModel? = null
            val allocated = mutableListOf<TensorBuffer>()
            try {
                val options = CompiledModel.Options(Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = threads)
                }
                val opened = CompiledModel.create(file.absolutePath, options, environment).also { model = it }
                val inputs = opened.createInputBuffers().also(allocated::addAll)
                val outputs = opened.createOutputBuffers().also(allocated::addAll)
                require(inputs.size == 1 && outputs.size == 1) { "SOPRO_REFERENCE_SIGNATURE" }
                checkActive()
                return SoproLiteRtReferenceGraph(kind, environment, opened, inputs, outputs)
            } catch (error: Throwable) {
                try {
                    allocated.forEach { it.close() }
                    model?.close()
                    environment.close()
                } catch (retirement: Throwable) {
                    throw SoproGraphRetirementFailure(listOf(allocated, model, environment, error), retirement)
                }
                throw error
            }
        }
    }
}
