package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.EffectiveOutputAllowance
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RequestMeasurement
import dev.chungjungsoo.gptmobile.data.context.ServingTokenMeasurement
import dev.chungjungsoo.gptmobile.data.context.ToolSchemaDocumentation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class ModelOutputPreparation(
    val root: JsonObject,
    val allowance: EffectiveOutputAllowance.Decision,
    val schemaDocumentationCompacted: Boolean,
    val toolResultReserveTokens: Long = 0
)

/** One changed-input replan, followed by admission against the actual capped bytes. No content is clipped. */
internal fun prepareModelOutput(
    root: JsonObject,
    provider: String?,
    requested: Long?,
    capacity: CapacitySnapshot,
    observation: CapacityAdmissionObservation,
    minimumTokens: Long,
    estimate: (String) -> RequestMeasurement = RequestAdmission::estimate,
    toolResultReserveTokens: Long = 0,
    geminiAdaptiveBudget: Int? = null,
    openRouterReasoningBudget: OpenRouterReasoningBudget? = null
): ModelOutputPreparation = fitSerializedOutput(root, provider, requested, capacity, observation, minimumTokens, toolResultReserveTokens, geminiAdaptiveBudget, openRouterReasoningBudget, estimate)

/**
 * Use one candidate at a time. Compact only schema annotations before reducing a requested
 * answer. The two allowed cap adjustments account for a newly serialized cap and its cost.
 * The stable body itself must pass, including any changes to provider thinking fields.
 */
private inline fun fitSerializedOutput(
    root: JsonObject,
    provider: String?,
    requested: Long?,
    capacity: CapacitySnapshot,
    observation: CapacityAdmissionObservation,
    minimumTokens: Long,
    toolResultReserveTokens: Long,
    geminiAdaptiveBudget: Int?,
    openRouterReasoningBudget: OpenRouterReasoningBudget?,
    count: (String) -> RequestMeasurement
): ModelOutputPreparation {
    val goal = minOf(requested?.takeIf { it > 0 } ?: EffectiveOutputAllowance.DEFAULT_TOKENS, capacity.outputTokens ?: Long.MAX_VALUE)
    var candidate = root
    var output = requested
    var compacted = false
    var capChanges = 0
    while (capChanges <= 2) {
        val payload = candidate.toString()
        val measurement = count(payload)
        val allowance = try {
            resolveOutputAllowance(payload, output, capacity, observation, minimumTokens, measurement, toolResultReserveTokens)
        } catch (rejected: RequestCapacityException) {
            if (compacted || rejected.code !in setOf("CONTEXT_CAPACITY_EXCEEDED", "INPUT_CAPACITY_EXCEEDED")) throw rejected
            val reduced = ToolSchemaDocumentation.wire(candidate)
            if (reduced == candidate) throw rejected
            candidate = reduced
            compacted = true
            continue
        }
        if (!compacted && allowance.tokens < goal) {
            val reduced = ToolSchemaDocumentation.wire(candidate)
            if (reduced != candidate) {
                candidate = reduced
                compacted = true
                continue
            }
        }
        val bounded = applyOutputAllowance(candidate, provider, allowance.tokens, geminiAdaptiveBudget, minimumTokens, openRouterReasoningBudget)
        if (bounded == candidate) return ModelOutputPreparation(candidate, allowance, compacted, toolResultReserveTokens)
        candidate = bounded
        output = allowance.tokens
        capChanges++
    }
    error("REQUEST_IDENTITY_CHANGED: The output cap did not stabilize during preparation. No inference was sent.")
}

/** A count is reusable only for the exact final body; changed caps or documentation are counted again. */
internal suspend fun prepareMeasuredModelOutput(
    root: JsonObject,
    provider: String?,
    requested: Long?,
    capacity: CapacitySnapshot,
    observation: CapacityAdmissionObservation,
    minimumTokens: Long,
    estimate: (String) -> RequestMeasurement = RequestAdmission::estimate,
    toolResultReserveTokens: Long = 0,
    geminiAdaptiveBudget: Int? = null,
    openRouterReasoningBudget: OpenRouterReasoningBudget? = null,
    measure: suspend (String) -> ServingTokenMeasurement?
): Pair<ModelOutputPreparation, ServingTokenMeasurement?> {
    var counted: ServingTokenMeasurement? = null
    var estimateOnly = false
    val prepared = fitSerializedOutput(root, provider, requested, capacity, observation, minimumTokens, toolResultReserveTokens, geminiAdaptiveBudget, openRouterReasoningBudget) { payload ->
        val proof = if (estimateOnly) null else measure(payload)
        if (proof == null) {
            check(counted == null) { "REQUEST_IDENTITY_CHANGED: The serving tokenizer could not verify the changed body. No inference was sent." }
            estimateOnly = true
            estimate(payload)
        } else {
            counted = proof
            proof.forRequest(payload, capacity.fingerprint)
        }
    }
    return prepared to counted
}

internal fun resolveOutputAllowance(payload: String, requested: Long?, capacity: CapacitySnapshot, observation: CapacityAdmissionObservation = CapacityAdmissionObservation(capacity), minimumTokens: Long = 1, measured: RequestMeasurement? = null, toolResultReserveTokens: Long = 0): EffectiveOutputAllowance.Decision {
    require(observation.capacity == capacity) { "CAPACITY_OBSERVATION_IDENTITY_CHANGED" }
    val measurement = measured ?: RequestAdmission.estimate(payload)
    return try {
        // Input-only ceilings can bind before the combined window. Catch them
        // here so the same bounded schema replan runs before final admission.
        capacity.inputTokens?.let { ceiling ->
            val safety = Math.addExact(measurement.uncertaintyTokens, toolResultReserveTokens)
            if (Math.addExact(measurement.promptTokens, safety) > ceiling) {
                throw RequestCapacityException(
                    "INPUT_CAPACITY_EXCEEDED",
                    "The serialized input and reserves exceed the route input limit.",
                    measurement.promptTokens,
                    safety,
                    requested,
                    ceiling,
                    measurement.kind
                )
            }
        }
        EffectiveOutputAllowance.resolve(requested, capacity.outputTokens, capacity.contextTokens, measurement, minimumTokens, toolResultReserveTokens)
    } catch (rejected: RequestCapacityException) {
        val budget = dev.chungjungsoo.gptmobile.data.context.PromptBudgets.capture(payload, measurement, rejected.outputTokens, capacity.contextTokens, capacity.fingerprint.templateRevision, toolResultReserveTokens = toolResultReserveTokens)
        throw RequestCapacityException(
            rejected.code,
            "Reduce the dominant input component or choose a verified larger context; no inference was sent.",
            measurement.promptTokens,
            Math.addExact(measurement.uncertaintyTokens, toolResultReserveTokens),
            rejected.outputTokens,
            if (rejected.code == "INPUT_CAPACITY_EXCEEDED") capacity.inputTokens else capacity.contextTokens,
            measurement.kind,
            budget,
            observation
        )
    }
}

/** Current replay is measured in the payload; only a still-enabled next tool request reserves more headroom. */
internal fun modelToolResultReserve(root: JsonObject, plannedTokens: Int, allowTools: Boolean, role: String, preparedToolCount: Int = 0, privateSavedPageRead: Boolean = false): Long {
    val choice = root["tool_choice"]
    val choiceType = (choice as? JsonPrimitive)?.content ?: ((choice as? JsonObject)?.get("type") as? JsonPrimitive)?.content
    val googleMode = (((root["toolConfig"] as? JsonObject)?.get("functionCallingConfig") as? JsonObject)?.get("mode") as? JsonPrimitive)?.content
    val enabled = choiceType?.equals("none", ignoreCase = true) != true && googleMode?.equals("none", ignoreCase = true) != true
    // Native prompt-tool adapters can serialize their contracts in instructions.
    // Only the protected runner scope can establish those additional tools.
    val advertised = wireToolNames(root).isNotEmpty() || preparedToolCount > 0
    return dev.chungjungsoo.gptmobile.data.context.ToolResultReservation.forRequest(plannedTokens, allowTools && enabled, advertised, role, privateSavedPageRead)
}

/** Names from the final serialized request, including Gemini's grouped declarations. */
internal fun wireToolNames(root: JsonObject): List<String> = (root["tools"] as? kotlinx.serialization.json.JsonArray).orEmpty().flatMap { entry ->
    val tool = entry as? JsonObject ?: return@flatMap emptyList()
    val declarations = tool["functionDeclarations"] as? kotlinx.serialization.json.JsonArray
    if (declarations != null) {
        declarations.mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.content }
    } else {
        listOfNotNull(((tool["function"] as? JsonObject)?.get("name") as? JsonPrimitive)?.content ?: (tool["name"] as? JsonPrimitive)?.content ?: (tool["type"] as? JsonPrimitive)?.content)
    }
}

internal fun applyOutputAllowance(
    root: JsonObject,
    provider: String?,
    tokens: Long,
    geminiAdaptiveBudget: Int? = null,
    minimumVisibleTokens: Long = 1,
    openRouterReasoningBudget: OpenRouterReasoningBudget? = null
): JsonObject {
    require(tokens > 0)
    val value = JsonPrimitive(tokens)
    val existing = listOf("max_completion_tokens", "max_output_tokens", "max_tokens").filter(root::containsKey)
    if (provider == "GOOGLE" || root.containsKey("generationConfig")) {
        val config = root["generationConfig"] as? JsonObject ?: JsonObject(emptyMap())
        val capped = JsonObject(config + ("maxOutputTokens" to value))
        val thinking = if (provider == "GOOGLE" && geminiAdaptiveBudget != null) {
            dev.chungjungsoo.gptmobile.data.agent.provider.GeminiAdaptiveEffort.bound(capped, geminiAdaptiveBudget, tokens, minimumVisibleTokens)
        } else {
            capped
        }
        return JsonObject(root + ("generationConfig" to thinking))
    }
    val keys = existing.ifEmpty {
        listOf(
            when {
                root.containsKey("input") -> "max_output_tokens"
                provider == "OPENAI" -> "max_completion_tokens"
                else -> "max_tokens"
            }
        )
    }
    val capped = JsonObject(root + keys.associateWith { value })
    if (provider == "OPENROUTER" && openRouterReasoningBudget != null) return openRouterReasoningBudget.bound(capped, tokens, minimumVisibleTokens)
    if (provider == "LLAMA") {
        // Reapply after each context replan, before measuring and admitting the final bytes.
        val budget = (capped["reasoning_budget_tokens"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
        if (budget == null || budget <= 0L) return capped
        val reserve = maxOf(minimumVisibleTokens, (tokens / 4).coerceIn(1L, 1024L)).coerceAtMost(tokens)
        val remaining = tokens - reserve
        if (budget <= remaining) return capped
        val adjusted = capped + ("reasoning_budget_tokens" to JsonPrimitive(remaining))
        return JsonObject(if (remaining == 0L) adjusted - "reasoning_effort" else adjusted)
    }
    if (provider != "ANTHROPIC") return capped
    val thinking = capped["thinking"] as? JsonObject ?: return capped
    if (thinking["type"] != JsonPrimitive("enabled")) return capped
    // Manual thinking consumes the same output allowance as visible text.
    // Rebound the original budget after every final admission, including a
    // smaller measured allowance. Never increase it or switch reasoning mode
    // mid-conversation: the latter could also invalidate retained tool replay.
    val previous = (thinking["budget_tokens"] as? JsonPrimitive)
        ?.takeUnless { it.isString }
        ?.content?.toLongOrNull()
    require(previous != null && previous >= 1024L) { "ANTHROPIC_MANUAL_THINKING_BUDGET_INVALID: no inference was sent." }
    val reserve = maxOf(minimumVisibleTokens, minOf(2048L, tokens / 2))
    val budget = minOf(previous, tokens - reserve)
    require(budget >= 1024L) { "ANTHROPIC_MANUAL_THINKING_RESERVE_UNAVAILABLE: no inference was sent." }
    return JsonObject(capped + ("thinking" to JsonObject(thinking + ("budget_tokens" to JsonPrimitive(budget)))))
}

/** Reserve for the serialized control, without treating a requested disable as observed backend behavior. */
internal fun minimumModelOutput(
    root: JsonObject,
    config: ProviderRequestConfig,
    requested: Long?,
    providerCeiling: Long?,
    hasTools: Boolean,
    reasoningMode: dev.chungjungsoo.gptmobile.data.context.ReasoningMode = config.reasoningMode
): Long {
    val controls = ReasoningControlReceipt.fromRequest(root, config, includeSourceRanges = false)
    val reasoningMayRun = config.allowReasoning &&
        !controls.transmitsDisable &&
        reasoningMode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
    return dev.chungjungsoo.gptmobile.data.context.UsefulOutputBudget.minimum(
        config.requestRole,
        requested,
        providerCeiling,
        hasTools,
        reasoningMayRun,
        intelligenceTurn = config.requestedIntelligenceEffort != null
    )
}

/** A context repair cannot turn an automatic reduction into a new user or provider output ceiling. */
internal fun contextRepairOutputTokens(requested: Int?, contextLimit: Int, minimumUsefulTokens: Long): Int {
    require(contextLimit > 0 && minimumUsefulTokens > 0)
    val ceiling = requested?.takeIf { it > 0 } ?: 1024
    val reduced = minOf(ceiling, 1024, contextLimit / 2).coerceAtLeast(1)
    return maxOf(reduced, minOf(ceiling.toLong(), minimumUsefulTokens).toInt())
}
