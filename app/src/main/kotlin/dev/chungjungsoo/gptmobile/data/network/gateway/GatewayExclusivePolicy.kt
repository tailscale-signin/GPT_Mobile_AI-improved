package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.research.researchHash

/** Identifies the saved connection without storing credentials. */
internal fun gatewayExclusiveConnectionKey(profileUid: String, endpoint: String): String =
    researchHash("$profileUid|${endpoint.trim().trimEnd('/')}")

internal fun IntelligenceEffort?.gatewayExclusiveLevel(): String = when (this) {
    IntelligenceEffort.INSTANT -> "instant"
    IntelligenceEffort.FAST -> "medium"
    IntelligenceEffort.DEEP -> "extra_high"
    IntelligenceEffort.PRO -> "pro"
    IntelligenceEffort.BALANCED, null -> "high"
}

internal const val GATEWAY_EXCLUSIVE_TEXT_CONTRACT = "gptmobile.gateway.exclusive-text.v2"
internal const val GATEWAY_EXCLUSIVE_TOOLS_CONTRACT = "gptmobile.gateway.exclusive-tools.v3"

/** Frozen for the lifetime of the turn, including retries and provider dispatch. */
internal class GatewayExclusiveTurn(val level: String) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<GatewayExclusiveTurn>
}

/** A successful HTTP response must acknowledge the durable exclusive policy. */
internal fun requireGatewayExclusiveReceipt(config: dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig, status: Int, header: (String) -> String?) {
    if (config.gatewayExclusiveLevel == null || status !in 200..299) return
    check(
        header("X-Gateway-Execution-Mode") == "GATEWAY_EXCLUSIVE" &&
            header("X-Gateway-Detach-Safe") == "true" &&
            !header("X-Gateway-Job-ID").isNullOrBlank() &&
            header("X-Gateway-Policy-Hash")?.matches(Regex("sha256:[a-f0-9]{64}")) == true
    ) {
        "GATEWAY_EXCLUSIVE_RECEIPT_UNCONFIRMED: Reconcile the original saved command before retrying."
    }
}
