package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.context.RouteCapabilityCache
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal class GatewayControlNegotiation(
    private val api: GatewayAPI,
    private val diagnostic: (String) -> Unit = { AppLogRecorder.record("Gateway", it) },
    now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private data class CapabilityAttempt(val capabilities: GatewayCapabilities? = null, val failure: GatewayCapabilityDiscoveryException? = null)
    private val cache = RouteCapabilityCache<CapabilityAttempt>(now, negativeTtl = 15_000, valueTtl = { if (it.failure != null) 15_000 else 300_000 })
    suspend fun prepare(config: ProviderRequestConfig): ProviderRequestConfig = try {
        currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.observePreparedRoute(config)
        prepareVerified(config)
    } catch (failure: GatewayCapabilityDiscoveryException) {
        val reason = if (failure.code == "GATEWAY_ISOLATION_UNAVAILABLE") dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.GATEWAY_ISOLATION_UNAVAILABLE else dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.GATEWAY_CAPABILITY_UNAVAILABLE
        currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.rejectedBeforeInference(reason)
        // A shared capability cache can contain a probe made for another profile.
        // Rebind only the requester; the originating probe and cooldown remain unchanged.
        throw GatewayCapabilityDiscoveryException(
            failure.message.orEmpty(),
            failure,
            failure.decodeReason,
            failure.fieldPath,
            failure.code,
            failure.httpStatus,
            dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity.capture(config)
        )
    }

    private suspend fun prepareVerified(config: ProviderRequestConfig): ProviderRequestConfig {
        val resume = currentCoroutineContext()[GatewayCapabilityResumeContext]
        resume?.validate(config)
        if (currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.MaskedProviderCall.Key] != null &&
            config.providerType in setOf("LLAMA", "OLLAMA")
        ) {
            if (resume != null) throw GatewayTurnRejected(GatewayTurnRejected.Reason.PRIVACY)
            return prepareMaskedDirectModel(
                config,
                knownGateway = { GatewayClientDiagnostics.runtimeEpoch(it) != "unobserved" },
                offersGateway = { api.getCapabilities(it, forceRefresh = true) != null }
            )
        }
        val exclusive = currentCoroutineContext()[GatewayExclusiveTurn]?.takeIf { config.gatewayExclusiveLevel != null }
        val selection = exclusive?.selection
        val photoCount = exclusive?.photoCount ?: 0
        val pinned = selection?.gatewayId != null || photoCount > 0
        val networkEpoch = LocalServiceHealth.networkEpoch
        // Captured display metadata and retention cannot bypass negotiation.
        val requestedHeaders = GatewayClientDiagnostics.preparationHeaders(config)
        val permittedHeaders = requestedHeaders.filterKeys { it.lowercase() !in profileHeaders }
        val permitted = config.copy(
            gatewayPhotoCount = 0,
            gatewayWebFilters = null,
            gatewayMarketplace = null,
            gatewayMarketplaceCallLimit = null,
            gatewayExecutionTelemetry = false,
            extraHeaders = permittedHeaders,
            gatewayConversationSync = false,
            gatewayQueuedModelLifecycle = false
        )
        val requested = permittedHeaders.filterKeys { it.startsWith("X-Gateway-", true) }
        val knownGateway = GatewayClientDiagnostics.runtimeEpoch(config) != "unobserved"
        val discoverLocalHistory = config.providerType in setOf("LLAMA", "OLLAMA") || currentCoroutineContext()[LocalGatewayTurn] != null
        // A gateway remains a gateway when diagnostics and optional request controls are disabled.
        if (requested.isEmpty() && !knownGateway && !discoverLocalHistory && resume == null && config.gatewayExclusiveLevel == null) return permitted
        val route = GatewayClientDiagnostics.routeIdentity(config)
        // Rechecking the same running Gateway must supersede a cached timeout or
        // withdrawn control set, even when another API instance owns that check.
        val identity = researchHash("$route|${selection?.gatewayId}|${selection?.principalId}|$networkEpoch|${GatewayClientDiagnostics.capabilityEpoch(config)}|${GatewayCapabilityReadRevisions.current(route)}")
        val capability = try {
            val attempt = cache.getOrLoad(identity, forceRefresh = resume != null || pinned) {
                try {
                    val probeConfig = permitted.copy(extraHeaders = permittedHeaders - requested.keys).withExclusiveOwner(selection)
                    val rememberedUnsupported = GatewaySurfacePolicy.shared.rememberedStatus(
                        GatewaySurfacePolicy.identity(probeConfig),
                        GatewaySurfacePolicy.Surface.CAPABILITIES
                    )
                    // A previously identified Gateway may have restarted or upgraded.
                    // Recheck a cached unsupported endpoint when the negotiation cache expires.
                    val recheck = rememberedUnsupported != null &&
                        (knownGateway || GatewayClientDiagnostics.runtimeEpoch(config) != "unobserved" || pinned || resume != null)
                    readCapabilitiesWithRecovery(route, probeConfig, pinned || recheck)?.also {
                        GatewayClientDiagnostics.observeInstance(config, it.instanceId)
                    }?.let { CapabilityAttempt(capabilities = it) }
                } catch (failure: GatewayCapabilityDiscoveryException) {
                    CapabilityAttempt(failure = failure)
                }
            }
            attempt?.failure?.let { throw it }
            attempt?.capabilities
        } catch (failure: GatewayCapabilityDiscoveryException) {
            // Optional debug metadata must not introduce a new availability gate for an ordinary inference route.
            if (config.gatewayExclusiveLevel != null || resume != null || discoverLocalHistory || knownGateway || GatewayClientDiagnostics.runtimeEpoch(config) != "unobserved" || requested.keys.any { !it.equals(GatewayClientDiagnostics.CLIENT_HEADER, true) }) throw failure
            return permitted.copy(extraHeaders = permittedHeaders - requested.keys)
        }
        // Discovery can observe gateway identity even when its capability endpoint rejects the request.
        if (capability == null && (config.gatewayExclusiveLevel != null || resume != null || knownGateway || GatewayClientDiagnostics.runtimeEpoch(config) != "unobserved")) {
            throw GatewayCapabilityDiscoveryException(
                "GATEWAY_CAPABILITY_UNAVAILABLE: The selected gateway no longer confirms its capabilities. Reconnect to the gateway software and retry; no model request was sent.",
                httpStatus = GatewaySurfacePolicy.shared.rememberedStatus(
                    GatewaySurfacePolicy.identity(permitted.copy(extraHeaders = permittedHeaders - requested.keys).withExclusiveOwner(selection)),
                    GatewaySurfacePolicy.Surface.CAPABILITIES
                )
            )
        }
        if (photoCount > 0 &&
            (
                photoCount > 10 ||
                    !config.requireGatewayConversation ||
                    !gatewayStoresVisibleTurn(config) ||
                    capability?.supportsContract("exclusiveVision", GATEWAY_EXCLUSIVE_VISION_CONTRACT) != true ||
                    capability.supportsFeature("conversation_sync_v1") != true
                )
        ) {
            throw GatewayCapabilityDiscoveryException(
                "GATEWAY_VISION_UNAVAILABLE: This Gateway cannot accept photos. Update the original Gateway or choose Read text only."
            )
        }
        if (config.gatewayExclusiveLevel != null &&
            photoCount == 0 &&
            (
                capability?.supportsContract("exclusiveTools", GATEWAY_EXCLUSIVE_TOOLS_CONTRACT) != true ||
                    capability?.supportsFeature("conversation_sync_v1") != true
                )
        ) {
            throw GatewayCapabilityDiscoveryException(
                "GATEWAY_EXCLUSIVE_UNSUPPORTED: This Gateway cannot accept exclusive tool tasks. Update the original Gateway or disable exclusive mode."
            )
        }
        if (selection?.gatewayId != null && (capability?.gatewayId != selection.gatewayId || capability?.principalId != selection.principalId)) {
            throw GatewayCapabilityDiscoveryException("GATEWAY_ACCOUNT_CHANGED: The saved Gateway installation or account could not be verified. Your message is kept.")
        }
        resume?.observedFresh(config, networkEpoch)
        val isolation = requested.filterKeys {
            it.lowercase() in setOf("x-gateway-allow-local-tools", "x-gateway-delegated-worker", "x-gateway-request-role")
        }
        val accepted = capability?.acceptedRequestHeaders.orEmpty().map(String::lowercase).toSet()
        val transmitted = if (capability == null) {
            // A definite 404/501 identifies a direct route. Preserve tool isolation if an older proxy understands it.
            isolation
        } else {
            if (isolation.keys.any { it.lowercase() !in accepted }) {
                throw GatewayCapabilityDiscoveryException("GATEWAY_ISOLATION_UNAVAILABLE: The selected gateway did not confirm the required tool isolation controls. Check or update that gateway and retry; no model request was sent.", code = "GATEWAY_ISOLATION_UNAVAILABLE")
            }
            requested.filterKeys { it.lowercase() in accepted } +
                profileDisplayHeaders(config.copy(gatewayConversationSync = capability.supportsFeature("conversation_sync_v1")), accepted)
        }
        val sourceCommit = (capability?.build?.get("sourceCommit") as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }
        val contract = if (capability == null) "UNSUPPORTED_GATEWAY_CONTRACT" else "GATEWAY_CONTRACT"
        diagnostic("CONTROL_NEGOTIATION · route=$identity · contract=$contract · requested=${requestedHeaders.keys.filter { it.startsWith("X-Gateway-", true) }.sorted()} · clientAllowed=${requested.keys.sorted()} · preparedForDispatch=${transmitted.keys.sorted()} · transmitted=Not measured · serverAdvertised=${capability?.acceptedRequestHeaders.orEmpty().distinct().sorted()} · serverAcknowledged=Not measured · serverCommit=${sourceCommit ?: "Not measured"} · effective=Not measured · gatewayVersion=${capability?.gatewayVersion ?: capability?.version ?: "unavailable"}")
        // Only the verified, saved exclusive turn may attach its profile grants to the chat POST.
        // Capability probes, direct models and ordinary chat never carry a marketplace selection.
        val verifiedTurn = exclusive?.takeIf {
            photoCount == 0 && it.level == config.gatewayExclusiveLevel && config.requireGatewayConversation && gatewayStoresVisibleTurn(config)
        }
        if (photoCount == 0 &&
            config.gatewayExclusiveLevel != null &&
            (exclusive?.webFilters != null || config.gatewayWebFilters != null) &&
            verifiedTurn?.webFilters == null
        ) {
            throw GatewayCapabilityDiscoveryException(
                "GATEWAY_WEB_FILTER_UNSUPPORTED: The saved web controls no longer match this turn. No query was sent."
            )
        }
        val marketplace = verifiedTurn?.marketplace
        // Negotiate once before creating the durable command. Never retry an admitted POST at another level.
        val level = if (config.gatewayExclusiveLevel == "medium" &&
            config.requestedIntelligenceEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.FAST &&
            photoCount == 0 &&
            capability?.supportsFeature("exclusive_fast_v1") == true
        ) {
            "fast"
        } else if (config.gatewayExclusiveLevel == "ultra" &&
            (photoCount > 0 || capability?.supportsFeature(GATEWAY_WEB_ULTRA) != true && capability?.supportsFeature("gateway_reasoning_v2") != true)
        ) {
            "pro"
        } else if (config.gatewayExclusiveLevel == "fast" &&
            capability?.supportsFeature("gateway_reasoning_v2") != true &&
            capability?.supportsFeature("exclusive_fast_v1") != true
        ) {
            "medium" // Legacy gateways use this name for their lowest nonzero level.
        } else {
            config.gatewayExclusiveLevel
        }
        val webFilters = if (verifiedTurn != null && capability?.supportsFeature("web_performance_v1") == true) {
            (verifiedTurn.webFilters ?: GatewayWebFilters()).copy(
                retainPerformance = dev.chungjungsoo.gptmobile.data.research.searchPerformanceRetentionAllowed()
            )
        } else {
            verifiedTurn?.webFilters
        }
        return permitted.copy(
            gatewayExclusiveLevel = level,
            gatewayWebFilters = webFilters?.negotiated(capability?.webFilterCapabilities.orEmpty()),
            gatewayPhotoCount = photoCount,
            gatewayMarketplace = marketplace,
            gatewayMarketplaceCallLimit = exclusive?.marketplaceCallLimit?.takeIf { marketplace != null },
            extraHeaders = permittedHeaders - requested.keys + transmitted,
            gatewayExecutionTelemetry = dev.chungjungsoo.gptmobile.data.diagnostics.reportedModelIdentifier(config.selectedModel) != null && capability?.supportsFeature("execution_telemetry_v1") == true,
            gatewayConversationSync = capability?.supportsFeature("conversation_sync_v1") == true,
            gatewayQueuedModelLifecycle = capability?.supportsFeature("queued_model_lifecycle_v1") == true &&
                capability?.supportsFeature("conversation_sync_v1") == true
        ).withExclusiveOwner(selection)
    }

    private suspend fun readCapabilitiesWithRecovery(route: String, config: ProviderRequestConfig, pinned: Boolean): GatewayCapabilities? {
        // Only the metadata GET is retried here. No inference has been dispatched.
        val observed = GatewayCapabilityReadRevisions.current(route)
        return try {
            api.getCapabilities(config, forceRefresh = pinned)
        } catch (failure: GatewayCapabilityDiscoveryException) {
            // A failure replayed from the shared cache or a cooldown is not new
            // evidence. Probing again for each caller would defeat that backoff.
            val replayed = observed != 0L && GatewayCapabilityReadRevisions.current(route) == observed
            if (replayed || GatewayCapabilityFailureEvidence.coolingDown(failure) || !GatewayCapabilityFailureEvidence.eligibleForWait(failure)) throw failure
            delay(1_000L)
            api.getCapabilities(config, forceRefresh = true)
        }
    }

    private fun profileDisplayHeaders(config: ProviderRequestConfig, accepted: Set<String>): Map<String, String> = buildMap {
        if (CONVERSATION_RETENTION.lowercase() in accepted) {
            val callerRole = config.extraHeaders.entries.firstOrNull { it.key.equals("X-Gateway-Request-Role", true) }?.value
            val delegated = config.extraHeaders.entries.any { it.key.equals("X-Gateway-Delegated-Worker", true) && it.value.equals("true", true) }
            val retain = if (config.gatewayConversationSync) {
                gatewayStoresVisibleTurn(config)
            } else {
                PROFILE_ID.lowercase() in accepted &&
                    config.queuePersistent &&
                    config.requestRole == "primary" &&
                    (callerRole == null || callerRole == "primary") &&
                    !delegated &&
                    config.profileUid?.matches(profileUidPattern) == true
            }
            put(CONVERSATION_RETENTION, if (retain) "full" else "none")
        }
        if (PROFILE_ID.lowercase() in accepted) {
            config.profileUid?.takeIf { it.matches(profileUidPattern) }?.let { put(PROFILE_ID, it) }
        }
        if (PROFILE_NAME.lowercase() in accepted) {
            config.profileName?.takeIf { it.isNotBlank() && it.length <= 1024 && it.none(Char::isISOControl) }?.let { name ->
                val bytes = name.toByteArray(Charsets.UTF_8)
                if (bytes.size <= 1024 && bytes.toString(Charsets.UTF_8) == name) {
                    put(PROFILE_NAME, java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
                }
            }
        }
    }

    private companion object {
        const val PROFILE_ID = "X-Gateway-Profile-ID"
        const val PROFILE_NAME = "X-Gateway-Profile-Name-Base64"
        const val CONVERSATION_RETENTION = "X-Gateway-Conversation-Retention"
        val profileHeaders = setOf(PROFILE_ID.lowercase(), PROFILE_NAME.lowercase(), CONVERSATION_RETENTION.lowercase())
        val profileUidPattern = Regex("[A-Za-z0-9_-]{1,160}")
    }
}
