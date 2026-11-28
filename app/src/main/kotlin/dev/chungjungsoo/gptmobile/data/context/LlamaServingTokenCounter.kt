package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.model.EndpointLocality
import dev.chungjungsoo.gptmobile.data.model.endpointLocality
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The serving runtime counted this exact complete body, including its messages and tool schemas. */
@Serializable
data class ServingTokenMeasurement(
    val requestSha256: String,
    val endpointSha256: String,
    val runtime: RuntimeFingerprint,
    val promptTokens: Long,
    val scope: String = "FULL_CHAT_COMPLETION_BODY"
) {
    init {
        require(listOf(requestSha256, endpointSha256).all { it.matches(Regex("[a-f0-9]{64}")) })
        require(promptTokens in 1L..1_048_576L && scope == "FULL_CHAT_COMPLETION_BODY")
    }

    val measurement: RequestMeasurement get() = RequestMeasurement(promptTokens, RequestAdmission.estimateSafety(promptTokens), TokenMeasurementKind.SERVING_TOKENIZER)
    val tokenizerIdentity: String get() = "llama.cpp_input_tokens_v1:${researchHash(runtime.toString() + endpointSha256)}"

    fun forRequest(payload: String, fingerprint: RuntimeFingerprint): RequestMeasurement {
        require(scope == "FULL_CHAT_COMPLETION_BODY" && runtime == fingerprint && requestSha256 == researchHash(payload)) { "SERVING_TOKEN_MEASUREMENT_IDENTITY_CHANGED" }
        return measurement
    }
}

/** Never derive a tokenizer destination from model output or a provider response URL. */
internal data class LlamaServingTokenCapability private constructor(val endpoint: String, val runtime: RuntimeFingerprint) {
    companion object {
        private val templateFields = setOf("chat_template", "chat_template_tool_use", "chat_template_caps", "bos_token", "eos_token")

        fun templateProperties(properties: JsonObject): JsonObject = JsonObject(properties.filterKeys { it in templateFields }.toSortedMap())

        /** A tool-use template or special-token change invalidates the same runtime identity. */
        fun templateRevision(properties: JsonObject): String {
            val templates = templateProperties(properties)
            return if (templates.keys == setOf("chat_template")) {
                researchHash((templates["chat_template"] as? JsonPrimitive)?.content.orEmpty())
            } else {
                researchHash(templates.toString())
            }
        }

        fun verified(apiUrl: String, model: String, capacity: CapacitySnapshot, reportedModel: String?, templates: JsonObject, buildKnown: Boolean, knownGateway: Boolean): LlamaServingTokenCapability? {
            val route = apiUrl.trim().trimEnd('/')
            val uri = runCatching { URI(route) }.getOrNull() ?: return null
            if (knownGateway ||
                endpointLocality(route) == EndpointLocality.EXTERNAL ||
                uri.scheme !in setOf("http", "https") ||
                uri.host == null ||
                uri.userInfo != null ||
                uri.rawQuery != null ||
                uri.rawFragment != null ||
                !buildKnown ||
                (templates["chat_template"] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrBlank() ||
                reportedModel != model ||
                capacity.provenance != CapacityProvenance.VERIFIED_ROUTE ||
                capacity.fingerprint.requestedModel != model ||
                capacity.fingerprint.resolvedModel != model ||
                capacity.fingerprint.route != "sha256:${researchHash(route)}" ||
                capacity.fingerprint.templateRevision != templateRevision(templates)
            ) {
                return null
            }
            return LlamaServingTokenCapability(route.removeSuffix("/v1") + "/v1/chat/completions/input_tokens", capacity.fingerprint)
        }
    }
}

/** Optional non-generating reads; unsupported endpoints are negatively cached by exact runtime. */
internal class LlamaServingTokenCounter(now: () -> Long) {
    private val capabilities = RouteCapabilityCache<Boolean>(now, positiveTtl = 15_000, negativeTtl = 15_000)
    private val counts = RouteCapabilityCache<ServingTokenMeasurement>(now, positiveTtl = 15_000, negativeTtl = 15_000, maxEntries = 64)

    suspend fun measure(
        capability: LlamaServingTokenCapability,
        payload: String,
        authorize: suspend () -> Unit,
        post: suspend (String, String) -> String?,
        currentRuntime: suspend () -> RuntimeFingerprint?,
        scopeRevision: String = ""
    ): ServingTokenMeasurement? {
        if (payload.toByteArray(Charsets.UTF_8).size > 256 * 1024) return null
        val body = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
        if (body["model"] != JsonPrimitive(capability.runtime.requestedModel) || body["messages"] !is JsonArray) return null
        authorize()
        // Live route/credential-header/network epochs also partition reusable counts.
        val routeKey = researchHash("$scopeRevision|$capability")
        val payloadDigest = researchHash(payload)
        var runtimeRechecked = false
        suspend fun recheck(): Boolean {
            val current = currentRuntime()
            authorize()
            if (current == null) return false
            check(current == capability.runtime) { "REQUEST_IDENTITY_CHANGED: The serving model or template changed during token measurement; prepare the request again." }
            runtimeRechecked = true
            return true
        }
        val result = counts.getOrLoad("$routeKey:$payloadDigest") {
            var initial: ServingTokenMeasurement? = null
            suspend fun count(): ServingTokenMeasurement? = withTimeoutOrNull(2500L) {
                authorize()
                val response = try {
                    post(capability.endpoint, payload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@withTimeoutOrNull null
                } ?: return@withTimeoutOrNull null
                if (response.toByteArray(Charsets.UTF_8).size > 16 * 1024) return@withTimeoutOrNull null
                val document = runCatching { Json.parseToJsonElement(response) as? JsonObject }.getOrNull() ?: return@withTimeoutOrNull null
                val tokens = (document["input_tokens"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 1..1_048_576 } ?: return@withTimeoutOrNull null
                if (document["object"] != JsonPrimitive("response.input_tokens")) return@withTimeoutOrNull null
                if (!recheck()) return@withTimeoutOrNull null
                ServingTokenMeasurement(payloadDigest, researchHash(capability.endpoint), capability.runtime, tokens)
            }
            val supported = capabilities.getOrLoad(routeKey) {
                initial = count()
                initial?.let { true }
            }
            if (supported != true) null else initial ?: count()
        }
        // Cached counts save tokenization work; they never stand in for a current
        // observation of the selected model/template at a later physical attempt.
        return result?.takeIf { runtimeRechecked || withTimeoutOrNull(2500L) { recheck() } == true }
    }

    fun invalidate() {
        capabilities.invalidate()
        counts.invalidate()
    }
}
