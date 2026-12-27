package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.catalog.freeMcpPresets
import dev.chungjungsoo.gptmobile.data.database.dao.ToolConnectionDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentToolBinding
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionAuthType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnectionType
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.gatewayIdentityKey
import dev.chungjungsoo.gptmobile.data.github.verifiedAutomaticGateway
import dev.chungjungsoo.gptmobile.data.marketplace.MarketplaceMutations
import dev.chungjungsoo.gptmobile.data.marketplace.MarketplacePackageStore
import dev.chungjungsoo.gptmobile.data.marketplace.NativeMarketplaceRegistry
import dev.chungjungsoo.gptmobile.data.marketplace.NativePluginInstallation
import dev.chungjungsoo.gptmobile.data.marketplace.PublicCatalogAdapter
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val publicPresets = freeMcpPresets.associateBy { it.id }
private val publicAdapters = PublicCatalogAdapter.entries.associateBy { "optional-${it.provider}" }
private val pairedIds = (publicPresets.keys + publicAdapters.values.map { it.provider }).mapTo(mutableSetOf()) { "paired.$it" }

internal fun hasPairedAdapter(presetId: String) = presetId in publicPresets || presetId in publicAdapters

/** A renamed connection retains its provider. Manual, customized and authenticated connections stay local. */
internal fun pairedProvider(connection: ToolConnection): String? {
    if (connection.type != ToolConnectionType.MCP || connection.marketplaceOrigin != "MARKETPLACE") return null
    val preset = publicPresets[connection.marketplaceProviderId ?: return null] ?: return null
    if (connection.endpointUrl != preset.defaultEndpoint ||
        connection.allowCleartext ||
        connection.authType != ToolConnectionAuthType.NONE ||
        connection.secretRef != null ||
        connection.oauthClientId != null ||
        ToolServiceCatalog.forConnection(connection).id != "service:${preset.id}"
    ) {
        return null
    }
    return preset.id
}

/** No endpoint, credential, alias, tool grants or conversation data are part of the configuration protocol. */
internal fun pairedMarketplaceTargets(
    native: Map<String, NativePluginInstallation>,
    connections: List<ToolConnection>,
    settings: AppFeatureSettings,
    profileUid: String? = null
): Map<String, Boolean> = buildMap {
    fun enabled(id: String) = if (profileUid == null) settings.isToolPluginEnabled(id) else settings.isToolPluginEnabledForProfile(profileUid, id)
    for ((id, installation) in native) {
        val adapter = publicAdapters[id] ?: continue
        val entry = GitHubMarketplaceCatalog.find(id) ?: continue
        val active = installation.enabled &&
            installation.ready(entry) &&
            enabled(id) &&
            enabled(ToolServiceCatalog.forPackage(entry).id) &&
            adapter.operation !in installation.disabledOperations &&
            enabled(ToolPluginId.nativeOperation(id, adapter.operation))
        put("paired.${adapter.provider}", active)
    }
    for (connection in connections) {
        val provider = pairedProvider(connection) ?: continue
        val id = "paired.$provider"
        val active = settings.remoteMcpConnections &&
            enabled(ToolServiceCatalog.forConnection(connection).id) &&
            enabled(ToolPluginId.connection(connection.connectionUid))
        put(id, get(id) == true || active)
    }
}

/** Discovery only lists schemas. Invocation requires this exact tool on a still-enabled saved connection. */
internal fun pairedMcpAllowed(
    profileUid: String,
    provider: String,
    input: String,
    connections: List<ToolConnection>,
    bindings: List<AgentToolBinding>,
    settings: AppFeatureSettings
): Boolean {
    if (provider !in publicPresets || !settings.remoteMcpConnections || input.toByteArray().size !in 1..PLUGIN_INPUT_BYTES) return false
    val request = runCatching { Json.parseToJsonElement(input) as? JsonObject }.getOrNull() ?: return false
    val eligible = connections.filter { connection ->
        pairedProvider(connection) == provider &&
            settings.isToolPluginEnabledForProfile(profileUid, ToolServiceCatalog.forConnection(connection).id) &&
            settings.isToolPluginEnabledForProfile(profileUid, ToolPluginId.connection(connection.connectionUid))
    }
    if (eligible.isEmpty()) return false
    if (request["action"] == JsonPrimitive("discover")) {
        val names = request["names"] as? JsonArray ?: return false
        return request.keys == setOf("action", "names") &&
            names.size in 1..128 &&
            names.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() }
    }
    val name = request["name"] as? JsonPrimitive ?: return false
    if (!name.isString ||
        name.content.isBlank() ||
        request["arguments"] !is JsonObject ||
        request.keys != setOf("name", "arguments", "expected")
    ) {
        return false
    }
    return bindings.any { binding ->
        binding.profileUid == profileUid && binding.toolName == name.content && eligible.any { it.connectionUid == binding.connectionUid }
    }
}

data class PairedMarketplaceStatus(val message: String, val canRetry: Boolean = false)

/**
 * Re-read the catalog on every attempt, including a reconnect after losing an acknowledgement.
 * Only the bound owner may modify its own registrations. A manual change releases management.
 */
internal suspend fun reconcilePairedPlugins(
    desired: Map<String, Boolean>,
    owner: String,
    exchange: suspend (GatewayPluginRequest?) -> GatewayPluginCatalog
): Boolean = reconcilePairedPlugins(desired, owner, null, exchange)

/** Null means an older PC. A PC offer never grants access or takes over an existing manual installation. */
internal suspend fun reconcilePairedPlugins(
    desired: Map<String, Boolean>,
    owner: String,
    linkable: Set<String>?,
    exchange: suspend (GatewayPluginRequest?) -> GatewayPluginCatalog
): Boolean {
    require(desired.keys.all { it in pairedIds })
    var catalog = exchange(null)
    fun item(id: String) = catalog.plugins.singleOrNull { it.id == id }
    suspend fun update(action: String, id: String) {
        catalog = exchange(GatewayPluginRequest(action, id, managedBy = owner))
    }
    // Restrict existing access before installing or enabling anything new.
    for (plugin in catalog.plugins.filter { it.id in pairedIds && it.managedBy == owner }) {
        if (item(plugin.id)?.managedBy != owner) continue
        when {
            plugin.id !in desired -> update("remove", plugin.id)
            desired[plugin.id] == false && plugin.state == "enabled" -> update("disable", plugin.id)
        }
    }
    for ((id, active) in desired) {
        val existing = item(id) ?: continue
        // A deliberate PC-side removal must survive reconnect, even when the phone keeps its copy.
        if (existing.skipAutoInstall) continue
        val mayLink = active && linkable != null && id in linkable
        if (existing.state == "available") {
            // Use the same grant check for fresh installs in case a PC offer appears after this read.
            update(existing.installAction(mayLink), id)
        } else if (existing.canLink && mayLink) {
            update("install_enable", id)
        }
        val installed = item(id) ?: continue
        if (active && installed.managedBy == owner && installed.state == "disabled") update("enable", id)
    }
    return desired.all { (id, active) ->
        val plugin = item(id)
        plugin?.skipAutoInstall == true || plugin?.managedBy == owner && plugin.state == if (active) "enabled" else "disabled"
    } &&
        catalog.plugins.none { it.id in pairedIds && it.managedBy == owner && it.id !in desired }
}

/** Ignore a missing or manually managed provider without dropping other eligible grants. */
internal fun GatewayPluginCatalog.confirmedSelection(owner: String, grants: JsonObject): JsonObject? {
    val ready = plugins.filter { it.state == "enabled" && it.managedBy == owner }.associateBy { it.id }
    val selected = grants.mapNotNull { (provider, grant) ->
        val installed = ready["paired.$provider"] ?: return@mapNotNull null
        val fields = grant as? JsonObject ?: return@mapNotNull null
        val tools = fields["tools"] as? JsonArray ?: return@mapNotNull null
        val filtered = tools.filter { it is JsonPrimitive && it.isString && it.content in installed.reviewed }
        if (filtered.isEmpty()) return@mapNotNull null
        provider to JsonObject(fields + ("tools" to JsonArray(filtered)))
    }.toMap()
    return selected.takeIf { it.isNotEmpty() }?.let(::JsonObject)
}

/**
 * The app's saved installations are the desired state. No offline command or tool input is queued.
 * Requests coalesce, survive navigation and are reconstructed by the foreground reconnect monitor.
 */
@Singleton
class PairedMarketplaceSync @Inject internal constructor(
    private val settings: SettingRepository,
    private val controls: GatewayControlRepository,
    private val registry: NativeMarketplaceRegistry,
    private val packages: MarketplacePackageStore,
    private val connections: ToolConnectionDao
) {
    private val mutableStatus = MutableStateFlow<PairedMarketplaceStatus?>(null)
    val status = mutableStatus.asStateFlow()
    private val serial = Mutex()
    private val revision = AtomicLong()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        worker.launch {
            for (signal in wake) {
                try {
                    refreshAll()
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    mutableStatus.value = waiting
                }
            }
        }
    }

    fun requestSync() {
        revision.incrementAndGet()
        wake.trySend(Unit)
    }

    private fun allowed() = !PrivacyModeStore.active() && PrivacyModeStore.auditPolicySnapshot()?.enabled == false

    private suspend fun profile(uid: String) = settings.fetchPlatformV2s().singleOrNull { it.uid == uid }
        ?.takeIf(GatewayChatProfilePolicy::supportsConnection)

    /** A remembered owner remains bound while offline. Never downgrade an offline tool call to another route. */
    suspend fun isBound(profileUid: String): Boolean = withContext(Dispatchers.IO) {
        val current = profile(profileUid) ?: return@withContext false
        controls.hasSavedPluginOwner(current)
    }

    private suspend fun refreshAll() {
        val features = settings.getFeatureSettings()
        val profiles = settings.fetchPlatformV2s().filter {
            GatewayChatProfilePolicy.supportsConnection(it) && gatewayExclusiveConnectionKey(it.uid, it.apiUrl) in features.gatewayVerifiedConnections
        }
        if (profiles.isEmpty() || !features.gatewayAutomatic) {
            mutableStatus.value = if (profiles.isEmpty()) null else PairedMarketplaceStatus("Automatic Gateway sync is off in Settings.")
            return
        }
        if (!allowed()) {
            mutableStatus.value = PairedMarketplaceStatus("Gateway sync is paused for privacy.")
            return
        }
        mutableStatus.value = PairedMarketplaceStatus("Checking paired Gateway plugins…")
        val completed = profiles.count { synchronize(it) }
        mutableStatus.value = when {
            completed == profiles.size -> PairedMarketplaceStatus("Eligible plugins synced · PC removals and profile permissions respected")
            completed > 0 -> PairedMarketplaceStatus("Gateway sync incomplete · $completed of ${profiles.size} connected", true)
            else -> waiting
        }
    }

    internal suspend fun availableSelection(profileUid: String, grants: JsonObject): JsonObject? = withContext(Dispatchers.IO) {
        val current = profile(profileUid) ?: return@withContext null
        val owner = liveOwner(current)
        suspend fun confirmed(): JsonObject? {
            requireCurrent(current, owner, automatic = false)
            val catalog = controls.plugins(current, owner, null) as GatewayPluginCatalog
            return catalog.confirmedSelection(owner.managementKey(), grants)
        }
        val saved = confirmed()
        if (saved == grants || !settings.getFeatureSettings().verifiedAutomaticGateway(current, owner.installationId, owner.principalId)) {
            return@withContext saved
        }
        synchronize(current)
        confirmed()
    }

    private suspend fun synchronize(profile: PlatformV2): Boolean = try {
        withTimeoutOrNull(30_000) {
            serial.withLock {
                val observed = revision.get()
                val owner = liveOwner(profile)
                val (desired, linkable) = syncTargets(profile, owner.offersInstallAndEnable)
                reconcilePairedPlugins(desired, owner.managementKey(), linkable) { request ->
                    check(revision.get() == observed)
                    requireCurrent(profile, owner, automatic = true)
                    controls.plugins(profile, owner, request) as GatewayPluginCatalog
                } &&
                    revision.get() == observed
            }
        } ?: false
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    /** Only for already authorized operations. Never retry a tool invocation or substitute a local call. */
    suspend fun runPaired(profileUid: String, provider: String, input: String): String = withContext(Dispatchers.IO) {
        val id = "paired.$provider"
        require(id in pairedIds)
        val current = requireNotNull(profile(profileUid))
        check(!current.disableAllTools && !current.disableRemoteTools)
        val owner = liveOwner(current)
        requireCurrent(current, owner, automatic = false)
        suspend fun registration() = (controls.plugins(current, owner, null) as GatewayPluginCatalog).plugins.single { it.id == id }
        var item = registration()
        check(!item.skipAutoInstall)
        if (item.canLink || item.state == "available" || item.state == "disabled" && item.managedBy == owner.managementKey()) {
            // An approved call can race the automatic setup worker or follow an offline save.
            // Reconcile the installation only; never submit the actual tool call more than once.
            synchronize(current)
            item = registration()
        }
        check(item.state == "enabled" && item.managedBy == owner.managementKey())
        if (provider in publicPresets) {
            MarketplaceMutations.mutex.withLock {
                check(
                    pairedMcpAllowed(
                        profileUid,
                        provider,
                        input,
                        connections.listConnections(),
                        connections.listBindingsByProfile(profileUid),
                        settings.getFeatureSettings()
                    )
                )
            }
        } else {
            check(targets(profileUid)[id] == true)
        }
        requireCurrent(current, owner, automatic = false)
        val request = GatewayPluginRequest("run", id, input, owner.managementKey())
        (controls.plugins(current, owner, request) as GatewayPluginOutput).output
    }

    private suspend fun liveOwner(profile: PlatformV2): GatewayControlSnapshot {
        check(allowed() && this.profile(profile.uid) == profile)
        val state = requireNotNull(controls.refreshExistingOwner(profile))
        check(state.writable && state.engineeringBindingConfirmed && state.pendingCommand == null)
        return requireNotNull(state.snapshot).also { check(it.offersPlugins && canRememberGatewayOwner(profile.apiUrl, it.principalId)) }
    }

    private suspend fun requireCurrent(expected: PlatformV2, owner: GatewayControlSnapshot, automatic: Boolean) {
        check(allowed() && profile(expected.uid) == expected)
        val features = settings.getFeatureSettings()
        val saved = features.gatewayVerifiedConnections[gatewayExclusiveConnectionKey(expected.uid, expected.apiUrl)]
        if (saved != null) check(saved == gatewayIdentityKey(owner.installationId, owner.principalId))
        if (automatic) check(features.verifiedAutomaticGateway(expected, owner.installationId, owner.principalId))
    }

    private suspend fun targets(profileUid: String? = null) = MarketplaceMutations.mutex.withLock {
        val native = registry.load().filterKeys { it in publicAdapters }
        val installed = if (native.isEmpty()) emptyMap() else native - packages.pendingRemovalIds()
        pairedMarketplaceTargets(installed, connections.listConnections(), settings.getFeatureSettings(), profileUid)
    }

    /** Read desired state and eligibility under the same lock. Phone installs follow global choices.
     * Linking an existing PC offer also requires access on this profile and, for MCP, a tool binding.
     * Invocation still checks every individual grant. */
    private suspend fun syncTargets(profile: PlatformV2, instant: Boolean) = MarketplaceMutations.mutex.withLock {
        val native = registry.load().filterKeys { it in publicAdapters }
        val installed = if (native.isEmpty()) emptyMap() else native - packages.pendingRemovalIds()
        val saved = connections.listConnections()
        val features = settings.getFeatureSettings()
        val desired = pairedMarketplaceTargets(installed, saved, features)
        val linkable = when {
            !instant -> null
            profile.disableAllTools || profile.disableRemoteTools || desired.none { it.value } -> emptySet()
            else -> {
                val bindings = connections.listBindingsByProfile(profile.uid).mapNotNull { it.connectionUid }.toSet()
                pairedMarketplaceTargets(installed, saved.filter { it.connectionUid in bindings }, features, profile.uid)
                    .filterValues { it }.keys
            }
        }
        desired to linkable
    }

    private fun GatewayControlSnapshot.managementKey() = gatewayControlDigest("$installationId|$principalId")

    private companion object {
        val waiting = PairedMarketplaceStatus("Gateway sync pending. Check owner access, connectivity and plugin support on the PC.", true)
    }
}
