package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolCatalogConnectionDiscovery
import dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

class McpConnectionConfig(
    val connectionUid: String,
    val endpointUrl: String,
    val allowCleartext: Boolean,
    val authorizationHeader: String? = null,
    val googleApiKey: String? = null,
    /** Opaque saved-configuration/record revision; never the transport key or a plaintext credential hash. */
    val configurationRevision: String? = null
)

enum class McpConnectionHealthState {
    CONNECTED,
    DEGRADED,
    UNREACHABLE,
    AUTHENTICATION_REQUIRED,
    RECOVERING
}

enum class McpToolReadiness { NOT_DISCOVERED, DISCOVERING, READY, STALE }

data class McpConnectionHealth(
    val state: McpConnectionHealthState = McpConnectionHealthState.RECOVERING,
    val lastSuccessAtMs: Long? = null,
    val lastFailureAtMs: Long? = null,
    val latencyMs: Long? = null,
    val consecutiveFailures: Int = 0,
    val nextRetryAtMs: Long? = null,
    val lastError: String? = null,
    val availableToolCount: Int? = null,
    val connectionHealth: dev.chungjungsoo.gptmobile.data.network.ConnectionHealth = dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.UNKNOWN,
    val failedStage: String? = null,
    val toolReadiness: McpToolReadiness = McpToolReadiness.NOT_DISCOVERED,
    val executionVerified: Boolean? = null,
    val executionObservedAtMs: Long? = null,
    val lastErrorCode: String? = null,
    val failureConfigurationRevision: String? = null,
    val lastHttpStatus: Int? = null,
    val lastValidationRule: String? = null,
    val lastValidationField: String? = null,
    val lastDispatchEvidence: String? = null,
    val lastRetryDecision: String? = null,
    val lastDeclaredRpcErrorCode: Int? = null
) {
    val failureRetryable: Boolean? get() = if (lastFailureAtMs == null || state == McpConnectionHealthState.CONNECTED) null else nextRetryAtMs?.let { it != Long.MAX_VALUE }
    val toolsReady: Boolean get() = state == McpConnectionHealthState.CONNECTED && toolReadiness == McpToolReadiness.READY
}

class McpBackoffException(
    val connectionUid: String,
    val retryAtMs: Long
) : IllegalStateException("MCP connection is backing off until $retryAtMs.")

internal class McpCatalogueTimeoutException(timeout: Long? = null) :
    IllegalStateException(
        (timeout?.let { "MCP catalogue discovery exceeded $it ms." } ?: "MCP catalogue discovery timed out.") +
            " Saved catalogue and connection settings retained. Retry discovery or check server load."
    )

internal class McpCatalogInvalidatedException : IllegalStateException("MCP tools changed during discovery. Refresh the affected connection to use its complete current catalogue.")

internal class McpInitializationTimeoutException : IllegalStateException("MCP_INITIALIZATION_TIMEOUT: MCP initialization timed out. Check the server process and protocol endpoint, then retry.")

class McpEndpointConfigurationException(val httpStatus: Int? = null) :
    IllegalStateException(
        (if (httpStatus != null) "MCP endpoint returned HTTP $httpStatus during initialization. " else "MCP endpoint configuration is blocked by its previous initialization failure. ") +
            "Check the server URL/path and running service in Plugins/Tools, then reconnect."
    )

@Singleton
class McpClientManager internal constructor(
    private val httpClient: HttpClient,
    private val mediaStore: McpMediaStore? = null,
    private val interactions: McpInteractions? = null,
    private val transportConnectTimeoutMs: Long = 5_000,
    private val sessionConnectTimeoutMs: Long = 15_000,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val modern: ModernMcpTransport? = null,
    private val trust: dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore? = null,
    private val statistics: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository? = null,
    private val retryJitterMs: () -> Long = { kotlin.random.Random.nextLong(0, 1001) },
    private val catalogueScope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
    private val catalogueTimeoutMs: Long = 30_000L,
    private val savedCatalogues: McpCatalogStore? = null,
    private val profileRegistry: ProfileToolRegistry? = null
) {
    @Inject
    constructor(networkClient: NetworkClient, mediaStore: McpMediaStore, interactions: McpInteractions, tasks: dev.chungjungsoo.gptmobile.data.workspace.RemoteTaskStore, trust: dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore, statistics: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository, @dev.chungjungsoo.gptmobile.di.ReadinessScope scope: kotlinx.coroutines.CoroutineScope, savedCatalogues: McpCatalogStore, profileRegistry: ProfileToolRegistry) : this(networkClient(), mediaStore, interactions, modern = ModernMcpTransport(networkClient(), interactions, tasks), trust = trust, statistics = statistics, catalogueScope = scope, savedCatalogues = savedCatalogues, profileRegistry = profileRegistry)

    private val mutex = Mutex()
    private val healthOrder = McpHealthObservationOrder()

    // ponytail: one global lock serializes session setup only; use per-connection locks if startup contention becomes measurable.
    private val providerCooldowns = ConcurrentHashMap<String, Pair<String, Long>>()
    private val configurationFailures = ConcurrentHashMap<String, String>()
    private val protocolFailures = ConcurrentHashMap<String, Pair<String, McpProtocolConfigurationException>>()
    private val transportConfigurationKeys = ConcurrentHashMap<String, String>()
    private val sessions = mutableMapOf<String, Session>()
    private val inFlight = mutableMapOf<String, InFlight>()
    private val _health = MutableStateFlow<Map<String, McpConnectionHealth>>(emptyMap())
    val health = _health.asStateFlow()
    private val catalogueMutation = Any()
    private val catalogueRevisions = ConcurrentHashMap<String, Long>()
    private val invalidatedSavedCatalogues = ConcurrentHashMap.newKeySet<String>()

    init {
        modern?.onToolsChanged = ::toolsChanged
    }

    private fun catalogueRevision(uid: String) = catalogueRevisions[uid] ?: 0L

    private fun requireCatalogueRevision(uid: String, revision: Long) {
        if (catalogueRevision(uid) != revision) throw McpCatalogInvalidatedException()
    }

    /** Only a live, matching transport can expire this connection's retained metadata. */
    internal suspend fun toolsChanged(config: McpConnectionConfig) {
        val transportKey = config.validatedKey()
        val accepted = synchronized(catalogueMutation) {
            if (transportConfigurationKeys[config.connectionUid] != transportKey) {
                false
            } else {
                catalogueRevisions.compute(config.connectionUid) { _, previous -> (previous ?: 0L) + 1 }
                invalidatedSavedCatalogues += config.connectionUid
                val key = transportKey + ":" + dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch
                catalogue.remove(key)
                catalogueIdentities.remove(config.connectionUid)?.second?.let(catalogue::remove)
                validatedCatalogues.remove(config.connectionUid)
                restoredCatalogues.remove(key)
                legacyContracts.remove(config.connectionUid)
                _health.update { current ->
                    val previous = current[config.connectionUid]
                    if (previous == null) current else current + (config.connectionUid to previous.copy(toolReadiness = if (previous.availableToolCount == null) McpToolReadiness.NOT_DISCOVERED else McpToolReadiness.STALE))
                }
                true
            }
        }
        if (!accepted) return
        mutex.withLock { sessions[config.connectionUid]?.takeIf { it.key == transportKey }?.toolCatalog = null }
        profileRegistry?.invalidateSource("mcp/${config.connectionUid}")
        inventoryMetadata { savedCatalogues?.invalidate(config.connectionUid) }
    }

    private suspend fun modernTransport(config: McpConnectionConfig, refresh: Boolean = false): ModernMcpTransport? {
        val key = config.validatedKey()
        val quarantineIdentity = config.quarantineIdentity()
        protocolFailures[config.connectionUid]?.let { (identity, failure) ->
            if (!refresh && identity == quarantineIdentity) throw failure
            protocolFailures.remove(config.connectionUid)
            resetHealth(config.connectionUid)
        }
        val previousKey = transportConfigurationKeys.put(config.connectionUid, key)
        if (previousKey != null && previousKey != key) resetHealth(config.connectionUid)
        configurationFailures[config.connectionUid]?.let { failedIdentity ->
            if (!refresh && failedIdentity == quarantineIdentity) throw McpEndpointConfigurationException()
            configurationFailures.remove(config.connectionUid, failedIdentity)
            resetHealth(config.connectionUid)
        }
        providerCooldowns[config.connectionUid]?.let { (blockedKey, until) ->
            if (blockedKey != key || refresh) {
                providerCooldowns.remove(config.connectionUid)
                resetHealth(config.connectionUid)
            } else if (until == Long.MAX_VALUE) {
                throw McpAuthenticationRequiredException()
            } else if (until > nowMs()) {
                throw McpBackoffException(config.connectionUid, until)
            }
        }
        val transport = modern ?: return null
        val retryAt = healthSnapshot(config.connectionUid).nextRetryAtMs
        if (!refresh && retryAt != null && retryAt > nowMs()) throw McpBackoffException(config.connectionUid, retryAt)
        return transport.takeIf { it.supports(config, refresh) }
    }

    private val catalogue = dev.chungjungsoo.gptmobile.data.readiness.ReadinessSnapshotStore<String, List<Tool>>(clock = { System.nanoTime() / 1_000_000 })
    private val catalogueIdentities = ConcurrentHashMap<String, Pair<Long, String>>()
    private val validatedCatalogues = ConcurrentHashMap<String, Pair<String, List<Tool>>>()
    private val restoredCatalogues = ConcurrentHashMap.newKeySet<String>()
    private val catalogueProducers = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<List<Tool>>>()

    private val legacyHttp by lazy { LegacyMcpDeclarations.observing(httpClient) }
    private val legacyContracts = ConcurrentHashMap<String, Pair<String?, Map<String, JsonObject>>>()
    internal fun declarations(uid: String, revision: String?) =
        legacyContracts[uid]?.takeIf { it.first == revision }?.second ?: modern?.declarations(uid, revision).orEmpty()
    internal fun inventoryVersion(uid: String) = modern?.inventoryVersion(uid)
    internal suspend fun probeInventoryVersion(config: McpConnectionConfig): String? {
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        return modernTransport(config)?.inventoryVersion(config.connectionUid)
    }

    fun catalogueDiscovery(connectionUid: String): ToolCatalogConnectionDiscovery {
        val health = healthSnapshot(connectionUid)
        val policyEpoch = dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch
        val networkEpoch = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch
        val currentKey = transportConfigurationKeys[connectionUid]?.let { "$it:$policyEpoch" }
        val refreshing = health.toolReadiness == McpToolReadiness.DISCOVERING || currentKey?.let { catalogueProducers[it]?.isActive } == true
        val validatedNow = currentKey?.endsWith("|$networkEpoch:$policyEpoch") == true && validatedCatalogues[connectionUid]?.first == currentKey
        val state = when {
            health.state == McpConnectionHealthState.AUTHENTICATION_REQUIRED -> ToolCatalogDiscoveryState.AUTHENTICATION_REQUIRED
            refreshing -> ToolCatalogDiscoveryState.PENDING
            health.nextRetryAtMs == Long.MAX_VALUE -> ToolCatalogDiscoveryState.CONFIGURATION_REQUIRED
            (health.nextRetryAtMs ?: 0L) > nowMs() -> ToolCatalogDiscoveryState.RECOVERY_BACKOFF
            health.state in setOf(McpConnectionHealthState.DEGRADED, McpConnectionHealthState.UNREACHABLE) && health.lastFailureAtMs != null -> ToolCatalogDiscoveryState.FAILED
            validatedNow && health.toolReadiness == McpToolReadiness.READY && health.state == McpConnectionHealthState.CONNECTED -> ToolCatalogDiscoveryState.READY
            health.availableToolCount != null -> ToolCatalogDiscoveryState.STALE
            else -> ToolCatalogDiscoveryState.NOT_DISCOVERED
        }
        val revision = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest("$state|${health.lastSuccessAtMs}|${health.lastFailureAtMs}|${health.availableToolCount}|${health.lastErrorCode}|$policyEpoch|$networkEpoch")
        return ToolCatalogConnectionDiscovery(connectionUid, state, revision, health.availableToolCount, health.lastErrorCode, health.nextRetryAtMs, health.failedStage, health.lastValidationRule, health.lastValidationField, health.lastHttpStatus)
    }

    private fun catalogueBlocked(uid: String, health: McpConnectionHealthState): Boolean =
        health == McpConnectionHealthState.AUTHENTICATION_REQUIRED || protocolFailures.containsKey(uid) || configurationFailures.containsKey(uid)

    fun peekTools(config: McpConnectionConfig): List<Tool>? {
        val key = config.validatedKey() + ":" + dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch
        if (catalogueBlocked(config.connectionUid, healthSnapshot(config.connectionUid).state)) return null
        return catalogue.peek(key)?.value
    }

    suspend fun peekToolsForConnection(uid: String, endpointUrl: String? = null, allowCleartext: Boolean = false): List<Tool>? =
        peekToolsForConnection(uid, endpointUrl, allowCleartext, false)

    internal suspend fun peekToolsForConnection(uid: String, endpointUrl: String?, allowCleartext: Boolean, sessionMetadata: Boolean): List<Tool>? {
        val validatedKey = endpointUrl?.let { McpConnectionConfig(uid, it, allowCleartext).validatedKey() }
        val health = healthSnapshot(uid)
        // UID-only lookups must respect the same quarantine as endpoint-aware ones.
        if (catalogueBlocked(uid, health.state)) return null
        val identity = catalogueIdentities[uid]?.takeIf {
            it.first == dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch &&
                (validatedKey == null || it.second.substringBefore('|') == validatedKey.substringBefore('|'))
        }
        val networkEpoch = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch
        val current = identity?.takeIf { it.second.endsWith("|$networkEpoch:${it.first}") }?.let { catalogue.peek(it.second) }
        // Keep the last-known schema usable during transient network recovery. The cache
        // is scoped to the same endpoint, credentials and permission epoch, and expires
        // sooner than the normal readiness snapshot. Calls still pass through live
        // authorization, trust and transport checks before execution.
        val staleNetworkEligible = health.state in setOf(
            McpConnectionHealthState.DEGRADED,
            McpConnectionHealthState.UNREACHABLE,
            McpConnectionHealthState.RECOVERING
        )
        val snapshot = current ?: identity?.takeIf { staleNetworkEligible }?.let { catalogue.peek(it.second, 15 * 60_000L) }
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.readiness.ReadinessCacheObservation]?.read(snapshot != null, snapshot?.let { System.nanoTime() / 1_000_000 - it.observedAt > 300_000 } == true)
        if (snapshot == null && sessionMetadata && health.state == McpConnectionHealthState.CONNECTED && health.toolReadiness == McpToolReadiness.READY) {
            val key = identity?.second ?: return null
            if (key.endsWith("|$networkEpoch:${identity.first}") && transportConfigurationKeys[uid]?.let { "$it:${identity.first}" } == key) {
                return validatedCatalogues[uid]?.takeIf { it.first == key }?.second
            }
        }
        return snapshot?.value
    }

    fun catalogueAvailability(config: McpConnectionConfig): McpCatalogueAvailability {
        val key = config.validatedKey() + ":" + dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch
        val snapshot = catalogue.peek(key)
        val state = healthSnapshot(config.connectionUid)
        val authorized = when {
            state.state == McpConnectionHealthState.AUTHENTICATION_REQUIRED -> false
            state.lastSuccessAtMs != null -> true
            else -> null
        }
        val sameConfiguration = transportConfigurationKeys[config.connectionUid] == config.validatedKey()
        val recentResponse = state.lastSuccessAtMs?.let { nowMs() - it in 0..60_000L } == true
        val healthy = sameConfiguration && recentResponse && state.state == McpConnectionHealthState.CONNECTED && !catalogueBlocked(config.connectionUid, state.state)
        val validated = validatedCatalogues[config.connectionUid]
        val discovered = validated != null && validated.first == key && snapshot?.value == validated.second
        return McpCatalogueAvailability(snapshot != null, authorized.takeIf { sameConfiguration }, healthy, snapshot != null && healthy && authorized == true && discovered, catalogueProducers.containsKey(key), snapshot?.observedAt, state.executionVerified.takeIf { sameConfiguration }, state.executionObservedAtMs.takeIf { sameConfiguration })
    }

    fun clearReadinessCache(cancelProducers: Boolean = true, trimSignal: Int? = null) {
        val reason = trimSignal?.let { dev.chungjungsoo.gptmobile.data.memory.MemoryTrimPolicy.readinessEvictionReason(it) ?: "MEMORY_TRIM" }
            ?: dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueReason
        val connectionCount = catalogueIdentities.size
        val producerCount = catalogueProducers.size
        // Empty repeat trims still invalidate in-flight publication, but do not repeat an obsolete authority-change claim.
        if (cancelProducers || connectionCount > 0 || validatedCatalogues.isNotEmpty() || restoredCatalogues.isNotEmpty() || producerCount > 0) {
            val trim = trimSignal?.coerceIn(0, 100)?.let { " · trimSignal=$it" }.orEmpty()
            AppLogRecorder.record("MCP", "CATALOGUE_INVALIDATED · reason=$reason · catalogueEpoch=${dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch} · connectionCount=$connectionCount · producerCount=$producerCount · cancelProducers=$cancelProducers$trim")
        }
        catalogueIdentities.clear()
        validatedCatalogues.clear()
        _health.update { current ->
            current.mapValues { (_, value) -> value.copy(toolReadiness = if (value.availableToolCount == null) McpToolReadiness.NOT_DISCOVERED else McpToolReadiness.STALE) }
        }
        restoredCatalogues.clear()
        catalogue.invalidate()
        if (cancelProducers) {
            synchronized(catalogueProducers) {
                catalogueProducers.values.forEach { it.cancel() }
                catalogueProducers.clear()
            }
        }
    }

    suspend fun listTools(config: McpConnectionConfig, forceRefresh: Boolean = false, awaitCompletion: Boolean = false, passiveBackoff: Boolean = false): List<Tool> =
        listToolsWithReceipt(config, forceRefresh, awaitCompletion, passiveBackoff).tools

    internal suspend fun listToolsWithReceipt(config: McpConnectionConfig, forceRefresh: Boolean, awaitCompletion: Boolean, passiveBackoff: Boolean): McpDiscoveryReceipt {
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val discoveryContext = kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryContext]
            ?: McpDiscoveryContext(if (forceRefresh) McpDiscoveryTrigger.EXPLICIT_UNSPECIFIED else McpDiscoveryTrigger.AUTOMATIC_RESOLUTION)
        val requestOwner = McpDiscoveryRequestScope.capture(kotlinx.coroutines.currentCoroutineContext())
        return if (discoveryContext.beforeOwnedDispatch == null) {
            acquireCatalogue(config, forceRefresh, awaitCompletion, passiveBackoff, discoveryContext, catalogueScope, requestOwner)
        } else {
            // Joining existing work does not transfer ownership. A producer started here
            // remains a child of the bounded audit probe and stops with that probe.
            supervisorScope { acquireCatalogue(config, forceRefresh, awaitCompletion, passiveBackoff, discoveryContext, this, requestOwner) }
        }
    }

    private suspend fun acquireCatalogue(
        config: McpConnectionConfig,
        forceRefresh: Boolean,
        awaitCompletion: Boolean,
        passiveBackoff: Boolean,
        discoveryContext: McpDiscoveryContext,
        producerScope: CoroutineScope,
        requestOwner: McpDiscoveryRequestScope?
    ): McpDiscoveryReceipt {
        var cacheReason = McpCatalogueCacheReason.NOT_EVALUATED
        fun recordDecision(decision: McpDiscoveryDecision) = AppLogRecorder.record("MCP", mcpDiscoveryDiagnostic(config, discoveryContext.trigger, forceRefresh, decision, cacheReason))
        fun cached(tools: List<Tool>) = McpDiscoveryReceipt(tools, McpDiscoverySource.CACHED).also { discoveryContext.onSource(it.source) }
        recordDecision(McpDiscoveryDecision.REQUESTED)
        val policyEpoch = dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch
        val inventoryRevision = catalogueRevision(config.connectionUid)
        protocolFailures[config.connectionUid]?.takeIf { !forceRefresh && it.first == config.quarantineIdentity() }?.let { (_, failure) ->
            recordDecision(McpDiscoveryDecision.PAUSED_CONFIGURATION)
            if (passiveBackoff && !awaitCompletion) return cached(emptyList())
            throw failure
        }
        // Check before loading saved metadata or joining a producer. Network epoch
        // changes cannot repair a rejected initialization on the same saved revision.
        if (!forceRefresh && configurationFailures[config.connectionUid] == config.quarantineIdentity()) {
            recordDecision(McpDiscoveryDecision.PAUSED_CONFIGURATION)
            if (passiveBackoff && !awaitCompletion) return cached(emptyList())
            throw McpEndpointConfigurationException()
        }
        if (!forceRefresh && healthSnapshot(config.connectionUid).state == McpConnectionHealthState.AUTHENTICATION_REQUIRED && providerCooldowns[config.connectionUid]?.first == config.validatedKey()) {
            recordDecision(McpDiscoveryDecision.PAUSED_AUTHENTICATION)
            throw McpAuthenticationRequiredException()
        }
        val key = config.validatedKey() + ":" + policyEpoch
        val availability = catalogueAvailability(config)
        val snapshot = catalogue.peek(key, 300_000)
        val ready = if (forceRefresh || !availability.executionAvailable) null else snapshot
        cacheReason = when {
            forceRefresh -> McpCatalogueCacheReason.EXPLICIT_REFRESH
            ready != null -> McpCatalogueCacheReason.HIT
            catalogueIdentities[config.connectionUid]?.second?.let { it != key } == true -> McpCatalogueCacheReason.IDENTITY_CHANGED
            snapshot == null -> McpCatalogueCacheReason.MISSING_OR_EXPIRED
            !availability.connectionHealthy -> McpCatalogueCacheReason.HEALTH_STALE
            else -> McpCatalogueCacheReason.CATALOGUE_UNVERIFIED
        }
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.readiness.ReadinessCacheObservation]?.read(ready != null)
        ready?.let {
            recordDecision(McpDiscoveryDecision.LIVE_CACHE)
            catalogueIdentities[config.connectionUid] = policyEpoch to key
            return cached(it.value)
        }
        val connectionHealth = healthSnapshot(config.connectionUid)
        // Let a changed saved revision reach the revision-bound quarantine gate,
        // including when endpoint and credentials themselves have not changed.
        val quarantineIdentity = config.quarantineIdentity()
        val configurationRepairPending = protocolFailures[config.connectionUid]?.first?.let { it != quarantineIdentity } == true ||
            configurationFailures[config.connectionUid]?.let { it != quarantineIdentity } == true
        if (passiveBackoff &&
            !forceRefresh &&
            !awaitCompletion &&
            !configurationRepairPending &&
            transportConfigurationKeys[config.connectionUid] == config.validatedKey() &&
            (connectionHealth.nextRetryAtMs ?: 0) > nowMs()
        ) {
            recordDecision(McpDiscoveryDecision.WAITING_BACKOFF)
            // Optional discovery must not wait on a known-down endpoint. Its existing
            // health controller owns recovery; execution still validates live access.
            return cached(peekToolsForConnection(config.connectionUid, config.endpointUrl, config.allowCleartext).orEmpty())
        }
        // Restore metadata only for the exact endpoint and credential identity. A saved
        // schema is never a handshake/authorization receipt; live calls still validate.
        val restoreEpoch = catalogue.epoch
        if (restoredCatalogues.size > 64) restoredCatalogues.clear()
        val restored = if (!forceRefresh && !awaitCompletion && config.connectionUid !in invalidatedSavedCatalogues && restoredCatalogues.add(key)) {
            try {
                savedCatalogues?.load(config.connectionUid, config.catalogueIdentity(), nowMs())?.takeIf {
                    policyEpoch == dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch && restoreEpoch == catalogue.epoch
                }?.let { tools ->
                    val bytes = tools.sumOf { it.toString().toByteArray().size }
                    synchronized(catalogueMutation) {
                        if (catalogueRevision(config.connectionUid) != inventoryRevision) {
                            null
                        } else if (catalogue.restore(key, tools, bytes, restoreEpoch)) {
                            catalogueIdentities[config.connectionUid] = policyEpoch to key
                            tools
                        } else {
                            catalogue.peek(key)?.value
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                restoredCatalogues.remove(key)
                throw cancelled
            }
        } else {
            null
        }
        // A shared application-owned producer must not discard its initiating chat's
        // policy or inherit the settings of whichever conversation is visible later.
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val privacy = dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext.capture()
            ?: dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext(null, false)
        val (producer, source) = synchronized(catalogueProducers) {
            // Awaiters can observe a terminal producer before its completion handler
            // removes it. Only share live discovery; explicit refresh must not inherit
            // an already-completed failure from that cleanup window.
            val shared = catalogueProducers[key]?.takeUnless { it.isCompleted }
            if (shared != null) {
                recordDecision(McpDiscoveryDecision.SHARED_PRODUCER)
                return@synchronized shared to McpDiscoverySource.SHARED
            }
            val owned = producerScope.async(context = discoveryContext + privacy + (requestOwner ?: kotlin.coroutines.EmptyCoroutineContext), start = kotlinx.coroutines.CoroutineStart.LAZY) {
                requestOwner?.requireAvailable()
                val ownerRemaining = requestOwner?.remainingMillis() ?: Long.MAX_VALUE
                val taskLimitsProducer = ownerRemaining <= catalogueTimeoutMs
                val ownedTimeout = minOf(catalogueTimeoutMs, ownerRemaining)
                recordDecision(McpDiscoveryDecision.START_ACQUISITION)
                AppLogRecorder.record("MCP", "CATALOGUE_OWNER · owner=${if (requestOwner == null) "BOUNDED_BACKGROUND" else "ORIGINAL_TASK"} · timeoutMs=$ownedTimeout · joiningCallerCharged=false")
                val acquired = withContext(McpDiscoveryTaskDeadline(taskLimitsProducer)) {
                    withTimeoutOrNull(ownedTimeout) {
                        val epoch = catalogue.epoch
                        discoveryContext.beforeOwnedDispatch?.invoke()
                        discoveryContext.onOwnedConfigurationRevision(config.configurationRevision)
                        val tools = fetchCatalogue(config, forceRefresh).toList()
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val bytes = validateMcpCatalogue(tools)
                        check(policyEpoch == dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch) { "MCP readiness invalidated during acquisition." }
                        val published = synchronized(catalogueMutation) {
                            requireCatalogueRevision(config.connectionUid, inventoryRevision)
                            catalogue.publish(key, tools, bytes, epoch).also { published ->
                                if (published) {
                                    if (catalogueIdentities.size >= 16) catalogueIdentities.keys.firstOrNull()?.let(catalogueIdentities::remove)
                                    catalogueIdentities[config.connectionUid] = policyEpoch to key
                                }
                            }
                        }
                        if (published) {
                            try {
                                savedCatalogues?.save(config.connectionUid, config.catalogueIdentity(), tools, nowMs()) {
                                    catalogueRevision(config.connectionUid) == inventoryRevision && policyEpoch == dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch && epoch == catalogue.epoch
                                }
                                synchronized(catalogueMutation) {
                                    if (catalogueRevision(config.connectionUid) == inventoryRevision) invalidatedSavedCatalogues.remove(config.connectionUid)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                AppLogRecorder.record("MCP", "CATALOG_PERSIST_UNAVAILABLE · connection=${config.connectionUid} · reason=${failure.javaClass.simpleName} · liveCatalogRetained=true", "W")
                            }
                        }
                        requireCatalogueRevision(config.connectionUid, inventoryRevision)
                        tools
                    }
                }
                acquired ?: if (taskLimitsProducer) {
                    throw dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetExceeded("TOOL_METADATA_DEADLINE_REACHED")
                } else {
                    throw McpCatalogueTimeoutException(catalogueTimeoutMs)
                }
            }.also { next ->
                catalogueProducers[key] = next
                next.invokeOnCompletion { synchronized(catalogueProducers) { catalogueProducers.remove(key, next) } }
            }
            owned to McpDiscoverySource.FRESH
        }
        discoveryContext.onSource(source)
        producer.start()
        if (restored != null) return cached(restored)
        // Interactive resolution may use a cached snapshot, but a health check must
        // observe the completed catalogue before claiming the endpoint has no tools.
        val result = if (awaitCompletion) {
            val remaining = requestOwner?.remainingMillis() ?: Long.MAX_VALUE
            try {
                withTimeoutOrNull(minOf(catalogueTimeoutMs, remaining)) { producer.await() }
                    ?: if (remaining <= catalogueTimeoutMs) {
                        throw dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetExceeded("TOOL_METADATA_DEADLINE_REACHED")
                    } else {
                        throw McpCatalogueTimeoutException(catalogueTimeoutMs)
                    }
            } catch (deadline: kotlinx.coroutines.TimeoutCancellationException) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (requestOwner?.knownDeadlineExpired == true) throw dev.chungjungsoo.gptmobile.data.agent.ToolMetadataBudgetExceeded("TOOL_METADATA_DEADLINE_REACHED", deadline)
                throw McpCatalogueTimeoutException(catalogueTimeoutMs)
            }
        } else {
            withTimeoutOrNull(2_000L) { producer.await() } ?: return cached(catalogue.peek(key)?.value.orEmpty())
        }
        if (catalogue.peek(key) != null) catalogueIdentities[config.connectionUid] = policyEpoch to key
        return McpDiscoveryReceipt(result, source)
    }

    private suspend fun fetchCatalogue(config: McpConnectionConfig, forceRefresh: Boolean): List<Tool> {
        // A policy denial cannot replace server health or invalidate its retained catalogue.
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val observation = healthOrder.begin(config.connectionUid, config.validatedKey(), config.configurationRevision)
        val responseEvidence = dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation()
        var retained: DiscoveryPolicyState? = null
        healthOrder.publish(observation) {
            retained = DiscoveryPolicyState(
                _health.value[config.connectionUid],
                validatedCatalogues[config.connectionUid],
                protocolFailures[config.connectionUid],
                configurationFailures[config.connectionUid],
                providerCooldowns[config.connectionUid],
                transportConfigurationKeys[config.connectionUid]
            )
            _health.update { current ->
                val previous = current[config.connectionUid] ?: McpConnectionHealth()
                current + (config.connectionUid to previous.copy(toolReadiness = if (previous.toolsReady) McpToolReadiness.READY else McpToolReadiness.DISCOVERING))
            }
        }
        return try {
            withContext(dev.chungjungsoo.gptmobile.data.network.LocalMetadataReadAttempt(0, observation.operationId) + responseEvidence) {
                listToolsUnchecked(config, forceRefresh, observation)
            }
        } catch (cancelled: CancellationException) {
            val taskExpired = (cancelled is kotlinx.coroutines.TimeoutCancellationException && kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryTaskDeadline]?.limitsProducer == true) ||
                kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryRequestScope]?.knownDeadlineExpired == true
            AppLogRecorder.record(
                "MCP",
                "CATALOG_ACQUISITION_CANCELLED · connection=${config.connectionUid} · owner=${if (kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryRequestScope] == null) "APPLICATION_DISCOVERY" else "ORIGINAL_TASK"} · reason=${if (taskExpired) {
                    "TASK_DEADLINE"
                } else if (cancelled is kotlinx.coroutines.TimeoutCancellationException) {
                    "CATALOG_DEADLINE"
                } else {
                    "OWNER_CANCELLED_OR_INVALIDATED"
                }} · transportFailure=${cancelled is kotlinx.coroutines.TimeoutCancellationException && !taskExpired}"
            )
            if (cancelled is kotlinx.coroutines.TimeoutCancellationException && !taskExpired) recordFailure(config.connectionUid, McpCatalogueTimeoutException(catalogueTimeoutMs), observation = observation, stage = "discovery")
            throw cancelled
        } catch (error: Exception) {
            error.metadataBudgetFailure()?.let { budgetFailure ->
                // Exhausting a caller's allowance is not evidence that a server failed.
                healthOrder.publish(observation) { if (!observation.responseObserved) retained?.restore(config.connectionUid) }
                throw budgetFailure
            }
            if (error.isLocalPrivacyPolicyRejection()) {
                healthOrder.publish(observation) {
                    if (!observation.responseObserved) retained?.restore(config.connectionUid)
                }
                val earlierResponse = responseEvidence.observedAtEpochMs
                val earlierUncertainRead = responseEvidence.hasInterruptedRead
                if (earlierResponse != null || earlierUncertainRead) throw McpDiscoveryPolicyRejection(error, earlierResponse)
                throw error
            }
            if (error is McpBackoffException) throw error
            if (error is McpCatalogInvalidatedException) throw error
            // A shared TCP cooldown is a local refusal to dispatch. Counting it again
            // here would extend the per-connection breaker without contacting the server.
            if (!observation.responseObserved && error.isMcpRefusalCooldown()) {
                healthOrder.publish(observation) { retained?.restore(config.connectionUid) }
                throw error
            }
            // The remembered endpoint gate is not a new HTTP exchange or observation.
            if (error is McpEndpointConfigurationException && error.httpStatus == null) throw error
            if (error is McpProtocolConfigurationException) {
                val previous = protocolFailures[config.connectionUid]
                if (previous?.first == config.quarantineIdentity() && previous.second === error) throw error
                healthOrder.publish(observation) {
                    if (protocolFailures.size >= 64) protocolFailures.keys.firstOrNull()?.let(protocolFailures::remove)
                    protocolFailures[config.connectionUid] = config.quarantineIdentity() to error
                }
            }
            if (error !is McpProtocolConfigurationException) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.recordFailure(config.endpointUrl, error)
            if (error.isMcpUnauthorized()) providerCooldowns[config.connectionUid] = config.validatedKey() to Long.MAX_VALUE
            recordFailure(config.connectionUid, error, observation = observation, stage = "discovery")
            throw error
        } finally {
            healthOrder.publish(observation) {
                _health.update { current ->
                    val previous = current[config.connectionUid]
                    if (previous?.toolReadiness != McpToolReadiness.DISCOVERING) {
                        current
                    } else {
                        current + (config.connectionUid to previous.copy(toolReadiness = if (previous.availableToolCount == null) McpToolReadiness.NOT_DISCOVERED else McpToolReadiness.STALE))
                    }
                }
            }
        }
    }

    /** A denied request did not establish new health; restore only under its ordered observation. */
    private inner class DiscoveryPolicyState(
        val health: McpConnectionHealth?,
        val validated: Pair<String, List<Tool>>?,
        val protocolFailure: Pair<String, McpProtocolConfigurationException>?,
        val configurationFailure: String?,
        val cooldown: Pair<String, Long>?,
        val transportKey: String?
    ) {
        fun restore(uid: String) {
            _health.update { if (health == null) it - uid else it + (uid to health) }
            fun <T> restore(map: MutableMap<String, T>, value: T?) {
                if (value == null) map.remove(uid) else map[uid] = value
            }
            restore(validatedCatalogues, validated)
            restore(protocolFailures, protocolFailure)
            restore(configurationFailures, configurationFailure)
            restore(providerCooldowns, cooldown)
            restore(transportConfigurationKeys, transportKey)
        }
    }

    private suspend fun listToolsUnchecked(config: McpConnectionConfig, forceRefresh: Boolean, observation: McpHealthObservationOrder.Token): List<Tool> {
        val revision = catalogueRevision(config.connectionUid)
        modernTransport(config, forceRefresh)?.let { transport ->
            return transport.listTools(config).also {
                validateMcpCatalogue(it)
                legacyContracts.remove(config.connectionUid)
                dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.recordHandshakeSuccess(config.endpointUrl)
                synchronized(catalogueMutation) {
                    requireCatalogueRevision(config.connectionUid, revision)
                    recordSuccess(config.connectionUid, availableToolCount = it.size, observation = observation, discoveredTools = it)
                }
                recordCatalog(config, it)
            }
        }
        var observedNetwork = false
        val result = withSession(config, bypassBackoff = forceRefresh, recordFailures = false, recordResponses = false, observation = observation) { session ->
            session.toolCatalogMutex.withLock {
                val now = nowMs()
                session.toolCatalog?.takeIf { !forceRefresh && catalogueAvailability(config).executionAvailable && now - it.loadedAtMs < TOOL_CATALOG_TTL_MS }?.tools ?: withMcpConnectivityLease(config) {
                    val tools = mutableListOf<Tool>()
                    val declarations = mutableMapOf<String, JsonObject>()
                    var contractBytes = 0L
                    val seenCursors = mutableSetOf<String>()
                    var pageCount = 0
                    var cursor: String? = null
                    do {
                        check(++pageCount <= MAX_TOOL_PAGES) { "MCP server returned too many tool pages." }
                        val (page, raw) = session.declarations.list {
                            session.client.listTools(request = if (cursor == null) ListToolsRequest() else ListToolsRequest(PaginatedRequestParams(cursor)))
                        }
                        raw.zip(page.tools).forEach { (declaration, tool) ->
                            val existing = declarations.put(tool.name, declaration)
                            require(existing == null || existing == declaration) { "Conflicting MCP tool declarations" }
                            if (existing == null) contractBytes += declaration.toString().toByteArray().size
                            require(contractBytes <= 4L * 1024 * 1024) { "MCP catalogue exceeds metadata bounds" }
                        }
                        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation]?.responded()
                        dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.success(URI(config.endpointUrl).host)
                        tools += page.tools
                        check(tools.size <= MAX_DISCOVERED_TOOLS) { "MCP server returned too many tools." }
                        cursor = page.nextCursor
                        check(cursor == null || seenCursors.add(cursor)) { "MCP server returned a repeated tools cursor." }
                    } while (cursor != null)
                    tools.distinct().also {
                        validateMcpCatalogue(it)
                        observedNetwork = true
                        synchronized(catalogueMutation) {
                            requireCatalogueRevision(config.connectionUid, revision)
                            legacyContracts[config.connectionUid] = config.configurationRevision to declarations.toMap()
                            session.toolCatalog = ToolCatalog(it, nowMs())
                        }
                    }
                }
            }
        }
        if (observedNetwork) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.recordHandshakeSuccess(config.endpointUrl)
        synchronized(catalogueMutation) {
            requireCatalogueRevision(config.connectionUid, revision)
            if (observedNetwork) recordSuccess(config.connectionUid, availableToolCount = result.size, observation = observation, discoveredTools = result)
        }
        recordCatalog(config, result)
        return result
    }

    private suspend fun recordCatalog(config: McpConnectionConfig, tools: List<Tool>) {
        val fingerprint = dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository.digest(tools.sortedBy { it.name }.joinToString { it.toString() })
        val changed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { trust?.observeCatalog(config.connectionUid, fingerprint) == true }
        if (changed) dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("MCP", "Tool catalog refreshed · savedPermissions=retained")
    }

    suspend fun callTool(
        config: McpConnectionConfig,
        toolName: String,
        arguments: JsonObject,
        callId: String? = null,
        metadata: JsonObject? = null,
        beforeDispatch: (suspend () -> Unit)? = null,
        expectedTool: Tool? = null,
        expectedDeclaration: JsonObject? = null
    ): CallToolResult {
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val key = config.validatedKey()
        providerCooldowns[config.connectionUid]?.let { (blockedKey, until) ->
            if (blockedKey == key && until == Long.MAX_VALUE) throw McpAuthenticationRequiredException()
            if (blockedKey == key && until > nowMs()) throw McpBackoffException(config.connectionUid, until)
            providerCooldowns.remove(config.connectionUid)
            resetHealth(config.connectionUid)
        }
        val inventoryRevision = catalogueRevision(config.connectionUid)
        val executableTools = if (catalogueAvailability(config).executionAvailable) {
            peekTools(config).orEmpty()
        } else {
            listTools(config, awaitCompletion = true)
        }
        if (!catalogueAvailability(config).executionAvailable) throw McpLocalToolRejection("MCP_DISCOVERY_REQUIRED", "MCP_DISCOVERY_REQUIRED: refresh the live tool catalogue before execution.")
        val liveTool = executableTools.singleOrNull { it.name == toolName } ?: throw McpLocalToolRejection("UNKNOWN_TOOL", "MCP_TOOL_UNAVAILABLE: the live catalogue no longer advertises this tool.")
        if (expectedTool != null && liveTool != expectedTool) throw McpLocalToolRejection("MCP_SCHEMA_CHANGED", "The tool declaration changed. Prepare a new call using its current schema.")
        val declaration = declarations(config.connectionUid, config.configurationRevision)[toolName]
        if (expectedDeclaration != null && declaration != expectedDeclaration) throw McpLocalToolRejection("MCP_SCHEMA_CHANGED", "The server changed its tool contract. Prepare a new call.")
        val schema = declaration?.get("inputSchema") as? JsonObject ?: kotlinx.serialization.json.Json.encodeToJsonElement(io.modelcontextprotocol.kotlin.sdk.types.ToolSchema.serializer(), liveTool.inputSchema) as JsonObject
        val outputSchema = declaration?.get("outputSchema")?.takeUnless { it == kotlinx.serialization.json.JsonNull }
            ?: liveTool.outputSchema?.let { kotlinx.serialization.json.Json.encodeToJsonElement(io.modelcontextprotocol.kotlin.sdk.types.ToolSchema.serializer(), it) }
        val outputContract = try {
            dev.chungjungsoo.gptmobile.data.agent.CompiledToolContracts.compile(schema)
            outputSchema?.let {
                require(it is JsonObject) { "MCP output schemas must describe an object." }
                dev.chungjungsoo.gptmobile.data.agent.CompiledToolContracts.compile(it)
                it
            }
        } catch (_: IllegalArgumentException) {
            throw McpLocalToolRejection("UNSUPPORTED_TOOL_SCHEMA", "The live input or output contract is outside the supported bounded schema dialect. Refresh the source or update its adapter before execution.")
        } catch (_: IllegalStateException) {
            throw McpLocalToolRejection("UNSUPPORTED_TOOL_SCHEMA", "The live input or output contract is outside the supported bounded schema dialect. Refresh the source or update its adapter before execution.")
        }
        if (dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(arguments, schema).isNotEmpty()) {
            throw McpLocalToolRejection("INVALID_ARGUMENTS", "Arguments do not satisfy the current tool schema.", "arguments")
        }
        val validatedCatalogue = validatedCatalogues[config.connectionUid]
        fun requireCurrentContract() = synchronized(catalogueMutation) {
            if (catalogueRevision(config.connectionUid) != inventoryRevision ||
                transportConfigurationKeys[config.connectionUid] != key ||
                healthSnapshot(config.connectionUid).state != McpConnectionHealthState.CONNECTED ||
                validatedCatalogue == null ||
                validatedCatalogues[config.connectionUid] != validatedCatalogue ||
                peekTools(config)?.singleOrNull { it.name == toolName } != liveTool ||
                declarations(config.connectionUid, config.configurationRevision)[toolName] != declaration
            ) {
                throw McpLocalToolRejection("MCP_SCHEMA_CHANGED", "The tool catalogue changed before dispatch. Prepare a new call using its current schema.")
            }
        }
        // Admission may suspend for approval. Retain its exact declaration across
        // that boundary; a refresh cannot silently substitute a new contract.
        // An elapsed handshake freshness timer does not invalidate an admitted
        // operation. Observed failures still clear its validated catalogue.
        val admittedDispatch: suspend () -> Unit = {
            requireCurrentContract()
            beforeDispatch?.invoke()
            requireCurrentContract()
        }
        val observation = healthOrder.begin(config.connectionUid, key, config.configurationRevision)
        fun recordQuota(message: String) {
            if (isMcpQuotaFailure(message)) {
                providerCooldowns[config.connectionUid] = key to (nowMs() + 5 * 60_000L)
                recordFailure(config.connectionUid, IllegalStateException("Provider quota exhausted. Try later or configure its required credentials."), nowMs() + 5 * 60_000L, observation = observation)
            }
        }
        val statisticsContext = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsContext]
        val attemptId = java.util.UUID.randomUUID().toString()
        var outcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.UNKNOWN
        return try {
            val result = withContext(dev.chungjungsoo.gptmobile.data.network.LocalMetadataReadAttempt(0, observation.operationId)) {
                dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
                modernTransport(config)?.let { it.callTool(config, toolName, arguments, callId, metadata, admittedDispatch) }
                    ?: withSession(config, retryStale = false, recordFailures = false, observation = observation) {
                        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
                        admittedDispatch()
                        it.client.callTool(
                            kotlinx.serialization.json.Json.decodeFromJsonElement(
                                io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest.serializer(),
                                kotlinx.serialization.json.buildJsonObject {
                                    put("method", kotlinx.serialization.json.JsonPrimitive("tools/call"))
                                    put(
                                        "params",
                                        kotlinx.serialization.json.buildJsonObject {
                                            put("name", kotlinx.serialization.json.JsonPrimitive(toolName))
                                            put("arguments", arguments)
                                            metadata?.let { put("_meta", it) }
                                        }
                                    )
                                }
                            )
                        )
                    }
            }
            val outputFailure = if (result.isError != true && outputContract != null) {
                val structured = result.structuredContent
                if (structured == null) "The tool did not return its declared structured output." else schemaError(outputContract, structured)
            } else {
                null
            }
            val executionFailed = result.isError == true || outputFailure != null
            outcome = if (executionFailed) dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE else dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.SUCCESS
            if (executionFailed) {
                healthOrder.publish(observation) {
                    _health.update { current ->
                        current + (config.connectionUid to (current[config.connectionUid] ?: McpConnectionHealth()).copy(executionVerified = false, executionObservedAtMs = nowMs()))
                    }
                }
            }
            // Retain the response as post-dispatch evidence; invalid output never proves
            // that a remote write had no effect or that its request may be replayed.
            if (outputFailure != null) throw McpOutputContractRejected(result, outputFailure)
            if (result.isError == true) {
                val failure = result.toString()
                if (isMcpCredentialFailure(failure)) {
                    providerCooldowns[config.connectionUid] = key to Long.MAX_VALUE
                    recordFailure(config.connectionUid, McpAuthenticationRequiredException(), observation = observation)
                } else {
                    recordQuota(failure)
                }
            }
            if (result.isError != true) recordSuccess(config.connectionUid, observation = observation, executionVerified = true)
            mediaStore?.materialize(result) ?: result
        } catch (cancelled: CancellationException) {
            outcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.CANCELED
            throw cancelled
        } catch (error: Exception) {
            outcome = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolOutcome.FAILURE
            if (error is McpBackoffException || error is McpLocalToolRejection || error is McpContinuationAdmissionRejected || error is McpOutputContractRejected || error is McpCatalogInvalidatedException) throw error
            if (error.isMcpUnauthorized()) {
                val message = "MCP authentication or access failed. Open Manage connection for this provider and update its credentials."
                providerCooldowns[config.connectionUid] = key to Long.MAX_VALUE
                recordFailure(config.connectionUid, IllegalStateException(message, error), observation = observation)
                throw IllegalStateException(message, error)
            }
            dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.recordFailure(config.endpointUrl, error)
            recordFailure(config.connectionUid, error, observation = observation)
            recordQuota(error.message.orEmpty())
            throw error
        } finally {
            if (statisticsContext != null) withContext(NonCancellable) { statisticsContext.repository.attempt(statisticsContext.invocationId, attemptId, outcome) }
        }
    }

    suspend fun refreshTask(config: McpConnectionConfig, record: dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord, cancel: Boolean = false, answerInputs: Boolean = false): dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord {
        config.validatedKey()
        return requireNotNull(modernTransport(config)) { "This task requires modern MCP." }.refreshTask(config, record, cancel, answerInputs)
    }

    suspend fun browse(config: McpConnectionConfig): McpBrowserData {
        modernTransport(config)?.let { return it.browse(config) }
        return withSession(config) { session ->
            val client = session.client
            val resources = mutableListOf<io.modelcontextprotocol.kotlin.sdk.types.Resource>()
            val prompts = mutableListOf<io.modelcontextprotocol.kotlin.sdk.types.Prompt>()
            if (client.serverCapabilities?.resources != null) {
                var cursor: String? = null
                val seen = mutableSetOf<String>()
                do {
                    val page = client.listResources(io.modelcontextprotocol.kotlin.sdk.types.ListResourcesRequest(PaginatedRequestParams(cursor)))
                    resources += page.resources
                    cursor = page.nextCursor
                    check(resources.size <= 500 && (cursor == null || seen.add(cursor)) && seen.size <= 20) { "Resource catalog is too large or repeats pages." }
                } while (cursor != null)
            }
            if (client.serverCapabilities?.prompts != null) {
                var cursor: String? = null
                val seen = mutableSetOf<String>()
                do {
                    val page = client.listPrompts(io.modelcontextprotocol.kotlin.sdk.types.ListPromptsRequest(PaginatedRequestParams(cursor)))
                    prompts += page.prompts
                    cursor = page.nextCursor
                    check(prompts.size <= 500 && (cursor == null || seen.add(cursor)) && seen.size <= 20) { "Prompt catalog is too large or repeats pages." }
                } while (cursor != null)
            }
            McpBrowserData(resources, prompts, client.serverVersion?.name.orEmpty(), System.currentTimeMillis())
        }
    }

    suspend fun readResource(config: McpConnectionConfig, uri: String): String {
        modernTransport(config)?.let { return it.readResource(config, uri) }
        return withSession(config) { session ->
            val result = session.client.readResource(io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequest(io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequestParams(uri)))
            result.contents.filterIsInstance<io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents>().joinToString("\n") { it.text.take(32000) }.take(64000)
        }
    }

    suspend fun getPrompt(config: McpConnectionConfig, name: String, arguments: Map<String, String>): String {
        modernTransport(config)?.let { return it.getPrompt(config, name, arguments) }
        return withSession(config) { session ->
            val result = session.client.getPrompt(io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequest(io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequestParams(name, arguments)))
            result.messages.joinToString("\n\n") { message ->
                "${message.role}: ${(message.content as? io.modelcontextprotocol.kotlin.sdk.types.TextContent)?.text.orEmpty().take(32000)}"
            }.take(64000)
        }
    }

    fun healthSnapshot(connectionUid: String): McpConnectionHealth =
        _health.value[connectionUid] ?: McpConnectionHealth()

    /** Retained health is labeled separately; it cannot establish this call's dispatch or cause. */
    internal fun failureReportFields(connectionUid: String?, error: Throwable, phase: String): kotlinx.serialization.json.JsonObject {
        val snapshot = connectionUid?.let { _health.value[it] }
        val observedAt = snapshot?.let { listOfNotNull(it.lastFailureAtMs, it.lastSuccessAtMs).maxOrNull() }
        val policyBlocked = error.isLocalPrivacyPolicyRejection()
        return dev.chungjungsoo.gptmobile.data.diagnostics.McpReportDiagnostics.fields(
            connectionUid = connectionUid,
            failurePhase = if (policyBlocked) "local_validation" else phase,
            failureCategory = when {
                policyBlocked -> "POLICY_BLOCKED"
                error is McpLocalToolRejection -> error.code
                else -> dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.classify(error).name
            },
            connectionState = snapshot?.state?.name,
            readinessState = snapshot?.toolReadiness?.name,
            connectionHealth = snapshot?.connectionHealth?.name,
            observedAgeMs = observedAt?.let { (nowMs() - it).coerceAtLeast(0) }
        )
    }

    fun resetHealth(connectionUid: String) {
        validatedCatalogues.remove(connectionUid)
        _health.update { current -> current - connectionUid }
    }

    suspend fun probe(config: McpConnectionConfig): Boolean = try {
        config.validateLocalConfiguration()
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.probe(config.endpointUrl, bypassRecovery = true)
        listTools(config, forceRefresh = true, awaitCompletion = true)
        catalogueAvailability(config).executionAvailable
    } catch (deadline: kotlinx.coroutines.TimeoutCancellationException) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        false
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (failure is dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException) {
            recordFailure(config.connectionUid, failure, observation = healthOrder.begin(config.connectionUid, config.validatedKey(), config.configurationRevision), stage = "connection")
        }
        false
    }

    private fun recordSuccess(
        connectionUid: String,
        latencyMs: Long? = null,
        availableToolCount: Int? = null,
        observation: McpHealthObservationOrder.Token,
        discoveredTools: List<Tool>? = null,
        executionVerified: Boolean? = null
    ) = healthOrder.publish(observation) {
        observation.responseObserved = true
        // Catalog/transport success cannot clear an authorization or quota block for this credential.
        val cooldown = providerCooldowns[connectionUid]
        if (cooldown?.first == observation.key && cooldown.second > nowMs()) {
            _health.update { current ->
                val previous = current[connectionUid] ?: McpConnectionHealth()
                current + (connectionUid to previous.copy(latencyMs = latencyMs ?: previous.latencyMs, availableToolCount = availableToolCount ?: previous.availableToolCount))
            }
            return@publish
        }
        discoveredTools?.let { tools ->
            validatedCatalogues[connectionUid] = (observation.key + ":" + dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch) to tools.toList()
        }
        val now = nowMs()
        statistics?.observeHealth(connectionUid, "CONNECTED", "SERVER_RESPONSE", now)
        var previousState = McpConnectionHealthState.RECOVERING
        var catalogChanged = false
        _health.update { current ->
            val previous = current[connectionUid] ?: McpConnectionHealth()
            previousState = previous.state
            catalogChanged = availableToolCount != null && availableToolCount != previous.availableToolCount
            current + Pair(
                connectionUid,
                previous.copy(
                    state = McpConnectionHealthState.CONNECTED,
                    lastSuccessAtMs = now,
                    executionVerified = executionVerified ?: previous.executionVerified,
                    executionObservedAtMs = if (executionVerified != null) now else previous.executionObservedAtMs,
                    latencyMs = latencyMs ?: previous.latencyMs,
                    consecutiveFailures = 0,
                    nextRetryAtMs = null,
                    connectionHealth = dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.HEALTHY,
                    lastError = null,
                    lastErrorCode = null,
                    failureConfigurationRevision = null,
                    lastHttpStatus = null,
                    lastValidationRule = null,
                    lastValidationField = null,
                    lastDeclaredRpcErrorCode = null,
                    lastDispatchEvidence = null,
                    lastRetryDecision = null,
                    failedStage = null,
                    availableToolCount = availableToolCount ?: previous.availableToolCount,
                    toolReadiness = when {
                        discoveredTools != null -> McpToolReadiness.READY
                        validatedCatalogues[connectionUid]?.first == observation.key + ":" + dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch -> McpToolReadiness.READY
                        else -> previous.toolReadiness
                    }
                )
            )
        }
        if (previousState != McpConnectionHealthState.CONNECTED || catalogChanged) {
        }
    }

    private fun recordFailure(connectionUid: String, error: Throwable, retryAtMs: Long? = null, observation: McpHealthObservationOrder.Token, stage: String = "execution") {
        if (error.isLocalPrivacyPolicyRejection() || dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.classify(error) == dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.DNS_RECOVERY) return
        healthOrder.publish(observation) {
            validatedCatalogues.remove(connectionUid)
            modern?.close(connectionUid)
            // A shared DNS lease wait is recovery coordination, not another failed
            // connection attempt. Do not amplify it into an endpoint circuit breaker.
            val now = nowMs()
            val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
            val protocolFailure = causes.filterIsInstance<McpProtocolConfigurationException>().firstOrNull()
            val localFailure = causes.filterIsInstance<McpLocalValidationException>().firstOrNull()
            val httpStatus = protocolFailure?.httpStatus ?: causes.firstNotNullOfOrNull {
                when (it) {
                    is ModernMcpError -> it.status
                    is StreamableHttpError -> it.code
                    is McpEndpointConfigurationException -> it.httpStatus
                    else -> null
                }
            }
            if (httpStatus != null) observation.responseObserved = true
            val safeDetail = (localFailure ?: protocolFailure)?.message
                ?: if (causes.any { it is StreamableHttpError }) "MCP transport request failed; HTTP status=${httpStatus ?: "unavailable"}. Check the connection settings and server status." else error.message.orEmpty()
            var updated = McpConnectionHealth()
            _health.update { current ->
                val previous = current[connectionUid] ?: McpConnectionHealth()
                val failures = previous.consecutiveFailures + 1
                val delay = retryDelayMs(failures) + retryJitterMs().coerceIn(0, 1000)
                val authenticationRequired = error.isMcpUnauthorized()
                val failureClass = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.classify(error)
                val tlsFailed = failureClass == dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.TLS_FAILED
                val requiresReconnect = error is McpEndpointConfigurationException || protocolFailure != null || localFailure != null || authenticationRequired || tlsFailed
                val errorCode = when {
                    localFailure != null -> localFailure.diagnosticCode
                    protocolFailure != null -> protocolFailure.diagnosticCode
                    error is McpEndpointConfigurationException -> "MCP_ENDPOINT_CONFIGURATION"
                    error is McpCatalogueTimeoutException -> "MCP_CATALOG_TIMEOUT"
                    authenticationRequired -> "MCP_AUTHENTICATION_REQUIRED"
                    tlsFailed -> "TLS_FAILURE"
                    failureClass != dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.UNKNOWN -> failureClass.name
                    causes.any { it is java.io.IOException } -> "MCP_NETWORK_IO_FAILED"
                    else -> "MCP_FAILURE_UNCLASSIFIED"
                }
                val failedStage = localFailure?.phase ?: protocolFailure?.let {
                    when (it.diagnosticCode) {
                        "MCP_INITIALIZATION_SCHEMA_INVALID" -> "initialization"
                        "MCP_DISCOVERY_SCHEMA_INVALID", "MCP_PROTOCOL_VERSION_UNSUPPORTED", "MCP_DISCOVERY_CONFIGURATION" -> "protocol_negotiation"
                        "MCP_CATALOG_CONFIGURATION", "MCP_CATALOG_SCHEMA_INVALID", "MCP_CATALOG_LIMIT_EXCEEDED" -> "catalogue"
                        else -> null
                    }
                } ?: when (failureClass) {
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.DNS_FAILED -> "dns"
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.TLS_FAILED -> "tls"
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECT_TIMEOUT,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECTION_REFUSED,
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.ROUTE_UNAVAILABLE -> "connection"
                    dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.MCP_HANDSHAKE_FAILED -> "initialization"
                    else -> stage
                }
                updated = previous.copy(
                    executionVerified = if (stage == "execution") false else previous.executionVerified,
                    executionObservedAtMs = if (stage == "execution") nowMs() else previous.executionObservedAtMs,
                    state = when {
                        authenticationRequired -> McpConnectionHealthState.AUTHENTICATION_REQUIRED
                        error is McpCatalogueTimeoutException -> McpConnectionHealthState.DEGRADED
                        requiresReconnect || failures >= CIRCUIT_BREAKER_FAILURES -> McpConnectionHealthState.UNREACHABLE
                        else -> McpConnectionHealthState.DEGRADED
                    },
                    lastFailureAtMs = now,
                    consecutiveFailures = failures,
                    nextRetryAtMs = if (requiresReconnect) Long.MAX_VALUE else retryAtMs ?: (now + delay),
                    lastErrorCode = errorCode,
                    lastError = "[$failedStage] " + dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticMessageForStorage(safeDetail).take(1024),
                    failureConfigurationRevision = observation.configurationRevision?.takeIf { it.matches(Regex("[a-f0-9]{64}")) },
                    lastHttpStatus = httpStatus?.takeIf { it in 100..599 },
                    lastValidationRule = localFailure?.validationRule ?: protocolFailure?.validationRule,
                    lastValidationField = localFailure?.validationField ?: protocolFailure?.validationField,
                    lastDeclaredRpcErrorCode = protocolFailure?.declaredRpcErrorCode,
                    lastDispatchEvidence = when {
                        localFailure != null -> localFailure.dispatchEvidence
                        httpStatus != null -> "CONFIRMED"
                        else -> "UNKNOWN"
                    },
                    lastRetryDecision = localFailure?.retryDecision ?: if (requiresReconnect) "AFTER_CONFIGURATION_CHANGE" else "AFTER_BACKOFF",
                    failedStage = failedStage,
                    connectionHealth = failureClass,
                    toolReadiness = if (previous.availableToolCount == null) McpToolReadiness.NOT_DISCOVERED else McpToolReadiness.STALE
                )
                current + (connectionUid to updated)
            }
            statistics?.observeHealth(connectionUid, updated.state.name, "PASSIVE_FAILURE", now)
            AppLogRecorder.recordEvent(
                "MCP",
                "MCP_FAILURE",
                mapOf(
                    "connection" to connectionUid,
                    "operation_id" to observation.operationId,
                    "incident_id" to observation.operationId,
                    "mcpPhase" to if (stage == "discovery") {
                        "discovery"
                    } else if (stage == "execution") {
                        "execution"
                    } else {
                        "connection"
                    },
                    "failedStage" to updated.failedStage,
                    "errorCode" to updated.lastErrorCode,
                    "upstream_status" to updated.lastHttpStatus,
                    "declaredRpcErrorCode" to updated.lastDeclaredRpcErrorCode,
                    "validationRule" to updated.lastValidationRule,
                    "validationField" to updated.lastValidationField,
                    "configurationRevision" to updated.failureConfigurationRevision,
                    "retryable" to updated.failureRetryable,
                    "recoveryAction" to if (updated.state == McpConnectionHealthState.AUTHENTICATION_REQUIRED) {
                        "authorize"
                    } else if (updated.failureRetryable == true) {
                        "retry_discovery"
                    } else {
                        "repair_configuration"
                    }
                ),
                "W"
            )
        }
    }

    private fun markRecovering(connectionUid: String) {
        _health.update { current ->
            val previous = current[connectionUid] ?: McpConnectionHealth()
            current + (connectionUid to previous.copy(state = McpConnectionHealthState.RECOVERING))
        }
    }

    private fun retryDelayMs(failures: Int): Long = when (failures) {
        1 -> 5_000L
        2 -> 15_000L
        3 -> 30_000L
        4 -> 60_000L
        5 -> 120_000L
        6 -> 240_000L
        else -> 300_000L
    }

    suspend fun close(connectionUid: String) {
        healthOrder.invalidate(connectionUid)
        protocolFailures.remove(connectionUid)
        configurationFailures.remove(connectionUid)
        providerCooldowns.remove(connectionUid)
        transportConfigurationKeys.remove(connectionUid)
        resetHealth(connectionUid)
        statistics?.observeHealth(connectionUid, "NOT_CHECKED", "CONFIG_CHANGED", nowMs())
        modern?.close(connectionUid)
        legacyContracts.remove(connectionUid)
        val session = takeSession(connectionUid) ?: return
        runCatching { session.client.close() }
    }

    suspend fun closeAll() {
        protocolFailures.clear()
        configurationFailures.clear()
        providerCooldowns.clear()
        transportConfigurationKeys.clear()
        clearReadinessCache()
        healthOrder.invalidateAll().forEach { uid ->
            resetHealth(uid)
            statistics?.observeHealth(uid, "NOT_CHECKED", "CONFIG_CHANGED", nowMs())
        }
        modern?.closeAll()
        legacyContracts.clear()
        mutex.lock()
        val active = try {
            sessions.values.toList().also { sessions.clear() }
        } finally {
            mutex.unlock()
        }
        active.forEach { session -> runCatching { session.client.close() } }
    }

    private suspend fun <T> withSession(
        config: McpConnectionConfig,
        bypassBackoff: Boolean = false,
        retryStale: Boolean = true,
        recordFailures: Boolean = true,
        recordResponses: Boolean = true,
        observation: McpHealthObservationOrder.Token = healthOrder.begin(config.connectionUid, config.validatedKey(), config.configurationRevision),
        block: suspend (Session) -> T
    ): T {
        var staleSessionRetries = 0
        while (true) {
            val session = session(config, bypassBackoff || staleSessionRetries > 0, recordFailures, observation)
            val startedAtMs = nowMs()
            try {
                return block(session).also {
                    if (recordResponses) recordSuccess(config.connectionUid, latencyMs = nowMs() - startedAtMs, observation = observation)
                }
            } catch (error: CancellationException) {
                withContext(NonCancellable) { invalidate(config.connectionUid, session) }
                throw error
            } catch (error: Exception) {
                error.mcpCancellationCause()?.let { cancelled ->
                    withContext(NonCancellable) { invalidate(config.connectionUid, session) }
                    throw cancelled
                }
                if (error.isLocalPrivacyPolicyRejection()) throw error
                error.metadataBudgetFailure()?.let { throw it }
                if (generateSequence<Throwable>(error) { it.cause }.take(16).any { it is StreamableHttpError }) {
                    kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation]?.responded()
                }
                val staleSession = error.isMcpStaleSession()
                val interruptedRead = error.isMcpInterruptedRead()
                invalidate(config.connectionUid, session)
                if (retryStale && (staleSession || interruptedRead) && staleSessionRetries++ < MAX_STALE_SESSION_RETRIES) {
                    recordMcpInterruptedRead(error)
                    healthOrder.publish(observation) { markRecovering(config.connectionUid) }
                    AppLogRecorder.record(
                        "MCP",
                        "Read session interrupted · connection=${config.connectionUid} · stale=$staleSession · retry=$staleSessionRetries/$MAX_STALE_SESSION_RETRIES · reconnecting without provider backoff",
                        "W"
                    )
                    kotlinx.coroutines.delay((250L shl (staleSessionRetries - 1).coerceIn(0, 3)) + retryJitterMs().coerceIn(0, 250))
                    continue
                }
                if (recordFailures && !error.isMcpUnauthorized()) recordFailure(config.connectionUid, error, observation = observation)
                throw error
            }
        }
    }

    private suspend fun session(config: McpConnectionConfig, bypassBackoff: Boolean, recordFailures: Boolean, observation: McpHealthObservationOrder.Token): Session {
        val key = config.validatedKey()
        while (true) {
            val created = CompletableDeferred<Session>()
            var stale: Session? = null
            var awaiting: CompletableDeferred<Session>? = null
            mutex.lock()
            try {
                sessions[config.connectionUid]?.takeIf { it.key == key }?.let { return it }
                inFlight[config.connectionUid]?.let { existing ->
                    awaiting = existing.deferred
                } ?: run {
                    val health = _health.value[config.connectionUid]
                    val retryAt = health?.nextRetryAtMs
                    if (!bypassBackoff && retryAt != null && retryAt > nowMs()) {
                        AppLogRecorder.record(
                            "MCP",
                            "Circuit open · connection=${config.connectionUid} · state=${health.state} · failures=${health.consecutiveFailures} · retryAtMs=$retryAt",
                            "W"
                        )
                        throw McpBackoffException(config.connectionUid, retryAt)
                    }
                    if ((health?.consecutiveFailures ?: 0) > 0) healthOrder.publish(observation) { markRecovering(config.connectionUid) }
                    stale = sessions.remove(config.connectionUid)
                    inFlight[config.connectionUid] = InFlight(key, created)
                }
            } finally {
                mutex.unlock()
            }
            awaiting?.await()
            if (awaiting != null) continue
            withContext(NonCancellable) { stale?.let { runCatching { it.client.close() } } }

            val connectStartedAtMs = nowMs()
            val endpointHost = runCatching { URI(config.endpointUrl).host }.getOrNull().orEmpty()
            // Remote services may negotiate TLS and initialize slowly. Keep explicit short
            // test/user overrides and local gateway timeouts unchanged.
            val effectiveSessionTimeoutMs = if (sessionConnectTimeoutMs >= 15_000L && config.endpointUrl.startsWith("https://", ignoreCase = true)) {
                maxOf(sessionConnectTimeoutMs, 30_000L)
            } else {
                sessionConnectTimeoutMs
            }
            AppLogRecorder.record("MCP", "Connect started · operation_id=${observation.operationId} · connection=${config.connectionUid} · host=$endpointHost · transportTimeoutMs=$transportConnectTimeoutMs · initializationTimeoutMs=$effectiveSessionTimeoutMs")
            val result = runCatching {
                val responseEvidence = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation]
                val connectivity = dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared
                val lease = connectivity.acquire(endpointHost) ?: error("DNS_RECOVERY: MCP connection is waiting for the single connectivity probe; retryAfterMs=${connectivity.recoveryDelayMillis(endpointHost)}.")
                try {
                    val declarations = LegacyMcpDeclarations(kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryRequestScope])
                    val transport = StreamableHttpClientTransport(legacyHttp, config.endpointUrl) {
                        declarations.mark(this)
                        responseEvidence?.let { attributes.put(dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation.requestAttribute, it) }
                        timeout {
                            connectTimeoutMillis = transportConnectTimeoutMs
                            requestTimeoutMillis = effectiveSessionTimeoutMs + 2_000
                            socketTimeoutMillis = effectiveSessionTimeoutMs + 2_000
                        }
                        config.authorizationHeader?.let { header(HttpHeaders.Authorization, it) }
                        config.googleApiKey?.let { header("X-Goog-Api-Key", it) }
                    }
                    val client = Client(
                        Implementation(name = CLIENT_NAME, version = CLIENT_VERSION),
                        io.modelcontextprotocol.kotlin.sdk.client.ClientOptions(
                            capabilities = io.modelcontextprotocol.kotlin.sdk.types.ClientCapabilities(
                                elicitation = if (interactions == null) null else io.modelcontextprotocol.kotlin.sdk.types.ClientCapabilities.Elicitation(form = JsonObject(emptyMap()))
                            )
                        )
                    )
                    interactions?.let { handler -> client.setElicitationHandler { handler.request(dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(config.endpointUrl), it) } }
                    client.setNotificationHandler<io.modelcontextprotocol.kotlin.sdk.types.ToolListChangedNotification>(io.modelcontextprotocol.kotlin.sdk.types.Method.Defined.NotificationsToolsListChanged) {
                        catalogueScope.async { toolsChanged(config) }
                    }
                    try {
                        val connected = try {
                            withTimeoutOrNull(effectiveSessionTimeoutMs) {
                                withContext(dev.chungjungsoo.gptmobile.data.network.LocalMetadataReadAttempt(0, observation.operationId)) { client.connect(transport) }
                                true
                            }
                        } finally {
                            declarations.initializationComplete()
                        }
                        if (connected == true) {
                            responseEvidence?.responded()
                            connectivity.success(endpointHost)
                        }
                        if (connected != true) throw McpInitializationTimeoutException()
                        AppLogRecorder.record("MCP", "Connect completed · operation_id=${observation.operationId} · connection=${config.connectionUid} · host=$endpointHost · elapsedMs=${nowMs() - connectStartedAtMs}")
                        Session(key, client, declarations)
                    } catch (cancelled: CancellationException) {
                        withContext(NonCancellable) { runCatching { withTimeoutOrNull(2_000) { client.close() } } }
                        // Parent cancellation is not a server outage and must not trip the MCP circuit.
                        throw cancelled
                    } catch (error: Exception) {
                        val causes = generateSequence(error as Throwable) { it.cause?.takeUnless { cause -> cause === it } }.take(16).toList()
                        if (causes.any { it is StreamableHttpError }) connectivity.success(endpointHost)
                        val httpStatus = causes.take(8).filterIsInstance<StreamableHttpError>().firstOrNull()?.code
                        withContext(NonCancellable) { runCatching { withTimeoutOrNull(2_000) { client.close() } } }
                        error.metadataBudgetFailure()?.let { throw it }
                        val reportedFailure = when {
                            causes.any { it is StreamableHttpError && it.code == 400 } && !isMcpQuotaFailure(error.message.orEmpty()) ->
                                mcpInitializationRejection(causes.filterIsInstance<StreamableHttpError>().first { it.code == 400 })
                            causes.any { it is StreamableHttpError && it.code == 404 } -> {
                                if (configurationFailures.size >= 64) configurationFailures.keys.firstOrNull()?.let(configurationFailures::remove)
                                configurationFailures[config.connectionUid] = config.quarantineIdentity()
                                McpEndpointConfigurationException(404)
                            }
                            else -> error
                        }
                        AppLogRecorder.record(
                            "MCP",
                            "Connect failed · operation_id=${observation.operationId} · connection=${config.connectionUid} · elapsedMs=${nowMs() - connectStartedAtMs} · transportTimeoutMs=$transportConnectTimeoutMs · initializationTimeoutMs=$effectiveSessionTimeoutMs · errorType=${error.javaClass.simpleName} · httpStatus=${httpStatus ?: "unavailable"}",
                            "E",
                            reportCode = mcpConnectFailureReportCode(reportedFailure),
                            reportError = error,
                            reportFields = failureReportFields(config.connectionUid, reportedFailure, "initialization")
                        )
                        throw reportedFailure
                    }
                } finally {
                    connectivity.release(lease)
                }
            }
            withContext(NonCancellable) {
                mutex.lock()
                try {
                    if (inFlight[config.connectionUid]?.deferred === created) {
                        inFlight.remove(config.connectionUid)
                        result.getOrNull()?.let { sessions[config.connectionUid] = it }
                    }
                } finally {
                    mutex.unlock()
                }
                result.fold(created::complete, created::completeExceptionally)
            }
            result.fold(
                onSuccess = { recordSuccess(config.connectionUid, latencyMs = nowMs() - connectStartedAtMs, observation = observation) },
                onFailure = { error -> if (recordFailures && error !is CancellationException && !error.isMcpUnauthorized() && error.metadataBudgetFailure() == null) recordFailure(config.connectionUid, error, observation = observation, stage = "initialization") }
            )
            return result.getOrThrow()
        }
    }

    private suspend fun invalidate(connectionUid: String, expected: Session) {
        mutex.lock()
        val removed = try {
            if (sessions[connectionUid] === expected) sessions.remove(connectionUid) else null
        } finally {
            mutex.unlock()
        }
        withContext(NonCancellable) { removed?.let { runCatching { it.client.close() } } }
    }

    private suspend fun takeSession(connectionUid: String): Session? {
        mutex.lock()
        return try {
            sessions.remove(connectionUid)
        } finally {
            mutex.unlock()
        }
    }

    private fun McpConnectionConfig.catalogueIdentity(): String =
        ("catalog-v1|$connectionUid|$endpointUrl|$allowCleartext|${authorizationHeader.orEmpty().sha256()}|${googleApiKey.orEmpty().sha256()}").sha256()

    /**
     * Permanent discovery failures belong to one durable saved-configuration
     * revision. Network changes do not repair HTTP 400/404 or invalid schemas, but
     * editing/replacing the saved connection must immediately permit a fresh probe.
     */
    private fun McpConnectionConfig.quarantineIdentity(): String =
        ("quarantine-v1|${catalogueIdentity()}|${configurationRevision?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: "unobserved"}").sha256()

    private fun McpConnectionConfig.validatedKey(): String {
        validateLocalConfiguration()
        return "$endpointUrl|${connectionUid.sha256()}|${configurationRevision.orEmpty()}|${authorizationHeader.orEmpty().sha256()}|${googleApiKey.orEmpty().sha256()}|${dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch}"
    }

    private class Session(val key: String, val client: Client, val declarations: LegacyMcpDeclarations) {
        val toolCatalogMutex = Mutex()
        var toolCatalog: ToolCatalog? = null
    }
    private data class ToolCatalog(val tools: List<Tool>, val loadedAtMs: Long)
    private data class InFlight(val key: String, val deferred: CompletableDeferred<Session>)

    private companion object {
        const val CLIENT_NAME = "gpt-mobile"
        const val CLIENT_VERSION = "0.9.30.0"

        // Bounded (not Int.MAX_VALUE): remote MCP server responses are untrusted input. Without a
        // finite cap, a misbehaving or malicious server (e.g. a compromised or misconfigured
        // Streamable HTTP endpoint such as a GitHub MCP preset) could force unbounded pagination
        // or an unbounded in-memory tool list. These values comfortably exceed any realistic
        // MCP server's tool catalog while restoring the intended safety guarantee.
        const val MAX_TOOL_PAGES = 200
        const val MAX_DISCOVERED_TOOLS = 1000
        const val TOOL_CATALOG_TTL_MS = 5 * 60 * 1000L
        const val CIRCUIT_BREAKER_FAILURES = 3
        const val MAX_STALE_SESSION_RETRIES = 1
    }
}

internal class McpAuthenticationRequiredException : IllegalStateException("MCP authentication is required. Open Manage connection and reconnect or update the credential.")

internal fun mcpConnectFailureReportCode(error: Throwable): String =
    generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).firstNotNullOfOrNull { cause ->
        when (cause) {
            is McpProtocolConfigurationException -> cause.diagnosticCode
            is McpEndpointConfigurationException -> "MCP_ENDPOINT_CONFIGURATION"
            is McpInitializationTimeoutException -> "MCP_INITIALIZATION_TIMEOUT"
            else -> null
        }
    } ?: if (error.isMcpUnauthorized()) {
        "MCP_AUTHENTICATION_REQUIRED"
    } else {
        dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.classify(error)
    }

internal fun Throwable.isMcpUnauthorized(): Boolean = generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }.take(8)
    .any { error -> error is McpAuthenticationRequiredException || error is McpDiscoveryOAuthRefreshException || (error is StreamableHttpError && error.code in setOf(401, 403)) || (error is ModernMcpError && error.status in setOf(401, 403)) }

internal fun Throwable.isMcpRefusalCooldown(): Boolean = generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }.take(8)
    .filterIsInstance<dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException>()
    .any { it.cooldown != null && it.health == dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECTION_REFUSED }

/** Only replay discovery/resource reads after a dropped connection, never tools/call. */
internal fun Throwable.isMcpInterruptedRead(): Boolean = generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }.take(8)
    .any { error ->
        // The SDK uses this exact lifecycle exception. Subclasses also include
        // cancellation and provider errors, which must not become retryable.
        val sdkDisconnected = error.javaClass == IllegalStateException::class.java && error.message == "Not connected"
        error is java.io.EOFException ||
            sdkDisconnected ||
            listOf("unexpected end of stream", "broken pipe", "connection reset", "software caused connection abort", "socket closed").any { error.message.orEmpty().contains(it, ignoreCase = true) }
    }

private fun Throwable.isMcpStaleSession(): Boolean = generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }.take(16)
    .any { error ->
        val message = error.message.orEmpty().lowercase()
        (error is StreamableHttpError && error.code == 404) ||
            message.contains("session not found") ||
            message.contains("-32001") &&
            message.contains("session")
    }

private fun String.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(toByteArray(Charsets.UTF_8))
    .joinToString("") { byte -> "%02x".format(byte) }

data class McpBrowserData(
    val resources: List<io.modelcontextprotocol.kotlin.sdk.types.Resource> = emptyList(),
    val prompts: List<io.modelcontextprotocol.kotlin.sdk.types.Prompt> = emptyList(),
    val serverName: String = "",
    val verifiedAt: Long = 0,
    val protocolVersion: String = "Legacy session",
    val capabilities: List<String> = emptyList()
)
