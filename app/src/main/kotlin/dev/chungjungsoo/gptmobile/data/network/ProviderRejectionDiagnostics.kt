package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Closed categories and domain-separated hashes; response prose and rejected values never leave here. */
internal object ProviderRejectionDiagnostics {
    enum class Contract { CHAT_COMPLETIONS, OPENAI_RESPONSES, ANTHROPIC_MESSAGES, GOOGLE_CONTENT, GATEWAY_GENERATION }
    private val parameters = setOf("model", "messages", "max_tokens", "max_completion_tokens", "temperature", "top_p", "stop", "tools", "tool_choice", "stream", "response_format", "reasoning", "thinking", "metadata", "system", "input", "max_output_tokens", "previous_response_id", "instructions", "text")

    /** The router's own wording when the account's privacy, guardrail or provider settings leave no endpoint. */
    private val accountRestrictions = listOf(
        "No endpoints found matching your data policy",
        "No endpoints available matching your guardrail restrictions",
        "No allowed providers are available for the selected model"
    )

    private val missingModelCodes = setOf("model_not_found", "model_unavailable")

    fun isOpenRouterChatNotFound(status: Int, endpoint: String?): Boolean =
        status == 404 && OpenRouterIdentity.endpoints.any { endpoint == "$it/chat/completions" }

    fun openRouterNotFoundMessage(fields: JsonObject, providerDetail: String? = null): String = when ((fields["provider_rejection_category"] as? JsonPrimitive)?.content) {
        "MODEL_UNAVAILABLE" -> "OpenRouter could not serve the selected model (HTTP 404). Check the model ID and availability in this profile."
        "PERMISSION" -> "POLICY_RESTRICTED: Your OpenRouter account settings exclude every provider of this model (HTTP 404). Review its privacy, guardrail and allowed-provider settings at openrouter.ai/settings, or choose another model in this profile."
        "UNAVAILABLE" -> "OpenRouter found no matching provider endpoint (HTTP 404). Check availability and the routing requirements for this model."
        else ->
            "OpenRouter returned HTTP 404 for chat generation. Check this profile’s model ID and provider routing." +
                providerDetail?.takeUnless { it == "HTTP 404" || it.isBlank() }?.let { " Provider detail: $it" }.orEmpty()
    }

    enum class NotFoundCause { MODEL, ADDRESS }

    private val unknownModel = Regex("(?:is )?(?:not found|not available|unavailable|unknown|not exist|does not exist|doesn't exist|not loaded)")
    private val beforeModel = Regex("(?:model[ _]not[ _]found|no such model|unknown model|unknown_model|no model named|model does not exist)")
    private val aroundName = charArrayOf(' ', '`', '\'', '"', ':', '“', '”', ',')

    /**
     * Why an address that the person entered answered 404. A server that has no such model says so and repeats its
     * exact name. A server without a chat service at this address answers with a page or with its router's own reply.
     * Every other reply leaves the cause open.
     */
    fun notFoundCause(status: Int, body: String, model: String?): NotFoundCause? {
        if (status != 404 || body.isBlank() || body.length > 256 * 1024) return null
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return NotFoundCause.ADDRESS
        fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val error = root["error"] as? JsonObject ?: root
        if (error.text("code") in missingModelCodes || error.text("type") in missingModelCodes) return NotFoundCause.MODEL
        val message = (error.text("message") ?: root.text("error")).orEmpty().lowercase()
        val name = model.orEmpty().lowercase()
        val at = if (name.isEmpty()) -1 else message.indexOf(name)
        if (at >= 0) {
            val after = message.substring(at + name.length).trimStart(*aroundName)
            val before = message.substring(0, at).trimEnd(*aroundName)
            if (unknownModel.matchesAt(after, 0) || beforeModel.findAll(before).any { it.range.last == before.lastIndex }) return NotFoundCause.MODEL
        }
        // FastAPI, and the OpenAI-compatible servers built on it, answer an unknown path in this way.
        return NotFoundCause.ADDRESS.takeIf { root.keys == setOf("detail") && root.text("detail") == "Not Found" || message.startsWith("invalid url (") }
    }

    /** The chat names the setting that has to change. The reply of the server stays readable when it leaves the cause open. */
    fun customNotFoundMessage(status: Int, body: String, model: String, detail: String): String? = if (status != 404) {
        null
    } else {
        when (notFoundCause(status, body, model)) {
            NotFoundCause.MODEL -> "The server at this address has no model named “${model.take(120)}” (HTTP 404). Check the model name in this profile."
            NotFoundCause.ADDRESS -> "There is no chat service at this address (HTTP 404). Check the API address in this profile."
            null ->
                "The server answered HTTP 404. Check the API address and the model name in this profile." +
                    detail.takeUnless { it == "HTTP 404" || it.isBlank() }?.let { " Server reply: $it" }.orEmpty()
        }
    }

    /** [model] is only given for an address that the person entered. */
    fun response(status: Int, body: String, contract: Contract, endpoint: String? = null, model: String? = null): JsonObject {
        val root = body.takeIf { it.length <= 256 * 1024 }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val error = root?.get("error") as? JsonObject ?: root
        // OpenRouter can wrap an upstream error object in metadata.raw. Project only typed fields.
        val routerNotFound = contract == Contract.CHAT_COMPLETIONS && isOpenRouterChatNotFound(status, endpoint)
        val nested = if ((status == 400 || routerNotFound) && contract == Contract.CHAT_COMPLETIONS) {
            when (val raw = (error?.get("metadata") as? JsonObject)?.get("raw")) {
                is JsonObject -> raw
                is JsonPrimitive -> raw.takeIf { it.isString }?.let { runCatching { Json.parseToJsonElement(it.content) as? JsonObject }.getOrNull() }
                else -> null
            }?.let { it["error"] as? JsonObject ?: it }
        } else {
            null
        }
        fun text(key: String): String? = ((nested?.get(key) as? JsonPrimitive)?.takeIf { it.isString } ?: (error?.get(key) as? JsonPrimitive)?.takeIf { it.isString })?.content
        val code = text("code")?.takeIf { it.any(Char::isLetter) }
        val billing = status == 402 ||
            status == 400 &&
            contract == Contract.ANTHROPIC_MESSAGES &&
            text("type") == "invalid_request_error" &&
            text("message")?.startsWith("Your credit balance is too low to access the Anthropic API", ignoreCase = true) == true
        val rejectedSampler = if (status == 400 && contract == Contract.CHAT_COMPLETIONS) {
            rejectedSamplingParameter(text("message").orEmpty())
        } else {
            null
        }
        val fields = typed(status, text("type"), text("param") ?: text("parameter") ?: rejectedSampler, contract, code)
        val schemaParameter = text("param") ?: text("parameter")
        val schemaRejected = status == 400 &&
            contract in setOf(Contract.CHAT_COMPLETIONS, Contract.OPENAI_RESPONSES) &&
            (
                code in setOf("invalid_json_schema", "invalid_response_format") ||
                    contract == Contract.CHAT_COMPLETIONS &&
                    fields["provider_parameter"] == JsonPrimitive("response_format") ||
                    contract == Contract.OPENAI_RESPONSES &&
                    (schemaParameter == "text.format.schema" || schemaParameter?.startsWith("text.format.schema.") == true || schemaParameter?.startsWith("text.format.schema[") == true) ||
                    contract == Contract.CHAT_COMPLETIONS &&
                    text("message")?.startsWith("Invalid schema for response_format", ignoreCase = true) == true
                )
        val unknownToServer = model != null && notFoundCause(status, body, model) == NotFoundCause.MODEL
        val missingModel = unknownToServer || status == 404 && fields["provider_rejection_category"] == JsonPrimitive("MODEL_UNAVAILABLE")
        // The router owns this message. An upstream error can separately identify a missing model.
        val routerMessage = (error?.get("message") as? JsonPrimitive)?.takeIf { routerNotFound && it.isString }?.content.orEmpty()
        val policyMismatch = accountRestrictions.any { routerMessage.startsWith(it, ignoreCase = true) }
        // The router names a different reason after this opening each time: tools, images, parameters or
        // the model. All of them mean that no provider matches, not that the model ID is wrong.
        val noMatchingEndpoint = routerMessage.startsWith("No endpoints ", ignoreCase = true)
        val configurationRequired = policyMismatch ||
            billing ||
            missingModel ||
            status == 401 ||
            status == 410 ||
            schemaRejected ||
            noMatchingEndpoint ||
            rejectedSampler != null
        if (!configurationRequired && status != 404 && status != 429) return fields
        return JsonObject(
            fields + buildJsonObject {
                if (schemaRejected) {
                    put("provider_schema_rejection", true)
                    put("provider_parameter", if (contract == Contract.OPENAI_RESPONSES) "text" else "response_format")
                }
                when {
                    billing -> put("provider_rejection_category", "BILLING_UNAVAILABLE")
                    policyMismatch -> put("provider_rejection_category", "PERMISSION")
                    unknownToServer -> put("provider_rejection_category", "MODEL_UNAVAILABLE")
                    noMatchingEndpoint && fields["provider_rejection_category"] == JsonPrimitive("NOT_FOUND") -> put("provider_rejection_category", "UNAVAILABLE")
                }
                if (configurationRequired) {
                    put("retryable", false)
                    put("recovery_action", "RETRY_AFTER_CONFIGURATION_CHANGE")
                }
                // Hash the route identity without credentials, query parameters or fragments.
                val route = endpoint?.let { runCatching { java.net.URI(it) }.getOrNull() }
                if (route != null && route.scheme in setOf("https", "http") && route.host != null) {
                    put("provider_route_hash", hash("provider.route.v1", "${route.scheme}://${route.host}:${route.port}${route.rawPath.orEmpty()}"))
                }
            }
        )
    }

    fun typed(status: Int, errorType: String?, parameter: String? = null, contract: Contract, code: String? = null): JsonObject = buildJsonObject {
        put("payload_contract", contract.name)
        if (isToolRejection(code, errorType)) put("provider_tool_rejection", "TOOL_USE_FAILED")
        put(
            "provider_rejection_category",
            when (status) {
                400, 422 -> "INVALID_REQUEST"
                401 -> "AUTHENTICATION"
                403 -> "PERMISSION"
                404 -> if (listOf(errorType, code).any { it in missingModelCodes }) "MODEL_UNAVAILABLE" else "NOT_FOUND"
                410 -> "GONE"
                413 -> "PAYLOAD_SIZE"
                429 -> "RATE_LIMIT"
                in 500..599 -> "UNAVAILABLE"
                else -> when (errorType) {
                    "invalid_request_error" -> "INVALID_REQUEST"
                    "authentication_error" -> "AUTHENTICATION"
                    "permission_error" -> "PERMISSION"
                    "not_found_error" -> "NOT_FOUND"
                    "rate_limit_error" -> "RATE_LIMIT"
                    "request_too_large" -> "PAYLOAD_SIZE"
                    "overloaded_error", "api_error" -> "UNAVAILABLE"
                    "model_not_found", "model_unavailable" -> "MODEL_UNAVAILABLE"
                    else -> "UNKNOWN"
                }
            }
        )
        (errorType ?: code)?.takeIf { it.isNotBlank() && it.length <= 128 }?.let { put("provider_error_type_hash", hash("provider.error-type.v1", it)) }
        parameter?.takeIf { it.isNotBlank() && it.length <= 256 }?.let {
            put("provider_parameter_path_hash", hash("provider.parameter-path.v1", it))
            val root = it.removePrefix("$.").substringBefore('.').substringBefore('[')
            if (root in parameters) put("provider_parameter", root)
        }
    }

    private fun isToolRejection(code: String?, type: String?): Boolean =
        code.equals("tool_use_failed", ignoreCase = true) || type.equals("tool_use_failed", ignoreCase = true)

    /** Inspect only the tool envelope of a bounded, rejected serialized request. */
    fun rejectedToolContract(details: JsonObject?, payload: String, code: String? = null, type: String? = null): JsonObject? {
        if (details?.get("provider_tool_rejection") != JsonPrimitive("TOOL_USE_FAILED") && !isToolRejection(code, type)) return details
        if (payload.length > 524_288 || dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticJsonShapeFailure(payload) != null) return details
        val request = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return details
        val tools = request["tools"] as? JsonArray ?: if ("tools" !in request) JsonArray(emptyList()) else return details
        if (tools.size > 512 || tools.any { it !is JsonObject }) return details
        val choice = when (request["tool_choice"]) {
            null -> "OMITTED"
            JsonPrimitive("none") -> "NONE"
            JsonPrimitive("auto") -> "AUTO"
            JsonPrimitive("required") -> "REQUIRED"
            is JsonObject -> "SPECIFIC"
            else -> "UNKNOWN"
        }
        return JsonObject(
            details.orEmpty() + buildJsonObject {
                put("provider_tool_rejection", "TOOL_USE_FAILED")
                put("rejected_tool_choice", choice)
                put("rejected_tool_count", tools.size)
                if (tools.isNotEmpty()) put("rejected_tool_catalog_sha256", hash("chat.tools.v1", tools.toString()))
            }
        )
    }

    private fun hash(domain: String, value: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$domain\u0000$value".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
