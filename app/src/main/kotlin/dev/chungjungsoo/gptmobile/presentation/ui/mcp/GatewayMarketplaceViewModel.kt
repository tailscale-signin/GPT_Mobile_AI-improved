package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlSnapshot
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayOfflinePlugins
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginFailure
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPluginRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.OFFLINE_PLUGIN_PATH
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.studio.GatewayImageMarket
import dev.chungjungsoo.gptmobile.studio.GatewayImageOffer
import dev.chungjungsoo.gptmobile.studio.StudioHttpFailure
import dev.chungjungsoo.gptmobile.studio.StudioManager
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioProviders
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.imageMarket
import dev.chungjungsoo.gptmobile.studio.mesh.MeshDownload
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshManager
import dev.chungjungsoo.gptmobile.studio.studioProfileMatches
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
internal class GatewayMarketplaceViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingRepository,
    private val controls: GatewayControlRepository,
    private val mesh: MeshManager,
    private val studio: StudioManager,
    privacy: PrivacyModeStore
) : ViewModel() {
    val privacyState = privacy.state
    val profiles = settings.observePlatformV2s().map { all ->
        val unique = all.groupingBy { it.uid }.eachCount()
        all.filter { unique[it.uid] == 1 && studioProfileMatches(it, StudioRoute.GATEWAY) && !settings.providerActivationRequired(it) }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val providers by lazy { StudioProviders(context) }
    private val changes = Mutex()
    private val writing = Mutex()

    private suspend fun current(expected: PlatformV2): PlatformV2 {
        PrivacyModeStore.requireUnprotectedTransport()
        val pc = settings.fetchPlatformV2s().single { it.uid == expected.uid }
        check(studioProfileMatches(pc, StudioRoute.GATEWAY) && !settings.providerActivationRequired(pc))
        check(ConfiguredDispatchAuthority.profileRevision(pc) == ConfiguredDispatchAuthority.profileRevision(expected))
        PrivacyModeStore.requireUnprotectedTransport()
        return pc
    }

    // Once tapped, the command belongs to this screen's ViewModel. Rotation only queues a status read.
    private suspend fun <T> request(pc: PlatformV2, write: Boolean, block: suspend (PlatformV2) -> T): T {
        if (!write) return withContext(Dispatchers.IO) { changes.withLock { block(current(pc)) } }
        return viewModelScope.async(Dispatchers.IO) {
            // A periodic status read may be in progress when the user taps Install.
            if (!writing.tryLock()) throw GatewayPluginFailure(409)
            try {
                changes.withLock { block(current(pc)) }
            } finally {
                writing.unlock()
            }
        }.await()
    }

    suspend fun owner(pc: PlatformV2) = request(pc, false) {
        if (GitHubAutonomousEngineeringPolicy.supportsSavedJobs(it)) controls.marketplaceOwner(it) else null
    }

    suspend fun plugins(
        pc: PlatformV2,
        owner: GatewayControlSnapshot?,
        offline: GatewayOfflinePlugins,
        command: GatewayPluginRequest?
    ) = request(pc, command != null) { current ->
        if (owner != null) {
            controls.plugins(current, owner, command)
        } else {
            val client = providers.transport(current, StudioRoute.GATEWAY, directImageGateway = true)
            offline.exchange(command) { body ->
                try {
                    client.json(OFFLINE_PLUGIN_PATH, body)
                } catch (error: StudioHttpFailure) {
                    throw GatewayPluginFailure(error.code, direct = true)
                }
            }
        }
    }

    // A new PC can install its first model before it has any renderable engines.
    suspend fun meshTarget(pc: PlatformV2) = request(pc, false) {
        val client = providers.transport(it, StudioRoute.GATEWAY, directImageGateway = true)
        MeshEngine(it.uid, client.authority, it.name, false, emptyList())
    }

    suspend fun meshes(pc: PlatformV2, engine: MeshEngine, action: MeshDownload?) = request(pc, action != null) {
        check(it.uid == engine.uid)
        mesh.downloads(engine, action)
    }

    suspend fun images(pc: PlatformV2, market: GatewayImageMarket?, offer: GatewayImageOffer?) = request(pc, offer != null) {
        check(StudioPreferences.read(context).imageEnabled)
        if (offer == null) {
            providers.imageMarket(it, authority = market?.authority)
        } else {
            check(market != null && market.profileUid == it.uid && market.offers.single { row -> row.id == offer.id } == offer)
            studio.changeImageMarket(market, if (offer.active) "pause" else "install", offer.id)
        }
    }
}
