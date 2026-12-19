package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.github.GatewayAgentWorkspace
import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayWorkspaceProgress
import dev.chungjungsoo.gptmobile.data.github.workspaceText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun label(value: String) = value.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }

@Composable
internal fun GatewayWorkspaceOverview(board: GatewayAgentWorkspace) {
    val acceptance = remember(board.acceptanceProgress, board.headSha) { GatewayWorkspaceProgress.acceptance(board.acceptanceProgress, board.headSha) }
    val ci = remember(board.ciProgress, board.headSha) { GatewayWorkspaceProgress.ci(board.ciProgress, board.headSha) }
    val criteria = acceptance?.let { "${it.verified}/${it.total} criteria verified" } ?: "Acceptance observation unavailable"
    Text("$criteria · CI ${ci?.verdict?.let(::label) ?: "unknown"}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("gateway_verified_progress"))
    Text("Saved observations at ${board.headSha.take(12)}. Release gates remain separate.", style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun GatewayWorkspaceAcceptance(board: GatewayAgentWorkspace, currentHead: String) {
    Text("Requirements and evidence", style = MaterialTheme.typography.titleMedium)
    val progress = remember(board.acceptanceProgress, currentHead) { GatewayWorkspaceProgress.acceptance(board.acceptanceProgress, currentHead) }
    if (progress == null) {
        Text("No supported acceptance observation is available for this source. Refresh the workspace after verification.")
        return
    }
    Text("${progress.verified} of ${progress.total} accepted criteria verified")
    if (progress.observation != "RETAINED_EXACT_SOURCE") Text(label(progress.observation), color = MaterialTheme.colorScheme.error)
    if (progress.omitted > 0) Text("${progress.omitted} criteria are outside this bounded view.")
    var filter by remember(board.jobId) { mutableStateOf("Remaining") }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        listOf("Remaining", "Verified", "All").forEach { option -> FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) }) }
    }
    val selected = progress.rows.filter { filter == "All" || if (filter == "Verified") it.verified else !it.verified }
    if (selected.isEmpty()) Text("No criteria in this view.", style = MaterialTheme.typography.bodySmall)
    selected.forEach { row ->
        GatewayWorkspaceItem("${row.id} · ${label(row.status)}") {
            if (row.checks.isNotEmpty()) Text("Required checks · ${row.checks.joinToString()}", style = MaterialTheme.typography.bodySmall)
            Text("${row.receiptCount} linked evidence receipts", style = MaterialTheme.typography.bodySmall)
            if (row.receipts.isNotEmpty()) GatewayWorkspaceReceipt("Evidence references for ${row.id}", row.receipts.joinToString("\n"))
        }
    }
    GatewayWorkspaceReceipt("Acceptance observation details", board.acceptanceProgress.toString())
}

@Composable
internal fun GatewayWorkspaceTaskGraph(board: GatewayAgentWorkspace, binding: GatewayEngineeringBinding, enabled: Boolean, model: GatewayEngineeringViewModel) {
    val currentHead = binding.job?.headSha.orEmpty()
    val graph = remember(board.taskPlan, currentHead) { GatewayWorkspaceProgress.graph(board.taskPlan, currentHead) }
    if (graph == null || graph.nodes.isEmpty()) return
    Text("Task dependencies", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("gateway_dependency_graph"))
    Text("Select a task to follow its prerequisites, dependents and mapped evidence.", style = MaterialTheme.typography.bodySmall)
    if (!graph.current) Text("This plan belongs to an earlier source or policy.", color = MaterialTheme.colorScheme.error)
    if (!graph.complete) Text("Showing ${graph.nodes.size} of ${graph.total} tasks. Some dependencies are outside this view.", style = MaterialTheme.typography.bodySmall)
    var selectedId by remember(board.jobId, board.headSha) { mutableStateOf(graph.nodes.firstOrNull { it.ready }?.id ?: graph.nodes.first().id) }
    val selected = graph.nodes.firstOrNull { it.id == selectedId } ?: graph.nodes.first()
    graph.nodes.groupBy { it.depth }.toSortedMap().forEach { (depth, nodes) ->
        Text(if (depth == 0) "Starting tasks" else "Dependency level $depth", style = MaterialTheme.typography.labelSmall)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            nodes.forEach { node ->
                FilterChip(selected = selected.id == node.id, onClick = { selectedId = node.id }, label = { Text("${node.id} · ${if (node.ready) "Ready" else label(node.status)}") })
            }
        }
    }
    GatewayWorkspaceItem("${selected.id} · ${label(selected.status)}") {
        Text("Requirements · ${selected.requirements.joinToString()}", style = MaterialTheme.typography.bodySmall)
        listOf("Prerequisites" to selected.dependencies, "Dependent tasks" to selected.children).forEach { (title, ids) ->
            if (ids.isNotEmpty()) {
                Text(title, style = MaterialTheme.typography.labelSmall)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    ids.forEach { id -> TextButton(onClick = { selectedId = id }, enabled = graph.nodes.any { it.id == id }) { Text(id) } }
                }
            }
        }
        if (selected.ready && board.canRun("task_plan_complete")) {
            var hashes by remember(board.jobId, board.headSha, selected.id) { mutableStateOf("") }
            val receipts = hashes.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
            OutlinedTextField(hashes, { hashes = it.take(1040) }, label = { Text("Passing receipt hashes, one per line") }, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = enabled && receipts.size in 1..16 && receipts.all { it.matches(Regex("[a-f0-9]{64}")) }, onClick = {
                model.workspaceCommand(
                    binding,
                    "task_plan_complete",
                    buildJsonObject {
                        put("id", selected.id)
                        put("receipt_sha256", JsonArray(receipts.map(::JsonPrimitive)))
                    }
                )
            }) { Text("Verify mapped task evidence") }
        }
        Text("Mapped behavior evidence helps plan the next task. Overall acceptance and publication still require their final checks.", style = MaterialTheme.typography.bodySmall)
    }
    GatewayWorkspaceReceipt("Dependency and task evidence", board.taskPlan.toString())
}

@Composable
internal fun GatewayWorkspaceCi(board: GatewayAgentWorkspace, binding: GatewayEngineeringBinding, enabled: Boolean, model: GatewayEngineeringViewModel) {
    Text("GitHub Actions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("gateway_workspace_ci"))
    val currentHead = binding.job?.headSha.orEmpty()
    val ci = remember(board.ciProgress, currentHead) { GatewayWorkspaceProgress.ci(board.ciProgress, currentHead) }
    if (ci == null) {
        Text("CI has not been observed for this workspace.")
    } else {
        Text("${label(ci.verdict)} · ${label(ci.observation)}")
        ci.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("Showing ${ci.checks.size} check contexts${ci.observedCount?.let { " of $it observed" }.orEmpty()}. Required-check policy · ${label(ci.policy)}", style = MaterialTheme.typography.bodySmall)
        ci.failures.forEach { failure ->
            GatewayWorkspaceItem(failure.workspaceText("name") ?: "Failed check") {
                failure.workspaceText("step_name")?.takeIf(String::isNotBlank)?.let { Text("Step · $it") }
                failure.workspaceText("evidence_line")?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text("Run ${failure.workspaceText("run_id")} · attempt ${failure.workspaceText("attempt")}", style = MaterialTheme.typography.labelSmall)
            }
        }
        GatewayWorkspaceReceipt("Check states and source evidence", board.ciProgress.toString())
    }
    if (board.canRun("ci_status")) TextButton(onClick = { model.workspaceCommand(binding, "ci_status") }, enabled = enabled) { Text("Refresh GitHub checks") }
}
