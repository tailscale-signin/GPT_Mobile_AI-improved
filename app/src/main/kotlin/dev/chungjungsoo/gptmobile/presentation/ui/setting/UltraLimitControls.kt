package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.delegation.DelegationAdmissionResolver
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import kotlin.math.roundToInt

@Composable
internal fun UltraLimitControls(
    config: ModelDelegationSettings,
    enabled: Boolean,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        val parallel = UltraLimits.parallel
        LimitLine(parallel.label) {
            Row(
                Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    enabled = enabled && parallel.read(config) > parallel.range.first,
                    onClick = { onChange { parallel.write(it, (parallel.read(it) - 1).coerceIn(parallel.range)) } }
                ) { Icon(Icons.Rounded.Remove, "Decrease parallel specialists") }
                Text(
                    parallel.read(config).toString(),
                    Modifier.padding(horizontal = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium
                )
                IconButton(
                    enabled = enabled && parallel.read(config) < parallel.range.last,
                    onClick = { onChange { parallel.write(it, (parallel.read(it) + 1).coerceIn(parallel.range)) } }
                ) { Icon(Icons.Rounded.Add, "Increase parallel specialists") }
            }
        }
        LimitEditor(UltraLimits.preparation, config, enabled, onChange)
        val calls = if (config.maxLocalModelCalls == 1) "1 call" else "${config.maxLocalModelCalls} calls"
        UltraSectionRow(
            title = "More limits",
            summary = "$calls · ${config.maxOutputTokens} tokens per generation",
            expanded = expanded,
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("delegation_advanced")
        )
        val teamCalls = if (config.reviewerEnabled) 3 else 2
        val planIssue = remember(config) { DelegationAdmissionResolver.requiredPlanIssue(config) }
        val teamIssue = config.enabled && (config.effectiveLocalModelCalls() < teamCalls || config.maxOutputTokens < 128)
        if (planIssue != null || teamIssue) {
            Text(
                planIssue ?: "Profile teams need at least $teamCalls calls and 128 output tokens per call. Check Calls and tokens.",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (expanded) {
            UltraLimits.groups.forEach { (title, limits) ->
                key(title) {
                    var open by rememberSaveable { mutableStateOf(false) }
                    val changed = limits.count { it.changed(config) }
                    UltraSectionRow(title, if (changed == 0) "" else "$changed adjusted", open, { open = !open })
                    if (open) {
                        Column(Modifier.padding(start = 12.dp)) {
                            limits.forEach { limit ->
                                key(limit.label) { LimitEditor(limit, config, enabled, onChange) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LimitEditor(limit: UltraLimit, config: ModelDelegationSettings, enabled: Boolean, onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit) {
    val range = limit.range.first..limit.ceiling(config).coerceIn(limit.range)
    NumberSetting(
        limit.label,
        limit.read(config),
        range,
        limit.step,
        enabled,
        limit.hintId?.let { stringResource(it) } ?: limit.hint,
        limit.unit,
        defaultValue = limit.defaultValue,
        impact = { limit.impact(config, it) }
    ) { value -> onChange { limit.write(it, value) } }
}

@Composable
private fun LimitLine(label: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit) {
    val line = modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(line.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            trailing()
        }
    } else {
        Row(line, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            trailing()
        }
    }
}

@Composable
internal fun UltraNumberRow(label: String, value: Int, range: IntRange, step: Int, enabled: Boolean, hint: String? = null, save: (Int) -> Unit) {
    NumberSetting(label, value, range, step, enabled, hint, LimitUnit.COUNT, save = save)
}

@Composable
private fun NumberSetting(label: String, value: Int, range: IntRange, step: Int, enabled: Boolean, hint: String?, unit: LimitUnit, defaultValue: Int? = null, impact: ((Int) -> String?)? = null, save: (Int) -> Unit) {
    // Typed and dragged values share one draft. Only the slider rounds to a step.
    var draft by rememberSaveable(label, value, range) { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    LimitLine(label, Modifier.clickable(enabled = enabled, role = Role.Button) { draft = value.toString() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(unit.display(value), style = MaterialTheme.typography.titleSmall, color = if (enabled) colors.primary else colors.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
    val input = draft ?: return
    val valid = input.toIntOrNull()?.takeIf { it in range }
    FadingAlertDialog(
        onDismissRequest = { draft = null },
        // Keep the editor width stable as the field, helper text and slider remeasure.
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(0.91f),
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().testTag("ultra_number_input"),
                    label = { Text(unit.field) },
                    supportingText = { Text(if (valid == null) "Enter a whole number from ${range.first} to ${range.last}" else "${range.first}–${range.last}") },
                    isError = valid == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = enabled,
                    singleLine = true
                )
                val span = range.last - range.first
                if (span == 1) {
                    // A slider with only two positions is continuous in Material, so offer both values directly.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        range.forEach { option ->
                            TextButton(enabled = enabled && option != valid, onClick = { draft = option.toString() }) {
                                Text(unit.display(option))
                            }
                        }
                    }
                } else if (span > 1) {
                    val current = valid ?: value.coerceIn(range)
                    Slider(
                        value = current.toFloat(),
                        onValueChange = { position -> draft = position.roundToInt().coerceIn(range).toString() },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        // Native ticks keep keys and accessibility actions in sync. Spread partial steps
                        // evenly so custom chunk ceilings remain reachable in both directions.
                        steps = maxOf(1, (span - 1) / step),
                        enabled = enabled,
                        modifier = Modifier.semantics {
                            contentDescription = label
                            stateDescription = unit.display(current)
                        }
                    )
                }
                if (defaultValue != null && span > 0) {
                    if (defaultValue in range) {
                        TextButton(
                            onClick = { draft = defaultValue.toString() },
                            enabled = enabled && valid != defaultValue,
                            modifier = Modifier.testTag("ultra_number_default")
                        ) { Text("Use default · ${unit.display(defaultValue)}") }
                    } else {
                        Text("Default ${unit.display(defaultValue)} exceeds the current limit of ${unit.display(range.last)}.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                val change = if (valid != null && valid != value) impact?.invoke(valid) else null
                if (change != null) {
                    Text(
                        change,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primary
                    )
                } else {
                    hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && valid != null && valid != value,
                modifier = Modifier.testTag("ultra_number_set"),
                onClick = {
                    if (valid != null && valid != value && enabled) {
                        save(valid)
                        draft = null
                    }
                }
            ) { Text(stringResource(R.string.v0950_set_b6f6f)) }
        },
        dismissButton = {
            TextButton(onClick = { draft = null }, modifier = Modifier.testTag("ultra_number_cancel")) {
                Text(stringResource(R.string.v0950_cancel_19766))
            }
        }
    )
}
