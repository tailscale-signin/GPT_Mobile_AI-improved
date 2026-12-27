package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.localruntime.DiagnosticsTelemetryProvider
import dev.chungjungsoo.gptmobile.data.localruntime.QnnEnvironment
import dev.chungjungsoo.gptmobile.data.model.AppFeature
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.DebugMetric
import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugDiagnosticsScreen(
    settingViewModel: SettingViewModelV2,
    onNavigationClick: () -> Unit,
    onStatisticsClick: () -> Unit,
    onBenchmarksClick: () -> Unit,
    viewModel: DebugDiagnosticsViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    initialFocus: String = "",
    toolConnectionsViewModel: ToolConnectionsViewModel = hiltViewModel(),
    onOpenAuditConnection: ((String) -> Unit)? = null,
    onOpenAuditGatewayProfile: ((String) -> Unit)? = null
) {
    val toolHealth by toolConnectionsViewModel.uiState.collectAsStateWithLifecycle()
    val analytics by viewModel.analytics.collectAsStateWithLifecycle()
    val settings by settingViewModel.featureSettings.collectAsStateWithLifecycle()
    val runtime by settingViewModel.localRuntimeState.collectAsStateWithLifecycle()
    val debugEnabled by settingViewModel.debugMode.collectAsStateWithLifecycle()
    var workspaceTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedTab by rememberSaveable {
        mutableIntStateOf(
            when (initialFocus) {
                "health" -> 4
                "runs" -> 1
                "logs" -> 2
                "", "live" -> 0
                else -> 3
            }
        )
    }
    var frozen by remember { mutableStateOf<DebugAnalyticsState?>(null) }
    val diagnosticsList = rememberLazyListState()
    LaunchedEffect(initialFocus, selectedTab) {
        if (selectedTab == 3) DebugMetric.entries.indexOfFirst { it.name == initialFocus }.takeIf { it >= 0 }?.let { diagnosticsList.scrollToItem(it + 2) }
    }
    val state = frozen ?: analytics
    val live = workspaceTab == 0 && frozen == null && selectedTab == 0
    val now = rememberLiveClock(live)
    val hardware = rememberLiveHardware(runtime.backend?.displayName ?: "Idle", runtime.engineSpec?.accelerator ?: "None", live)
    val activeRequests = remember(state.invocations) { state.invocations.filter { it.status == "RUNNING" } }
    val retainedTools = remember(state.recentToolEvents) { state.recentToolEvents.distinctBy { it.eventId } }
    val activeTools = remember(retainedTools) { retainedTools.filter { it.status == ToolEventStatus.RUNNING || it.status == ToolEventStatus.PENDING } }
    val requestsByRun = remember(state.invocations) { state.invocations.groupBy { it.parentRunId } }
    val toolsByRun = remember(retainedTools) { retainedTools.groupBy { it.runId } }
    val retainedRuns = remember(state.recentRuns) { state.recentRuns.distinctBy { it.runId } }
    Scaffold(modifier = modifier.fillMaxSize(), topBar = {
        TopAppBar(title = { Text("Debug & Statistics") }, navigationIcon = {
            IconButton(onClick = onNavigationClick) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = MaterialTheme.colorScheme.primary) }
        }, actions = {
            if (workspaceTab == 0 && selectedTab == 0) TextButton(onClick = { frozen = if (frozen == null) analytics else null }) { Text(if (frozen == null) "Pause" else "Resume") }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            androidx.compose.material3.PrimaryTabRow(selectedTabIndex = workspaceTab) {
                listOf("Debug", "Statistics", "Benchmark").forEachIndexed { index, label ->
                    androidx.compose.material3.Tab(selected = workspaceTab == index, onClick = { workspaceTab = index }, text = { Text(label) })
                }
            }
            if (workspaceTab == 1) UsageStatisticsScreen(onBack = onNavigationClick, embedded = true)
            if (workspaceTab == 2) ProfileBenchmarkScreen(onBack = onNavigationClick, onUsage = { workspaceTab = 1 }, embedded = true, onOpenAuditConnection = onOpenAuditConnection, onOpenAuditGatewayProfile = onOpenAuditGatewayProfile)
            if (workspaceTab == 0) {
                LazyColumn(Modifier.fillMaxSize(), state = diagnosticsList, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    item { SettingsHero("Observatory", "Your AI, in focus", "${activeRequests.size} active requests · ${activeTools.size} tools · ${state.failedRuns} failed runs") }
                    item { SettingsTabs(listOf("Live", "Runs", "Logs", "Display", "Health"), selectedTab) { selectedTab = it } }
                    when (selectedTab) {
                        0 -> {
                            item {
                                DebugPanel(if (frozen == null) "Live session" else "Paused snapshot") {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Debug Mode", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                        SettingsHelpIcon("Open response Details to inspect diagnostics, delegation, reviewer, memory recall, and token comparisons.")
                                        Switch(debugEnabled, settingViewModel::updateDebugMode)
                                    }
                                    MetricLine("Active model requests / tools", "${activeRequests.size} / ${activeTools.size}")
                                    MetricLine("Recent runs / failed", "${state.recentRuns.size} / ${state.failedRuns}")
                                    MetricLine("Interrupted / canceled runs", "${state.recentRuns.count { it.status == AgentRunStatus.INTERRUPTED }} / ${state.recentRuns.count { it.status == AgentRunStatus.CANCELED }}")
                                    MetricLine("Provider completions", "${state.invocations.count { it.status == "COMPLETED" }} / ${state.invocations.size} recent requests")
                                    MetricLine("Memory queued / active", "${state.memoryQueued} / ${state.memoryRunning}")
                                    MetricLine("Saved locally · Indexing pending", state.memoryWaiting.toString())
                                    MetricLine("Memory jobs waiting for battery", state.memoryWaitingForBattery.toString())
                                    MetricLine("Semantic processing completed", state.memoryCompleted.toString())
                                    Text("Request completion and task completion are separate. Review and partial-output details remain attached to each response. Memory work waits for an on-device model and battery readiness.", style = MaterialTheme.typography.labelSmall)
                                    Text("Live values update once per second. Hardware samples every two seconds while this screen is visible.", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            item {
                                DebugPanel("Intelligence status") {
                                    IntelligenceStatusPanel(
                                        runIds = state.recentRuns.take(25).map { it.runId }.toSet(),
                                        invocations = state.invocations,
                                        paused = frozen != null
                                    )
                                }
                            }
                            if (activeRequests.isEmpty()) item { Text("No model request is running. Start a conversation to see live timing and token observations.", style = MaterialTheme.typography.bodyMedium) }
                            items(activeRequests, key = { "live-${it.id}" }) { request ->
                                DebugPanel(state.profileNames[request.profileUid] ?: request.model) { RequestDiagnostic(request, now, settings) }
                            }
                            items(activeTools, key = { "tool-${it.eventId}" }) { tool ->
                                DebugPanel(tool.modelToolName.ifBlank { tool.toolName }) {
                                    MetricLine("Status", tool.status.lowercase())
                                    MetricLine("Elapsed", tool.startedAt?.let { formatLatency((now - it * 1000).coerceAtLeast(0)) } ?: "Waiting")
                                    MetricLine("Connection", tool.connectionNameSnapshot ?: "Built in")
                                    Text("Run ${tool.runId} · call ${tool.callId}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            item { DebugPanel("This device") { hardware?.let { HardwareDiagnostic(it) } ?: Text("Reading device state…") } }
                        }
                        1 -> {
                            item { Text("Recent runs · up to 250", style = MaterialTheme.typography.titleMedium) }
                            items(retainedRuns, key = { it.runId }) { run ->
                                var expanded by rememberSaveable(run.runId) { mutableStateOf(false) }
                                val requests = requestsByRun[run.runId].orEmpty()
                                val tools = toolsByRun[run.runId].orEmpty()
                                Card(onClick = { expanded = !expanded }, shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(state.profileNames[run.profileUid] ?: run.modelSnapshot, color = modelChartColor(run.profileUid), fontWeight = FontWeight.SemiBold)
                                        Text("${run.modelSnapshot} · ${run.status.lowercase()}", style = MaterialTheme.typography.bodyMedium, color = if (run.status in setOf(AgentRunStatus.FAILED, AgentRunStatus.INTERRUPTED, AgentRunStatus.PARTIAL, AgentRunStatus.EVIDENCE_MISSING, AgentRunStatus.BLOCKED)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                        Text("${requests.size} recent requests · ${tools.size} retained tool calls", style = MaterialTheme.typography.labelSmall)
                                        if (expanded) {
                                            Text("Run ${run.runId}\nProvider ${run.providerSnapshot}\nChat ${run.chatId}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                            run.terminalError?.let { Text(DiagnosticRedactor.redact(it), color = MaterialTheme.colorScheme.error) }
                                            requests.forEach { RequestDiagnostic(it, now, settings) }
                                            tools.forEach { tool ->
                                                MetricLine(tool.modelToolName.ifBlank { tool.toolName }, tool.status.lowercase())
                                                tool.error?.let { Text(DiagnosticRedactor.redact(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                                            }
                                            if (requests.isEmpty()) Text("No individual request record in the latest 100. Full retained performance is available in Usage.", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            if (state.recentRuns.isEmpty()) item { Text("No recorded runs yet.") }
                        }
                        4 -> {
                            item {
                                SettingsPanel("Connection & Runtime Health") {
                                    Text("Health is observed from recorded runtime state and explicit connection checks. Catalog eligibility is not proof of a successful inference.", style = MaterialTheme.typography.bodySmall)
                                    MetricLine("Loaded local engine", runtime.engineSpec?.modelPath?.let { java.io.File(it).name } ?: "No engine loaded")
                                    MetricLine("Actual backend", runtime.backend?.displayName ?: "Not observed")
                                    MetricLine("Accelerator", runtime.engineSpec?.accelerator ?: "Not observed")
                                    runtime.fallbackReason?.let { Text(DiagnosticRedactor.redact(it), color = MaterialTheme.colorScheme.error) }
                                }
                            }
                            items(toolHealth.connections, key = { "health.${it.connectionUid}" }) { connection ->
                                val health = toolHealth.connectionHealth[connection.connectionUid]
                                SettingsPanel(connection.name) {
                                    MetricLine("Connection check", health?.status?.name ?: "Not checked")
                                    MetricLine("Last check", health?.checkedAt?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) } ?: "Not recorded")
                                    health?.message?.let { Text(DiagnosticRedactor.redact(it), style = MaterialTheme.typography.bodySmall) }
                                    TextButton(onClick = { toolConnectionsViewModel.probeConnection(connection) }, enabled = health?.status != ToolConnectionHealthStatus.CHECKING) { Text("Check connection") }
                                }
                            }
                            item {
                                SettingsPanel("Provider request evidence") {
                                    state.invocations.groupBy { it.provider }.forEach { (provider, requests) ->
                                        val last = requests.maxByOrNull { it.startedAt }
                                        MetricLine(provider, last?.let { "Latest recorded request: ${it.status}" } ?: "Not recorded")
                                    }
                                    Text("A completed historical request does not establish that a provider is reachable now.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        2 -> {
                            item { DebugCoveragePanel(settingViewModel::updateDebugMode) }
                            item {
                                SettingsPanel("Network capture") {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Network diagnostics", Modifier.weight(1f))
                                        Switch(
                                            checked = settings.diagnosticsCollection,
                                            onCheckedChange = { settingViewModel.updateFeature(AppFeature.DIAGNOSTICS, it) },
                                            modifier = Modifier.testTag("network_diagnostics").semantics { contentDescription = "Network diagnostics" }
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Detailed network headers", Modifier.weight(1f))
                                        Switch(
                                            checked = settings.diagnosticNetworkHeaders,
                                            onCheckedChange = settingViewModel::updateNetworkHeaderDiagnostics,
                                            modifier = Modifier.testTag("network_header_diagnostics").semantics { contentDescription = "Detailed network headers" }
                                        )
                                    }
                                    Text("Track app logs includes compact timing and response status. Network diagnostics can also send these details to the Android log when tracking is off. Headers require a separate choice.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            item { AppLogPanel() }
                        }
                        3 -> {
                            val metrics = DebugMetric.entries
                            items(metrics, key = { "metric.${it.name}" }) { metric ->
                                SettingsPanel(metric.title) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("debug_setting_${metric.name}")) {
                                        Text(metric.description, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                        Switch(settings.shows(metric), { settingViewModel.updateDebugMetric(metric, it) }, modifier = Modifier.semantics { contentDescription = metric.title })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RequestDiagnostic(request: ModelInvocation, now: Long, settings: AppFeatureSettings = AppFeatureSettings()) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("${request.kind} · ${request.status.lowercase()}", color = if (request.status in setOf("FAILED", "INTERRUPTED")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        if (settings.debugShowRuntime) MetricLine("Provider", request.provider)
        if (settings.debugShowRuntime || settings.debugShowNetwork) {
            dev.chungjungsoo.gptmobile.data.accounting.InvocationExecutionEvidence.presentation(request).forEach { (label, value) -> MetricLine(label, value) }
        }
        if (settings.debugShowNetwork || settings.debugShowRuntime) MetricLine("Request elapsed", formatLatency(if (request.status == "RUNNING") (now - request.startedAt).coerceAtLeast(0) else request.durationMs))
        if (settings.debugShowTotalTokens) MetricLine(if (request.estimated) "Input / output estimate" else "Reported input / output", "${request.inputTokens} / ${request.outputTokens}")
        if (settings.debugShowTotalTokens) MetricLine("Usage source", "Input: ${request.inputTokenSource}; output: ${request.outputTokenSource}")
        if (settings.debugShowRuntime) {
            val usageEvidence = remember(request.usageEvidenceJson) {
                runCatching { kotlinx.serialization.json.Json.parseToJsonElement(request.usageEvidenceJson.orEmpty()) as? kotlinx.serialization.json.JsonObject }
                    .getOrNull()
            }
            val settingsReceipt = usageEvidence?.get("request_settings") as? kotlinx.serialization.json.JsonObject
            GitHubSourceDeliveryDetails(usageEvidence?.get("github_source_delivery") as? kotlinx.serialization.json.JsonObject)
            fun setting(key: String) = (settingsReceipt?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.takeUnless { it == kotlinx.serialization.json.JsonNull }?.content
            val requested = setting("requested_mode") ?: setting("requested_allow_reasoning") ?: "Unknown"
            MetricLine("Reasoning requested", requested)
            MetricLine("Reasoning sent", setting("serialized_control") ?: if (settingsReceipt == null) "Unknown" else "No control recorded")
            MetricLine("Reasoning confirmed by provider", setting("effective_reasoning") ?: "Unknown")
        }
        if (settings.debugShowRuntime) request.finishReason?.let { MetricLine("Finish reason", it) }
        if (settings.debugShowTimeToFirstToken) MetricLine("First text token", formatLatency(request.firstTokenMs))
        if (settings.debugShowTokenSpeed) {
            if (request.status == "RUNNING") {
                val speed = request.durationMs.takeIf { it > 0 }?.let { request.outputTokens * 1000.0 / it }
                MetricLine(if (request.estimated) "Live estimated output / second" else "Live reported output / second", speed?.let { "%.1f tok/s".format(it) } ?: "Waiting")
            } else {
                MetricLine("Reported output / second", request.reportedThroughput()?.let { "%.1f tok/s".format(it) } ?: "Not measured")
            }
        }
        Text("Request ${request.id}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
    }
}

@Composable
internal fun HardwareDiagnostic(snapshot: DiagnosticsTelemetryProvider.DiagnosticsSnapshot, showNetwork: Boolean = true) {
    MetricLine("Local runtime", "${snapshot.backendName} · ${snapshot.accelerator}")
    MetricLine("Processor", snapshot.socModel)
    MetricLine("Available / total device RAM", "${snapshot.availableRamMb} MB / ${snapshot.totalRamGb} GB")
    MetricLine("App PSS / Java heap", "${snapshot.processMemoryMb} / ${snapshot.javaHeapMb} MB")
    MetricLine("Native heap allocated", "${snapshot.nativeHeapMb} MB")
    MetricLine("Thermal state", snapshot.thermalStatus)
    MetricLine(
        "Battery",
        "${snapshot.batteryPct.takeIf { it >= 0 }?.let { "$it%" } ?: "Unknown"}${when (snapshot.isCharging) {
            true -> " · charging"
            false -> " · unplugged"
            null -> " · charging unknown"
        }}"
    )
    if (showNetwork) MetricLine("Network transport", snapshot.network)
    if (snapshot.qnnReady && QnnEnvironment.isQualcommPlatform()) MetricLine("QNN prerequisites", "Available · execution unverified")
}

@Composable
private fun DebugPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

internal fun AppFeatureSettings.shows(metric: DebugMetric): Boolean = when (metric) {
    DebugMetric.TOOL_CALLS -> debugShowToolCalls
    DebugMetric.TOTAL_TOKENS -> debugShowTotalTokens
    DebugMetric.TOKEN_SPEED -> debugShowTokenSpeed
    DebugMetric.TIME_TO_FIRST_TOKEN -> debugShowTimeToFirstToken
    DebugMetric.RUNTIME -> debugShowRuntime
    DebugMetric.HARDWARE -> debugShowHardware
    DebugMetric.NETWORK -> debugShowNetwork
    DebugMetric.DELEGATION_TRACE -> debugShowDelegationTrace
    DebugMetric.REVIEWER_TRACE -> debugShowReviewerTrace
    DebugMetric.MEMORY_RECALL -> debugShowMemoryRecall
    DebugMetric.TOKEN_COMPARISON -> debugShowTokenComparison
    DebugMetric.COMBINED_TEXT_MATCHES -> debugShowCombinedTextMatches
}
