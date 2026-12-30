package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IndexedFeatureToolSelection
import dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope
import dev.chungjungsoo.gptmobile.data.agent.matchesTool
import dev.chungjungsoo.gptmobile.data.amazon.AmazonHtmlProvider
import dev.chungjungsoo.gptmobile.data.amazon.SerpApiAmazonClient
import dev.chungjungsoo.gptmobile.data.context.DispatchPolicyChangedException
import dev.chungjungsoo.gptmobile.data.crawl.crawlerAccessSettings
import dev.chungjungsoo.gptmobile.data.crawl.sameCrawlerAccessAs
import dev.chungjungsoo.gptmobile.data.database.dao.AgentToolBindingWithConnection
import dev.chungjungsoo.gptmobile.data.database.entity.BuiltInAgentTool
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityRequest
import dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicy
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionMode
import dev.chungjungsoo.gptmobile.data.github.GitHubLookupRoute
import dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryRead
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.github.githubDecisionMode
import dev.chungjungsoo.gptmobile.data.memory.MemoryGraphRepository
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.model.crawlerIntelligenceFor
import dev.chungjungsoo.gptmobile.data.model.delegationFor
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.permissions.FreeGitHubAccess
import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent
import dev.chungjungsoo.gptmobile.data.photos.PhotoTurn
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.util.runSuspendCatching
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class ResolvedAgentTool(
    val tool: AgentTool,
    val connectionUid: String?,
    val connectionName: String?,
    val realToolName: String,
    val modelToolName: String,
    val shareableReadOnly: Boolean = false,
    val canReuseResult: (suspend () -> Boolean)? = null,
    val dynamicTools: (() -> List<ResolvedAgentTool>)? = null,
    val progressiveCatalog: dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog? = null,
    val nativeGitHub: Boolean = false,
    val nativeGitHubAuthenticated: Boolean = false,
    val nativeMarketplace: Boolean = false,
    val authorizationIdentity: String? = null,
    val gitHubPlanningContext: dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext? = null,
    val canExecuteArguments: (suspend (JsonObject) -> Boolean)? = null,
    val requiresPrivateServiceConsent: Boolean = false,
    val historicalReliability: Int = 50,
    val operationEffect: dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffects.of(tool),
    val searchPreflight: (() -> String?)? = null,
    val temporaryGitHub: TemporaryGitHubAccess? = null,
    val turnSearch: SharedTurnSearch? = null
) {
    internal fun permissionId() = temporaryGitHub?.privateGrantId ?: connectionUid?.let { "$it:$realToolName" } ?: realToolName
}

/** An authenticated, strictly public read has no private grant. Only native broker tools set this. */
class TemporaryGitHubAccess internal constructor(val privateGrantId: String?)

class AgentToolResolver @Inject constructor(
    private val toolConnectionRepository: ToolConnectionRepository,
    private val settingRepository: SettingRepository,
    private val secretVault: SecretVault,
    private val networkClient: NetworkClient,
    private val mcpClientManager: McpClientManager,
    private val mcpOAuthCoordinator: McpOAuthCoordinator,
    private val deviceLocationTool: DeviceLocationTool,
    private val factVault: FactVaultRepository? = null,
    private val memoryGraph: MemoryGraphRepository? = null,
    private val memoryDocuments: dev.chungjungsoo.gptmobile.data.knowledge.MemoryDocumentRepository? = null,
    private val freeModelToolConsentStore: dev.chungjungsoo.gptmobile.data.permissions.FreeModelToolConsentStore? = null,
    private val gitHubWorkspaceStore: dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceStore? = null,
    private val nativeMarketplaceRegistry: dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry? = null,
    private val nativeMarketplaceClient: dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceClient? = null,
    private val amazonFreeProvider: AmazonHtmlProvider? = null,
    private val amazonHistory: dev.chungjungsoo.gptmobile.data.amazon.AmazonHistoryRepository? = null,
    private val amazonAccess: dev.chungjungsoo.gptmobile.data.amazon.AmazonAccessPolicy? = null,
    private val amazonPublicHistory: dev.chungjungsoo.gptmobile.data.amazon.AmazonPublicHistoryProvider? = null,
    private val publicNews: PublicNewsClient? = null,
    private val publicAirbnb: PublicAirbnbClient? = null,
    private val academicClient: dev.chungjungsoo.gptmobile.data.research.academic.AcademicNativeClient? = null,
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val documentContext: android.content.Context? = null,
    private val healthReader: dev.chungjungsoo.gptmobile.data.health.HealthDataReader? = null,
    private val healthConsent: dev.chungjungsoo.gptmobile.data.health.HealthConnectConsentStore? = null,
    private val researchSessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore? = null,
    private val statistics: dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolStatisticsRepository? = null,
    private val researchArchive: dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository? = null,
    private val articleExaminations: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.research.feature.ArticleExaminationCoordinator>? = null,
    private val gitHubRepositoryState: dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore? = null,
    private val engineeringController: GitHubEngineeringController? = null,
    private val gitHubPublicAuth: dev.chungjungsoo.gptmobile.data.github.GitHubPublicAuthCoordinator? = null,
    private val gitHubCheckWatches: dev.chungjungsoo.gptmobile.data.github.GitHubCheckWatchRepository? = null,
    private val gitHubDecisions: dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions? = null,
    private val gitHubDecisionNotifications: dev.chungjungsoo.gptmobile.data.github.GitHubDecisionNotifications? = null,
    private val repositoryGraphs: dev.chungjungsoo.gptmobile.data.github.GatewayGraphRepository? = null,
    private val toolApprovals: dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager? = null,
    private val repositoryTransfers: dev.chungjungsoo.gptmobile.data.github.GatewayRepositoryOperations? = null,
    private val copilotGateway: dev.chungjungsoo.gptmobile.data.github.GatewayCopilotOperations? = null,
    private val repositoryMaps: dev.chungjungsoo.gptmobile.data.github.RepositoryMapRepository? = null,
    private val universalToolRegistry: dev.chungjungsoo.gptmobile.data.agent.UniversalToolRegistry? = null,
    private val profileIntelligence: ProfileToolIntelligence? = null,
    private val gatewayPublicationStore: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringStore>? = null,
    private val gatewayWebClient: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebClient? = null,
    private val pairedMarketplace: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.network.gateway.PairedMarketplaceSync>? = null
) {
    private class VoiceCatalogueScope(val epoch: Long, val network: Long, val connections: Set<String>) {
        @Volatile var schemaCosts: Map<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition, Int> = emptyMap()
        fun current() = epoch == dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch && network == dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch
    }
    private val voiceCatalogues = java.util.concurrent.ConcurrentHashMap<Pair<Int, String>, VoiceCatalogueScope>()

    internal fun voiceSchemaCosts(chatId: Int, profileUid: String) =
        voiceCatalogues[chatId to profileUid]?.takeIf { it.current() }?.schemaCosts.orEmpty()

    internal suspend fun profileInventory(profileUid: String, refresh: Boolean = false, initialize: Boolean = false, onlySource: String? = null): List<ProfileInventoryStatus> {
        val intelligence = profileIntelligence ?: return emptyList()
        return intelligence.sources(profileUid, onlySource = onlySource).filter { onlySource == null || it.key.source == onlySource }.mapNotNull { source ->
            if (!intelligence.current(source)) return@mapNotNull null
            var failed = false
            val snapshot = if (refresh || initialize) {
                try {
                    reconcileSource(source, null, refresh).let { observed ->
                        if (observed.persisted) {
                            observed
                        } else {
                            failed = true
                            intelligence.registry.read(source.key)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                    inventoryMetadata { intelligence.registry.read(source.key) }
                }
            } else {
                inventoryMetadata { intelligence.registry.read(source.key) }
            }
            val discovery = source.connection?.let { mcpClientManager.catalogueDiscovery(it.connectionUid) }
            val status = ProfileInventoryStatus(
                source,
                snapshot,
                inventoryMetadata { intelligence.registry.health(source.key) }.orEmpty(),
                discovery?.state in setOf(
                    dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.AUTHENTICATION_REQUIRED,
                    dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.CONFIGURATION_REQUIRED,
                    dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.RECOVERY_BACKOFF,
                    dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.FAILED
                ),
                failed,
                inventoryMetadata { intelligence.registry.recentHistory(source.key) }.orEmpty(),
                inventoryMetadata { intelligence.registry.changes(source.key) },
                discovery,
                inventoryMetadata { intelligence.registry.failureLessons(source.key, snapshot?.tools.orEmpty()) }.orEmpty(),
                inventoryMetadata { intelligence.registry.health(source.key, System.currentTimeMillis()) }
            )
            status.takeIf { intelligence.current(source) }
        }
    }

    /** Refresh one source shown by the user. Changed authority requires a new visible selection. */
    internal suspend fun repairProfileInventory(expected: ProfileInventoryKey): ProfileInventoryStatus? {
        val intelligence = profileIntelligence ?: return null
        val source = intelligence.sources(expected.profile, onlySource = expected.source).singleOrNull { it.key == expected } ?: return null
        if (!reconcileSource(source, null, true).persisted) return null
        val observed = profileInventory(expected.profile, onlySource = expected.source).singleOrNull { it.source.key == expected }
        return observed?.takeIf { intelligence.current(source) }
    }

    /** Advice only; resolve and dispatch still revalidate the saved profile and connection grants. */
    internal suspend fun recoveryReadQualification(profileUid: String, names: Set<String>): Map<String, ProfileOperationalQualification.Result> {
        fun unavailable() = names.associateWith { ProfileOperationalQualification.Result(ProfileOperationalQualification.State.EVIDENCE_UNAVAILABLE, 0, 0, null) }
        return inventoryMetadata {
            val intelligence = profileIntelligence ?: return@inventoryMetadata emptyMap()
            val source = intelligence.sources(profileUid, onlySource = "native").singleOrNull { it.key.source == "native" } ?: return@inventoryMetadata emptyMap()
            if (!intelligence.current(source)) return@inventoryMetadata unavailable()
            // Do not swallow individual storage failures into an apparently untested profile.
            val history = intelligence.registry.health(source.key)
            val snapshot = intelligence.registry.read(source.key)
            if (snapshot?.recovered == true || snapshot == null && history.isNotEmpty()) return@inventoryMetadata unavailable()
            val now = System.currentTimeMillis()
            val recent = intelligence.registry.health(source.key, now)
            val observed = snapshot?.tools.orEmpty().filter { it.alias in names }.associate { entry ->
                entry.alias to ProfileOperationalQualification.evaluate(entry.unavailableReason == null, recent[entry.fingerprint] ?: history[entry.fingerprint], now)
            }
            if (intelligence.current(source)) observed else unavailable()
        } ?: unavailable()
    }

    private suspend fun reconcileSource(source: ProfileInventorySource, model: String?, force: Boolean): ProfileInventory {
        var gatewayVersion: String? = null
        val intelligence = requireNotNull(profileIntelligence)
        return intelligence.reconcile(
            source,
            model,
            force,
            { gatewayVersion ?: source.connection?.let { mcpClientManager.inventoryVersion(it.connectionUid) } },
            if (source.gateway != null) ({ intelligence.gatewayVersion(source) }) else source.connection?.let { connection -> { mcpClientManager.probeInventoryVersion(mcpConfig(connection)) } }
        ) {
            val connection = source.connection
            if (source.gateway != null) {
                intelligence.gatewayEntries(source).also { gatewayVersion = it.first }.second
            } else if (connection == null) {
                ProfileToolIntelligence.nativeEntries(resolve(source.key.profile, cachedCataloguesOnly = true, requestedModel = model, inventoryNativeOnly = true))
            } else {
                // The awaited listing either reaches the final page or throws. Optional/cached-only
                // discovery can return an empty list while a producer is pending and cannot publish here.
                // Automatic inventory repair still respects the transport's revision-bound
                // configuration quarantine and recovery backoff. Only a requested refresh
                // may bypass those gates; awaiting completion already prevents a partial
                // catalogue from being published as the full inventory.
                val result = discoverMcpToolsWithReceipt(connection, forceRefresh = force, awaitCompletion = true)
                val raw = mcpClientManager.declarations(connection.connectionUid, source.revision)
                result.tools.map { ProfileToolIntelligence.entry(source, it, raw[it.name]) }
            }
        }
    }

    internal suspend fun initializeGitHubInventories(eligible: () -> Boolean) {
        val intelligence = profileIntelligence ?: return
        for (profile in settingRepository.fetchPlatformV2s()) {
            if (!eligible()) return
            if (profile.enabled && !profile.disableAllTools && intelligence.githubProfile(profile.uid)) profileInventory(profile.uid, initialize = true)
        }
    }

    suspend fun warmSelectedCatalogues(profileUid: String, limit: Int = 4) =
        warmCatalogues(profileUid, limit.coerceIn(0, 64), null, null, remoteAllowed = true)

    internal suspend fun warmLocalCatalogues(profileUid: String) {
        if (dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() || kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn] != null) return
        val profile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid } ?: return
        if (profile.enabled && !profile.disableAllTools) universalToolRegistry?.warm("$profileUid:0")
    }

    internal suspend fun warmVoiceCatalogues(chatId: Int, profileUid: String, config: ChatMcpToolConfig, remoteAllowed: Boolean = true) =
        warmCatalogues(profileUid, Int.MAX_VALUE, chatId, config, remoteAllowed)

    private suspend fun warmCatalogues(profileUid: String, limit: Int, voiceChat: Int?, config: ChatMcpToolConfig?, remoteAllowed: Boolean) {
        val privateTurn = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn]
        privateTurn?.validate()
        if (privateTurn != null || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() || config?.allToolsDisabled == true) return
        val features = settingRepository.getFeatureSettings()
        val profile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid } ?: return
        if (!profile.enabled || profile.disableAllTools) return
        val discoverRemote = remoteAllowed && features.remoteMcpConnections && !profile.disableRemoteTools
        val personalContext = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext]
        val connections = if (!discoverRemote) {
            emptyList()
        } else {
            toolConnectionRepository.listBindingsWithConnections(profileUid)
                .filter { it.connection?.type == ToolConnectionType.MCP && pluginEnabledForBinding(features, profileUid, it) }
                .filter { binding -> config?.isToolEnabled(listOfNotNull(binding.binding.connectionUid, binding.binding.toolName, binding.binding.connectionUid?.let { "$it:${binding.binding.toolName}" })) != false }
                .filter { personalContext?.externalToolRejection(profile, "${it.binding.connectionUid}:${it.binding.toolName}") == null }
                .mapNotNull { it.connection }.distinctBy { it.connectionUid }.take(limit)
        }
        val key = voiceChat?.let { it to profileUid }
        val session = VoiceCatalogueScope(
            dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch,
            dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch,
            connections.mapTo(mutableSetOf()) { it.connectionUid }
        )
        if (key != null) voiceCatalogues[key] = session
        val profileSources = if (voiceChat == null && profileIntelligence?.githubProfile(profileUid) == true) inventoryMetadata { profileIntelligence?.sources(profileUid) }.orEmpty().filter { it.gateway == null }.associateBy { it.connection?.connectionUid } else emptyMap()
        try {
            connections.chunked(4).forEach { batch ->
                coroutineScope {
                    batch.map { connection ->
                        async {
                            // This coordinator path only reads or silently refreshes an already installed grant;
                            // missing/revoked OAuth raises a capability error and never opens an authorization UI.
                            if (connection.authType != ToolConnectionAuthType.OAUTH || connection.secretRef != null) {
                                try {
                                    val source = profileSources[connection.connectionUid]
                                    if (source != null) reconcileSource(source, profile.model, false) else discoverMcpTools(connection, passiveBackoff = true)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) { }
                            }
                        }
                    }.awaitAll()
                }
            }
            if (key == null && remoteAllowed) {
                // Reuse the same resolver for local preparation. No generation or paid inference occurs.
                // Persistent declarations never replace the live authorization checks in resolve().
                resolve(profileUid, config, cachedCataloguesOnly = true, requestedModel = profile.model)
            }
            if (key != null) {
                // Cache only the cost of immutable declarations. Executors, grants and per-turn tools resolve live.
                try {
                    val definitions = resolve(profileUid, config, cachedCataloguesOnly = true, requestedModel = profile.model).map { it.tool.definition }
                    session.schemaCosts = definitions.associateWith(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService::toolSchemaTokens)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Successfully discovered connections remain available even if an unrelated local declaration failed.
                }
                kotlinx.coroutines.awaitCancellation()
            }
        } finally {
            if (key != null) voiceCatalogues.remove(key, session)
        }
    }

    suspend fun discoverMcpTools(connection: ToolConnection, forceRefresh: Boolean = false, awaitCompletion: Boolean = false, passiveBackoff: Boolean = false): List<Tool> =
        discoverMcpToolsWithReceipt(connection, forceRefresh, awaitCompletion, passiveBackoff).tools

    internal suspend fun discoverMcpToolsWithReceipt(connection: ToolConnection, forceRefresh: Boolean, awaitCompletion: Boolean, passiveBackoff: Boolean = false): McpDiscoveryReceipt {
        if (!forceRefresh && !awaitCompletion) {
            mcpClientManager.peekToolsForConnection(connection.connectionUid, connection.endpointUrl, connection.allowCleartext)?.let {
                return McpDiscoveryReceipt(it, McpDiscoverySource.CACHED)
            }
        }
        val audit = kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryContext]?.trigger == McpDiscoveryTrigger.AUDIT_REFRESH
        val config = mcpConfig(connection, allowOAuthRefresh = !audit)
        if (audit) return mcpClientManager.listToolsWithReceipt(config, forceRefresh, awaitCompletion, passiveBackoff)
        return withMcpDiscoveryOAuthRefresh(
            initial = config,
            oauth = connection.authType == ToolConnectionAuthType.OAUTH,
            refresh = { rejected ->
                mcpConfig(
                    connection,
                    forceOAuthRefresh = true,
                    rejectedAuthorizationHeader = rejected
                )
            }
        ) { current, refreshed ->
            if (refreshed) {
                val context = kotlinx.coroutines.currentCoroutineContext()[McpDiscoveryContext]
                kotlinx.coroutines.withContext(McpDiscoveryContext(McpDiscoveryTrigger.OAUTH_REFRESH, context?.beforeOwnedDispatch, context?.onSource ?: {}, context?.onOwnedConfigurationRevision ?: {})) {
                    mcpClientManager.listToolsWithReceipt(current, true, awaitCompletion, false)
                }
            } else {
                mcpClientManager.listToolsWithReceipt(current, forceRefresh, awaitCompletion, passiveBackoff)
            }
        }
    }

    suspend fun resolve(
        profileUid: String,
        chatToolConfig: ChatMcpToolConfig? = null,
        userMessage: MessageV2? = null,
        delegate: (suspend (PlatformV2, String, Int) -> String)? = null,
        onConnectionError: (String) -> Unit = {},
        examinationRunKey: String? = null,
        cachedCataloguesOnly: Boolean = false,
        requestedModel: String? = null,
        inventoryNativeOnly: Boolean = false,
        webEvidenceOnly: Boolean = false
    ): List<ResolvedAgentTool> {
        val privateTurn = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn]
        privateTurn?.validate()
        if (dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.offlineEvidence(userMessage?.content.orEmpty())) return emptyList()
        if (userMessage != null && dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.localAuditTopic(listOf(userMessage), chatToolConfig, profileUid) != null) return emptyList()
        val platforms = settingRepository.fetchPlatformV2s()
        val featureSettings = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, chatToolConfig?.github)
        val platform = platforms.firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, featureSettings, chatToolConfig?.github) }
        // Keep registered identity checks separate from the actual model receiving tool data.
        val consentPlatform = platform?.copy(model = requestedModel?.trim()?.takeIf(String::isNotBlank) ?: platform.model)

        // If master disableAllTools is toggled, return no tools immediately
        if (platform?.disableAllTools == true) {
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "Tools",
                "TOOL_RESOLUTION_BLOCKED · profileType=${platform.compatibleType.name} · reason=profile_disable_all_tools · authorizedTools=0"
            )
            return emptyList()
        }

        val freeProfile = consentPlatform?.let { it.compatibleType == ClientType.FREE || dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(it) != null } == true
        val temporaryGitHub = consentPlatform?.let(FreeGitHubAccess::applies) == true
        val disableRemote = platform?.disableRemoteTools == true
        val disableLocal = platform?.disableLocalTools == true
        if (privateTurn != null || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()) {
            privateTurn?.validate()
            if (platform?.enabled != true || disableLocal || chatToolConfig?.allToolsDisabled == true) return emptyList()
            // Do not load bindings, discover services, or instantiate tools with external dependencies.
            return finalizeResolvedTools(
                resolveTransportFreeBuiltIns(profileUid, platform, featureSettings, chatToolConfig, userMessage),
                profileUid,
                platform,
                featureSettings,
                emptyList(),
                chatToolConfig,
                freeProfile,
                disableRemote = true,
                disableLocal = false,
                onConnectionError = onConnectionError,
                chatId = userMessage?.chatId,
                consentPlatform = consentPlatform,
                personalContext = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext]
            )
        }
        val researchSelection = chatToolConfig?.research ?: MultiSearchResearchSelection(depth = featureSettings.delegationFor(profileUid).strategy)
        fun paperAccess(features: AppFeatureSettings, current: PlatformV2?, selection: MultiSearchResearchSelection): Boolean = if (examinationRunKey == null) {
            dev.chungjungsoo.gptmobile.data.model.academicUnlockReason(selection, features, profileUid, current?.disableRemoteTools == false && !current.disableAllTools) == null
        } else {
            current != null && dev.chungjungsoo.gptmobile.data.research.feature.examinationAdmission(features, current, dev.chungjungsoo.gptmobile.data.research.feature.ExaminationRequest("", profileUid, userMessage?.chatId ?: 0, origin = dev.chungjungsoo.gptmobile.data.research.feature.ExaminationOrigin.USER_EXAMINE), chatToolConfig ?: ChatMcpToolConfig()) == null
        }
        val academicAllowed = paperAccess(featureSettings, platform, researchSelection) && chatToolConfig?.allToolsDisabled != true
        val allowRemoteMcp = !disableRemote && featureSettings.remoteMcpConnections
        val allowDeviceLocation =
            !disableLocal &&
                featureSettings.deviceLocationTool &&
                featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.DEVICE_LOCATION)
        val connections = toolConnectionRepository.listConnections().filter { connection ->
            featureSettings.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forConnection(connection).id)
        }
        val resolved = mutableListOf<ResolvedAgentTool>()
        val routineDecisionTools = java.util.concurrent.atomic.AtomicReference<List<ResolvedAgentTool>>(emptyList())

        if (!webEvidenceOnly) {
            appendGitHubDecisionTool(resolved, profileUid, platform, chatToolConfig, userMessage, disableLocal, routineDecisionTools::get)
            resolved += resolveHealthTools(profileUid, platform, featureSettings, chatToolConfig, disableLocal)

            if (!disableLocal) {
                resolved += resolveLocalBuiltIns(profileUid, platform, consentPlatform, featureSettings, chatToolConfig, userMessage, delegate)
            }

            if (!disableLocal && amazonHistory != null && amazonAccess != null && platform?.enabled == true && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE)) {
                resolved += AmazonLocalTool(profileUid, amazonHistory, amazonAccess, { settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.AMAZON_FREE] ?: PluginExecutionSettings() }, publicHistory = amazonPublicHistory)
                    .resolved(null, "Amazon · Free", "amazon_get_price_history").copy(shareableReadOnly = false)
            }
        }

        resolved += resolveNativeMarketplace(profileUid, platform, featureSettings, chatToolConfig, disableLocal, disableRemote)

        if (!disableRemote) {
            resolved += resolveRemoteBuiltIns(profileUid, platform, featureSettings, chatToolConfig, userMessage, connections, consentPlatform?.model, webEvidenceOnly)
            val workspace = chatToolConfig?.github
            if (temporaryGitHub &&
                !webEvidenceOnly &&
                workspace != null &&
                workspace.toolsAutomaticallyAllowed &&
                resolved.none { it.temporaryGitHub != null }
            ) {
                onConnectionError("Free models need an enabled GitHub connection, project GitHub App sign-in and the temporary read service.")
            }
        }

        val discoveryContext = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext]
        val explainedDiscoveryBlocks = mutableSetOf<String>()
        fun discoveryAllowed(binding: AgentToolBindingWithConnection): Boolean {
            if (binding.connection?.type != ToolConnectionType.MCP || consentPlatform == null) return true
            if (temporaryGitHub && GitHubProviderPolicy.isOfficialGitHub(requireNotNull(binding.connection))) return false
            val id = "${binding.binding.connectionUid}:${binding.binding.toolName}"
            val rejection = discoveryContext?.externalToolRejection(consentPlatform, id) ?: return true
            if (explainedDiscoveryBlocks.add(id)) {
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "TOOL_AUTHORIZATION_HIDDEN · stage=before_discovery · reason=${rejection.code} · state=PRECHECK_REJECTED · dispatched=false")
                onConnectionError("${binding.binding.toolName}: ${rejection.message.orEmpty()}")
            }
            if (binding.binding.connectionUid == chatToolConfig?.github?.connectionUid) throw rejection
            return false
        }
        val voiceCatalogue = if (chatToolConfig?.voiceResponsePolicy != null && userMessage != null) voiceCatalogues[userMessage.chatId to profileUid]?.takeIf { it.current() } else null
        val bindings = eligibleBindings(profileUid, featureSettings, chatToolConfig, allowRemoteMcp, ::discoveryAllowed)
        // A legacy explicit binding must never restore a saved credential on a free route.
        val explicit = if (temporaryGitHub) bindings.filterNot { it.binding.toolName == BuiltInAgentTool.GITHUB } else bindings
        resolveExplicitBindings(explicit, resolved, featureSettings, profileUid, userMessage, disableRemote, disableLocal, allowDeviceLocation)

        val repositoryRead = if (allowRemoteMcp && chatToolConfig?.github == null && chatToolConfig?.allToolsDisabled != true && platform?.enabled == true) {
            GitHubMcpRepositoryRead.from(userMessage?.content.orEmpty())
        } else {
            null
        }
        val mcpGroups = if (allowRemoteMcp && !inventoryNativeOnly) {
            val discoveryBindings = if (webEvidenceOnly) {
                bindings.filter { binding -> binding.binding.toolName.contains("search", ignoreCase = true) || binding.binding.toolName == "*" }
            } else {
                bindings
            }
            eligibleMcpGroups(discoveryBindings, featureSettings, profileUid, examinationRunKey, researchSelection, academicAllowed)
        } else {
            emptyList()
        }
        // Resolve the selected GitHub MCP connection before a live repository
        // task enters the model loop. Unrelated connections retain lazy discovery.
        // This changes discovery timing only; binding and privacy policy still apply.
        val repositoryPreflight = userMessage?.content?.let {
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceIntent.from(it, selectedRepository = chatToolConfig?.github != null).repository &&
                !dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.reportOnly(it)
        } == true
        val requestedCatalogs = mcpGroups.filter { group ->
            val connection = requireNotNull(group.first().connection)
            dev.chungjungsoo.gptmobile.data.agent.explicitlyRequestedCatalog(userMessage?.content.orEmpty(), connection.name, connection.marketplaceProviderId, group.mapTo(mutableSetOf()) { it.binding.toolName })
        }.take(4).mapTo(mutableSetOf()) { requireNotNull(it.first().connection).connectionUid }
        val profileSources = if (!inventoryNativeOnly &&
            chatToolConfig?.github?.mainProfileUid == profileUid &&
            (userMessage == null || factVault?.scopeForChat(userMessage.chatId)?.isTemporary == false)
        ) {
            inventoryMetadata { profileIntelligence?.sources(profileUid, requestedModel) }.orEmpty().filter { it.gateway == null }.associateBy { it.connection?.connectionUid }
        } else {
            emptyMap()
        }
        if (mcpGroups.isNotEmpty()) {
            val mcpResults = resolveMcpGroups(
                mcpGroups, featureSettings, profileUid, userMessage, chatToolConfig,
                voiceCatalogue, profileSources, requestedModel, repositoryPreflight,
                requestedCatalogs, cachedCataloguesOnly
            )
            mcpResults.forEach { (tools, error) ->
                resolved += tools
                error?.let(onConnectionError)
            }
        }

        if (webEvidenceOnly) {
            val evidenceTools = resolved.filter { it.isWebSearchEngine() || it.realToolName == "read_url" && it.connectionUid == null }
                .map { tool -> tool.copy(tool = observedChild(tool.tool, tool.realToolName, tool.connectionUid)) }
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                finalizeResolvedTools(evidenceTools, profileUid, platform, featureSettings, bindings, chatToolConfig, freeProfile, disableRemote, disableLocal, onConnectionError, chatId = userMessage?.chatId, consentPlatform = consentPlatform, personalContext = discoveryContext)
            }
        }

        // Expand native contracts before telemetry replaces the concrete backend
        // with ObservedTool. Otherwise the model only gets the hidden legacy tool.
        val hasGitHubRepositoryContext = hasSelectedGitHubRepository(resolved)
        val nativeGraphFallbacks = java.util.concurrent.atomic.AtomicReference<List<ResolvedAgentTool>>(emptyList())
        val expandedGitHub = expandNativeGitHubTools(resolved) { base, nativeName, callId ->
            executeNativeGraphStatus(base, nativeName, callId, nativeGraphFallbacks.get())
        }
        resolved.clear()
        resolved.addAll(expandedGitHub)
        if (statistics != null) {
            for (index in resolved.indices) {
                val item = resolved[index]
                resolved[index] = item.copy(tool = observedChild(item.tool, item.realToolName, item.connectionUid))
            }
        }

        appendAcademicTools(resolved, profileUid, featureSettings, chatToolConfig, userMessage, examinationRunKey, researchSelection, academicAllowed, ::paperAccess)

        appendResearchEvidenceTools(resolved, profileUid, platform, featureSettings, chatToolConfig, userMessage, disableLocal, academicAllowed)

        suspend fun admittedTools() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            finalizeResolvedTools(
                resolved, profileUid, platform, featureSettings, bindings, chatToolConfig, freeProfile, disableRemote, disableLocal,
                onConnectionError, chatId = userMessage?.chatId, consentPlatform = consentPlatform, personalContext = discoveryContext,
                nativeSerpApi = connections.filter { it.type == ToolConnectionType.AMAZON_SERPAPI }.mapTo(mutableSetOf()) { it.connectionUid }
            )
        }
        var finalized = admittedTools()
        if (repositoryRead != null && mcpGroups.isNotEmpty() && finalized.none { it.nativeGitHub && it.gitHubPlanningContext?.repository != null }) {
            val acquired = acquireOfficialRepositoryRead(repositoryRead, mcpGroups, finalized, featureSettings, profileUid, userMessage, consentPlatform, freeProfile)
            if (acquired.isNotEmpty()) {
                resolved += acquired
                finalized = admittedTools()
            }
        }
        // Only expose native fallbacks that survived the same filtering and data
        // provenance wrappers as model-visible native operations.
        nativeGraphFallbacks.set(finalized.filter { it.nativeGitHub && it.realToolName == "github_context" })
        routineDecisionTools.set(finalized.filter { it.nativeGitHub })
        if (inventoryNativeOnly) return finalized
        return attachResolvedCatalog(
            finalized, profileUid, platform, consentPlatform, featureSettings,
            chatToolConfig, userMessage, bindings, profileSources, requestedModel,
            cachedCataloguesOnly, allowRemoteMcp, freeProfile, disableRemote,
            disableLocal, hasGitHubRepositoryContext, onConnectionError, ::discoveryAllowed
        )
    }

    /** Acquire each admitted connection before composing the final authorized catalog. */
    private suspend fun resolveMcpGroups(
        mcpGroups: List<List<AgentToolBindingWithConnection>>,
        featureSettings: AppFeatureSettings,
        profileUid: String,
        userMessage: MessageV2?,
        chatToolConfig: ChatMcpToolConfig?,
        voiceCatalogue: VoiceCatalogueScope?,
        profileSources: Map<String?, ProfileInventorySource>,
        requestedModel: String?,
        repositoryPreflight: Boolean,
        requestedCatalogs: Set<String>,
        cachedCataloguesOnly: Boolean
    ): List<Pair<List<ResolvedAgentTool>, String?>> = coroutineScope {
        mcpGroups.map { mcpBindings ->
            async {
                val connection = requireNotNull(mcpBindings.first().connection)
                try {
                    val livePreflight = repositoryPreflight && connection.requiresGitHubRepositoryPreflight(chatToolConfig?.github?.connectionUid)
                    val requestedPreflight = cachedCataloguesOnly && connection.connectionUid in requestedCatalogs
                    suspend fun load(cached: Boolean, awaitRequestedSource: Boolean = false) = withMcpDiscoveryTimeoutIsolation {
                        resolveMcpTools(connection, mcpBindings, featureSettings, profileUid, cached, userMessage, chatToolConfig?.github, sessionMetadata = voiceCatalogue?.connections?.contains(connection.connectionUid) == true, inventorySource = profileSources[connection.connectionUid], inventoryModel = requestedModel, awaitRequestedSource = awaitRequestedSource)
                    }
                    val tools = if (requestedPreflight && !livePreflight) {
                        // The manager retains its application-owned producer;
                        // this interactive wait cannot stall ready native tools.
                        kotlinx.coroutines.withTimeoutOrNull(8_000L) { load(false, awaitRequestedSource = true) } ?: load(true)
                    } else {
                        load(cachedCataloguesOnly && !livePreflight)
                    }
                    tools to null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: DispatchPolicyChangedException) {
                    throw error
                } catch (error: dev.chungjungsoo.gptmobile.data.agent.RequiredToolReadinessFailure) {
                    throw error
                } catch (error: Exception) {
                    val health = mcpClientManager.healthSnapshot(connection.connectionUid)
                    val failure = mcpFailurePresentation(error, health)
                    val event = if (failure.waitingForRecovery) "TOOL_RESOLUTION_WAITING_RECOVERY" else "TOOL_RESOLUTION_FAILED"
                    if (catalogOmissions.changed(connection.connectionUid, mcpBindings.mapTo(hashSetOf()) { it.binding.toolName }, "${failure.outcome}:${failure.errorCode}")) {
                        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "$event · connection=${connection.connectionUid} · ${failure.diagnosticSummary} · reason=${error.javaClass.simpleName} · cachedOnly=$cachedCataloguesOnly · health=${health.state}", if (failure.waitingForRecovery) "I" else "W")
                    }
                    emptyList<ResolvedAgentTool>() to "${connection.name}: ${failure.message}"
                }
            }
        }.awaitAll()
    }

    /** Add progressive discovery only after every initial tool has passed authorization. */
    private suspend fun attachResolvedCatalog(
        finalized: List<ResolvedAgentTool>,
        profileUid: String,
        platform: PlatformV2?,
        consentPlatform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        userMessage: MessageV2?,
        bindings: List<AgentToolBindingWithConnection>,
        profileSources: Map<String?, ProfileInventorySource>,
        requestedModel: String?,
        cachedCataloguesOnly: Boolean,
        allowRemoteMcp: Boolean,
        freeProfile: Boolean,
        disableRemote: Boolean,
        disableLocal: Boolean,
        hasGitHubRepositoryContext: Boolean,
        onConnectionError: (String) -> Unit,
        discoveryAllowed: (AgentToolBindingWithConnection) -> Boolean
    ): List<ResolvedAgentTool> {
        // A directory retains its initial definitions and may be invoked after resolve() returns.
        // Keep automatic memory searches out of both the schema and executable inventories.
        val memoryScope = kotlinx.coroutines.currentCoroutineContext()[ConnectedMemoryRecall.Scope]
        fun visible(tools: List<ResolvedAgentTool>) = memoryScope?.visible(tools) ?: tools
        val published = visible(finalized)
        recordToolRegistry(profileUid, platform, chatToolConfig, userMessage, published)
        val catalogTask = githubCatalogTask(profileUid, userMessage, hasGitHubRepositoryContext)
        val wantsPhotos = (kotlinx.coroutines.currentCoroutineContext()[PhotoTurn]?.intent ?: PhotoIntent.of(catalogTask)) != PhotoIntent.NONE
        val githubTaskScope = dev.chungjungsoo.gptmobile.data.agent.GitHubTaskScope.fromTools(userMessage?.content.orEmpty(), chatToolConfig?.github, finalized)
        val coldBindings = if (cachedCataloguesOnly && allowRemoteMcp && userMessage != null) {
            coldMcpBindings(bindings, finalized, featureSettings, profileUid, chatToolConfig)
        } else {
            emptyList()
        }
        val metadata = loadCatalogMetadata(profileSources, requestedModel, finalized)
        val nativeInventory = metadata.nativeInventory
        val nativeSource = profileSources[null]
        val reliability = metadata.reliability
        val failureGuidance = metadata.failureGuidance
        val recordNative: suspend (String, JsonObject, AgentToolResult) -> Unit = { name, arguments, result ->
            val item = nativeInventory[name]
            if (item != null &&
                nativeSource != null &&
                (result.dispatched || ProfileToolFailureKnowledge.remedy(result.errorCode) != null) &&
                !result.sharedResult &&
                statistics?.preferences?.value?.collect != false &&
                dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active().not()
            ) {
                val admitted = finalized.firstOrNull { it.modelToolName == name }
                val evidence = result.executionReceipt
                if (admitted?.tool?.definition?.contractSchema == item.input &&
                    (!admitted.nativeGitHub || item.permission == admitted.connectionUid && (!result.dispatched || evidence?.let(dev.chungjungsoo.gptmobile.data.github.GitHubConformanceSummary::executionObserved) == true))
                ) {
                    inventoryMetadata {
                        if (profileIntelligence?.current(nativeSource, requestedModel) != true) return@inventoryMetadata
                        val run = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId ?: userMessage?.let { "${it.chatId}/${it.id}" }.orEmpty()
                        profileIntelligence?.registry?.observe(nativeSource.key, item, "$run/${result.callId}", if (result.isError) result.errorCode ?: "TOOL_FAILURE" else null, action = (arguments["action"] as? JsonPrimitive)?.content, dispatched = result.dispatched)
                    }
                }
            }
        }
        if (coldBindings.isEmpty()) {
            if (finalized.none { it.nativeGitHub } && finalized.size <= dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog.INITIAL_TOOLS) return attachCrawlers(finalized, profileUid, platform, featureSettings, userMessage, chatToolConfig, consentPlatform)
            val directory = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(published.map { it.tool.definition }, catalogTask, githubMode = githubTaskScope.usesRepositoryIntelligence, reliability = reliability, onInvocation = recordNative, historicalFailureGuidance = failureGuidance, proactiveSelection = nativeSource?.settings?.proactiveToolSelection != false, adaptiveContext = nativeSource?.settings?.adaptiveToolContext != false, wantsPhotos = wantsPhotos)
            return attachCrawlers(finalized, profileUid, platform, featureSettings, userMessage, chatToolConfig, consentPlatform) + ResolvedAgentTool(directory, null, "Authorized tool directory", directory.definition.name, directory.definition.name, progressiveCatalog = directory)
        }
        val discovered = java.util.concurrent.ConcurrentHashMap<String, ResolvedAgentTool>()
        val attemptedConnections = java.util.concurrent.ConcurrentHashMap<String, String>()
        val coldConnectionIds = coldBindings.mapNotNull { it.binding.connectionUid }.distinct()
        val acquisitionState = {
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogAcquisition(coldConnectionIds.map(mcpClientManager::catalogueDiscovery))
        }
        val directory = dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog(published.map { it.tool.definition }, catalogTask, acquireCold = { query, names ->
            val live = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, chatToolConfig?.github)
            val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, live, chatToolConfig?.github) }
            if (current == null || current != platform || !current.enabled) throw DispatchPolicyChangedException(listOf("profile"))
            if (!live.remoteMcpConnections || current.disableAllTools || current.disableRemoteTools) throw DispatchPolicyChangedException(listOf("tool_inventory"))
            val currentBindings = toolConnectionRepository.listBindingsWithConnections(profileUid)
            val discoveryTask = query.ifBlank { catalogTask }
            val githubDiscovery = isGitHubTask(discoveryTask)
            val products = if (chatToolConfig?.github != null) IndexedFeatureToolSelection(discoveryTask, catalogTask) else null
            val words = Regex("[\\p{L}\\p{N}]+").findAll(discoveryTask.lowercase(java.util.Locale.ROOT)).map { it.value }.filter { it.length > 2 }.toSet() + if (githubDiscovery) setOf("github", "git") else emptySet()
            // Recheck the same provenance decision before network discovery as well as
            // before execution. Repeating a tool name cannot reveal a policy-hidden tool.
            val targets = coldBindings.filter { it in currentBindings && pluginEnabledForBinding(live, profileUid, it) && discoveryAllowed(it) }
                .groupBy { it.binding.connectionUid }
                .values.filter { group ->
                    val presetId = group.first().connection?.takeIf { it.marketplaceOrigin == "MARKETPLACE" }?.marketplaceProviderId
                    products?.excludesPreset(presetId) != true &&
                        (
                            products?.selectsPreset(presetId) == true ||
                                (!githubDiscovery && products?.hasNamedProduct != true) ||
                                group.any { item ->
                                    item.binding.toolName in names ||
                                        names.any { it.endsWith("__" + item.binding.toolName) } ||
                                        githubDiscovery &&
                                        (
                                            GitHubOperationTool.operationName(item.binding.toolName) != null ||
                                                Regex("(?i)github|gitmcp").containsMatchIn(item.binding.toolName + " " + item.connection?.name)
                                            )
                                }
                            )
                }.filter { group ->
                    val uid = requireNotNull(group.first().connection).connectionUid
                    // A background producer may finish after the interactive wait.
                    // Its new revision makes it eligible in this run; unchanged
                    // failures and pending producers are not repeatedly queried.
                    attemptedConnections[uid] != mcpClientManager.catalogueDiscovery(uid).revision
                }
                .sortedByDescending { group ->
                    val connection = group.first().connection
                    val namedProduct = connection?.marketplaceOrigin == "MARKETPLACE" && products?.selectsPreset(connection.marketplaceProviderId) == true
                    group.count { item -> item.binding.toolName in names || names.any { it.endsWith("__" + item.binding.toolName) } } * 1_000 +
                        (if (namedProduct) 500 else 0) + words.count { word -> group.any { word in (it.binding.toolName + " " + it.connection?.name).lowercase(java.util.Locale.ROOT) } }
                }.take(4)
            val loaded = coroutineScope {
                targets.map { group ->
                    async {
                        val connection = requireNotNull(group.first().connection)
                        val requestedRevision = mcpClientManager.catalogueDiscovery(connection.connectionUid).revision
                        try {
                            withMcpDiscoveryTimeoutIsolation {
                                resolveMcpTools(connection, group, live, profileUid, userMessage = userMessage, workspaceContext = chatToolConfig?.github, inventorySource = profileSources[connection.connectionUid], inventoryModel = requestedModel)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (changed: DispatchPolicyChangedException) {
                            throw changed
                        } catch (_: Exception) {
                            onConnectionError("${connection.name}: discovery unavailable; other authorized tools remain available.")
                            emptyList()
                        } finally {
                            attemptedConnections[connection.connectionUid] = requestedRevision
                        }
                    }
                }.awaitAll().flatten()
            }
            // Recheck after I/O. Old grants/credentials cannot publish tools to a newer turn authority.
            val refreshed = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, chatToolConfig?.github)
            if (settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, refreshed, chatToolConfig?.github) } != platform) throw DispatchPolicyChangedException(listOf("profile"))
            if (refreshed != live || toolConnectionRepository.listBindingsWithConnections(profileUid) != currentBindings) throw DispatchPolicyChangedException(listOf("tool_inventory"))
            val authorized = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { finalizeResolvedTools(loaded, profileUid, platform, live, currentBindings, chatToolConfig, freeProfile, disableRemote, disableLocal, onConnectionError, finalized.filter { it.nativeGitHub }, chatId = userMessage?.chatId, consentPlatform = consentPlatform, personalContext = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext]) }
            val admitted = visible(authorized)
            admitted.forEach { next ->
                val previous = finalized.firstOrNull { it.modelToolName == next.modelToolName } ?: discovered[next.modelToolName]
                check(previous == null || previous.connectionUid == next.connectionUid && previous.realToolName == next.realToolName) { "Ambiguous discovered tool alias; no action dispatched." }
                discovered[next.modelToolName] = next
            }
            dev.chungjungsoo.gptmobile.data.agent.GitHubToolInventory.recordDiscovered(userMessage?.chatId, chatToolConfig?.github, admitted)
            val available = visible(published + discovered.values)
            recordToolRegistry(profileUid, platform, chatToolConfig, userMessage, available)
            aggregateWebSearch(available).map { it.tool.definition }
        }, acquisitionState = acquisitionState, githubMode = githubTaskScope.usesRepositoryIntelligence, reliability = reliability, onInvocation = recordNative, historicalFailureGuidance = failureGuidance, proactiveSelection = nativeSource?.settings?.proactiveToolSelection != false, adaptiveContext = nativeSource?.settings?.adaptiveToolContext != false, wantsPhotos = wantsPhotos)
        return attachCrawlers(finalized, profileUid, platform, featureSettings, userMessage, chatToolConfig, consentPlatform) + ResolvedAgentTool(directory, null, "Authorized tool directory", directory.definition.name, directory.definition.name, dynamicTools = { visible(published + discovered.values) }, progressiveCatalog = directory)
    }

    private class CatalogMetadata(
        val nativeInventory: Map<String, ProfileToolEntry>,
        val reliability: Map<String, Int>,
        val failureGuidance: Map<String, List<JsonObject>>
    )

    /** Keep persisted ranking and lesson hydration outside the resolver's coroutine. */
    private suspend fun loadCatalogMetadata(
        profileSources: Map<String?, ProfileInventorySource>,
        requestedModel: String?,
        finalized: List<ResolvedAgentTool>
    ): CatalogMetadata {
        val nativeInventory = profileSources[null]?.let { source ->
            inventoryMetadata { reconcileSource(source, requestedModel, false) }?.tools.orEmpty().associateBy { it.alias }
        }.orEmpty()
        val nativeSource = profileSources[null]
        val nativeHistory = if (nativeSource?.settings?.toolReliabilityRanking == true) inventoryMetadata { profileIntelligence?.registry?.health(nativeSource.key) }.orEmpty() else emptyMap()
        val reliability = finalized.associate { tool ->
            val native = nativeInventory[tool.modelToolName]?.takeIf { it.input == tool.tool.definition.contractSchema }
            tool.modelToolName to (native?.let { nativeHistory[it.fingerprint]?.reliability } ?: tool.historicalReliability)
        }
        val nativeLessons = if (nativeSource?.settings?.automaticToolRecovery == true) {
            inventoryMetadata { profileIntelligence?.registry?.failureLessons(nativeSource.key, nativeInventory.values.toList()) }.orEmpty()
        } else {
            emptyList()
        }
        val failureGuidance = nativeInventory.mapValues { (_, item) -> nativeLessons.filter { it.fingerprint == item.fingerprint }.map { it.receipt(System.currentTimeMillis()) } }.toMutableMap()
        for (source in profileSources.values.filter { it.connection != null && it.settings.automaticToolRecovery }) {
            inventoryMetadata {
                val intelligence = profileIntelligence ?: return@inventoryMetadata
                val inventory = intelligence.registry.read(source.key) ?: return@inventoryMetadata
                val lessons = intelligence.registry.failureLessons(source.key, inventory.tools)
                if (intelligence.current(source, requestedModel)) {
                    for (entry in inventory.tools) failureGuidance[entry.alias] = lessons.filter { it.fingerprint == entry.fingerprint }.map { it.receipt(System.currentTimeMillis()) }
                }
            }
        }
        return CatalogMetadata(nativeInventory, reliability, failureGuidance)
    }

    private suspend fun appendGitHubDecisionTool(
        resolved: MutableList<ResolvedAgentTool>,
        profileUid: String,
        platform: PlatformV2?,
        chatToolConfig: ChatMcpToolConfig?,
        userMessage: MessageV2?,
        disableLocal: Boolean,
        availableTools: () -> List<ResolvedAgentTool>
    ) {
        val decisionWorkspace = chatToolConfig?.github
        if (!disableLocal && chatToolConfig?.allToolsDisabled != true && platform?.enabled == true && decisionWorkspace?.mainProfileUid == profileUid && userMessage != null && userMessage.chatId > 0 && userMessage.id > 0 && gitHubDecisions != null) {
            val conversationIdentity = settingRepository.ensureConversationIdentity(userMessage.chatId)
            val expected = dev.chungjungsoo.gptmobile.data.github.GitHubDecisionContext(
                conversationIdentity, userMessage.chatId, userMessage.id, profileUid, decisionWorkspace.connectionUid,
                decisionWorkspace.owner + "/" + decisionWorkspace.repo, decisionWorkspace.ref, decisionWorkspace.commitSha,
                dev.chungjungsoo.gptmobile.data.github.GitHubDecisionContext.hash(userMessage.content)
            )
            suspend fun currentContext(): dev.chungjungsoo.gptmobile.data.github.GitHubDecisionContext? {
                val live = settingRepository.getFeatureSettings()
                val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, live, decisionWorkspace) }
                val selected = live.conversationGitHub[userMessage.chatId]
                if (current?.enabled != true || current.disableAllTools || current.disableLocalTools || selected?.sameWorkspace(decisionWorkspace) != true) return null
                return expected.copy(conversationIdentity = live.conversationIdentities[userMessage.chatId].orEmpty(), headSha = selected.commitSha)
            }
            val tool = GitHubDecisionTool(
                gitHubDecisions,
                userMessage.chatId,
                userMessage.id,
                profileUid,
                decisionWorkspace,
                persistent = factVault?.scopeForChat(userMessage.chatId)?.isTemporary == false,
                allowed = { currentContext()?.conversationIdentity == conversationIdentity },
                offered = { gitHubDecisionNotifications?.offered(it) },
                useSuggestion = { settingRepository.getFeatureSettings().githubDecisionMode(userMessage.chatId, decisionWorkspace) != GitHubDecisionMode.ASK },
                conversationIdentity = conversationIdentity,
                resolveContext = { selector ->
                    dev.chungjungsoo.gptmobile.data.github.GitHubDecisionResolver.resolve(selector, expected, ::currentContext) authority@{ name, arguments ->
                        val selected = availableTools().singleOrNull { it.modelToolName == name && it.nativeGitHub && it.connectionUid == decisionWorkspace.connectionUid }
                            ?: return@authority null
                        if (selected.requiresPrivateServiceConsent) return@authority null
                        val definition = selected.tool.definition
                        if (dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.admission(arguments, definition, definition).second.isNotEmpty()) return@authority null
                        val runId = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId ?: return@authority null
                        toolApprovals?.inspectRoutineAuthority(
                            decisionWorkspace.connectionUid, runId, userMessage.chatId, userMessage.id, profileUid,
                            decisionWorkspace, userMessage.content, definition.name, arguments, definition.inputSchema, selected.nativeGitHub,
                            executionAllowed = { currentContext() == expected && selected.tool.definition == definition && selected.canReuseResult?.invoke() == true }
                        )
                    }
                }
            )
            resolved += ResolvedAgentTool(tool, null, "GitHub decisions", tool.definition.name, tool.definition.name)
        }
    }

    private suspend fun eligibleBindings(
        profileUid: String,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        allowRemoteMcp: Boolean,
        discoveryAllowed: (AgentToolBindingWithConnection) -> Boolean
    ): List<AgentToolBindingWithConnection> =
        toolConnectionRepository.listBindingsWithConnections(profileUid)
            .filter { binding ->
                binding.connection?.type != ToolConnectionType.MCP ||
                    allowRemoteMcp &&
                    pluginEnabledForBinding(featureSettings, profileUid, binding) &&
                    chatToolConfig?.isToolEnabled(listOfNotNull(binding.binding.connectionUid, binding.binding.toolName, binding.binding.connectionUid?.let { "$it:${binding.binding.toolName}" })) != false &&
                    discoveryAllowed(binding)
            }
            .sortedWith(compareBy<AgentToolBindingWithConnection> { it.binding.toolName }.thenBy { it.binding.connectionUid ?: "" }.thenBy { it.binding.bindingUid })

    private fun coldMcpBindings(
        bindings: List<AgentToolBindingWithConnection>,
        finalized: List<ResolvedAgentTool>,
        featureSettings: AppFeatureSettings,
        profileUid: String,
        chatToolConfig: ChatMcpToolConfig?
    ): List<AgentToolBindingWithConnection> =
        bindings.filter { binding ->
            binding.connection?.type == ToolConnectionType.MCP &&
                pluginEnabledForBinding(featureSettings, profileUid, binding) &&
                finalized.none { it.connectionUid == binding.binding.connectionUid && it.realToolName == binding.binding.toolName } &&
                chatToolConfig?.isToolEnabled(listOfNotNull(binding.binding.connectionUid, binding.binding.toolName, binding.binding.connectionUid?.let { "$it:${binding.binding.toolName}" })) != false
        }

    private fun eligibleMcpGroups(
        bindings: List<AgentToolBindingWithConnection>,
        featureSettings: AppFeatureSettings,
        profileUid: String,
        examinationRunKey: String?,
        researchSelection: MultiSearchResearchSelection,
        academicAllowed: Boolean
    ): List<List<AgentToolBindingWithConnection>> =
        bindings
            .filter { it.connection?.type == ToolConnectionType.MCP }
            .filter { examinationRunKey == null || it.connection?.connectionUid == researchSelection.gatewayConnectionUid }
            .filter { pluginEnabledForBinding(featureSettings, profileUid, it) }
            .filter {
                it.connection?.alias != "deep_research" ||
                    academicAllowed &&
                    (examinationRunKey != null || researchSelection.effortPreset == null) &&
                    it.connection?.connectionUid == researchSelection.gatewayConnectionUid
            }
            .groupBy { requireNotNull(it.connection).connectionUid }
            .toSortedMap()
            .values
            .toList()

    private suspend fun appendAcademicTools(
        resolved: MutableList<ResolvedAgentTool>,
        profileUid: String,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        userMessage: MessageV2?,
        examinationRunKey: String?,
        researchSelection: MultiSearchResearchSelection,
        academicAllowed: Boolean,
        paperAccess: (AppFeatureSettings, PlatformV2?, MultiSearchResearchSelection) -> Boolean
    ) {
        val academicRemote = resolved.filter { tool -> DeepResearchTool.OPERATIONS.any { operation -> tool.realToolName == "deep_research_$operation" || tool.realToolName == "academic__deep_research_$operation" } }
        resolved.removeAll(academicRemote.toSet())
        if (academicAllowed && academicClient != null) {
            val access: suspend () -> Boolean = {
                val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                val features = settingRepository.getFeatureSettings()
                val selection = userMessage?.chatId?.let { features.conversationResearch[it] } ?: chatToolConfig?.research ?: researchSelection
                // A one-time library pointer is never a permission and isn't stored in chat preferences.
                selection.matchesResearchTurn(researchSelection, features.researchFeature.intelligence) &&
                    current?.enabled == true &&
                    !current.disableAllTools &&
                    paperAccess(features, current, selection)
            }
            val persistentAcademicEvidence = userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary == false } == true
            val academicPlan = dev.chungjungsoo.gptmobile.data.model.effectiveResearchPlan(featureSettings, profileUid, researchSelection)
            val academicOptions = academicPlan.settings
            val sharedTurnBudget = userMessage?.let { message ->
                researchSessions?.journal("academic:${examinationRunKey ?: "${message.chatId}:${message.id}"}", message.chatId, persistentAcademicEvidence, examinationRunKey ?: "${message.chatId}:${message.id}")?.goalBudget(academicPlan)
            }
            val academicBudget = AcademicRunBudget(shared = sharedTurnBudget ?: dev.chungjungsoo.gptmobile.data.agent.ResearchBudget(1, ledger = dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedger(academicPlan.fingerprint, academicPlan.limits)), goalDriven = true)
            // Managed readers must account for each physical operation. The current
            // remote facade cannot do that. Never enter its network path on a preset.
            val managed = researchSelection.effortPreset != null && examinationRunKey == null
            DeepResearchTool.OPERATIONS.forEach { operation ->
                val remote = if (managed) {
                    null
                } else {
                    academicRemote.singleOrNull {
                        it.connectionUid == researchSelection.gatewayConnectionUid && it.shareableReadOnly && it.realToolName.endsWith("deep_research_$operation")
                    }
                }
                val liveAccess: suspend () -> Boolean = {
                    access() &&
                        (
                            remote == null ||
                                (
                                    settingRepository.getFeatureSettings().remoteMcpConnections &&
                                        toolConnectionRepository.getConnection(remote.connectionUid!!)?.let { current ->
                                            current.authType != ToolConnectionAuthType.NONE &&
                                                remote.realToolName in current.approvedReadTools.lines().map(String::trim) &&
                                                toolConnectionRepository.listBindingsWithConnections(profileUid).any { it.binding.connectionUid == remote.connectionUid && it.binding.toolName == remote.realToolName }
                                        } == true
                                    )
                            )
                }
                val facade = DeepResearchTool(
                    operation,
                    academicClient,
                    researchSelection,
                    academicOptions,
                    liveAccess,
                    remote?.tool,
                    academicBudget,
                    persistentEvidence = persistentAcademicEvidence,
                    peerReviewedOnly = featureSettings.researchFeature.peerReviewedOnly,
                    targetedCrawl = featureSettings.researchFeature.targetedCrawl,
                    runKey = examinationRunKey ?: userMessage?.let { "${it.chatId}:${it.id}" }.orEmpty(),
                    remoteCapability = {
                        val statusTool = academicRemote.singleOrNull { it.connectionUid == researchSelection.gatewayConnectionUid && it.realToolName.endsWith("deep_research_status") && it.shareableReadOnly }
                        val statusAllowed = statusTool?.connectionUid?.let { uid ->
                            toolConnectionRepository.getConnection(uid)?.let { connection ->
                                statusTool.realToolName in connection.approvedReadTools.lines().map(String::trim) &&
                                    toolConnectionRepository.listBindingsWithConnections(profileUid).any { it.binding.connectionUid == uid && it.binding.toolName == statusTool.realToolName }
                            }
                        } == true
                        if (statusTool == null || !statusAllowed || !liveAccess()) {
                            false
                        } else {
                            val result = statusTool.tool.execute("research-capability", JsonObject(emptyMap()))
                            val payload = (result.content as? dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json)?.value as? JsonObject
                                ?: (result.content as? dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text)?.text?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                            !result.isError && (payload?.get("researchPolicyVersions") as? kotlinx.serialization.json.JsonArray)?.any { it.toString() == "3" } == true
                        }
                    }
                )
                resolved += ResolvedAgentTool(facade, remote?.connectionUid, "Deep Research", remote?.realToolName ?: facade.definition.name, facade.definition.name, shareableReadOnly = false, canReuseResult = access)
            }
        }
    }

    private suspend fun appendResearchEvidenceTools(
        resolved: MutableList<ResolvedAgentTool>,
        profileUid: String,
        platform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        userMessage: MessageV2?,
        disableLocal: Boolean,
        academicAllowed: Boolean
    ) {
        if (researchArchive != null && articleExaminations != null && platform?.enabled == true && !disableLocal && featureSettings.researchFeature.enabled && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.DEEP_RESEARCH)) {
            val sourceChatId = userMessage?.chatId ?: 0
            val persistentResearch = sourceChatId == 0 || factVault?.scopeForChat(sourceChatId)?.isTemporary == false
            if (persistentResearch) {
                dev.chungjungsoo.gptmobile.data.research.feature.ResearchEvidenceTool.OPERATIONS.filter { it != "examine_article" || academicAllowed }.forEach { operation ->
                    val access: suspend () -> Boolean = {
                        val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                        val features = settingRepository.getFeatureSettings()
                        current != null &&
                            platform != null &&
                            dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current) &&
                            current.enabled &&
                            !current.disableAllTools &&
                            !current.disableLocalTools &&
                            features.researchFeature.enabled &&
                            features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.DEEP_RESEARCH) &&
                            (chatToolConfig?.isToolEnabled(listOf("research_$operation", "deep_research")) != false) &&
                            (sourceChatId == 0 || factVault?.scopeForChat(sourceChatId)?.isTemporary == false)
                    }
                    val tool = dev.chungjungsoo.gptmobile.data.research.feature.ResearchEvidenceTool(operation, researchArchive, { articleExaminations.get() }, profileUid, sourceChatId, "public", chatToolConfig ?: ChatMcpToolConfig(), access, featureSettings.researchFeature.comparisonLimit, userMessage?.let { "${it.chatId}:${it.id}" })
                    resolved += ResolvedAgentTool(tool, null, "Research", tool.definition.name, tool.definition.name, shareableReadOnly = operation != "examine_article", canReuseResult = access)
                }
            }
        }
    }

    /** Apply explicitly configured built-ins without expanding the resolver coroutine. */
    private suspend fun resolveExplicitBindings(
        bindings: List<AgentToolBindingWithConnection>,
        resolved: MutableList<ResolvedAgentTool>,
        featureSettings: AppFeatureSettings,
        profileUid: String,
        userMessage: MessageV2?,
        disableRemote: Boolean,
        disableLocal: Boolean,
        allowDeviceLocation: Boolean
    ) {
        bindings
            .filterNot { it.connection?.type == ToolConnectionType.MCP }
            .filter { binding -> pluginEnabledForBinding(featureSettings, profileUid, binding) }
            .distinctBy { if (it.binding.toolName == WEB_SEARCH_TOOL) "${it.binding.toolName}:${it.binding.connectionUid}" else it.binding.toolName }
            .forEach { binding ->
                val isRemoteBinding = binding.binding.toolName in setOf(WEB_SEARCH_TOOL, BuiltInAgentTool.READ_URL, BuiltInAgentTool.GITHUB)
                val isLocalBinding = !isRemoteBinding
                if ((isRemoteBinding && !disableRemote) || (isLocalBinding && !disableLocal)) {
                    if (binding.binding.toolName == BuiltInAgentTool.DEVICE_LOCATION && !allowDeviceLocation) {
                        return@forEach
                    }
                    resolveBinding(binding, featureSettings, profileUid, userMessage)?.let { customResolvedTool ->
                        resolved.removeAll { it.modelToolName == customResolvedTool.modelToolName }
                        resolved += customResolvedTool
                    }
                }
            }
    }

    private suspend fun recordToolRegistry(profileUid: String, platform: PlatformV2?, config: ChatMcpToolConfig?, message: MessageV2?, tools: List<ResolvedAgentTool>) {
        val registry = universalToolRegistry ?: return
        if (platform?.enabled != true || config?.allToolsDisabled == true || dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()) return
        val privateTurn = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn]
        if (privateTurn != null) return
        val persistent = message == null || factVault?.scopeForChat(message.chatId)?.isTemporary == false
        val epoch = dev.chungjungsoo.gptmobile.data.readiness.ReadinessInvalidation.catalogueEpoch
        val authority = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(
            "$profileUid|${platform.providerConnectionUid}|${platform.compatibleType}|${platform.apiUrl}|${platform.model}|$epoch|${config?.hashCode()}|" +
                tools.sortedBy { it.modelToolName }.joinToString("|") { "${it.modelToolName}:${it.connectionUid}:${it.authorizationIdentity}" }
        )
        val snapshot = registry.prepare(
            "$profileUid:${message?.chatId ?: 0}",
            authority,
            tools.associateBy { it.modelToolName }.values.map { it.tool.definition },
            tools.associate { it.modelToolName to it.connectionUid },
            persistent
        )
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "HOST_REGISTRY · tools=${snapshot.toolCount} · reusedSchemas=${snapshot.reusedSchemas} · persisted=${snapshot.persisted} · authority=LIVE_RESOLVER · scope=PROFILE_CONVERSATION")
    }

    /** Non-inline stages keep the packaged resolver below ART's large-method limit. */
    private suspend fun resolveLocalBuiltIns(
        profileUid: String,
        platform: PlatformV2?,
        consentPlatform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        userMessage: MessageV2?,
        delegate: (suspend (PlatformV2, String, Int) -> String)?
    ): List<ResolvedAgentTool> {
        val resolved = mutableListOf<ResolvedAgentTool>()
        // Keep explicitly enabled delegation available in small on-device context windows.
        if (
            featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.MODEL_DELEGATION) &&
            (chatToolConfig?.effectiveDelegation(featureSettings.delegationFor(profileUid)) ?: featureSettings.delegationFor(profileUid)).enabled &&
            delegate != null &&
            platform != null
        ) {
            val tool = ModelDelegationTool(
                platform,
                {
                    val live = settingRepository.getFeatureSettings()
                    val defaults = live.delegationFor(profileUid)
                    val workspace = chatToolConfig?.github
                    val policy = workspace?.let { dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringTeam.policy(live, it, userMessage?.chatId, chatToolConfig.delegation) }
                        ?: chatToolConfig?.effectiveDelegation(defaults) ?: defaults
                    val team = workspace?.let { dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringTeam.admitted(it, settingRepository.fetchPlatformV2s(), live, policy) }
                    GitHubChatPolicy.delegation(policy, workspace, team)
                },
                { settingRepository.fetchPlatformV2s() },
                generate = delegate,
                hardware = { documentContext?.let { dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareGovernor.inspectHardwareState(it) } ?: dev.chungjungsoo.gptmobile.data.localruntime.DeviceHardwareState() }
            )
            resolved += tool.resolved(null, "Ultra mode", tool.definition.name)
        }
        if (
            featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.LOCAL_MEMORY) &&
            factVault != null &&
            userMessage != null &&
            platform != null
        ) {
            val memoryAvailable = try {
                factVault.load()
                factVault.state.value.enabled && !factVault.scopeForChat(userMessage.chatId).isTemporary
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                false
            }
            if (memoryAvailable) {
                val tool = UnifiedMemoryTool(factVault, memoryGraph, memoryDocuments, userMessage, (consentPlatform ?: platform).isPrivateDestination())
                resolved += tool.resolved(null, "Memory", tool.definition.name)
            }
        }
        resolved += resolveTransportFreeBuiltIns(profileUid, platform, featureSettings, chatToolConfig, userMessage)
        return resolved
    }

    private fun resolveTransportFreeBuiltIns(profileUid: String, platform: PlatformV2?, featureSettings: AppFeatureSettings, chatToolConfig: ChatMcpToolConfig?, userMessage: MessageV2?): List<ResolvedAgentTool> {
        val resolved = mutableListOf<Pair<ResolvedAgentTool, String>>()
        if (featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.CURRENT_DATE)) {
            resolved += CurrentDateTool(java.time.Clock.system(runCatching { java.time.ZoneId.of(featureSettings.pluginExecution[ToolPluginId.CURRENT_DATE]?.timeZone.orEmpty()) }.getOrDefault(java.time.ZoneId.systemDefault()))).resolved(null, null, BuiltInAgentTool.CURRENT_DATE) to ToolPluginId.CURRENT_DATE
        }
        if (featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.CALCULATOR)) {
            resolved += CalculatorTool(featureSettings.pluginExecution[ToolPluginId.CALCULATOR]?.decimalPlaces ?: 8, userMessage?.content.orEmpty()).resolved(null, null, BuiltInAgentTool.CALCULATE_EXPRESSION) to ToolPluginId.CALCULATOR
        }
        if (featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.READ_FILES)) {
            resolved += ReadFileSliceTool().resolved(null, null, BuiltInAgentTool.READ_FILE_SLICE) to ToolPluginId.READ_FILES
        }
        return resolved.map { (tool, plugin) ->
            tool.withAdmissionGate {
                val features = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, chatToolConfig?.github)
                val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, features, chatToolConfig?.github) }
                current != null &&
                    platform != null &&
                    current.enabled &&
                    !current.disableAllTools &&
                    !current.disableLocalTools &&
                    dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current) &&
                    features.isToolPluginEnabledForProfile(profileUid, plugin)
            }
        }
    }

    private suspend fun resolveRemoteBuiltIns(
        profileUid: String,
        platform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        userMessage: MessageV2?,
        connections: List<ToolConnection>,
        requestedModel: String?,
        webEvidenceOnly: Boolean
    ): List<ResolvedAgentTool> {
        val configuredNativeGitHubConnections = connections.filter { it.type == ToolConnectionType.GITHUB }
        val nativeGitHubConnections = configuredNativeGitHubConnections.filter { connection ->
            featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.GITHUB) &&
                (chatToolConfig?.github?.connectionUid?.let { it == connection.connectionUid } != false) &&
                featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(connection.connectionUid))
        }

        val resolved = mutableListOf<ResolvedAgentTool>()
        if (!webEvidenceOnly && publicAirbnb != null && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AIRBNB)) {
            resolved += nativeAirbnb(profileUid).resolved(null, "Airbnb", "airbnb")
                .copy(shareableReadOnly = true, canReuseResult = { pluginMediaAllowed(profileUid, ToolPluginId.AIRBNB) })
        }
        if (publicNews != null && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.NEWS)) {
            val config = (featureSettings.pluginExecution[ToolPluginId.NEWS] ?: PluginExecutionSettings()).normalized()
            resolved += NewsTool(publicNews, { pluginMediaAllowed(profileUid, ToolPluginId.NEWS) }, { config.newsCountry to config.newsLanguage })
                .resolved(null, "News", "news").copy(shareableReadOnly = true, canReuseResult = { pluginMediaAllowed(profileUid, ToolPluginId.NEWS) })
        }
        if (!webEvidenceOnly) {
            val amazon = if (featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_SEARCH)) {
                connections.filter { it.type == ToolConnectionType.AMAZON_SERPAPI && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(it.connectionUid)) }
                    .flatMap { resolveAmazon(it, featureSettings) }
            } else {
                emptyList()
            }
            resolved += amazon
            if (amazon.isEmpty() && amazonFreeProvider != null && platform?.enabled == true && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE)) {
                resolved += resolveAmazonFree(profileUid, userMessage?.chatId, (featureSettings.pluginExecution[ToolPluginId.AMAZON_FREE] ?: PluginExecutionSettings()).normalized().amazonMarketplace)
            }
        }
        if (featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.READ_URL)) {
            resolved += ReadUrlTool(documentContext = documentContext).resolved(null, null, BuiltInAgentTool.READ_URL)
        }
        // Native GitHub is an integrated plugin. If an authenticated native
        // connection exists but is disabled, do not silently replace it with
        // anonymous GitHub access because that would bypass the plugin toggle.
        if (!webEvidenceOnly && featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.GITHUB)) {
            if (configuredNativeGitHubConnections.isEmpty() && chatToolConfig?.github == null) {
                resolved += resolveGitHub(null, profileUid, userMessage)
            }
            val destination = platform?.copy(model = requestedModel ?: platform.model)
            nativeGitHubConnections.forEach { connection ->
                if (platform != null && destination != null && FreeGitHubAccess.applies(destination)) {
                    resolved += resolveTemporaryGitHub(connection, platform, destination, userMessage?.chatId, chatToolConfig?.github)
                } else {
                    resolved += resolveGitHub(connection, profileUid, userMessage, chatToolConfig?.github, requestedModel)
                }
            }
        }
        if (featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.WEB_SEARCH)) {
            // Baseline zero-config tools available out of the box to all models
            val defaultWebSearch = WebSearchTool(
                config = WebSearchProviderConfig(
                    provider = WebSearchProvider.AUTO,
                    bearerToken = "",
                    endpointUrl = "",
                    allowLocalSearch = false,
                    safeSearch = (featureSettings.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
                ),
                networkClient = networkClient
            )
            resolved += defaultWebSearch.resolved(null, null, WEB_SEARCH_TOOL).copy(searchPreflight = defaultWebSearch::preflight)
        }
        if (!webEvidenceOnly) resolvePhotos(platform, chatToolConfig, userMessage)?.let { resolved += it }
        return resolved
    }

    /**
     * Photos beside a direct answer in an ordinary chat. Workflows that own their evidence, a roster or a
     * different destination keep their tools unchanged.
     */
    private suspend fun resolvePhotos(platform: PlatformV2?, chat: ChatMcpToolConfig?, message: MessageV2?): ResolvedAgentTool? {
        if (platform == null || message == null || message.chatId <= 0) return null
        if (chat != null &&
            (
                // An automatic gallery that found nothing hands the turn to the model, which can choose better words.
                chat.photoTextOnly ||
                    chat.galleryOnly ||
                    chat.github != null ||
                    chat.githubDraftRepair != null ||
                    chat.combined != null ||
                    chat.reviewedResearchPlan != null ||
                    chat.research?.researchToggle == true ||
                    chat.voiceResponsePolicy?.translationOnly == true
                )
        ) {
            return null
        }
        val allowed: suspend () -> Boolean = {
            val features = settingRepository.getFeatureSettings()
            val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == platform.uid }
            val web = chat?.webSearch ?: features.profileBehavior[platform.uid]?.webSearch ?: dev.chungjungsoo.gptmobile.data.model.WebSearchOptions()
            current?.enabled == true &&
                !current.disableAllTools &&
                !current.disableRemoteTools &&
                !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() &&
                features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) &&
                features.isToolPluginEnabledForProfile(platform.uid, ToolPluginId.WEB_SEARCH) &&
                features.pluginExecution[ToolPluginId.WEB_SEARCH]?.freePhotoSearch != false &&
                web.photoMode != dev.chungjungsoo.gptmobile.data.model.WebPhotoMode.OFF &&
                web.mode !in setOf(dev.chungjungsoo.gptmobile.data.model.WebSearchMode.OFF, dev.chungjungsoo.gptmobile.data.model.WebSearchMode.LINKS_ONLY) &&
                // These chats send web traffic through their own Gateway, never from the phone.
                platform.uid !in features.localOnlyGatewayProfiles &&
                message.chatId !in features.gatewayExclusiveChats &&
                message.chatId !in features.conversationGateway &&
                !dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(platform, features.gatewayExclusiveConnections)
        }
        if (!allowed()) return null
        val storageChat = photoStorageChat(message.chatId)
        val tool = ShowPhotosTool(
            settings = { settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings() },
            allowed = allowed,
            open = { permitted -> PhotoLookup(freePhotoTransport(storageChat, permitted)) }
        )
        return tool.resolved(null, "Photos", ShowPhotosTool.NAME).copy(shareableReadOnly = false).withAdmissionGate(allowed)
    }

    /** Keep the run-scoped reader and its live permission checks out of the resolution coroutine. */
    private fun resolveHealthTools(
        profileUid: String,
        platform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        disableLocal: Boolean
    ): List<ResolvedAgentTool> {
        if (disableLocal ||
            platform?.enabled != true ||
            healthReader == null ||
            healthConsent == null ||
            !featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.HEALTH_CONNECT)
        ) {
            return emptyList()
        }
        val runHealthReader = dev.chungjungsoo.gptmobile.data.health.RunScopedHealthReader(healthReader)
        return dev.chungjungsoo.gptmobile.data.health.HealthConnectTools.operations.keys.map { operation ->
            val tool = HealthConnectTool(
                operation,
                runHealthReader,
                accessAllowed = {
                    val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                    current != null &&
                        dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current) &&
                        current.enabled &&
                        !current.disableAllTools &&
                        !current.disableLocalTools &&
                        chatToolConfig?.allToolsDisabled != true &&
                        settingRepository.getFeatureSettings().isToolPluginEnabledForProfile(profileUid, ToolPluginId.HEALTH_CONNECT)
                },
                aiConsent = healthConsent::isAllowed
            )
            tool.resolved(null, "Smartwatch Health Connect", tool.definition.name).copy(shareableReadOnly = false)
        }
    }

    private suspend fun attachCrawlers(tools: List<ResolvedAgentTool>, profileUid: String, platform: PlatformV2?, features: AppFeatureSettings, message: MessageV2?, chat: ChatMcpToolConfig?, consentPlatform: PlatformV2? = platform): List<ResolvedAgentTool> {
        val context = documentContext ?: return tools
        if (message == null || platform == null || platform.disableAllTools || platform.disableRemoteTools || chat?.allToolsDisabled == true || chat?.isToolEnabled(listOf("crawler", ToolPluginId.CRAWLERS)) == false || !features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.CRAWLERS)) return tools
        val scope = dev.chungjungsoo.gptmobile.data.crawl.CrawlScope(profileUid, message.chatId, "${message.chatId}:${message.id}:${message.createdAt}", dev.chungjungsoo.gptmobile.data.crawl.crawlHash(features.crawlerAccessSettings(platform).toString() + platform.toString()), factVault?.scopeForChat(message.chatId)?.isTemporary == false)
        val crawlerProfiles = settingRepository.fetchPlatformV2s()
        val crawlerSettings = features.crawlerIntelligenceFor(profileUid)
        val crawlerSelection = dev.chungjungsoo.gptmobile.data.crawl.CrawlerProfileResolver.resolve(crawlerSettings, crawlerProfiles, platform)
        val boundProfiles = listOfNotNull(crawlerSelection.worker, crawlerSelection.gateway) + crawlerProfiles.filter { it.uid == crawlerSettings.fallbackProfileUid }
        val attached = dev.chungjungsoo.gptmobile.data.crawl.CrawlerIntegration.attach(context, scope, features, tools, crawlerProfiles, platform, networkClient, gatewayWebClient, chat, messageText = message.content) {
            val live = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, chat?.github)
            val currentProfiles = settingRepository.fetchPlatformV2s()
            currentProfiles.firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, live, chat?.github) } == platform &&
                live.sameCrawlerAccessAs(features) &&
                boundProfiles.all { saved -> currentProfiles.singleOrNull { it.uid == saved.uid } == saved }
        }
        // Attachment replaces the native reader with a cache and introduces direct engines.
        // Guard the resulting surface too, before a derived URL reaches any of them.
        return attached.map { resolved ->
            if (resolved.connectionUid == null && resolved.realToolName in setOf("read_url", "crawler", "jina_crawler_fetch") + dev.chungjungsoo.gptmobile.data.crawl.WebIntelligenceTool.operations) {
                resolved.copy(tool = dev.chungjungsoo.gptmobile.data.permissions.ProvenanceGuardedTool(resolved.tool, consentPlatform ?: platform, if (resolved.realToolName in dev.chungjungsoo.gptmobile.data.crawl.WebIntelligenceTool.operations) "crawler" else resolved.realToolName, personal = false, external = true) { freeModelToolConsentStore?.grantFor(consentPlatform ?: platform, if (resolved.realToolName in dev.chungjungsoo.gptmobile.data.crawl.WebIntelligenceTool.operations) "crawler" else resolved.realToolName, message.chatId) })
            } else {
                resolved
            }
        }
    }

    /** Gateway jobs carry only previously granted public operations. Lookup and dispatch stay on the PC. */
    internal suspend fun pairedSelection(profile: PlatformV2, chat: ChatMcpToolConfig?): JsonObject? {
        if (pairedMarketplace == null ||
            !profile.enabled ||
            profile.disableAllTools ||
            profile.disableRemoteTools ||
            chat?.allToolsDisabled == true ||
            dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
        ) {
            return null
        }
        return try {
            suspend fun selection(): JsonObject? {
                val saved = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == profile.uid } ?: return null
                // Gateway queues apply the conversation's selected model and explicit reasoning preference.
                if (saved.copy(model = profile.model, reasoning = chat?.reasoning ?: saved.reasoning) != profile) return null
                return gatewayMarketplaceSelection(
                    profile,
                    settingRepository.getFeatureSettings(),
                    chat,
                    nativeMarketplaceRegistry?.load().orEmpty(),
                    toolConnectionRepository.listBindingsWithConnections(profile.uid)
                )
            }
            val approved = selection() ?: return null
            val sync = pairedMarketplace.get()
            val confirmed = sync.availableSelection(profile.uid, approved) ?: return null
            confirmed.takeIf { selection() == approved }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Offline or incompatible Gateways can still answer text. Never move the lookup to Android.
            null
        }
    }

    /** Keep registry I/O and native adapter construction out of the main resolver coroutine. */
    private suspend fun resolveNativeMarketplace(
        profileUid: String,
        platform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        chatToolConfig: ChatMcpToolConfig?,
        disableLocal: Boolean,
        disableRemote: Boolean
    ): List<ResolvedAgentTool> {
        val resolved = mutableListOf<ResolvedAgentTool>()
        if (!disableLocal && nativeMarketplaceRegistry != null) {
            val entry = requireNotNull(dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.find("optional-universal-marketplace"))
            val service = ToolServiceCatalog.forPackage(entry).id
            val operation = ToolPluginId.nativeOperation(entry.id, "search")
            val ids = listOf(entry.id, "${entry.id}:search", "universal_marketplace__search", "search")
            val allowed: suspend () -> Boolean = {
                val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                val live = settingRepository.getFeatureSettings()
                current?.enabled == true &&
                    !current.disableAllTools &&
                    !current.disableLocalTools &&
                    listOf(entry.id, service, operation).all { live.isToolPluginEnabledForProfile(profileUid, it) } &&
                    chatToolConfig?.isToolEnabled(ids) != false &&
                    try {
                        nativeMarketplaceRegistry.load()[entry.id]?.enabled == true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
            }
            if (allowed()) {
                val tool = UniversalMarketplaceTool({ nativeMarketplaceRegistry.configuration(entry).installation.universalMarketplace }, allowed)
                resolved += ResolvedAgentTool(tool, entry.id, entry.preset.name, "search", tool.definition.name, shareableReadOnly = false, canReuseResult = allowed)
            }
        }

        if (!disableRemote) {
            if (nativeMarketplaceRegistry != null && nativeMarketplaceClient != null) {
                val nativeInstallations = try {
                    nativeMarketplaceRegistry.load()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyMap()
                }
                val pc = if (platform != null &&
                    nativeInstallations.values.any { it.enabled } &&
                    (platform.ownsMarketplaceRoute(featureSettings) || pairedMarketplace?.get()?.isBound(profileUid) == true)
                ) {
                    pairedMarketplace?.get()
                } else {
                    null
                }
                nativeInstallations.filterValues { it.enabled }.forEach { (id, installation) ->
                    val entry = dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog.find(id) ?: return@forEach
                    if (entry.provider != "universal-marketplace" &&
                        installation.ready(entry) &&
                        featureSettings.isToolPluginEnabledForProfile(profileUid, id) &&
                        featureSettings.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forPackage(entry).id)
                    ) {
                        dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog.definitions(entry).filter { definition ->
                            featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.nativeOperation(id, definition.name.substringAfterLast("__"))) &&
                                (entry.provider != "openstreetmap" || (definition.name.substringAfterLast("__") !in installation.disabledOperations && dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceCatalog.validEndpoint(installation.endpoints[definition.name.substringAfterLast("__")].orEmpty())))
                        }.forEach { definition ->
                            val access = nativeMarketplaceRecoveryAccess(profileUid, platform, entry, definition.name.substringAfterLast("__"), installation, nativeMarketplaceRegistry, settingRepository)
                            val tool = if (pc != null && dev.chungjungsoo.gptmobile.data.marketplace.PublicCatalogAdapter.find(entry.provider) != null) {
                                PairedNativeRead(definition, entry, profileUid, nativeMarketplaceRegistry, pc, access)
                            } else {
                                NativeMarketplaceTool(entry, definition, nativeMarketplaceRegistry, nativeMarketplaceClient::fetch)
                            }
                            resolved += ResolvedAgentTool(
                                tool = tool,
                                connectionUid = id,
                                connectionName = entry.preset.name,
                                realToolName = definition.name.substringAfterLast("__"),
                                modelToolName = definition.name,
                                shareableReadOnly = true,
                                nativeMarketplace = true,
                                canReuseResult = access
                            )
                        }
                    }
                }
            }
        }
        return resolved
    }

    /** Catalog normalization has its own method instead of inflating the resolution coroutine. */
    private fun finalizeResolvedTools(
        resolved: List<ResolvedAgentTool>,
        profileUid: String,
        platform: PlatformV2?,
        featureSettings: AppFeatureSettings,
        bindings: List<AgentToolBindingWithConnection>,
        chatToolConfig: ChatMcpToolConfig?,
        freeProfile: Boolean,
        disableRemote: Boolean,
        disableLocal: Boolean,
        onConnectionError: (String) -> Unit,
        nativeGitHubAlternatives: List<ResolvedAgentTool> = emptyList(),
        chatId: Int? = null,
        consentPlatform: PlatformV2? = platform,
        personalContext: dev.chungjungsoo.gptmobile.data.permissions.PersonalDataContext? = null,
        nativeSerpApi: Set<String> = emptySet()
    ): List<ResolvedAgentTool> {
        fun implicitlyPublic(tool: ResolvedAgentTool): Boolean {
            if (tool.requiresPrivateServiceConsent) return false
            if (tool.nativeGitHub && tool.temporaryGitHub != null) return tool.temporaryGitHub.privateGrantId == null
            if (tool.nativeGitHub) return !tool.nativeGitHubAuthenticated
            if (tool.connectionUid == null) return !dev.chungjungsoo.gptmobile.data.permissions.FreeToolDataPolicy.requiresPersonalPermission(tool.realToolName)
            // A remote schema or a tool named "web_search" is not a public-data grant.
            return tool.isWebSearchEngine() &&
                bindings.any { binding ->
                    binding.binding.connectionUid == tool.connectionUid && binding.connection?.type in ToolConnectionType.WEB_SEARCH_TYPES
                }
        }
        val collisions = resolved.groupBy { it.modelToolName }.filterValues { group -> group.map { it.connectionUid to it.realToolName }.distinct().size > 1 }.keys
        if (collisions.isNotEmpty()) onConnectionError("Ambiguous tool aliases excluded: " + collisions.sorted().joinToString(", "))
        val callable = resolved.filterForToolPolicy("AMBIGUOUS_MODEL_ALIAS") { it.modelToolName !in collisions }.distinctBy { it.modelToolName }
        if (callable.isEmpty()) {
            val reason = when {
                platform == null -> "profile_missing"
                !platform.enabled -> "profile_disabled"
                chatToolConfig?.allToolsDisabled == true -> "chat_tools_disabled"
                disableRemote && disableLocal -> "profile_local_and_remote_tools_disabled"
                disableRemote -> "profile_remote_tools_disabled_or_no_local_tools_available"
                disableLocal -> "profile_local_tools_disabled_or_no_remote_tools_available"
                else -> "no_enabled_or_available_tools"
            }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "Tools",
                "TOOL_RESOLUTION_EMPTY · profileType=${platform?.compatibleType?.name ?: "UNKNOWN"} · reason=$reason · authorizedTools=0"
            )
        }
        val authorized = callable
            .filterForToolPolicy("PLUGIN_DISABLED") { tool ->
                if (tool.isWebSearchEngine() && !featureSettings.isToolPluginEnabled(ToolPluginId.WEB_ACCESS)) {
                    false
                } else if (tool.modelToolName in AmazonNativeTool.names + AmazonLocalTool.names) {
                    featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE)
                } else {
                    !tool.isAmazonProductTool() || featureSettings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_SEARCH)
                }
            }
            .filterForToolPolicy("FREE_PROFILE_CONSENT_REQUIRED") { tool ->
                val publicTool = implicitlyPublic(tool)
                !freeProfile ||
                    publicTool ||
                    consentPlatform != null &&
                    freeModelToolConsentStore?.isGranted(consentPlatform, tool.permissionId(), chatId) == true
            }
            .filterForToolPolicy("CHAT_TOOL_SELECTION") { tool ->
                if (chatToolConfig == null) {
                    true
                } else {
                    val candidateIds = listOfNotNull(
                        tool.connectionUid?.let { "$it:${tool.realToolName}" },
                        tool.modelToolName,
                        tool.realToolName,
                        tool.connectionUid,
                        // Turning off web search for a chat turns off its photos.
                        "web_search".takeIf { tool.isWebSearchEngine() || tool.connectionUid == null && tool.realToolName == ShowPhotosTool.NAME },
                        "github".takeIf { tool.nativeGitHub },
                        tool.connectionUid?.let { "$it:github" }.takeIf { tool.nativeGitHub }
                    )
                    val legacyIds = if (tool.connectionUid == "optional-openstreetmap") {
                        when (tool.realToolName) {
                            "geocode" -> listOf("optional-nominatim", "optional-nominatim:geocode", "places_nominatim__geocode")
                            "restrooms" -> listOf("optional-overpass", "optional-overpass:restrooms", "places_overpass__restrooms")
                            else -> emptyList()
                        }
                    } else {
                        emptyList()
                    }
                    chatToolConfig.isToolEnabled(candidateIds + legacyIds)
                }
            }
            .map { resolved ->
                // Native Amazon reads load their current settings and check live permissions themselves.
                if (resolved.modelToolName in AmazonNativeTool.names + AmazonLocalTool.names) return@map resolved
                val id = resolved.connectionUid?.let(ToolPluginId::connection) ?: when (resolved.realToolName) {
                    "current_date" -> ToolPluginId.CURRENT_DATE
                    "calculate_expression" -> ToolPluginId.CALCULATOR
                    "read_file_slice" -> ToolPluginId.READ_FILES
                    "read_url" -> ToolPluginId.READ_URL
                    "device_location" -> ToolPluginId.DEVICE_LOCATION
                    "web_search" -> ToolPluginId.WEB_SEARCH
                    "news" -> ToolPluginId.NEWS
                    "airbnb" -> ToolPluginId.AIRBNB
                    "github" -> ToolPluginId.GITHUB
                    else -> if (resolved.realToolName.startsWith("deep_research_")) ToolPluginId.DEEP_RESEARCH else ""
                }
                val fallback = when {
                    resolved.isWebSearchEngine() -> ToolPluginId.WEB_SEARCH
                    resolved.isAmazonProductTool() -> ToolPluginId.AMAZON_SEARCH
                    resolved.nativeGitHub -> ToolPluginId.GITHUB
                    else -> id
                }
                (featureSettings.pluginExecution[id] ?: featureSettings.pluginExecution[fallback])?.let { config -> resolved.copy(tool = ConfiguredPluginTool(resolved.tool, config)) } ?: resolved
            }
            .map { resolved ->
                if (resolved.nativeMarketplace) return@map resolved
                if (resolved.realToolName == BuiltInAgentTool.READ_URL && resolved.connectionUid == null) {
                    return@map resolved.withAdmissionGate { pluginMediaAllowed(profileUid, ToolPluginId.READ_URL) }
                }
                if (resolved.isWebSearchEngine()) {
                    val snapshot = bindings.filter { it.binding.connectionUid == resolved.connectionUid && it.binding.toolName == resolved.realToolName }
                    return@map resolved.withAdmissionGate {
                        val features = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, chatToolConfig?.github)
                        val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, features, chatToolConfig?.github) }
                        current != null &&
                            platform != null &&
                            dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current) &&
                            current.enabled &&
                            !current.disableAllTools &&
                            !current.disableRemoteTools &&
                            features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) &&
                            (
                                resolved.connectionUid == null &&
                                    features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.WEB_SEARCH) ||
                                    (
                                        snapshot.isNotEmpty() &&
                                            snapshot.all { pluginEnabledForBinding(features, profileUid, it) } &&
                                            recoveryBindingGrants(toolConnectionRepository.listBindingsWithConnections(profileUid).filter { it.binding.connectionUid == resolved.connectionUid && it.binding.toolName == resolved.realToolName }) == recoveryBindingGrants(snapshot) &&
                                            snapshot.all { it.connection?.type != ToolConnectionType.MCP || resolved.realToolName in it.connection?.approvedReadTools.orEmpty().lines().map(String::trim) }
                                        )
                                )
                    }
                }
                if (!resolved.isAmazonProductTool()) return@map resolved
                val plugin = if (resolved.modelToolName in AmazonNativeTool.names) ToolPluginId.AMAZON_FREE else ToolPluginId.AMAZON_SEARCH
                resolved.withAdmissionGate {
                    val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, settingRepository.getFeatureSettings(), chatToolConfig?.github) }
                    val features = settingRepository.getFeatureSettings()
                    current?.enabled == true &&
                        !current.disableAllTools &&
                        !current.disableRemoteTools &&
                        features.isToolPluginEnabledForProfile(profileUid, plugin) &&
                        (resolved.connectionUid == null || features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(resolved.connectionUid)))
                }
            }
            .map { resolved ->
                val connection = resolved.connectionUid ?: return@map resolved
                if (connection == "optional-universal-marketplace" || resolved.nativeGitHub || resolved.nativeMarketplace) return@map resolved
                // Native SerpApi is granted through the Amazon profile choice, never an MCP binding.
                // Its own gate checks the exact saved connection and credential on every admission.
                if (connection in nativeSerpApi && resolved.realToolName in setOf(AmazonSearchTool.SEARCH, AmazonSearchTool.GET_PRODUCTS)) {
                    return@map resolved.withAdmissionGate {
                        val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                        current != null && platform != null && dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current)
                    }
                }
                val admittedBindings = bindings.filter { it.binding.connectionUid == connection }.let { rows -> rows.filter { it.binding.toolName in setOf(resolved.realToolName, "*") }.ifEmpty { rows } }
                val admittedNames = admittedBindings.map { it.binding.toolName }.toSet()
                resolved.withAdmissionGate {
                    val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, settingRepository.getFeatureSettings(), chatToolConfig?.github) }
                    current != null &&
                        platform != null &&
                        dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current) &&
                        current?.enabled == true &&
                        admittedBindings.isNotEmpty() &&
                        recoveryBindingGrants(toolConnectionRepository.listBindingsWithConnections(profileUid).filter { it.binding.connectionUid == connection && it.binding.toolName in admittedNames }) == recoveryBindingGrants(admittedBindings) &&
                        settingRepository.getFeatureSettings().isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(connection))
                }
            }
            .map { resolved ->
                if (!freeProfile ||
                    platform == null ||
                    consentPlatform == null ||
                    implicitlyPublic(resolved)
                ) {
                    return@map resolved
                }
                val id = resolved.permissionId()
                val permitted: suspend () -> Boolean = {
                    val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, settingRepository.getFeatureSettings(), chatToolConfig?.github) }
                    current != null &&
                        current.enabled &&
                        dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(platform, current) &&
                        freeModelToolConsentStore?.isGranted(current.copy(model = consentPlatform.model), id, chatId) == true
                }
                resolved.withAdmissionGate(permitted).copy(
                    tool = dev.chungjungsoo.gptmobile.data.permissions.PersonalDataGuardedTool(resolved.tool, permitted, grantLookup = { freeModelToolConsentStore?.grantFor(consentPlatform, id, chatId) })
                )
            }
            .mapNotNull { resolved ->
                if (consentPlatform == null) return@mapNotNull resolved
                val id = resolved.permissionId()
                val control = resolved.realToolName in setOf("delegate_to_model", "read_recovery_context", "discover_tools")
                val personal = !control && !implicitlyPublic(resolved)
                val external = resolved.externalServiceId() != null
                val rejection = if (external) personalContext?.externalToolRejection(consentPlatform, id) else null
                if (rejection != null) {
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "TOOL_AUTHORIZATION_HIDDEN · tool=${resolved.modelToolName} · reason=${rejection.code} · state=PRECHECK_REJECTED · dispatched=false")
                    onConnectionError("${resolved.modelToolName}: ${rejection.message.orEmpty()}")
                    if (chatToolConfig?.github != null && (resolved.nativeGitHub || resolved.connectionUid == chatToolConfig.github.connectionUid)) throw rejection
                    return@mapNotNull null
                }
                resolved.withAdmissionGate { !external || personalContext?.externalToolRejection(consentPlatform, id) == null }.copy(
                    tool = dev.chungjungsoo.gptmobile.data.permissions.ProvenanceGuardedTool(resolved.tool, consentPlatform, id, personal, external) { freeModelToolConsentStore?.grantFor(consentPlatform, id, chatId) }
                )
            }
            .map { resolved -> if (statistics == null) resolved else resolved.copy(tool = observedChild(resolved.tool, resolved.realToolName, resolved.connectionUid)) }
            .sortedBy { it.modelToolName }
        return GitHubProviderPolicy.select(authorized, nativeGitHubAlternatives, bindings.mapNotNull { it.connection }.distinctBy { it.connectionUid }, githubMode = chatToolConfig?.github != null)
    }

    /** Old saved histories have no labels. Derive conservative categories from their actual tool bindings. */
    internal suspend fun retainedPersonalDataSources(sources: List<dev.chungjungsoo.gptmobile.data.permissions.PersonalDataToolSource>, chatId: Int): List<dev.chungjungsoo.gptmobile.data.permissions.PersonalDataProvenance> {
        check(sources.size <= 2048) { "PERSONAL_DATA_SCOPE_TOO_LARGE: Review a smaller saved conversation before sharing it." }
        val bindings = sources.filter { it.connectionUid != null }.map { it.profileUid }.distinct().associateWith { toolConnectionRepository.listBindingsWithConnections(it) }
        return sources.mapNotNull { source ->
            val id = source.connectionUid?.let { "$it:${source.toolName}" } ?: source.toolName
            val control = source.toolName in setOf("delegate_to_model", "read_recovery_context", "discover_tools")
            val public = if (source.connectionUid == null) !dev.chungjungsoo.gptmobile.data.permissions.FreeToolDataPolicy.requiresPersonalPermission(source.toolName) else bindings[source.profileUid].orEmpty().any { it.binding.connectionUid == source.connectionUid && it.connection?.type in ToolConnectionType.WEB_SEARCH_TYPES }
            if (control || public) return@mapNotNull null
            dev.chungjungsoo.gptmobile.data.permissions.PersonalDataProvenance(sourceToolId = id, sourceProfileUid = source.profileUid, sourceRef = dev.chungjungsoo.gptmobile.data.research.researchHash("legacy:$chatId:${source.profileUid}:$id"), categories = setOf(dev.chungjungsoo.gptmobile.data.permissions.personalDataCategory(id)), retentionChatId = chatId)
        }
    }

    private fun observedChild(tool: AgentTool, name: String = tool.definition.name, connection: String? = null): AgentTool =
        if (statistics == null) tool else dev.chungjungsoo.gptmobile.data.telemetry.tool.ObservedTool(tool, dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity.of(name, connection))

    private fun observedUi(tool: AgentTool, profile: String, connection: String? = null): AgentTool =
        dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget(
            dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits(),
            statistics = statistics,
            statisticsProfile = profile,
            statisticsRoot = java.util.UUID.randomUUID().toString()
        ).bind(tool, statisticsIdentity = dev.chungjungsoo.gptmobile.data.telemetry.tool.ToolIdentity.of(tool.definition.name, connection))

    private fun pluginEnabledForBinding(
        settings: AppFeatureSettings,
        profileUid: String,
        binding: AgentToolBindingWithConnection
    ): Boolean {
        val connection = binding.connection
        if (connection != null && !settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(connection.connectionUid))) {
            return false
        }
        if (connection != null && !settings.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forConnection(connection).id)) return false
        if (connection != null && !settings.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) && ToolServiceCatalog.isWebConnection(connection)) return false
        if (connection?.type == ToolConnectionType.MCP) return true
        return when (connection?.type) {
            ToolConnectionType.AMAZON_SERPAPI -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_SEARCH)
            ToolConnectionType.GITHUB -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.GITHUB)
            ToolConnectionType.FIRECRAWL,
            ToolConnectionType.PERPLEXITY,
            ToolConnectionType.EXA,
            ToolConnectionType.BRAVE -> true
            else -> when (binding.binding.toolName) {
                BuiltInAgentTool.CURRENT_DATE -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.CURRENT_DATE)
                BuiltInAgentTool.CALCULATE_EXPRESSION -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.CALCULATOR)
                BuiltInAgentTool.READ_FILE_SLICE -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.READ_FILES)
                BuiltInAgentTool.READ_URL -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.READ_URL)
                BuiltInAgentTool.DEVICE_LOCATION -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.DEVICE_LOCATION)
                BuiltInAgentTool.GITHUB -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.GITHUB)
                WEB_SEARCH_TOOL -> settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.WEB_SEARCH)
                else -> true
            }
        }
    }

    private suspend fun resolveBinding(binding: AgentToolBindingWithConnection, featureSettings: AppFeatureSettings, profileUid: String, userMessage: MessageV2?): ResolvedAgentTool? = when (binding.binding.toolName) {
        WEB_SEARCH_TOOL -> resolveWebSearch(binding.connection, safeSearch = (featureSettings.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch)?.copy(
            canReuseResult = {
                val connection = binding.connection
                val current = settingRepository.getFeatureSettings()
                // A connected provider has its own grant. The built-in search switch
                // neither admits this binding nor withdraws its saved results.
                connection != null &&
                    pluginEnabledForBinding(current, profileUid, binding) &&
                    toolConnectionRepository.listBindingsWithConnections(profileUid).any { it.binding == binding.binding && it.connection == connection }
            },
            authorizationIdentity = binding.connection?.let { dev.chungjungsoo.gptmobile.data.research.researchHash("${it.connectionUid}:${it.updatedAt}:${it.type}:${binding.binding}") }
        )

        BuiltInAgentTool.READ_URL -> if (binding.binding.connectionUid == null) {
            ReadUrlTool(documentContext = documentContext).resolved(null, null, BuiltInAgentTool.READ_URL)
        } else {
            null
        }

        BuiltInAgentTool.READ_FILE_SLICE -> if (binding.binding.connectionUid == null) {
            ReadFileSliceTool().resolved(null, null, BuiltInAgentTool.READ_FILE_SLICE)
        } else {
            null
        }

        BuiltInAgentTool.DEVICE_LOCATION -> if (binding.binding.connectionUid == null) {
            deviceLocationTool.resolved(null, null, BuiltInAgentTool.DEVICE_LOCATION)
        } else {
            null
        }

        BuiltInAgentTool.CALCULATE_EXPRESSION -> if (binding.binding.connectionUid == null) {
            CalculatorTool(featureSettings.pluginExecution[ToolPluginId.CALCULATOR]?.decimalPlaces ?: 8, userMessage?.content.orEmpty()).resolved(null, null, BuiltInAgentTool.CALCULATE_EXPRESSION)
        } else {
            null
        }

        BuiltInAgentTool.GITHUB -> resolveGitHub(binding.connection, profileUid, userMessage)

        else -> null
    }

    private fun resolveAmazonFree(profileUid: String, chatId: Int?, marketplace: String): List<ResolvedAgentTool> {
        val provider = requireNotNull(amazonFreeProvider)
        val permissions = combine(settingRepository.observeFeatureSettings(), settingRepository.observePlatformV2ByUid(profileUid)) { features, profile ->
            profile?.enabled == true &&
                !profile.disableAllTools &&
                !profile.disableRemoteTools &&
                features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE)
        }.distinctUntilChanged()
        return listOf(false, true).map { details ->
            AmazonNativeTool(
                provider,
                details,
                settings = { settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.AMAZON_FREE] ?: PluginExecutionSettings() },
                isAllowed = {
                    val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                    current?.enabled == true &&
                        !current.disableAllTools &&
                        !current.disableRemoteTools &&
                        settingRepository.getFeatureSettings().isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE)
                },
                permissionChanges = permissions,
                configuredMarketplace = marketplace,
                onFetched = if (amazonHistory != null && chatId != null) {
                    { requestId, market, fetched ->
                        amazonHistory.record(profileUid, requestId, fetched, {
                            val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                            current?.enabled == true && !current.disableAllTools && !current.disableRemoteTools && settingRepository.getFeatureSettings().isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_FREE)
                        }, chatId, market)
                    }
                } else {
                    null
                }
            ).resolved(null, "Amazon · Free", if (details) AmazonSearchTool.GET_PRODUCTS else AmazonSearchTool.SEARCH)
                // Shared turn caches must recheck every consumer's live profile grant before reuse.
                .copy(shareableReadOnly = false)
        }
    }

    internal suspend fun gatewayPhotoSession(
        profile: PlatformV2,
        features: AppFeatureSettings
    ) = gatewayWebClient?.connect(profile, features)

    internal fun freePhotoTransport(storageChat: Int?, permitted: suspend () -> Boolean) =
        dev.chungjungsoo.gptmobile.data.photos.FreePhotoTransport(networkClient, storageChat, permitted)

    /** Temporary chats leave nothing on the phone, so their photos stay in memory. */
    internal suspend fun photoStorageChat(chatId: Int): Int? = chatId.takeIf { it > 0 && factVault?.scopeForChat(it)?.isTemporary == false }

    suspend fun pluginMediaAllowed(profileUid: String?, serviceId: String): Boolean {
        val profile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid } ?: return false
        return profile.enabled &&
            !profile.disableAllTools &&
            !profile.disableRemoteTools &&
            settingRepository.getFeatureSettings().isToolPluginEnabledForProfile(profile.uid, serviceId)
    }

    private fun nativeAirbnb(profileUid: String): AirbnbNativeTool = AirbnbNativeTool(
        requireNotNull(publicAirbnb),
        { pluginMediaAllowed(profileUid, ToolPluginId.AIRBNB) },
        { query ->
            val searchSafety = (settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
            val tool = observedChild(WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = searchSafety), networkClient))
            val arguments = kotlinx.serialization.json.buildJsonObject {
                put("query", kotlinx.serialization.json.JsonPrimitive(query))
                put("maxResults", kotlinx.serialization.json.JsonPrimitive(10))
            }
            (tool.execute("airbnb-index-${java.util.UUID.randomUUID()}", arguments).content as? ToolResultContent.Json)?.value as? JsonObject
        }
    )

    suspend fun airbnbListingDetails(profileUid: String, listing: dev.chungjungsoo.gptmobile.data.airbnb.AirbnbListing): dev.chungjungsoo.gptmobile.data.airbnb.AirbnbListing? {
        if (!pluginMediaAllowed(profileUid, ToolPluginId.AIRBNB)) return null
        if (publicAirbnb != null) {
            val arguments = kotlinx.serialization.json.buildJsonObject {
                put("action", kotlinx.serialization.json.JsonPrimitive("details"))
                put("id", kotlinx.serialization.json.JsonPrimitive(listing.id))
                listing.checkin?.let { put("checkin", kotlinx.serialization.json.JsonPrimitive(it)) }
                listing.checkout?.let { put("checkout", kotlinx.serialization.json.JsonPrimitive(it)) }
                listing.adults?.let { put("adults", kotlinx.serialization.json.JsonPrimitive(it)) }
                listing.children?.let { put("children", kotlinx.serialization.json.JsonPrimitive(it)) }
                listing.infants?.let { put("infants", kotlinx.serialization.json.JsonPrimitive(it)) }
                listing.pets?.let { put("pets", kotlinx.serialization.json.JsonPrimitive(it)) }
            }
            val result = observedUi(nativeAirbnb(profileUid), profileUid).execute("airbnb-details-${java.util.UUID.randomUUID()}", arguments)
            val payload = (result.content as? ToolResultContent.Json)?.value
            if (!result.isError && payload != null && pluginMediaAllowed(profileUid, ToolPluginId.AIRBNB)) {
                dev.chungjungsoo.gptmobile.data.airbnb.AirbnbListings.normalize(payload, arguments).firstOrNull { it.id == listing.id }?.let { return it }
            }
        }
        val features = settingRepository.getFeatureSettings()
        if (!features.remoteMcpConnections) return null
        val bindings = toolConnectionRepository.listBindingsWithConnections(profileUid)
            .filter { it.connection?.type == ToolConnectionType.MCP && it.connection?.let(ToolServiceCatalog::forConnection)?.id == ToolPluginId.AIRBNB }
            .filter { pluginEnabledForBinding(features, profileUid, it) }
            .groupBy { requireNotNull(it.connection).connectionUid }
        val available = bindings.values.flatMap { group ->
            try {
                resolveMcpTools(requireNotNull(group.first().connection), group, features, profileUid)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }
        val tool = available.firstOrNull { resolved ->
            val name = resolved.realToolName.lowercase(java.util.Locale.ROOT)
            name.contains("listing") &&
                (name.contains("detail") || name.startsWith("get_"))
        }?.tool ?: return null
        val fields = (tool.definition.inputSchema["properties"] as? JsonObject).orEmpty()
        val idKey = listOf("id", "listing_id", "listingId").firstOrNull { it in fields } ?: return null
        val arguments = kotlinx.serialization.json.buildJsonObject {
            put(idKey, kotlinx.serialization.json.JsonPrimitive(listing.id))
            listing.checkin?.let { if ("checkin" in fields) put("checkin", kotlinx.serialization.json.JsonPrimitive(it)) }
            listing.checkout?.let { if ("checkout" in fields) put("checkout", kotlinx.serialization.json.JsonPrimitive(it)) }
            listing.adults?.let { if ("adults" in fields) put("adults", kotlinx.serialization.json.JsonPrimitive(it)) }
            listing.children?.let { if ("children" in fields) put("children", kotlinx.serialization.json.JsonPrimitive(it)) }
            listing.infants?.let { if ("infants" in fields) put("infants", kotlinx.serialization.json.JsonPrimitive(it)) }
            listing.pets?.let { if ("pets" in fields) put("pets", kotlinx.serialization.json.JsonPrimitive(it)) }
        }
        val result = observedUi(tool, profileUid).execute("airbnb-details-${java.util.UUID.randomUUID()}", arguments)
        if (result.isError || !pluginMediaAllowed(profileUid, ToolPluginId.AIRBNB)) return null
        val payload = (result.content as? ToolResultContent.Json)?.value ?: return null
        return dev.chungjungsoo.gptmobile.data.airbnb.AirbnbListings.normalize(payload, arguments).firstOrNull { it.id == listing.id }
    }

    /** An explicit one-request UI action, independent of AI-profile assignment. */
    suspend fun testAmazonFreeSearch(): AgentToolResult {
        val tool = AmazonNativeTool(
            requireNotNull(amazonFreeProvider),
            false,
            settings = { settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.AMAZON_FREE] ?: PluginExecutionSettings() },
            isAllowed = { settingRepository.getFeatureSettings().isToolPluginEnabled(ToolPluginId.AMAZON_FREE) },
            permissionChanges = settingRepository.observeFeatureSettings().map { it.isToolPluginEnabled(ToolPluginId.AMAZON_FREE) }
        )
        return observedUi(tool, "settings").execute(
            java.util.UUID.randomUUID().toString(),
            kotlinx.serialization.json.buildJsonObject {
                put("query", kotlinx.serialization.json.JsonPrimitive("headphones"))
                put("maxResults", kotlinx.serialization.json.JsonPrimitive(1))
            }
        )
    }

    private suspend fun amazonToken(connection: ToolConnection): String = try {
        connection.secretRef?.let { secretVault.read(it) }?.let { bytes ->
            try {
                bytes.decodeToString().trim()
            } finally {
                bytes.fill(0)
            }
        }.orEmpty()
    } catch (_: dev.chungjungsoo.gptmobile.data.security.SecretVaultException) {
        // A restored connection may retain its reference after the device has lost the key.
        ""
    }

    private suspend fun resolveAmazon(connection: ToolConnection, features: AppFeatureSettings): List<ResolvedAgentTool> {
        val token = amazonToken(connection)
        if (token.isBlank()) return emptyList()
        val client = SerpApiAmazonClient(networkClient, token)
        val settings = features.pluginExecution[ToolPluginId.connection(connection.connectionUid)]
            ?: features.pluginExecution[ToolPluginId.AMAZON_SEARCH] ?: PluginExecutionSettings()
        return listOf(false, true).map { details ->
            val name = if (details) AmazonSearchTool.GET_PRODUCTS else AmazonSearchTool.SEARCH
            AmazonSearchTool(client::fetch, settings, details, "${name}__${connection.alias}")
                .resolved(connection.connectionUid, connection.name, name)
                .withAdmissionGate {
                    toolConnectionRepository.getConnection(connection.connectionUid) == connection && amazonToken(connection) == token
                }
        }
    }

    /** A product-card click spends at most one configured SerpApi detail request, without MCP discovery. */
    suspend fun amazonProductDetails(profileUid: String, marketplace: String, asin: String): JsonObject? {
        suspend fun allowed(connection: ToolConnection): Boolean {
            val profile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
            val features = settingRepository.getFeatureSettings()
            return profile?.enabled == true &&
                !profile.disableAllTools &&
                !profile.disableRemoteTools &&
                features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.AMAZON_SEARCH) &&
                features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(connection.connectionUid)) &&
                features.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forConnection(connection).id)
        }
        val connection = toolConnectionRepository.listConnections().firstOrNull { it.type == ToolConnectionType.AMAZON_SERPAPI && allowed(it) } ?: return null
        val tool = resolveAmazon(connection, settingRepository.getFeatureSettings()).firstOrNull { it.realToolName == AmazonSearchTool.GET_PRODUCTS }?.tool ?: return null
        val result = observedUi(tool, profileUid, connection.connectionUid).execute(
            "amazon-product-card-${java.util.UUID.randomUUID()}",
            kotlinx.serialization.json.buildJsonObject {
                put("marketplace", kotlinx.serialization.json.JsonPrimitive(marketplace))
                put("asins", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(asin))))
            }
        )
        if (result.isError || !allowed(connection)) return null
        val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        return (payload["products"] as? kotlinx.serialization.json.JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull()
    }

    /** Explicit settings test only: it spends one search request and never runs during discovery. */
    suspend fun testAmazonConnection(connection: ToolConnection): AgentToolResult {
        require(connection.type == ToolConnectionType.AMAZON_SERPAPI)
        val tool = resolveAmazon(connection, settingRepository.getFeatureSettings()).firstOrNull()?.tool
            ?: return AgentToolResult("settings", ToolResultContent.Text("Add a SerpApi key or use free Amazon search."), true)
        return observedUi(tool, "settings", connection.connectionUid).execute(
            java.util.UUID.randomUUID().toString(),
            kotlinx.serialization.json.buildJsonObject {
                put("query", kotlinx.serialization.json.JsonPrimitive("headphones"))
                put("maxResults", kotlinx.serialization.json.JsonPrimitive(1))
            }
        )
    }

    private fun expandNativeGitHubTools(tools: List<ResolvedAgentTool>, nativeStatus: suspend (ResolvedAgentTool, String, String) -> AgentToolResult): List<ResolvedAgentTool> = tools.flatMap { base ->
        val github = base.tool as? GitHubTool
        if (github == null) {
            listOf(base)
        } else {
            val operations = github.operations()
            val nativeName = operations.first { it.operation == "github_context" }.definition.name
            listOf(base) + operations.map { operation ->
                base.copy(tool = operation, realToolName = operation.operation, modelToolName = operation.definition.name, shareableReadOnly = operation.operation in setOf("github_read", "github_search"), canExecuteArguments = base.canExecuteArguments.takeIf { operation.operation == "github_pr" && operation.definition.name.substringBefore("__") == "github_pr" })
            } + listOfNotNull(
                github.workspaceTool()?.let { workspace ->
                    base.copy(tool = workspace, realToolName = "repository_workspace", modelToolName = workspace.definition.name, shareableReadOnly = false, nativeGitHub = true, canExecuteArguments = null)
                },
                github.graphTool { callId -> nativeStatus(base, nativeName, callId) }?.let { graph ->
                    base.copy(tool = graph, realToolName = "repository_graph", modelToolName = graph.definition.name, shareableReadOnly = false, nativeGitHub = true, canExecuteArguments = null)
                }
            )
        }
    }

    private suspend fun executeNativeGraphStatus(base: ResolvedAgentTool, nativeName: String, callId: String, candidates: List<ResolvedAgentTool>): AgentToolResult {
        val native = candidates.singleOrNull { it.connectionUid == base.connectionUid && it.modelToolName == nativeName }
            ?: return GitHubGraphStatusFallback.denied(callId)
        val runId = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId
            ?: return GitHubGraphStatusFallback.denied(callId)
        val connection = native.connectionUid ?: return GitHubGraphStatusFallback.denied(callId)
        val approvals = toolApprovals ?: return GitHubGraphStatusFallback.denied(callId)
        return GitHubGraphStatusFallback(
            nativeStatus = native.tool,
            canExecute = { native.canReuseResult?.invoke() == true },
            authorize = { id, args -> approvals.authorizeOrThrow(connection, runId, id, native.realToolName, args, native.tool.definition.inputSchema) },
            finished = { id, success -> approvals.finish(runId, id, success) }
        ).execute(callId)
    }

    /** A local identity hint can deny an expired run. Live tool resolution owns dispatch authorization. */
    internal suspend fun savedGitHubAccountScope(connectionUid: String): String? = try {
        gitHubPublicAuth?.durableIdentity(connectionUid)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalArgumentException) {
        null
    }

    private suspend fun resolveTemporaryGitHub(
        connection: ToolConnection,
        profile: PlatformV2,
        destination: PlatformV2,
        chatId: Int?,
        workspace: GitHubConversationContext?
    ): List<ResolvedAgentTool> {
        val auth = gitHubPublicAuth ?: return emptyList()
        val uid = connection.connectionUid
        if (!profile.enabled || !auth.canAuthorize(connection) || connection.secretRef == null) return emptyList()
        if (workspace != null && (workspace.connectionUid != uid || !workspace.toolsAutomaticallyAllowed)) return emptyList()
        val repository = workspace?.repository ?: gitHubWorkspaceStore?.get(uid) ?: return emptyList()
        val identity = try {
            auth.durableIdentity(uid)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return emptyList()
        }
        val privateGrant = workspace?.takeIf {
            it.mainProfileUid == destination.uid &&
                chatId != null &&
                chatId > 0 &&
                dev.chungjungsoo.gptmobile.data.permissions.ProviderPrivacyPolicy.forProfile(destination)?.personalDataAllowed == true
        }?.let { freeModelToolConsentStore?.grantFor(destination, FreeGitHubAccess.grantId(it), chatId) }
            ?.takeIf { it.chatId == chatId && it.downstreamRecipients == setOf("tool-service:${it.toolId}") }
        val scope = TemporaryGitHubAccess(privateGrant?.toolId)
        val isolatedIdentity = GitHubRepositoryStateStore.digest(
            "temporary-read-v1|$identity|${repository.fullName}|${destination.uid}|${destination.model}|${privateGrant?.issuedAt ?: "public"}"
        )
        suspend fun admitted(): Boolean {
            val settings = settingRepository.getFeatureSettings()
            val live = GitHubChatPolicy.features(settings, profile.uid, workspace)
            val current = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == profile.uid } ?: return false
            if (!current.enabled ||
                current.disableAllTools ||
                current.disableRemoteTools ||
                !dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(profile, current) ||
                !live.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.GITHUB) ||
                !live.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.connection(uid)) ||
                dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
            ) {
                return false
            }
            if (workspace == null) {
                if (gitHubWorkspaceStore?.get(uid) != repository) return false
            } else {
                val bound = chatId?.let { settings.conversationGitHub[it] } ?: return false
                if (!bound.sameWorkspace(workspace) || !bound.toolsAutomaticallyAllowed) return false
            }
            if (privateGrant != null && freeModelToolConsentStore?.grantFor(destination, privateGrant.toolId, chatId) != privateGrant) return false
            val selected = toolConnectionRepository.getConnection(uid) ?: return false
            return selected.copy(updatedAt = connection.updatedAt, createdAt = connection.createdAt) == connection &&
                auth.canAuthorize(selected) &&
                auth.durableIdentity(uid) == identity
        }
        return TemporaryGitHubTool.operations.map { operation ->
            val tool = TemporaryGitHubTool(operation, connection.alias, repository, privateGrant != null) { arguments ->
                check(admitted())
                auth.temporaryRead(connection, identity, arguments).also { check(admitted()) }
            }
            ResolvedAgentTool(
                tool, uid, connection.name, operation, tool.definition.name,
                canReuseResult = ::admitted,
                nativeGitHub = true,
                nativeGitHubAuthenticated = true,
                authorizationIdentity = isolatedIdentity,
                gitHubPlanningContext = dev.chungjungsoo.gptmobile.data.github.GitHubPlanningContext(uid, "__${connection.alias}", repository),
                operationEffect = dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY,
                temporaryGitHub = scope
            )
        }
    }

    private suspend fun resolveGitHub(connection: ToolConnection?, profileUid: String, userMessage: MessageV2?, workspaceContext: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext? = null, requestedModel: String? = null): ResolvedAgentTool {
        val actualConnection = connection
        var authorizationFailed = false
        var refreshedToken: String? = null
        if (actualConnection?.secretRef != null && gitHubPublicAuth != null) {
            try {
                refreshedToken = gitHubPublicAuth.accessToken(actualConnection)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                authorizationFailed = true
            }
        }
        val token = refreshedToken ?: actualConnection?.secretRef?.let { secretRef ->
            secretVault.read(secretRef)?.let { bytes ->
                try {
                    String(bytes, StandardCharsets.UTF_8).trim()
                } finally {
                    bytes.fill(0)
                }
            }
        }.orEmpty()

        val durableIdentity = if (!authorizationFailed && actualConnection != null && gitHubPublicAuth != null && token.isNotBlank()) {
            gitHubPublicAuth.durableIdentity(actualConnection.connectionUid)
        } else {
            dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(token)
        }
        val features = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext)
        val approvalProfile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
        val engineeringPrepare: (suspend (String, JsonObject) -> JsonObject)? = if (actualConnection != null && engineeringController != null) {
            { root, args ->
                require(userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary != true } != false) {
                    "Engineering review stores the exact patch. Use a saved conversation or open GitHub review explicitly."
                }
                val engineeringTaskId = engineeringController.prepareFromTool(actualConnection.connectionUid, root, args.toString())
                val stagedRun = engineeringController.run(engineeringTaskId)
                val branch = (args["branch"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                val expectedHead = (args["expected_head_sha"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                var approvalBindingDigest: String? = null
                var exactFixtureApproved = false
                var fixtureApprovalSource: kotlinx.serialization.json.JsonElement? = null
                if (workspaceContext != null && gitHubRepositoryState != null && userMessage != null) {
                    val fixtureConsent = if (!authorizationFailed && gitHubPublicAuth != null && gitHubDecisions != null && stagedRun != null && expectedHead != null) {
                        val authority = dev.chungjungsoo.gptmobile.data.github.GitHubFixturePatchConsent.Authority(
                            workspaceContext,
                            userMessage.chatId,
                            userMessage.id,
                            features.conversationIdentities[userMessage.chatId].orEmpty(),
                            durableIdentity,
                            dev.chungjungsoo.gptmobile.data.github.GitHubAuthorizationIdentity.permission(actualConnection.authType, actualConnection.toolPolicy, actualConnection.approvedReadTools, actualConnection.endpointUrl),
                            dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(userMessage.content)
                        )
                        val patch = dev.chungjungsoo.gptmobile.data.github.GitHubFixturePatchConsent.Patch(
                            engineeringTaskId,
                            branch,
                            expectedHead,
                            stagedRun.patchDigest,
                            stagedRun.policyBranch,
                            stagedRun.commitMessage,
                            GitHubEngineeringAuthorization.files(stagedRun.patchJson)
                        )
                        dev.chungjungsoo.gptmobile.data.github.GitHubFixturePatchConsent.capture(gitHubRepositoryState, gitHubDecisions, authority, patch)
                            ?: if (features.githubDecisionMode(userMessage.chatId, workspaceContext) == GitHubDecisionMode.AUTO_APPROVE) {
                                dev.chungjungsoo.gptmobile.data.github.GitHubFixturePatchConsent.captureAutomatic(gitHubRepositoryState, gitHubDecisions, authority, patch, userMessage.content)
                            } else {
                                null
                            }
                    } else {
                        null
                    }
                    approvalBindingDigest = dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.bind(
                        gitHubRepositoryState,
                        engineeringTaskId,
                        workspaceContext,
                        branch,
                        userMessage.chatId,
                        userMessage.id,
                        requestedModel ?: approvalProfile?.model.orEmpty(),
                        approvalProfile?.let { dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.profileContract(it.compatibleType.name, it.apiUrl, it.providerConnectionUid, it.reasoning) }.orEmpty(),
                        expectedHead,
                        stagedRun?.patchDigest,
                        requireSameSource = true,
                        integrationTestMode = dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationTestMode.newlyAccepted(userMessage.content),
                        integrationPaginationMode = dev.chungjungsoo.gptmobile.data.github.GitHubChecklistScope.newlyAcceptedPagination(userMessage.content),
                        fixturePatchConsent = fixtureConsent
                    )
                    // Existing cards never inherit newly supplied consent. Only the native binding that
                    // retained this exact grant can advertise that another user decision is unnecessary.
                    exactFixtureApproved = fixtureConsent != null &&
                        dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.fixturePatchConsent(gitHubRepositoryState, engineeringTaskId) == fixtureConsent
                    if (exactFixtureApproved) fixtureApprovalSource = fixtureConsent?.get("approval_source")
                    dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.recordEvent(
                        gitHubRepositoryState,
                        engineeringTaskId,
                        "approval_card_created",
                        kotlinx.serialization.json.buildJsonObject {
                            put("chat_id", userMessage.chatId)
                            put("branch", branch)
                            expectedHead?.let { put("expected_head_sha", it) }
                            stagedRun?.patchDigest?.let { put("patch_digest", it) }
                            put(
                                "risk",
                                if (exactFixtureApproved) {
                                    "EXACT_FIXTURE_CONSENT_PENDING_NATIVE_REVALIDATION"
                                } else if (stagedRun?.patchDigest.isNullOrBlank()) {
                                    "PATCH_DIGEST_UNAVAILABLE"
                                } else {
                                    "REVIEW_REQUIRED_NO_REMOTE_WRITE"
                                }
                            )
                        }
                    )
                    engineeringController.scheduleApprovalRecovery(engineeringTaskId)
                }
                userMessage?.takeIf { !exactFixtureApproved && it.chatId > 0 && it.id > 0 }?.let {
                    gitHubDecisionNotifications?.prompt(
                        "github-approval-$engineeringTaskId",
                        it.chatId,
                        it.id,
                        "Your repository changes are ready for review and approval.",
                        title = "Review proposed changes",
                        action = "Review changes"
                    )
                }
                kotlinx.serialization.json.buildJsonObject {
                    put("engineering_task_id", engineeringTaskId)
                    put("status", "AWAITING_APPROVAL")
                    put("committed", false)
                    put("card_id", "github-approval-$engineeringTaskId")
                    userMessage?.let {
                        put("chat_id", it.chatId)
                        put("source_message_id", it.id)
                    }
                    stagedRun?.patchDigest?.let { put("patch_digest", it) }
                    approvalBindingDigest?.let { put("approval_binding_sha256", it) }
                    put("user_input_required", !exactFixtureApproved)
                    if (exactFixtureApproved) {
                        put("approval_source", requireNotNull(fixtureApprovalSource))
                        put("fixture_consent_binding_sha256", requireNotNull(approvalBindingDigest))
                    }
                    args["branch"]?.let { put("branch", it) }
                    expectedHead?.let { put("expected_head_sha", it) }
                    put("next_action", if (exactFixtureApproved) dev.chungjungsoo.gptmobile.data.github.GitHubFixturePatchConsent.PENDING_MESSAGE else "The exact patch is awaiting native approval in the GitHub chat card. Stop polling or restating the plan. Approve & Commit resumes the chat automatically; no remote write has occurred.")
                }
            }
        } else {
            null
        }
        val credentialProvider: (suspend () -> String)? = if (!authorizationFailed && actualConnection != null && gitHubPublicAuth != null && token.isNotBlank()) {
            {
                val live = requireNotNull(toolConnectionRepository.getConnection(actualConnection.connectionUid)) { "GitHub connection removed" }
                check(live.type == actualConnection.type && live.authType == actualConnection.authType && live.endpointUrl == actualConnection.endpointUrl && live.toolPolicy == actualConnection.toolPolicy && live.approvedReadTools == actualConnection.approvedReadTools) { "GitHub permissions changed; resolve tools again" }
                val fresh = gitHubPublicAuth.accessToken(live)
                check(gitHubPublicAuth.durableIdentity(live.connectionUid) == durableIdentity) { "GitHub account changed" }
                fresh
            }
        } else {
            null
        }
        val selectedRepository = workspaceContext?.repository ?: actualConnection?.let { gitHubWorkspaceStore?.get(it.connectionUid) }
        val copilotOwner = features.githubProfileOverrides[profileUid]?.copilotExecutionOwner ?: dev.chungjungsoo.gptmobile.data.github.GitHubCopilotExecutionOwner.ANDROID_DIRECT
        val copilotGatewayUid = features.githubProfileOverrides[profileUid]?.engineeringGatewayProfileUid
        val copilotRoutingValid: suspend () -> Boolean = {
            val live = settingRepository.getFeatureSettings()
            val selected = live.githubProfileOverrides[profileUid]
            (selected?.copilotExecutionOwner ?: dev.chungjungsoo.gptmobile.data.github.GitHubCopilotExecutionOwner.ANDROID_DIRECT) == copilotOwner &&
                (copilotOwner != dev.chungjungsoo.gptmobile.data.github.GitHubCopilotExecutionOwner.GATEWAY || selected?.engineeringGatewayProfileUid == copilotGatewayUid) &&
                (userMessage == null || live.conversationIdentities[userMessage.chatId] == features.conversationIdentities[userMessage.chatId])
        }
        suspend fun verifyRepositoryRead(context: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext) {
            check(userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary != true } == true) { "Workspace tools require a persistent conversation." }
            check(!dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()) { "Privacy Mode prevents sharing Gateway workspace results." }
            if (dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy.supportsSavedJobs(approvalProfile)) return
            val origin = dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(actualConnection?.endpointUrl)
            val reader = dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient(
                credentialProvider?.invoke() ?: token,
                freshnessSeconds = 0,
                conditionalReads = false,
                persistentState = false,
                apiOrigins = origin
            )
            val result = reader.execute(
                "get_branch_head",
                buildJsonObject {
                    put("owner", context.owner)
                    put("repo", context.repo)
                    put("branch", context.ref)
                    put("refresh", true)
                }
            ) as? JsonObject
            val sha = ((result?.get("object") as? JsonObject)?.get("sha") as? kotlinx.serialization.json.JsonPrimitive)?.content
            require(sha.equals(context.commitSha, ignoreCase = true)) { "Refresh the selected GitHub revision before sharing graph results." }
        }
        suspend fun verifyGatewayGraphRead(context: dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext) {
            val liveFeatures = settingRepository.getFeatureSettings()
            val liveProfile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
            if (!dev.chungjungsoo.gptmobile.data.github.GatewayGraphSharing.allowed(approvalProfile, features.githubProfileOverrides[profileUid], context, requestedModel) ||
                !dev.chungjungsoo.gptmobile.data.github.GatewayGraphSharing.allowed(liveProfile, liveFeatures.githubProfileOverrides[profileUid], context, requestedModel)
            ) {
                throw dev.chungjungsoo.gptmobile.data.github.GatewayGraphAdmissionException("GRAPH_SOURCE_SHARING_REQUIRED", "Enable repository map sharing for this repository and the selected AI destination in GitHub settings.")
            }
            verifyRepositoryRead(context)
        }
        val workspacePreferences = features.githubProfileOverrides[profileUid]
        val checkConsent = workspacePreferences?.workspaceCheckConsent
        val checkAllowed = !authorizationFailed &&
            !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() &&
            checkConsent != null &&
            workspaceContext != null &&
            approvalProfile != null &&
            (requestedModel.isNullOrBlank() || requestedModel == approvalProfile.model) &&
            userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary != true } == true &&
            workspacePreferences?.engineeringGatewayProfileUid?.let { gateway ->
                checkConsent == dev.chungjungsoo.gptmobile.data.github.GatewayGraphSharing.key(approvalProfile, workspaceContext.connectionUid, workspaceContext.repository.fullName, gateway)
            } == true
        val workspaceQuery: (suspend (JsonObject) -> JsonObject)? = if (checkAllowed && repositoryGraphs != null && workspaceContext != null) {
            val query: suspend (JsonObject) -> JsonObject = { arguments ->
                verifyRepositoryRead(workspaceContext)
                val requestId = (arguments["request_id"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                val scoped = if (requestId != null) {
                    val id = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("${userMessage?.chatId}|$requestId")
                    JsonObject(arguments + ("request_id" to kotlinx.serialization.json.JsonPrimitive(id)))
                } else {
                    arguments
                }
                val result = repositoryGraphs.workspaceCheck(workspaceContext, scoped)
                verifyRepositoryRead(workspaceContext)
                if (requestId == null) result else JsonObject(result + ("request_id" to kotlinx.serialization.json.JsonPrimitive(requestId)))
            }
            try {
                query(buildJsonObject { put("action", "catalog") })
                query
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val tool = GitHubTool(
            apiToken = token,
            gatewayPublicationStore = gatewayPublicationStore,
            apiOrigins = dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(actualConnection?.endpointUrl),
            durableIdentity = durableIdentity,
            legacyCredentialIdentities = if (!authorizationFailed && actualConnection != null) gitHubPublicAuth?.legacyCredentialIdentities(actualConnection.connectionUid).orEmpty() else emptyList(),
            credentialProvider = credentialProvider,
            featureSettings = features,
            copilotSettings = { settingRepository.getFeatureSettings() },
            publicationAdmission = if (!copilotGatewayUid.isNullOrBlank()) {
                { scope, attempt ->
                    checkNotNull(repositoryTransfers) { "The configured engineering Gateway is unavailable." }
                        .acquirePublication(profileUid, copilotGatewayUid, scope, attempt)
                }
            } else {
                null
            },
            copilotOrchestrationOwner = copilotOwner.name,
            copilotRouteIdentity = if (copilotOwner == dev.chungjungsoo.gptmobile.data.github.GitHubCopilotExecutionOwner.GATEWAY) copilotGatewayUid.orEmpty() else actualConnection?.connectionUid.orEmpty(),
            copilotRoutingValid = copilotRoutingValid,
            copilotBackend = if (copilotOwner == dev.chungjungsoo.gptmobile.data.github.GitHubCopilotExecutionOwner.GATEWAY) {
                { action, args ->
                    check(actualConnection != null) { "Restore the selected GitHub workspace connection before submitting Gateway cloud work." }
                    check(!copilotGatewayUid.isNullOrBlank() && copilotGateway != null) { "Select and configure a standalone Gateway in GitHub settings before submitting cloud work." }
                    check(userMessage != null && userMessage.chatId > 0 && factVault?.scopeForChat(userMessage.chatId)?.isTemporary != true) { "Use a saved GitHub conversation for recoverable Gateway cloud tasks." }
                    val conversationIdentity = features.conversationIdentities[userMessage.chatId]
                    check(!conversationIdentity.isNullOrBlank()) { "Restore the saved conversation identity before reconnecting to Gateway cloud work." }
                    val scope = "${actualConnection.connectionUid}:$conversationIdentity"
                    copilotGateway.execute(profileUid, copilotGatewayUid, scope, action, args) {
                        dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.enabled(settingRepository.getFeatureSettings(), userMessage.chatId, workspaceContext)
                    }
                }
            } else {
                null
            },
            modelToolName = actualConnection?.let { "github__${it.alias}" } ?: BuiltInAgentTool.GITHUB,
            accountName = actualConnection?.name,
            repositoryContext = selectedRepository,
            taskRequest = userMessage?.content,
            connectionUid = actualConnection?.connectionUid.orEmpty(), conversationId = userMessage?.chatId?.toString().orEmpty(), taskId = userMessage?.let { "${it.chatId}:${it.id}" }.orEmpty(),
            persistentState = userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary != true } ?: true,
            stateStore = gitHubRepositoryState,
            repositoryGateway = if (!authorizationFailed &&
                actualConnection != null &&
                repositoryTransfers != null &&
                dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.fromEndpoint(actualConnection.endpointUrl) == dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins.GITHUB_COM &&
                features.githubProfileOverrides[profileUid]?.engineeringGatewayProfileUid != null &&
                userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary != true } == true
            ) {
                val gatewayUid = requireNotNull(features.githubProfileOverrides[profileUid]?.engineeringGatewayProfileUid)
                val scope = "$durableIdentity:${actualConnection.connectionUid}:${userMessage.chatId}"
                val transfer: suspend (JsonObject) -> JsonObject = { args -> repositoryTransfers.execute(profileUid, gatewayUid, scope, args) }
                transfer
            } else {
                null
            },
            engineeringPrepare = engineeringPrepare,
            engineeringStatus = if (actualConnection != null && engineeringController != null) {
                { root, taskId ->
                    engineeringController.approvalStatus(taskId, actualConnection.connectionUid, root)?.also { status ->
                        // Explicitly resuming an older saved approval restores its exact
                        // native card association. Existing bindings remain immutable.
                        if (status["state"] == kotlinx.serialization.json.JsonPrimitive("AWAITING_APPROVAL") && workspaceContext != null && gitHubRepositoryState != null && userMessage != null) {
                            val stagedRun = engineeringController.run(taskId)
                            val publicationIntent = status["publication_intent"] as? kotlinx.serialization.json.JsonObject
                            dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.bind(
                                gitHubRepositoryState,
                                taskId,
                                workspaceContext,
                                (status["branch"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty(),
                                userMessage.chatId,
                                userMessage.id,
                                requestedModel ?: approvalProfile?.model.orEmpty(),
                                approvalProfile?.let { dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding.profileContract(it.compatibleType.name, it.apiUrl, it.providerConnectionUid, it.reasoning) }.orEmpty(),
                                (publicationIntent?.get("expected_head_sha") as? kotlinx.serialization.json.JsonPrimitive)?.content,
                                stagedRun?.patchDigest
                            )
                            engineeringController.scheduleApprovalRecovery(taskId)
                        }
                    }
                }
            } else {
                null
            },
            repositoryScope = workspaceContext,
            credentialAdmissionFailed = authorizationFailed,
            workspaceQuery = workspaceQuery,
            graphDefaultSource = { currentScope ->
                val available = try {
                    if (authorizationFailed || repositoryGraphs == null) {
                        false
                    } else {
                        kotlinx.coroutines.withTimeoutOrNull(2000) {
                            verifyGatewayGraphRead(currentScope)
                            repositoryGraphs.readiness(currentScope) == null
                        } == true
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (available) "gateway" else "phone"
            },
            graphQuery = if (!authorizationFailed &&
                repositoryMaps != null &&
                actualConnection != null &&
                workspaceContext != null &&
                userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary != true } == true
            ) {
                { currentScope, args ->
                    val gateway = dev.chungjungsoo.gptmobile.data.github.RepositoryMapRepository.source(args) == dev.chungjungsoo.gptmobile.data.github.RepositoryMapRepository.GATEWAY
                    if (gateway) verifyGatewayGraphRead(currentScope)
                    repositoryMaps.execute(currentScope, args).also { if (gateway) verifyGatewayGraphRead(currentScope) }
                }
            } else {
                null
            },
            watchChecks = if (actualConnection != null && userMessage != null && gitHubCheckWatches != null) {
                { args -> gitHubCheckWatches.subscribe(actualConnection.connectionUid, profileUid, userMessage.chatId, args) }
            } else {
                null
            }
        )
        val planningContext = tool.planningContext()
        val admittedProfile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, features, workspaceContext) }
        // resolved() normally wraps telemetry immediately; this backend must stay
        // concrete until its compact operations have been expanded above.
        val nativeAdmission: suspend () -> Boolean = {
            val live = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext)
            val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, live, workspaceContext) }
            val currentConnection = actualConnection?.let { toolConnectionRepository.getConnection(it.connectionUid) }
            val credentialUnchanged = if (actualConnection == null) {
                true
            } else if (gitHubPublicAuth != null && currentConnection != null) {
                val auth = requireNotNull(gitHubPublicAuth)
                runSuspendCatching {
                    auth.accessToken(currentConnection)
                    auth.durableIdentity(currentConnection.connectionUid) == durableIdentity &&
                        currentConnection.type == actualConnection.type &&
                        currentConnection.authType == actualConnection.authType &&
                        currentConnection.endpointUrl == actualConnection.endpointUrl &&
                        currentConnection.toolPolicy == actualConnection.toolPolicy &&
                        currentConnection.approvedReadTools == actualConnection.approvedReadTools
                }.getOrDefault(false)
            } else {
                // Without verified account identity, an unchanged secret reference does
                // not prove that its credential still belongs to this resolved tool.
                currentConnection == actualConnection &&
                    actualConnection.secretRef?.let { reference ->
                        secretVault.read(reference)?.let { bytes ->
                            try {
                                dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(String(bytes, StandardCharsets.UTF_8).trim()) == durableIdentity
                            } finally {
                                bytes.fill(0)
                            }
                        }
                    }.let { matches -> matches ?: token.isBlank() }
            }
            credentialUnchanged &&
                current != null &&
                admittedProfile != null &&
                dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(admittedProfile, current) &&
                current.enabled &&
                !current.disableAllTools &&
                !current.disableRemoteTools &&
                live.isToolPluginEnabledForProfile(profileUid, ToolPluginId.GITHUB) &&
                (actualConnection == null || (currentConnection != null && live.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(actualConnection.connectionUid))))
        }
        val gatewayAdmission: (suspend (JsonObject) -> Boolean)? = if (copilotOwner == dev.chungjungsoo.gptmobile.data.github.GitHubCopilotExecutionOwner.GATEWAY) {
            { arguments ->
                if ("view_cursor" in arguments || (arguments["action"] as? kotlinx.serialization.json.JsonPrimitive)?.content !in dev.chungjungsoo.gptmobile.data.github.GitHubCopilotTasks.actions) {
                    nativeAdmission()
                } else {
                    // Host credentials replace only the phone credential check. All
                    // selected workspace/profile/connection permissions stay live.
                    val live = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext)
                    val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, live, workspaceContext) }
                    val currentConnection = actualConnection?.let { toolConnectionRepository.getConnection(it.connectionUid) }
                    actualConnection != null &&
                        currentConnection != null &&
                        currentConnection.type == actualConnection.type &&
                        currentConnection.authType == actualConnection.authType &&
                        currentConnection.endpointUrl == actualConnection.endpointUrl &&
                        currentConnection.toolPolicy == actualConnection.toolPolicy &&
                        currentConnection.approvedReadTools == actualConnection.approvedReadTools &&
                        workspaceContext != null &&
                        workspaceContext.connectionUid == actualConnection.connectionUid &&
                        userMessage != null &&
                        userMessage.chatId > 0 &&
                        !features.conversationIdentities[userMessage.chatId].isNullOrBlank() &&
                        live.conversationGitHub[userMessage.chatId]?.sameWorkspace(workspaceContext) == true &&
                        current != null &&
                        admittedProfile != null &&
                        dev.chungjungsoo.gptmobile.data.agent.sameRecoveryDestination(admittedProfile, current) &&
                        current.enabled &&
                        !current.disableAllTools &&
                        !current.disableRemoteTools &&
                        live.isToolPluginEnabledForProfile(profileUid, ToolPluginId.GITHUB) &&
                        live.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(actualConnection.connectionUid)) &&
                        !copilotGatewayUid.isNullOrBlank() &&
                        copilotGateway != null &&
                        copilotRoutingValid()
                }
            }
        } else {
            null
        }
        return tool.resolved(actualConnection?.connectionUid, actualConnection?.name, BuiltInAgentTool.GITHUB).copy(
            tool = tool,
            nativeGitHub = true,
            nativeGitHubAuthenticated = tool.hasCredential,
            authorizationIdentity = durableIdentity,
            gitHubPlanningContext = planningContext,
            canReuseResult = nativeAdmission,
            canExecuteArguments = gatewayAdmission,
            requiresPrivateServiceConsent = gatewayAdmission != null
        )
    }

    private fun hasSelectedGitHubRepository(tools: List<ResolvedAgentTool>): Boolean =
        tools.any { it.temporaryGitHub != null || (it.tool as? GitHubTool)?.hasRepositoryContext == true }

    private suspend fun githubCatalogTask(profileUid: String, userMessage: MessageV2?, selectedRepository: Boolean): String {
        val task = userMessage?.content.orEmpty()
        if (dev.chungjungsoo.gptmobile.data.agent.CurrentRequestContract.from(task).intent != "SUBSTANTIVE") return task
        if (GitHubCapabilityRequest.from(task) != null || selectedRepository && IndexedFeatureToolSelection(task).hasNamedProduct) return task.trim().take(4096)
        val store = gitHubRepositoryState
        val scope = "intent:$profileUid:${userMessage?.chatId ?: 0}"
        val temporary = userMessage?.chatId?.let { factVault?.scopeForChat(it)?.isTemporary == true } == true
        val previous = if (temporary) null else store?.read(scope, "github")?.get("task")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        // Only a matching conversation/profile's accepted repository intent can
        // scope a short continuation. Unrelated requests still route independently.
        val retainedRepository = previous?.let { dev.chungjungsoo.gptmobile.data.agent.IntelligenceIntent.from(it, false).repository } == true
        if (!dev.chungjungsoo.gptmobile.data.agent.IntelligenceIntent.from(task, selectedRepository || retainedRepository).repository) return task
        val explicit = GitHubOperationTool.taskTools(task).isNotEmpty()
        val followup = Regex("(?i)\\b(continue|resume|implement|apply|integrate|fix(?:es|ed|ing)?|repair(?:s|ed|ing)?|correct(?:ions?|ed|ing)?|changes?|patch|push|pushing|commit|committing|branch|release|review|test|build|write|writing)\\b").containsMatchIn(task)
        val selectedTask = when {
            explicit -> task
            followup && (selectedRepository || previous != null) ->
                task + " in the selected repository" +
                    if (dev.chungjungsoo.gptmobile.data.github.GitHubTaskContinuity.continuation(task)) "\n" + previous.orEmpty() else ""
            else -> task
        }
        // Catalogue selection must inspect the whole request before compacting its
        // durable context. Otherwise a write instruction after a long diagnostic
        // report disappears and both this turn and its continuation become read-only.
        // These are schemas, never permissions: execution still validates grants,
        // approval, repository scope, expected SHAs and GitHub endpoint access.
        val capabilities = GitHubOperationTool.taskTools(selectedTask)
        // Capability prefixes preserve long engineering tasks, but would hide a
        // short status intent from the catalogue's request-start matcher.
        val selected = if (selectedTask.length <= 4096 || capabilities.isEmpty() || dev.chungjungsoo.gptmobile.data.github.GitHubStatusRequest.matches(selectedTask) || GitHubLookupRoute.from(selectedTask) != null || GitHubCapabilityRequest.preserveCatalogQuery(selectedTask)) {
            selectedTask.take(4096)
        } else {
            (capabilities.joinToString(" ") + "\n" + selectedTask).take(4096)
        }
        if (!temporary && GitHubOperationTool.taskTools(selected).isNotEmpty()) store?.write(scope, "github", kotlinx.serialization.json.buildJsonObject { put("task", kotlinx.serialization.json.JsonPrimitive(selected)) })
        return selected
    }

    /** Fixed, public sample only. No chat, profile, API key or user search is sent. */
    suspend fun testBuiltInWebSearch(): AgentToolResult {
        val features = settingRepository.getFeatureSettings()
        if (!features.isToolPluginEnabled(ToolPluginId.WEB_SEARCH)) {
            return AgentToolResult("settings", ToolResultContent.Text("Web Search is paused."), true, dispatched = false)
        }
        val config = features.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()
        val tool = WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = config.searchSafeSearch), networkClient)
        return tool.execute(
            "web-test-${java.util.UUID.randomUUID()}",
            buildJsonObject {
                put("query", "Toronto Public Library")
                put("maxResults", 1)
            }
        )
    }

    suspend fun testSearchConnection(connection: ToolConnection): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
        if (!settingRepository.getFeatureSettings().isToolPluginEnabled(ToolPluginId.WEB_ACCESS)) {
            return AgentToolResult("settings", ToolResultContent.Text("Web Search is paused."), true, dispatched = false)
        }
        val tool = requireNotNull(resolveWebSearch(connection, resetAccess = true)) { "Not a search connection" }
        return tool.tool.execute(
            "connection-test-${java.util.UUID.randomUUID()}",
            kotlinx.serialization.json.buildJsonObject {
                put("query", kotlinx.serialization.json.JsonPrimitive("search connection test"))
                put("maxResults", kotlinx.serialization.json.JsonPrimitive(1))
            }
        )
    }

    suspend fun effectiveSearchInventory(profileUid: String): List<EffectiveSearchEngine> {
        val profile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
        val features = settingRepository.getFeatureSettings()
        val connections = toolConnectionRepository.listConnections()
        val bindings = toolConnectionRepository.listBindingsByProfile(profileUid)
        val resolved = resolve(profileUid, cachedCataloguesOnly = true).filter { it.isWebSearchEngine() }
        fun reason(connection: ToolConnection?, authorized: Boolean): String = when {
            profile?.disableAllTools == true -> "Excluded: all tools disabled for this profile"
            profile?.disableRemoteTools == true -> "Excluded: remote tools disabled for this profile"
            connection != null && (!features.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forConnection(connection).id) || !features.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(connection.connectionUid))) -> "Excluded: service or connection disabled for this profile"
            connection != null && bindings.none { it.connectionUid == connection.connectionUid } -> "Excluded: connection not assigned to this profile"
            connection != null && connection.type in SEARCH_PROVIDERS && connection.secretRef == null -> "Requires connection repair: missing credential"
            authorized -> "Authorized · operational status shown below"
            connection?.type == ToolConnectionType.MCP -> "Excluded: cached discovery or profile sharing consent unavailable"
            else -> "Excluded: search service is not enabled for this profile"
        }
        val builtIn = resolved.any { it.connectionUid == null }
        return listOf(EffectiveSearchEngine("builtin-duckduckgo", "Built-in DuckDuckGo", builtIn, reason(null, builtIn))) +
            connections.filter { connection -> connection.type in SEARCH_PROVIDERS || resolved.any { it.connectionUid == connection.connectionUid } || connection.type == ToolConnectionType.MCP && bindings.any { it.connectionUid == connection.connectionUid && it.toolName.contains("search", true) } }.map { connection ->
                val authorized = resolved.any { it.connectionUid == connection.connectionUid } && (connection.type !in SEARCH_PROVIDERS || connection.secretRef != null)
                EffectiveSearchEngine(connection.connectionUid, connection.name, authorized, reason(connection, authorized))
            }
    }

    private suspend fun resolveWebSearch(connection: ToolConnection?, resetAccess: Boolean = false, safeSearch: dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch? = null): ResolvedAgentTool? {
        val actualConnection = connection ?: return null
        val searchSafety = safeSearch ?: (settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
        val provider = SEARCH_PROVIDERS[actualConnection.type] ?: return null
        val endpointUrl = provider.defaultEndpointUrl
        val modelToolName = "web_search_" + actualConnection.connectionUid.replace("-", "_")
        val definition = WebSearchTool(
            config = WebSearchProviderConfig(provider.provider, "", endpointUrl, safeSearch = searchSafety),
            modelToolName = modelToolName,
            networkClient = networkClient
        ).definition
        val credential = actualConnection.secretRef?.let { secretRef ->
            secretVault.read(secretRef)
        }
        val tool = credential?.let { bytes ->
            try {
                val token = String(bytes, StandardCharsets.UTF_8)
                if (token.isBlank()) {
                    MissingCredentialTool(definition)
                } else {
                    WebSearchTool(
                        config = WebSearchProviderConfig(
                            provider = provider.provider,
                            bearerToken = token,
                            endpointUrl = endpointUrl,
                            connectionUid = actualConnection.connectionUid,
                            safeSearch = searchSafety
                        ),
                        modelToolName = modelToolName,
                        networkClient = networkClient
                    )
                }
            } finally {
                bytes.fill(0)
            }
        } ?: MissingCredentialTool(definition)
        if (resetAccess) (tool as? WebSearchTool)?.resetAccessFailureAfterRepair()
        return tool.resolved(actualConnection.connectionUid, actualConnection.name, WEB_SEARCH_TOOL).copy(
            searchPreflight = if (tool is WebSearchTool) tool::preflight else ({ "authentication_failed" })
        )
    }

    private val catalogOmissions = McpCatalogOmissions()

    /** A configured native tool may still be excluded by the live chat or data grants. */
    private suspend fun acquireOfficialRepositoryRead(
        read: GitHubMcpRepositoryRead,
        groups: List<List<AgentToolBindingWithConnection>>,
        admitted: List<ResolvedAgentTool>,
        features: AppFeatureSettings,
        profileUid: String,
        message: MessageV2?,
        profile: PlatformV2?,
        freeProfile: Boolean
    ): List<ResolvedAgentTool> {
        val selected = groups.filter { GitHubProviderPolicy.isOfficialGitHub(requireNotNull(it.first().connection)) }.associate { group ->
            val connection = requireNotNull(group.first().connection)
            connection to group.filter { item ->
                read.matchesOperation(item.binding.toolName) &&
                    (!freeProfile || profile != null && freeModelToolConsentStore?.isGranted(profile, "${connection.connectionUid}:${item.binding.toolName}", message?.chatId) == true)
            }
        }
        val connectionUid = GitHubProviderPolicy.repositoryReadConnection(read, selected.mapValues { (_, bindings) -> bindings.mapTo(hashSetOf()) { it.binding.toolName } }) ?: return emptyList()
        if (admitted.any { it.connectionUid == connectionUid && read.matchesTool(it) }) return emptyList()
        val (connection, bindings) = selected.entries.single { it.key.connectionUid == connectionUid }
        return resolveMcpTools(connection, bindings, features, profileUid, cachedOnly = true, userMessage = message, repositoryRead = read)
            .filter { item -> admitted.none { it.connectionUid == connectionUid && it.realToolName == item.realToolName } }
            .map { item -> item.copy(tool = observedChild(item.tool, item.realToolName, connectionUid)) }
    }

    private suspend fun resolveMcpTools(
        connection: ToolConnection,
        bindings: List<AgentToolBindingWithConnection>,
        features: AppFeatureSettings,
        profileUid: String,
        cachedOnly: Boolean = false,
        userMessage: MessageV2? = null,
        workspaceContext: GitHubConversationContext? = null,
        repositoryRead: GitHubMcpRepositoryRead? = null,
        sessionMetadata: Boolean = false,
        inventorySource: ProfileInventorySource? = null,
        inventoryModel: String? = null,
        awaitRequestedSource: Boolean = false
    ): List<ResolvedAgentTool> {
        suspend fun inventoryCurrent() = inventorySource == null || profileIntelligence?.current(inventorySource, inventoryModel) == true
        if (!inventoryCurrent()) return emptyList()
        val selectedNames = bindings.map { it.binding.toolName }.toSet()
        val paired = dev.chungjungsoo.gptmobile.data.network.gateway.pairedProvider(connection)?.let { provider ->
            val sync = pairedMarketplace?.get() ?: return@let null
            val profile = settingRepository.fetchPlatformV2s().singleOrNull { it.uid == profileUid } ?: return emptyList()
            if (!profile.ownsMarketplaceRoute(features) && !sync.isBound(profileUid)) return@let null
            if (!profile.enabled || profile.disableAllTools || profile.disableRemoteTools || cachedOnly) return emptyList()
            PairedMcpRoute(profileUid, provider, sync)
        }
        val pairedDeclarations = paired?.declarations(selectedNames)
        val inventoryOnly = workspaceContext != null && GitHubCapabilityRequest.from(userMessage?.content.orEmpty()) != null
        val registry = profileIntelligence?.registry
        val cached = inventorySource?.let { inventoryMetadata { registry?.read(it.key) } }
        if (!inventoryCurrent()) return emptyList()
        val census = when {
            paired != null || inventorySource == null || registry == null -> null
            inventoryOnly -> cached
            cached != null && cached.observedAt > 0 && cached.checkedAt >= 0 -> cached
            cachedOnly && !GitHubProviderPolicy.isOfficialGitHub(connection) -> cached
            else -> try {
                reconcileSource(inventorySource, inventoryModel, false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (cached == null) throw failure
                cached
            }
        }
        if (!inventoryCurrent()) return emptyList()
        val remoteTools = if (pairedDeclarations != null) {
            val decoder = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            pairedDeclarations.values.map { decoder.decodeFromJsonElement(Tool.serializer(), it) }
        } else if (census != null) {
            census.tools.map { kotlinx.serialization.json.Json.decodeFromJsonElement(Tool.serializer(), requireNotNull(it.remote)) }
        } else {
            GitHubProviderPolicy.acquireCatalog(
                connection,
                selectedNames,
                githubMode = workspaceContext != null && !inventoryOnly,
                cachedOnly = cachedOnly || inventoryOnly,
                repositoryRead = repositoryRead,
                cached = { mcpClientManager.peekToolsForConnection(connection.connectionUid, connection.endpointUrl, connection.allowCleartext, sessionMetadata).orEmpty() },
                discover = { awaitCompletion ->
                    val awaitCatalog = awaitCompletion || awaitRequestedSource
                    discoverMcpTools(connection, forceRefresh = false, awaitCompletion = awaitCatalog, passiveBackoff = !awaitCatalog)
                }
            )
        }
        val missing = selectedNames - remoteTools.map { it.name }.toSet()
        val discovery = mcpClientManager.catalogueDiscovery(connection.connectionUid)
        val reason = when (discovery.state) {
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.READY -> "REMOTE_TOOL_NOT_LISTED"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.PENDING -> "CATALOG_DISCOVERY_PENDING"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.FAILED -> "CATALOG_DISCOVERY_FAILED"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.RECOVERY_BACKOFF -> "CATALOG_RECOVERY_BACKOFF"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.AUTHENTICATION_REQUIRED -> "CATALOG_AUTHENTICATION_REQUIRED"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.CONFIGURATION_REQUIRED -> "CATALOG_CONFIGURATION_REQUIRED"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.STALE -> "CATALOG_SCHEMA_STALE"
            dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState.NOT_DISCOVERED -> "CATALOG_NOT_DISCOVERED"
        }
        if (catalogOmissions.changed(connection.connectionUid, missing, reason)) {
            val names = missing.sorted().take(16).joinToString(",") { it.replace(Regex("[^A-Za-z0-9_.:-]"), "_").take(80) }
            val event = if (missing.isEmpty()) "TOOLS_RESTORED" else "TOOLS_OMITTED"
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "$event · stage=resolution · connection=${connection.connectionUid} · count=${missing.size} · names=$names · namesTruncated=${missing.size > 16} · reason=$reason · discoveryState=${discovery.state} · errorCode=${discovery.errorCode ?: "none"} · cachedOnly=$cachedOnly · executionVerified=false")
        }
        val records = census?.tools.orEmpty().associateBy { it.name }
        val history = if (inventorySource != null && inventorySource.settings.toolReliabilityRanking) inventoryMetadata { registry?.health(inventorySource.key) }.orEmpty() else emptyMap()
        if (!inventoryCurrent()) return emptyList()
        // Bind reusable evidence independently of optional inventory discovery. The vault revision
        // changes when encrypted credentials are replaced without changing the connection row.
        val reuseRevision = mcpConfigurationRevision(connection, secretVault)
        val declarations = pairedDeclarations ?: if (census == null) mcpClientManager.declarations(connection.connectionUid, reuseRevision) else emptyMap()
        val janNafta = AmazonJanNaftaTool.recognizes(connection, remoteTools.map { it.name }.toSet())
        return remoteTools
            .filter { it.name in selectedNames }
            .mapNotNull { remoteTool ->
                // The SDK can omit constraints from the wire declaration. Keep incompatible
                // tools in the installed inventory, out of both direct and aggregate searches.
                val record = records[remoteTool.name]?.compileAdmission()
                if (record?.unavailableReason != null) return@mapNotNull null
                val declaration = record?.declaration ?: declarations[remoteTool.name]
                val input = record?.input ?: declaration?.get("inputSchema") as? JsonObject
                val output = record?.output ?: declaration?.get("outputSchema")?.takeUnless { it == kotlinx.serialization.json.JsonNull }
                    ?: remoteTool.outputSchema?.let { kotlinx.serialization.json.Json.encodeToJsonElement(io.modelcontextprotocol.kotlin.sdk.types.ToolSchema.serializer(), it) }
                val officialGitHub = GitHubProviderPolicy.isOfficialGitHub(connection)
                val approvedReadOnly = if (officialGitHub) {
                    dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool.isReadOnlyOperation(remoteTool.name, remoteTool.name in connection.approvedReadTools.lines().map(String::trim))
                } else {
                    remoteTool.name in connection.approvedReadTools.lines().map(String::trim)
                }
                val mapped = mcpToolDefinition(connection.alias, remoteTool)
                if (!mcpContractSupported(input ?: mapped.inputSchema, output)) return@mapNotNull null
                val sourceDefinition = mapped.copy(inputSchema = remoteSearchSchema(JsonObject(input.orEmpty() + mapped.inputSchema)))
                val searchSafety = (features.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
                val searchAdapter = WebSearchEngineAdapter.forFilterPolicy(remoteTool.name, sourceDefinition)
                val definition = if (searchAdapter == null) sourceDefinition else sourceDefinition.copy(searchSafeSearchPolicy = searchSafety.name)
                val tool = McpAgentTool(
                    definition = GitHubProviderPolicy.definition(connection, definition).copy(
                        normalizeMcpScalars = inventorySource?.settings?.correctToolArgumentTypes == true,
                        discoveryPresetId = connection.marketplaceProviderId.takeIf { connection.marketplaceOrigin == "MARKETPLACE" }
                    ),
                    authType = connection.authType,
                    connectionUid = connection.connectionUid,
                    expectedTool = remoteTool,
                    expectedDeclaration = declaration,
                    paired = paired,
                    catalogUnavailableReason = record?.unavailableReason,
                    selectedContract = records[remoteTool.name]?.let { entry ->
                        buildJsonObject {
                            put("schema", "gptmobile.selected-tool-contract.v1")
                            put("real_tool_name", entry.name)
                            put("model_tool_name", definition.name)
                            put("entry_sha256", entry.recordDigest)
                            put("input_schema_sha256", dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint.exact(entry.input))
                            inventorySource?.let {
                                put("profile_sha256", GitHubRepositoryStateStore.digest(it.key.profile))
                                put("source_sha256", GitHubRepositoryStateStore.digest(it.key.source))
                                put("authority_sha256", it.key.authority)
                                it.revision?.let { revision -> put("configuration_revision", revision) }
                            }
                        }
                    },
                    onInvocation = records[remoteTool.name]?.let { entry ->
                        { arguments, result ->
                            if (inventorySource != null && dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active().not()) {
                                completedMcpInventoryMetadata {
                                    if ((result.dispatched || ProfileToolFailureKnowledge.remedy(result.errorCode) != null) && !result.sharedResult && statistics?.preferences?.value?.collect != false && inventoryCurrent()) {
                                        val run = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolRunContext]?.runId.orEmpty()
                                        registry?.observe(
                                            inventorySource.key,
                                            entry,
                                            "$run/${result.callId}",
                                            if (result.isError) result.errorCode ?: "TOOL_FAILURE" else null,
                                            action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                                            dispatched = result.dispatched
                                        )
                                    }
                                    if (inventorySource.settings.automaticToolRecovery &&
                                        !result.dispatched &&
                                        result.errorCode in setOf("UNKNOWN_TOOL", "MCP_SCHEMA_CHANGED", "MCP_DISCOVERY_REQUIRED", "MCP_CONNECTION_UNAVAILABLE", "INVALID_ARGUMENTS") &&
                                        registry?.beginRecovery(inventorySource.key, entry) == true &&
                                        profileIntelligence?.current(inventorySource, inventoryModel) == true
                                    ) {
                                        kotlinx.coroutines.withTimeoutOrNull(10_000L) { reconcileSource(inventorySource, inventoryModel, false) }
                                    }
                                }
                            }
                        }
                    },
                    config = { forceRefresh, rejectedHeader ->
                        val current = toolConnectionRepository.getConnection(connection.connectionUid)
                            ?: error("MCP connection was uninstalled.")
                        val latest = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext)
                        check(
                            latest.remoteMcpConnections &&
                                latest.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(current.connectionUid)) &&
                                latest.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forConnection(current).id)
                        ) { "MCP plugin is disabled." }
                        if (dev.chungjungsoo.gptmobile.data.health.HealthExternalStoragePolicy.requiresConsent(remoteTool.name) &&
                            latest.isToolPluginEnabledForProfile(profileUid, ToolPluginId.HEALTH_CONNECT)
                        ) {
                            check(healthConsent?.isExternalStorageAllowed() == true) {
                                "HEALTH_EXTERNAL_STORAGE_CONSENT_REQUIRED: External memory writes are blocked for this health-enabled profile. Review Smartwatch Health > Access; health read permissions do not authorize remote storage."
                            }
                        }
                        mcpConfig(current, forceRefresh, rejectedHeader)
                    },
                    remoteToolName = remoteTool.name,
                    outputSchema = remoteTool.outputSchema,
                    approvedReadOnly = approvedReadOnly,
                    safeSearch = searchSafety.takeIf { searchAdapter != null },
                    argumentAdmission = { arguments ->
                        if (searchAdapter != null && (settingRepository.getFeatureSettings().pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch != searchSafety) {
                            throw McpLocalToolRejection("TOOL_AUTHORITY_CHANGED", "Search filtering changed. Resolve the tool again.")
                        }
                        if (inventorySource != null || paired != null) {
                            val live = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext)
                            val current = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }
                            val grants = toolConnectionRepository.listBindingsWithConnections(profileUid)
                            if (current?.enabled != true ||
                                current.disableAllTools ||
                                current.disableRemoteTools ||
                                !live.remoteMcpConnections ||
                                grants.none { it.connection == connection && it.binding.toolName == remoteTool.name && pluginEnabledForBinding(live, profileUid, it) } ||
                                inventorySource != null &&
                                profileIntelligence?.current(inventorySource, inventoryModel) != true
                            ) {
                                throw McpLocalToolRejection("TOOL_AUTHORITY_CHANGED", "Profile or connection permissions changed. Resolve the tool again.")
                            }
                        }
                        if (officialGitHub) {
                            if (dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool.requiresCopilotConsent(remoteTool.name, arguments)) {
                                val allowed = try {
                                    dev.chungjungsoo.gptmobile.data.github.GitHubCopilotAgentMergePolicy.enabled(settingRepository.getFeatureSettings(), userMessage?.chatId, workspaceContext)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    false
                                }
                                if (!allowed) throw McpLocalToolRejection("GITHUB_COPILOT_DISABLED", "Copilot is off for this conversation. Enable it in GitHub plugin settings and in this saved chat before starting cloud work or requesting review.", "arguments")
                            }
                        }
                    },
                    firecrawlRead = ToolServiceCatalog.forConnection(connection).id == "service:firecrawl" &&
                        remoteTool.name in setOf("firecrawl_search", "firecrawl_scrape", "firecrawl_map"),
                    clientManager = mcpClientManager,
                    metadata = if (dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.recognizes(connection)) {
                        (
                            {
                                check(GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext).sameCrawlerAccessAs(features) && toolConnectionRepository.getConnection(connection.connectionUid) == connection) { "Crawler authority changed" }
                                val intelligence = features.crawlerIntelligenceFor(profileUid)
                                val profiles = settingRepository.fetchPlatformV2s()
                                val selected = dev.chungjungsoo.gptmobile.data.crawl.CrawlerProfileResolver.resolve(intelligence, profiles, profiles.singleOrNull { it.uid == profileUid })
                                val limit = intelligence.maxPages * 6
                                val intelligencePolicy = dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.intelligence(intelligence, selected, acquisitionOnly = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.crawl.CrawlerAcquisitionOnly] != null)
                                val persistent = intelligence.persistentJobs && userMessage?.let { factVault?.scopeForChat(it.chatId)?.isTemporary == false } == true
                                val currentProfile = profiles.singleOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, features, workspaceContext) }
                                val access = features.crawlerAccessSettings(currentProfile)
                                val currentScope = userMessage?.let { turn ->
                                    dev.chungjungsoo.gptmobile.data.crawl.CrawlScope(profileUid, turn.chatId, "${turn.chatId}:${turn.id}:${turn.createdAt}", dev.chungjungsoo.gptmobile.data.crawl.crawlHash(access.toString() + currentProfile.toString()), persistent)
                                }
                                dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.metadata(secretVault, connection, profileUid, userMessage, dev.chungjungsoo.gptmobile.data.crawl.crawlHash(access.toString() + intelligencePolicy.toString()), persistent, limit, intelligencePolicy, currentScope)
                            }
                            )
                    } else {
                        null
                    }
                )
                ResolvedAgentTool(
                    tool = if (ToolServiceCatalog.forConnection(connection).id == ToolPluginId.AIRBNB && remoteTool.name.contains(Regex("(?i)search|listing|details"))) {
                        AirbnbMcpResultTool(tool)
                    } else if (janNafta) {
                        AmazonJanNaftaTool(tool, remoteTool.name, features.pluginExecution[ToolPluginId.connection(connection.connectionUid)] ?: features.pluginExecution[ToolPluginId.AMAZON_SEARCH] ?: PluginExecutionSettings())
                    } else {
                        AmazonMcpResultTool.wrap(tool, connection.endpointUrl.orEmpty(), remoteTool.name, features.pluginExecution[ToolPluginId.connection(connection.connectionUid)] ?: features.pluginExecution[ToolPluginId.AMAZON_SEARCH] ?: PluginExecutionSettings())
                    },
                    connectionUid = connection.connectionUid,
                    connectionName = connection.name,
                    realToolName = remoteTool.name,
                    modelToolName = tool.definition.name,
                    shareableReadOnly = approvedReadOnly,
                    authorizationIdentity = reuseRevision,
                    operationEffect = if (approvedReadOnly) dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY else dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.UNKNOWN,
                    historicalReliability = records[remoteTool.name]?.let { history[it.fingerprint]?.reliability } ?: 50,
                    canReuseResult = if (approvedReadOnly && reuseRevision != null) {
                        (
                            {
                                val live = GitHubChatPolicy.features(settingRepository.getFeatureSettings(), profileUid, workspaceContext)
                                val currentProfile = settingRepository.fetchPlatformV2s().firstOrNull { it.uid == profileUid }?.let { GitHubChatPolicy.platform(it, live, workspaceContext) }
                                currentProfile?.enabled == true &&
                                    !currentProfile.disableAllTools &&
                                    !currentProfile.disableRemoteTools &&
                                    live == features &&
                                    toolConnectionRepository.getConnection(connection.connectionUid) == connection &&
                                    mcpConfigurationRevision(connection, secretVault) == reuseRevision &&
                                    recoveryBindingGrants(toolConnectionRepository.listBindingsWithConnections(profileUid).filter { it.binding.connectionUid == connection.connectionUid && it.binding.toolName == remoteTool.name }) == recoveryBindingGrants(bindings.filter { it.binding.toolName == remoteTool.name })
                            }
                            )
                    } else {
                        null
                    }
                )
            }
    }

    suspend fun mcpConfig(
        connection: ToolConnection,
        forceOAuthRefresh: Boolean = false,
        rejectedAuthorizationHeader: String? = null,
        allowOAuthRefresh: Boolean = true
    ): McpConnectionConfig {
        val revisionBefore = mcpConfigurationRevision(connection, secretVault)
        val endpoint = try {
            dev.chungjungsoo.gptmobile.data.security.EndpointSecrets.resolve(connection, secretVault)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw McpLocalValidationException(McpLocalValidationRule.ENDPOINT_CREDENTIAL_UNAVAILABLE)
        }
        // Reject invalid local routing before an OAuth refresh can make a network request.
        McpConnectionConfig(connection.connectionUid, endpoint, connection.allowCleartext).validateLocalConfiguration()
        val authorization = when (connection.authType) {
            ToolConnectionAuthType.NONE -> null

            ToolConnectionAuthType.BEARER, ToolConnectionAuthType.API_KEY -> readBearerHeader(connection)

            ToolConnectionAuthType.OAUTH -> mcpOAuthCoordinator.authorizationHeader(
                connection,
                forceOAuthRefresh,
                rejectedAuthorizationHeader,
                allowRefresh = allowOAuthRefresh
            )

            else -> throw McpLocalValidationException(McpLocalValidationRule.AUTH_TYPE_UNSUPPORTED)
        }
        val googleKey = connection.authType == ToolConnectionAuthType.API_KEY && runCatching { java.net.URI(connection.endpointUrl.orEmpty()).host == "mapstools.googleapis.com" }.getOrDefault(false)
        val revisionAfter = mcpConfigurationRevision(connection, secretVault)
        return McpConnectionConfig(
            connectionUid = connection.connectionUid,
            endpointUrl = endpoint,
            allowCleartext = connection.allowCleartext,
            authorizationHeader = authorization.takeUnless { googleKey },
            googleApiKey = authorization?.removePrefix("Bearer ").takeIf { googleKey },
            // Refresh or concurrent credential replacement invalidates the earlier snapshot.
            // A later discovery can establish the new revision; never attribute old bytes to it.
            configurationRevision = revisionAfter?.takeIf { it == revisionBefore }
        ).also { it.validateLocalConfiguration() }
    }

    private suspend fun readBearerHeader(connection: ToolConnection): String {
        val secretRef = connection.secretRef ?: throw McpLocalValidationException(McpLocalValidationRule.CREDENTIAL_REQUIRED)
        val bytes = try {
            secretVault.read(secretRef)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw McpLocalValidationException(McpLocalValidationRule.CREDENTIAL_UNAVAILABLE)
        }
        return mcpBearerHeader(bytes ?: throw McpLocalValidationException(McpLocalValidationRule.CREDENTIAL_REQUIRED))
    }

    private fun AgentTool.resolved(
        connectionUid: String?,
        connectionName: String?,
        realToolName: String
    ) = ResolvedAgentTool(
        tool = observedChild(this, realToolName, connectionUid),
        connectionUid = connectionUid,
        connectionName = connectionName,
        realToolName = realToolName,
        modelToolName = definition.name,
        shareableReadOnly = realToolName in SHAREABLE_BUILT_IN_TOOLS,
        operationEffect = if (realToolName in SHAREABLE_BUILT_IN_TOOLS) dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect.READ_ONLY else dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffects.of(this)
    )

    private companion object {
        const val WEB_SEARCH_TOOL = "web_search"
        val SHAREABLE_BUILT_IN_TOOLS = setOf(
            BuiltInAgentTool.CURRENT_DATE,
            BuiltInAgentTool.CALCULATE_EXPRESSION,
            BuiltInAgentTool.READ_FILE_SLICE,
            BuiltInAgentTool.READ_URL,
            BuiltInAgentTool.DEVICE_LOCATION,
            AmazonSearchTool.SEARCH,
            AmazonSearchTool.GET_PRODUCTS,
            WEB_SEARCH_TOOL
        )
        val SEARCH_PROVIDERS = mapOf(
            ToolConnectionType.FIRECRAWL to SearchProvider(WebSearchProvider.FIRECRAWL, "https://api.firecrawl.dev/v2/search"),
            ToolConnectionType.PERPLEXITY to SearchProvider(WebSearchProvider.PERPLEXITY, "https://api.perplexity.ai/search"),
            ToolConnectionType.EXA to SearchProvider(WebSearchProvider.EXA, "https://api.exa.ai/search"),
            ToolConnectionType.BRAVE to SearchProvider(WebSearchProvider.BRAVE, "https://api.search.brave.com/res/v1/web/search")
        )
    }
}

internal class McpAgentTool(
    override val definition: AgentToolDefinition,
    private val authType: String,
    private val config: suspend (Boolean, String?) -> McpConnectionConfig,
    private val remoteToolName: String,
    private val clientManager: McpClientManager,
    private val outputSchema: io.modelcontextprotocol.kotlin.sdk.types.ToolSchema? = null,
    override val approvedReadOnly: Boolean = false,
    private val firecrawlRead: Boolean = false,
    private val metadata: (suspend () -> JsonObject)? = null,
    private val connectionUid: String? = null,
    private val argumentAdmission: (suspend (JsonObject) -> Unit)? = null,
    private val safeSearch: dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch? = null,
    private val expectedTool: Tool? = null,
    private val expectedDeclaration: JsonObject? = null,
    private val catalogUnavailableReason: String? = null,
    private val selectedContract: JsonObject? = null,
    private val onResult: (suspend (AgentToolResult) -> Unit)? = null,
    private val paired: PairedMcpRoute? = null,
    private val onInvocation: (suspend (JsonObject, AgentToolResult) -> Unit)? = null
) : AgentTool,
    dev.chungjungsoo.gptmobile.data.agent.ApprovedReadOnlyAgentTool {
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
        executeChecked(callId, arguments).let { result ->
            if (selectedContract == null) result else result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("selected_catalog_contract" to selectedContract)))
        }.also { result ->
            onResult?.invoke(result)
            onInvocation?.invoke(arguments, result)
        }

    private suspend fun executeChecked(callId: String, arguments: JsonObject): AgentToolResult {
        catalogUnavailableReason?.let { reason ->
            // Availability covers the full retained input and output contract. In
            // particular, an unsupported output cannot be discovered after a write.
            return localRejection(callId, McpLocalToolRejection("UNSUPPORTED_TOOL_SCHEMA", reason), connectionUid)
        }
        val isFileTool = isFileReadingTool(remoteToolName)
        val startLine = if (isFileTool) {
            arguments["start_line"]?.jsonPrimitive?.intOrNull
        } else {
            null
        }
        val endLine = if (isFileTool) {
            arguments["end_line"]?.jsonPrimitive?.intOrNull
        } else {
            null
        }

        val safeSearchArguments = try {
            safeSearch?.let { WebSearchEngineAdapter.forFilterPolicy(remoteToolName, definition)?.safeSearchParameters(it) }.orEmpty()
        } catch (_: SafeSearchUnsupported) {
            return localRejection(callId, McpLocalToolRejection("SAFE_SEARCH_UNSUPPORTED", SafeSearchUnsupported().message.orEmpty()), connectionUid)
        } catch (_: SafeSearchPolicyChanged) {
            return localRejection(callId, McpLocalToolRejection("TOOL_AUTHORITY_CHANGED", SafeSearchPolicyChanged().message.orEmpty()), connectionUid)
        }
        val remoteArguments = if (isFileTool && (startLine != null || endLine != null)) {
            JsonObject(arguments.filterKeys { it != "start_line" && it != "end_line" })
        } else {
            JsonObject(arguments + safeSearchArguments)
        }

        try {
            argumentAdmission?.invoke(remoteArguments)
        } catch (rejected: McpLocalToolRejection) {
            return localRejection(callId, rejected, connectionUid)
        } catch (error: Exception) {
            return preDispatchFailure(callId, connectionUid, error, "arguments")
        }

        val initialConfig = try {
            config(false, null)
        } catch (error: Exception) {
            return preDispatchFailure(callId, connectionUid, error, "configuration")
        }
        val trustedMetadata = try {
            metadata?.invoke()
        } catch (error: Exception) {
            return preDispatchFailure(callId, initialConfig.connectionUid, error, "configuration")
        }
        // Both transports call this after catalogue preparation and before tools/call.
        // A metadata request cannot establish dispatch of the requested operation.
        // Once admitted, keep that uncertainty across continuations and OAuth refresh.
        var admitted = false
        val beforeDispatch: suspend () -> Unit = {
            argumentAdmission?.invoke(remoteArguments)
            admitted = true
        }
        val result = try {
            try {
                if (paired != null) {
                    val live = checkNotNull(expectedDeclaration)
                    beforeDispatch()
                    paired.call(remoteToolName, remoteArguments, live)
                } else {
                    clientManager.callTool(initialConfig, remoteToolName, remoteArguments, callId, trustedMetadata, beforeDispatch, expectedTool, expectedDeclaration)
                }
            } catch (error: Exception) {
                if (paired != null || error is CancellationException || error is McpLocalToolRejection || error is McpOutputContractRejected || error is McpContinuationAdmissionRejected || authType != ToolConnectionAuthType.OAUTH || !error.isUnauthorized()) throw error
                clientManager.callTool(config(true, initialConfig.authorizationHeader), remoteToolName, remoteArguments, callId, trustedMetadata, beforeDispatch, expectedTool, expectedDeclaration)
            }
        } catch (rejected: McpLocalToolRejection) {
            // The transport also checks the live contract after the callback.
            // A refusal after an earlier request is a McpContinuationAdmissionRejected.
            return localRejection(callId, rejected, initialConfig.connectionUid)
        } catch (rejected: McpOutputContractRejected) {
            return invalidOutput(mapMcpToolResult(callId, rejected.result, startLine, endLine), rejected.message.orEmpty(), rejected.result)
        } catch (rejected: McpContinuationAdmissionRejected) {
            return dispatchedFailure(
                dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.error(callId, rejected.code, rejected.message.orEmpty()),
                rejected.code
            )
        } catch (error: Exception) {
            if (admitted) throw error
            return preDispatchFailure(callId, initialConfig.connectionUid, error, "discovery")
        }
        val mapped = mapMcpToolResult(callId, result, startLine, endLine)
        if (firecrawlRead && firecrawlAnonymousAccessRejected(result)) {
            return dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.receipt(
                mapped.copy(errorCode = "AUTH_REQUIRED", dispatched = true),
                definition.name,
                diagnosticCode = "FIRECRAWL_ANONYMOUS_ACCESS_REJECTED",
                replaySafe = false
            )
        }
        // A remote tool error can follow a successful side effect or refer to a nested
        // operation. Its prose cannot establish that this invocation was undispatched.
        if (result.isError == true) return dispatchedFailure(mapped, "MCP_TOOL_ERROR")
        val schema = expectedDeclaration?.get("outputSchema") as? JsonObject ?: outputSchema?.let { kotlinx.serialization.json.Json.encodeToJsonElement(io.modelcontextprotocol.kotlin.sdk.types.ToolSchema.serializer(), it) as JsonObject }
        if (schema != null) {
            val structured = result.structuredContent
            val invalid = if (structured == null) "The tool did not return its declared structured output." else schemaError(schema, structured)
            if (invalid != null) return invalidOutput(mapped, invalid, result)
        }
        return mapped
    }

    private fun invalidOutput(mapped: AgentToolResult, message: String, original: io.modelcontextprotocol.kotlin.sdk.types.CallToolResult): AgentToolResult = dispatchedFailure(
        mapped.copy(
            content = ToolResultContent.Text(message),
            traceContent = ToolResultContent.Text(message),
            retainedContent = ToolResultContent.Json(kotlinx.serialization.json.Json.encodeToJsonElement(io.modelcontextprotocol.kotlin.sdk.types.CallToolResult.serializer(), original))
        ),
        "MCP_OUTPUT_INVALID"
    )

    private fun preDispatchFailure(callId: String, connection: String?, error: Exception, phase: String): AgentToolResult {
        error.mcpCancellationCause()?.let { throw it }
        if (dev.chungjungsoo.gptmobile.data.agent.memoryDeferred(error) != null ||
            error is dev.chungjungsoo.gptmobile.data.research.ResearchProviderDeferred
        ) {
            throw error
        }
        ToolFailureMetadata.authorityPrecheck(callId, definition.name, error)?.let { return it }
        if (error is dev.chungjungsoo.gptmobile.data.permissions.ToolAuthorizationRejected) throw error
        val (code, recovery, message) = when {
            error.isMcpUnauthorized() -> Triple("AUTH_REQUIRED", "RETRY_AFTER_CONFIGURATION_CHANGE", "Reconnect this MCP server and verify its credentials before trying again.")
            error is McpBackoffException && error.retryAtMs != Long.MAX_VALUE -> Triple("MCP_BACKOFF_ACTIVE", "RETRY_AFTER_BACKOFF", "This connection is cooling down. Use another authorized source or wait for recovery.")
            error is McpCatalogInvalidatedException -> Triple("MCP_DISCOVERY_REQUIRED", "REFRESH_TOOL_CATALOG", "The MCP catalogue changed. Reload its current declaration before preparing a new call.")
            else -> Triple("MCP_CONNECTION_UNAVAILABLE", "RETRY_AFTER_CONFIGURATION_CHANGE", "Check the selected MCP connection and refresh its tools before trying again.")
        }
        val failure = ToolResultEnvelope.error(callId, code, "The requested tool was not dispatched. $message")
        return ToolFailureMetadata.receipt(
            failure.copy(
                executionReceipt = buildJsonObject {
                    put("schema", "gptmobile.mcp-operation.v1")
                    put("dispatch_evidence", if (phase == "arguments") "LOCAL_ARGUMENT_PRECHECK" else "LOCAL_CATALOGUE_PRECHECK")
                    put("failed_stage", "tool_precheck")
                    put("recovery_action", recovery)
                    if (error is McpBackoffException && error.retryAtMs in 1 until Long.MAX_VALUE) put("retry_at_ms", error.retryAtMs)
                    clientManager.failureReportFields(connection, error, phase).forEach { (key, value) -> put(key, value) }
                }
            ),
            definition.name,
            replaySafe = approvedReadOnly
        )
    }

    private fun localRejection(callId: String, rejected: McpLocalToolRejection, connection: String?): AgentToolResult =
        dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.receipt(
            dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.error(callId, rejected.code, rejected.message.orEmpty()).copy(
                executionReceipt = buildJsonObject {
                    put("schema", "gptmobile.mcp-operation.v1")
                    put("dispatch_evidence", if (rejected.phase == "arguments") "LOCAL_ARGUMENT_PRECHECK" else "LOCAL_CATALOGUE_PRECHECK")
                    clientManager.failureReportFields(connection, rejected, rejected.phase).forEach { (key, value) -> put(key, value) }
                }
            ),
            definition.name,
            replaySafe = approvedReadOnly
        )

    private fun dispatchedFailure(result: AgentToolResult, cause: String): AgentToolResult {
        val recorded = dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.receipt(
            result.copy(isError = true, dispatched = true, errorCode = if (approvedReadOnly) "READ_FAILED" else "DISPATCH_OUTCOME_UNKNOWN"),
            definition.name,
            diagnosticCode = cause,
            replaySafe = approvedReadOnly
        )
        if (cause !in setOf("MCP_TOOL_ERROR", "MCP_OUTPUT_INVALID")) return recorded
        return recorded.copy(
            executionReceipt = JsonObject(
                recorded.executionReceipt.orEmpty() + buildJsonObject {
                    put("mcp_failure_phase", "execution")
                    put("mcp_failure_category", cause)
                }
            )
        )
    }
}

/**
 * Completed MCP results remain authoritative when optional inventory work is deferred for memory.
 * This boundary applies only to the production inventory observer; caller callbacks retain their
 * normal failure behavior. Cancellation and fatal failures still propagate unchanged.
 */
internal suspend fun completedMcpInventoryMetadata(block: suspend () -> Unit) {
    try {
        inventoryMetadata(block)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("MCP", "OPTIONAL_INVENTORY_UPDATE_DEFERRED · completedResultRetained=true · failure=${failure.javaClass.simpleName}", "W")
    }
}

private fun Tool.isSafelyShareableReadOnly(): Boolean {
    if (annotations?.readOnlyHint != true) return false

    val tokens = name.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter(String::isNotBlank)
        .toSet()
    if (tokens.any { it in MUTATING_TOOL_TOKENS }) return false
    return tokens.any { it in READ_ONLY_TOOL_TOKENS }
}

private val MUTATING_TOOL_TOKENS = setOf(
    "add",
    "book",
    "buy",
    "cancel",
    "commit",
    "create",
    "delete",
    "edit",
    "execute",
    "install",
    "move",
    "order",
    "patch",
    "post",
    "publish",
    "purchase",
    "remove",
    "rename",
    "report",
    "restore",
    "run",
    "send",
    "set",
    "submit",
    "trigger",
    "update",
    "upload",
    "write"
)

private val READ_ONLY_TOOL_TOKENS = setOf(
    "check",
    "current",
    "date",
    "describe",
    "fetch",
    "find",
    "get",
    "inspect",
    "list",
    "location",
    "lookup",
    "query",
    "read",
    "retrieve",
    "search",
    "status",
    "time",
    "view",
    "weather"
)

private fun Throwable.isUnauthorized(): Boolean = generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }.take(8)
    .any { error -> error is StreamableHttpError && error.code == 401 }

/** An explicit workspace binding is authoritative for discovery timing, not permission. */
internal fun ToolConnection.requiresGitHubRepositoryPreflight(selectedConnectionUid: String?): Boolean =
    type == ToolConnectionType.MCP && (selectedConnectionUid?.let { it == connectionUid } ?: isGitHubMcpEndpoint())

private fun ToolConnection.isGitHubMcpEndpoint(): Boolean {
    val endpoint = endpointUrl?.lowercase().orEmpty()
    return "api.githubcopilot.com/mcp" in endpoint ||
        "github-mcp-server" in endpoint
}

private data class SearchProvider(
    val provider: WebSearchProvider,
    val defaultEndpointUrl: String
)

private class MissingCredentialTool(
    override val definition: AgentToolDefinition
) : AgentTool {

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = AgentToolResult(
        callId = callId,
        content = ToolResultContent.Text("Tool web_search is unavailable: missing credential."),
        isError = true
    )
}
