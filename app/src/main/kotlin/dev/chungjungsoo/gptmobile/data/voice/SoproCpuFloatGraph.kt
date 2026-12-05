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

internal data class SoproTensorSlot(val index: Int, val name: String, val elements: Int)

/** Preserve the signature's buffer order even where several arrays have identical sizes. */
internal object SoproTensorOrder {
    fun permutation(slots: List<SoproTensorSlot>, prefix: String, expected: List<Int>): List<Int> {
        require(slots.size == expected.size)
        require(slots.map { it.index } == expected.indices.toList()) { "SOPRO_TENSOR_BUFFER_INDEX" }
        val indexes = slots.map { slot ->
            require(slot.name.startsWith(prefix))
            val index = slot.name.removePrefix(prefix).toIntOrNull()
            require(index != null && index in expected.indices && slot.elements == expected[index]) { "SOPRO_TENSOR_SHAPE" }
            index
        }
        require(indexes.sorted() == expected.indices.toList()) { "SOPRO_TENSOR_DUPLICATE" }
        return indexes
    }
}

/** Candidate graph pins are independent of runtime descriptor contents. */
internal data class SoproGraphPin(val path: String, val bytes: Long, val sha256: String)

internal class SoproCpuFloatGraph private constructor(
    private val environment: Environment,
    private val model: CompiledModel,
    private val inputs: List<TensorBuffer>,
    private val outputs: List<TensorBuffer>,
    private val inputOrder: List<Int>,
    private val outputOrder: List<Int>,
    private val inputSizes: List<Int>,
    private val outputSizes: List<Int>
) : AutoCloseable {
    private var closed = false
    private var retirementFailed = false

    @Synchronized
    fun invoke(args: List<FloatArray>, checkActive: () -> Unit): List<FloatArray> {
        check(!closed && !retirementFailed) { "SOPRO_GRAPH_UNAVAILABLE" }
        require(args.size == inputSizes.size)
        inputOrder.forEachIndexed { buffer, argument ->
            checkActive()
            val values = args[argument]
            require(values.size == inputSizes[argument] && values.all(Float::isFinite)) { "SOPRO_GRAPH_INPUT" }
            inputs[buffer].writeFloat(values)
        }
        checkActive()
        model.run(inputs, outputs, "serving_default")
        checkActive()
        val result = arrayOfNulls<FloatArray>(outputSizes.size)
        outputOrder.forEachIndexed { buffer, argument ->
            checkActive()
            val values = outputs[buffer].readFloat()
            require(values.size == outputSizes[argument] && values.all(Float::isFinite)) { "SOPRO_GRAPH_OUTPUT" }
            result[argument] = values
        }
        return result.map { requireNotNull(it) }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        check(!retirementFailed) { "SOPRO_GRAPH_RETIREMENT_UNCONFIRMED" }
        try {
            (inputs + outputs).forEach { it.close() }
            model.close()
            environment.close()
            closed = true
        } catch (error: Throwable) {
            retirementFailed = true
            throw SoproGraphRetirementFailure(listOf(this, inputs, outputs, model, environment), error)
        }
    }

    companion object {
        val BASE_CONTRACT = SoproGraphPin("contract.json", 98047L, "e4ea40c95fd2d3bbc937377e5f3734b89771b3c55fe4f778821a4d77a8442a6f")
        val R6_CONTRACT = SoproGraphPin("contract_r6.json", 93961L, "6fbc6bb3e96ba84d8a0e0ebb11668e15062cf9c76d56dde13f5ac12665bd4820")

        /**
         * Validate descriptor, graph and tensor shapes before any native allocation.
         * Caller retains the immutable asset lease and admits native/host memory first.
         */
        fun open(
            context: Context,
            directory: File,
            pin: SoproGraphPin,
            contract: SoproGraphPin,
            threads: Int,
            inputSizes: List<Int>,
            outputSizes: List<Int>,
            checkActive: () -> Unit
        ): SoproCpuFloatGraph {
            require(threads in 1..8)
            val descriptor = verify(directory, contract, checkActive)
            val file = verify(directory, pin, checkActive)
            val models = JSONObject(descriptor.readText()).getJSONArray("models")
            val entry = (0 until models.length()).map(models::getJSONObject).single { it.getString("path") == pin.path }
            // Both the descriptor and graph are independently pinned above. Do not
            // assume optional metadata fields are present in every contract version.
            val signatures = entry.getJSONArray("signatures")
            val signature = (0 until signatures.length()).map(signatures::getJSONObject).single { it.getString("name") == "serving_default" }
            val ins = SoproTensorOrder.permutation(slots(signature, "inputs"), "args_", inputSizes)
            val outs = SoproTensorOrder.permutation(slots(signature, "outputs"), "output_", outputSizes)
            checkActive()
            val environment = Environment.create(context, emptyMap())
            var model: CompiledModel? = null
            val allocated = mutableListOf<TensorBuffer>()
            try {
                val options = CompiledModel.Options(Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = threads)
                }
                val opened = CompiledModel.create(file.absolutePath, options, environment).also { model = it }
                val inputs = opened.createInputBuffers("serving_default").also(allocated::addAll)
                val outputs = opened.createOutputBuffers("serving_default").also(allocated::addAll)
                require(inputs.size == ins.size && outputs.size == outs.size) { "SOPRO_GRAPH_SIGNATURE" }
                checkActive()
                return SoproCpuFloatGraph(environment, opened, inputs, outputs, ins, outs, inputSizes, outputSizes)
            } catch (error: Throwable) {
                try {
                    allocated.forEach { it.close() }
                    model?.close()
                    environment.close()
                } catch (cleanup: Throwable) {
                    throw SoproGraphRetirementFailure(listOf(allocated, model, environment, error), cleanup)
                }
                throw error
            }
        }

        private fun slots(signature: JSONObject, field: String): List<SoproTensorSlot> {
            val array = signature.getJSONArray(field)
            return (0 until array.length()).map { index ->
                val row = array.getJSONObject(index)
                val bytes = row.getInt("buffer_bytes")
                require(row.getString("dtype") == "float32" && bytes > 0 && bytes % 4 == 0)
                SoproTensorSlot(row.getInt("buffer_index"), row.getString("name"), bytes / 4)
            }.sortedBy { it.index }
        }

        private fun verify(directory: File, pin: SoproGraphPin, checkActive: () -> Unit): File {
            checkActive()
            val file = File(directory, pin.path)
            require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() == pin.bytes) { "SOPRO_GRAPH_ASSET" }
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
            require(digest.digest().joinToString("") { "%02x".format(it) } == pin.sha256) { "SOPRO_GRAPH_ASSET_HASH" }
            return file
        }
    }
}
