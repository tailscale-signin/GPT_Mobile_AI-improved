package dev.chungjungsoo.gptmobile.data.openrouter

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Catalog hints are not confirmation of the eventual routed server settings. */
internal object OpenRouterCatalogLimits {
    enum class ObservationStatus { AVAILABLE, NOT_OPENROUTER, CUSTOM_ENDPOINT, CATALOG_MISSING, CATALOG_STALE, MODEL_UNKNOWN, ROUTING_OVERRIDE }

    data class Observation(val status: ObservationStatus, val limits: Limits?, val observedAtMillis: Long?)
    data class Limits(
        val context: Int?,
        val output: Int?,
        val reasoningControlAdvertised: Boolean = false,
        val temperatureSupported: Boolean? = null,
        val toolsSupported: Boolean = false,
        val reasoningEfforts: Set<String> = emptySet(),
        val reasoningMandatory: Boolean? = null,
        val observedAtMillis: Long = 0,
        val reasoningObjectAdvertised: Boolean = false,
        val structuredOutputs: Boolean = false,
        val imageInput: Boolean = false,
        val reasoningMaxTokensSupported: Boolean? = null,
        val inputModalitiesKnown: Boolean = false,
        val parallelToolCallsSupported: Boolean? = null
    )
    const val MAX_AGE_MILLIS = 3_600_000L

    /** Published windows outlive the hour in which parameters, prices and routes may change. */
    const val CONTEXT_MAX_AGE_MILLIS = 30L * 24 * 3_600_000

    private data class Contexts(val observedAtMillis: Long, val models: Map<String, Int>)

    @Volatile private var contexts = Contexts(0, emptyMap())
    private val gatewayReasoningEfforts = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

    private data class Snapshot(val time: Long, val observedAtMillis: Long, val models: Map<String, Limits>)

    @Volatile private var snapshot = Snapshot(0, 0, emptyMap())
    private fun now() = System.nanoTime() / 1_000_000

    fun officialEndpoint(url: String?): Boolean = url.isNullOrBlank() ||
        runCatching {
            val uri = URI(url)
            uri.scheme == "https" && uri.host.equals("openrouter.ai", true) && uri.userInfo == null && uri.port in setOf(-1, 443)
        }.getOrDefault(false)

    @Synchronized
    fun remember(models: List<OpenRouterModelItem>, observedAtMillis: Long = System.currentTimeMillis(), wallTimeMillis: Long = System.currentTimeMillis(), monotonicMillis: Long = now()) {
        val age = wallTimeMillis - observedAtMillis
        if (observedAtMillis <= 0 || age !in 0..MAX_AGE_MILLIS) return
        rememberContexts(models, observedAtMillis, wallTimeMillis)
        snapshot = Snapshot(
            monotonicMillis - age,
            observedAtMillis,
            models.take(10_000).associate { model ->
                model.id to Limits(
                    model.contextLength?.takeIf { it > 0 },
                    model.topProvider?.maxCompletionTokens?.takeIf { it > 0 },
                    model.supportedParameters.orEmpty().any { it == "reasoning" || it == "reasoning_effort" },
                    model.supportedParameters?.contains("temperature"),
                    "tools" in model.supportedParameters.orEmpty(),
                    model.reasoning?.let { it.supportedEfforts ?: gatewayReasoningEfforts }.orEmpty().filterTo(linkedSetOf()) { it in gatewayReasoningEfforts },
                    model.reasoning?.mandatory,
                    observedAtMillis,
                    "reasoning" in model.supportedParameters.orEmpty(),
                    "structured_outputs" in model.supportedParameters.orEmpty(),
                    (model.architecture?.get("input_modalities") as? JsonArray)?.contains(JsonPrimitive("image")) == true,
                    model.reasoning?.supportsMaxTokens,
                    (model.architecture?.get("input_modalities") as? JsonArray)?.isNotEmpty() == true,
                    model.supportedParameters?.takeIf {
                        "tools" in it && !model.id.startsWith("~") && model.id !in setOf("openrouter/auto", "openrouter/free")
                    }?.contains("parallel_tool_calls")
                )
            }
        )
    }

    @Synchronized
    fun rememberContexts(models: List<OpenRouterModelItem>, observedAtMillis: Long, wallTimeMillis: Long = System.currentTimeMillis()) {
        if (observedAtMillis <= 0 || wallTimeMillis - observedAtMillis !in 0..CONTEXT_MAX_AGE_MILLIS) return
        if (contexts.models.isNotEmpty() && models.isNotEmpty() && observedAtMillis < contexts.observedAtMillis) return
        contexts = Contexts(observedAtMillis, models.take(10_000).mapNotNull { model -> model.contextLength?.takeIf { it > 0 }?.let { model.id to it } }.toMap())
    }

    /** A planning hint for an expired catalog. It is never a verified ceiling and carries no other capability. */
    fun lastKnownContext(provider: String, url: String?, model: String, wallTimeMillis: Long = System.currentTimeMillis()): Int? {
        if (provider != "OPENROUTER" || !officialEndpoint(url)) return null
        val known = contexts
        return known.models[model]?.takeIf { wallTimeMillis - known.observedAtMillis in 0..CONTEXT_MAX_AGE_MILLIS }
    }

    /** Restoring old disk or picker state must not replace a more recent live catalog. */
    @Synchronized
    fun restore(models: List<OpenRouterModelItem>, observedAtMillis: Long, wallTimeMillis: Long = System.currentTimeMillis(), monotonicMillis: Long = now()) {
        if (observedAtMillis < snapshot.observedAtMillis && snapshot.models.isNotEmpty()) return
        remember(models, observedAtMillis, wallTimeMillis, monotonicMillis)
    }

    /** Only the selected model's fresh input modalities can authorize a photo upload. */
    fun requireImageInput(url: String?, model: String) {
        val capability = forRequest("OPENROUTER", url, model)
        require(capability?.imageInput == true) {
            if (capability?.inputModalitiesKnown == true) {
                "UNSUPPORTED_IMAGE_INPUT: This profile accepts no photos. Select a vision model or use on-device vision."
            } else {
                "IMAGE_INPUT_UNVERIFIED: Photo support could not be verified. Refresh this profile’s model list or choose another vision model."
            }
        }
    }

    /** Filter the user's ordered alternatives against one fresh snapshot. No second submission. */
    fun compatibleFallbacks(
        url: String?,
        primary: String,
        candidates: List<String>,
        promptTokens: Int,
        outputTokens: Int,
        requiresTools: Boolean,
        requiresSchema: Boolean = false,
        requiresImages: Boolean = false,
        reasoningEnabled: Boolean? = null,
        reasoningEffort: String? = null
    ): List<String> {
        if (promptTokens < 0 || outputTokens <= 0 || !officialEndpoint(url)) return emptyList()
        val current = snapshot
        if (current.observedAtMillis <= 0 || now() - current.time !in 0..MAX_AGE_MILLIS) return emptyList()
        return candidates.distinct().filter { candidate ->
            val capability = current.models[candidate] ?: return@filter false
            candidate != primary &&
                candidate.isNotBlank() &&
                !candidate.startsWith("~") &&
                candidate !in setOf("openrouter/auto", "openrouter/free") &&
                (capability.context ?: 0) >= promptTokens.toLong() + outputTokens &&
                (capability.output ?: 0) >= outputTokens &&
                (!requiresTools || capability.toolsSupported) &&
                (!requiresSchema || capability.structuredOutputs) &&
                (!requiresImages || capability.imageInput) &&
                (reasoningEnabled != false || capability.reasoningMandatory != true) &&
                (reasoningEnabled == null && reasoningEffort == null || capability.reasoningObjectAdvertised) &&
                (reasoningEffort == null || reasoningEffort in capability.reasoningEfforts)
        }
    }

    fun forRequest(provider: String, url: String?, model: String, routing: String? = null, monotonicMillis: Long = now()): Limits? = observation(provider, url, model, routing, monotonicMillis).limits

    /** The reason for a missing hint is retained without widening its route authority. */
    fun observation(
        provider: String,
        url: String?,
        model: String,
        routing: String? = null,
        monotonicMillis: Long = now(),
        reasoningProvider: JsonObject? = null
    ): Observation {
        if (provider != "OPENROUTER") return Observation(ObservationStatus.NOT_OPENROUTER, null, null)
        if (!officialEndpoint(url)) return Observation(ObservationStatus.CUSTOM_ENDPOINT, null, null)
        val current = snapshot
        if (current.observedAtMillis <= 0) return Observation(ObservationStatus.CATALOG_MISSING, null, null)
        if (monotonicMillis - current.time !in 0..MAX_AGE_MILLIS) return Observation(ObservationStatus.CATALOG_STALE, null, current.observedAtMillis)
        val limits = current.models[model] ?: return Observation(ObservationStatus.MODEL_UNKNOWN, null, current.observedAtMillis)
        // The aggregate context is a ceiling; top-provider output is only a default-route hint.
        return if (generationOptionsOnly(routing) && reasoningProvider.isNullOrEmpty()) {
            Observation(ObservationStatus.AVAILABLE, limits, current.observedAtMillis)
        } else if (reasoningProvider != null &&
            model !in setOf("openrouter/auto", "openrouter/free") &&
            sameModelPreferences(reasoningProvider) &&
            sameModelProfile(routing)
        ) {
            // OpenRouter normalizes reasoning effort for the selected model. A sort or price
            // limit cannot grant a particular host's token ceiling, sampler or hard budget.
            // Fresh metadata for an exact catalog alias has the same authority. Never strip
            // its prefix or borrow a target model's controls to qualify an unknown selector.
            Observation(ObservationStatus.AVAILABLE, limits.copy(output = null, temperatureSupported = null, reasoningMaxTokensSupported = null), current.observedAtMillis)
        } else {
            Observation(ObservationStatus.ROUTING_OVERRIDE, limits.copy(output = null, reasoningControlAdvertised = false, reasoningObjectAdvertised = false, temperatureSupported = null, reasoningEfforts = emptySet(), reasoningMandatory = null, reasoningMaxTokensSupported = null, parallelToolCallsSupported = null), current.observedAtMillis)
        }
    }

    private val generation = setOf("stream", "max_tokens", "temperature", "top_p", "top_k", "seed", "repetition_penalty", "frequency_penalty", "presence_penalty")

    /** Require both the saved preferences and merged connection policy to be understood. */
    private fun sameModelProfile(options: String?): Boolean {
        if (options.isNullOrBlank()) return true
        val raw = runCatching { Json.parseToJsonElement(options) as? JsonObject }.getOrNull() ?: return false
        if ("provider" !in raw) return raw.keys.all { it in generation } || sameModelPreferences(raw)
        return raw.keys.all { it == "provider" || it in generation } && sameModelPreferences(raw["provider"] as? JsonObject ?: return false)
    }

    private fun sameModelPreferences(policy: JsonObject): Boolean = policy.all { (key, value) ->
        when (key) {
            "sort" -> value is JsonPrimitive && value.isString && value.content in setOf("price", "price-asc", "latency", "throughput")
            "allow_fallbacks", "require_parameters", "zdr", "enforce_distillable_text" -> value == JsonPrimitive(true) || value == JsonPrimitive(false)
            "data_collection" -> value == JsonPrimitive("deny") || value == JsonPrimitive("allow")
            "preferred_max_latency", "preferred_min_throughput" -> {
                val fields = when (value) {
                    is JsonObject -> value.takeIf { it.isNotEmpty() && it.keys.all { k -> k in setOf("p50", "p75", "p90", "p99") } }?.values
                    is JsonPrimitive -> listOf(value)
                    else -> null
                }
                fields?.all { it is JsonPrimitive && !it.isString && it.content.toDoubleOrNull()?.let { v -> v.isFinite() && v >= 0.0 } == true } == true
            }
            "max_price" -> value is JsonObject && value.keys.all { it in setOf("prompt", "completion", "request", "image") }
            else -> false
        }
    }

    /** Sampling/output overrides do not select a different provider; unknown options remain conservative. */
    internal fun generationOptionsOnly(options: String?): Boolean {
        if (options.isNullOrBlank()) return true
        val value = runCatching { Json.parseToJsonElement(options) as? JsonObject }.getOrNull() ?: return false
        return value.all { (key, field) -> key in generation || key == "provider" && field is JsonObject && field.isEmpty() }
    }
}
