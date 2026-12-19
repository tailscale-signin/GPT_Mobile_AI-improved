package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Actual merged CPU AR graph. Bind buffer_index to semantic args_N/output_N using
 * the pinned R6 descriptor, rather than guessing graph argument order.
 */
internal class SoproLiteRtAr private constructor(
    private val environment: Environment,
    private val model: CompiledModel,
    private val signatures: Map<String, Buffers>
) : AutoCloseable {
    private var closed = false
    private var retirementFailed = false

    private data class Tensor(val semanticIndex: Int, val elements: Int)
    private data class Buffers(
        val inputs: List<TensorBuffer>,
        val outputs: List<TensorBuffer>,
        val inputSpec: List<Tensor>,
        val outputSpec: List<Tensor>
    )

    @Synchronized
    fun generate(
        prefix: SoproArHost.Prefix,
        tables: SoproEmbeddingTables,
        maxSteps: Int,
        checkActive: () -> Unit,
        uniform: () -> Double
    ): SoproArHost.Generation {
        check(!closed && !retirementFailed) { "SOPRO_AR_UNAVAILABLE" }
        checkActive()
        // All cache state is scoped to this invocation, never reused across references.
        val cache = SoproArHost.Cache()
        val first = call("prefill", listOf(prefix.embeddings, prefix.bias(), prefix.selector()), checkActive)
        cache.initialize(first[1], first[2], prefix.length, checkActive)
        return SoproArHost.generate(first[0], maxSteps, checkActive, uniform) { token ->
            val position = cache.position
            val (cosine, sine) = SoproArHost.rotary(position)
            val next = call("step", listOf(tables.semantic(intArrayOf(token)), cosine, sine, SoproArHost.stepBias(position), cache.keys, cache.values), checkActive)
            cache.append(next[1], next[2], checkActive)
            next[0]
        }
    }

    private fun call(signature: String, args: List<FloatArray>, checkActive: () -> Unit): List<FloatArray> {
        val buffers = signatures.getValue(signature)
        require(args.size == buffers.inputSpec.size)
        buffers.inputSpec.forEachIndexed { index, spec ->
            checkActive()
            val value = args[spec.semanticIndex]
            require(value.size == spec.elements) { "SOPRO_AR_INPUT_SHAPE" }
            buffers.inputs[index].writeFloat(value)
        }
        checkActive()
        model.run(buffers.inputs, buffers.outputs, signature)
        checkActive()
        val result = arrayOfNulls<FloatArray>(buffers.outputSpec.size)
        buffers.outputSpec.forEachIndexed { index, spec ->
            checkActive()
            val value = buffers.outputs[index].readFloat()
            require(value.size == spec.elements && value.all(Float::isFinite)) { "SOPRO_AR_OUTPUT_INVALID" }
            result[spec.semanticIndex] = value
        }
        return result.map { requireNotNull(it) }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        check(!retirementFailed) { "SOPRO_AR_RETIREMENT_UNCONFIRMED" }
        try {
            signatures.values.forEach { (it.inputs + it.outputs).forEach(TensorBuffer::close) }
            model.close()
            environment.close()
            closed = true
        } catch (error: Throwable) {
            retirementFailed = true
            throw SoproGraphRetirementFailure(listOf(this, model, environment, signatures), error)
        }
    }

    companion object {
        private const val CONTRACT_BYTES = 93_961L
        private const val CONTRACT_HASH = "6fbc6bb3e96ba84d8a0e0ebb11668e15062cf9c76d56dde13f5ac12665bd4820"
        private const val GRAPH_BYTES = 55_249_192L
        private const val GRAPH_HASH = "3d80c19472006c6e6602977629f6419c33903fd12a12924c65407b03cf941f2e"
        private const val GRAPH = "r6/int8/sopro_ar_merged_i8native.tflite"

        /** Caller owns an immutable asset lease and has admitted graph, cache and tensor memory. */
        fun open(context: Context, directory: File, threads: Int, checkActive: () -> Unit): SoproLiteRtAr {
            require(threads in 1..8)
            val contract = File(directory, "contract_r6.json")
            val graph = File(directory, GRAPH)
            verify(contract, CONTRACT_BYTES, CONTRACT_HASH, checkActive)
            verify(graph, GRAPH_BYTES, GRAPH_HASH, checkActive)
            val models = JSONObject(contract.readText()).getJSONArray("models")
            val spec = (0 until models.length()).map(models::getJSONObject).single {
                it.getString("graph") == "ar_merged" && it.getString("path") == GRAPH
            }
            val descriptors = spec.getJSONArray("signatures")
            val names = (0 until descriptors.length()).map { descriptors.getJSONObject(it).getString("name") }
            require(names.size == 2 && names.toSet() == setOf("prefill", "step")) { "SOPRO_AR_SIGNATURE" }
            checkActive()
            val environment = Environment.create(context, emptyMap())
            var model: CompiledModel? = null
            val allocated = mutableListOf<TensorBuffer>()
            try {
                val options = CompiledModel.Options(Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = threads)
                }
                val opened = CompiledModel.create(graph.absolutePath, options, environment).also { model = it }
                val bindings = LinkedHashMap<String, Buffers>()
                for (index in names.indices) {
                    checkActive()
                    val name = names[index]
                    val descriptor = descriptors.getJSONObject(index)
                    val ins = tensors(descriptor, "inputs", "args_")
                    val outs = tensors(descriptor, "outputs", "output_")
                    val expectedIn = if (name == "prefill") listOf(256 * 512, 256 * 256, 256) else listOf(512, 64, 64, 1_024, 96 * 1_024 * 64, 96 * 1_024 * 64)
                    val expectedOut = if (name == "prefill") listOf(4_377, 96 * 256 * 64, 96 * 256 * 64) else listOf(4_377, 96 * 64, 96 * 64)
                    require(ins.sortedBy { it.semanticIndex }.map { it.elements } == expectedIn)
                    require(outs.sortedBy { it.semanticIndex }.map { it.elements } == expectedOut)
                    val inputs = opened.createInputBuffers(name).also(allocated::addAll)
                    val outputs = opened.createOutputBuffers(name).also(allocated::addAll)
                    require(inputs.size == ins.size && outputs.size == outs.size)
                    bindings[name] = Buffers(inputs, outputs, ins, outs)
                }
                checkActive()
                return SoproLiteRtAr(environment, opened, bindings)
            } catch (error: Throwable) {
                try {
                    allocated.forEach(TensorBuffer::close)
                    model?.close()
                    environment.close()
                } catch (cleanup: Throwable) {
                    throw SoproGraphRetirementFailure(listOf(allocated, model, environment, error), cleanup)
                }
                throw error
            }
        }

        private fun tensors(spec: JSONObject, field: String, prefix: String): List<Tensor> {
            val array = spec.getJSONArray(field)
            val rows = (0 until array.length()).map(array::getJSONObject).sortedBy { it.getInt("buffer_index") }
            val result = rows.mapIndexed { index, row ->
                require(row.getInt("buffer_index") == index && row.getString("dtype") == "float32")
                val name = row.getString("name")
                require(name.startsWith(prefix))
                val bytes = row.getInt("buffer_bytes")
                require(bytes > 0 && bytes % 4 == 0)
                Tensor(name.removePrefix(prefix).toInt(), bytes / 4)
            }
            require(result.map { it.semanticIndex }.sorted() == rows.indices.toList())
            return result
        }

        private fun verify(file: File, size: Long, hash: String, checkActive: () -> Unit) {
            checkActive()
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == size) { "SOPRO_AR_ASSET" }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { source ->
                val block = ByteArray(64 * 1_024)
                while (true) {
                    checkActive()
                    val count = source.read(block)
                    if (count < 0) break
                    digest.update(block, 0, count)
                }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == hash) { "SOPRO_AR_ASSET_HASH" }
        }
    }
}
