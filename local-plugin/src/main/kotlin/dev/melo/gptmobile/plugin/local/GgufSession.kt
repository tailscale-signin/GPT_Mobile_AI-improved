package dev.melo.gptmobile.plugin.local

import dev.chungjungsoo.gptmobile.data.localruntime.Utf8GenerationDecoder
import dev.melo.gguf.GgufNative
import org.json.JSONObject

internal class GgufSession : BackendSession {
    override val family = "LLAMA_CPP"
    private var handle = 0L
    private var config: JSONObject? = null
    private val history = mutableListOf<Pair<String, String>>()

    private fun <T> native(request: Exchange, block: (Long) -> T): T {
        val engine = handle
        val id = GgufNative.nextOperationId()
        GgufNative.prepareOperation(engine, id)
        request.onCancel { GgufNative.cancelOperation(engine, id) }
        try {
            check(!request.cancelled)
            return block(id)
        } finally {
            request.onCancel(null)
        }
    }

    override fun initialize(request: Exchange, path: String, spec: JSONObject, receipt: JSONObject) {
        val requested = spec.getString("accelerator")
        val backend = if (requested == "auto") "cpu" else requested
        require(backend in setOf("cpu", "gpu", "opencl"))
        val threads = spec.optInt("cpuThreads", 4).coerceIn(1, 64)
        val batch = spec.optInt("ggufBatchTokens", 256).coerceIn(1, 256)
        handle = native(request) { id ->
            receipt.put("nativeOperationId", id)
            GgufNative.loadBackendProgress(
                path.toByteArray(),
                spec.getInt("maxTokens"),
                threads,
                if (backend == "cpu") 0 else spec.optInt("ggufGpuLayers", 8).coerceIn(1, 256),
                id,
                spec.optInt("ggufPromptThreads", threads).coerceIn(1, 64),
                batch,
                spec.optInt("ggufMicroBatchTokens", 128).coerceIn(1, batch),
                { phase, fraction, elapsed ->
                    val progress = JSONObject().put("stage", phase).put("operationId", id).put("elapsedMs", elapsed)
                    if (fraction in 0f..1f) progress.put("loadFraction", fraction.toDouble())
                    request.reply("LOAD_PROGRESS", fields = JSONObject().put("nativeProgress", progress))
                },
                backend
            )
        }
        check(handle != 0L)
        val facts = JSONObject(GgufNative.engineReceipt(handle))
        val layers = facts.optionalInt("actualRepeatingLayers")
        val observed = if (layers == 0) "cpu" else facts.optString("backend", backend)
        spec.put("accelerator", observed)
        receipt.put("runtimeRevision", GgufNative.REVISION).put("actualBackend", observed)
            .put("actualOffloadLayers", layers).put("driverIdentity", facts.optString("driver"))
            .put("cpuThreads", facts.optionalInt("threads")).put("promptThreads", facts.optionalInt("promptThreads"))
    }

    override fun open(configuration: JSONObject) {
        require(configuration.optJSONArray("tools").objects().isEmpty() && !configuration.optBoolean("constrained"))
        require(!configuration.has("finalResponseSchemaJson") && !configuration.optBoolean("thinking"))
        closeConversation()
        configuration.optString("systemPrompt").takeIf { it.isNotBlank() }?.let { history.add("system" to it) }
        configuration.optJSONArray("history").objects().forEach { message ->
            require((message.optJSONArray("images")?.length() ?: 0) == 0)
            history.add((if (message.getString("role") == "MODEL") "assistant" else "user") to message.getString("text"))
        }
        config = configuration
    }

    override fun generate(request: Exchange): JSONObject {
        val settings = checkNotNull(config)
        val sampler = settings.getJSONObject("sampler")
        val prompt = request.packet.optString("text")
        require((request.packet.optJSONArray("images")?.length() ?: 0) == 0)
        val messages = history + ("user" to prompt)
        val decoder = Utf8GenerationDecoder()
        val answer = StringBuilder()
        val counts = native(request) { id ->
            GgufNative.generateBudgeted(
                handle,
                messages.map { it.first }.toTypedArray(),
                messages.map { it.second.toByteArray() }.toTypedArray(),
                settings.optInt("outputTokens", 512),
                sampler.getInt("topK").coerceIn(1, 1024),
                sampler.getDouble("topP").toFloat().coerceIn(0f, 1f),
                sampler.getDouble("temperature").toFloat().coerceIn(0f, 5f),
                { bytes ->
                    val chunk = decoder.append(bytes)
                    if (!request.cancelled && chunk.isNotEmpty()) {
                        if (answer.isEmpty()) request.reply("PHASE", "GENERATING")
                        check(answer.length + chunk.length <= 4 * 1024 * 1024)
                        request.chunk(chunk)
                        answer.append(chunk)
                    }
                    !request.cancelled
                },
                { stage, total, processed, sampled, elapsed, code ->
                    val progress = JSONObject().put("operationId", id).put("stage", stage)
                        .put("promptTokens", total).put("processedTokens", processed).put("sampledTokens", sampled)
                        .put("elapsedMs", elapsed).put("nativeCode", code)
                    request.reply("PHASE", if (sampled > 0) "GENERATING" else "PREFILL", JSONObject().put("nativeProgress", progress))
                },
                request.packet.optInt("safetyTokens", 0),
                id
            )
        }
        check(counts.size >= 5 && counts[4] in 0L..1L && decoder.isComplete()) { "GGUF generation was interrupted" }
        if (counts[4] == 0L) {
            history.add("user" to prompt)
            history.add("assistant" to answer.toString())
        }
        val metrics = JSONObject().put("prefillTokens", counts[0]).put("decodeTokens", counts[1])
            .put("prefillTokensPerSecond", if (counts[2] > 0) (counts.getOrNull(6) ?: counts[0]) * 1000.0 / counts[2] else 0.0)
            .put("decodeTokensPerSecond", if (counts[3] > 0) counts[1] * 1000.0 / counts[3] else 0.0)
            .put("prefillDurationMs", counts[2]).put("decodeDurationMs", counts[3])
        return JSONObject().put("native", metrics).put("metricSource", "native_segment").put("totalCharacters", answer.length)
            .put("finishReason", if (counts[4] == 0L) "eos" else "output_limit")
    }

    override fun closeConversation() {
        config = null
        history.clear()
    }

    override fun close() {
        closeConversation()
        if (handle != 0L) GgufNative.unload(handle)
        handle = 0
    }
}
