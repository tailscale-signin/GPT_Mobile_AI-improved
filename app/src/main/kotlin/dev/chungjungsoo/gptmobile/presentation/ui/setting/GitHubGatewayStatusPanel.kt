package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardActivity
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardDay
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardPhase
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardState
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayLongHistory
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResourceHistory
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResourceMetric
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayResourceSegments
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.TextStyle

@Composable
internal fun GitHubGatewayStatusPanel(profile: PlatformV2, now: Long, model: GitHubGatewayStatusViewModel = hiltViewModel(), allowInventory: Boolean = true) {
    val state by model.state.collectAsStateWithLifecycle()
    val diagnostics by model.diagnostics.collectAsStateWithLifecycle()
    val inventory by model.inventory.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(profile.uid, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.observe(profile.uid) }
    }
    if (state.target?.selectedProfileUid == profile.uid) {
        if (allowInventory && state.phase != GatewayDashboardPhase.HIDDEN) {
            GatewayCapabilityDashboard(requireNotNull(state.target), inventory.takeIf { it.identity == state.target?.identity }, model::refreshInventory)
        }
        GitHubGatewayStatusContent(state, maxOf(now, System.currentTimeMillis()), model::refresh)
        if (state.phase != GatewayDashboardPhase.HIDDEN) GatewayDiagnosticPanel(diagnostics, model::diagnosticFilter, model::diagnosticTrace, model::loadDiagnosticPage, model::refresh, model::exportDiagnostics)
    }
}

/** The legacy gateway contract enumerates exposed MCP tools but cannot prove all downstream coverage. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun GatewayCapabilityDashboard(target: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayDashboardTarget, inventory: GatewayCapabilityInventory?, refresh: () -> Unit) {
    var open by remember(target.identity) { mutableStateOf(false) }
    var category by remember(target.identity) { mutableStateOf<String?>(null) }
    val observation = inventory?.observation
    val tools = observation?.tools.orEmpty()
    LaunchedEffect(target.identity) {
        if (target.config != null && observation == null && inventory?.loading != true) refresh()
    }
    val categories = remember(tools) { tools.groupingBy { it.category }.eachCount() }
    val coverage = when {
        inventory?.loading == true && observation == null -> "Discovering"
        inventory?.error != null && observation == null -> "Blocked"
        observation == null -> "Not discovered"
        inventory.loading || inventory.error != null -> "STALE · observed minimum"
        else -> observation.status.replace('_', ' ')
    }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().testTag("github_capability_dashboard")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Capability Dashboard", style = MaterialTheme.typography.titleMedium)
            Text("$coverage · Selected gateway", style = MaterialTheme.typography.labelMedium)
            inventory?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            observation?.let {
                Text("${it.tools.size} observed tools · ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it.observedAtMillis))}", style = MaterialTheme.typography.bodySmall)
                it.reason?.let { reason -> Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (it.hasMore) Text("More capabilities exist beyond this bounded snapshot.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (categories.isNotEmpty()) {
                    val colors = MaterialTheme.colorScheme
                    val palette = listOf(colors.primaryContainer, colors.secondaryContainer, colors.tertiaryContainer)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        categories.values.forEachIndexed { index, count ->
                            Surface(modifier = Modifier.weight(count.toFloat()).heightIn(min = 8.dp), color = palette[index % palette.size], shape = RoundedCornerShape(4.dp)) {}
                        }
                    }
                    categories.entries.forEachIndexed { index, (name, count) ->
                        Surface(
                            onClick = {
                                category = name
                                open = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = palette[index % palette.size],
                            shape = RoundedCornerShape(8.dp)
                        ) { Text("$name · $count", Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.TextButton(onClick = refresh, enabled = target.config != null && inventory?.loading != true) { Text("Refresh inventory") }
                androidx.compose.material3.TextButton(onClick = {
                    category = null
                    open = true
                }) { Text("All tools") }
            }
        }
    }
    if (open) {
        GitHubToolInventorySheet(
            inventory = inventory,
            gatewayLabel = listOf(target.name, target.host).filter(String::isNotBlank).joinToString(" · "),
            gatewayMessage = target.problem,
            onRefreshGateway = refresh.takeIf { target.config != null },
            initialSection = GitHubInventorySection.GATEWAY,
            initialCategory = category,
            includeRun = false,
            onDismiss = { open = false }
        )
    }
}

/** Pure content also renders in compact, large-text, and theme regression tests. */
@Composable
internal fun GitHubGatewayStatusContent(state: GatewayDashboardState, now: Long, onRefresh: () -> Unit) {
    if (state.phase == GatewayDashboardPhase.HIDDEN) return
    val locale = LocalConfiguration.current.locales[0]
    val fresh = state.isFresh(now)
    val snapshot = state.observation?.snapshot
    var allDevices by remember(state.target?.identity) { mutableStateOf(false) }
    var allActivity by remember(state.target?.identity) { mutableStateOf(false) }
    var details by remember(state.target?.identity) { mutableStateOf(false) }
    var selectedDevice by remember(state.target?.identity) { mutableStateOf<String?>(null) }
    var selectedActivity by remember(state.target?.identity) { mutableStateOf<String?>(null) }
    val badge = when {
        state.phase == GatewayDashboardPhase.OFFLINE -> "Offline"
        state.phase == GatewayDashboardPhase.RECONNECTING -> "Reconnecting"
        state.phase == GatewayDashboardPhase.DEGRADED -> "Degraded"
        fresh && snapshot?.draining == true -> "Pausing"
        fresh -> "Connected"
        snapshot != null -> "Saved"
        state.phase == GatewayDashboardPhase.CONNECTING -> "Connecting"
        else -> "Unavailable"
    }
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .18f)), modifier = Modifier.fillMaxWidth().testTag("github_gateway_status")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = .12f)) {
                    Icon(Icons.Rounded.Hub, null, Modifier.padding(10.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(Modifier.weight(1f)) {
                    Text("Gateway", style = MaterialTheme.typography.titleMedium)
                    Text(state.target?.name.orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "Refresh gateway", Modifier.size(20.dp)) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.target?.host.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                GitHubStatusBadge(badge, if (fresh) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (snapshot == null) {
                Text(state.message ?: "Connecting…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            state.readiness?.let { readiness ->
                val modelState = when {
                    !fresh -> "Last observed"
                    readiness.draining -> "Paused"
                    readiness.ready -> "Ready"
                    readiness.modelLoading == true -> "Loading"
                    readiness.canQueue == true -> "Queued until ready"
                    readiness.selectedModelAvailable == false -> "Unavailable"
                    else -> "Unverified"
                }
                GitHubStatusMetricPair(
                    { GitHubStatusMetric("Selected model", modelState, MaterialTheme.colorScheme.primary, it) },
                    { GitHubStatusMetric("Queued requests", measuredCount(readiness.queuedWorkers), MaterialTheme.colorScheme.secondary, it) }
                )
            }
            GitHubStatusMetricPair(
                { GitHubStatusMetric("Total tokens", measuredCount(snapshot.outputTokens), MaterialTheme.colorScheme.primary, it) },
                { GitHubStatusMetric("Today", measuredCount(snapshot.days.lastOrNull()?.outputTokens), MaterialTheme.colorScheme.primary, it) }
            )
            GitHubStatusMetricPair(
                { GitHubStatusMetric("Speed", snapshot.tokensPerSecond?.let { speed -> String.format(locale, "%.1f tok/s", speed) } ?: "Not measured", MaterialTheme.colorScheme.secondary, it) },
                { GitHubStatusMetric("Open jobs", measuredCount(state.openJobs(now)), MaterialTheme.colorScheme.secondary, it) }
            )
            if (snapshot.days.isNotEmpty()) GatewayTokenHistory(snapshot.days)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Gateway totals", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (snapshot.activeWorkers != null && fresh) Text("${snapshot.activeWorkers}${snapshot.maxWorkers?.let { "/$it" }.orEmpty()} workers", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!fresh) Text("Saved measurements", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val resources = snapshot.resources?.takeIf {
                fresh && now - (state.observation?.receivedAtMillis ?: now) + it.sampleAgeMs in 0L..15_000L
            }
            Text("Gateway installation resources", style = MaterialTheme.typography.titleSmall)
            if (resources == null) {
                Text("Resource measurements unavailable or stale", style = MaterialTheme.typography.bodySmall)
            } else {
                val cpu = resources.processCpuPercent?.let { String.format(locale, "%.1f%%", it) } ?: "Not measured yet"
                Text("Gateway process CPU · $cpu of one logical core")
                resources.hostMemory?.let { memory ->
                    val scope = if (memory.source == "CGROUP_V2_LIMIT") "Gateway container RAM" else "Gateway host RAM"
                    Text("$scope available · ${memory.availableBytes / 1048576} / ${memory.totalBytes / 1048576} MiB")
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (memory.totalBytes - memory.availableBytes).toDouble().div(memory.totalBytes).toFloat() },
                        modifier = Modifier.fillMaxWidth()
                    )
                } ?: Text("Gateway RAM · Not measured")
            }
            val gpu = resources?.gpu?.takeIf {
                now - (state.observation?.receivedAtMillis ?: now) + it.sampleAgeMs in 0L..15_000L
            }
            if (gpu != null) {
                Text("Qualified local NVIDIA GPU", style = MaterialTheme.typography.titleSmall)
                Text("VRAM available · ${gpu.availableBytes / 1048576} / ${gpu.totalBytes / 1048576} MiB")
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { (gpu.totalBytes - gpu.availableBytes).toDouble().div(gpu.totalBytes).toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.tertiary
                )
                Text("GPU utilization · ${gpu.utilizationPercent?.let { String.format(locale, "%.1f%%", it) } ?: "Not measured"}")
                gpu.utilizationPercent?.let { percent ->
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (percent / 100).toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Text("Device-wide readings, not per-job utilization", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("GPU and VRAM · No fresh qualified device observation", style = MaterialTheme.typography.bodySmall)
            }
            val systemCpu = resources?.systemCpu
            if (systemCpu != null) {
                val label = if (systemCpu.source == "WINDOWS_SYSTEM_TIMES") "Windows CPU (processor group)" else "Linux aggregate CPU"
                Text("$label · ${String.format(locale, "%.1f%%", systemCpu.utilizationPercent)}")
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { (systemCpu.utilizationPercent / 100).toFloat() },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("OS counter interval · not process or per-job utilization", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("System CPU · Not measured", style = MaterialTheme.typography.bodySmall)
            }
            val thermal = resources?.cpuTemperature
            Text("CPU temperature · ${thermal?.let { String.format(locale, "%.1f °C", it) } ?: "Not measured"}", style = MaterialTheme.typography.bodySmall)
            Text("GPU temperature · ${gpu?.temperatureCelsius?.let { String.format(locale, "%.0f °C", it) } ?: "Not measured"}", style = MaterialTheme.typography.bodySmall)
            GatewayResourceHistoryChart(state.resourceHistory, state.longHistory, now, fresh)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Devices", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(state.recentDevices(now)?.let { "$it recent" } ?: "Not measured", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val devices = snapshot.devices
            if (devices.isNullOrEmpty()) Text(if (devices == null) "Device list unavailable" else "No devices seen yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            (if (allDevices) devices.orEmpty() else devices.orEmpty().take(3)).forEach { device ->
                Surface(onClick = { selectedDevice = if (selectedDevice == device.address) null else device.address }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.Devices, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f)) {
                                Text(device.agent.ifBlank { "Device" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(device.address.ifBlank { "Address unavailable" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                if (!fresh) {
                                    "Last seen"
                                } else if (device.activeRequests?.let { it > 0 } == true) {
                                    "Active"
                                } else if (device.state == "recent") {
                                    "Recent"
                                } else if (device.state == "idle") {
                                    "Idle"
                                } else {
                                    "Unknown"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (selectedDevice == device.address) Text("${measuredCount(device.requests)} requests · ${gatewayObservationAge(device.lastSeen, snapshot.capturedAt)}\nObserved connection", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (devices.orEmpty().size > 3) TextButton(onClick = { allDevices = !allDevices }) { Text(if (allDevices) "Fewer devices" else "All ${devices.orEmpty().size} devices") }
            Text("Recent activity", style = MaterialTheme.typography.titleSmall)
            val activity = snapshot.activities
            if (activity.isNullOrEmpty()) Text(if (activity == null) "Activity unavailable" else "No recent activity", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            (if (allActivity) activity.orEmpty().take(30) else activity.orEmpty().take(3)).forEach { item ->
                GatewayActivityRow(item, fresh, selectedActivity == item.id, snapshot.capturedAt) { selectedActivity = if (selectedActivity == item.id) null else item.id }
            }
            if (activity.orEmpty().size > 3) TextButton(onClick = { allActivity = !allActivity }) { Text(if (allActivity) "Less activity" else "More activity") }
            GitHubStatusDisclosure("Gateway details", details, { details = !details })
            if (details) {
                Text(state.target?.host.orEmpty(), style = MaterialTheme.typography.bodySmall)
                state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text("Usage and workers: this gateway. Devices and activity: this connection's authorized scope.", style = MaterialTheme.typography.bodySmall)
                Text("Unmeasured rounds: ${measuredCount(snapshot.unmeasuredRounds)}", style = MaterialTheme.typography.bodySmall)
                Text("Requests: ${measuredCount(snapshot.requests)} · errors: ${measuredCount(snapshot.errors)}", style = MaterialTheme.typography.bodySmall)
                Text("Received: ${measuredCount(snapshot.receivedBytes)} B · sent: ${measuredCount(snapshot.sentBytes)} B", style = MaterialTheme.typography.bodySmall)
                Text(if (snapshot.historyAvailable) "Recent saved jobs included" else "Saved job history unavailable", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun GatewayResourceHistoryChart(history: GatewayResourceHistory, longHistory: GatewayLongHistory, now: Long, fresh: Boolean) {
    if (history.series.isEmpty()) return
    var expanded by remember(history.instanceId) { mutableStateOf(false) }
    GitHubStatusDisclosure("Resource history", expanded, { expanded = !expanded })
    if (!expanded) return
    var metric by remember(history.instanceId) { mutableStateOf(GatewayResourceMetric.SYSTEM_CPU) }
    var minutes by remember(history.instanceId) { mutableStateOf(5) }
    var selectedAt by remember(history.instanceId, metric, minutes) { mutableStateOf<Long?>(null) }
    val locale = LocalConfiguration.current.locales[0]
    val longRange = minutes > 15
    val start = now - minutes * 60_000L
    val points = remember(history, longHistory, metric, start, now, longRange) {
        (if (longRange) longHistory.series else history.series)[metric].orEmpty().filter { it.atMillis in start..now }
    }
    val available = points.filter { it.percent != null }
    val color = when (metric) {
        GatewayResourceMetric.SYSTEM_CPU, GatewayResourceMetric.PROCESS_CPU -> MaterialTheme.colorScheme.primary
        GatewayResourceMetric.RAM -> MaterialTheme.colorScheme.secondary
        GatewayResourceMetric.GPU, GatewayResourceMetric.VRAM -> MaterialTheme.colorScheme.tertiary
        GatewayResourceMetric.CPU_TEMPERATURE, GatewayResourceMetric.GPU_TEMPERATURE -> MaterialTheme.colorScheme.error
    }
    Text("Session and saved history · collected while Status is open", style = MaterialTheme.typography.bodySmall)
    if (!longHistory.storageAvailable) Text("Encrypted history storage unavailable", style = MaterialTheme.typography.bodySmall)
    if (!fresh) Text("Saved history · not live", style = MaterialTheme.typography.labelMedium)
    GatewayResourceMetric.entries.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            row.forEach { choice ->
                TextButton(onClick = { metric = choice }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(if (metric == choice) "✓ ${choice.label}" else choice.label)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(1, 5, 15, 1440, 10080).forEach { choice ->
            TextButton(onClick = { minutes = choice }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                val label = when (choice) {
                    1440 -> "24 h"
                    10080 -> "7 d"
                    else -> "$choice min"
                }
                Text(if (minutes == choice) "✓ $label" else label)
            }
        }
    }
    val maximum = if (metric.temperature) {
        150.0
    } else if (metric == GatewayResourceMetric.PROCESS_CPU) {
        maxOf(100.0, available.maxOfOrNull { it.percent ?: 0.0 } ?: 100.0)
    } else {
        100.0
    }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val selected = selectedAt?.let { time -> points.minByOrNull { kotlin.math.abs(it.atMillis - time) } } ?: points.lastOrNull()
    val unit = if (metric.temperature) " °C" else "%"
    Text("${metric.label} · 0–${String.format(locale, "%.0f", maximum)}$unit", style = MaterialTheme.typography.labelMedium)
    Canvas(
        Modifier.fillMaxWidth().height(144.dp).semantics {
            contentDescription = "${metric.label}, $minutes minute history, ${available.size} measured samples"
        }
    ) {
        fun position(at: Long, percent: Double): Offset = Offset(
            ((at - start).toDouble() / (now - start) * size.width).toFloat(),
            (size.height * (1.0 - percent / maximum)).toFloat()
        )
        for (line in 0..4) {
            val y = size.height * line / 4
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        (
            if (longRange) {
                points.zipWithNext().filter { (left, right) ->
                    left.percent != null && right.percent != null && left.source == right.source && right.atMillis - left.atMillis in 1L..7_200_000L
                }
            } else {
                gatewayResourceSegments(points)
            }
            ).forEach { (left, right) ->
            drawLine(color, position(left.atMillis, requireNotNull(left.percent)), position(right.atMillis, requireNotNull(right.percent)), strokeWidth = 2.dp.toPx())
        }
        available.forEach { point -> drawCircle(color, 2.dp.toPx(), position(point.atMillis, requireNotNull(point.percent))) }
        selected?.percent?.let { percent ->
            drawCircle(color, 5.dp.toPx(), position(selected.atMillis, percent))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(if (longRange) "${minutes / 60} h ago" else "$minutes min ago", style = MaterialTheme.typography.labelSmall)
        Text("Now", style = MaterialTheme.typography.labelSmall)
    }
    if (points.size > 1) {
        val index = selected?.let { points.indexOf(it).coerceAtLeast(0) } ?: 0
        Slider(
            value = index.toFloat(),
            onValueChange = { selectedAt = points[it.toInt().coerceIn(points.indices)].atMillis },
            valueRange = 0f..points.lastIndex.toFloat(),
            modifier = Modifier.semantics { contentDescription = "Select resource observation" }
        )
    }
    if (selected == null) {
        Text("No observations in this range", style = MaterialTheme.typography.bodySmall)
    } else {
        val stamp = (if (longRange) java.text.DateFormat.getDateTimeInstance() else java.text.DateFormat.getTimeInstance()).format(java.util.Date(selected.atMillis))
        val value = selected.percent?.let { String.format(locale, "%.1f%s", it, unit) } ?: "Not measured"
        Text("$stamp · $value", style = MaterialTheme.typography.bodyMedium)
    }
    Text("${available.size} measured samples · gaps indicate missing or interrupted observations", style = MaterialTheme.typography.bodySmall)
    if (longRange) Text("Latest observation per hour · up to 7 days", style = MaterialTheme.typography.bodySmall)
    if (metric == GatewayResourceMetric.GPU || metric == GatewayResourceMetric.VRAM || metric == GatewayResourceMetric.GPU_TEMPERATURE) {
        Text("Qualified device observations; the selected device may change during the session.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun GatewayTokenHistory(days: List<GatewayDashboardDay>) {
    val locale = LocalConfiguration.current.locales[0]
    Text("Tokens · last 7 days", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val maximum = days.mapNotNull { it.outputTokens }.maxOrNull()?.coerceAtLeast(1) ?: 1
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        days.forEach { day ->
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "${day.day}: ${measuredCount(day.outputTokens)} tokens" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.BottomCenter) {
                    val height = day.outputTokens?.let { (it.toDouble() / maximum * 42).coerceAtLeast(2.0).toFloat().dp } ?: 2.dp
                    Box(Modifier.fillMaxWidth(.6f).height(height).background(if (day.outputTokens == null) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.primary.copy(alpha = .72f), RoundedCornerShape(5.dp)))
                }
                Text(LocalDate.parse(day.day).dayOfWeek.getDisplayName(TextStyle.NARROW, locale), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun GatewayActivityRow(item: GatewayDashboardActivity, fresh: Boolean, expanded: Boolean, capturedAt: Double?, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    when (item.kind) {
                        "github" -> Icons.Rounded.AccountTree
                        "search" -> Icons.Rounded.Search
                        else -> Icons.Rounded.ChatBubbleOutline
                    },
                    null,
                    Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.secondary
                )
                Text(item.title.ifBlank { "Gateway task" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(gatewayActivityLabel(item.status, fresh), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (expanded) {
                if (item.detail.isNotBlank()) Text(item.detail, style = MaterialTheme.typography.bodySmall)
                if (item.branch.isNotBlank()) Text(item.branch, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(gatewayObservationAge(item.updated, capturedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

internal fun measuredCount(value: Long?): String = value?.let { NumberFormat.getIntegerInstance().format(it) } ?: "Not measured"

internal fun gatewayActivityLabel(status: String, fresh: Boolean): String = when (status.lowercase()) {
    "completed", "success", "merged" -> "Done"
    "failed", "interrupted", "error" -> "Failed"
    "cancelled", "canceled" -> "Stopped"
    "needs_input", "merge_ready", "blocked" -> if (fresh) "Needs review" else "Last seen"
    "running", "queued", "pending", "read", "plan", "implement", "verify", "ci", "review", "repair", "merge", "new" -> if (fresh) "Running" else "Last seen"
    else -> "Unknown"
}

private fun gatewayObservationAge(stamp: Double?, capturedAt: Double?): String {
    if (stamp == null || capturedAt == null) return "Time not measured"
    val elapsed = (capturedAt - stamp).coerceAtLeast(0.0).toLong()
    return when {
        elapsed < 60 -> "${elapsed}s ago"
        elapsed < 3600 -> "${elapsed / 60}m ago"
        else -> "${elapsed / 3600}h ago"
    }
}
