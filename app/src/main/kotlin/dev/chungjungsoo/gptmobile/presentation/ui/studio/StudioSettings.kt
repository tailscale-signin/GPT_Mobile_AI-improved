package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.AdvancedOptions
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.stepLimit
import kotlin.math.roundToInt

@Composable
internal fun StudioChoices(labels: List<String>, active: String, enabled: Boolean = true, onSelect: (String) -> Unit) {
    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = (labels.indexOf(active) - 1).coerceAtLeast(0))
    LazyRow(Modifier.fillMaxWidth(), state = scroll, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(labels.distinct()) { label ->
            FilterChip(
                selected = active == label,
                onClick = { onSelect(label) },
                enabled = enabled,
                shape = CircleShape,
                label = { Text(label) },
                leadingIcon = if (active == label) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                } else {
                    null
                }
            )
        }
    }
}

/** The defaults page has one vertical scroll. Keep every option visible at large font scales. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudioChoiceGrid(labels: List<String>, active: String, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.distinct().forEach { label ->
            val selected = active == label
            FilterChip(
                selected = selected,
                onClick = { onSelect(label) },
                label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = colors.primaryContainer,
                    selectedLabelColor = colors.onPrimaryContainer
                )
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudioQualitySlider(form: StudioForm, onChange: (StudioForm) -> Unit) {
    val quality = form.quality.name.lowercase().replaceFirstChar { it.uppercase() }
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Quality", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.titleSmall)
            Text(quality, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        }
        Slider(
            value = form.quality.ordinal.toFloat(),
            onValueChange = { onChange(form.copy(quality = StudioQuality.entries[it.roundToInt()])) },
            modifier = Modifier.semantics {
                contentDescription = "Render quality"
                stateDescription = quality
            },
            valueRange = 0f..StudioQuality.entries.lastIndex.toFloat(),
            steps = StudioQuality.entries.size - 2
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Instant", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium)
            Text("Ultra", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun StudioSettings(form: StudioForm, model: StudioModel, onChange: (StudioForm) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (model.cloud || model.qualities.size > 1 || model.supportsSteps || model.resolutions.size > 1) {
            StudioQualitySlider(form, onChange)
        }
        StudioModelOptions(form, model, editingDefaults = false, onChange = onChange)
    }
}

@Composable
internal fun StudioModelOptions(form: StudioForm, model: StudioModel, editingDefaults: Boolean, onChange: (StudioForm) -> Unit) {
    val title = MaterialTheme.typography.titleSmall
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (editingDefaults) 10.dp else 6.dp)) {
        if (!form.custom || !model.supportsSize) {
            if (model.ratios.size > 1) {
                Text("Aspect ratio", style = title)
                ModelChoices(editingDefaults, listOf("Auto") + model.ratios, form.ratio.ifBlank { "Auto" }) { ratio ->
                    onChange(form.copy(ratio = ratio.takeIf { it in model.ratios }.orEmpty()))
                }
            }
            if (model.resolutions.size > 1) {
                Text("Resolution", style = title)
                ModelChoices(editingDefaults, listOf("Auto") + model.resolutions, form.resolution.ifBlank { "Auto" }) { resolution ->
                    onChange(form.copy(resolution = resolution.takeIf { it in model.resolutions }.orEmpty()))
                }
            }
        }
        if (model.supportsSize) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(form.custom, role = Role.Switch) { onChange(form.copy(custom = it)) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Custom size", Modifier.weight(1f), style = title)
                Switch(form.custom, onCheckedChange = null, modifier = Modifier.semantics { contentDescription = "Custom size" })
            }
            if (form.custom) {
                if (editingDefaults) {
                    NumberField("Width in px", form.width) { onChange(form.copy(width = it.take(4))) }
                    NumberField("Height in px", form.height) { onChange(form.copy(height = it.take(4))) }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NumberField("Width in px", form.width, Modifier.weight(1f)) { onChange(form.copy(width = it.take(4))) }
                        NumberField("Height in px", form.height, Modifier.weight(1f)) { onChange(form.copy(height = it.take(4))) }
                    }
                }
            }
        }
        if (model.maxCount > 1) {
            Text("Images", style = title)
            ModelChoices(editingDefaults, (1..minOf(model.maxCount, 4)).map { it.toString() }, form.count.toString()) {
                onChange(form.copy(count = it.toInt()))
            }
        }
        if (!editingDefaults && model.loras.isNotEmpty()) {
            Text("LoRA", style = title)
            StudioChoices(listOf("None") + model.loras, form.lora.ifBlank { "None" }) {
                onChange(form.copy(lora = it.takeUnless { value -> value == "None" }.orEmpty()))
            }
        }
        if (!editingDefaults && model.controlNets.isNotEmpty()) {
            Text("ControlNet", style = title)
            StudioChoices(listOf("None") + model.controlNets, form.controlNet.ifBlank { "None" }) {
                onChange(form.copy(controlNet = it.takeUnless { value -> value == "None" }.orEmpty()))
            }
            if (form.controlNet.isNotEmpty()) Text("Add one reference image as the control map.", style = MaterialTheme.typography.bodySmall)
        }
        if (model.supportsNegative || model.supportsSteps || model.supportsSeed || model.supportsGuidance) {
            if (editingDefaults) {
                val hasAdvancedDefaults = form.negative.isNotBlank() || form.seed.isNotBlank() || form.steps.isNotBlank() || form.guidance.isNotBlank()
                AdvancedOptions("Advanced settings", initiallyExpanded = hasAdvancedDefaults) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StudioAdvancedFields(form, model, onChange)
                    }
                }
            } else {
                var advanced by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { advanced = !advanced }) {
                    Text("Advanced settings")
                    Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                if (advanced) StudioAdvancedFields(form, model, onChange)
            }
        }
    }
}

@Composable
private fun ModelChoices(wrap: Boolean, labels: List<String>, active: String, onSelect: (String) -> Unit) {
    if (wrap) StudioChoiceGrid(labels, active, onSelect) else StudioChoices(labels, active, onSelect = onSelect)
}

@Composable
private fun StudioAdvancedFields(form: StudioForm, model: StudioModel, onChange: (StudioForm) -> Unit) {
    if (model.supportsNegative) {
        OutlinedTextField(form.negative, { onChange(form.copy(negative = it.take(2000))) }, Modifier.fillMaxWidth(), label = { Text("Negative prompt") }, maxLines = 3)
    }
    if (model.supportsSeed) NumberField("Seed", form.seed) { onChange(form.copy(seed = it)) }
    if (model.supportsSteps) NumberField("Steps (1–${model.stepLimit})", form.steps) { onChange(form.copy(steps = it.take(2))) }
    if (model.supportsGuidance) NumberField("Guidance (1–15)", form.guidance, decimal = true) { onChange(form.copy(guidance = it)) }
}

@Composable
private fun NumberField(label: String, text: String, modifier: Modifier = Modifier.fillMaxWidth(), decimal: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        text,
        { input -> onChange(input.replace(',', '.').filter { it in '0'..'9' || decimal && it == '.' }.take(10)) },
        modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        label = { Text(label) },
        placeholder = { Text("Auto") },
        singleLine = true
    )
}
