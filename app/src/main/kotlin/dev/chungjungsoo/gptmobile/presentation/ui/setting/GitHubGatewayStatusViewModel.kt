package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardClient
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardMonitor
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardState
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardTarget
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDiagnosticPage
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDiagnosticStatus
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayNetworkRecoveryMonitor
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResourceHistoryStore
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayDashboardTarget
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@HiltViewModel
internal class GitHubGatewayStatusViewModel @Inject constructor(private val settings: SettingRepository, private val client: GatewayDashboardClient, networkRecovery: GatewayNetworkRecoveryMonitor, private val runDao: dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao, historyStore: GatewayResourceHistoryStore) : ViewModel() {
    private val monitor = GatewayDashboardMonitor(client, networkRecovery.routeAvailable, historyStore)
    private val mutable = MutableStateFlow(GatewayDashboardState())
    val state = mutable.asStateFlow()
    private val mutableDiagnostics = MutableStateFlow(GatewayDiagnosticViewState())
    val diagnostics = mutableDiagnostics.asStateFlow()
    private var rowsJob: Job? = null
    private var inventoryJob: Job? = null
    private val mutableInventory = MutableStateFlow(GatewayCapabilityInventory())
    val inventory = mutableInventory.asStateFlow()

    fun refreshInventory() {
        val target = mutable.value.target ?: return
        if (target.config == null) return
        inventoryJob?.cancel()
        val previous = mutableInventory.value.takeIf { it.identity == target.identity }
        mutableInventory.value = GatewayCapabilityInventory(target.identity, previous?.observation, loading = true)
        inventoryJob = viewModelScope.launch {
            val result = readInventory(target, previous)
            if (mutable.value.target?.identity == target.identity) mutableInventory.value = result
        }
    }

    suspend fun readInventory(target: GatewayDashboardTarget, previous: GatewayCapabilityInventory?): GatewayCapabilityInventory {
        val config = target.config ?: return GatewayCapabilityInventory(target.identity, error = target.problem)
        val cached = previous?.takeIf { it.identity == target.identity }?.observation
        return try {
            val observed = client.readToolInventory(config)
            GatewayCapabilityInventory(target.identity, observed ?: cached, error = if (observed == null) "Tool inventory endpoint is unavailable." else null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardAccessDenied) {
            GatewayCapabilityInventory(target.identity, error = "The selected connection cannot read this tool inventory.")
        } catch (_: Exception) {
            GatewayCapabilityInventory(target.identity, cached, error = "The tool inventory could not be verified.")
        }
    }

    init {
        viewModelScope.launch {
            combine(GatewayClientDiagnostics.diagnosticStatus, state) { _, gateway -> gateway.target?.config }.collectLatest { config ->
                val observation = config?.let { GatewayClientDiagnostics.diagnosticStatusFor(it) } ?: GatewayDiagnosticStatus()
                val previous = mutableDiagnostics.value
                val changed = previous.status.routeDigest != observation.routeDigest || previous.status.sessionId != observation.sessionId
                mutableDiagnostics.value = if (changed || observation.captureState == "private_session") {
                    GatewayDiagnosticViewState(status = observation)
                } else {
                    previous.copy(status = observation)
                }
                if (changed && observation.sessionId != null && observation.captureState != "private_session") loadDiagnosticPage(0)
            }
        }
    }

    fun refresh() {
        val config = mutable.value.target?.config
        config?.let(GatewayClientDiagnostics::refreshDiagnostics)
        client.refresh(config)
        monitor.refresh()
        loadDiagnosticPage(0)
    }

    fun diagnosticFilter(filter: String) {
        if (filter !in setOf("failures", "all", "performance", "model_tools")) return
        mutableDiagnostics.value = mutableDiagnostics.value.copy(filter = filter, traceId = null)
        loadDiagnosticPage(0)
    }

    fun diagnosticTrace(trace: String?) {
        if (trace != null && !Regex("[a-f0-9]{32}").matches(trace)) return
        mutableDiagnostics.value = mutableDiagnostics.value.copy(traceId = trace, filter = "all")
        loadDiagnosticPage(0)
    }

    fun loadDiagnosticPage(offset: Int) {
        val config = mutable.value.target?.config ?: return
        val identity = mutable.value.target?.identity
        val selected = mutableDiagnostics.value
        rowsJob?.cancel()
        rowsJob = viewModelScope.launch {
            mutableDiagnostics.value = mutableDiagnostics.value.copy(loading = true, error = null)
            try {
                val stages = when (selected.filter) {
                    "performance" -> setOf("renderer", "network", "model_queue", "model_load", "prefill", "decode")
                    "model_tools" -> setOf("model_queue", "model_load", "prefill", "decode", "mcp_discovery", "mcp_call", "operation_dispatch", "operation_reconciliation", "terminal_delivery")
                    else -> emptySet()
                }
                val page = GatewayClientDiagnostics.diagnosticPage(config, offset, selected.filter == "failures", selected.traceId, stages)
                if (mutable.value.target?.identity == identity) mutableDiagnostics.value = mutableDiagnostics.value.copy(page = page, offset = offset, loading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (mutable.value.target?.identity == identity) mutableDiagnostics.value = mutableDiagnostics.value.copy(loading = false, error = "Diagnostic evidence is unavailable. Check capture and storage status.")
            }
        }
    }

    suspend fun exportDiagnostics(cacheDirectory: File): File {
        val selected = mutable.value.target ?: throw java.io.IOException("DIAGNOSTIC_SOURCE_UNAVAILABLE")
        val config = selected.config ?: throw java.io.IOException("DIAGNOSTIC_SOURCE_UNAVAILABLE")
        return dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportGate.run {
            val target = File(cacheDirectory, "diagnostics/gateway-session-${java.util.UUID.randomUUID()}.zip")
            val rows = runDao.gatewayDiagnosticStates(config.apiUrl, selected.selectedProfileUid)
            val inventory = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayRunDiagnosticInventory(rows)
            val result = GatewayClientDiagnostics.exportDiagnostics(target, config, inventory)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                target.parentFile?.listFiles()?.filter { it.name.startsWith("gateway-session-") && it.extension == "zip" }
                    ?.sortedByDescending(File::lastModified)?.drop(3)?.forEach(File::delete)
            }
            result
        }
    }

    suspend fun observe(profileUid: String) {
        combine(settings.observePlatformV2s(), settings.observeFeatureSettings()) { profiles, features ->
            gatewayDashboardTarget(profileUid, profiles, features.githubProfileOverrides[profileUid]?.engineeringGatewayProfileUid)
        }.distinctUntilChanged().collectLatest { target ->
            inventoryJob?.cancel()
            mutableInventory.value = GatewayCapabilityInventory()
            monitor.observe(target, mutable.value) { mutable.value = it }
        }
    }
}

internal data class GatewayCapabilityInventory(
    val identity: String? = null,
    val observation: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayToolInventory? = null,
    val loading: Boolean = false,
    val error: String? = null
)

internal data class GatewayDiagnosticViewState(
    val status: GatewayDiagnosticStatus = GatewayDiagnosticStatus(),
    val page: GatewayDiagnosticPage = GatewayDiagnosticPage(emptyList(), null, 0),
    val filter: String = "failures",
    val traceId: String? = null,
    val offset: Int = 0,
    val loading: Boolean = false,
    val error: String? = null
)
