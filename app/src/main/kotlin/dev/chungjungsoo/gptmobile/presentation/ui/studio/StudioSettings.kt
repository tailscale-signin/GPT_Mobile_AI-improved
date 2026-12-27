package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioQuality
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

@Composable
internal fun StudioSettings(form: StudioForm, model: StudioModel, onChange: (StudioForm) -> Unit) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    val title = MaterialTheme.typography.titleSmall
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (model.cloud || model.qualities.size > 1 || model.supportsSteps || model.resolutions.size > 1) {
            val quality = form.quality.name.lowercase().replaceFirstChar { it.uppercase() }
            Row(Modifier.fillMaxWidth()) {
                Text("Quality", Modifier.weight(1f), style = title)
                Text(quality, color = MaterialTheme.colorScheme.primary, style = title)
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
            Row {
                Text("Instant", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                Text("Ultra", style = MaterialTheme.typography.labelMedium)
            }
        }
        if (!form.custom || !model.supportsSize) {
            if (model.ratios.size > 1) {
                Text("Aspect ratio", style = title)
                StudioChoices(listOf("Auto") + model.ratios, form.ratio.ifBlank { "Auto" }) { ratio ->
                    onChange(form.copy(ratio = ratio.takeIf { it in model.ratios }.orEmpty()))
                }
            }
            if (model.resolutions.size > 1) {
                Text("Resolution", style = title)
                StudioChoices(listOf("Auto") + model.resolutions, form.resolution.ifBlank { "Auto" }) { resolution ->
                    onChange(form.copy(resolution = resolution.takeIf { it in model.resolutions }.orEmpty()))
                }
            }
        }
        if (model.supportsSize) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Custom size", Modifier.weight(1f), style = title)
                Switch(form.custom, { onChange(form.copy(custom = it)) }, modifier = Modifier.semantics { contentDescription = "Custom size" })
            }
            if (form.custom) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    NumberField("Width in px", form.width, Modifier.weight(1f)) { onChange(form.copy(width = it.take(4))) }
                    NumberField("Height in px", form.height, Modifier.weight(1f)) { onChange(form.copy(height = it.take(4))) }
                }
            }
        }
        if (model.maxCount > 1) {
            Text("Images", style = title)
            StudioChoices((1..minOf(model.maxCount, 4)).map { it.toString() }, form.count.toString()) {
                onChange(form.copy(count = it.toInt()))
            }
        }
        if (model.supportsNegative || model.supportsSteps || model.supportsSeed || model.supportsGuidance) {
            TextButton(onClick = { advanced = !advanced }) {
                Text("Advanced settings")
                Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (advanced) {
                if (model.supportsNegative) {
                    OutlinedTextField(form.negative, { onChange(form.copy(negative = it.take(2000))) }, Modifier.fillMaxWidth(), label = { Text("Negative prompt") }, maxLines = 3)
                }
                if (model.supportsSeed) NumberField("Seed", form.seed) { onChange(form.copy(seed = it)) }
                if (model.supportsSteps) NumberField("Steps (1–50)", form.steps) { onChange(form.copy(steps = it.take(2))) }
                if (model.supportsGuidance) NumberField("Guidance (1–15)", form.guidance, decimal = true) { onChange(form.copy(guidance = it)) }
            }
        }
    }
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
