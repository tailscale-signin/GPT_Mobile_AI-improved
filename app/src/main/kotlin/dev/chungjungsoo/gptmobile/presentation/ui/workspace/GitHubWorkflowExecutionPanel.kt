package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubProgrammerState

internal data class GitHubRecoveryRequest(val chatId: Int, val runId: String, val action: TaskRecoveryAction)

@Composable
internal fun GitHubWorkflowExecutionPanel(
    state: GitHubProgrammerState,
    onRecovery: (GitHubRecoveryRequest) -> Unit,
    onExport: () -> Unit,
    model: GitHubWorkflowViewModel = hiltViewModel(),
    approvalPending: Boolean = false,
    onReviewApproval: () -> Unit = {},
    onProfileSettings: (String) -> Unit = {}
) {
    LaunchedEffect(state.chatId) { model.bind(state.chatId) }
    val evidence by model.evidence.collectAsStateWithLifecycle()
    GitHubWorkflowExecutionContent(state, evidence, onRecovery, onExport, approvalPending, onReviewApproval, model::retryAfterProviderDeadline) { run -> model.refreshAuthority(run, onProfileSettings) }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun GitHubWorkflowExecutionContent(
    state: GitHubProgrammerState,
    evidence: GitHubWorkflowEvidence,
    onRecovery: (GitHubRecoveryRequest) -> Unit,
    onExport: () -> Unit,
    approvalPending: Boolean = false,
    onReviewApproval: () -> Unit = {},
    onRetryProvider: (AgentRun) -> Unit = {},
    onRefreshAuthority: (AgentRun) -> Unit = {}
) {
    val latestMessageRun = state.messages.lastOrNull { it.currentRunId != null }?.currentRunId
    val run = state.runs.firstOrNull { it.runId == latestMessageRun }
        ?: state.runs.maxWithOrNull(compareBy({ it.createdAt }, { it.startedAt ?: 0 }, { it.runId }))
    val snapshot = remember(run, state.events, state.eventCountsByRun, evidence) {
        run?.let { GitHubWorkflowPresentation.snapshot(it, state.events, state.events.count { event -> event.runId == it.runId } == (state.eventCountsByRun[it.runId] ?: 0), evidence.verifications[it.runId], it.runId in evidence.unreadableRuns, providerWait = evidence.providerWaits[it.runId]) }
    }
    var details by remember(run?.runId) { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxWidth().testTag("github-workflow-execution"), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Activity", style = MaterialTheme.typography.titleMedium)
            if (snapshot == null) {
                Text("Send a request in Chat to track its execution and acceptance evidence.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(snapshot.phase, style = MaterialTheme.typography.titleSmall)
                val recoveryStatus = run?.let { GitHubTaskRecoveryStatus.project(it, snapshot, evidence.providerWaits[it.runId], evidence.providerWaitOwners[it.runId]) }
                recoveryStatus?.let { recovery ->
                    Column(Modifier.testTag("github-task-recovery-status"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(recovery.title, style = MaterialTheme.typography.titleSmall)
                        Text(recovery.detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Verification: ${snapshot.acceptance.label}", style = MaterialTheme.typography.bodyMedium, color = acceptanceColor(snapshot.acceptance))
                GitHubRequirementMeter(snapshot)
                if (!snapshot.reconciliationRequired && !snapshot.approvalRequired && !snapshot.inconsistentRequirements) {
                    snapshot.criteria.firstOrNull { it.status != GitHubAcceptanceStatus.PASS }?.guidance?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
                snapshot.lastFreshObservationMillis?.let { observedAt ->
                    val time = remember(observedAt) { java.time.format.DateTimeFormatter.ISO_INSTANT.format(java.time.Instant.ofEpochMilli(observedAt)) }
                    Text("Last successful result saved: $time", style = MaterialTheme.typography.bodySmall)
                }
                snapshot.exactBlocker?.let { Text("Blocker: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                snapshot.providerRetryAtMillis?.let { deadline ->
                    Text("Earliest provider retry: ${java.time.Instant.ofEpochMilli(deadline)}", style = MaterialTheme.typography.bodySmall)
                    snapshot.providerOriginalRetryAtMillis?.takeIf { it != deadline }?.let { original ->
                        Text("Original rejection deadline: ${java.time.Instant.ofEpochMilli(original)}. The current shared limit extends this wait.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (snapshot.effectiveRecoveryAction == "WAIT_PROVIDER_DEADLINE" && snapshot.providerRetryAtMillis == null) {
                    Text("No confirmed provider deadline is retained. Scheduling is unavailable.", style = MaterialTheme.typography.bodySmall)
                }
                val unfinished = snapshot.criteria.filter { it.status != GitHubAcceptanceStatus.PASS }
                val preview = (unfinished + snapshot.criteria.filter { it.status == GitHubAcceptanceStatus.PASS }).take(3)
                preview.forEach { criterion ->
                    Text("${criterion.status.label}: ${criterion.requirement}", style = MaterialTheme.typography.bodyMedium, color = acceptanceColor(criterion.status), maxLines = 3)
                }
                if (snapshot.criteria.size > 3) Text("${snapshot.criteria.size - 3} more criteria in Details", style = MaterialTheme.typography.bodySmall)
                snapshot.operations.takeLast(3).forEach { group ->
                    Text("${group.label}: ${group.requestCount} · ${group.readyCount} · ${group.failed} failed", style = MaterialTheme.typography.bodySmall)
                }
                if (!snapshot.eventWindowComplete) Text("Activity shows ${snapshot.observedOperations} of ${state.eventCountsByRun[snapshot.runId] ?: 0} recorded operations for this run.", style = MaterialTheme.typography.bodySmall)
                if (approvalPending && !snapshot.reconciliationRequired) {
                    Text("Review the existing proposed changes card in Chat before continuing this work.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onReviewApproval) { Text("Review approval") }
                } else if (snapshot.reconciliationRequired || snapshot.recovery.isNotEmpty() || snapshot.failureCategory != null || snapshot.providerRetrySchedulable || snapshot.authorityReviewAvailable) {
                    Text(snapshot.recoveryExplanation, style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val prerequisitePending = evidence.prerequisiteRunId == run?.runId && evidence.prerequisiteFence == run?.ownershipFence
                    val prerequisiteEnabled = run != null && state.chatId == run.chatId && !approvalPending && state.approvals.isEmpty() && !state.submitting && state.pending.isEmpty() && !prerequisitePending
                    if (snapshot.providerRetrySchedulable) {
                        OutlinedButton(onClick = { run?.let(onRetryProvider) }, enabled = prerequisiteEnabled) { Text(if (recoveryStatus?.automaticResume == true) "Confirm resume schedule" else "Schedule resume") }
                    }
                    if (snapshot.authorityReviewAvailable) {
                        OutlinedButton(onClick = { run?.let(onRefreshAuthority) }, enabled = prerequisiteEnabled) { Text("Refresh changed authority") }
                    }
                    snapshot.recovery.forEach { action ->
                        OutlinedButton(
                            onClick = { state.chatId?.let { onRecovery(GitHubRecoveryRequest(it, snapshot.runId, action)) } },
                            enabled = state.chatId != null && !approvalPending && state.approvals.isEmpty() && !state.submitting && state.pending.isEmpty()
                        ) {
                            Text(
                                if (action == TaskRecoveryAction.RESUME_VERIFICATION) {
                                    "Resume verification"
                                } else if (action == TaskRecoveryAction.CONTINUE_RUN && snapshot.sourceReadRecoveryAvailable) {
                                    "Restore saved read"
                                } else if (action == TaskRecoveryAction.CONTINUE_RUN && snapshot.reconciliationRequired) {
                                    "Reconcile saved results"
                                } else if (action == TaskRecoveryAction.CONTINUE_RUN) {
                                    snapshot.recoveryLabel?.takeIf { snapshot.effectiveRecoveryAction == "RESUME_UNFINISHED_WORK" } ?: "Resume"
                                } else {
                                    "Retry failed stage"
                                }
                            )
                        }
                    }
                    TextButton(onClick = { details = true }) {
                        Text(if (snapshot.recovery.isEmpty() && !snapshot.providerRetrySchedulable && !snapshot.authorityReviewAvailable) snapshot.recoveryLabel ?: "View details" else "View details")
                    }
                }
                evidence.prerequisiteNotice?.takeIf { evidence.prerequisiteNoticeRunId == snapshot.runId && evidence.prerequisiteNoticeFence == run?.ownershipFence }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (details && snapshot != null) {
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text("Workflow details") },
            text = {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Execution: ${snapshot.phase}\nVerification: ${snapshot.acceptance.label}")
                    snapshot.failureCategory?.let { Text("Failure category: $it", color = MaterialTheme.colorScheme.error) }
                    Text(
                        "Saved verification: ${if (snapshot.verificationAvailable) "available" else "not available"}\nEvidence retention: ${when (snapshot.evidenceComplete) {
                            true -> "complete for the saved verification"
                            false -> "incomplete or unreadable"
                            null -> "not confirmed"
                        }}"
                    )
                    if (evidence.limited) Text("The evidence index is bounded to its most recent entries. Export the incident for retained history.")
                    if (snapshot.excludedRequirements > 0) Text("Outside the requested scope · ${snapshot.excludedRequirements}")
                    snapshot.criteria.forEach { criterion ->
                        Text("${criterion.status.label}: ${criterion.requirement}\n${criterion.detail}")
                        criterion.evidenceSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    Text("Recorded tool requests: ${snapshot.observedOperations}${if (snapshot.eventWindowComplete) "" else " in the current activity window"}")
                    Text("Ready results can include saved or local responses. They do not establish a new remote operation or a verified requirement.", style = MaterialTheme.typography.bodySmall)
                    snapshot.operations.forEach { group ->
                        Text("${group.label}: ${group.requestCount}, ${group.readyCount}, ${group.failed} failed, ${group.pending} pending")
                    }
                    if (snapshot.capabilities.isNotEmpty()) {
                        Text("Tool readiness", style = MaterialTheme.typography.titleSmall)
                        snapshot.capabilities.forEach { capability ->
                            fun observed(value: Boolean?) = when (value) {
                                true -> "yes"
                                false -> "no"
                                null -> "unknown"
                            }
                            Text("${capability.label}\nDiscovered: ${observed(capability.discovered)} · Authorization: ${capability.authorization.lowercase().replace('_', ' ')}\nAvailability: ${capability.availability.lowercase()} · Tested: ${observed(capability.tested)} · Successful test: ${observed(capability.successfullyTested)}")
                        }
                    }
                    Text(snapshot.recoveryExplanation)
                    snapshot.providerRetryAtMillis?.let { Text("Provider retry not before ${java.time.Instant.ofEpochMilli(it)}") }
                    Text("Run: ${snapshot.runId}", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } },
            dismissButton = {
                TextButton(onClick = {
                    details = false
                    onExport()
                }) { Text("Export incident") }
            }
        )
    }
}

@Composable
private fun acceptanceColor(status: GitHubAcceptanceStatus) = when (status) {
    GitHubAcceptanceStatus.PASS -> MaterialTheme.colorScheme.primary
    GitHubAcceptanceStatus.FAIL -> MaterialTheme.colorScheme.error
    GitHubAcceptanceStatus.BLOCKED -> MaterialTheme.colorScheme.tertiary
    GitHubAcceptanceStatus.NOT_TESTED -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun GitHubRequirementMeter(snapshot: GitHubWorkflowSnapshot) {
    if (snapshot.criteria.isNotEmpty() && !snapshot.inconsistentRequirements) {
        val verified = snapshot.criteria.count { it.status == GitHubAcceptanceStatus.PASS }
        Column(Modifier.fillMaxWidth().testTag("github-requirement-progress"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$verified of ${snapshot.criteria.size} requirements verified", style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(
                progress = { verified.toFloat() / snapshot.criteria.size },
                modifier = Modifier.fillMaxWidth(),
                color = acceptanceColor(snapshot.acceptance)
            )
            val breakdown = GitHubAcceptanceStatus.entries.filter { it != GitHubAcceptanceStatus.PASS }.mapNotNull { status ->
                snapshot.criteria.count { it.status == status }.takeIf { it > 0 }?.let { "$it ${status.label.lowercase()}" }
            }
            if (breakdown.isNotEmpty()) Text(breakdown.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            snapshot.criteria.firstOrNull { it.status != GitHubAcceptanceStatus.PASS }?.evidenceSummary?.let {
                Text("First unfinished check · $it", style = MaterialTheme.typography.bodySmall)
            }
        }
    } else if (!snapshot.inconsistentRequirements) {
        Text("No required checks recorded yet.", style = MaterialTheme.typography.bodySmall)
    }
}

private val GitHubOperationGroup.requestCount: String
    get() = if (observed == 1) "1 request" else "$observed requests"

private val GitHubOperationGroup.readyCount: String
    get() = if (completed == 1) "1 result ready" else "$completed results ready"
