package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
enum class ResolvedReasoningPolicy { OFF, AUTO, ON }

@Serializable
enum class ReasoningDecisionReason {
    SERIALIZED_DISABLE,
    SERIALIZED_CONTROL,
    CONFLICTING_SERIALIZED_CONTROLS,
    DISABLE_CONTROL_UNAVAILABLE,
    FALLBACK_CAPABILITY_UNKNOWN,
    CUSTOM_ENDPOINT_UNVERIFIED,
    CATALOG_MISSING,
    CATALOG_STALE,
    MODEL_CAPABILITY_UNKNOWN,
    ROUTING_CAPABILITY_UNKNOWN,
    CONTROL_UNSUPPORTED,
    REQUESTED_CONTROL_NOT_SELECTED,
    PROVIDER_DEFAULT_INTENTIONAL,
    CONTROL_NOT_OBSERVED
}

/** Bounded public metadata. A catalog hint and a serialized request never establish effective settings. */
@Serializable
data class ReasoningDecisionEvidence(
    val resolvedPolicy: ResolvedReasoningPolicy,
    val savedOffApplied: Boolean,
    val reason: ReasoningDecisionReason,
    val provider: String?,
    val endpointDigest: String?,
    val configuredModel: String?,
    val catalogStatus: String,
    val catalogObservedAtMillis: Long?,
    val catalogSnapshotDigest: String?,
    val fallbackCandidatesPresent: Boolean,
    val toolsAdvertised: Boolean,
    val toolSchemaDigest: String?,
    val toolReplayPresent: Boolean,
    val structuredOutputDigest: String?,
    val serializedRoutingDigest: String? = null,
    val policy: String = "reasoning-decision-evidence-v1"
)

internal fun reasoningDecisionEvidence(root: JsonObject?, config: ProviderRequestConfig, receipt: ReasoningControlReceipt): ReasoningDecisionEvidence {
    val policy = when {
        !config.allowReasoning || config.reasoningMode == ReasoningMode.OFF -> ResolvedReasoningPolicy.OFF
        config.reasoningMode == ReasoningMode.ON -> ResolvedReasoningPolicy.ON
        else -> ResolvedReasoningPolicy.AUTO
    }
    val provider = config.providerType?.takeIf { it.matches(Regex("[A-Z_]{1,40}")) }
    val model = config.selectedModel?.takeIf { it.isNotBlank() && it.length <= 256 }
    val serializedRouting = root?.get("provider") as? JsonObject
    val capabilityRouting = serializedRouting?.takeIf { it.isNotEmpty() }?.let { JsonObject(mapOf("provider" to it)).toString() } ?: config.reasoningCapabilityRouting
    val catalog = OpenRouterCatalogLimits.observation(provider.orEmpty(), config.apiUrl, model.orEmpty(), capabilityRouting)
    val fallback = config.reasoningFallbackCandidatesPresent || (root?.get("models") as? JsonArray)?.isNotEmpty() == true
    val reason = when {
        receipt.providerSupport == "CONFLICTING" -> ReasoningDecisionReason.CONFLICTING_SERIALIZED_CONTROLS
        receipt.transmitsDisable -> ReasoningDecisionReason.SERIALIZED_DISABLE
        !receipt.serializedControls.isNullOrEmpty() -> ReasoningDecisionReason.SERIALIZED_CONTROL
        policy == ResolvedReasoningPolicy.OFF -> ReasoningDecisionReason.DISABLE_CONTROL_UNAVAILABLE
        config.reasoningControlIntentionallyOmitted -> ReasoningDecisionReason.PROVIDER_DEFAULT_INTENTIONAL
        fallback -> ReasoningDecisionReason.FALLBACK_CAPABILITY_UNKNOWN
        catalog.status == OpenRouterCatalogLimits.ObservationStatus.CUSTOM_ENDPOINT -> ReasoningDecisionReason.CUSTOM_ENDPOINT_UNVERIFIED
        catalog.status == OpenRouterCatalogLimits.ObservationStatus.CATALOG_MISSING -> ReasoningDecisionReason.CATALOG_MISSING
        catalog.status == OpenRouterCatalogLimits.ObservationStatus.CATALOG_STALE -> ReasoningDecisionReason.CATALOG_STALE
        catalog.status == OpenRouterCatalogLimits.ObservationStatus.MODEL_UNKNOWN -> ReasoningDecisionReason.MODEL_CAPABILITY_UNKNOWN
        catalog.status == OpenRouterCatalogLimits.ObservationStatus.ROUTING_OVERRIDE -> ReasoningDecisionReason.ROUTING_CAPABILITY_UNKNOWN
        catalog.limits?.reasoningControlAdvertised == false -> ReasoningDecisionReason.CONTROL_UNSUPPORTED
        provider == "OPENROUTER" && (config.requestedIntelligenceEffort != null || policy == ResolvedReasoningPolicy.ON) -> ReasoningDecisionReason.REQUESTED_CONTROL_NOT_SELECTED
        else -> ReasoningDecisionReason.CONTROL_NOT_OBSERVED
    }
    val tools = root?.get("tools") as? JsonArray
    val generation = root?.get("generationConfig") as? JsonObject
    val format = root?.get("response_format") ?: (root?.get("text") as? JsonObject)?.get("format")
        ?: (root?.get("output_config") as? JsonObject)?.get("format") ?: generation?.get("responseSchema") ?: generation?.get("responseJsonSchema")
    val messages = (root?.get("messages") as? JsonArray).orEmpty() + (root?.get("input") as? JsonArray).orEmpty()
    val replay = messages.any { value ->
        val item = value as? JsonObject
        (item?.get("role") as? JsonPrimitive)?.content in setOf("tool", "function") ||
            (item?.get("type") as? JsonPrimitive)?.content == "function_call_output" ||
            (item?.get("content") as? JsonArray).orEmpty().any { ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.content == "tool_result" }
    }
    return ReasoningDecisionEvidence(
        policy,
        policy == ResolvedReasoningPolicy.OFF &&
            when (config.reasoningPreferenceSource) {
                "PROFILE_DEFAULT", "PROFILE_USER", "PROFILE_LEGACY_PROFILE", "PROFILE_LEGACY_LLAMA" -> true
                null -> config.configuredProfileReasoning == false && config.reasoningMode != ReasoningMode.ON
                else -> false
            },
        reason,
        provider,
        runCatching {
            val uri = URI(config.apiUrl)
            // Query, fragment, user information and credentials are deliberately excluded.
            uri.host?.let { digest("${uri.scheme?.lowercase()}://${it.lowercase()}:${uri.port}${uri.path.orEmpty().trimEnd('/')}") }
        }.getOrNull(),
        model,
        catalog.status.name,
        catalog.observedAtMillis,
        catalog.limits?.let { digest(listOf(model, catalog.observedAtMillis, it.context, it.output, it.reasoningControlAdvertised, it.reasoningEfforts.sorted(), it.reasoningMaxTokensSupported, it.toolsSupported, it.reasoningMandatory).joinToString("\u0000")) },
        fallback,
        !tools.isNullOrEmpty(),
        tools?.takeIf { it.isNotEmpty() }?.let { digest(canonical(it).toString()) },
        replay,
        format?.let { digest(canonical(it).toString()) },
        serializedRouting?.let { digest(canonical(it).toString()) }
    )
}

private fun canonical(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
    is JsonArray -> JsonArray(value.map(::canonical))
    else -> value
}

private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
