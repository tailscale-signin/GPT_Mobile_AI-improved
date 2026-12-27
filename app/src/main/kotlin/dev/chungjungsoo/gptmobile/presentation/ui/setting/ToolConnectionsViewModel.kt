package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.McpClientManager
import dev.chungjungsoo.gptmobile.data.agent.tool.McpOAuthCoordinator
import dev.chungjungsoo.gptmobile.data.agent.tool.mcpConfigurationRevision
import dev.chungjungsoo.gptmobile.data.agent.tool.mcpFailurePresentation
import dev.chungjungsoo.gptmobile.data.agent.tool.mcpOAuthConnectionUid
import dev.chungjungsoo.gptmobile.data.agent.tool.mcpOAuthRedirectUri
import dev.chungjungsoo.gptmobile.data.database.dao.ToolConnectionDao
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticMessageForStorage
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync
import dev.chungjungsoo.gptmobile.data.network.gateway.hasPairedAdapter
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

enum class ToolConnectionHealthStatus {
    CHECKING,
    ONLINE,
    LIMITED,
    OFFLINE
}

data class ToolConnectionHealth(
    val status: ToolConnectionHealthStatus,
    val toolCount: Int? = null,
    val message: String,
    val checkedAt: Long? = null,
    val errorCode: String? = null,
    val retryable: Boolean? = null,
    val failurePhase: String? = null,
    val validationRule: String? = null,
    val validationField: String? = null,
    val httpStatus: Int? = null,
    val dispatchEvidence: String? = null,
    val observedAtEpochMs: Long? = null,
    val configurationRevision: String? = null
)

@HiltViewModel
class ToolConnectionsViewModel @Inject constructor(
    private val toolConnectionDao: ToolConnectionDao,
    private val secretVault: SecretVault,
    private val oauthCoordinator: McpOAuthCoordinator,
    private val mcpClientManager: McpClientManager,
    private val settingRepository: SettingRepository,
    private val agentToolResolver: AgentToolResolver? = null,
    private val toolTrust: dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore? = null,
    private val freeToolConsent: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore? = null,
    private val gitHubPublicAuth: dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator? = null,
    private val paired: PairedMarketplaceSync? = null
) : ViewModel() {
    private val permissionAuditMutable = MutableStateFlow<List<Triple<String, String, Boolean>>>(emptyList())
    val permissionAudit = permissionAuditMutable.asStateFlow()
    fun refreshPermissionAudit() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                permissionAuditMutable.value = dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.mutate {
                    toolTrust?.grants().orEmpty().map { Triple(it.first, it.second, false) } + freeToolConsent?.grants().orEmpty().map { Triple(it.first, it.second, true) }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }
    fun revokeAuditedGrant(key: String, freeModel: Boolean) {
        val revocation = dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareGrantRevocation(toolTrust, freeToolConsent, key, freeModel)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                revocation.commit()
                refreshPermissionAudit()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }

    fun revokeToolGrants(connectionUid: String): Job {
        val revocation = dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareConnectionRevocation(toolTrust, freeToolConsent, connectionUid)
        return viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                commitGrantRevocation(revocation)
                refreshPermissionAudit()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }

    private suspend fun commitGrantRevocation(revocation: dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.Revocation) {
        val trace = dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.begin("tool_grant_revoke", dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner(screen = "ToolConnections"))
        try {
            revocation.commit()
        } finally {
            dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.end(trace)
        }
    }

    fun revokePluginGrants(pluginId: String): Job {
        val revocations = if (pluginId.startsWith("connection:")) {
            listOf(dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareConnectionRevocation(toolTrust, freeToolConsent, pluginId.removePrefix("connection:")))
        } else {
            val toolName = when (pluginId) {
                "calculator" -> "calculate_expression"
                "read_files" -> "read_file_slice"
                "model_delegation" -> "delegate_to_model"
                else -> pluginId
            }
            listOf(dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.preparePersonalToolRevocation(freeToolConsent, "", "null:$toolName")) +
                _uiState.value.connections.filter { pluginId == "github" && dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.applies(it) || pluginId == "amazon_search" && it.type == ToolConnectionType.AMAZON_SERPAPI }
                    .map { dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareConnectionRevocation(toolTrust, freeToolConsent, it.connectionUid) }
        }
        return viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.combine(revocations).commit()
                refreshPermissionAudit()
                _uiState.update { it.copy(errorMessage = null) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }

    val features = settingRepository.observeFeatureSettings().stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings())
    val retrievalProfiles: StateFlow<List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2>> by lazy {
        settingRepository.observePlatformV2s().stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())
    }
    private val pluginMutex = dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex
    fun configurePlugin(id: String, config: dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings) {
        viewModelScope.launch {
            pluginMutex.lock()
            try {
                dev.chungjungsoo.gptmobile.data.workspace.PluginConfiguration.validate(config)
                settingRepository.mutateFeatureSettings { current -> current.copy(pluginExecution = current.pluginExecution + (id to config.normalized())) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showError(error)
            } finally {
                pluginMutex.unlock()
            }
        }
    }
    fun updateFeature(feature: dev.chungjungsoo.gptmobile.data.model.AppFeature, enabled: Boolean) {
        viewModelScope.launch {
            pluginMutex.lock()
            try {
                settingRepository.mutateFeatureSettings { current -> current.withFeature(feature, enabled) }
                if (feature == AppFeature.REMOTE_MCP) paired?.requestSync()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showError(error)
            } finally {
                pluginMutex.unlock()
            }
        }
    }

    private val toolConnectionRepository = ToolConnectionRepository(toolConnectionDao, secretVault)

    private val _uiState = MutableStateFlow(ToolConnectionsUiState())
    val uiState: StateFlow<ToolConnectionsUiState> = _uiState.asStateFlow()
    private val _oauthLaunches = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val oauthLaunches: SharedFlow<String> = _oauthLaunches.asSharedFlow()
    private var oauthStartJob: Job? = null
    private var gitHubSetupJob: Job? = null
    private data class SavedMcpConnection(val connection: ToolConnection, val revision: String?)
    private data class McpProbe(val saved: SavedMcpConnection, val generation: Long)
    private val healthLock = Any()
    private var refreshGeneration = 0L
    private var probeGeneration = 0L
    private var savedMcpConnections = emptyMap<String, SavedMcpConnection>()
    private val mcpProbes = mutableMapOf<String, McpProbe>()

    init {
        refresh()
    }

    fun refresh(probeHealth: Boolean = false) {
        val generation = synchronized(healthLock) { ++refreshGeneration }
        _uiState.update { it.copy(errorMessage = null) }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val connections = toolConnectionRepository.listConnections()
                val snapshots = connections.filter { it.type == ToolConnectionType.MCP }.associate { connection ->
                    connection.connectionUid to SavedMcpConnection(connection, mcpConfigurationRevision(connection, secretVault))
                }
                val features = settingRepository.getFeatureSettings()
                val accounts = mutableMapOf<String, dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.Account>()
                connections.filter { it.type == ToolConnectionType.GITHUB }.forEach { connection ->
                    try {
                        gitHubPublicAuth?.connectedAccount(connection.connectionUid)?.let { accounts[connection.connectionUid] = it }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { /* One unreadable receipt cannot hide healthy connections. */ }
                }
                Triple(connections to snapshots, features, Triple(accounts, gitHubPublicAuth?.pendingConnectionUid(), gitHubPublicAuth?.canResumeAuthorization() == true))
            }.onSuccess { (saved, features, github) ->
                val (connections, snapshots) = saved
                synchronized(healthLock) {
                    if (generation != refreshGeneration) return@onSuccess
                    savedMcpConnections = snapshots
                    mcpProbes.entries.removeAll { (uid, probe) ->
                        probe.saved != snapshots[uid] || probe.saved.revision == null
                    }
                    _uiState.update { state ->
                        state.copy(
                            connections = connections,
                            accountsLoaded = true,
                            gitHubAccounts = github.first,
                            gitHubPublicSignInUid = github.second,
                            gitHubAuthorizationResumable = github.third,
                            pluginStates = features.toolPluginStates,
                            remoteMcpEnabled = features.remoteMcpConnections,
                            connectionHealth = state.connectionHealth.filterKeys { uid ->
                                val connection = connections.singleOrNull { it.connectionUid == uid }
                                connection != null &&
                                    if (connection.type == ToolConnectionType.MCP) {
                                        mcpProbes[uid]?.saved == snapshots[uid]
                                    } else {
                                        state.connections.singleOrNull { it.connectionUid == uid } == connection
                                    }
                            }
                        )
                    }
                }
                if (probeHealth && features.remoteMcpConnections) {
                    probeConnections(connections)
                }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                synchronized(healthLock) { if (generation == refreshGeneration) showError(error) }
            }
        }
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean) = setPluginsEnabled(setOf(pluginId), enabled)

    fun setPluginsEnabled(pluginIds: Set<String>, enabled: Boolean) = changePluginChoices(
        sync = pluginIds.any { it.startsWith("connection:") || it.startsWith("service:") || it.startsWith("native:") || hasPairedAdapter(it) }
    ) { latest ->
        pluginIds.fold(latest) { settings, id -> settings.withToolPluginEnabled(id, enabled) }
    }

    fun setAmazonEnabled(enabled: Boolean) = changePluginChoices { it.withAmazonEnabled(enabled) }

    fun setAmazonMethod(automatic: Boolean) = changePluginChoices { it.withAmazonMethod(automatic) }

    fun changePluginOption(id: String, edit: (PluginExecutionSettings) -> PluginExecutionSettings) = changePluginChoices { latest ->
        val updated = edit(latest.pluginExecution[id] ?: PluginExecutionSettings()).normalized()
        dev.chungjungsoo.gptmobile.data.workspace.PluginConfiguration.validate(updated)
        latest.copy(pluginExecution = latest.pluginExecution + (id to updated))
    }

    private fun changePluginChoices(sync: Boolean = false, transform: (AppFeatureSettings) -> AppFeatureSettings) {
        viewModelScope.launch {
            pluginMutex.lock()
            try {
                val updated = settingRepository.mutateFeatureSettings(transform)
                _uiState.update { it.copy(pluginStates = updated.toolPluginStates) }
                if (sync) paired?.requestSync()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showError(error)
            } finally {
                pluginMutex.unlock()
            }
        }
    }

    fun setRemoteMcpEnabled(enabled: Boolean) {
        viewModelScope.launch {
            pluginMutex.lock()
            try {
                settingRepository.mutateFeatureSettings { latest -> latest.withFeature(AppFeature.REMOTE_MCP, enabled) }
                _uiState.update { it.copy(remoteMcpEnabled = enabled) }
                paired?.requestSync()
                if (enabled) {
                    probeConnections()
                } else {
                    synchronized(healthLock) {
                        mcpProbes.clear()
                        _uiState.update { it.copy(connectionHealth = emptyMap()) }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showError(error)
            } finally {
                pluginMutex.unlock()
            }
        }
    }

    fun savePolicy(connection: ToolConnection, policy: String, reads: String) {
        viewModelScope.launch {
            try {
                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
                    invalidateConnectionHealth(connection.connectionUid)
                    toolConnectionRepository.upsertConnection(connection.copy(toolPolicy = policy, approvedReadTools = reads.take(16000)))
                }
                refresh()
            } catch (e: Exception) {
                showError(e)
            }
        }
    }

    fun saveConnection(
        existing: ToolConnection?,
        provider: ToolConnectionProvider,
        name: String,
        alias: String,
        endpointUrl: String,
        authType: String,
        credential: String,
        oauthClientId: String,
        allowCleartext: Boolean,
        clearCredential: Boolean,
        onSuccess: () -> Unit = {},
        marketplaceProviderId: String? = null,
        probeAfterSave: Boolean = true
    ) {
        val normalizedAlias = normalizeAlias(alias)
        if (!isValidAlias(normalizedAlias)) {
            _uiState.update { it.copy(errorMessage = "Alias must match [a-z][a-z0-9_]{0,31}.") }
            return
        }
        if (name.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Name is required.") }
            return
        }
        val actualEndpoint = if (provider.type == ToolConnectionType.MCP) endpointUrl.trim() else provider.endpointUrl
        val actualAuthType = if (provider.type in setOf(ToolConnectionType.MCP, ToolConnectionType.GITHUB)) authType else provider.authType
        if (provider.type == ToolConnectionType.GITHUB && actualAuthType !in setOf(ToolConnectionAuthType.OAUTH, ToolConnectionAuthType.BEARER)) {
            _uiState.update { it.copy(errorMessage = "Choose GitHub sign-in or a personal access token.") }
            return
        }
        if (provider.type == ToolConnectionType.MCP && !isValidMcpEndpoint(actualEndpoint, allowCleartext)) {
            _uiState.update { it.copy(errorMessage = "MCP endpoint must be HTTP(S); cleartext HTTP requires explicit approval.") }
            return
        }
        val clientId = oauthClientId.trim().takeIf { actualAuthType == ToolConnectionAuthType.OAUTH && it.isNotEmpty() }
        val metadataChanged = existing?.let {
            it.type != provider.type ||
                it.endpointUrl != actualEndpoint ||
                it.authType != actualAuthType ||
                it.oauthClientId != clientId
        } == true
        val shouldClear = clearCredential || actualAuthType == ToolConnectionAuthType.NONE || metadataChanged
        val replacesCredential = actualAuthType in setOf(ToolConnectionAuthType.BEARER, ToolConnectionAuthType.API_KEY) && credential.isNotBlank()
        val revocation = existing?.takeIf { metadataChanged || clearCredential || replacesCredential || actualAuthType == ToolConnectionAuthType.NONE && it.secretRef != null }?.let {
            // Deny before dispatch; keep the fence until all replacement credential writes finish.
            dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareCredentialActivation(toolTrust, freeToolConsent, it.connectionUid)
        }
        viewModelScope.launch {
            val now = System.currentTimeMillis() / 1000
            val marketplaceOrigin = existing?.marketplaceOrigin
                ?: if (marketplaceProviderId != null) "MARKETPLACE" else "MANUAL"
            val connection = ToolConnection(
                connectionUid = existing?.connectionUid ?: UUID.randomUUID().toString(),
                name = name.trim(),
                alias = normalizedAlias,
                type = provider.type,
                endpointUrl = actualEndpoint,
                authType = actualAuthType,
                secretRef = existing?.secretRef,
                oauthClientId = clientId,
                allowCleartext = provider.type == ToolConnectionType.MCP && actualEndpoint.startsWith("http://", ignoreCase = true) && allowCleartext,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                marketplaceOrigin = marketplaceOrigin,
                marketplaceProviderId = existing?.marketplaceProviderId ?: marketplaceProviderId,
                marketplaceInstallationId = existing?.marketplaceInstallationId ?: if (marketplaceOrigin == "MARKETPLACE") UUID.randomUUID().toString() else null
            ).preservingPolicyFrom(existing)
            val credentialBytes = if (actualAuthType == ToolConnectionAuthType.BEARER || actualAuthType == ToolConnectionAuthType.API_KEY) {
                credentialInput(credential, clearCredential)
            } else {
                null
            }
            var probeTarget: Result<ToolConnection?>? = null
            runSuspendCatching {
                val shouldClearCredential = shouldClearCredential(
                    existingType = existing?.type,
                    providerType = provider.type,
                    credential = credential,
                    clearCredential = clearCredential
                )
                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
                    invalidateConnectionHealth(connection.connectionUid)
                    val activate: suspend () -> Unit = {
                        toolConnectionRepository.upsertConnection(
                            connection = connection,
                            credential = credentialBytes,
                            clearCredential = (shouldClear || shouldClearCredential) && credentialBytes == null
                        )
                    }
                    if (revocation == null) activate() else revocation.activate(activate)
                    if (existing == null && normalizedAlias in setOf("searxng_mcp", "youtube_transcripts", "free_search_mcp", "gitmcp_docs")) {
                        val updated = settingRepository.mutateFeatureSettings { it.withToolPluginEnabled(ToolPluginId.connection(connection.connectionUid), false) }
                        _uiState.update { it.copy(pluginStates = updated.toolPluginStates) }
                    }
                    // Saving Amazon setup is separate from enabling a provider or explicitly checking it.
                    if (probeAfterSave && !ToolServiceCatalog.isAmazonSource(ToolServiceCatalog.forConnection(connection).id)) {
                        // Bind auto-check permission before releasing the save mutex. A later
                        // edit must not inherit this save's permission to contact a server.
                        probeTarget = runSuspendCatching {
                            toolConnectionRepository.getConnection(connection.connectionUid)?.also { saved ->
                                if (saved.type == ToolConnectionType.MCP) {
                                    val snapshot = SavedMcpConnection(saved, mcpConfigurationRevision(saved, secretVault))
                                    synchronized(healthLock) { savedMcpConnections = savedMcpConnections + (saved.connectionUid to snapshot) }
                                }
                            }
                        }
                    }
                }
            }.onSuccess {
                if (connection.marketplaceProviderId?.let(::hasPairedAdapter) == true) paired?.requestSync()
                runCatching { mcpClientManager.close(connection.connectionUid) }
                refresh()
                // Persistence can replace secretRef or protect endpoint query values.
                probeTarget?.onSuccess { saved -> saved?.let(::probeConnection) }?.onFailure(::showError)
                onSuccess()
            }.onFailure(::showError)
        }
    }

    fun deleteConnection(connectionUid: String) {
        val revocation = dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareConnectionRevocation(toolTrust, freeToolConsent, connectionUid)
        if (_uiState.value.gitHubSignIn?.connectionUid == connectionUid) cancelGitHubSignIn()
        viewModelScope.launch {
            runSuspendCatching {
                invalidateConnectionHealth(connectionUid)
                mcpClientManager.close(connectionUid)
                commitGrantRevocation(revocation)
                dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
                    toolConnectionRepository.deleteConnection(connectionUid)
                }
            }
                .onSuccess {
                    paired?.requestSync()
                    refresh()
                }
                .onFailure(::showError)
        }
    }

    fun clearError() = _uiState.update { it.copy(errorMessage = null) }

    fun testBuiltInWebSearch() {
        val id = ToolPluginId.WEB_SEARCH
        val resolver = agentToolResolver ?: return
        if (!features.value.isToolPluginEnabled(id) || _uiState.value.connectionHealth[id]?.status == ToolConnectionHealthStatus.CHECKING) return
        fun report(status: ToolConnectionHealthStatus, message: String) {
            _uiState.update { it.copy(connectionHealth = it.connectionHealth + (id to ToolConnectionHealth(status, message = message))) }
        }
        report(ToolConnectionHealthStatus.CHECKING, "Looking up Toronto Public Library…")
        viewModelScope.launch {
            try {
                val result = kotlinx.coroutines.withTimeoutOrNull(20_000) { resolver.testBuiltInWebSearch() }
                val payload = (result?.content as? dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json)?.value as? kotlinx.serialization.json.JsonObject
                val count = (payload?.get("results") as? kotlinx.serialization.json.JsonArray)?.size ?: 0
                when {
                    result == null -> report(ToolConnectionHealthStatus.OFFLINE, "Test timed out. Try again when online.")
                    result.isError -> report(ToolConnectionHealthStatus.OFFLINE, "No result. Check connectivity and SafeSearch support.")
                    count == 0 -> report(ToolConnectionHealthStatus.LIMITED, "The search returned no matches.")
                    else -> report(ToolConnectionHealthStatus.ONLINE, "The built-in search returned a sample result.")
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report(ToolConnectionHealthStatus.OFFLINE, "Test failed. Check your connection.")
            }
        }
    }

    fun testAmazonFreeSearch() {
        val id = dev.chungjungsoo.gptmobile.data.model.ToolPluginId.AMAZON_FREE
        if (_uiState.value.connectionHealth[id]?.status == ToolConnectionHealthStatus.CHECKING) return
        val resolver = agentToolResolver ?: return
        _uiState.update { it.copy(connectionHealth = it.connectionHealth + (id to ToolConnectionHealth(ToolConnectionHealthStatus.CHECKING, message = "Testing the native Amazon preview…"))) }
        viewModelScope.launch {
            try {
                val result = resolver.testAmazonFreeSearch()
                val payload = (result.content as? dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json)?.value as? kotlinx.serialization.json.JsonObject
                val error = (payload?.get("errors") as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? kotlinx.serialization.json.JsonObject
                val count = (payload?.get("products") as? kotlinx.serialization.json.JsonArray)?.size ?: 0
                val message = if (result.isError) error?.let { dev.chungjungsoo.gptmobile.data.amazon.AmazonProducts.text(it, "message") } ?: "Native Amazon search could not complete." else "Native search returned $count product(s). Prices may be missing. This is a preview; one lookup does not establish reliability."
                _uiState.update { it.copy(connectionHealth = it.connectionHealth + (id to ToolConnectionHealth(if (result.isError) ToolConnectionHealthStatus.OFFLINE else ToolConnectionHealthStatus.ONLINE, message = message))) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(connectionHealth = it.connectionHealth + (id to ToolConnectionHealth(ToolConnectionHealthStatus.OFFLINE, message = "The native Amazon test could not complete."))) }
            }
        }
    }

    fun testAmazonConnection(connection: ToolConnection) {
        val resolver = agentToolResolver ?: return
        if (_uiState.value.connectionHealth[connection.connectionUid]?.status == ToolConnectionHealthStatus.CHECKING) return
        _uiState.update { it.copy(connectionHealth = it.connectionHealth + (connection.connectionUid to ToolConnectionHealth(ToolConnectionHealthStatus.CHECKING, message = "Testing Amazon Search…"))) }
        viewModelScope.launch {
            try {
                val result = resolver.testAmazonConnection(connection)
                val message = if (result.isError) (result.content as? dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text)?.text ?: "Amazon Search test failed." else "Amazon Search is connected. One provider request was used."
                _uiState.update { it.copy(connectionHealth = it.connectionHealth + (connection.connectionUid to ToolConnectionHealth(if (result.isError) ToolConnectionHealthStatus.OFFLINE else ToolConnectionHealthStatus.ONLINE, message = message, checkedAt = System.currentTimeMillis()))) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(connectionHealth = it.connectionHealth + (connection.connectionUid to ToolConnectionHealth(ToolConnectionHealthStatus.OFFLINE, message = "Amazon Search test failed. Check the saved connection."))) }
            }
        }
    }

    fun testSearchConnection(connection: ToolConnection) {
        val resolver = agentToolResolver ?: return
        if (_uiState.value.connectionHealth[connection.connectionUid]?.status == ToolConnectionHealthStatus.CHECKING) return
        _uiState.update { it.copy(connectionHealth = it.connectionHealth + (connection.connectionUid to ToolConnectionHealth(ToolConnectionHealthStatus.CHECKING, message = "Testing search; one request…"))) }
        viewModelScope.launch {
            try {
                val result = resolver.testSearchConnection(connection)
                val observation = dev.chungjungsoo.gptmobile.data.agent.tool.SearchServiceHealth.observations.value[connection.connectionUid]
                _uiState.update { it.copy(connectionHealth = it.connectionHealth + (connection.connectionUid to ToolConnectionHealth(if (result.isError) ToolConnectionHealthStatus.OFFLINE else ToolConnectionHealthStatus.ONLINE, message = observation?.message ?: if (result.isError) "Search test failed. Check credentials and access." else "Search connected. One request used.", checkedAt = System.currentTimeMillis()))) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(connectionHealth = it.connectionHealth + (connection.connectionUid to ToolConnectionHealth(ToolConnectionHealthStatus.OFFLINE, message = "Search test failed. Check the connection."))) }
            }
        }
    }

    fun probeConnections(connections: List<ToolConnection> = _uiState.value.connections, force: Boolean = false) {
        val resolver = agentToolResolver ?: return
        if (force) connections.filter { it.type in setOf(ToolConnectionType.BRAVE, ToolConnectionType.EXA, ToolConnectionType.FIRECRAWL, ToolConnectionType.PERPLEXITY) }.forEach(::testSearchConnection)
        connections
            .filter { it.type == ToolConnectionType.MCP }
            .filter { force || (features.value.remoteMcpConnections && features.value.isToolPluginEnabled(ToolServiceCatalog.forConnection(it).id) && features.value.isToolPluginEnabled(ToolPluginId.connection(it.connectionUid))) }
            .forEach { connection ->
                val probe = beginMcpProbe(connection, force) ?: return@forEach
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        // Re-read both persistence boundaries after entering IO. A UI row
                        // check alone cannot authorize an endpoint or credential edited meanwhile.
                        if (!matchesSavedMcpConnection(probe)) {
                            discardMcpProbe(probe)
                            return@launch
                        }
                        val health = runSuspendCatching {
                            val trigger = if (force) dev.chungjungsoo.gptmobile.data.agent.tool.McpDiscoveryTrigger.USER_RECONNECT else dev.chungjungsoo.gptmobile.data.agent.tool.McpDiscoveryTrigger.AUTOMATIC_HEALTH
                            kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.agent.tool.McpDiscoveryContext(trigger)) {
                                resolver.discoverMcpTools(connection, forceRefresh = force, awaitCompletion = true)
                            }
                        }
                            .fold(
                                onSuccess = { tools ->
                                    if (tools.isEmpty()) {
                                        ToolConnectionHealth(
                                            status = ToolConnectionHealthStatus.LIMITED,
                                            toolCount = 0,
                                            message = "No tools advertised; tool execution not measured.",
                                            checkedAt = System.currentTimeMillis(),
                                            configurationRevision = probe.saved.revision
                                        )
                                    } else {
                                        ToolConnectionHealth(
                                            status = ToolConnectionHealthStatus.ONLINE,
                                            toolCount = tools.size,
                                            message = "Discovery returned ${tools.size} tool entries. This connection check did not execute tools.",
                                            checkedAt = System.currentTimeMillis(),
                                            configurationRevision = probe.saved.revision
                                        )
                                    }
                                },
                                onFailure = { error ->
                                    if (error is kotlinx.coroutines.CancellationException) throw error
                                    val observedHealth = mcpClientManager.healthSnapshot(connection.connectionUid)
                                    val failure = mcpFailurePresentation(error, observedHealth)
                                    ToolConnectionHealth(
                                        status = if (failure.authenticationRequired) {
                                            ToolConnectionHealthStatus.LIMITED
                                        } else {
                                            ToolConnectionHealthStatus.OFFLINE
                                        },
                                        message = failure.message,
                                        checkedAt = System.currentTimeMillis(),
                                        errorCode = failure.errorCode,
                                        retryable = failure.retryable,
                                        failurePhase = failure.phase,
                                        validationRule = failure.validationRule,
                                        validationField = failure.validationField,
                                        httpStatus = failure.httpStatus,
                                        dispatchEvidence = failure.dispatchEvidence,
                                        observedAtEpochMs = failure.observedAtEpochMs,
                                        configurationRevision = failure.configurationRevision
                                    )
                                }
                            )
                        if (!matchesSavedMcpConnection(probe)) {
                            discardMcpProbe(probe)
                            return@launch
                        }
                        synchronized(healthLock) {
                            if (mcpProbes[connection.connectionUid] == probe) {
                                _uiState.update { state -> state.copy(connectionHealth = state.connectionHealth + (connection.connectionUid to health)) }
                            }
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        discardMcpProbe(probe, message = null)
                        throw cancelled
                    } catch (error: Exception) {
                        discardMcpProbe(probe, message = safeToolConnectionError(error.message))
                    }
                }
            }
    }

    fun probeConnection(connection: ToolConnection) = probeConnections(listOf(connection), force = true)

    private fun beginMcpProbe(connection: ToolConnection, force: Boolean): McpProbe? = synchronized(healthLock) {
        val uid = connection.connectionUid
        val saved = savedMcpConnections[uid]
        if (saved?.connection != connection) {
            _uiState.update { it.copy(errorMessage = "The saved connection changed. Refresh it before checking again.") }
            return@synchronized null
        }
        val previous = _uiState.value.connectionHealth[uid]
        val recentlyChecked = previous?.checkedAt?.let { System.currentTimeMillis() - it < 30_000 } == true
        if (previous?.status == ToolConnectionHealthStatus.CHECKING || (!force && recentlyChecked)) return@synchronized null
        val probe = McpProbe(saved, ++probeGeneration)
        mcpProbes[uid] = probe
        val health = if (saved.revision == null) {
            ToolConnectionHealth(
                status = ToolConnectionHealthStatus.LIMITED,
                message = "Saved credential identity could not be verified. No request was sent. Save credentials or sign in, refresh, then check again.",
                errorCode = "PLUGIN_CREDENTIAL_IDENTITY_UNAVAILABLE",
                retryable = false,
                failurePhase = "local_validation",
                dispatchEvidence = "NOT_DISPATCHED"
            )
        } else {
            ToolConnectionHealth(status = ToolConnectionHealthStatus.CHECKING, message = "Checking Streamable HTTP server…")
        }
        _uiState.update { it.copy(connectionHealth = it.connectionHealth + (uid to health), errorMessage = null) }
        probe.takeIf { saved.revision != null }
    }

    private suspend fun matchesSavedMcpConnection(probe: McpProbe): Boolean {
        val connection = probe.saved.connection
        if (synchronized(healthLock) { mcpProbes[connection.connectionUid] != probe }) return false
        if (toolConnectionDao.getConnection(connection.connectionUid) != connection) return false
        val revision = mcpConfigurationRevision(connection, secretVault)
        return revision != null &&
            revision == probe.saved.revision &&
            toolConnectionDao.getConnection(connection.connectionUid) == connection &&
            synchronized(healthLock) { mcpProbes[connection.connectionUid] == probe }
    }

    private fun discardMcpProbe(probe: McpProbe, message: String? = "The saved connection changed. Refresh it before checking again.") {
        synchronized(healthLock) {
            val uid = probe.saved.connection.connectionUid
            if (mcpProbes[uid] != probe) return
            mcpProbes.remove(uid)
            savedMcpConnections = savedMcpConnections - uid
            _uiState.update { it.copy(connectionHealth = it.connectionHealth - uid, errorMessage = message ?: it.errorMessage) }
        }
    }

    private fun invalidateConnectionHealth(connectionUid: String) {
        synchronized(healthLock) {
            // A refresh started before this mutation cannot restore its old rows or health.
            ++refreshGeneration
            mcpProbes.remove(connectionUid)
            savedMcpConnections = savedMcpConnections - connectionUid
            _uiState.update { it.copy(connectionHealth = it.connectionHealth - connectionUid) }
        }
    }

    /** GitHub mode's first-run setup reuses the same verified OAuth flow as Plugins. */
    fun connectGitHub(clientId: String = dev.chungjungsoo.gptmobile.BuildConfig.GITHUB_OAUTH_CLIENT_ID) {
        if (gitHubSetupJob?.isActive == true || oauthStartJob?.isActive == true || _uiState.value.isOAuthBusy || _uiState.value.gitHubPublicSignInUid != null) return
        _uiState.update { it.copy(isOAuthBusy = true, errorMessage = null) }
        gitHubSetupJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val requestedClientId = clientId.trim().takeIf(String::isNotBlank)
                val connection = dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
                    val existing = toolConnectionRepository.listConnections()
                    val reusable = existing.firstOrNull {
                        it.type == ToolConnectionType.GITHUB &&
                            (it.endpointUrl.isNullOrBlank() || it.endpointUrl == "https://api.github.com") &&
                            it.authType == ToolConnectionAuthType.OAUTH &&
                            (requestedClientId == null || it.oauthClientId == requestedClientId)
                    }
                    val candidate = reusable ?: ToolConnection(
                        connectionUid = UUID.randomUUID().toString(),
                        name = "GitHub",
                        alias = generateSequence(0) { it + 1 }.map { if (it == 0) "github" else "github_$it" }.first { alias -> existing.none { it.alias == alias } },
                        type = ToolConnectionType.GITHUB,
                        endpointUrl = "https://api.github.com",
                        authType = ToolConnectionAuthType.OAUTH,
                        secretRef = null,
                        oauthClientId = requestedClientId
                    )
                    check(gitHubPublicAuth?.canAuthorize(candidate) == true || dev.chungjungsoo.gptmobile.data.github.GitHubDeviceAuthClient.validClientId(candidate.oauthClientId.orEmpty())) {
                        "GitHub sign-in needs the app's OAuth client ID. Enter it below or configure a GitHub connection in Plugins & Tools."
                    }
                    if (reusable == null) toolConnectionRepository.upsertConnection(candidate)
                    candidate
                }
                val updated = settingRepository.mutateFeatureSettings {
                    it.withToolPluginEnabled(ToolPluginId.GITHUB, true).withToolPluginEnabled(ToolPluginId.connection(connection.connectionUid), true)
                }
                _uiState.update { state ->
                    state.copy(connections = (state.connections.filterNot { it.connectionUid == connection.connectionUid } + connection), pluginStates = updated.toolPluginStates)
                }
                if (!connection.secretRef.isNullOrBlank() || gitHubPublicAuth?.connectedAccount(connection.connectionUid) != null) {
                    _uiState.update { it.copy(isOAuthBusy = false) }
                    refresh()
                } else {
                    startGitHubSignIn(connection.connectionUid)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                _uiState.update { it.copy(isOAuthBusy = false) }
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(isOAuthBusy = false) }
                showError(error)
            }
        }
    }

    fun startOAuth(connectionUid: String, expectedConnection: ToolConnection? = null) {
        if (oauthStartJob?.isActive == true) return
        if (expectedConnection == null && _uiState.value.connections.any { it.connectionUid == connectionUid && it.type == ToolConnectionType.GITHUB }) {
            startGitHubSignIn(connectionUid)
            return
        }
        oauthStartJob = viewModelScope.launch {
            _uiState.update { it.copy(isOAuthBusy = true, errorMessage = null) }
            runSuspendCatching {
                check(gitHubPublicAuth?.pendingConnectionUid() == null) { "Complete or cancel the pending GitHub sign-in first." }
                if (expectedConnection != null) {
                    check(expectedConnection.connectionUid == connectionUid && toolConnectionDao.getConnection(connectionUid) == expectedConnection) {
                        "The saved connection changed. Refresh it before starting sign-in."
                    }
                }
                oauthCoordinator.begin(connectionUid, mcpOAuthRedirectUri(connectionUid), expectedConnection)
            }
                .onSuccess { authorizationUri -> _oauthLaunches.emit(authorizationUri) }
                .onFailure(::showError)
            _uiState.update { it.copy(isOAuthBusy = false) }
        }
    }

    fun resumeGitHubAuthorization() {
        if (oauthStartJob?.isActive == true || _uiState.value.isOAuthBusy) return
        val auth = gitHubPublicAuth ?: return
        oauthStartJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _uiState.update { it.copy(isOAuthBusy = true, errorMessage = null) }
            try {
                requireNotNull(auth.pendingConnectionUid()) { "No pending GitHub sign-in remains." }
                auth.resumePendingAuthorization()
                refresh()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            } finally {
                val resumable = try {
                    auth.canResumeAuthorization()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                _uiState.update { it.copy(isOAuthBusy = false, gitHubAuthorizationResumable = resumable) }
            }
        }
    }

    fun cancelGitHubSignIn() {
        gitHubSetupJob?.cancel()
        oauthStartJob?.cancel()
        _uiState.update { it.copy(gitHubSignIn = null, gitHubPublicSignInUid = null, gitHubAuthorizationResumable = false, isOAuthBusy = false) }
        viewModelScope.launch {
            try {
                gitHubPublicAuth?.cancel()
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }

    private fun startGitHubSignIn(connectionUid: String) {
        oauthStartJob = viewModelScope.launch {
            _uiState.update { it.copy(isOAuthBusy = true, errorMessage = null) }
            val client = io.ktor.client.HttpClient(io.ktor.client.engine.okhttp.OkHttp) {
                followRedirects = false
                expectSuccess = false
                engine { config { retryOnConnectionFailure(false) } }
            }
            try {
                val connection = requireNotNull(toolConnectionRepository.getConnection(connectionUid)) { "The GitHub connection was removed." }
                check(connection.type == ToolConnectionType.GITHUB && connection.authType == ToolConnectionAuthType.OAUTH) { "Choose GitHub sign-in for this connection." }
                if (gitHubPublicAuth?.canAuthorize(connection) == true) {
                    val authorizationUri = gitHubPublicAuth.begin(connectionUid)
                    _uiState.update { it.copy(gitHubPublicSignInUid = connectionUid) }
                    _oauthLaunches.emit(authorizationUri)
                    return@launch
                }
                val auth = dev.chungjungsoo.gptmobile.data.github.GitHubDeviceAuthClient(client)
                check(gitHubPublicAuth?.pendingConnectionUid() == null) { "Complete or cancel the pending GitHub sign-in first." }
                val authorization = auth.begin(connection.oauthClientId ?: dev.chungjungsoo.gptmobile.BuildConfig.GITHUB_OAUTH_CLIENT_ID)
                _uiState.update { it.copy(gitHubSignIn = GitHubSignIn(connectionUid, authorization.userCode, authorization.verificationUri)) }
                val credential = auth.awaitCredential(authorization)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (gitHubPublicAuth != null) {
                    gitHubPublicAuth.completeDevice(connection, authorization.clientId, credential)
                    refresh()
                    return@launch
                }
                val token = credential.accessToken.encodeToByteArray()
                try {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock {
                        val current = requireNotNull(toolConnectionRepository.getConnection(connectionUid)) { "The GitHub connection was removed." }
                        check(current == connection) { "The GitHub connection changed. Start sign-in again." }
                        dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareCredentialActivation(toolTrust, freeToolConsent, connectionUid).activate {
                            toolConnectionRepository.upsertConnection(current.copy(updatedAt = System.currentTimeMillis() / 1000), credential = token)
                        }
                    }
                } finally {
                    token.fill(0)
                }
                refresh()
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                _uiState.update { it.copy(errorMessage = "GitHub sign-in timed out. Start sign-in again.") }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showError(error)
            } finally {
                client.close()
                _uiState.update { it.copy(isOAuthBusy = false, gitHubSignIn = null) }
            }
        }
    }

    fun disconnectGitHub(connectionUid: String) {
        val revocation = dev.chungjungsoo.gptmobile.data.permissions.ToolGrantPersistence.prepareConnectionRevocation(toolTrust, freeToolConsent, connectionUid)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                commitGrantRevocation(revocation)
                if (gitHubPublicAuth != null) {
                    gitHubPublicAuth.disconnect(connectionUid)
                } else {
                    val connection = requireNotNull(toolConnectionRepository.getConnection(connectionUid))
                    require(connection.type == ToolConnectionType.GITHUB)
                    dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations.mutex.withLock { toolConnectionRepository.upsertConnection(connection, clearCredential = true) }
                }
                refresh()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showError(failure)
            }
        }
    }

    data class GitHubSignIn(val connectionUid: String, val userCode: String, val verificationUri: String)

    fun completeOAuthCallback(callbackUri: String?) {
        val publicAuth = gitHubPublicAuth
        if (callbackUri != null && publicAuth?.acceptsCallback(callbackUri) == true) {
            viewModelScope.launch {
                _uiState.update { it.copy(isOAuthBusy = true, errorMessage = null) }
                try {
                    publicAuth.complete(callbackUri)
                    refresh()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    showError(failure)
                } finally {
                    val pending = try {
                        publicAuth.pendingConnectionUid()
                    } catch (_: Exception) {
                        null
                    }
                    val resumable = try {
                        publicAuth.canResumeAuthorization()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    _uiState.update { it.copy(isOAuthBusy = false, gitHubPublicSignInUid = pending, gitHubAuthorizationResumable = resumable) }
                }
            }
            return
        }
        if (callbackUri == null) {
            _uiState.update { it.copy(errorMessage = "OAuth authorization was canceled.") }
            return
        }
        val connectionUid = mcpOAuthConnectionUid(callbackUri)
        if (connectionUid == null) {
            _uiState.update { it.copy(errorMessage = "OAuth callback URI is invalid.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isOAuthBusy = true, errorMessage = null) }
            runCatching { oauthCoordinator.complete(connectionUid, callbackUri) }
                .onSuccess { refresh() }
                .onFailure(::showError)
            _uiState.update { it.copy(isOAuthBusy = false) }
        }
    }

    fun failOAuthLaunch(message: String = "No browser is available for OAuth authorization.") {
        if (_uiState.value.gitHubPublicSignInUid != null) cancelGitHubSignIn()
        _uiState.update { it.copy(isOAuthBusy = false, errorMessage = safeToolConnectionError(message)) }
    }

    private fun showError(error: Throwable) {
        _uiState.update { it.copy(errorMessage = safeToolConnectionError(error.message)) }
    }

    data class ToolConnectionsUiState(
        val connections: List<ToolConnection> = emptyList(),
        val gitHubAccounts: Map<String, dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator.Account> = emptyMap(),
        val gitHubAuthorizationResumable: Boolean = false,
        val gitHubPublicSignInUid: String? = null,
        val pluginStates: Map<String, Boolean> = emptyMap(),
        val remoteMcpEnabled: Boolean = true,
        val connectionHealth: Map<String, ToolConnectionHealth> = emptyMap(),
        val isOAuthBusy: Boolean = false,
        val gitHubSignIn: GitHubSignIn? = null,
        val errorMessage: String? = null,
        val accountsLoaded: Boolean = false
    )

    companion object {
        val providers = listOf(
            ToolConnectionProvider("Firecrawl", ToolConnectionType.FIRECRAWL, "https://api.firecrawl.dev/v2/search", ToolConnectionAuthType.BEARER),
            ToolConnectionProvider("Perplexity", ToolConnectionType.PERPLEXITY, "https://api.perplexity.ai/search", ToolConnectionAuthType.BEARER),
            ToolConnectionProvider("Exa", ToolConnectionType.EXA, "https://api.exa.ai/search", ToolConnectionAuthType.API_KEY),
            ToolConnectionProvider("Brave Search", ToolConnectionType.BRAVE, "https://api.search.brave.com/res/v1/web/search", ToolConnectionAuthType.API_KEY),
            ToolConnectionProvider("GitHub API", ToolConnectionType.GITHUB, "https://api.github.com", ToolConnectionAuthType.OAUTH),
            ToolConnectionProvider("Amazon Search · SerpApi", ToolConnectionType.AMAZON_SERPAPI, dev.chungjungsoo.gptmobile.data.amazon.SerpApiAmazonClient.ENDPOINT, ToolConnectionAuthType.API_KEY),
            ToolConnectionProvider("MCP server", ToolConnectionType.MCP, "", ToolConnectionAuthType.NONE)
        )

        private val aliasRegex = Regex("[a-z][a-z0-9_]{0,31}")

        fun normalizeAlias(alias: String): String = alias.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_]"), "_")

        fun isValidAlias(alias: String): Boolean = aliasRegex.matches(alias)

        fun credentialInput(apiKey: String, clearCredential: Boolean): ByteArray? = apiKey.trim().takeIf { it.isNotEmpty() && !clearCredential }?.encodeToByteArray()

        fun shouldClearCredential(
            existingType: String?,
            providerType: String,
            credential: String,
            clearCredential: Boolean
        ): Boolean = clearCredential || (existingType != null && existingType != providerType && credential.isBlank())

        fun isValidMcpEndpoint(endpointUrl: String, allowCleartext: Boolean): Boolean = runCatching {
            val uri = java.net.URI(endpointUrl)
            uri.host != null &&
                uri.userInfo == null &&
                uri.fragment == null &&
                (uri.scheme.equals("https", ignoreCase = true) || (uri.scheme.equals("http", ignoreCase = true) && allowCleartext))
        }.getOrDefault(false)
    }
}

internal fun safeToolConnectionError(message: String?): String = message?.takeIf(String::isNotBlank)
    ?.let { diagnosticMessageForStorage(it).take(2_048) }
    ?: "Tool connection update failed."

internal fun ToolConnection.preservingPolicyFrom(existing: ToolConnection?): ToolConnection = copy(
    toolPolicy = existing?.toolPolicy ?: toolPolicy,
    approvedReadTools = existing?.approvedReadTools ?: approvedReadTools
)

data class ToolConnectionProvider(
    val label: String,
    val type: String,
    val endpointUrl: String,
    val authType: String
)
