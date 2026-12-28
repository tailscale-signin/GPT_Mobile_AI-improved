package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.network.awaitBoundedText
import dev.chungjungsoo.gptmobile.domain.model.BatchRequest
import dev.chungjungsoo.gptmobile.domain.service.BatchResult
import dev.chungjungsoo.gptmobile.domain.service.executeBoundedBatch
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class OpenRouterBatchClient(
    private val apiKey: String,
    private val maxConcurrentRequests: Int = 10,
    private val retryDelayMs: Long = 1000,
    private val timeoutMs: Long = 30000,
    private val baseUrl: String = "https://openrouter.ai/api/v1",
    private val policy: OpenRouterProviderRouting = OpenRouterProviderRouting(),
    private val noRemoteStorage: Boolean = false,
    private val onRemoteResponse: suspend (String) -> Unit = {}
) {

    private val safeTimeoutMs = timeoutMs.coerceIn(1000, Int.MAX_VALUE.toLong())
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(safeTimeoutMs, TimeUnit.MILLISECONDS)
        .connectTimeout(safeTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(safeTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(safeTimeoutMs, TimeUnit.MILLISECONDS)
        .build()

    fun batchesUrl(): String = "${dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity.endpoint(baseUrl)}/batches"

    /**
     * Serializes payload guaranteeing strict field order:
     * 1. endpoint
     * 2. model
     * 3. supported provider policy (if set)
     * 4. requests
     *
     * OpenRouter's stream-parser requires this order and returns 400 if wrong.
     */
    fun buildBatchPayload(
        endpoint: String,
        model: String,
        requests: List<NativeBatchRequest>
    ): String {
        require(model.isNotBlank() && requests.size in 1..1000)
        require(endpoint in setOf("/v1/chat/completions", "/v1/responses", "/v1/messages", "/v1/embeddings"))
        require(requests.all { it.customId.isNotBlank() && it.customId.length <= 128 } && requests.map { it.customId }.distinct().size == requests.size) { "Batch custom IDs must be unique and bounded." }
        require(requests.none { it.body.has("provider") }) { "Batch routing must be declared in the supported envelope." }
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"endpoint\":").append(JSONObject.quote(endpoint)).append(",")
        sb.append("\"model\":").append(JSONObject.quote(model)).append(",")
        val batchPolicy = OpenRouterPolicy.batch(policy, noRemoteStorage)
        if (batchPolicy.isNotEmpty()) sb.append("\"provider\":").append(batchPolicy.toString()).append(",")
        sb.append("\"requests\":[")
        requests.forEachIndexed { index, req ->
            if (index > 0) sb.append(",")
            sb.append("{")
            sb.append("\"custom_id\":").append(JSONObject.quote(req.customId)).append(",")
            sb.append("\"body\":").append(req.body.toString())
            sb.append("}")
        }
        sb.append("]}")
        return sb.toString()
    }

    /**
     * Submits a native asynchronous batch to OpenRouter via POST /api/v1/batches
     */
    suspend fun submit(
        endpoint: String = "/v1/chat/completions",
        model: String,
        requests: List<NativeBatchRequest>,
        onDispatch: () -> Unit = {}
    ): BatchMeta = withContext(Dispatchers.IO) {
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val payload = buildBatchPayload(endpoint, model, requests)
        val requestBody = payload.toRequestBody("application/json".toMediaTypeOrNull())

        val request = Request.Builder()
            .url(batchesUrl())
            .post(requestBody)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .addHeader("X-OpenRouter-Cache", "false")
            .build()

        val call = client.newCall(request)
        // Local validation failures cannot have incurred a charge. After this point a lost reply is ambiguous.
        onDispatch()
        val response = call.awaitBoundedText()
        val responseBody = response.text

        if (!response.successful) {
            throw BatchHttpException(response.code)
        }

        parseBatchMeta(responseBody)
    }

    /**
     * Retrieves status and inlined results (if completed) for a batch via GET /api/v1/batches/{id}
     */
    suspend fun status(batchId: String): BatchStatusResponse = withContext(Dispatchers.IO) {
        val encodedId = URLEncoder.encode(batchId, "UTF-8")
        val request = Request.Builder()
            .url("${batchesUrl()}/$encodedId")
            .get()
            .addHeader("Authorization", "Bearer $apiKey")
            .build()

        val response = client.newCall(request).awaitBoundedText()
        val responseBody = response.text

        if (!response.successful) {
            if (response.code == 404) throw Exception("Batch not found ($batchId)")
            throw BatchHttpException(response.code)
        }

        parseBatchStatus(responseBody)
    }

    /**
     * Lists batches in the workspace via GET /api/v1/batches?limit={limit}
     */
    suspend fun list(limit: Int = 100): List<BatchMeta> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${batchesUrl()}?limit=$limit")
            .get()
            .addHeader("Authorization", "Bearer $apiKey")
            .build()

        val response = client.newCall(request).awaitBoundedText()
        val responseBody = response.text

        if (!response.successful) {
            throw BatchHttpException(response.code)
        }

        parseBatchList(responseBody)
    }

    internal fun parseBatchList(body: String): List<BatchMeta> {
        // A malformed response must never clear a pending submission's uncertain status.
        val rows = JSONObject(body).getJSONArray("data")
        val ids = HashSet<String>()
        return List(rows.length()) { index ->
            val job = parseBatchMetaJson(rows.getJSONObject(index))
            require(ids.add(job.id)) { "Duplicate batch ID." }
            job
        }
    }

    /**
     * Cancels an in-progress batch via POST /api/v1/batches/{id}/cancel
     */
    suspend fun cancel(batchId: String): Unit = withContext(Dispatchers.IO) {
        val encodedId = URLEncoder.encode(batchId, "UTF-8")
        val emptyBody = ByteArray(0).toRequestBody(null)
        val request = Request.Builder()
            .url("${batchesUrl()}/$encodedId/cancel")
            .post(emptyBody)
            .addHeader("Authorization", "Bearer $apiKey")
            .build()

        client.newCall(request).awaitBoundedText().let { response -> if (!response.successful) throw BatchHttpException(response.code) }
    }

    suspend fun delete(batchId: String): Unit = withContext(Dispatchers.IO) {
        val id = URLEncoder.encode(batchId, "UTF-8")
        val request = Request.Builder().url("${batchesUrl()}/$id").delete().addHeader("Authorization", "Bearer $apiKey").build()
        client.newCall(request).awaitBoundedText().let { if (!it.successful) throw BatchHttpException(it.code) }
    }

    fun parseBatchMeta(jsonString: String): BatchMeta {
        val json = JSONObject(jsonString)
        return parseBatchMetaJson(json)
    }

    private fun parseBatchMetaJson(json: JSONObject): BatchMeta {
        val counts = if (json.isNull("request_counts")) null else json.getJSONObject("request_counts")
        val reported = mutableSetOf<String>()
        fun count(key: String): Int {
            if (counts == null || counts.isNull(key)) return 0
            reported += key
            val value = counts.get(key).toString().toIntOrNull()
            require(value != null && value >= 0) { "Invalid batch request count." }
            return value
        }
        return BatchMeta(
            id = requireNotNull(json.opt("id") as? String).also { require(it.isNotBlank() && it != "null") },
            status = requireNotNull(json.opt("status") as? String).also { require(it.isNotBlank() && it != "unknown" && it != "null") },
            endpoint = json.opt("endpoint") as? String,
            model = json.opt("model") as? String,
            createdAt = json.optLong("created_at", 0L),
            totalRequests = count("total"),
            completedRequests = count("completed"),
            failedRequests = count("failed"),
            reportedCounts = reported
        )
    }

    // Keep strings such as "null" or "123" distinct from JSON null and numbers on export.
    private fun JSONObject.encodedValue(key: String): String? {
        if (isNull(key)) return null
        val value = get(key)
        return if (value is String) JSONObject.quote(value) else value.toString()
    }

    fun parseBatchStatus(jsonString: String): BatchStatusResponse {
        val json = JSONObject(jsonString)
        val meta = parseBatchMetaJson(json)
        val resultsArray = json.optJSONArray("results")
        val results = if (resultsArray != null) {
            val list = mutableListOf<BatchResultEntry>()
            for (i in 0 until resultsArray.length()) {
                val resObj = resultsArray.getJSONObject(i)
                val customId = resObj.opt("custom_id") as? String ?: ""
                list.add(BatchResultEntry(customId, resObj.encodedValue("response"), resObj.encodedValue("error")))
            }
            list
        } else {
            null
        }

        return BatchStatusResponse(meta = meta, results = results)
    }

    // --- Client-side parallel fallback execution ---

    suspend fun processBatch(
        requests: List<BatchRequest>,
        onComplete: (List<BatchResult>) -> Unit
    ) = withContext(Dispatchers.IO) {
        onComplete(executeBoundedBatch(requests, maxConcurrentRequests, ::processSingleRequest))
    }

    suspend fun processRequest(request: BatchRequest): String = withContext(Dispatchers.IO) { processSingleRequest(request) }

    private suspend fun processSingleRequest(request: BatchRequest): String {
        require(request.model.isNotBlank()) { "Choose an explicit model for queued work." }
        OpenRouterPolicy.validate(policy)
        val messages = listOf(
            JSONObject().put("role", "user").put("content", request.prompt)
        )

        val body = JSONObject()
            .put("model", request.model)
            .put("provider", JSONObject(kotlinx.serialization.json.Json.encodeToString(policy.normalized())))
            .put("messages", JSONArray(messages))
            .put("temperature", request.temperature.toDouble())
            .put("max_tokens", request.maxTokens)

        return sendChat(body)
    }

    internal fun privateBody(model: String, prompt: String): JSONObject {
        require(model.isNotBlank() && !model.endsWith(":batch") && prompt.isNotBlank())
        OpenRouterPolicy.validate(policy)
        require(noRemoteStorage && policy.zdr == true && policy.dataCollection == "deny")
        return JSONObject()
            .put("model", model)
            .put("provider", JSONObject(Json.encodeToString(policy.normalized())))
            .put("store", false)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
    }

    internal suspend fun privateCompletion(model: String, prompt: String): String = withContext(Dispatchers.IO) {
        sendChat(privateBody(model, prompt))
    }

    private suspend fun sendChat(body: JSONObject): String {
        val requestBody = body.toString().toRequestBody(
            "application/json".toMediaTypeOrNull()
        )

        val chatUrl = "${dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity.endpoint(baseUrl)}/chat/completions"

        val requestObj = Request.Builder()
            .url(chatUrl)
            .post(requestBody)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .addHeader("X-OpenRouter-Cache", "false")
            .build()

        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val response = client.newCall(requestObj).awaitBoundedText()
        if (!response.successful) throw BatchHttpException(response.code)
        withContext(kotlinx.coroutines.NonCancellable) { runCatching { onRemoteResponse(response.text) } }
        return response.text
    }
}

data class NativeBatchRequest(
    val customId: String,
    val body: JSONObject
)

data class BatchMeta(
    val id: String,
    val status: String,
    val endpoint: String? = null,
    val model: String? = null,
    val createdAt: Long = 0L,
    val totalRequests: Int = 0,
    val completedRequests: Int = 0,
    val failedRequests: Int = 0,
    private val reportedCounts: Set<String> = emptySet(),
    val privateBatch: Boolean = false
) {
    val hasResults: Boolean get() = status == "completed" || (privateBatch && status == "cancelled")

    // An explicit zero rules out that outcome. An omitted count makes no claim.
    internal fun matchesResults(total: Int, completed: Int): Boolean {
        fun matches(key: String, expected: Int, actual: Int) = expected == actual || (expected == 0 && key !in reportedCounts)
        return matches("total", totalRequests, total) &&
            matches("completed", completedRequests, completed) &&
            matches("failed", failedRequests, total - completed)
    }
}

/** Transport wrappers can report an unsuccessful row as a response with an HTTP status. */
internal fun batchResponseFailed(response: JsonElement?): Boolean {
    val envelope = response as? JsonObject ?: return false
    val body = envelope["body"] as? JsonObject
    val error = body?.get("error")?.takeUnless { it == JsonNull } ?: envelope["error"]?.takeUnless { it == JsonNull }
    val status = (envelope["status_code"] as? JsonPrimitive)?.content?.toIntOrNull()
    return error != null || (status != null && status >= 400)
}

data class BatchStatusResponse(
    val meta: BatchMeta,
    val results: List<BatchResultEntry>? = null
) {
    internal fun readyToExport(id: String, listed: BatchMeta = meta): Boolean {
        if (meta.id != id || !meta.hasResults || results.isNullOrEmpty()) return false
        // Some status responses omit counts that were available in the job list.
        if (listed.id != id || !listed.hasResults || listed.privateBatch != meta.privateBatch || listed.status != meta.status) return false
        val completed = results.count { row ->
            row.response != null && !batchResponseFailed(Json.parseToJsonElement(row.response))
        }
        if (!meta.matchesResults(results.size, completed) || !listed.matchesResults(results.size, completed)) return false
        val ids = HashSet<String>()
        return results.all { row ->
            row.customId.isNotBlank() && ids.add(row.customId) && ((row.response != null) xor (row.error != null))
        }
    }

    internal fun exportJson(job: BatchMeta): String? {
        if (!readyToExport(job.id, job)) return null
        return buildJsonObject {
            put("id", JsonPrimitive(meta.id))
            put("status", JsonPrimitive(meta.status))
            put(
                "results",
                buildJsonArray {
                    for (row in results.orEmpty()) {
                        add(
                            buildJsonObject {
                                put("custom_id", JsonPrimitive(row.customId))
                                row.response?.let { put("response", Json.parseToJsonElement(it)) }
                                row.error?.let { put("error", Json.parseToJsonElement(it)) }
                                if (meta.privateBatch && row.error != null && row.checkUsage) put("check_usage", JsonPrimitive(true))
                            }
                        )
                    }
                }
            )
        }.toString()
    }
}

data class BatchResultEntry(
    val customId: String,
    val response: String? = null,
    val error: String? = null,
    val checkUsage: Boolean = false
)

class BatchHttpException(val status: Int) : java.io.IOException("OpenRouter batch request failed: HTTP $status")
