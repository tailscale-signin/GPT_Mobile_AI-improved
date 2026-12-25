package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** A requested budget backed by current model metadata, never proof of effective provider settings. */
internal class OpenRouterReasoningBudget private constructor(private val model: String, private val effort: String) {
    /** Reapply after each context adjustment and count the changed body before admission. */
    fun bound(root: JsonObject, outputTokens: Long, minimumVisibleTokens: Long): JsonObject {
        require(root["model"] == JsonPrimitive(model)) { "OPENROUTER_REASONING_BUDGET_IDENTITY_CHANGED: no inference was sent." }
        val reasoning = root["reasoning"] as? JsonObject
        require(reasoning != null && reasoning["enabled"] != JsonPrimitive(false)) { "OPENROUTER_REASONING_CONTROL_CHANGED: no inference was sent." }
        require(reasoning["effort"] == null || reasoning["effort"] == JsonPrimitive(effort)) { "OPENROUTER_REASONING_CONTROL_CHANGED: no inference was sent." }
        val previous = (reasoning["max_tokens"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        require("max_tokens" !in reasoning || previous != null && previous in MINIMUM..MAXIMUM) { "OPENROUTER_REASONING_BUDGET_INVALID: no inference was sent." }
        val percent = when (effort) {
            "minimal" -> 10L
            "low" -> 20L
            "medium" -> 50L
            "high" -> 80L
            else -> 95L
        }
        val proportional = (outputTokens / 100 * percent + outputTokens % 100 * percent / 100).coerceIn(MINIMUM, MAXIMUM)
        // This is the same visible reserve used for native Anthropic manual thinking.
        val reserve = maxOf(minimumVisibleTokens.coerceAtLeast(1), minOf(2048L, outputTokens / 2))
        val budget = minOf(previous ?: MAXIMUM, proportional, outputTokens - reserve)
        require(budget >= MINIMUM) { "OPENROUTER_REASONING_VISIBLE_RESERVE_UNAVAILABLE: no inference was sent." }
        val provider = root["provider"] as? JsonObject ?: JsonObject(emptyMap())
        require(provider["require_parameters"] in setOf(null, JsonPrimitive(true))) { "OPENROUTER_REASONING_ROUTING_CHANGED: no inference was sent." }
        return JsonObject(
            root + mapOf(
                "reasoning" to JsonObject(reasoning - "effort" + ("max_tokens" to JsonPrimitive(budget))),
                "provider" to JsonObject(provider + ("require_parameters" to JsonPrimitive(true)))
            )
        )
    }

    companion object {
        private const val MINIMUM = 1024L
        private const val MAXIMUM = 128000L

        fun forRequest(root: JsonObject, config: ProviderRequestConfig): OpenRouterReasoningBudget? {
            if (config.providerType != "OPENROUTER" ||
                config.requestedIntelligenceEffort == null ||
                !config.allowReasoning ||
                config.reasoningMode == ReasoningMode.OFF ||
                config.maximizeReasoning ||
                config.reasoningControlIntentionallyOmitted ||
                config.reasoningFallbackCandidatesPresent ||
                (root["models"] as? JsonArray)?.isNotEmpty() == true ||
                config.requestRole !in setOf("primary", "synthesis", "benchmark", "benchmark-readiness", "intelligence-plan", "intelligence-review", "intelligence-repair")
            ) {
                return null
            }
            val model = config.selectedModel ?: return null
            // Only this family has a documented hard budget range here. In particular,
            // Gemini 3 and effort-only OpenAI models can map a number to an effort level.
            if (!model.matches(Regex("anthropic/[A-Za-z0-9][A-Za-z0-9._-]{0,200}")) || root["model"] != JsonPrimitive(model)) return null
            val capability = OpenRouterCatalogLimits.forRequest("OPENROUTER", config.apiUrl, model, config.reasoningCapabilityRouting) ?: return null
            if (!capability.reasoningObjectAdvertised || capability.reasoningMaxTokensSupported != true) return null
            val provider = root["provider"] as? JsonObject
            if ("provider" in root && provider == null || provider?.get("require_parameters") !in setOf(null, JsonPrimitive(true))) return null
            val reasoning = root["reasoning"] as? JsonObject ?: return null
            // An explicit budget or unknown extension retains its own authority.
            if (reasoning.keys.any { it !in setOf("enabled", "effort", "exclude") }) return null
            val enabled = (reasoning["enabled"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            if ("enabled" in reasoning && enabled != true) return null
            val explicitEffort = (reasoning["effort"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if ("effort" in reasoning && explicitEffort !in capability.reasoningEfforts) return null
            val effort = explicitEffort ?: "medium".takeIf { enabled == true } ?: return null
            if (effort !in setOf("minimal", "low", "medium", "high", "xhigh", "max")) return null
            return OpenRouterReasoningBudget(model, effort)
        }
    }
}
