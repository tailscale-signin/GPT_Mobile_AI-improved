package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction

/** Renders the durable attempt before a source session or a provider request exists. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ResearchAttemptProgressCard(
    execution: ResearchExecutionRecord,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onReviewInterruptedRequests: () -> Unit,
    debugMode: Boolean = false,
    profileStatistics: List<dev.chungjungsoo.gptmobile.data.research.ResearchProfileStatistics> = emptyList(),
    profileNames: Map<String, String> = emptyMap(),
    onReviewScope: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onPause: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onFinishNow: (() -> Unit)? = null,
    paused: Boolean = false,
    sourceSessions: List<dev.chungjungsoo.gptmobile.data.research.ResearchSession> = emptyList()
) {
    val attempt = execution.attempt
    val presentation = remember(execution) { researchProgressPresentation(execution) }
    val history = remember(execution) { researchActivityHistory(execution) }
    var showSources by rememberSaveable(execution.accepted.taskId) { mutableStateOf(false) }
    var showWorkflow by rememberSaveable(execution.accepted.taskId) { mutableStateOf(false) }
    val canRetry = (attempt.state.terminal && attempt.state != ResearchAttemptState.COMPLETED) || attempt.state == ResearchAttemptState.BLOCKED_CONFIGURATION
    val needsReconciliation = attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TaskProgressHeading(if (paused) presentation.copy(headline = "Research paused", working = false) else presentation)
        if (paused) Text("Paused · captured evidence and prior charges are retained", style = MaterialTheme.typography.bodySmall)
        val latestSnapshot = sourceSessions.maxByOrNull { it.snapshot.updatedAt }?.snapshot
        latestSnapshot?.let { latest ->
            val collected = remember(sourceSessions, latest) {
                latest.copy(sources = sourceSessions.flatMap { it.snapshot.sources }, claims = sourceSessions.flatMap { it.snapshot.claims })
            }
            val counts = remember(collected) { researchProgressCounts(collected) }
            PublicActivitySummary(
                text = counts.summary,
                animateEntry = !attempt.state.terminal,
                lineIdentity = "research-counts:" + execution.accepted.taskId,
                sourceOwned = false
            )
            if (!attempt.state.terminal) ResearchFindingPreview(collected)
            TextButton(onClick = { showSources = true }) { Text("View sources and evidence") }
        }
        val acceptedPolicy = remember(execution.accepted.researchIntelligencePolicyJson) {
            execution.accepted.researchIntelligencePolicyJson?.let { runCatching { dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy.decode(it) }.getOrNull() }
        }
        acceptedPolicy?.takeIf { it.enabled }?.let { policy ->
            policy.automaticEffortFor(execution.accepted.taskText)?.let { effort ->
                Text("${effort.title} · adaptive research scope", style = MaterialTheme.typography.bodySmall)
            }
            if (debugMode) Text("Processing: ${policy.worker.profileUid?.let(profileNames::get) ?: "Selected profile unavailable"} · ${policy.pageAttemptLimit} page-attempt limit", style = MaterialTheme.typography.bodySmall)
            if (policy.reviewRequirement == dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement.REQUIRED_INDEPENDENT && !policy.independentReviewAvailable) {
                Text("Independent review remains an unmet criterion. Choose a distinct reviewer for a new authorized policy, or finish with this limitation disclosed.", style = MaterialTheme.typography.bodySmall)
            }
        }
        researchFailureAction(attempt.blockedReason)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (attempt.state == ResearchAttemptState.WAITING_RESOURCE) {
            Text(
                if (attempt.blockedReason?.contains("benchmark", ignoreCase = true) == true) "The saved attempt is waiting for the current benchmark trial to release its resource." else "The saved attempt is waiting for shared resources.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (needsReconciliation) Text("Earlier requests may have been accepted. Review the saved records before authorizing another attempt.", style = MaterialTheme.typography.bodySmall)
        if (needsReconciliation) {
            OutlinedButton(onClick = onReviewInterruptedRequests) { Text("Review interrupted requests") }
        }
        if (debugMode && history.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("research_activity_receipts")) {
                history.forEach { receipt ->
                    Text(
                        researchAttemptTitle(receipt.state) + if (receipt.dispatched) " · request dispatched" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (debugMode) ResearchProfileStatisticsPanel(profileStatistics, profileNames)
        if (canRetry && !needsReconciliation && onReviewScope != null) {
            TextButton(onClick = onReviewScope, modifier = Modifier.testTag("research_review_scope")) { Text("Narrow research questions") }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!attempt.state.terminal) OutlinedButton(onClick = onStop) { Text("Stop") }
            TextButton(onClick = { showWorkflow = true }) { Text("Workflow") }
            if (!attempt.state.terminal && !paused && onPause != null) OutlinedButton(onClick = onPause) { Text("Pause") }
            if (paused && onResume != null) OutlinedButton(onClick = onResume) { Text("Resume") }
            if (!attempt.state.terminal && !paused && onFinishNow != null) OutlinedButton(onClick = onFinishNow) { Text("Finish now") }
            if (canRetry) {
                OutlinedButton(onClick = onRetry, enabled = !needsReconciliation) {
                    Text(if (attempt.nextAction == ResearchNextAction.RETRY_DELIVERY) "Retry writing" else "Retry research")
                }
            }
        }
    }
    if (showSources) ResearchEvidenceDetails(sourceSessions, debugMode) { showSources = false }
    if (showWorkflow) ResearchEvidenceDetails(sourceSessions, debugMode, initialTab = 3) { showWorkflow = false }
}

/** Uses the same summary renderer as the standard chat activity feed. */
@Composable
internal fun ResearchFindingPreview(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot) {
    val finding = remember(snapshot.sources, snapshot.claims, snapshot.questionPlan) { latestResearchFinding(snapshot) } ?: return
    PublicActivitySummary(
        text = "Supported finding: $finding",
        animateEntry = true,
        lineIdentity = "research-finding:" + dev.chungjungsoo.gptmobile.data.research.researchHash(finding),
        sourceOwned = false
    )
}
