package dev.melo.gptmobile.plugin.local

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal interface BackendSession : Closeable {
    val family: String
    fun initialize(request: Exchange, path: String, spec: JSONObject, receipt: JSONObject)
    fun open(configuration: JSONObject)
    fun generate(request: Exchange): JSONObject
    fun closeConversation()
}

internal fun JSONObject.optionalBoolean(key: String): Boolean? = if (isNull(key)) null else getBoolean(key)
internal fun JSONObject.optionalInt(key: String): Int? = if (isNull(key)) null else getInt(key)
internal fun JSONArray?.objects() = List(this?.length() ?: 0) { requireNotNull(this).getJSONObject(it) }

internal class InferenceEngine(private val context: Context) {
    private val storage = ModelStorage(File(context.cacheDir, "weights"))
    private val dispatch by lazy { verifiedDispatch(context) }
    private var weights: Weights? = null
    private var engine: BackendSession? = null
    private var session = ""

    fun execute(request: Exchange, descriptor: ParcelFileDescriptor?, format: String?, sha256: String?, allowFallback: Boolean): JSONObject {
        val packet = request.packet
        val operation = packet.getString("operation")
        val result = JSONObject()
        check(!request.cancelled)
        when (operation) {
            "PING" -> Unit
            "VERIFY_RESET", "INSPECT", "LOAD" -> {
                if (operation == "LOAD") unload()
                val model = storage.open(requireNotNull(descriptor), requireNotNull(format), requireNotNull(sha256)) {
                    check(!request.cancelled)
                }
                try {
                    val capabilities = if (format == "gguf") packet.getJSONObject("capabilities") else LiteSession.inspect(model.file.path)
                    result.put("capabilities", capabilities)
                    if (operation == "LOAD") {
                        val spec = packet.getJSONObject("spec")
                        val backend = spec.getString("accelerator")
                        val contextTokens = spec.getInt("maxTokens")
                        require(contextTokens > 0 && contextTokens <= capabilities.optInt("contextTokens", Int.MAX_VALUE))
                        val supported = capabilities.optJSONArray("backends")
                        require(supported == null || supported.length() == 0 || (0 until supported.length()).any { supported.getString(it) == backend })
                        require(!spec.optBoolean("isVisionEnabled") || capabilities.optBoolean("vision"))
                        require(!spec.optBoolean("speculativeDecoding") || capabilities.optBoolean("speculative"))
                        val instance = UUID.randomUUID().toString()
                        val receipt = JSONObject().put("receiptId", UUID.randomUUID().toString())
                            .put("engineInstanceId", instance)
                            .put("artifactDigest", sha256)
                            .put("requestedBackend", backend)
                            .put("actualBackend", JSONObject.NULL)
                            .put("requestedContextTokens", contextTokens)
                            .put("startedAtElapsedMs", SystemClock.elapsedRealtime())
                            .put("workerPid", android.os.Process.myPid())
                        var next = if (format == "gguf") GgufSession() else LiteSession(context, sha256) { dispatch }
                        var fallback: String? = null
                        try {
                            try {
                                next.initialize(request, model.file.path, spec, receipt)
                            } catch (failure: Exception) {
                                if (!allowFallback || request.cancelled || backend != "npu" || format != "litertlm" || supported == null) throw failure
                                val alternative = listOf("gpu", "cpu").firstOrNull { name ->
                                    (0 until supported.length()).any { supported.getString(it) == name }
                                } ?: throw failure
                                next.close()
                                next = LiteSession(context, sha256) { dispatch }
                                spec.put("accelerator", alternative)
                                fallback = "NPU initialization failed. Using the model's ${alternative.uppercase()} backend."
                                next.initialize(request, model.file.path, spec, receipt)
                            }
                            check(!request.cancelled)
                        } catch (failure: Throwable) {
                            next.close()
                            throw failure
                        }
                        weights = model
                        engine = next
                        receipt.put("completedAtElapsedMs", SystemClock.elapsedRealtime()).put("outcome", "READY")
                        val state = JSONObject().put("backend", next.family).put("engineSpec", spec)
                            .put("lifecycle", "READY").put("processIsolated", true)
                            .put("engineLoadReceipt", receipt).put("fallbackReason", fallback)
                        result.put("state", state)
                    }
                } finally {
                    if (weights !== model) model.close()
                }
            }
            "OPEN" -> {
                val key = packet.getString("sessionId")
                require(key.isNotBlank())
                session = ""
                checkNotNull(engine).open(packet.getJSONObject("conversation"))
                session = key
            }
            "GENERATE" -> {
                check(session.isNotBlank() && session == packet.getString("sessionId"))
                request.reply("PHASE", "PREFILL")
                val begin = SystemClock.elapsedRealtime()
                val metrics = checkNotNull(engine).generate(request)
                val end = SystemClock.elapsedRealtime()
                val receipt = JSONObject().put("nativeEntered", true).put("nativeReturned", true)
                    .put("nativeEnteredAtElapsedMs", begin).put("nativeReturnedAtElapsedMs", end)
                    .put("terminalKind", metrics.getString("finishReason"))
                request.reply("METRICS", fields = JSONObject().put("metrics", metrics.put("totalDurationMs", end - begin)).put("executionReceipt", receipt))
                check(metrics.getString("finishReason") != "output_limit") { "The response reached its output limit. Saved output is partial." }
            }
            "CLOSE" -> {
                engine?.closeConversation()
                session = ""
            }
            "UNLOAD" -> unload()
            else -> error("Unsupported Local AI operation")
        }
        return result
    }

    private fun unload() {
        session = ""
        engine?.close()
        engine = null
        weights?.close()
        weights = null
    }
}
