package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PersonOutline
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.aiProfileDisplayName
import dev.chungjungsoo.gptmobile.data.model.minimumResearchMinutes
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchSheet
import dev.chungjungsoo.gptmobile.presentation.ui.setting.retrievalProfileLabel
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled

internal fun ResearchContentScope.displayName(): String = when (this) {
    ResearchContentScope.WEB_AND_PAPERS -> "Web + papers"
    ResearchContentScope.PAPERS_ONLY -> "Papers only"
    ResearchContentScope.WEB_ONLY -> "Web only"
}

private enum class ResearchPicker(val title: String) {
    DEPTH("Research depth"),
    TIME("Maximum duration"),
    PARTICIPANTS("Who answers"),
    WRITER("Who answers"),
    PROFILE("Research processing")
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
    participants: (@Composable (() -> Unit) -> Unit)? = null,
    action: (@Composable () -> Unit)? = null
) {
    var picker by rememberSaveable { mutableStateOf<ResearchPicker?>(null) }
    val settings = ResearchIntelligenceSettings.forNewResearch(selection.intelligence ?: defaults)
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
    val writer = settings.writerProfile?.takeUnless { it.mode == RetrievalProfileMode.ACTIVE_CHAT }
    val participantTitle = if (writer == null) ResearchPicker.PARTICIPANTS.title else "Participants"
    val problem = remember(settings, profiles) { settings.researchRouteIssue(profiles) }
    val colors = MaterialTheme.colorScheme
    val activeLabel = participantLabel?.takeIf { it.isNotBlank() }
    val label = activeLabel?.takeIf { route.mode == RetrievalProfileMode.ACTIVE_CHAT } ?: retrievalProfileLabel(route, choices)
    val processingIcon = if (route.mode == RetrievalProfileMode.GATEWAY) Icons.Rounded.DesktopWindows else Icons.Rounded.Layers
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant)
        ) {
            Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf(
                    Triple(ResearchContentScope.WEB_ONLY, "Web", Icons.Rounded.Public),
                    Triple(ResearchContentScope.PAPERS_ONLY, "Papers", Icons.Rounded.MenuBook),
                    Triple(ResearchContentScope.WEB_AND_PAPERS, "Both", Icons.Rounded.Layers)
                ).forEach { (scope, name, icon) ->
                    val active = current.scope == scope
                    Surface(
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .testTag(if (scope == ResearchContentScope.WEB_ONLY) "research_scope" else "research_scope_${scope.name}")
                            .semantics { selected = active },
                        onClick = { onChange(current.copy(scope = scope)) },
                        enabled = editable,
                        color = if (active) colors.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                        shape = RoundedCornerShape(12.dp),
                        border = if (active) BorderStroke(1.dp, colors.primary.copy(alpha = 0.40f)) else null
                    ) {
                        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            val tint = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
                            Icon(icon, null, Modifier.size(16.dp), tint = tint)
                            Text(name, Modifier.padding(start = 5.dp), style = MaterialTheme.typography.labelLarge, color = tint)
                        }
                    }
                }
            }
        }
        val motionEnabled = voiceMotionEnabled() && !LocalReadingComfort.current.reduceDecorativeEffects
        val selectEffort: (IntelligenceEffort) -> Unit = { next ->
            onChange(current.withEffortPreset(next))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Research depth", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(
                enabled = editable,
                modifier = Modifier.testTag("research_sources"),
                onClick = { picker = ResearchPicker.DEPTH }
            ) {
                Text("$count sources")
                Icon(Icons.Rounded.Layers, null, Modifier.padding(start = 6.dp).size(16.dp))
            }
        }
        Column {
            IntelligenceSlider(
                effort = effort,
                onSelect = selectEffort,
                enabled = editable,
                motionEnabled = motionEnabled,
                modifier = Modifier.testTag("research_depth").semantics {
                    contentDescription = "Research depth"
                    stateDescription = "${effort.composerTitle()}, $count sources total"
                }
            )
            IntelligenceSliderLabels(effort, colors.surface, editable, motionEnabled, "research_effort_", selectEffort)
        }
        HorizontalDivider(color = colors.outlineVariant)
        ResearchOptionRow("Time limit", "$minutes min", Icons.Rounded.Schedule, "research_duration", editable) {
            picker = ResearchPicker.TIME
        }
        if (participants != null) {
            ResearchOptionRow(participantTitle, activeLabel ?: "Select", Icons.Rounded.PersonOutline, "research_participants", editable) {
                picker = ResearchPicker.PARTICIPANTS
            }
        }
        if (writer != null) {
            ResearchOptionRow("Who answers", retrievalProfileLabel(writer, choices), Icons.Rounded.PersonOutline, "research_writer", editable) {
                picker = ResearchPicker.WRITER
            }
        }
        ResearchOptionRow("Processing", label, processingIcon, "research_profile", editable) {
            picker = ResearchPicker.PROFILE
        }
        if (count != null && settings.pageAttemptLimit <= count) {
            Text("The ${settings.pageAttemptLimit} page attempts include retries. Failed pages may leave fewer than $count readable sources. Adjust page attempts in Research settings.", style = MaterialTheme.typography.bodySmall)
        }
        if (current.effortPreset != null && current.scope != ResearchContentScope.WEB_ONLY && current.gatewayConnectionUid != null) {
            val note = if (current.allowNativeFallback) "This run uses the permitted built-in paper reader for request accounting." else "The connected paper reader lacks request accounting. Select the built-in reader or allow native fallback for papers."
            Text(note, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { onChange(current.copy(gatewayConnectionUid = null)) }, enabled = editable) {
                Text("Use built-in paper reader")
            }
        }
        if (effort.isProOrUltra) {
            val speed = if (effort == IntelligenceEffort.ULTRA) "Ultra targets gaps and conflicting evidence in parallel. " else ""
            Text("${speed}One target across all profiles. Failed reads and duplicates can leave a gap.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        action?.invoke()
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
    }
    val open = picker ?: return
    ResearchSheet(onDismissRequest = { picker = null }) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (open == ResearchPicker.PARTICIPANTS) participantTitle else open.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { picker = null }, modifier = Modifier.testTag("research_picker_close")) {
                    Text(if (open == ResearchPicker.PARTICIPANTS) stringResource(R.string.chat_startup_done) else "Close")
                }
            }
            when (open) {
                ResearchPicker.PARTICIPANTS -> if (participants != null) {
                    participants { picker = null }
                } else {
                    Text("Return to New Chat to select answering profiles.")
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
                ResearchPicker.WRITER, ResearchPicker.PROFILE -> {
                    val editingWriter = open == ResearchPicker.WRITER
                    val selectedRoute = if (editingWriter) writer else route
                    val tag = if (editingWriter) "research_writer_route" else "research_route"
                    val hint = if (editingWriter) {
                        "Use the profile selected in New Chat or choose a writer for this report. Processing stays the same."
                    } else {
                        "Active chat follows the profile chosen in New Chat. Changing processing clears the fallback and keeps your answerer. Search and page reading still require permission."
                    }
                    Text(hint, style = MaterialTheme.typography.bodySmall)
                    choices.forEachIndexed { index, choice ->
                        choice.selection?.let { value ->
                            val name = if (editingWriter && value.mode == RetrievalProfileMode.ACTIVE_CHAT) "New Chat profile" else choice.label
                            ResearchPickerRow(name, selectedRoute == value, "${tag}_$index", editable && choice.selectable) {
                                if (selectedRoute != value) {
                                    val updated = if (editingWriter) {
                                        settings.copy(writerProfile = value)
                                    } else {
                                        settings.copy(defaultProfile = value, fallbackProfile = null)
                                    }
                                    onChange(current.copy(intelligence = updated.explicit()))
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
internal fun ResearchOptionRow(label: String, value: String, icon: ImageVector, tag: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag).clickable(enabled = enabled, onClick = onClick),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, Modifier.size(18.dp), tint = colors.primary)
            Text(label, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.labelLarge)
            Text(value, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

/** Show choices directly in the participant sheet. Saving an edit keeps the list in place. */
@Composable
internal fun ResearchParticipants(
    profiles: List<PlatformV2>,
    selectedUids: List<String>,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    removeUnavailable: () -> Unit,
    onManage: () -> Unit,
    close: () -> Unit
) {
    if (profiles.none { it.enabled }) {
        Text(stringResource(R.string.chat_startup_no_profiles))
    } else {
        Text("Select multiple profiles to combine their findings.", style = MaterialTheme.typography.bodySmall)
    }
    if (selectedUids.any { uid -> profiles.none { it.enabled && it.uid == uid } }) {
        Text(stringResource(R.string.chat_startup_profile_unavailable), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = removeUnavailable, enabled = enabled, modifier = Modifier.testTag("chat_startup_remove_unavailable")) {
            Text(stringResource(R.string.chat_startup_remove_unavailable))
        }
    }
    profiles.forEach { profile ->
        ResearchPickerRow(
            aiProfileDisplayName(profile.name),
            profile.uid in selectedUids,
            "chat_startup_profile_${profile.uid}",
            enabled && profile.enabled
        ) { onSelect(profile.uid) }
    }
    TextButton(
        onClick = {
            close()
            onManage()
        },
        enabled = enabled,
        modifier = Modifier.testTag("chat_startup_manage_profiles")
    ) { Text(stringResource(R.string.chat_startup_manage_profiles)) }
}

@Composable
private fun ResearchPickerRow(text: String, selected: Boolean, tag: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag).semantics { this.selected = selected },
        shape = RoundedCornerShape(16.dp),
        enabled = enabled,
        color = if (selected) colors.primaryContainer else colors.surfaceContainer
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp))
        }
    }
}
