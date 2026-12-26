package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Configured intent only. No prompt, credential, raw address or inference claim is retained. */
internal object ProviderInvocationIdentity {
    fun onDevice(profileUid: String, model: String, purpose: String): JsonObject = buildJsonObject {
        put("schema", "provider.prepared-route.v1")
        put("profile_digest", researchHash(profileUid))
        put("route_digest", researchHash("LITERT_LM:$profileUid:$model"))
        put("requested_model_digest", researchHash(model))
        put("model_selection", "EXPLICIT")
        put("purpose", purpose.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,100}")) } ?: "unspecified")
        put("network_epoch", LocalServiceHealth.networkEpoch)
        put("evidence_scope", "PREPARED_NOT_DISPATCHED")
    }

    fun capture(config: ProviderRequestConfig): JsonObject = buildJsonObject {
        put("schema", "provider.prepared-route.v1")
        put("profile_digest", researchHash(config.profileUid.orEmpty()))
        put("route_digest", GatewayClientDiagnostics.routeIdentity(config))
        put("destination", dev.chungjungsoo.gptmobile.data.model.endpointLocality(config.apiUrl).name)
        put("requested_model_digest", researchHash(config.lockedModel ?: config.selectedModel.orEmpty()))
        put("model_selection", if ((config.lockedModel ?: config.selectedModel).isNullOrBlank() && config.providerType in setOf("LLAMA", "OLLAMA")) "GATEWAY_DEFAULT" else "EXPLICIT")
        put("purpose", config.requestRole.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,100}")) } ?: "unspecified")
        put("network_epoch", LocalServiceHealth.networkEpoch)
        put("evidence_scope", "PREPARED_NOT_DISPATCHED")
    }
}
