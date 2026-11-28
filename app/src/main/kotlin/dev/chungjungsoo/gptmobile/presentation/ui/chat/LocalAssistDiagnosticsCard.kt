package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.assist.AssistTaskState

/** Uses only the saved response projection; navigation never probes or loads a model. */
@Composable
internal fun LocalAssistDiagnosticsCard(tasks: List<AssistTaskState>, invocations: List<ModelInvocation>) {
    if (tasks.isEmpty() && invocations.isEmpty()) {
        Text("Local Assist · execution unrecorded for this response", style = MaterialTheme.typography.bodySmall)
        return
    }
    var tab by remember { mutableStateOf("Overview") }
    val expected = tasks.firstOrNull { it.taskId.startsWith("expected:") }
    val physical = invocations.filter { it.kind == "assist" }.distinctBy { it.id }
    val measured = physical.count { (it.observedInputTokens ?: 0) > 0 || (it.observedOutputTokens ?: 0) > 0 || it.firstTokenMs != null }
    val selectedTasks = tasks.filterNot { it.taskId.startsWith("expected:") }
    val included = invocations.filter { it.assistInclusionVerified }.flatMap { invocation ->
        runCatching { kotlinx.serialization.json.Json.decodeFromString<List<String>>(invocation.consumedAssistInvocationIds ?: "[]") }.getOrDefault(emptyList())
    }.toSet()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Local Assist · ${expected?.model ?: tasks.firstNotNullOfOrNull { it.model } ?: "Profile unavailable"}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth()) {
            listOf("Overview", "Tasks", "Evidence", "Runtime").forEach { label ->
                TextButton(onClick = { tab = label }, modifier = Modifier.weight(1f)) { Text(label, style = MaterialTheme.typography.labelSmall) }
            }
        }
        when (tab) {
            "Overview" -> {
                val configured = expected?.policySnapshot?.effective?.profileUid ?: expected?.profileUid
                val readiness = when (expected?.admission) {
                    dev.chungjungsoo.gptmobile.data.assist.AssistAdmission.OFF -> "Off"
                    dev.chungjungsoo.gptmobile.data.assist.AssistAdmission.INELIGIBLE -> "Blocked"
                    dev.chungjungsoo.gptmobile.data.assist.AssistAdmission.ELIGIBLE -> if (tasks.any { it.profileUid == configured && it.modelLoaded == true }) "Model readiness recorded" else "Eligible; model readiness unrecorded"
                    dev.chungjungsoo.gptmobile.data.assist.AssistAdmission.CHECKING -> "Checking"
                    else -> "Unrecorded"
                }
                Text("Configured: ${if (configured == null) "No helper selected" else "Helper selected"} · Ready: $readiness", style = MaterialTheme.typography.bodySmall)
                Text("Selected: ${selectedTasks.size} tasks · Executed: $measured with measured activity", style = MaterialTheme.typography.bodySmall)
                Text("${physical.size} recorded local invocations. ${tasks.count { it.delivery == dev.chungjungsoo.gptmobile.data.assist.AssistDelivery.VALIDATED }} validated task artifacts.")
                Text("Verified inclusion: ${physical.count { it.id in included }} local invocations have evidence confirmed in a serialized primary request.", style = MaterialTheme.typography.bodySmall)
                Text("Generation, validation and request inclusion are separate. A completed wrapper does not prove local inference ran.", style = MaterialTheme.typography.bodySmall)
                expected?.policySnapshot?.let { Text("Requested ${it.requested.preparation} · effective ${it.effective.preparation} · ${it.effective.maxAttempts} attempts · ${it.effective.taskTimeoutSeconds}s per task", style = MaterialTheme.typography.bodySmall) }
                expected?.let { Text(it.reason.replace('_', ' '), style = MaterialTheme.typography.bodySmall) }
            }
            "Tasks" -> tasks.filterNot { it.taskId.startsWith("expected:") }.forEach {
                Text("${it.taskType ?: "Admission"} · ${it.execution} · ${it.reason.replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
            }
            "Evidence" -> tasks.filter { it.sourceSnapshot != null }.forEach {
                Text("${it.delivery} · ${it.selectedSpanIds.size} selected · ${it.examinedSpanIds.size} examined · ${it.unprocessedSpanIds.size} unprocessed", style = MaterialTheme.typography.bodySmall)
            }
            "Runtime" -> {
                physical.forEach { Text("${it.model} · ${it.actualRuntime ?: "Runtime not reported"} · ${it.observedInputTokens ?: it.inputTokens.toLong()} input (${it.inputTokenSource}) / ${it.observedOutputTokens ?: it.outputTokens.toLong()} output (${it.outputTokenSource}) · ${it.durationMs} ms · ${it.status}", style = MaterialTheme.typography.bodySmall) }
                tasks.lastOrNull { it.modelLoaded != null }?.let { Text("Model loaded: ${it.modelLoaded} · requested ${it.requestedAccelerator ?: "unrecorded"} · observed ${it.observedAccelerator ?: "unrecorded"} / ${it.observedBackend ?: "unrecorded"}", style = MaterialTheme.typography.bodySmall) }
                if (physical.isEmpty()) Text("No observed backend or accelerator for this response.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
