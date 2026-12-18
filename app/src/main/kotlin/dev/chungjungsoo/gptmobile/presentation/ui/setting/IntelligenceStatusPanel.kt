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
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchRoutingPolicy
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchServiceHealth
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchServiceObservation
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.SearchEffortReceipt
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private data class IntelligenceObservation(
    val receipt: SearchEffortReceipt,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val elapsedMillis: Long?
)

/** Displays retained observations for the supplied runs only. Missing measurements remain unknown. */
@Composable
internal fun IntelligenceStatusPanel(runIds: Set<String>) {
    val ids = remember(runIds) { runIds.toSet() }
    var samples by remember(ids) { mutableStateOf(emptyList<IntelligenceObservation>()) }
    var selected by remember(ids) { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf<IntelligenceEffort?>(null) }
    var previewLevel by remember { mutableStateOf(IntelligenceEffort.PRO) }
    var previewProvider by remember { mutableStateOf(true) }
    var previewAlternative by remember { mutableStateOf(true) }
    var previewEvidence by remember { mutableStateOf(true) }
    val health by SearchServiceHealth.observations.collectAsState()
    var observedNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ids) {
        while (true) {
            observedNow = System.currentTimeMillis()
            try {
                val journal = RunDiagnostics.journal
                val events = if (ids.isEmpty() || journal == null) emptyList() else journal.snapshot(ids, eventLimit = 512).events
                val latest = events.filter { it.searchEffort != null }
                    .groupBy { it.runId }
                    .mapNotNull { (runId, group) ->
                        val receipt = group.maxWithOrNull(compareBy({ it.capturedAtMillis }, { it.sequence }))?.searchEffort ?: return@mapNotNull null
                        val runEvents = events.filter { it.runId == runId }
                        val invocations = runEvents.filter { it.invocationId != null }.groupBy { it.invocationId }.values
                        fun tokens(input: Boolean): Long? {
                            val values = invocations.map { rows ->
                                rows.sortedWith(compareBy({ it.capturedAtMillis }, { it.sequence }))
                                    .mapNotNull { if (input) it.inputTokens else it.outputTokens }.lastOrNull()
                            }
                            if (values.isEmpty() || values.any { it == null }) return null
                            return values.filterNotNull().fold(0L) { total, value -> total + value.coerceAtMost(Long.MAX_VALUE - total) }
                        }
                        val end = runEvents.filter { it.kind == RunDiagnosticKind.RUN_TERMINAL }.maxByOrNull { it.capturedAtMillis }
                        val start = end?.let { terminal ->
                            runEvents.filter { it.kind == RunDiagnosticKind.INPUT_PERSISTED && it.processSession == terminal.processSession }
                                .minByOrNull { it.monotonicNanos ?: Long.MAX_VALUE }
                        }
                        val elapsed = start?.monotonicNanos?.let { first -> end?.monotonicNanos?.takeIf { it >= first }?.let { (it - first) / 1_000_000L } }
                        IntelligenceObservation(receipt, tokens(true), tokens(false), elapsed)
                    }.take(50)
                samples = latest
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                samples = emptyList()
            }
            delay(5_000)
        }
    }
    val filtered = samples.filter { filter == null || it.receipt.effort == filter }
    val index = selected.coerceIn(0, (filtered.size - 1).coerceAtLeast(0))
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Intelligence control center", style = MaterialTheme.typography.titleMedium)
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
            IntelligenceEffort.entries.forEach { effort ->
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
            IntelligenceEffort.entries.forEach { level ->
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
        Text("Ordinary chat tool ceiling · ${previewLevel.ordinaryToolCalls}")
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
            observation?.let { measured ->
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
private fun StatusBarMetric(label: String, value: Int, scale: Int, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("$label · $value", style = MaterialTheme.typography.labelMedium)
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
