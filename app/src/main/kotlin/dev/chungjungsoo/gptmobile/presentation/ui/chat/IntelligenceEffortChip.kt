package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunControlSnapshot
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** A shared lower row keeps actions at their full touch size and gives the selector the remaining width. */
@Composable
internal fun ChatComposerActionRow(
    leadingActions: @Composable () -> Unit,
    trailingActions: @Composable () -> Unit,
    effortControl: (@Composable (Modifier) -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).testTag("chat_composer_actions"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        leadingActions()
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            effortControl?.invoke(Modifier.fillMaxWidth())
        }
        trailingActions()
    }
}

/** Both the selector and its range stay inside the input surface; only Apply changes future turns. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun IntelligenceEffortControls(
    effort: IntelligenceEffort?,
    onSelect: (IntelligenceEffort) -> Unit,
    leadingActions: @Composable () -> Unit,
    trailingActions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDeepenLastAnswer: (() -> Unit)? = null,
    answerDetail: ResponseDetail = ResponseDetail.NORMAL,
    onApplySettings: ((IntelligenceEffort, ResponseDetail) -> Unit)? = null,
    appliedReasoningSummary: String? = null,
    onOpenProfileSettings: (() -> Unit)? = null
) {
    // Reopening, receiving a committed preference, or losing admission discards edits.
    // The caller additionally keys this control to the conversation owner.
    var open by rememberSaveable(effort, enabled) { mutableStateOf(false) }
    var pending by rememberSaveable(open, effort, enabled) { mutableStateOf(effort ?: IntelligenceEffort.BALANCED) }
    var pendingDetail by rememberSaveable(open, answerDetail, enabled) { mutableStateOf(answerDetail) }
    val label = effort?.let { if (it == IntelligenceEffort.PRO) "PRO" else it.title }
        ?: stringResource(R.string.composer_profile_default)
    val controlDescription = stringResource(R.string.composer_effort_description, label)
    val expansionDescription = stringResource(if (open) R.string.composer_expanded else R.string.composer_collapsed)
    val rangeDescription = stringResource(R.string.composer_effort_range)
    BackHandler(enabled = open) { open = false }
    Column(modifier.fillMaxWidth()) {
        ChatComposerActionRow(leadingActions, trailingActions) { controlModifier ->
            Row(
                modifier = controlModifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = enabled, role = Role.Button) { open = !open }
                    .padding(horizontal = 8.dp)
                    .testTag("chat_intelligence_effort")
                    .semantics {
                        contentDescription = controlDescription
                        stateDescription = expansionDescription
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f)
                Text(label, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            }
        }
        if (open && enabled) {
            Column(Modifier.fillMaxWidth().testTag("chat_intelligence_panel")) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(pending.title, style = MaterialTheme.typography.titleSmall)
                    Slider(
                        value = pending.ordinal.toFloat(),
                        onValueChange = { pending = IntelligenceEffort.fromSlider(it.roundToInt()) },
                        valueRange = 0f..IntelligenceEffort.entries.lastIndex.toFloat(),
                        steps = IntelligenceEffort.entries.size - 2,
                        modifier = Modifier.fillMaxWidth().testTag("chat_intelligence_slider").semantics {
                            contentDescription = rangeDescription
                            stateDescription = pending.title
                        }
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Instant", style = MaterialTheme.typography.labelMedium)
                        Text("PRO", style = MaterialTheme.typography.labelMedium)
                    }
                    Text(pending.description, style = MaterialTheme.typography.bodySmall)
                    Text(
                        when (pending) {
                            IntelligenceEffort.INSTANT -> "Direct answer with minimum necessary lookup."
                            IntelligenceEffort.FAST -> "Quick answer with focused checks."
                            IntelligenceEffort.BALANCED -> "Task-sized search and evidence checks."
                            IntelligenceEffort.DEEP -> "Read supporting sources; plan and check substantive work."
                            IntelligenceEffort.PRO -> "Investigate evidence gaps and review substantive work within the accepted limits."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    appliedReasoningSummary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    onOpenProfileSettings?.let { openSettings ->
                        TextButton(onClick = openSettings, enabled = enabled) { Text("Profile settings") }
                    }
                    Text("Answer length", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ResponseDetail.entries.forEach { detail ->
                            FilterChip(
                                selected = pendingDetail == detail,
                                onClick = { pendingDetail = detail },
                                label = {
                                    Text(
                                        when (detail) {
                                            ResponseDetail.CONCISE -> "Concise"
                                            ResponseDetail.NORMAL -> "Standard"
                                            ResponseDetail.DETAILED -> "Detailed"
                                        }
                                    )
                                },
                                modifier = Modifier.testTag("chat_answer_detail_${detail.name.lowercase()}")
                            )
                        }
                    }
                    Text("Checking depth and answer length are independent. Explicit instructions in your message take priority.", style = MaterialTheme.typography.bodySmall)
                    if (effort == null) Text(stringResource(R.string.composer_effort_default_note), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.composer_effort_next_messages), style = MaterialTheme.typography.bodySmall)
                    if (onDeepenLastAnswer != null) {
                        TextButton(onClick = {
                            open = false
                            onDeepenLastAnswer()
                        }) { Text(stringResource(R.string.composer_effort_deeper_follow_up)) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 4.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { open = false }, modifier = Modifier.testTag("chat_intelligence_cancel")) { Text(stringResource(R.string.cancel)) }
                    TextButton(
                        onClick = {
                            val selected = pending
                            val selectedDetail = pendingDetail
                            open = false
                            if (onApplySettings != null) onApplySettings(selected, selectedDetail) else onSelect(selected)
                        },
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("chat_intelligence_apply")
                    ) { Text(stringResource(R.string.composer_effort_apply)) }
                }
            }
        }
    }
}

/** Only observed active ownership and retained statuses contribute; no combined ETA is inferred. */
internal data class IntelligenceRunProgress(val headline: String, val estimateRun: ActiveAgentRun? = null)

/** Only a claimed app-owned execution publishes a control snapshot to this row. */
@Composable
internal fun IntelligenceActiveRunControls(control: IntelligenceRunControlSnapshot, profileName: String, onAction: (IntelligenceRunAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("active_intelligence_controls")) {
        val status = when {
            control.pending == IntelligenceRunAction.FINISH_NOW -> R.string.active_effort_finishing
            control.pending == IntelligenceRunAction.THINK_DEEPER -> R.string.active_effort_review_queued
            control.reviewing -> R.string.active_effort_reviewing
            else -> R.string.active_effort_actions
        }
        Text(stringResource(status, profileName), style = MaterialTheme.typography.labelSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onAction(IntelligenceRunAction.FINISH_NOW) }, enabled = control.canFinish, modifier = Modifier.heightIn(min = 48.dp).testTag("active_effort_finish")) {
                Text(stringResource(R.string.active_effort_finish))
            }
            TextButton(onClick = { onAction(IntelligenceRunAction.THINK_DEEPER) }, enabled = control.canThinkDeeper, modifier = Modifier.heightIn(min = 48.dp).testTag("active_effort_deeper")) {
                Text(stringResource(R.string.active_effort_deeper))
            }
        }
    }
}

internal fun intelligenceRunProgress(
    runs: List<ActiveAgentRun>,
    statuses: Map<String, String>,
    runningToolIds: Set<String>
): IntelligenceRunProgress? {
    val active = runs.filter { run ->
        val status = statuses[run.runId]
        status !in AgentRunStatus.terminal || status == AgentRunStatus.WAITING_FOR_APPROVAL
    }
    if (active.isEmpty() || active.none { it.acceptedIntelligenceEffort != null }) return null
    val levels = active.map { it.acceptedIntelligenceEffort }.distinct()
    val effort = if (levels.size == 1) requireNotNull(levels.single()).title else "Mixed intelligence settings"

    fun stage(run: ActiveAgentRun): String {
        val status = statuses[run.runId]
        return when {
            status == AgentRunStatus.WAITING_MEMORY -> "Waiting for available memory"
            status == AgentRunStatus.WAITING_FOR_APPROVAL -> "Waiting for your choice"
            status == AgentRunStatus.WAITING_PROVIDER_LIMIT -> "Waiting to resume"
            status == AgentRunStatus.WAITING_REMOTE_JOB -> "Waiting for the remote job"
            status == AgentRunStatus.QUEUED -> "Queued"
            status != AgentRunStatus.RUNNING -> "Awaiting run status"
            run.phase == LocalInferencePhase.CANCELLING -> "Stopping local inference"
            run.phase == LocalInferencePhase.RESETTING -> "Resetting local inference"
            run.phase == LocalInferencePhase.QUEUED -> "Waiting for local inference"
            run.runId in runningToolIds -> "Using tools"
            run.combinedStage != null -> run.combinedStage.label
            run.phase == LocalInferencePhase.INSPECTING -> "Inspecting local model"
            run.phase == LocalInferencePhase.LOADING -> "Loading local model"
            run.phase == LocalInferencePhase.PREFILL -> "Processing prompt"
            run.phase == LocalInferencePhase.GENERATING -> "Generating"
            else -> "Running"
        }
    }

    if (active.size > 1) {
        val stages = active.map(::stage).distinct()
        val summary = stages.singleOrNull() ?: "Mixed stages"
        return IntelligenceRunProgress("$effort · ${active.size} active runs · $summary · ETA unavailable")
    }

    val run = active.single()
    val mayEstimate = statuses[run.runId] == AgentRunStatus.RUNNING &&
        run.phase !in setOf(LocalInferencePhase.QUEUED, LocalInferencePhase.CANCELLING, LocalInferencePhase.RESETTING) &&
        run.combinedStage == null &&
        run.intelligenceForecast != null &&
        run.intelligenceEstimateStartedNanos != null
    return IntelligenceRunProgress(
        "$effort · ${stage(run)}" + if (mayEstimate) "" else " · ETA unavailable",
        run.takeIf { mayEstimate }
    )
}

/** An invalidated historical range never survives merely because the active run is unchanged. */
internal fun intelligenceRunEstimateText(progress: IntelligenceRunProgress, elapsedMillis: Long): String {
    val run = progress.estimateRun ?: return progress.headline
    val estimate = run.intelligenceForecast?.currentEstimate()
    return progress.headline + " · " + (estimate?.liveLabel(elapsedMillis) ?: "ETA unavailable")
}

/** The optional display timer never delays or controls inference. */
@Composable
internal fun IntelligenceRunEstimateLabel(progress: IntelligenceRunProgress, modifier: Modifier = Modifier) {
    val run = progress.estimateRun
    val forecast = run?.intelligenceForecast
    val start = run?.intelligenceEstimateStartedNanos
    if (run == null || forecast == null || start == null) {
        Text(
            text = progress.headline,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier
        )
        return
    }
    fun elapsedMillis(): Long = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(0L)
    var elapsed by remember(run.runId, start, forecast) { mutableStateOf(elapsedMillis()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(run.runId, start, forecast, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                elapsed = elapsedMillis()
                delay(1000L)
            }
        }
    }
    Text(
        text = intelligenceRunEstimateText(progress, elapsed),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
