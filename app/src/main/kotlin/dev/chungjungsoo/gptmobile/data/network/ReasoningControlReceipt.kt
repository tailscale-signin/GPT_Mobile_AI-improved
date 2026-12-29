package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal val REASONING_WIRE_EFFORTS = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

/** Request intent and the actual admitted wire control are independent of observed behavior. */
data class ReasoningControlReceipt(
    val disableRequested: Boolean,
    val transmittedControl: String?,
    val transmitsDisable: Boolean,
    val providerSupport: String,
    val profileRevision: String? = null,
    val configuredProfileReasoning: Boolean? = null,
    val requestedMode: String? = null,
    val requestedAllowReasoning: Boolean? = null,
    val requestedMaximizeReasoning: Boolean? = null,
    val serializedControls: JsonObject? = null,
    val serializedSourceRanges: JsonArray? = null,
    /** Admission identity for this exact serialized body, distinct from provider acceptance. */
    val physicalAttemptId: String? = null,
    val requestedIntelligenceEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    val declaredDisableSupport: Boolean? = null,
    val acknowledgedEffort: String? = null,
    val decision: ReasoningDecisionEvidence? = null,
    val reasoningPreferenceSource: String? = null
) {
    /** Display only typed settings and whitelisted provider acknowledgements. */
    internal fun progressLabel(): String {
        acknowledgedEffort?.takeIf { it in REASONING_WIRE_EFFORTS }?.let { return "provider reported $it reasoning" }
        if (providerSupport == "CONFLICTING") return "conflicting reasoning settings sent"
        if (transmitsDisable) return "requested reasoning off"
        if (transmittedControl == null) return "no reasoning setting sent"
        if (providerSupport == "VISIBILITY_ONLY") return "reasoning visibility setting sent"
        val effort = listOf("reasoning.effort", "reasoning_effort", "output_config.effort", "generationConfig.thinkingConfig.thinkingLevel")
            .firstNotNullOfOrNull { key -> (serializedControls?.get(key) as? JsonPrimitive)?.contentOrNull?.lowercase()?.takeIf { it in REASONING_WIRE_EFFORTS } }
        return if (effort != null) "requested $effort reasoning" else "reasoning setting sent"
    }

    /** Immutable request evidence; an emitted disable control does not prove backend compliance. */
    fun evidence(): JsonObject = buildJsonObject {
        put("physical_attempt_id", physicalAttemptId?.takeIf { runCatching { java.util.UUID.fromString(it) }.isSuccess }?.let(::JsonPrimitive) ?: JsonNull)
        put("profile_revision", profileRevision?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let(::JsonPrimitive) ?: JsonNull)
        put("configured_profile_reasoning", configuredProfileReasoning?.let(::JsonPrimitive) ?: JsonNull)
        put("requested_mode", requestedMode?.takeIf { it in setOf("AUTO", "ON", "OFF") }?.let(::JsonPrimitive) ?: JsonNull)
        put("requested_allow_reasoning", requestedAllowReasoning?.let(::JsonPrimitive) ?: JsonNull)
        put("requested_maximize_reasoning", requestedMaximizeReasoning?.let(::JsonPrimitive) ?: JsonNull)
        requestedIntelligenceEffort?.let { put("requested_intelligence_effort", it.name) }
        reasoningPreferenceSource?.takeIf {
            it in setOf("REQUEST_RESTRICTION", "CONVERSATION_OFF", "CONVERSATION_ON", "PROFILE_DEFAULT", "PROFILE_USER", "PROFILE_LEGACY_PROFILE", "PROFILE_LEGACY_LLAMA")
        }?.let { put("reasoning_preference_source", it) }
        put("disable_requested", disableRequested)
        put("serialized_control", transmittedControl?.let(::JsonPrimitive) ?: JsonNull)
        put("serialized_controls", serializedControls ?: JsonNull)
        put("serialized_disable", transmitsDisable)
        put("control_support", providerSupport)
        declaredDisableSupport?.let { put("route_declares_disable_support", it) }
        acknowledgedEffort?.takeIf { it in REASONING_WIRE_EFFORTS }?.let { put("acknowledged_effort", it) }
        decision?.let { put("decision", Json.encodeToJsonElement(ReasoningDecisionEvidence.serializer(), it)) }
        serializedSourceRanges?.let { put("serialized_source_ranges", it) }
        put("effective_reasoning", JsonNull)
        put("effective_settings_source", "NOT_MEASURED")
    }

    companion object {
        internal fun fromPayload(payload: String, config: ProviderRequestConfig): ReasoningControlReceipt =
            fromRequest(runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull(), config, true)

        internal fun fromRequest(root: JsonObject?, config: ProviderRequestConfig, includeSourceRanges: Boolean): ReasoningControlReceipt {
            val support = ProviderReasoningCapabilities.disableSupport(root, config)
            val receipt = fromRequest(root, config.allowReasoning, config.reasoningMode, config.profileRevision, config.configuredProfileReasoning, config.maximizeReasoning, includeSourceRanges)
            return receipt.copy(
                requestedIntelligenceEffort = config.requestedIntelligenceEffort,
                reasoningPreferenceSource = config.reasoningPreferenceSource,
                declaredDisableSupport = support,
                decision = reasoningDecisionEvidence(root, config, receipt)
            )
        }

        internal fun fromPayload(payload: String, allowReasoning: Boolean, requestedMode: dev.chungjungsoo.gptmobile.data.context.ReasoningMode = dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO, profileRevision: String? = null, configuredProfileReasoning: Boolean? = null, maximizeReasoning: Boolean? = null): ReasoningControlReceipt =
            fromRequest(runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull(), allowReasoning, requestedMode, profileRevision, configuredProfileReasoning, maximizeReasoning)

        private fun fromRequest(root: JsonObject?, allowReasoning: Boolean, requestedMode: dev.chungjungsoo.gptmobile.data.context.ReasoningMode, profileRevision: String?, configuredProfileReasoning: Boolean?, maximizeReasoning: Boolean?, includeSourceRanges: Boolean = true): ReasoningControlReceipt {
            fun JsonObject?.booleanSetting(key: String) = (this?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            fun JsonObject?.integerSetting(key: String) = (this?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            fun JsonObject?.enumSetting(key: String, allowed: Set<String>) = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it in allowed }
            val reasoning = root?.get("reasoning") as? JsonObject
            val enabled = reasoning.booleanSetting("enabled")
            val template = root?.get("chat_template_kwargs") as? JsonObject
            val templateControls = listOf("enable_thinking", "thinking").mapNotNull { key -> template.booleanSetting(key)?.let { key to it } }
            val effort = root.enumSetting("reasoning_effort", REASONING_WIRE_EFFORTS)
            val llamaBudget = root.integerSetting("reasoning_budget_tokens")?.takeIf { it in -1..16_777_216 }
            val preserve = template.booleanSetting("preserve_reasoning")
            val hasBudgetMessage = (root?.get("reasoning_budget_message") as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true
            val responseEffort = reasoning.enumSetting("effort", REASONING_WIRE_EFFORTS)
            val responseBudget = reasoning.integerSetting("max_tokens")?.takeIf { it in 0..16_777_216 }
            val anthropic = root?.get("thinking") as? JsonObject
            val anthropicType = anthropic.enumSetting("type", setOf("enabled", "adaptive", "disabled"))
            val anthropicBudget = anthropic.integerSetting("budget_tokens")?.takeIf { it >= 0 }
            val anthropicEffort = (root?.get("output_config") as? JsonObject).enumSetting("effort", setOf("low", "medium", "high", "xhigh", "max"))
            val google = (root?.get("generationConfig") as? JsonObject)?.get("thinkingConfig") as? JsonObject
            val googleBudget = google.integerSetting("thinkingBudget")?.takeIf { it >= -1 }
            val googleLevel = google.enumSetting("thinkingLevel", setOf("MINIMAL", "LOW", "MEDIUM", "HIGH", "minimal", "low", "medium", "high"))
            val includeThoughts = google.booleanSetting("includeThoughts")
            // Retain only typed, bounded settings. Prompt text, tokens, endpoint and arbitrary
            // provider extensions never become part of this durable request evidence.
            val controls = buildJsonObject {
                enabled?.let { put("reasoning.enabled", it) }
                templateControls.forEach { (key, value) -> put("chat_template_kwargs.$key", value) }
                effort?.let { put("reasoning_effort", it) }
                llamaBudget?.let { put("reasoning_budget_tokens", it) }
                preserve?.let { put("chat_template_kwargs.preserve_reasoning", it) }
                if (hasBudgetMessage) put("reasoning_budget_message_present", true)
                responseEffort?.let { put("reasoning.effort", it) }
                responseBudget?.let { put("reasoning.max_tokens", it) }
                anthropicType?.let { put("thinking.type", it) }
                anthropicBudget?.let { put("thinking.budget_tokens", it) }
                anthropicEffort?.let { put("output_config.effort", it) }
                googleBudget?.let { put("generationConfig.thinkingConfig.thinkingBudget", it) }
                googleLevel?.let { put("generationConfig.thinkingConfig.thinkingLevel", it) }
                includeThoughts?.let { put("generationConfig.thinkingConfig.includeThoughts", it) }
            }
            val control = controls.entries.joinToString(";") { (key, value) -> "$key=${(value as JsonPrimitive).content}" }.takeIf { it.isNotEmpty() }
            val disables = enabled == false || templateControls.any { !it.second } || effort == "none" || responseEffort == "none" || anthropicType == "disabled" || googleBudget == 0
            // A mixed payload is evidence of contradictory requested controls, not an
            // unambiguous transmitted disable. Visibility and Anthropic output effort
            // alone do not request reasoning, so neither creates a conflict.
            val enables = enabled == true ||
                templateControls.any { it.second } ||
                (effort != null && effort != "none") ||
                (responseEffort != null && responseEffort != "none") ||
                (responseBudget != null && responseBudget > 0) ||
                anthropicType in setOf("enabled", "adaptive") ||
                (anthropicBudget != null && anthropicBudget > 0) ||
                (googleBudget != null && googleBudget != 0) ||
                googleLevel != null
            val conflict = disables && enables
            val support = when {
                control == null -> "NOT_TRANSMITTED"
                conflict -> "CONFLICTING"
                !disables && controls.keys.all { it in setOf("reasoning_effort", "reasoning.effort", "reasoning.max_tokens", "thinking.budget_tokens", "output_config.effort", "generationConfig.thinkingConfig.thinkingBudget", "generationConfig.thinkingConfig.thinkingLevel") } -> "EFFORT_ONLY"
                controls.keys == setOf("generationConfig.thinkingConfig.includeThoughts") -> "VISIBILITY_ONLY"
                else -> "UNVERIFIED"
            }
            return ReasoningControlReceipt(!allowReasoning || requestedMode == dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF, control, disables && !conflict, support, profileRevision, configuredProfileReasoning, requestedMode.name, allowReasoning, maximizeReasoning, controls, if (includeSourceRanges) SerializedToolSourceRanges.from(root) else null)
        }
    }
}
