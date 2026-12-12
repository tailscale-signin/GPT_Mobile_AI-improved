package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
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
import dev.chungjungsoo.gptmobile.data.github.workspaceFlag
import dev.chungjungsoo.gptmobile.data.github.workspaceStrings
import dev.chungjungsoo.gptmobile.data.github.workspaceText
import java.text.DateFormat
import java.util.Date
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Historical definitions and dependency edges have no execution controls or cached green verdicts. */
@Composable
internal fun GatewayHistoricalWorkspacePanel(board: GatewayAgentWorkspace) {
    val history = requireNotNull(board.historicalObservation)
    Text("Saved workspace observation · read only", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("gateway_historical_workspace"))
    Text("Observed ${DateFormat.getDateTimeInstance().format(Date(history.observedAtMillis))} · source ${board.headSha.take(12)} · revision ${board.revision}", style = MaterialTheme.typography.bodySmall)
    Text("The Gateway is unavailable. This saved task plan does not establish current progress, passing checks, release status or permission to run an action.", style = MaterialTheme.typography.bodySmall)
    if (!history.sourceMatchesSavedJob || !history.revisionMatchesSavedJob) Text("This observation does not match the source or revision of the saved job. It does not establish that job's current state.", color = MaterialTheme.colorScheme.error)
    if (!history.graphComplete) Text("The saved graph is incomplete or not yet planned: ${history.shownTasks} of ${history.taskCount} reported task packages were available. Missing packages, requirement coverage and their relationships remain unknown.", color = MaterialTheme.colorScheme.error)
    if (!history.detailsComplete) Text("Some definition details or objective text were omitted to keep this observation bounded. Requirement identities and retained dependency edges are preserved.", style = MaterialTheme.typography.bodySmall)
    if ("PLAN_WAS_STALE" in history.reasons) Text("The task plan was already marked stale when it was observed.", color = MaterialTheme.colorScheme.error)
    if (board.objective.isNotBlank()) SelectionContainer { Text(board.objective, style = MaterialTheme.typography.bodyMedium) }
    var query by remember(board.jobId, board.headSha, board.revision, history.observedAtMillis) { mutableStateOf("") }
    OutlinedTextField(query, { query = it.take(200) }, label = { Text("Search this saved task plan") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    val nodes = (board.taskPlan["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val filteredNodes = remember(nodes, query) { nodes.filter { query.isBlank() || it.toString().contains(query, ignoreCase = true) } }
    val filteredRequirements = remember(board.requirements, query) { board.requirements.filter { query.isBlank() || it.toString().contains(query, ignoreCase = true) } }
    var taskPage by remember(board.jobId, board.headSha, board.revision, query) { mutableStateOf(0) }
    var requirementPage by remember(board.jobId, board.headSha, board.revision, query) { mutableStateOf(0) }
    Text("Saved task packages · ${filteredNodes.size} match search / ${history.taskCount} recorded", style = MaterialTheme.typography.titleSmall)
    filteredNodes.drop(taskPage * 20).take(20).forEach { node ->
        GatewayWorkspaceItem(node.workspaceText("id").orEmpty()) {
            Text("Role · ${node.workspaceText("role").orEmpty()}", style = MaterialTheme.typography.bodySmall)
            Text("Requirements · ${node.workspaceStrings("requirement_ids").joinToString()}", style = MaterialTheme.typography.bodySmall)
            Text("Depends on · ${node.workspaceStrings("depends_on").joinToString().ifBlank { "No recorded prerequisite" }}", style = MaterialTheme.typography.bodySmall)
            val paths = node.workspaceStrings("paths")
            if (paths.isNotEmpty()) Text(paths.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            GatewayWorkspaceReceipt("Saved package definition", node.toString())
        }
    }
    Row {
        TextButton(onClick = { taskPage-- }, enabled = taskPage > 0) { Text("Previous tasks") }
        TextButton(onClick = { taskPage++ }, enabled = (taskPage + 1) * 20 < filteredNodes.size) { Text("More tasks") }
    }
    Text("Accepted requirements · ${filteredRequirements.size} match search / ${history.requirementCount} retained", style = MaterialTheme.typography.titleSmall)
    filteredRequirements.drop(requirementPage * 20).take(20).forEach { requirement ->
        GatewayWorkspaceItem(requirement.workspaceText("id").orEmpty()) {
            Text("${requirement.workspaceText("type").orEmpty()} · ${requirement.workspaceText("phase").orEmpty()}", style = MaterialTheme.typography.bodySmall)
            val dependencies = requirement.workspaceStrings("depends_on")
            if (dependencies.isNotEmpty()) Text("Depends on · ${dependencies.joinToString()}", style = MaterialTheme.typography.bodySmall)
            if (!requirement.workspaceFlag("details_complete")) Text("Definition details omitted; the exact definition identity is retained.", style = MaterialTheme.typography.bodySmall)
            GatewayWorkspaceReceipt("Accepted definition and identity", requirement.toString())
        }
    }
    Row {
        TextButton(onClick = { requirementPage-- }, enabled = requirementPage > 0) { Text("Previous requirements") }
        TextButton(onClick = { requirementPage++ }, enabled = (requirementPage + 1) * 20 < filteredRequirements.size) { Text("More requirements") }
    }
}
