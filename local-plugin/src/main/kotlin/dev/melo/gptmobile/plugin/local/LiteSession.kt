package dev.melo.gptmobile.plugin.local

import android.content.Context
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

@OptIn(ExperimentalApi::class)
internal class LiteSession(
    private val context: Context,
    private val digest: String,
    private val dispatch: () -> String
) : BackendSession {
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var responseFormat: ResponseFormat? = null
    private var npu = false
    private var speculative: Boolean? = null

    @Volatile private var exchange: Exchange? = null
    override val family get() = if (npu) "QUALCOMM_QNN" else "LITERT_LM"

    override fun initialize(request: Exchange, path: String, spec: JSONObject, receipt: JSONObject) {
        val accelerator = spec.getString("accelerator")
        npu = accelerator == "npu"
        speculative = spec.optionalBoolean("speculativeDecoding")
        fun backend(name: String) = when (name) {
            "npu" -> Backend.NPU(nativeLibraryDir = dispatch())
            "gpu" -> Backend.GPU()
            "cpu" -> Backend.CPU(threadCount = spec.optionalInt("cpuThreads"))
            else -> error("Unsupported LiteRT backend")
        }
        val vision = spec.optBoolean("isVisionEnabled")
        val cache = if (spec.optBoolean("cacheEnabled", true)) {
            context.cacheDir.resolve("litert/$digest").apply { mkdirs() }.absolutePath
        } else {
            ":nocache"
        }
        val next = Engine(
            EngineConfig(
                modelPath = path,
                backend = backend(accelerator),
                visionBackend = if (vision) backend(spec.optString("visionAccelerator", "gpu")) else null,
                maxNumTokens = spec.getInt("maxTokens"),
                maxNumImages = if (vision) 10 else null,
                cacheDir = cache
            )
        )
        val previous = ExperimentalFlags.enableSpeculativeDecoding
        val benchmark = ExperimentalFlags.enableBenchmark
        try {
            ExperimentalFlags.enableSpeculativeDecoding = speculative
            ExperimentalFlags.enableBenchmark = spec.optBoolean("nativeMetricsEnabled")
            next.initialize()
            engine = next
        } finally {
            ExperimentalFlags.enableSpeculativeDecoding = previous
            ExperimentalFlags.enableBenchmark = benchmark
        }
        val version = context.assets.open("local-runtime-native-libraries.json").bufferedReader().use {
            JSONObject(it.readText()).getString("litertlmVersion")
        }
        receipt.put("runtimeRevision", version).put("engineInstanceIdentitySource", "LiteRT Engine object")
    }

    private fun contents(value: JSONObject): Contents {
        val text = value.optString("text")
        val images = value.optJSONArray("images") ?: return Contents.of(text)
        require(images.length() <= 10)
        return Contents.of(
            buildList {
                repeat(images.length()) { index ->
                    val encoded = images.getJSONArray(index)
                    add(Content.ImageBytes(ByteArray(encoded.length()) { encoded.getInt(it).toByte() }))
                }
                if (text.isNotBlank()) add(Content.Text(text))
            }
        )
    }

    override fun open(configuration: JSONObject) {
        closeConversation()
        val sampler = configuration.getJSONObject("sampler")
        val schema = configuration.optString("finalResponseSchemaJson").takeIf { it.isNotEmpty() }
        if (schema != null) {
            require(schema.toByteArray().size <= 32 * 1024 && speculative == false)
            JSONObject(schema)
            if (configuration.optString("structuredOutputMode", "NATIVE_JSON_SAFE_V1") == "NATIVE_JSON_SAFE_V1") {
                responseFormat = ResponseFormat.json(schema)
            } else {
                require(configuration.optBoolean("structuredOutputProbe") || configuration.optString("structuredOutputCompatibilityKey").isNotBlank())
            }
        }
        val settings = ConversationConfig(
            systemInstruction = configuration.optString("systemPrompt").takeIf { it.isNotBlank() }?.let { Contents.of(it) },
            initialMessages = configuration.optJSONArray("history").objects().map {
                if (it.getString("role") == "MODEL") Message.model(contents(it)) else Message.user(contents(it))
            },
            tools = configuration.optJSONArray("tools").objects().map { descriptor ->
                val name = descriptor.getString("name")
                tool(object : OpenApiTool {
                    override fun getToolDescriptionJsonString() = JSONObject().put("name", name)
                        .put("description", descriptor.getString("description"))
                        .put("parameters", JSONObject(descriptor.getString("inputSchemaJson"))).toString()

                    override fun execute(paramsJsonString: String) = checkNotNull(exchange).tool(name, paramsJsonString)
                })
            },
            enableResponseFormat = responseFormat != null,
            maxOutputToken = configuration.optionalInt("outputTokens"),
            enableSpeculativeDecoding = if (schema != null) false else configuration.optionalBoolean("speculative") ?: speculative,
            thinkingConfig = (if (schema != null) false else configuration.optionalBoolean("thinking"))?.let { ThinkingConfig(enableThinking = it) },
            samplerConfig = if (npu) {
                null
            } else {
                SamplerConfig(
                    topK = sampler.getInt("topK"),
                    topP = sampler.getDouble("topP"),
                    temperature = sampler.getDouble("temperature")
                )
            }
        )
        val previous = ExperimentalFlags.enableConversationConstrainedDecoding
        try {
            ExperimentalFlags.enableConversationConstrainedDecoding = configuration.optBoolean("constrained")
            conversation = checkNotNull(engine).createConversation(settings)
        } finally {
            ExperimentalFlags.enableConversationConstrainedDecoding = previous
        }
    }

    override fun generate(request: Exchange): JSONObject {
        val active = checkNotNull(conversation)
        val finished = CompletableFuture<Unit>()
        val start = SystemClock.elapsedRealtime()
        val first = AtomicLong(-1L)
        val characters = AtomicInteger()
        val chunks = AtomicInteger()
        val callback = object : MessageCallback {
            override fun onMessage(message: Message) {
                if (finished.isDone || request.cancelled) return
                val thought = message.channels["thought"].orEmpty()
                if (thought.isNotEmpty()) request.chunk(thought, true)
                message.contents.contents.filterIsInstance<Content.Text>().forEach {
                    if (it.text.isNotEmpty()) {
                        if (first.compareAndSet(-1L, SystemClock.elapsedRealtime() - start)) request.reply("PHASE", "GENERATING")
                        request.chunk(it.text)
                        characters.addAndGet(it.text.length)
                        chunks.incrementAndGet()
                    }
                }
            }

            override fun onDone() {
                finished.complete(Unit)
            }

            override fun onError(throwable: Throwable) {
                finished.completeExceptionally(throwable)
            }
        }
        exchange = request
        request.onCancel { active.cancelProcess() }
        try {
            check(!request.cancelled)
            val payload = contents(request.packet)
            val format = responseFormat
            if (format == null) {
                active.sendMessageAsync(payload, callback)
            } else {
                active.sendMessageAsync(payload, callback, thinkingConfig = ThinkingConfig(enableThinking = false), responseFormat = format)
            }
            finished.get()
        } finally {
            exchange = null
            request.onCancel(null)
        }
        return JSONObject().put("finishReason", "sdk_done").put("totalCharacters", characters.get()).put("totalChunks", chunks.get())
            .put("firstVisibleAnswerMs", first.get().takeIf { it >= 0 })
    }

    override fun closeConversation() {
        conversation?.close()
        conversation = null
        responseFormat = null
    }

    override fun close() {
        closeConversation()
        engine?.close()
        engine = null
    }

    companion object {
        fun inspect(path: String): JSONObject = ModelInfo.from(path).use { info ->
            require(info !is ModelInfo.Embedding) { "An embedding model cannot be used for chat" }
            val llm = info as? ModelInfo.Llm
            val result = JSONObject()
                .put("contextTokens", info.maxContextTokens().takeIf { it > 0 })
                .put("dynamicContext", info.isDynamicContext())
                .put("backends", JSONArray(info.supportedBackends(Modality.TEXT).map { it.name.lowercase() }))
                .put("vision", info.inputModalities().vision)
                .put("tools", llm?.supportsFunctionCalling())
                .put("thinking", llm?.supportsThinking())
                .put("speculative", llm?.hasSpeculativeDecodingSupport())
                .put("soc", info.socName(Modality.TEXT))
                .put("minRuntimeVersion", info.minRuntimeVersion())
            if (info.inputModalities().vision) {
                result.put("visionBackends", JSONArray(info.supportedBackends(Modality.VISION).map { it.name.lowercase() }))
            }
            result
        }
    }
}
