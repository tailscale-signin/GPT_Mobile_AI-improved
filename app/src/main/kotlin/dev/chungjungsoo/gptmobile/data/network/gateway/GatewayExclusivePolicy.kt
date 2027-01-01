package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.github.GatewayScopeIdentity
import dev.chungjungsoo.gptmobile.data.github.withGatewayIdentity
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import dev.chungjungsoo.gptmobile.data.research.researchHash

/** Identifies the saved connection without storing credentials. */
internal fun gatewayExclusiveConnectionKey(profileUid: String, endpoint: String): String =
    researchHash("$profileUid|${endpoint.trim().trimEnd('/')}")

internal fun IntelligenceEffort?.gatewayExclusiveLevel(): String = when (this) {
    IntelligenceEffort.INSTANT -> "instant"
    IntelligenceEffort.FAST -> "fast"
    IntelligenceEffort.MEDIUM -> "medium"
    IntelligenceEffort.DEEP -> "extra_high"
    IntelligenceEffort.PRO -> "pro"
    IntelligenceEffort.ULTRA -> "ultra"
    IntelligenceEffort.BALANCED, null -> "high"
}

internal const val GATEWAY_WEB_ULTRA = "web_ultra_v1"

internal const val GATEWAY_EXCLUSIVE_VISION_CONTRACT = "gptmobile.gateway.exclusive-vision.v4"
internal const val GATEWAY_EXCLUSIVE_TEXT_CONTRACT = "gptmobile.gateway.exclusive-text.v2"
internal const val GATEWAY_EXCLUSIVE_TOOLS_CONTRACT = "gptmobile.gateway.exclusive-tools.v3"

/** Frozen for the lifetime of the turn, including retries and provider dispatch. */
internal class GatewayExclusiveTurn(
    val level: String,
    val selection: GatewayQueuedSelection? = null,
    val marketplace: kotlinx.serialization.json.JsonObject? = null,
    val marketplaceCallLimit: Int? = null,
    val photoCount: Int = 0,
    val webFilters: GatewayWebFilters? = null
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<GatewayExclusiveTurn>
}

/** Only the accepted conversation supplies these preconditions. Profile headers cannot grant owner access. */
internal fun ProviderRequestConfig.withExclusiveOwner(selection: GatewayQueuedSelection?): ProviderRequestConfig {
    if (selection?.gatewayId == null && selection?.principalId == null) return this
    check(gatewayExclusiveLevel != null && selection != null && selection.profileUid == profileUid && selection.endpoint == apiUrl.trimEnd('/')) {
        "The saved Gateway destination changed. Restore the original profile before continuing."
    }
    return withGatewayIdentity(GatewayScopeIdentity(requireNotNull(selection.gatewayId), requireNotNull(selection.principalId)))
}

/** A successful HTTP response must acknowledge the durable exclusive policy. */
internal fun requireGatewayExclusiveReceipt(config: ProviderRequestConfig, status: Int, header: (String) -> String?) {
    if (config.gatewayExclusiveLevel == null || status !in 200..299) return
    check(
        config.extraHeaders["X-Gateway-Installation-ID"]?.let { it == header("X-Gateway-ID") } != false &&
            config.extraHeaders["X-Gateway-Principal-ID"]?.let { it == header("X-Gateway-Principal-ID") } != false &&
            header("X-Gateway-Execution-Mode") == "GATEWAY_EXCLUSIVE" &&
            header("X-Gateway-Detach-Safe") == "true" &&
            !header("X-Gateway-Job-ID").isNullOrBlank() &&
            header("X-Gateway-Policy-Hash")?.matches(Regex("sha256:[a-f0-9]{64}")) == true
    ) {
        "GATEWAY_EXCLUSIVE_RECEIPT_UNCONFIRMED: Reconcile the original saved command before retrying."
    }
}
