package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchRoutingPolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchServiceHealth
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchServiceObservation
import dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceHealth
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Displays retained observations for the supplied runs only. Missing measurements remain unknown. */
@Composable
internal fun IntelligenceStatusPanel(runIds: Set<String>, invocations: List<ModelInvocation> = emptyList(), paused: Boolean = false) {
    val ids = remember(runIds) { runIds.toSet() }
    var dashboard by remember(ids) { mutableStateOf<IntelligenceHealth?>(null) }
    var selected by remember(ids) { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf<IntelligenceEffort?>(null) }
    val ultraEnabled = dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUltraEnabled.current
    var previewLevel by remember { mutableStateOf(IntelligenceEffort.PRO) }
    var previewProvider by remember { mutableStateOf(true) }
    var previewAlternative by remember { mutableStateOf(true) }
    var previewEvidence by remember { mutableStateOf(true) }
    val latestHealth by SearchServiceHealth.observations.collectAsState()
    val health = if (paused) remember(ids) { latestHealth } else latestHealth
    val byModel = remember(ids, invocations) {
        invocations.filter { it.parentRunId in ids }.distinctBy { it.id }
            .groupBy { it.model.ifBlank { "Unknown model" } }
            .entries.sortedByDescending { it.value.size }.take(4)
    }
    var observedNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ids, paused) {
        while (!paused) {
            observedNow = System.currentTimeMillis()
            try {
                val journal = RunDiagnostics.journal
                val snapshot = if (ids.isEmpty() || journal == null) null else withContext(Dispatchers.IO) { journal.snapshot(ids, eventLimit = 512) }
                dashboard = snapshot?.let { withContext(Dispatchers.Default) { IntelligenceHealth.from(it) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                dashboard = null
            }
            delay(5_000)
        }
    }
    val filtered = dashboard?.observations.orEmpty().filter { filter == null || it.receipt.effort == filter }
    val index = selected.coerceIn(0, (filtered.size - 1).coerceAtLeast(0))
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Intelligence control center", style = MaterialTheme.typography.titleMedium)
        IntelligenceHealthDashboard(dashboard, paused)
        if (byModel.isNotEmpty()) {
            Text("Recent model requests", style = MaterialTheme.typography.titleSmall)
            byModel.forEach { (model, requests) ->
                val running = requests.count { it.status == "RUNNING" }
                val completed = requests.filter { it.status == "COMPLETED" }
                val failed = requests.count { it.status == "FAILED" }
                val first = completed.mapNotNull { it.firstTokenMs?.takeIf { time -> time >= 0L } }.sorted()
                val latency = first.getOrNull((first.size - 1) / 2)
                Text(model, style = MaterialTheme.typography.labelLarge, maxLines = 2)
                Text(
                    "$running active · ${completed.size} completed · $failed failed" +
                        (latency?.let { " · median first token $it ms" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text("Search provider observations", style = MaterialTheme.typography.titleSmall)
        val recent = health.values.sortedByDescending { it.observedAt }.take(8)
        if (recent.isEmpty()) {
            Text("No provider observations in this process.", style = MaterialTheme.typography.bodySmall)
        } else {
            recent.forEach { observation ->
                val cooldown = (observation.retryAt - observedNow).coerceAtLeast(0L)
                val age = (observedNow - observation.observedAt).coerceAtLeast(0L) / 1000
                Text(
                    "${observation.engine} · ${observation.outcome} · observed ${age}s ago" +
                        if (cooldown > 0) " · cooldown ${(cooldown + 999) / 1000}s" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (cooldown > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = filter == null,
                onClick = {
                    filter = null
                    selected = 0
                },
                label = { Text("All") }
            )
            IntelligenceEffort.availableLevels(ultraEnabled).forEach { effort ->
                FilterChip(
                    selected = filter == effort,
                    onClick = {
                        filter = effort
                        selected = 0
                    },
                    label = { Text(effort.title) }
                )
            }
        }
        Text("Policy preview · simulated", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IntelligenceEffort.availableLevels(ultraEnabled).forEach { level ->
                FilterChip(selected = previewLevel == level, onClick = { previewLevel = level }, label = { Text(level.title) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Primary provider available")
            Switch(checked = previewProvider, onCheckedChange = { previewProvider = it })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Fresh authorized evidence")
            Switch(checked = previewEvidence, onCheckedChange = { previewEvidence = it })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Authorized alternative available")
            Switch(checked = previewAlternative, onCheckedChange = { previewAlternative = it })
        }
        // Use the same scheduling rules as the live aggregate with fictional observations.
        val simulatedNow = 60_000L
        val primary = SearchServiceObservation(
            "Primary",
            "",
            if (previewProvider) "SUCCESS" else "CHALLENGE",
            requestSent = true,
            bodyReceived = previewProvider,
            observedAt = simulatedNow,
            retryAt = if (previewProvider) 0L else simulatedNow + 60_000L,
            message = "Simulation"
        )
        val alternative = SearchServiceObservation(
            "Alternative",
            "",
            "SUCCESS",
            requestSent = true,
            bodyReceived = true,
            observedAt = simulatedNow,
            message = "Simulation"
        )
        fun simulatedRank(observation: SearchServiceObservation): Long {
            val blocked = SearchRoutingPolicy.blocked(null, false, observation, null, simulatedNow)
            return SearchRoutingPolicy.rank(blocked, null, observation, 50, previewLevel == IntelligenceEffort.INSTANT || previewLevel == IntelligenceEffort.FAST, simulatedNow)
        }
        val simulatedSources = listOfNotNull(
            primary.takeIf { simulatedRank(it) < Long.MAX_VALUE },
            alternative.takeIf { previewAlternative && simulatedRank(it) < Long.MAX_VALUE }
        ).sortedBy(::simulatedRank)
        Text("Eligible simulated routes · ${simulatedSources.joinToString { it.engine }.ifEmpty { "None" }}", style = MaterialTheme.typography.bodySmall)
        Text("Required tools use the profile and conversation allowance")
        Text("Optional specialists · ${previewLevel.optionalSpecialists} · review passes · ${previewLevel.optionalVerificationPasses}")
        Text(
            when {
                previewEvidence -> "Reuse eligible evidence and complete once requirements are met."
                simulatedSources.isNotEmpty() -> "Acquire evidence from ${simulatedSources.first().engine} within the current allowance."
                else -> "Report the source limitation without dispatching a blocked request."
            },
            style = MaterialTheme.typography.bodySmall
        )
        val observation = filtered.getOrNull(index)
        val sample = observation?.receipt
        if (sample == null) {
            Text("No retained search measurements for this selection.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Recorded execution", style = MaterialTheme.typography.titleSmall)
            Text("${sample.effort.title} · observation ${index + 1} of ${filtered.size}")
            if (filtered.size > 1) {
                Slider(value = index.toFloat(), onValueChange = { selected = it.roundToInt() }, valueRange = 0f..filtered.lastIndex.toFloat(), steps = (filtered.size - 2).coerceAtLeast(0))
            }
            observation.let { measured ->
                Text("Reported resource usage", style = MaterialTheme.typography.titleSmall)
                val tokenScale = maxOf(1L, measured.inputTokens ?: 0L, measured.outputTokens ?: 0L)
                ResourceUsageBar("Input tokens", measured.inputTokens, tokenScale, MaterialTheme.colorScheme.primary)
                ResourceUsageBar("Output tokens", measured.outputTokens, tokenScale, MaterialTheme.colorScheme.tertiary)
                Text("Elapsed to terminal · ${measured.elapsedMillis?.let { "$it ms" } ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
            }
            val scale = maxOf(1, sample.logicalQueries, sample.physicalDispatches, sample.preflightSkips, sample.cacheHits)
            StatusBarMetric("Logical queries", sample.logicalQueries, scale, MaterialTheme.colorScheme.primary)
            StatusBarMetric("Physical dispatches", sample.physicalDispatches, scale, MaterialTheme.colorScheme.tertiary)
            StatusBarMetric("Preflight skips", sample.preflightSkips, scale, MaterialTheme.colorScheme.error)
            StatusBarMetric("Evidence reuse", sample.cacheHits, scale, MaterialTheme.colorScheme.secondary)
            Text("Search ceiling · ${sample.engineLimit}   Page ceiling · ${sample.pageLimit}")
            if (sample.resourceLimited) Text("Connection or battery settings reduced search and crawling for this run.")
            if (sample.searchCandidates > 0 || sample.searchErrors > 0 || sample.firstUsefulSourceMillis != null) {
                Text("Web benchmark · ${sample.effort.title}", style = MaterialTheme.typography.titleSmall)
                val first = sample.firstUsefulSourceMillis?.let { "$it ms" } ?: "Unavailable"
                val duplicates = if (sample.searchCandidates > 0) "${100L * sample.searchDuplicates / sample.searchCandidates}%" else "Unavailable"
                Text("First useful result · $first   Publishers · ${sample.searchPublishers}")
                Text("Duplicates · $duplicates   Engine errors · ${sample.searchErrors}")
                Text("Retained search evidence · ${sample.searchEvidenceBytes} bytes", style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "Reasoning control · ${when (sample.reasoningControlSent) {
                    true -> "Sent"
                    false -> "Not sent"
                    null -> "Unknown"
                }}"
            )
            Text("Provider acknowledgment · ${sample.acknowledgedReasoning ?: "Unknown"}")
            sample.evidence?.let { Text("Evidence · ${it.evidenceStatus} · ${it.pagesRead} pages · ${it.publisherCount} publisher groups") }
            sample.recovery?.let { Text("Recovery · ${it.decision} · ${it.failureCode ?: "No failure recorded"}") }
            sample.sourceHealth.forEach { source ->
                Text(
                    "Source ${source.index + 1} · ${source.outcome} · ${if (source.dispatched) "dispatched" else "not dispatched"}" +
                        (source.cooldownUntilMillis?.let { " · cooldown until " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it)) } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (source.outcome in setOf("success", "partial_success")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text("Recorded observations. Provider computation and factual accuracy require separate verification.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StatusBarMetric(label: String, value: Int, scale: Int, color: Color, suffix: String = "") {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("$label · $value$suffix", style = MaterialTheme.typography.labelMedium)
        val shape = RoundedCornerShape(6.dp)
        Column(Modifier.fillMaxWidth().height(8.dp).background(MaterialTheme.colorScheme.surfaceVariant, shape)) {
            if (value > 0) Column(Modifier.fillMaxWidth((value.toFloat() / scale).coerceIn(0f, 1f)).height(8.dp).background(color, shape)) {}
        }
    }
}

@Composable
private fun ResourceUsageBar(label: String, value: Long?, scale: Long, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("$label · ${value ?: "Unknown"}", style = MaterialTheme.typography.labelMedium)
        val shape = RoundedCornerShape(6.dp)
        Column(Modifier.fillMaxWidth().height(8.dp).background(MaterialTheme.colorScheme.surfaceVariant, shape)) {
            if (value != null && value > 0) {
                Column(Modifier.fillMaxWidth((value.toFloat() / scale).coerceIn(0f, 1f)).height(8.dp).background(color, shape)) {}
            }
        }
    }
}

@Composable
private fun IntelligenceHealthDashboard(data: IntelligenceHealth?, paused: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Intelligence Health Dashboard 3.0", style = MaterialTheme.typography.titleSmall)
        if (data == null || data.runs == 0) {
            Text("No retained execution measurements for these runs.", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text(
            "Recent activity · ${data.runs} runs · " + if (paused) "paused" else "refreshes every 5 seconds",
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant
        )
        if (data.captureGaps) {
            Text("Some events are missing. Counts cover only the retained window.", color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
        HealthRatio("Completed response streams", data.completed, data.settled)
        Text(
            "Reported work gaps · ${data.degradedDeliveries}  ·  Unresolved operations · ${data.reconciliationDeliveries}",
            style = MaterialTheme.typography.bodySmall,
            color = if (data.degradedDeliveries + data.reconciliationDeliveries > 0) colors.error else colors.onSurfaceVariant
        )
        Text(
            "Delivery is not verification. Other delivered streams may have unclassified outcomes.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        HealthRatio("Completed model requests", data.modelCompletions, data.modelCalls)
        data.modelMedianMillis?.let { Text("Median request duration · $it ms", style = MaterialTheme.typography.bodySmall) }
        Text("Reasoning efficiency", style = MaterialTheme.typography.labelLarge)
        Text(
            data.measuredTokens?.let { "$it reported tokens across ${data.measuredCalls} measured requests" }
                ?: "No measured token usage",
            style = MaterialTheme.typography.bodySmall
        )
        data.tokensPerCompletedCall?.let {
            Text("$it tokens per measured completion on average", style = MaterialTheme.typography.bodySmall)
        }
        val tools = data.tools
        val known = tools.successfulResultCalls + tools.failedResultCalls
        HealthRatio("Successful tools", tools.successfulResultCalls, known)
        val unknown = tools.unknownResultCalls + tools.admissionWithoutResult
        if (unknown > 0 || tools.ambiguousCalls > 0 || tools.unidentifiedEvents > 0) {
            Text(
                "$unknown unresolved · ${tools.ambiguousCalls} ambiguous · ${tools.unidentifiedEvents} unlinked events",
                style = MaterialTheme.typography.bodySmall
            )
        }
        HealthRatio("Evidence with required pages and no reported gaps", data.coverageMet, data.evidence)
        Text(
            "Potential conflicts · ${data.conflicts ?: "Unknown"}. Page coverage alone cannot establish accuracy.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        Text("Agent requests started", style = MaterialTheme.typography.labelLarge)
        Text(
            data.roles.entries.sortedByDescending { it.value }.joinToString("  ·  ") {
                it.key.name.lowercase().replaceFirstChar(Char::uppercase) + " " + it.value
            }.ifEmpty { "No correlated requests" },
            style = MaterialTheme.typography.bodySmall
        )
        if (data.failureRuns.isNotEmpty()) {
            Text("Runs by observed issue, including recovered issues", style = MaterialTheme.typography.labelLarge)
            data.failureRuns.entries.sortedByDescending { it.value }.take(5).forEach { (cause, count) ->
                Text("${cause.label} · $count", style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
        }
    }
}

@Composable
private fun HealthRatio(label: String, count: Int, total: Int) {
    if (total == 0) {
        Text("$label · No recorded outcomes", style = MaterialTheme.typography.labelMedium)
    } else {
        StatusBarMetric("$label · $count of $total", count * 100 / total, 100, MaterialTheme.colorScheme.primary, "%")
    }
}
