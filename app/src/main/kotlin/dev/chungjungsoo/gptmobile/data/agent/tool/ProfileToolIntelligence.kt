package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

internal data class ProfileInventorySource(
    val key: ProfileInventoryKey,
    val label: String,
    val connection: ToolConnection?,
    val assigned: Set<String>,
    val settings: GitHubChatProfileOverride,
    val revision: String? = null,
    val gateway: dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig? = null
)

internal data class ProfileInventoryStatus(
    val source: ProfileInventorySource,
    val snapshot: ProfileInventory?,
    val health: Map<String, ProfileToolHealth>,
    val blocked: Boolean,
    val refreshFailed: Boolean = false,
    val recentHistory: List<ProfileToolObservation> = emptyList(),
    val changes: ProfileToolInventoryChanges? = null,
    val discovery: dev.chungjungsoo.gptmobile.data.agent.ToolCatalogConnectionDiscovery? = null,
    val failureLessons: List<ProfileToolFailureKnowledge.Lesson> = emptyList(),
    val recentHealth: Map<String, ProfileToolHealth>? = null
) {
    fun qualification(tool: ProfileToolEntry, now: Long): ProfileOperationalQualification.Result =
        if (recentHealth == null) {
            ProfileOperationalQualification.Result(ProfileOperationalQualification.State.EVIDENCE_UNAVAILABLE, 0, 0, null)
        } else {
            ProfileOperationalQualification.evaluate(tool.unavailableReason == null, recentHealth[tool.fingerprint] ?: health[tool.fingerprint], now)
        }
}

/** Derive keys from current saved records. No credential, executor, chat or inferred permission is restored. */
class ProfileToolIntelligence @Inject constructor(
    internal val registry: ProfileToolRegistry,
    private val settings: SettingRepository,
    private val connections: ToolConnectionRepository,
    private val vault: SecretVault,
    private val network: dev.chungjungsoo.gptmobile.data.network.NetworkClient
) {
    private val gatewayClient by lazy { dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardClient(network) }

    internal suspend fun sources(uid: String, requestedModel: String? = null, onlySource: String? = null): List<ProfileInventorySource> {
        if (PrivacyModeStore.active() || currentCoroutineContext()[PrivateTurn] != null) return emptyList()
        val profiles = settings.fetchPlatformV2s()
        val profile = profiles.firstOrNull { it.uid == uid && it.enabled && !it.disableAllTools } ?: return emptyList()
        val features = settings.getFeatureSettings()
        val preferences = features.githubProfileOverrides[uid] ?: GitHubChatProfileOverride.newProfile
        if (!preferences.githubTools || !preferences.persistentToolInventory) return emptyList()
        val bindings = connections.listBindingsWithConnections(uid)
        val provider = providerIdentity(profile, requestedModel)
        val grants = settings.providerPermissionRevision(profile)
        val groups = bindings.groupBy { it.connection?.connectionUid }
        val nativePolicy = listOf(
            dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.sourceDigest, provider, grants, profile.disableLocalTools.toString(), profile.disableRemoteTools.toString(),
            features.toolPluginStates.toSortedMap().toString(), features.profileBehavior[uid]?.toolPluginStates.orEmpty().toSortedMap().toString(),
            preferences.engineeringGatewayProfileUid.orEmpty(), features.pluginExecution.toSortedMap().toString(),
            features.remoteMcpConnections.toString(), bindings.filter { it.connection?.type != ToolConnectionType.MCP }.map { it.toString() }.sorted().toString()
        )
        val result = mutableListOf(ProfileInventorySource(ProfileInventoryKey(uid, "native", hash(nativePolicy)), "App tools", null, emptySet(), preferences))
        if (profile.disableRemoteTools) return result
        val gateway = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayDashboardTarget(uid, profiles, preferences.engineeringGatewayProfileUid)
        gateway?.config?.let { config ->
            val backend = profiles.single { it.uid == preferences.engineeringGatewayProfileUid }
            val authority = hash(listOf(provider, grants, gateway.identity, providerIdentity(backend, null)))
            result += ProfileInventorySource(ProfileInventoryKey(uid, "gateway/" + backend.uid, authority), gateway.name, null, emptySet(), preferences, gateway = config)
        }
        if (!features.remoteMcpConnections) return result
        for (group in groups.values) {
            val connection = group.first().connection ?: continue
            if (onlySource != null && onlySource != "mcp/" + connection.connectionUid) continue
            if (connection.type != ToolConnectionType.MCP ||
                !features.isToolPluginEnabledForProfile(uid, ToolPluginId.connection(connection.connectionUid)) ||
                !features.isToolPluginEnabledForProfile(uid, ToolServiceCatalog.forConnection(connection).id)
            ) {
                continue
            }
            val revision = mcpConfigurationRevision(connection, vault) ?: continue
            val names = group.map { it.binding.toolName }.toSortedSet()
            val authority = hash(listOf(provider, grants, revision) + group.map { it.binding.bindingUid + "/" + it.binding.toolName }.sorted())
            result += ProfileInventorySource(ProfileInventoryKey(uid, "mcp/" + connection.connectionUid, authority), connection.name, connection, names, preferences, revision)
        }
        return result
    }

    internal suspend fun current(source: ProfileInventorySource, model: String? = null): Boolean =
        sources(source.key.profile, model, source.key.source).any { it.key == source.key }

    internal suspend fun reconcile(
        source: ProfileInventorySource,
        model: String?,
        force: Boolean,
        version: () -> String?,
        probe: (suspend () -> String?)?,
        discover: suspend () -> List<ProfileToolEntry>
    ): ProfileInventory = registry.reconcile(source.key, force, source.settings.automaticToolUpdates, { current(source, model) }, version, probe, discover)

    internal suspend fun gatewayVersion(source: ProfileInventorySource): String? = gatewayClient.readToolInventoryVersion(requireNotNull(source.gateway))

    internal suspend fun gatewayEntries(source: ProfileInventorySource): Pair<String?, List<ProfileToolEntry>> {
        val result = gatewayClient.readToolInventory(requireNotNull(source.gateway), contracts = true)
        require(result != null && !result.hasMore && result.status == "COMPLETE") { "Incomplete Gateway inventory" }
        val sharedNames = result.tools.groupingBy { it.name }.eachCount()
        return result.cursorLineage to result.tools.map { tool ->
            ProfileToolEntry(
                "${tool.sourceId}/${tool.name}",
                if (sharedNames[tool.name] == 1) tool.name else "${tool.sourceId}/${tool.name}",
                tool.description.orEmpty(),
                tool.category,
                requireNotNull(tool.inputSchema),
                tool.outputSchema,
                permission = tool.sourceId,
                assigned = tool.authorized == true && tool.enabled
            )
        }
    }

    internal suspend fun githubProfile(uid: String): Boolean {
        val features = settings.getFeatureSettings()
        return uid == features.githubDefaultProfileUid ||
            uid in features.githubProfileOverrides ||
            features.conversationGitHub.values.any { it.mainProfileUid == uid } ||
            connections.listBindingsWithConnections(uid).any { row -> row.connection?.type == ToolConnectionType.GITHUB || row.connection?.let(GitHubProviderPolicy::isOfficialGitHub) == true }
    }

    private suspend fun providerIdentity(profile: PlatformV2, requestedModel: String?): String {
        val secret = profile.providerConnectionUid?.let { settings.getProviderConnection(it)?.secretRef } ?: profile.secretRef
        return hash(listOf(dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority.profileRevision(profile), requestedModel?.ifBlank { null } ?: profile.model, secret.orEmpty(), secret?.let { vault.recordRevision(it) }.orEmpty(), dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.sourceDigest, "failure-knowledge-v${ProfileToolFailureKnowledge.VERSION}"))
    }

    companion object {
        private fun hash(values: List<String>) = GitHubRepositoryStateStore.digest(JsonArray(values.map(::JsonPrimitive)).toString())

        internal fun entry(source: ProfileInventorySource, tool: Tool, declaration: JsonObject?): ProfileToolEntry {
            val connection = requireNotNull(source.connection)
            val raw = declaration ?: Json.encodeToJsonElement(tool).jsonObject
            val def = mcpToolDefinition(connection.alias, tool)
            return ProfileToolEntry(
                tool.name, def.name, tool.description.orEmpty(),
                GitHubProviderPolicy.equivalent(tool.name) ?: connection.marketplaceProviderId ?: "MCP",
                (raw["inputSchema"] as? JsonObject) ?: Json.encodeToJsonElement(tool.inputSchema).jsonObject, raw["outputSchema"] as? JsonObject, def.dependsOn.sorted(),
                if (tool.name in connection.approvedReadTools.lines().map(String::trim)) "Approved read" else connection.toolPolicy,
                tool.name in source.assigned, Json.encodeToJsonElement(tool).jsonObject, declaration
            )
        }

        internal fun nativeEntries(tools: List<ResolvedAgentTool>): List<ProfileToolEntry> {
            val resolved = tools.filter { it.tool.definition.modelVisible }.map(::nativeEntry)
            val mounted = resolved.mapTo(hashSetOf()) { it.alias }
            return resolved + GitHubOperationTool.names.filterNot(mounted::contains).map { name ->
                val def = GitHubOperationTool.definition(name)
                ProfileToolEntry(name, name, def.description, name, def.contractSchema, dependencies = def.dependsOn.sorted(), permission = "GitHub workspace and operation policy", assigned = false)
            }
        }

        private fun nativeEntry(tool: ResolvedAgentTool): ProfileToolEntry {
            val def = tool.tool.definition
            return ProfileToolEntry(def.name, tool.modelToolName, def.description, GitHubOperationTool.operationName(def.name) ?: def.discoveryPresetId ?: "App", def.contractSchema, dependencies = def.dependsOn.sorted(), permission = tool.connectionUid ?: "Profile tool policy", assigned = true)
        }
    }
}
