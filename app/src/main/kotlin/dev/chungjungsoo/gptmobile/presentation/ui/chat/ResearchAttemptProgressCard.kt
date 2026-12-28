package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.readableWorkCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    sourceSessions: List<ResearchSession> = emptyList(),
    onBackground: (() -> Unit)? = null,
    onOpenReport: (() -> Unit)? = null,
    onContinue: (() -> Unit)? = null
) {
    val attempt = execution.attempt
    val presentation = remember(execution) { researchProgressPresentation(execution) }
    val history = remember(execution) { researchActivityHistory(execution) }
    var showSources by rememberSaveable(execution.accepted.taskId) { mutableStateOf(false) }
    var showWorkflow by rememberSaveable(execution.accepted.taskId) { mutableStateOf(false) }
    val canRetry = (attempt.state.terminal && attempt.state != ResearchAttemptState.COMPLETED) || attempt.state == ResearchAttemptState.BLOCKED_CONFIGURATION
    val needsReconciliation = attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS
    val root = execution.accepted.rootWorkId
    val sessions = remember(sourceSessions, execution.accepted) {
        sourceSessions.filter(execution.accepted::ownsSession)
    }
    val sources = remember(sessions) { sessions.flatMap { it.snapshot.sources } }
    // The durable count applies the accepted eligibility policy across all contributors.
    // Before its first receipt, restored sessions may already contain readable captures.
    val readable = remember(sessions, attempt.evidenceRevision, attempt.readableSources) {
        if (attempt.evidenceRevision != null || sessions.isEmpty()) attempt.readableSources else sources.readableWorkCount()
    }
    val acceptedPolicy = remember(execution.accepted.researchIntelligencePolicyJson) {
        execution.accepted.researchIntelligencePolicyJson?.let { runCatching { ResearchIntelligencePolicy.decode(it) }.getOrNull() }
    }
    val live = !attempt.state.terminal && !needsReconciliation && attempt.state != ResearchAttemptState.BLOCKED_CONFIGURATION
    val delivered = attempt.state == ResearchAttemptState.COMPLETED || attempt.state == ResearchAttemptState.PARTIAL
    var showHistory by rememberSaveable(attempt.attemptId) { mutableStateOf(false) }
    var monitor by rememberSaveable(attempt.attemptId) {
        mutableStateOf(live && execution.accepted.reviewedPlan != null)
    }
    var finishing by rememberSaveable(attempt.attemptId) { mutableStateOf(false) }
    val canFinish = live && !paused && onFinishNow != null && attempt.state !in setOf(ResearchAttemptState.SYNTHESIZING, ResearchAttemptState.VALIDATING)
    if (monitor) {
        ResearchRunMonitor(
            execution = execution,
            policy = acceptedPolicy?.takeIf { it.enabled },
            sessions = sessions,
            profileNames = profileNames,
            readable = readable,
            live = live,
            paused = paused,
            debug = debugMode,
            actions = ResearchRunActions(
                close = { monitor = false },
                pause = onPause,
                resume = onResume,
                finish = onFinishNow,
                stop = onStop,
                background = onBackground,
                retry = onRetry,
                review = onReviewInterruptedRequests,
                scope = onReviewScope,
                open = onOpenReport,
                follow = onContinue
            )
        )
        TaskProgressHeading(presentation, modifier.padding(16.dp))
        return
    }
    if (finishing && canFinish) {
        ResearchFinishConfirmation(readable, { finishing = false }) {
            finishing = false
            onFinishNow?.invoke()
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TaskProgressHeading(
                if (paused && live) presentation.copy(headline = "Research paused", working = false, detail = null) else presentation.copy(detail = null)
            )
            TextButton(onClick = { monitor = true }, modifier = Modifier.testTag("research_open_monitor")) {
                Text(if (live) "View live research" else "Review research")
            }
            ResearchLiveProgress(
                root = root,
                readable = readable,
                target = execution.accepted.targetSources,
                active = live,
                paused = paused,
                sources = sources,
                policy = acceptedPolicy,
                adaptive = acceptedPolicy?.takeIf { it.enabled }?.automaticEffortFor(execution.accepted.taskText) != null
            )
            if (paused && live) Text("Current requests can finish. The time limit still applies.", style = MaterialTheme.typography.bodySmall)
            if (sessions.isNotEmpty()) {
                // Drop the previous finding immediately on a scope, policy or capture change.
                key(execution.accepted, sessions, acceptedPolicy) {
                    val compact by produceState<CompactResearchEvidence?>(null) {
                        value = withContext(Dispatchers.Default) {
                            compactResearchEvidence(execution.accepted, sessions, acceptedPolicy?.takeIf { it.enabled })
                        }
                    }
                    compact?.let { evidence ->
                        val counts = evidence.counts
                        remember(sources) { researchTextProgress(sources) }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (counts.reviewedClaims > 0) {
                            val label = if (counts.reviewedClaims == 1) "claim" else "claims"
                            Text("${counts.reviewedClaims} $label checked · ${counts.independentClaims} independently reviewed", style = MaterialTheme.typography.bodySmall)
                        }
                        if (live) evidence.finding?.let { ResearchFindingPreview(it, MaterialTheme.colorScheme.surfaceContainer) }
                        if (debugMode) Text(counts.summary, style = MaterialTheme.typography.bodySmall)
                    }
                }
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
            (execution.deliveryGuidance() ?: researchFailureAction(attempt.blockedReason))?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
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
            if (debugMode) ResearchProfileStatisticsPanel(profileStatistics, profileNames)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (live && !paused && onPause != null) Button(onClick = onPause) { Text("Pause") }
                if (live && paused && onResume != null) Button(onClick = onResume) { Text("Resume") }
                if (canFinish) {
                    OutlinedButton(onClick = { finishing = true }) { Text("Finish now") }
                }
                if (delivered && onOpenReport != null) Button(onClick = onOpenReport) { Text("Open report") }
                if (delivered && onContinue != null && !needsReconciliation) OutlinedButton(onClick = onContinue) { Text("Continue research") }
                if (canRetry && (attempt.nextAction == ResearchNextAction.RETRY_DELIVERY || !(delivered && onContinue != null && !needsReconciliation))) {
                    OutlinedButton(onClick = onRetry, enabled = !needsReconciliation) {
                        Text(
                            when {
                                execution.requiresFreshDraft(System.currentTimeMillis()) -> "Start again"
                                attempt.nextAction == ResearchNextAction.RETRY_DELIVERY -> "Retry writing"
                                else -> "Retry research"
                            }
                        )
                    }
                }
                if (live && !paused && onBackground != null) TextButton(onClick = onBackground) { Text("Run in background") }
                if (!attempt.state.terminal) TextButton(onClick = onStop) { Text("Stop") }
            }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sessions.isNotEmpty()) TextButton(onClick = { showSources = true }) { Text("Sources") }
                if (history.isNotEmpty() || sessions.isNotEmpty()) {
                    TextButton(
                        onClick = { if (sessions.isNotEmpty()) showWorkflow = true else showHistory = !showHistory },
                        modifier = Modifier.testTag("research_activity_history")
                    ) { Text(if (showHistory) "Hide activity" else "Activity") }
                }
                if (canRetry && !needsReconciliation && onReviewScope != null) {
                    TextButton(onClick = onReviewScope, modifier = Modifier.testTag("research_review_scope")) { Text("Narrow research questions") }
                }
            }
            if ((debugMode || showHistory) && history.isNotEmpty()) {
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
        }
    }
    if (showSources) ResearchEvidenceDetails(sessions, debugMode) { showSources = false }
    if (showWorkflow) ResearchEvidenceDetails(sessions, debugMode, initialTab = 3) { showWorkflow = false }
}

/** Uses the same summary renderer as the standard chat activity feed. */
@Composable
internal fun ResearchFindingPreview(snapshot: dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot, background: Color) {
    val finding = remember(snapshot.sources, snapshot.claims, snapshot.questionPlan) { latestResearchFinding(snapshot) } ?: return
    ResearchFindingPreview(finding, background)
}

@Composable
private fun ResearchFindingPreview(finding: String, background: Color) {
    PublicActivitySummary(
        text = "Supported finding: $finding",
        animateEntry = true,
        lineIdentity = "research-finding:" + dev.chungjungsoo.gptmobile.data.research.researchHash(finding),
        sourceOwned = false,
        background = background
    )
}
