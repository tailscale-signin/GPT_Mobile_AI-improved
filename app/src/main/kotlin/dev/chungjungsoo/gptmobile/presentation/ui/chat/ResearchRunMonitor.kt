package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.research.ResearchAttemptState
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchNextAction
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchAction
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchSheet
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTheme
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ResearchRunActions(
    val close: () -> Unit,
    val pause: (() -> Unit)?,
    val resume: (() -> Unit)?,
    val finish: (() -> Unit)?,
    val stop: () -> Unit,
    val background: (() -> Unit)?,
    val retry: () -> Unit,
    val review: () -> Unit,
    val scope: (() -> Unit)?,
    val open: (() -> Unit)?,
    val follow: (() -> Unit)?
) {
    fun leaveAndRun(action: () -> Unit) {
        close()
        action()
    }
}

private enum class RunSheet { CONTROLS, DETAILS, HISTORY, FINISH, STOP, ALL_SOURCES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchRunMonitor(
    execution: ResearchExecutionRecord,
    policy: ResearchIntelligencePolicy?,
    sessions: List<ResearchSession>,
    profileNames: Map<String, String>,
    readable: Int,
    live: Boolean,
    paused: Boolean,
    debug: Boolean,
    actions: ResearchRunActions
) = key(execution.attempt.attemptId) {
    val accepted = execution.accepted
    val attempt = execution.attempt
    val waiting = attempt.state == ResearchAttemptState.WAITING_PROVIDER_LIMIT || attempt.state == ResearchAttemptState.WAITING_RESOURCE
    val canFinish = live &&
        !paused &&
        actions.finish != null &&
        attempt.state != ResearchAttemptState.SYNTHESIZING &&
        attempt.state != ResearchAttemptState.VALIDATING
    val needsReview = attempt.nextAction == ResearchNextAction.RECONCILE_REQUESTS
    val delivered = attempt.state == ResearchAttemptState.COMPLETED || attempt.state == ResearchAttemptState.PARTIAL
    val history = remember(execution) { researchActivityHistory(execution) }
    val notice = remember(execution, paused) { execution.runNotice(paused, System.currentTimeMillis()) }
    val clock = remember(execution, policy) {
        val started = execution.writingRetryAtMillis()
        if (started == null || policy == null) {
            policy
        } else {
            val duration = policy.deadlineAtMillis - policy.acceptedAtMillis
            policy.copy(acceptedAtMillis = started, deadlineAtMillis = started + minOf(duration, Long.MAX_VALUE - started))
        }
    }
    val data by produceState<ResearchRunEvidence?>(null, accepted, sessions, policy) {
        value = withContext(Dispatchers.Default) { projectResearchRunEvidence(accepted, sessions, policy) }
    }
    var sheet by remember { mutableStateOf<RunSheet?>(null) }
    var source by remember { mutableStateOf<ResearchSource?>(null) }
    var tab by rememberSaveable { mutableStateOf(0) }
    val stage = attempt.state.runStage()
    val status = when {
        delivered -> if (attempt.state == ResearchAttemptState.COMPLETED) "Complete" else "Partial"
        !live -> "Review"
        paused -> "Paused"
        waiting -> "Waiting"
        else -> "Live"
    }
    val title = when {
        paused && live -> "Paused"
        needsReview -> "Needs attention"
        else -> stage?.heading ?: researchAttemptTitle(attempt.state)
    }
    val route = policy?.worker?.routeName(profileNames)
    val effort = accepted.effortPreset ?: policy?.automaticEffortFor(accepted.taskText)
    val strap = listOfNotNull(effort?.title?.removeSuffix(" mode"), route).joinToString("  ·  ").ifBlank { "Research" }
    val overflow = { sheet = RunSheet.CONTROLS }
    ResearchTheme {
        FadingDialog(fullScreenScene = true, onDismissRequest = actions.close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Scaffold(Modifier.fillMaxSize().testTag("research_run_monitor")) { padding ->
                Column(
                    Modifier.fillMaxSize().padding(padding),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = actions.close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to conversation") }
                        Text("Research", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = overflow) { Icon(Icons.Rounded.MoreHoriz, "Run options") }
                    }
                    LazyColumn(
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f).padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(strap.uppercase(Locale.ROOT), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                                val tint = if (status == "Live" || status == "Complete") MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                                Surface(shape = RoundedCornerShape(20.dp), color = tint.copy(alpha = .13f)) {
                                    Text(status, Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = tint, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Text(title, Modifier.padding(top = 8.dp).testTag("research_run_stage"), style = MaterialTheme.typography.headlineMedium)
                            Text(accepted.taskText, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        item {
                            RunMetrics(
                                readable,
                                accepted.targetSources,
                                data,
                                clock,
                                policy?.automaticEffortFor(accepted.taskText) != null,
                                if (attempt.state.terminal) attempt.updatedAt else null,
                                live && !paused && !waiting
                            )
                            remember(data) { researchTextProgress(data?.sources.orEmpty()) }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        item { RunStages(stage, history.mapNotNull { it.state.runStage() }.toSet()) }
                        if (notice != null) item { RunNotice(notice) }
                        if (delivered && !needsReview && attempt.nextAction == ResearchNextAction.RETRY_DELIVERY) {
                            item {
                                TextButton(onClick = { actions.leaveAndRun(actions.retry) }) { Text("Retry writing") }
                            }
                        }
                        if (policy?.reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT && !policy.independentReviewAvailable) {
                            item { RunNotice("Required independent review is unavailable. This criterion remains open.") }
                        }
                        item { RunTabs(tab) { tab = it } }
                        when (tab) {
                            0 -> item {
                                RunActivity(
                                    accepted.rootWorkId,
                                    live && !paused,
                                    data,
                                    stage,
                                    onDetails = { sheet = RunSheet.DETAILS },
                                    onSource = { source = it }
                                )
                            }
                            1 -> {
                                item {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Recent sources", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                        if (sessions.isNotEmpty()) TextButton(onClick = { sheet = RunSheet.ALL_SOURCES }) { Text("Search all") }
                                    }
                                    if (data?.sources.isNullOrEmpty()) RunNotice(if (live) "Sources will appear after discovery." else "No sources are available for this attempt.")
                                }
                                items(data?.sources.orEmpty()) { capture -> RunSource(capture) { source = capture } }
                            }
                            2 -> {
                                item { Text(accepted.taskText, style = MaterialTheme.typography.titleSmall) }
                                if (data?.questions.isNullOrEmpty()) item { RunNotice("No saved questions yet.") }
                                items(data?.questions.orEmpty()) { question ->
                                    RunQuestion(question, data)
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when {
                            live -> {
                                val toggle = if (paused) actions.resume else actions.pause
                                if (toggle != null) RunButton(if (paused) "Resume" else "Pause", Modifier.weight(1f), paused, toggle)
                                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                    IconButton(onClick = overflow) { Icon(Icons.Rounded.MoreHoriz, "Run controls") }
                                }
                                if (canFinish) RunButton("Finish now", Modifier.weight(1f)) { sheet = RunSheet.FINISH }
                            }
                            needsReview -> RunButton("Review interrupted requests", Modifier.weight(1f)) { actions.leaveAndRun(actions.review) }
                            delivered && actions.open != null -> RunButton("Open report", Modifier.weight(1f)) { actions.leaveAndRun(actions.open) }
                            attempt.state == ResearchAttemptState.COMPLETED -> RunButton("Back to conversation", Modifier.weight(1f), onClick = actions.close)
                            else -> {
                                val label = when {
                                    execution.requiresFreshDraft(System.currentTimeMillis()) -> "Prepare new draft"
                                    attempt.nextAction == ResearchNextAction.RETRY_DELIVERY -> "Retry writing"
                                    else -> "Retry research"
                                }
                                RunButton(label, Modifier.weight(1f)) { actions.leaveAndRun(actions.retry) }
                            }
                        }
                    }
                }
            }
            when (sheet) {
                RunSheet.CONTROLS -> ResearchSheet(onDismissRequest = { sheet = null }) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                        Text("Run controls", style = MaterialTheme.typography.titleLarge)
                        if (live && !paused && actions.background != null) {
                            TextButton(onClick = {
                                sheet = null
                                actions.background.invoke()
                            }) { Text("Run in background") }
                        }
                        if (canFinish) TextButton(onClick = { sheet = RunSheet.FINISH }) { Text("Finish now") }
                        if (!attempt.state.terminal) TextButton(onClick = { sheet = RunSheet.STOP }) { Text("Stop research", color = MaterialTheme.colorScheme.error) }
                        if (delivered && !needsReview && actions.follow != null) TextButton(onClick = { actions.leaveAndRun(actions.follow) }) { Text("Continue research") }
                        if (!live && !needsReview && attempt.state != ResearchAttemptState.COMPLETED && actions.scope != null) {
                            TextButton(onClick = { actions.leaveAndRun(actions.scope) }) { Text("Narrow research questions") }
                        }
                        TextButton(onClick = { sheet = RunSheet.DETAILS }) { Text("Processing details") }
                        TextButton(onClick = { sheet = RunSheet.HISTORY }) { Text("Full activity") }
                    }
                }
                RunSheet.DETAILS -> ResearchSheet(onDismissRequest = { sheet = null }) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Processing details", style = MaterialTheme.typography.titleLarge)
                        Text("Answer profiles · " + accepted.participantUids.joinToString { profileNames[it] ?: "Unavailable" })
                        accepted.reviewedPlan?.let { Text("Deliverable · ${it.format.label}") }
                        if (accepted.sourceScope.isNotBlank()) Text("Source scope · " + accepted.sourceScope.lowercase(Locale.ROOT).replace('_', ' '))
                        if (accepted.targetSources > 0) Text("Shared target · ${accepted.targetSources} readable sources")
                        if (policy != null) {
                            val fallback = policy.fallback?.routeName(profileNames)?.let { "Fallback to $it" } ?: "No fallback"
                            Text("Processing · $route · $fallback")
                            Text("Up to ${policy.acquisitionWorkers} readers and ${policy.inferenceSlots} model requests at once")
                            Text("${policy.pageAttemptLimit} page attempts · ${policy.completionReservePercent}% reserved for completion")
                            Text("Cloud limit · US$" + java.math.BigDecimal.valueOf(policy.cloudBudgetMicros, 6).stripTrailingZeros().toPlainString())
                            Text(
                                when (policy.reviewRequirement) {
                                    ResearchReviewRequirement.REQUIRED_INDEPENDENT -> "Independent review required"
                                    ResearchReviewRequirement.PREFERRED_INDEPENDENT -> "Independent review preferred"
                                    ResearchReviewRequirement.PASSAGE_CHECK_ONLY -> "Passage checks only"
                                }
                            )
                        }
                        RunNotice("All profiles share one target. Repeat captures and abstracts do not increase the readable count. The plan tracks which questions have supporting evidence.")
                        TextButton(onClick = { sheet = RunSheet.HISTORY }) { Text("Full activity") }
                    }
                }
                RunSheet.HISTORY -> ResearchSheet(onDismissRequest = { sheet = null }) {
                    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text("Full activity", style = MaterialTheme.typography.titleLarge) }
                        if (sessions.isNotEmpty()) item { TextButton(onClick = { sheet = RunSheet.ALL_SOURCES }) { Text("Evidence and model activity") } }
                        if (history.isEmpty()) item { Text("No saved activity for this attempt.") }
                        items(history) { receipt ->
                            Text(researchAttemptTitle(receipt.state) + if (receipt.dispatched) " · request dispatched" else "")
                            HorizontalDivider()
                        }
                    }
                }
                RunSheet.ALL_SOURCES -> ResearchEvidenceDetails(sessions, debug) { sheet = null }
                RunSheet.FINISH -> if (canFinish) {
                    ResearchFinishConfirmation(readable, { sheet = null }) {
                        sheet = null
                        actions.finish.invoke()
                    }
                }
                RunSheet.STOP -> if (!attempt.state.terminal) {
                    FadingAlertDialog(
                        onDismissRequest = { sheet = null },
                        title = { Text("Stop this attempt?") },
                        text = { Text("Stop collecting evidence and keep the work already saved. Starting again requires a new draft.") },
                        confirmButton = {
                            TextButton(onClick = {
                                sheet = null
                                actions.stop()
                            }) { Text("Stop research") }
                        },
                        dismissButton = { TextButton(onClick = { sheet = null }) { Text("Cancel") } }
                    )
                }
                null -> Unit
            }
            source?.let { capture ->
                RunCapture(capture, data?.finding?.takeIf { it.second === capture }?.first) { source = null }
            }
        }
    }
}

@Composable
internal fun ResearchFinishConfirmation(readable: Int, dismiss: () -> Unit, confirm: () -> Unit) {
    FadingAlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Finish with partial coverage?") },
        text = {
            Text(
                if (readable > 0) {
                    "Use the evidence retained so far ($readable readable). Unanswered questions and skipped work will remain open."
                } else {
                    "No readable evidence is available yet. Finishing now may leave you without a supported answer."
                }
            )
        },
        confirmButton = { TextButton(onClick = confirm) { Text("Finish with current evidence") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Keep working") } }
    )
}

@Composable
private fun RunButton(label: String, modifier: Modifier, primary: Boolean = true, onClick: () -> Unit) {
    if (primary) {
        ResearchAction(onClick, true, modifier) { Text(label, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold) }
    } else {
        Row(
            modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}
