package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitScope
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.Serializable

/** Only a never-dispatched inference can be parked here. This is not a replay grant. */
@Serializable
data class GatewayCapabilityWaitCheckpoint(
    val version: Int = 1,
    val routeDigest: String,
    val profileDigest: String,
    val modelDigest: String,
    val observedNetworkEpoch: Long,
    val taskDeadlineMillis: Long,
    val profileUidDigest: String? = null
) {
    internal val scope: String get() = "gateway-capability:$routeDigest:$profileDigest:$modelDigest"

    internal fun valid(now: Long): Boolean = version == 1 &&
        taskDeadlineMillis > now &&
        listOfNotNull(routeDigest, profileDigest, modelDigest, profileUidDigest).all { it.matches(Regex("[a-f0-9]{64}")) }

    internal fun matches(config: ProviderRequestConfig, model: String): Boolean =
        routeDigest == researchHash(GatewayClientDiagnostics.routeIdentity(config)) &&
            profileDigest == researchHash(config.profileRevision.orEmpty()) &&
            (profileUidDigest == null || profileUidDigest == researchHash(config.profileUid.orEmpty())) &&
            modelDigest == researchHash(model)

    internal fun observedWait(previous: kotlinx.serialization.json.JsonObject?): kotlinx.serialization.json.JsonObject {
        val observed = previous?.let(dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome::fromJson)
            ?: dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome()
        if (!observed.supported) return observed.toJson()
        return observed.copy(
            dispatch = dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome.Dispatch.NOT_DISPATCHED,
            dispatchScope = "CURRENT_INFERENCE_ADMISSION",
            acceptance = dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome.Acceptance.REJECTED,
            recovery = dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome.Recovery.WAIT_FOR_CAPABILITY,
            recoveryReason = "GATEWAY_CAPABILITY_UNAVAILABLE",
            completion = dev.chungjungsoo.gptmobile.data.agent.ObservedExecutionOutcome.Completion.INCOMPLETE,
            observedStage = "CONNECTION_PREFLIGHT",
            owner = "PROVIDER_WAIT_STORE"
        ).toJson()
    }
}

/** The claimed existing run installs this context; no metadata retry or fallback owner is added. */
internal class GatewayCapabilityResumeContext(val checkpoint: GatewayCapabilityWaitCheckpoint) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<GatewayCapabilityResumeContext>
    private var verifiedNetworkEpoch: Long? = null
    private var verifiedRuntime: String? = null

    fun validate(config: ProviderRequestConfig, now: Long = System.currentTimeMillis()) {
        check(checkpoint.valid(now) && checkpoint.matches(config, config.lockedModel ?: config.selectedModel.orEmpty())) { "GATEWAY_CAPABILITY_WAIT_ROUTE_OR_DEADLINE_CHANGED" }
    }

    fun observedFresh(config: ProviderRequestConfig, networkEpoch: Long) {
        validate(config)
        check(networkEpoch == LocalServiceHealth.networkEpoch) { "GATEWAY_CAPABILITY_WAIT_NETWORK_CHANGED" }
        verifiedNetworkEpoch = networkEpoch
        verifiedRuntime = GatewayClientDiagnostics.runtimeEpoch(config)
    }

    fun beforeDispatch(config: ProviderRequestConfig) {
        validate(config)
        check(verifiedNetworkEpoch == LocalServiceHealth.networkEpoch && verifiedRuntime == GatewayClientDiagnostics.runtimeEpoch(config)) { "GATEWAY_CAPABILITY_WAIT_FRESH_READ_REQUIRED" }
    }
}

internal suspend fun gatewayCapabilityWait(
    config: ProviderRequestConfig,
    model: String,
    failure: Exception,
    requestDispatched: Boolean,
    receivedPayload: Boolean,
    now: Long = System.currentTimeMillis()
): ProviderLimitDecision? {
    val error = failure as? GatewayCapabilityDiscoveryException ?: return null
    if (config.requestRole != "primary") return null
    if (requestDispatched || receivedPayload || config.profileUid.isNullOrBlank() || config.profileRevision.isNullOrBlank() || model.isBlank()) return null
    if (config.lockedModel != null && config.lockedModel != model || config.continuationPrefixDigest != null) return null
    if (!GatewayCapabilityFailureEvidence.eligibleForWait(error)) return null
    val context = currentCoroutineContext()
    val deadline = context[LocalMemoryWaitScope]?.taskDeadlineMillis ?: return null
    val original = context[GatewayCapabilityResumeContext]?.checkpoint
    val retainedDeadline = minOf(deadline, original?.taskDeadlineMillis ?: Long.MAX_VALUE)
    if (retainedDeadline <= now + 5_000L) return null
    val checkpoint = GatewayCapabilityWaitCheckpoint(
        routeDigest = researchHash(GatewayClientDiagnostics.routeIdentity(config)),
        profileDigest = researchHash(config.profileRevision.orEmpty()),
        modelDigest = researchHash(model),
        observedNetworkEpoch = LocalServiceHealth.networkEpoch,
        taskDeadlineMillis = retainedDeadline,
        profileUidDigest = researchHash(config.profileUid.orEmpty())
    )
    if (original != null && !original.matches(config, model)) return null
    return ProviderLimitDecision(
        provider = config.providerType ?: "OPENAI_COMPATIBLE",
        profileUid = requireNotNull(config.profileUid),
        model = model,
        retryAt = now + 5_000L,
        scope = checkpoint.scope,
        category = "GATEWAY_CAPABILITY_UNAVAILABLE",
        knownNotAccepted = true,
        retrySource = "GATEWAY_CAPABILITY_WAIT",
        gatewayCapabilityCheckpoint = checkpoint
    )
}
