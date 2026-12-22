package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.minimumResearchMinutes
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.setting.retrievalProfileLabel
import kotlin.math.roundToInt

internal fun ResearchContentScope.displayName(): String = when (this) {
    ResearchContentScope.WEB_AND_PAPERS -> "Web + papers"
    ResearchContentScope.PAPERS_ONLY -> "Papers only"
    ResearchContentScope.WEB_ONLY -> "Web only"
}

private enum class ResearchPicker(val title: String) {
    DEPTH("Research depth"),
    TIME("Maximum duration"),
    SCOPE("Source type"),
    PROFILE("AI profile")
}

/** One setting owns both the slider and the count. Nothing in this editor dispatches a request. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchRunOptions(
    selection: MultiSearchResearchSelection,
    defaults: ResearchIntelligenceSettings?,
    profiles: List<PlatformV2>,
    onChange: (MultiSearchResearchSelection) -> Unit,
    enabled: Boolean = true,
    participantLabel: String? = null,
    participants: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null
) {
    var picker by rememberSaveable { mutableStateOf<ResearchPicker?>(null) }
    val settings = selection.intelligence ?: defaults ?: ResearchIntelligenceSettings()
    val ultraEnabled = LocalUltraEnabled.current
    val levels = IntelligenceEffort.availableLevels(ultraEnabled)
    val effort = (selection.effortPreset ?: researchPresetForDepth(selection.depth)).availableWhen(ultraEnabled)
    val current = selection.withEffortPreset(effort)
    val count = current.presetSourceTarget
    val minutes = settings.wallDeadlineSeconds / 60
    val minimum = settings.minimumResearchMinutes
    val editable = enabled && settings.supported
    val choices = remember(profiles) { researchProfileChoices(profiles) }
    val route = settings.defaultProfile
    val problem = remember(settings, profiles) { settings.researchRouteIssue(profiles) }
    val colors = MaterialTheme.colorScheme
    val label = retrievalProfileLabel(route, choices)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ResearchChoice(current.scope.displayName(), "Source type", Icons.Rounded.Public, "research_scope", editable) {
                picker = ResearchPicker.SCOPE
            }
            ResearchChoice("$count sources", "Source target", Icons.Rounded.Layers, "research_sources", editable, highlighted = true) {
                picker = ResearchPicker.DEPTH
            }
            ResearchChoice("$minutes min", "Maximum duration", Icons.Rounded.Schedule, "research_duration", editable) {
                picker = ResearchPicker.TIME
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Research depth", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text(effort.composerTitle(), style = MaterialTheme.typography.labelLarge, color = ultraSliderColor(effort, colors.primary, colors.surface), fontWeight = FontWeight.Bold)
        }
        Column {
            UltraDecoratedSlider(
                effort = effort,
                value = effort.ordinal.toFloat(),
                onValueChange = { position ->
                    val next = IntelligenceEffort.fromSlider(position.roundToInt(), ultraEnabled)
                    if (next != effort) onChange(current.withEffortPreset(next))
                },
                enabled = editable,
                valueRange = 0f..levels.lastIndex.toFloat(),
                steps = levels.size - 2,
                modifier = Modifier.fillMaxWidth().testTag("research_depth").semantics {
                    contentDescription = "Research depth"
                    stateDescription = "${effort.composerTitle()}, $count sources total"
                }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                levels.forEach { stop ->
                    Text(
                        stop.composerTitle(),
                        style = MaterialTheme.typography.labelSmall,
                        color = when (stop) {
                            IntelligenceEffort.PRO -> ProNavy
                            IntelligenceEffort.ULTRA -> ultraPurple(colors.surface)
                            else -> if (stop == effort) colors.primary else colors.onSurfaceVariant
                        },
                        fontWeight = if (stop == effort) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("research_profile"),
                enabled = editable,
                contentPadding = PaddingValues(horizontal = 4.dp),
                onClick = { picker = ResearchPicker.PROFILE }
            ) {
                Column(Modifier.weight(1f, fill = false)) {
                    participantLabel?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Text(
                        label,
                        style = if (participantLabel == null) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall,
                        maxLines = if (participantLabel == null) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(Icons.Rounded.ExpandMore, "Choose AI profile", Modifier.size(18.dp))
            }
            action?.invoke()
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
    }
    val open = picker ?: return
    FadingModalBottomSheet(onDismissRequest = { picker = null }) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(open.title, style = MaterialTheme.typography.titleLarge)
            when (open) {
                ResearchPicker.SCOPE -> {
                    Text("All agents share one target of $count distinct sources.", style = MaterialTheme.typography.bodyMedium)
                    ResearchContentScope.entries.forEach { scope ->
                        ResearchPickerRow(scope.displayName(), scope == current.scope, "research_scope_${scope.name}", editable) {
                            onChange(current.copy(scope = scope))
                            picker = null
                        }
                    }
                }
                ResearchPicker.DEPTH -> {
                    Text("One total across all agents and source types. Duplicate pages, failed reads and abstracts alone don’t count.", style = MaterialTheme.typography.bodyMedium)
                    levels.forEach { preset ->
                        val target = current.withEffortPreset(preset).presetSourceTarget
                        ResearchPickerRow("${preset.composerTitle()}  ·  $target sources", preset == effort, "research_preset_${preset.name}", editable) {
                            onChange(current.withEffortPreset(preset))
                            picker = null
                        }
                    }
                    Text("If the time limit arrives first, the report shows the shortfall.", style = MaterialTheme.typography.bodySmall)
                }
                ResearchPicker.TIME -> {
                    var input by rememberSaveable(minutes) { mutableStateOf(minutes.toString()) }
                    val limit = input.toIntOrNull()?.takeIf { it in minimum..120 }
                    Text("This limit includes pauses, verification and writing. Your target stays at $count sources.", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(minimum, 5, 10, 15, 30, 60, 120).forEach { value ->
                            TextButton(onClick = { input = value.toString() }) { Text("$value min") }
                        }
                    }
                    OutlinedTextField(
                        value = input,
                        onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) input = it },
                        modifier = Modifier.fillMaxWidth().testTag("research_minutes"),
                        label = { Text("Minutes ($minimum–120)") },
                        singleLine = true,
                        isError = limit == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Button(
                        enabled = editable && limit != null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("research_apply_duration"),
                        onClick = {
                            if (limit != null) {
                                onChange(current.copy(intelligence = settings.copy(wallDeadlineSeconds = limit * 60).explicit()))
                                picker = null
                            }
                        }
                    ) { Text("Apply limit") }
                }
                ResearchPicker.PROFILE -> {
                    participants?.invoke()
                    Text("Research processing", style = MaterialTheme.typography.titleMedium)
                    Text("Choose where research runs. Switching routes clears the fallback for this chat.", style = MaterialTheme.typography.bodySmall)
                    choices.forEachIndexed { index, choice ->
                        choice.selection?.let { value ->
                            ResearchPickerRow(choice.label, route == value, "research_route_$index", editable && choice.selectable) {
                                if (route != value) {
                                    onChange(current.copy(intelligence = settings.copy(defaultProfile = value, fallbackProfile = null).explicit()))
                                }
                                picker = null
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResearchChoice(
    label: String,
    description: String,
    icon: ImageVector,
    tag: String,
    enabled: Boolean,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag).semantics { contentDescription = description },
        shape = RoundedCornerShape(24.dp),
        enabled = enabled,
        border = BorderStroke(1.dp, if (highlighted) colors.primary.copy(alpha = 0.4f) else colors.outlineVariant),
        color = if (highlighted) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (highlighted) colors.onPrimaryContainer else colors.onSurface
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, null, Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ResearchPickerRow(text: String, selected: Boolean, tag: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag).semantics { if (selected) stateDescription = "Selected" },
        shape = RoundedCornerShape(16.dp),
        enabled = enabled,
        color = if (selected) colors.primaryContainer else colors.surfaceContainerHigh
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp))
        }
    }
}
