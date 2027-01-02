package dev.chungjungsoo.gptmobile.presentation.ui.chat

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.ActiveAgentRun
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyForecast
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunControlSnapshot
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase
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
            effortControl?.invoke(Modifier)
        }
        trailingActions()
    }
}

/** Focus, including a hardware keyboard, owns the selected composer layout. */
internal data class ComposerEditingState(val focused: Boolean = false, val imeVisible: Boolean = false, val foreground: Boolean = true, val controlsSettled: Boolean = true) {
    val showEffort: Boolean get() = focused && foreground && controlsSettled
}

internal val LocalComposerEditing = androidx.compose.runtime.staticCompositionLocalOf { ComposerEditingState() }

/** The mode is a trigger only. No slider or settings dialog is mounted until explicitly opened. */
@Composable
internal fun IntelligenceEffortControls(
    effort: IntelligenceEffort?,
    onSelect: (IntelligenceEffort) -> Unit,
    leadingActions: @Composable () -> Unit,
    trailingActions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val editing = LocalComposerEditing.current
    val anchor = LocalComposerOverlayAnchor.current
    val visible = editing.showEffort
    val selected = effort?.availableWhen(LocalUltraEnabled.current)
    val effective = selected ?: IntelligenceEffort.BALANCED
    val label = selected?.composerTitle() ?: stringResource(R.string.composer_profile_default)
    val keyboardInput = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard
    val colors = rememberComposerColors()
    val activeColor = if (effective == IntelligenceEffort.PRO) ProNavy else ultraSliderColor(effective, colors.accent, colors.surface)
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, editing.foreground, anchor?.open) {
        if (!enabled || !editing.foreground || anchor?.open == false) {
            open = false
            anchor?.open = false
        }
    }
    androidx.compose.runtime.DisposableEffect(anchor) {
        onDispose { anchor?.open = false }
    }
    Column(modifier.fillMaxWidth()) {
        ChatComposerActionRow(leadingActions, trailingActions) { controlModifier ->
            androidx.compose.animation.AnimatedVisibility(
                visible = visible,
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150))
            ) {
                TextButton(
                    onClick = {
                        if (anchor != null && anchor.bounds.width > 0f && anchor.bounds.height > 0f) {
                            anchor.open = true
                            open = true
                        }
                    },
                    enabled = enabled && visible,
                    modifier = controlModifier.heightIn(min = 48.dp)
                        .focusProperties { canFocus = keyboardInput }
                        .testTag("chat_intelligence_effort")
                        .then(if (visible) Modifier.semantics { contentDescription = "Intelligence level, $label" } else Modifier.clearAndSetSemantics { }),
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    if (effective.isProOrUltra) {
                        val motion = enabled &&
                            visible &&
                            editing.foreground &&
                            dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled.current &&
                            !dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort.current.reduceDecorativeEffects
                        Text(
                            effective.sliderTitle(),
                            Modifier.effortTwinkles(effective == IntelligenceEffort.ULTRA, motion)
                                .effortShimmer(effective, colors.surface, motion),
                            style = MaterialTheme.typography.labelLarge.copy(
                                brush = effortInk(effective, colors.surface),
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                            )
                        )
                    } else {
                        Icon(effective.composerIcon(), null, Modifier.size(16.dp), tint = activeColor)
                        Text(
                            label,
                            Modifier.padding(start = 4.dp).weight(1f, fill = false),
                            style = MaterialTheme.typography.labelLarge,
                            color = activeColor,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = activeColor)
                    }
                }
            }
        }
    }
    if (open && anchor != null && anchor.open) {
        ComposerIntelligenceOverlay(anchor, effective, onSelect) {
            open = false
            anchor.open = false
        }
    }
}

/** Secondary response choices remain in Conversation Settings, outside the composer. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ConversationResponseSettings(
    effort: IntelligenceEffort?,
    onSelectEffort: (IntelligenceEffort?) -> Unit,
    answerDetail: ResponseDetail?,
    onSelectAnswerDetail: (ResponseDetail?) -> Unit,
    enabled: Boolean = true,
    profilePreview: (@Composable (IntelligenceEffort?) -> Unit)? = null
) {
    val ultraEnabled = LocalUltraEnabled.current
    val selectedEffort = effort?.availableWhen(ultraEnabled)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Intelligence level", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = effort == null,
                onClick = { onSelectEffort(null) },
                enabled = enabled,
                label = { Text(stringResource(R.string.composer_profile_default)) },
                modifier = Modifier.testTag("chat_effort_default")
            )
            IntelligenceEffort.availableLevels(ultraEnabled).forEach { level ->
                FilterChip(
                    selected = selectedEffort == level,
                    onClick = { onSelectEffort(level) },
                    enabled = enabled,
                    label = { Text(level.composerTitle(), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) },
                    colors = if (level == IntelligenceEffort.PRO) {
                        FilterChipDefaults.filterChipColors(
                            containerColor = ProTint,
                            labelColor = ProNavy,
                            selectedContainerColor = ProTint,
                            selectedLabelColor = ProNavy
                        )
                    } else {
                        FilterChipDefaults.filterChipColors()
                    },
                    modifier = Modifier.testTag("chat_effort_setting_${level.name.lowercase()}")
                )
            }
        }
        selectedEffort?.let { selected ->
            Text(selected.description, style = MaterialTheme.typography.bodySmall)
        }
        Text(stringResource(R.string.composer_answer_length), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = answerDetail == null,
                onClick = { onSelectAnswerDetail(null) },
                enabled = enabled,
                label = { Text("Automatic") },
                modifier = Modifier.testTag("chat_answer_detail_auto")
            )
            ResponseDetail.entries.forEach { detail ->
                FilterChip(
                    selected = answerDetail == detail,
                    onClick = { onSelectAnswerDetail(detail) },
                    enabled = enabled,
                    label = { Text(responseDetailLabel(detail)) },
                    modifier = Modifier.testTag("chat_answer_detail_${detail.name.lowercase()}")
                )
            }
        }
        Text("Automatic follows your intelligence level. Selecting a level resets any answer-length override. Changes apply to your next messages.", style = MaterialTheme.typography.bodySmall)
        if (profilePreview != null) {
            var showProfiles by rememberSaveable { mutableStateOf(false) }
            val state = stringResource(if (showProfiles) R.string.composer_expanded else R.string.composer_collapsed)
            TextButton(
                onClick = { showProfiles = !showProfiles },
                modifier = Modifier.testTag("chat_profile_preview").semantics { stateDescription = state }
            ) {
                Text(stringResource(R.string.composer_profile_preview))
            }
            if (showProfiles) profilePreview(effort)
        }
    }
}

private fun responseDetailLabel(detail: ResponseDetail): String = when (detail) {
    ResponseDetail.CONCISE -> "Concise answer"
    ResponseDetail.NORMAL -> "Standard answer"
    ResponseDetail.DETAILED -> "Detailed answer"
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
        return IntelligenceRunProgress("$effort · ${active.size} active runs · $summary")
    }

    val run = active.single()
    val mayEstimate = statuses[run.runId] == AgentRunStatus.RUNNING &&
        run.runId !in runningToolIds &&
        (run.phase == null || run.phase == LocalInferencePhase.GENERATING) &&
        run.combinedStage == null &&
        run.intelligenceForecast != null &&
        run.intelligenceEstimateStartedNanos != null
    return IntelligenceRunProgress(
        "$effort · ${stage(run)}",
        run.takeIf { mayEstimate }
    )
}

/** An invalidated historical range never survives merely because the active run is unchanged. */
internal fun intelligenceRunEstimateText(progress: IntelligenceRunProgress, elapsedMillis: Long): String {
    val run = progress.estimateRun ?: return progress.headline
    val estimate = run.intelligenceForecast?.currentEstimate()
    return estimate?.let { progress.headline + " · " + it.liveLabel(elapsedMillis) } ?: progress.headline
}

/** Publish a final unavailable frame before retiring an invalidated forecast. */
internal suspend fun observeIntelligenceEstimate(
    forecast: IntelligenceLatencyForecast,
    elapsedMillis: () -> Long,
    publish: (Long?) -> Unit
) {
    while (forecast.currentEstimate() != null) {
        publish(elapsedMillis())
        delay(1000L)
    }
    publish(null)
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
    var elapsed by remember(run.runId, start, forecast) {
        mutableStateOf(elapsedMillis().takeIf { forecast.currentEstimate() != null })
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(run.runId, start, forecast, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            observeIntelligenceEstimate(forecast, ::elapsedMillis) { elapsed = it }
        }
    }
    Text(
        text = elapsed?.let { intelligenceRunEstimateText(progress, it) } ?: progress.headline,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
