package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class PromptBudgetComponent(val name: String, val tokens: Long, val serializedBytes: Long)

/** Supplied by the native prompt owner, never inferred from model/provider text. */
internal data class PromptTextOrigin(val component: String, val text: String) {
    init {
        require(component in setOf("current_request", "tool_schemas", "tool_results", "application_continuation", "retained_history"))
    }
}

/** Counts and hashes only. Attribution is an estimate even when a total is tokenizer-measured. */
@Serializable
data class PromptBudgetReceipt(
    val schemaVersion: Int = 1,
    val originalRequestLineage: String,
    val tokenizerIdentity: String,
    val templateIdentity: String,
    val toolSchemaHash: String,
    val measurement: TokenMeasurementKind,
    val componentAttribution: String = "serialized_utf8_proportions_v1",
    val components: List<PromptBudgetComponent>,
    val promptTokens: Long,
    val safetyTokens: Long,
    /** Future input headroom; tool results already serialized are included only in promptTokens. */
    val toolResultReserveTokens: Long,
    val attachmentReserveTokens: Long,
    val outputAllowanceTokens: Long?,
    val contextTokens: Long?,
    val deliberateCompactions: List<String> = emptyList(),
    /** Exact UTF-8 request envelope, distinct from estimated token attribution. Null in older receipts. */
    val serializedRequestBytes: Long? = null,
    val tokenEstimateCalibration: ProviderTokenCalibrationEvidence? = null
) {
    val dominantComponent: PromptBudgetComponent? get() = components.maxByOrNull { it.tokens }

    fun explain(): String = buildString {
        append("promptTokens=$promptTokens, safetyTokens=$safetyTokens, toolResultReserveTokens=$toolResultReserveTokens, ")
        append("output=${outputAllowanceTokens ?: "unknown"}, context=${contextTokens ?: "unknown"}")
        dominantComponent?.let { append("; largest input component: ${it.name} (${it.tokens} estimated tokens)") }
    }
}

/** Attribute the final serializer envelope without storing its contents or double-counting schemas. */
internal object PromptBudgets {
    fun capture(
        payload: String,
        measurement: RequestMeasurement,
        outputTokens: Long?,
        contextTokens: Long?,
        templateIdentity: String,
        originalRequestLineage: String? = null,
        toolResultReserveTokens: Long = 0,
        attachmentReserveTokens: Long = 0,
        toolSchema: String? = null,
        embeddedToolSchema: String? = null,
        deliberateCompactions: List<String> = emptyList(),
        nativeInputOrigins: List<PromptTextOrigin> = emptyList(),
        nativeHistoryOrigins: Map<Int, List<PromptTextOrigin>> = emptyMap()
    ): PromptBudgetReceipt {
        require(toolResultReserveTokens >= 0 && attachmentReserveTokens in 0..measurement.promptTokens)
        val root = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        val parts = linkedMapOf<String, Long>()
        fun part(name: String, value: JsonElement?) {
            if (value == null) return
            parts[name] = Math.addExact(parts[name] ?: 0, value.toString().toByteArray(Charsets.UTF_8).size.toLong())
        }
        fun nativeText(value: JsonElement?, origins: List<PromptTextOrigin>, fallback: String) {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (text == null || origins.isEmpty()) {
                part(fallback, value)
                return
            }
            var remainder = requireNotNull(text)
            for (origin in origins.filter { it.text.isNotEmpty() }) {
                val offset = remainder.indexOf(origin.text)
                if (offset < 0) continue
                // JSON escaping belongs to the actual text origin. Quotes and the
                // surrounding envelope remain serialization overhead, counted once.
                val bytes = JsonPrimitive(origin.text).toString().toByteArray(Charsets.UTF_8).size.toLong() - 2
                parts[origin.component] = Math.addExact(parts[origin.component] ?: 0, bytes)
                remainder = remainder.removeRange(offset, offset + origin.text.length)
            }
            val bytes = JsonPrimitive(remainder).toString().toByteArray(Charsets.UTF_8).size.toLong() - 2
            parts[fallback] = Math.addExact(parts[fallback] ?: 0, bytes)
        }
        fun toolResult(value: JsonElement): Boolean {
            val item = value as? JsonObject ?: return false
            return item.containsKey("functionResponse") || (item["type"] as? JsonPrimitive)?.content in setOf("tool_result", "function_call_output")
        }
        fun messagePart(name: String, message: JsonElement) {
            val objectValue = message as? JsonObject
            val key = listOf("content", "parts").firstOrNull { objectValue?.get(it) is JsonArray }
            val content = key?.let { objectValue?.get(it) as? JsonArray }
            val results = content?.filter(::toolResult).orEmpty()
            if (name != "tool_results" && results.isNotEmpty() && key != null && objectValue != null) {
                part("tool_results", JsonArray(results))
                part(name, JsonObject(objectValue + (key to JsonArray(requireNotNull(content).filterNot(::toolResult)))))
            } else {
                part(name, message)
            }
        }
        val nativeEnvelope = root?.containsKey("system") == true && root.containsKey("input")
        var originalInput: JsonElement? = null
        if (root != null) {
            val system = root["system"] ?: root["systemInstruction"] ?: root["instructions"]
            val systemText = (system as? JsonPrimitive)?.takeIf { it.isString }?.content
            val embeddedOffset = embeddedToolSchema?.takeIf { it.isNotEmpty() }?.let { systemText?.indexOf(it) } ?: -1
            if (embeddedOffset >= 0 && systemText != null && embeddedToolSchema != null) {
                part("system_instructions", JsonPrimitive(systemText.removeRange(embeddedOffset, embeddedOffset + embeddedToolSchema.length)))
                part("tool_schemas", JsonPrimitive(embeddedToolSchema))
            } else {
                part("system_instructions", system)
            }
            part("tool_schemas", root["tools"])
            part("tool_results", root["nativeToolTranscript"])
            part("response_schema", root["response_format"] ?: root["text"] ?: (root["generationConfig"] as? JsonObject)?.get("responseSchema"))
            val messages = (root["messages"] ?: root["contents"]) as? JsonArray
            if (messages != null) {
                val lastUser = messages.indexOfLast { message -> (message as? JsonObject)?.get("role")?.let { (it as? JsonPrimitive)?.content?.lowercase() } == "user" }
                messages.forEachIndexed { index, message ->
                    val role = ((message as? JsonObject)?.get("role") as? JsonPrimitive)?.content?.lowercase()
                    val name = when {
                        role in setOf("system", "developer") -> "system_instructions"
                        role in setOf("tool", "function") -> "tool_results"
                        !nativeEnvelope && index == lastUser -> "current_request"
                        else -> "retained_history"
                    }
                    val origins = nativeHistoryOrigins[index].orEmpty()
                    if (nativeEnvelope && origins.isNotEmpty() && message is JsonObject) {
                        nativeText(message["text"], origins, "application_continuation")
                        part("serialization_and_template_estimate", JsonObject(message - "text"))
                    } else {
                        messagePart(name, message)
                    }
                    if (index == lastUser) originalInput = message
                }
            }
            val input = root["input"] ?: root["prompt"]
            if (input is JsonArray) {
                val lastUser = input.indexOfLast { ((it as? JsonObject)?.get("role") as? JsonPrimitive)?.content == "user" }
                input.forEachIndexed { index, value ->
                    messagePart(
                        when {
                            toolResult(value) -> "tool_results"
                            index == lastUser -> "current_request"
                            else -> "retained_history"
                        },
                        value
                    )
                }
                originalInput = input.getOrNull(lastUser)
            } else if (input != null) {
                if (nativeEnvelope) nativeText(input, nativeInputOrigins, "application_continuation".takeIf { nativeInputOrigins.isNotEmpty() } ?: "current_request") else part("current_request", input)
                originalInput = input
            }
        }
        val serializedBytes = payload.toByteArray(Charsets.UTF_8).size.toLong()
        val attributedBytes = parts.values.fold(0L, Math::addExact)
        val denominator = maxOf(1L, serializedBytes, attributedBytes)
        parts["serialization_and_template_estimate"] = (parts["serialization_and_template_estimate"] ?: 0) + (denominator - attributedBytes).coerceAtLeast(0)
        val textTokens = measurement.promptTokens - attachmentReserveTokens
        var assigned = 0L
        val components = parts.entries.mapIndexed { index, (name, bytes) ->
            val tokens = if (index == parts.size - 1) textTokens - assigned else Math.multiplyExact(textTokens, bytes) / denominator
            assigned = Math.addExact(assigned, tokens)
            PromptBudgetComponent(name, tokens, bytes)
        }.filter { it.tokens > 0 || it.serializedBytes > 0 }.toMutableList()
        if (attachmentReserveTokens > 0) components += PromptBudgetComponent("attachment_reserve", attachmentReserveTokens, 0)
        val schema = toolSchema ?: root?.get("tools")?.toString().orEmpty()
        return PromptBudgetReceipt(
            originalRequestLineage = originalRequestLineage ?: researchHash(originalInput?.toString() ?: payload),
            tokenizerIdentity = when {
                measurement.kind == TokenMeasurementKind.SERVING_TOKENIZER -> "serving_tokenizer_identity_unreported"
                measurement.calibration?.applied == true -> "${measurement.calibration.revision}:estimate"
                else -> "utf8_bytes_div_3_v1"
            },
            templateIdentity = templateIdentity,
            toolSchemaHash = researchHash(schema),
            measurement = measurement.kind,
            components = components,
            promptTokens = measurement.promptTokens,
            safetyTokens = measurement.uncertaintyTokens,
            toolResultReserveTokens = toolResultReserveTokens,
            attachmentReserveTokens = attachmentReserveTokens,
            outputAllowanceTokens = outputTokens,
            contextTokens = contextTokens,
            deliberateCompactions = deliberateCompactions,
            serializedRequestBytes = serializedBytes,
            tokenEstimateCalibration = measurement.calibration
        )
    }
}
