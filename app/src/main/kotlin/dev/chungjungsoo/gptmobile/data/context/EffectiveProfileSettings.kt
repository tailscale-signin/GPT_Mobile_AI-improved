package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

data class EffectiveStreaming(val enabled: Boolean, val source: String)

/** The preview and provider adapter share precedence; neither changes a saved choice. */
object ProfileStreamingPolicy {
    fun resolve(profileEnabled: Boolean, providerOverride: Boolean?): EffectiveStreaming =
        EffectiveStreaming(providerOverride ?: profileEnabled, if (providerOverride == null) "PROFILE" else "PROVIDER_OVERRIDE")
}

/** Display the configured origin without credentials, path, query or fragment. */
object ProfileRoutePreview {
    fun origin(apiUrl: String): String {
        if (apiUrl.isBlank()) return "provider default"
        return runCatching {
            val uri = java.net.URI(apiUrl.trim())
            val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT)
            require(scheme in setOf("http", "https"))
            val host = requireNotNull(uri.host)
            "$scheme://$host" + if (uri.port >= 0) ":${uri.port}" else ""
        }.getOrDefault("invalid configured route")
    }
}

/** Configuration at admission, not proof of the model or route observed at the server. */
data class EffectiveProfileSettings(
    val effort: IntelligenceEffort?,
    val reasoning: ResolvedProfileReasoning,
    val streaming: EffectiveStreaming?,
    val provider: String,
    val selectedModel: String,
    val overridesValid: Boolean = true,
    val configuredRoute: String = "provider default"
) {
    val summary: String
        get() {
            val reasoningValue = when (reasoning.mode) {
                ReasoningMode.AUTO -> if (provider == "LLAMA") "Auto" else "Follow slider"
                ReasoningMode.ON -> "Always on"
                ReasoningMode.OFF -> "Off"
            }
            val origin = when (reasoning.source) {
                "PROFILE_LEGACY_PROFILE", "PROFILE_LEGACY_LLAMA" -> "older saved preference"
                "CONVERSATION_OFF", "CONVERSATION_ON" -> "conversation setting"
                "REQUEST_RESTRICTION" -> "request restriction"
                else -> "profile setting"
            }
            val stream = if (!overridesValid) {
                "Streaming: unavailable until provider overrides are corrected"
            } else {
                streaming?.let { "Streaming: ${if (it.enabled) "on" else "off"} (${if (it.source == "PROVIDER_OVERRIDE") "provider override" else "profile setting"})" }
                    ?: "Streaming: not observed"
            }
            return "Effort: ${effort?.title ?: "profile default"} · Reasoning: $reasoningValue ($origin)\n" +
                "$stream\nProvider: $provider · Selected model: ${selectedModel.ifBlank { "not selected" }}\nConfigured route: $configuredRoute"
        }
}
