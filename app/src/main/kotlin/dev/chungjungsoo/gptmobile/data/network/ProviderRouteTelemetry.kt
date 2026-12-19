package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.provider.RemoteProviderSessionFactory
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyAuthority
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.readiness.ConfiguredInferenceRoute
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation
import dev.chungjungsoo.gptmobile.data.readiness.configuredInferenceRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** The retry circuit can remove automatic retries. It never grants a request, probe or route change. */
internal object ProviderRouteTelemetry {
    private val history = ProviderRouteHealth()

    private fun key(revision: String): String? {
        val privacy = ConversationPrivacyContext.currentOrNull() ?: return null
        if (privacy.enabled || privacy.authority != ConversationPrivacyAuthority.VERIFIED_UNPROTECTED || (privacy.chatId ?: 0) <= 0) return null
        return "${ReadinessHints.networkEpoch.value}:${ReadinessInvalidation.catalogueEpoch}:$revision"
    }

    fun retries(config: ProviderRequestConfig, base: ResilientStreamingClient.RetryConfig): ResilientStreamingClient.RetryConfig {
        if (config.requestRole != "primary" || config.requireGatewayConversation || config.gatewayExclusiveLevel != null || config.freeProvider != null) return base
        val profile = config.profileRevision?.let(::key)?.let(history::current) ?: return base
        return base.copy(maxAttempts = profile.attempts(base.maxAttempts), initialDelayMs = profile.initialDelay(base.initialDelayMs, base.maxDelayMs))
    }

    fun observe(factory: RemoteProviderSessionFactory) = RemoteProviderSessionFactory { turns, platform, constraints ->
        val delegate = factory.open(turns, platform, constraints)
        if (constraints.publicSavedChatId == null ||
            constraints.requestRole !in setOf(null, "primary") ||
            constraints.requireGatewayConversation ||
            constraints.gatewayExclusiveLevel != null ||
            constraints.combined != null ||
            platform.compatibleType in setOf(ClientType.FREE, ClientType.LLAMA, ClientType.OLLAMA, ClientType.CUSTOM) ||
            configuredInferenceRoute(platform.compatibleType, platform.apiUrl) != ConfiguredInferenceRoute.CLOUD
        ) {
            return@RemoteProviderSessionFactory delegate
        }
        val revision = ConfiguredDispatchAuthority.profileRevision(platform)
        object : AgentProviderSession by delegate {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
                val route = key(revision)
                if (route == null || ConversationPrivacyContext.currentOrNull()?.chatId != constraints.publicSavedChatId) {
                    emitAll(delegate.streamRound(tools, exchanges))
                    return@flow
                }
                val sample = ProviderStreamSample()
                delegate.streamRound(tools, exchanges).collect { event ->
                    sample.accept(event)
                    emit(event)
                }
                if (key(revision) == route) {
                    val summary = sample.finish(history, route)
                    if (summary != null) {
                        AppLogRecorder.record("ProviderPerformance", "PRIMARY_PROVIDER_ROUND · samples=${summary.samples} · transientFailures=${summary.consecutiveFailures} · retryCircuitOpen=${summary.retryCircuitOpen} · medianFirstTextMs=${summary.medianFirstTextMillis} · p90RoundMs=${summary.p90Millis} · charactersPerSecond=${summary.charactersPerSecond} · longestPhase=${summary.longestPhase} · cacheHits=${summary.cacheHits}/${summary.cacheObservations}")
                    }
                }
            }
        }
    }
}

/** Measure visible response deltas only. A tool round, cancelled collection or missing receipt is not a successful answer. */
private class ProviderStreamSample {
    private val started = ProviderElapsedClock.now()
    private var first: Long? = null
    private var headers: Long? = null
    private var chars = 0L
    private var hit: Boolean? = null
    private var completed = false
    private var failed = false
    private var transient = false
    private var tools = false

    fun accept(event: ProviderEvent) {
        when (event) {
            is ProviderEvent.TextDelta -> {
                if (first == null && event.text.isNotBlank()) first = ProviderElapsedClock.now() - started
                chars += event.text.length
            }
            is ProviderEvent.Usage -> if (event.advisoryRole == null) {
                headers = headers ?: event.providerResponseTiming?.responseHeadersMs
                event.cachedPromptTokens?.takeIf { it >= 0 }?.let { hit = hit == true || it > 0 }
            }
            is ProviderEvent.Failed -> {
                failed = true
                val status = (event.failureDetails?.get("http_status") as? JsonPrimitive)?.intOrNull
                transient = event.failureDetails?.get("requires_reconciliation") != JsonPrimitive(true) &&
                    (
                        status in setOf(408, 429, 500, 502, 503, 504, 529) ||
                            event.errorCode in setOf("DNS_RESOLUTION_FAILED", "NETWORK_DISCONNECTED", "NETWORK_TIMEOUT", "CONNECTION_ABORTED", "INCOMPLETE_PROVIDER_STREAM")
                        )
            }
            is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> tools = true
            ProviderEvent.Completed -> completed = true
            else -> Unit
        }
    }

    fun finish(history: ProviderRouteHealth, key: String): ProviderRouteHealth.Profile? = when {
        failed && transient && !completed -> history.transientFailure(key)
        completed && !failed && !tools -> history.success(key, ProviderRouteHealth.Result(ProviderElapsedClock.now() - started, first, headers, chars, hit))
        else -> null
    }
}
