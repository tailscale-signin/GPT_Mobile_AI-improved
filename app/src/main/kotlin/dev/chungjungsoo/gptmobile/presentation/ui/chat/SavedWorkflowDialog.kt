package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubAcceptanceStatus
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubRequirementMeter
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowSnapshot
import dev.chungjungsoo.gptmobile.presentation.ui.workspace.inspectionAction
import kotlinx.coroutines.CancellationException

/** Inspect the selected turn, even if a newer run now owns the workspace status tab. */
@Composable
internal fun SavedWorkflowDialog(
    run: AgentRun,
    load: suspend (AgentRun) -> GitHubWorkflowSnapshot?,
    onRecover: (TaskRecoveryAction) -> Unit,
    onClose: () -> Unit
) {
    var loading by remember(run) { mutableStateOf(true) }
    var snapshot by remember(run) { mutableStateOf<GitHubWorkflowSnapshot?>(null) }
    LaunchedEffect(run) {
        snapshot = try {
            load(run)?.takeIf { it.runId == run.runId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
    }
    val saved = snapshot
    AlertDialog(
        modifier = Modifier.testTag("saved_workflow_dialog"),
        onDismissRequest = onClose,
        title = { Text("Saved work") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    loading -> Text("Reading saved results…")
                    saved == null -> Text("This task or its evidence is unavailable. Open Status to check the latest recorded run.")
                    else -> {
                        Text("${saved.phase} · ${saved.acceptance.label}", style = MaterialTheme.typography.titleSmall)
                        GitHubRequirementMeter(saved)
                        Text(saved.recoveryExplanation)
                        if (saved.inconsistentRequirements || saved.reconciliationRequired) {
                            saved.exactBlocker?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                        val unfinished = saved.criteria.filter { it.status != GitHubAcceptanceStatus.PASS }
                        var showAll by remember(run) { mutableStateOf(false) }
                        for (row in if (showAll) unfinished else unfinished.take(8)) {
                            Text(row.requirement, style = MaterialTheme.typography.titleSmall)
                            Text(row.detail, style = MaterialTheme.typography.bodySmall)
                            row.evidenceSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (!saved.reconciliationRequired && !saved.approvalRequired && !saved.inconsistentRequirements) {
                                row.guidance?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                            }
                        }
                        if (unfinished.size > 8 && !showAll) {
                            TextButton(onClick = { showAll = true }) { Text("Show ${unfinished.size - 8} more requirements") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val action = saved?.inspectionAction()?.takeIf { run.status in AgentRunStatus.terminal }
            if (action != null) {
                TextButton(onClick = { onRecover(action) }) {
                    Text(if (action == TaskRecoveryAction.RESUME_VERIFICATION) "Resume verification" else "Resume saved task")
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}
