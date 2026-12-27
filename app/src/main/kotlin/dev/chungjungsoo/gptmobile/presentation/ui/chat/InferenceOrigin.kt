package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.accounting.InvocationExecutionEvidence
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExecution
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayLiveExecutions
import dev.chungjungsoo.gptmobile.data.network.gateway.LocalGatewayTurn
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun GatewayInferenceControl(profile: PlatformV2, locked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    if (!locked && !LocalGatewayTurn.eligible(profile)) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Local-only inference", style = MaterialTheme.typography.labelLarge)
            Text(
                if (locked) "${profile.name} · Blocks other AI routes. Online tools remain available." else "Require a verified local Gateway for ${profile.name}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = locked, onCheckedChange = onChange, enabled = enabled, modifier = Modifier.testTag("gateway_local_inference").semantics { contentDescription = "Local-only inference" })
    }
}

internal data class InferenceLabel(val title: String, val detail: String, val sample: GatewayExecution? = null, private val debugOnly: Boolean = false) {
    fun forChat(debugMode: Boolean): InferenceLabel? = takeIf { debugMode || !debugOnly }
}

internal fun classifyExecution(
    run: AgentRun,
    timeline: List<AssistantTimelineItem>,
    requests: List<ModelInvocation>,
    running: Boolean
): InferenceLabel? {
    val delivery = timeline.lastOrNull { it.answerDelivery?.runId == run.runId }?.answerDelivery
    val owners = timeline.mapNotNull { it.outputLineage?.takeIf { source -> source.origin == OutputOrigin.MODEL_TEXT }?.invocationId } +
        delivery?.outputOwners.orEmpty().filter { it.origin == OutputOrigin.MODEL_TEXT }.mapNotNull { it.invocationId }
    val report = (delivery?.emittedReportBytes ?: 0) > 0 || timeline.any { it.outputLineage?.origin == OutputOrigin.APPLICATION_REPORT }
    val candidate = requests.filter {
        if (it.parentRunId != run.runId || it.profileUid != run.profileUid || it.provider != run.providerSnapshot || it.model != run.modelSnapshot) return@filter false
        val inProgress = running && it.status == "RUNNING" && it.kind in setOf("primary", "github-final-explanation")
        val analysis = it.kind == "github-final-explanation" &&
            report &&
            owners.isEmpty() &&
            InvocationExecutionEvidence.participation(it, run.runId, run.profileUid, run.modelSnapshot) != null
        it.id in owners || inProgress || analysis
    }.maxByOrNull { it.startedAt }
    if (candidate == null) {
        if (report && owners.isEmpty() && delivery?.emittedAnswerBytes == 0) {
            return InferenceLabel("Application report", "The app wrote this report. No model answer bytes were delivered.")
        }
        return when {
            running -> InferenceLabel("Application · Preparing", "Waiting for model execution evidence.", debugOnly = true)
            owners.isNotEmpty() -> InferenceLabel("AI response · route unverified", "The execution receipt is unavailable.")
            else -> null
        }
    }
    val gateway = InvocationExecutionEvidence.gateway(candidate)
    val proof = InvocationExecutionEvidence.receipt(candidate)
    val reported = (proof?.get("reportedModelId") as? JsonPrimitive)?.contentOrNull
    val model = reported ?: candidate.model
    val generated = proof?.get("upstreamInferenceDispatched") == JsonPrimitive(true) &&
        proof["generationCompleted"] == JsonPrimitive(true)
    val title = when {
        gateway != null && (gateway.state == "MISMATCH" || (reported != null && reported != gateway.model)) -> "Gateway · model mismatch"

        gateway != null && generated && gateway.confirmsLocal(candidate.model) -> "Gateway AI · local"

        gateway != null && generated && gateway.confirms(candidate.model) ->
            if (gateway.localBackend) "Gateway AI · model matched" else "Gateway AI · remote endpoint"

        gateway != null -> "Gateway · inference unverified"

        running && candidate.status == "RUNNING" -> "Requesting ${candidate.provider}"

        !generated -> "AI execution unverified"

        candidate.provider == "LITERT_LM" -> "On-device AI"

        InvocationExecutionEvidence.destination(candidate) == JsonPrimitive("EXTERNAL") -> "Cloud AI"

        else -> "AI response · host unverified"
    }
    val detail = buildList {
        add("${candidate.provider} · ${if (reported == null) "requested " else ""}$model")
        if (gateway?.localBackend == true && !gateway.confirmsLocal(candidate.model)) {
            add("The Gateway contacted a local endpoint. Where the model ran is unverified.")
        }
        if (report) add("The app produced the checks. AI attribution applies to the analysis.")
        add("Invocation ${candidate.id}")
        if (!candidate.estimated) add("${candidate.inputTokens} in · ${candidate.outputTokens} out")
    }.joinToString("\n")
    return if (candidate.id !in owners && report && candidate.status == "COMPLETED") {
        InferenceLabel("Application report · $title", "$detail\nThe receipt confirms a separate analysis request. It does not establish which text was displayed.", gateway)
    } else {
        InferenceLabel(title, detail, gateway)
    }
}

private fun Double.measured() = String.format(Locale.ROOT, "%.1f", this)

internal fun GatewayExecution.metrics(): List<String> = listOf(
    listOfNotNull(
        gpuPercent?.let { "GPU ${it.measured()}%" },
        vramUsedMiB?.let { "VRAM $it${vramTotalMiB?.let { total -> "/$total" }.orEmpty()} MiB" },
        temperatureC?.let { "${it.measured()} °C" },
        powerW?.let { "${it.measured()} W" }
    ).joinToString(" · "),
    listOfNotNull(
        promptTps?.let { "Prompt ${it.measured()} t/s" },
        generationTps?.let { "Generation ${it.measured()} t/s" },
        inputTokens?.let { "$it in" },
        outputTokens?.let { "$it out" }
    ).joinToString(" · ")
).filter(String::isNotEmpty)

@Composable
internal fun ExecutionReceiptDialog(
    run: AgentRun,
    timeline: List<AssistantTimelineItem>,
    requests: List<ModelInvocation>,
    close: () -> Unit
) {
    val label by produceState<InferenceLabel?>(null, run, timeline, requests) {
        value = withContext(Dispatchers.Default) {
            classifyExecution(run, timeline, requests, running = false)
                ?: InferenceLabel("No execution receipt", "The model host was not recorded for this reply.")
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Execution details") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("inference_origin")) {
                val saved = label
                if (saved == null) {
                    androidx.compose.material3.LinearProgressIndicator()
                } else {
                    Text(saved.title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                    InferenceDetails(saved, expanded = true, live = false)
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } }
    )
}

@Composable
internal fun InferenceOrigin(run: AgentRun, timeline: List<AssistantTimelineItem>, requests: List<ModelInvocation>, running: Boolean, debugMode: Boolean) {
    val live = if (running) {
        val samples by GatewayLiveExecutions.active.collectAsStateWithLifecycle()
        samples.values.singleOrNull { it.runId == run.runId && it.requested == run.modelSnapshot }?.execution
    } else {
        null
    }
    val saved by key(run.runId) {
        produceState<InferenceLabel?>(null, timeline, requests, running) {
            value = withContext(Dispatchers.Default) { classifyExecution(run, timeline, requests, running) }
        }
    }
    val label = if (live != null) {
        InferenceLabel("Gateway · ${live.state.lowercase(Locale.ROOT)}", "Selected model · ${run.modelSnapshot}", live)
    } else {
        // Apply the current switch synchronously, even while an older receipt is being classified.
        saved?.forChat(debugMode) ?: return
    }
    var expanded by remember(run.runId) { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.padding(vertical = 4.dp).clickable(onClickLabel = if (expanded) "Hide execution receipt" else "Show execution receipt") {
            expanded = !expanded
        }.testTag("inference_origin")
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label.title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            InferenceDetails(label, expanded, live != null)
        }
    }
}

@Composable
private fun InferenceDetails(label: InferenceLabel, expanded: Boolean, live: Boolean) {
    val sample = label.sample
    if (expanded) Text(label.detail, style = MaterialTheme.typography.bodySmall)
    if (sample != null) {
        if (expanded || live) {
            sample.metrics().forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
        if (expanded) {
            Text("${sample.provider} · ${sample.model ?: "Model unverified"}\nGateway ${sample.gatewayId}\nRequest ${sample.executionId}", style = MaterialTheme.typography.bodySmall)
            val note = if (sample.gpuPercent == null && sample.vramUsedMiB == null) {
                "Host GPU data unavailable."
            } else {
                "GPU values cover the host. Token counters belong to this request."
            }
            Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
}
