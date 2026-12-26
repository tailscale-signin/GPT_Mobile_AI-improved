package dev.chungjungsoo.gptmobile.data.network.gateway

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.AgentRunCoordinator
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRecoveryObserver
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository
import dev.chungjungsoo.gptmobile.data.github.forgetVerifiedGateway
import dev.chungjungsoo.gptmobile.data.github.rememberVerifiedGateway
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.readiness.ApplicationVisibility
import dev.chungjungsoo.gptmobile.data.repository.ChatRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Reconciles durable Gateway jobs when Android regains internet or a local-network route.
 *
 * The Gateway already owns the durable remote job. This monitor only asks the
 * coordinator to reconcile local Room state with that remote job; it never
 * replays the user's prompt or starts a second agent runtime.
 */
@Singleton
class GatewayNetworkRecoveryMonitor @Inject internal constructor(
    @param:ApplicationContext private val context: Context,
    private val agentRunCoordinator: AgentRunCoordinator,
    private val chatRepository: ChatRepository,
    private val settings: SettingRepository,
    private val researchArchive: dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository,
    private val repositoryIndexes: dev.chungjungsoo.gptmobile.data.github.GatewayIndexSyncService,
    private val engineering: GatewayEngineeringRepository,
    private val controls: Provider<GatewayControlRepository>,
    private val marketplace: Provider<PairedMarketplaceSync>? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val routeRevision = AtomicLong()
    private val routeRevisionState = MutableStateFlow(0L)
    internal val routeChanges = routeRevisionState.asStateFlow()
    private val connectivityManager by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private val recoveryPolling by lazy {
        GatewayRecoveryPoller(
            scope,
            hasPending = {
                hasEligibleGatewayRecovery(chatRepository.getRecoverableGatewayRuns(), settings.fetchPlatformV2s(), agentRunCoordinator.activeRuns.value.keys)
            },
            reconcile = { agentRunCoordinator.recoverInterruptedGatewayRuns() },
            onFailure = { error ->
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "RECOVERY_POLL_FAILED · reason=${error.javaClass.simpleName} · action=saved_jobs_retained", "W")
            }
        )
    }
    private val engineeringRecovery by lazy {
        GatewayEngineeringRecoveryObserver(
            scope,
            awaitReady = { dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.awaitReady() },
            restorePeriodic = engineering::restoreObserver,
            observe = engineering::observePassive,
            onFailure = { error ->
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GatewayObserver", "RECOVERY_DEFERRED · reason=${error.javaClass.simpleName} · action=saved_jobs_retained", "W")
            }
        )
    }
    internal val routeAvailable get() = recoveryPolling.routeAvailable

    @Volatile
    private var validatedNetwork: Network? = null

    @Volatile
    private var routeIdentity: Int? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            // Route and DNS changes can occur without replacing the default Network.
            // Keep only an in-memory identity, never private addresses in diagnostics.
            val identity = 31 * network.hashCode() + linkProperties.hashCode()
            if (routeIdentity != identity) {
                routeIdentity = identity
                dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.networkChanged()
                if (dev.chungjungsoo.gptmobile.BuildConfig.MCP_ROUTE_RECOVERY) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
                if (validatedNetwork == network) {
                    resumeResearchOutbox()
                    recoveryPolling.wake()
                    engineeringRecovery.wake()
                }
                routeRevisionState.value = routeRevision.incrementAndGet()
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val validated = networkCapabilities.hasGatewayRoute()
            if (validated && validatedNetwork != network) {
                validatedNetwork = network
                dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.networkChanged()
                if (dev.chungjungsoo.gptmobile.BuildConfig.MCP_ROUTE_RECOVERY) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
                resumeResearchOutbox()
                recoveryRouteChanged(true)
                routeRevisionState.value = routeRevision.incrementAndGet()
            } else if (!validated && validatedNetwork == network) {
                validatedNetwork = null
                recoveryRouteChanged(false)
                routeRevisionState.value = routeRevision.incrementAndGet()
            } else if (validated) {
                // Metering can change without replacing the current Network.
                engineeringRecovery.wake()
            }
        }

        override fun onLost(network: Network) {
            routeIdentity = null
            dev.chungjungsoo.gptmobile.data.readiness.ReadinessHints.networkChanged()
            if (dev.chungjungsoo.gptmobile.BuildConfig.MCP_ROUTE_RECOVERY) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkChanged()
            if (validatedNetwork == network) {
                validatedNetwork = null
                recoveryRouteChanged(false)
            }
            routeRevisionState.value = routeRevision.incrementAndGet()
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return

        try {
            val active = connectivityManager.activeNetwork
            val capabilities = active?.let(connectivityManager::getNetworkCapabilities)
            validatedNetwork = active?.takeIf { capabilities?.hasGatewayRoute() == true }
            connectivityManager.registerDefaultNetworkCallback(callback)
        } catch (failure: Exception) {
            started.set(false)
            throw failure
        }

        recoveryRouteChanged(validatedNetwork != null)
        routeRevisionState.value = routeRevision.incrementAndGet()
        scope.launch {
            // A run becoming interrupted on an unchanged network must also wake
            // recovery. Ignore token/progress updates while its live owner exists.
            agentRunCoordinator.activeRuns.map { it.keys.toSet() }.distinctUntilChanged().collect { recoveryPolling.wake() }
        }
        scope.launch {
            engineering.observationRequests.collect { engineeringRecovery.wake() }
        }
        scope.launch {
            val automatic = settings.observeFeatureSettings().map { it.gatewayAutomatic }.distinctUntilChanged()
            kotlinx.coroutines.flow.combine(routeChanges, ApplicationVisibility.visibility, automatic) { _, visible, enabled ->
                visible && enabled && validatedNetwork != null
            }.collectLatest { allowed ->
                if (allowed) {
                    kotlinx.coroutines.delay(500)
                    try {
                        refreshSavedOwners()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A locked vault or unavailable profile store can wait for the next foreground event.
                    }
                }
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(routeAvailable, routeChanges) { available, revision -> available to revision }
                .collectLatest { (available, _) ->
                    if (available) {
                        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                            val nextCheckMillis = try {
                                repositoryIndexes.synchronizeKnownRepositories()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("RepositoryIndex", "SYNC_SLICE_DEFERRED · reason=${failure.javaClass.simpleName}", "W")
                                dev.chungjungsoo.gptmobile.data.github.GatewayIndexSyncPolicy.NORMAL_INTERVAL_MILLIS
                            }
                            kotlinx.coroutines.delay(nextCheckMillis)
                        }
                    }
                }
        }
    }

    /** A foreground launch or Wi-Fi change may recheck a saved owner, never initiate pairing. */
    private suspend fun refreshSavedOwners() {
        if (PrivacyModeStore.active() || PrivacyModeStore.auditPolicySnapshot()?.enabled != false) return
        var connected = false
        for (profile in settings.fetchPlatformV2s().filter(GatewayChatProfilePolicy::supportsConnection)) {
            if (ApplicationVisibility.isBackgrounded ||
                validatedNetwork == null ||
                !settings.getFeatureSettings().gatewayAutomatic ||
                PrivacyModeStore.active() ||
                PrivacyModeStore.auditPolicySnapshot()?.enabled != false
            ) {
                return
            }
            val state = try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) { controls.get().refreshExistingOwner(profile) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: continue
            if (state.phase == GatewayControlPhase.REVOKED) {
                settings.forgetVerifiedGateway(profile)
                continue
            }
            val snapshot = state.snapshot ?: continue
            if (state.writable && state.engineeringBindingConfirmed && canRememberGatewayOwner(profile.apiUrl, snapshot.principalId)) {
                settings.rememberVerifiedGateway(profile, snapshot.installationId, snapshot.principalId)
                connected = true
            }
        }
        if (connected) marketplace?.get()?.requestSync()
    }

    /** Android may resume on the same Network without delivering a fresh callback. */
    fun onForeground() {
        try {
            start()
            val active = connectivityManager.activeNetwork
            val capabilities = active?.let(connectivityManager::getNetworkCapabilities)
            validatedNetwork = active?.takeIf { capabilities?.hasGatewayRoute() == true }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            validatedNetwork = null
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GatewayObserver", "FOREGROUND_ROUTE_UNAVAILABLE · reason=${failure.javaClass.simpleName} · action=saved_jobs_retained", "W")
        }
        recoveryRouteChanged(validatedNetwork != null)
        routeRevisionState.value = routeRevision.incrementAndGet()
    }

    private fun recoveryRouteChanged(available: Boolean) {
        recoveryPolling.routeChanged(available)
        engineeringRecovery.routeChanged(available)
    }

    private fun NetworkCapabilities.hasGatewayRoute() = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
        hasTransport(NetworkCapabilities.TRANSPORT_VPN)

    private fun resumeResearchOutbox() {
        scope.launch {
            try {
                dev.chungjungsoo.gptmobile.data.research.work.ResearchExaminationWorker.reconcile(context, researchArchive, reconsider = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                    "ResearchExamine",
                    "NETWORK_RECOVERY_ENQUEUE_FAILED · reason=${error.javaClass.simpleName} · action=durable_outbox_retained",
                    "W"
                )
            }
        }
    }
}
